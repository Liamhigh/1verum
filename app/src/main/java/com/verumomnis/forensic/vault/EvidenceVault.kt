package com.verumomnis.forensic.vault

import android.content.Context
import com.verumomnis.forensic.crypto.Sha512
import com.verumomnis.forensic.model.ForensicReport
import java.io.File
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.time.Instant
import javax.crypto.SecretKey
import kotlinx.serialization.json.Json

/**
 * Evidence Vault (Part VII). Local storage following the specified directory
 * structure. Files are written under the app's private storage and every write is
 * accompanied by a SHA-512 integrity entry. New raw evidence is encrypted with
 * AES-256-GCM. Existing pre-encryption files remain readable as legacy plaintext
 * and can be migrated explicitly after their manifest hash is verified.
 */
class EvidenceVault(
    private val root: File,
    private val clock: () -> Instant = { Instant.now() },
    masterKeyProvider: (() -> SecretKey)? = null
) {

    constructor(context: Context) : this(File(context.filesDir, "vault"))

    val evidenceRaw = File(root, "evidence/raw")
    val evidenceProcessed = File(root, "evidence/processed")
    val findings = File(root, "findings")
    val reportsSealed = File(root, "reports/sealed")
    val reportsDraft = File(root, "reports/draft")
    val seals = File(root, "seals")
    val chatSessions = File(root, "chat_sessions")
    val research = File(root, "research")
    val config = File(root, "config")
    val documentLinks = File(root, "document_links")

    private val keyProvider: () -> SecretKey = masterKeyProvider ?: {
        VaultKeyStore.getOrCreateMasterKey(hasEncryptedVaultData())
    }
    private val manifest = File(findings, "integrity_manifest.json")

    fun initialize() {
        listOf(
            evidenceRaw, evidenceProcessed, findings, reportsSealed, reportsDraft,
            seals, chatSessions, research, config, documentLinks
        ).forEach { it.mkdirs() }
    }

    /** Link metadata is updated atomically; sealed files are never rewritten. */
    @Synchronized
    fun saveDocumentLink(record: com.verumomnis.forensic.model.LinkedDocumentRecord) {
        require(record.id.matches(Regex("[A-Za-z0-9-]+")))
        require(record.sourceSha512.matches(Regex("[a-fA-F0-9]{128}")))
        (listOfNotNull(
            record.sourcePath, record.sealedPdfPath, record.reportPdfPath, record.timestampProofPath,
            record.sealCertificatePath, record.privateCertificatePath, record.anchorCertificatePath
        ) + record.bundleSources.mapNotNull { it.sourcePath })
            .forEach { resolveDocumentPath(it) }
        initialize()
        val target = File(documentLinks, "${record.id}.json")
        val existing = listDocumentLinks().firstOrNull { it.id == record.id }
        require(existing == null || (existing.sourceSha512 == record.sourceSha512 &&
            existing.sourceName == record.sourceName && existing.sourcePath == record.sourcePath &&
            existing.createdAt == record.createdAt)) { "Document parent identity cannot be changed." }
        val bytes = Json.encodeToString(
            com.verumomnis.forensic.model.LinkedDocumentRecord.serializer(), record
        ).toByteArray()
        writeAtomically(target) { output -> output.write(bytes); "" }
    }

    fun listDocumentLinks(): List<com.verumomnis.forensic.model.LinkedDocumentRecord> =
        documentLinks.listFiles { f -> f.isFile && f.extension == "json" }.orEmpty().mapNotNull { file ->
            val text = try {
                file.readText()
            } catch (error: java.io.FileNotFoundException) {
                // Deleted by the user between the listing and this read: it is no longer in the
                // vault. A record that is there but cannot be read is still an error.
                if (file.exists()) throw error
                return@mapNotNull null
            }
            Json.decodeFromString(com.verumomnis.forensic.model.LinkedDocumentRecord.serializer(), text)
        }.sortedByDescending { it.createdAt }

    fun documentPath(file: File): String {
        val base = root.canonicalFile.toPath()
        val path = file.canonicalFile.toPath()
        require(path.startsWith(base) && path != base) { "Output must be inside the vault." }
        return base.relativize(path).toString()
    }

    fun resolveDocumentPath(path: String): File {
        require(path.isNotBlank() && !File(path).isAbsolute && path.split('/').none { it == ".." })
        val file = File(root, path)
        val base = root.canonicalFile.toPath()
        require(file.canonicalFile.toPath().startsWith(base) && file.canonicalFile.toPath() != base)
        return file
    }

    /** A report writer may return a temporary file; links only point at durable vault copies. */
    fun retainReportPdf(written: File): File {
        check(written.isFile && written.length() > 0) { "The report PDF was not saved." }
        if (written.canonicalFile.parentFile == reportsSealed.canonicalFile) return written
        initialize()
        val target = com.verumomnis.forensic.pdf.SealedOutputNames.createUniqueFile(reportsSealed, written.name)
        try {
            written.inputStream().use { input ->
                writeAtomically(target) { output -> input.copyTo(output); "" }
            }
            return target
        } catch (error: Exception) {
            target.delete()
            throw error
        }
    }

    fun storeEvidence(fileName: String, bytes: ByteArray): String {
        initialize()
        val target = evidenceFile(fileName)
        val key = keyProvider()
        val hash = writeAtomically(target) { output ->
            VaultEncryption.encryptEvidence(bytes.inputStream(), output, key)
        }
        appendManifest(fileName, hash)
        return hash
    }

    /**
     * Streams [input] into the vault, fingerprinting it in the same pass.
     *
     * The ByteArray overload above is fine for small artifacts but costs a full
     * in-memory copy, which is untenable for the multi-hundred-megabyte case
     * bundles this app is built for. Here the peak cost is one 64 KB buffer no
     * matter how large the evidence is.
     *
     * The original bytes are preserved unaltered, as chain of custody requires —
     * streaming changes only how they get to disk, never what is stored.
     *
     * @return the stored file and its SHA-512.
     */
    fun storeEvidenceStreaming(fileName: String, input: java.io.InputStream): Pair<File, String> {
        initialize()
        val target = evidenceFile(fileName)
        val key = keyProvider()
        val hash =
            input.use { source ->
                writeAtomically(target) { output ->
                    VaultEncryption.encryptEvidence(source, output, key)
                }
            }
        appendManifest(fileName, hash)
        return target to hash
    }

    fun hasEvidence(fileName: String): Boolean = evidenceFile(fileName).isFile

    /** Preserve any original under its content identity, without replacing an existing slot. */
    @Synchronized
    fun preserveOriginal(bytes: ByteArray): String {
        val hash = Sha512.hash(bytes)
        val name = "original_$hash"
        if (!hasEvidence(name)) storeEvidence(name, bytes)
        check(authenticateStoredHash(name) == hash) { "Content-addressed original failed authentication." }
        return hash
    }

    /** Streaming counterpart for large imports; the declared ingestion hash is also checked. */
    @Synchronized
    fun preserveOriginal(file: File, expectedSha512: String? = null): String {
        require(file.isFile) { "Original document not found: ${file.path}" }
        val hash = Sha512.hash(file)
        if (expectedSha512 != null) {
            check(hash.equals(expectedSha512, ignoreCase = true)) {
                "Original bytes do not match the declared ingestion SHA-512."
            }
        }
        val name = "original_$hash"
        if (!hasEvidence(name)) {
            check(storeEvidenceStreaming(name, file.inputStream()).second == hash) {
                "Content-addressed streaming hash mismatch."
            }
        }
        check(authenticateStoredHash(name) == hash) { "Content-addressed original failed authentication." }
        return hash
    }

    private fun authenticateStoredHash(fileName: String): String {
        val file = evidenceFile(fileName)
        require(file.isFile) { "Evidence not found: $fileName" }
        val current = if (VaultEncryption.isEncryptedEvidence(file)) {
            VaultEncryption.hashEvidence(file, keyProvider())
        } else {
            Sha512.hash(file)
        }
        expectedHash(fileName)?.let { expected ->
            check(current == expected) { "Evidence integrity check failed: $fileName" }
        }
        return current
    }

    /** Original-byte length, excluding the fixed AES-GCM evidence framing. */
    fun evidenceSize(fileName: String): Long {
        val file = evidenceFile(fileName)
        if (!file.isFile) return 0L
        return if (VaultEncryption.isEncryptedEvidence(file)) {
            (file.length() - VaultEncryption.EVIDENCE_OVERHEAD_BYTES).coerceAtLeast(0L)
        } else {
            file.length()
        }
    }

    /** Reads a raw evidence item, transparently supporting old plaintext records. */
    fun readEvidence(fileName: String): ByteArray {
        val file = evidenceFile(fileName)
        require(file.isFile) { "Evidence not found: $fileName" }
        val plaintext = if (VaultEncryption.isEncryptedEvidence(file)) {
            VaultEncryption.decryptEvidence(file.readBytes(), keyProvider())
        } else {
            file.readBytes()
        }
        expectedHash(fileName)?.let { expected ->
            check(Sha512.hash(plaintext) == expected) { "Evidence integrity check failed: $fileName" }
        }
        return plaintext
    }

    /** Reads an original by vault-relative provenance path and authenticates vaulted evidence. */
    fun readDocumentBytes(path: String): ByteArray {
        val file = resolveDocumentPath(path)
        require(file.isFile) { "Original document not found: $path" }
        return if (file.canonicalFile.parentFile == evidenceRaw.canonicalFile) {
            readEvidence(file.name)
        } else {
            file.readBytes()
        }
    }

    /**
     * Writes a verified plaintext view to a caller-controlled private location.
     * The temporary destination is committed only after GCM authentication passes.
     */
    fun materializeEvidence(fileName: String, destination: File): File {
        val source = evidenceFile(fileName)
        require(source.isFile) { "Evidence not found: $fileName" }
        destination.parentFile?.mkdirs()
        val temp = File.createTempFile("evidence-", ".tmp", destination.parentFile)
        try {
            temp.outputStream().use { output ->
                if (VaultEncryption.isEncryptedEvidence(source)) {
                    source.inputStream().use { input ->
                        VaultEncryption.decryptEvidence(input, output, keyProvider())
                    }
                } else {
                    source.inputStream().use { it.copyTo(output) }
                }
            }
            expectedHash(fileName)?.let { expected ->
                check(Sha512.hash(temp) == expected) { "Evidence integrity check failed: $fileName" }
            }
            replaceAtomically(temp, destination)
            return destination
        } catch (error: Exception) {
            temp.delete()
            throw error
        }
    }

    /**
     * Migrates legacy plaintext records only when a matching manifest entry
     * authenticates their current bytes. Unindexed or altered files are untouched.
     */
    fun migrateLegacyEvidence(): List<String> {
        val manifestByName = integrityManifest().associateBy { it.fileName }
        val candidates = evidenceRaw.listFiles()?.filter { file ->
            file.isFile && !VaultEncryption.isEncryptedEvidence(file) &&
                manifestByName[file.name]?.sha512 == runCatching { Sha512.hash(file) }.getOrNull()
        }.orEmpty()
        if (candidates.isEmpty()) return emptyList()

        val key = keyProvider()
        return candidates.mapNotNull { file ->
            val temp = File.createTempFile("evidence-", ".enc", evidenceRaw)
            try {
                file.inputStream().use { input ->
                    temp.outputStream().use { output ->
                        VaultEncryption.encryptEvidence(input, output, key)
                    }
                }
                replaceAtomically(temp, file)
                file.name
            } catch (error: Exception) {
                temp.delete()
                throw error
            }
        }
    }

    /** Persist a sealed report artefact (PDF) under reports/sealed. Returns its SHA-512. */
    fun storeSealedReport(fileName: String, bytes: ByteArray): String {
        initialize()
        val target = File(reportsSealed, fileName)
        require(target.canonicalFile.parentFile == reportsSealed.canonicalFile) {
            "Sealed report filename must stay inside the reports vault"
        }
        if (!target.createNewFile()) {
            throw java.nio.file.FileAlreadyExistsException(target.path)
        }
        try {
            target.outputStream().use { it.write(bytes) }
        } catch (error: Exception) {
            target.delete()
            throw error
        }
        return Sha512.hash(bytes)
    }

    /** Persist a draft report artefact under reports/draft. Returns its SHA-512. */
    fun storeDraftReport(fileName: String, bytes: ByteArray): String {
        initialize()
        val target = File(reportsDraft, fileName)
        target.writeBytes(bytes)
        return Sha512.hash(bytes)
    }

    /**
     * Delete a single file inside the vault. Refuses any path that resolves
     * outside the vault root; never deletes directories.
     */
    fun delete(file: File): Boolean {
        val canonicalRoot = root.canonicalPath
        val canonical = file.canonicalPath
        if (canonical == canonicalRoot || !canonical.startsWith("$canonicalRoot/")) return false
        return file.isFile && file.delete()
    }

    /** Preserve coverage even if no readable text exists and the forensic scan cannot start. */
    @Synchronized
    fun storePdfExtraction(
        evidenceId: String,
        fileName: String,
        sha512: String,
        coverage: com.verumomnis.forensic.model.PdfExtractionCoverage
    ) {
        initialize()
        require(sha512.matches(Regex("[a-fA-F0-9]{128}")))
        val existing = listPdfExtractions().filter { it.sha512 == sha512 }
        val revision = existing.maxOfOrNull { it.revision }?.plus(1) ?: 0
        val record = withPageTextHashes(com.verumomnis.forensic.model.DocumentExtractionCoverage(
            evidenceId, fileName, sha512, coverage, revision, clock().toString()
        ))
        val original = File(findings, "pdf_extraction_${sha512}.json")
        // Re-import may repair unknown counts or legacy missing page text. Keep both
        // snapshots instead of silently discarding the repair or rewriting history.
        val target = if (!original.exists()) original
            else File(findings, "pdf_extraction_${sha512}_${java.util.UUID.randomUUID()}.json")
        writePdfCoverage(target, record)
    }

    private fun withPageTextHashes(
        record: com.verumomnis.forensic.model.DocumentExtractionCoverage
    ): com.verumomnis.forensic.model.DocumentExtractionCoverage = record.copy(
        pageTextSha512 = record.coverage.pages.associate { page ->
            page.page to Sha512.hash(page.extractedText.orEmpty())
        }
    )

    private fun writePdfCoverage(target: File, record: com.verumomnis.forensic.model.DocumentExtractionCoverage) {
        val json = Json { encodeDefaults = true }.encodeToString(
            com.verumomnis.forensic.model.DocumentExtractionCoverage.serializer(), record
        )
        if (!target.createNewFile()) throw java.nio.file.FileAlreadyExistsException(target.path)
        try { target.writeText(json) } catch (e: Exception) { target.delete(); throw e }
    }

    @Synchronized
    fun storePdfRetry(record: com.verumomnis.forensic.model.DocumentExtractionCoverage): com.verumomnis.forensic.model.DocumentExtractionCoverage {
        initialize()
        val id = requireNotNull(record.coverage.retryAttempt).id
        require(id.matches(Regex("[A-Za-z0-9-]+")) && record.sha512.matches(Regex("[a-fA-F0-9]{128}")))
        val revision = (listPdfExtractions().filter { it.sha512 == record.sha512 }.maxOfOrNull { it.revision } ?: -1) + 1
        val saved = withPageTextHashes(record.copy(revision = revision, recordedAt = clock().toString()))
        writePdfCoverage(File(findings, "pdf_retry_${record.sha512}_$id.json"), saved)
        return saved
    }

    fun listPdfExtractions(): List<com.verumomnis.forensic.model.DocumentExtractionCoverage> =
        findings.listFiles { f -> f.isFile && (f.name.startsWith("pdf_extraction_") || f.name.startsWith("pdf_retry_")) && f.extension == "json" }
            .orEmpty().mapNotNull { file ->
                runCatching {
                    Json { ignoreUnknownKeys = true }.decodeFromString(
                        com.verumomnis.forensic.model.DocumentExtractionCoverage.serializer(), file.readText()
                    )
                }.getOrNull()
            }.sortedWith(compareByDescending<com.verumomnis.forensic.model.DocumentExtractionCoverage> { it.revision }
                .thenByDescending { it.recordedAt ?: it.coverage.retryAttempt?.createdAt.orEmpty() })

    /** Hash-addressed encrypted source copy; repeat extraction never replaces an existing source. */
    @Synchronized
    fun preservePdfSource(bytes: ByteArray): String {
        val hash = Sha512.hash(bytes)
        val name = "pdf_source_$hash.pdf"
        if (!evidenceFile(name).exists()) storeEvidence(name, bytes)
        return hash
    }

    @Synchronized
    fun preservePdfSource(file: File): String {
        val hash = Sha512.hash(file)
        val name = "pdf_source_$hash.pdf"
        if (!evidenceFile(name).exists()) {
            check(storeEvidenceStreaming(name, file.inputStream()).second == hash)
        }
        return hash
    }

    /** Materialise only into private cache and refuse filename collisions or changed originals. */
    fun materializePdfSource(record: com.verumomnis.forensic.model.DocumentExtractionCoverage, destination: File): File {
        require(record.sha512.matches(Regex("[a-fA-F0-9]{128}")))
        val pinned = "pdf_source_${record.sha512}.pdf"
        val source = if (evidenceFile(pinned).isFile) pinned else record.fileName
        materializeEvidence(source, destination)
        check(Sha512.hash(destination).equals(record.sha512, ignoreCase = true)) {
            "Original PDF fingerprint does not match. Retry stopped; evidence was not changed."
        }
        return destination
    }

    /** Load the persisted page-text provenance for an uploaded PDF, keyed by its source hash. */
    fun loadPdfExtraction(sha512: String): com.verumomnis.forensic.model.DocumentExtractionCoverage? {
        val file = File(findings, "pdf_extraction_${sha512}.json")
        if (!file.isFile) return null
        return runCatching {
            Json { ignoreUnknownKeys = true }.decodeFromString(
                com.verumomnis.forensic.model.DocumentExtractionCoverage.serializer(),
                file.readText()
            )
        }.getOrNull()
    }

    fun storeFinding(name: String, json: String) {
        initialize()
        File(findings, name).writeText(json)
    }

    /** Store a finding snapshot without replacing an earlier file of the same name. */
    fun storeFindingUnique(fileName: String, json: String): File {
        initialize()
        require(
            fileName.isNotBlank() && File(fileName).name == fileName &&
                !fileName.contains('\\') && fileName !in setOf(".", "..") &&
                fileName.endsWith(".json", ignoreCase = true)
        ) { "Finding filename must be a safe JSON filename." }
        val base = fileName.substringBeforeLast('.')
        var collision = 1
        while (true) {
            val suffix = if (collision == 1) "" else "_$collision"
            val target = File(findings, "$base$suffix.json")
            if (!target.createNewFile()) {
                collision++
                continue
            }
            try {
                target.writeText(json)
                return target
            } catch (error: Exception) {
                target.delete()
                throw error
            }
        }
    }

    fun storeSeal(name: String, json: String) {
        initialize()
        File(seals, name).writeText(json)
    }

    fun storeOtsProof(shortcode: String, proofBase64: String) {
        initialize()
        File(seals, "seal_$shortcode.ots").writeText(proofBase64)
    }

    fun loadOtsProof(shortcode: String): String? {
        val file = File(seals, "seal_$shortcode.ots")
        return if (file.exists()) file.readText() else null
    }

    /**
     * Shortcodes of every stored `.ots` proof.
     *
     * Lets the anchor upgrader find seals still awaiting Bitcoin confirmation
     * without the caller having to remember what it sealed and when.
     */
    fun listOtsShortcodes(): List<String> =
        seals.listFiles { f -> f.isFile && f.name.startsWith("seal_") && f.extension == "ots" }
            ?.map { it.nameWithoutExtension.removePrefix("seal_") }
            ?.sorted()
            .orEmpty()

    /** Persists a generated report's JSON snapshot so it can later be loaded for comparison. */
    fun storeReport(report: ForensicReport): File {
        initialize()
        val safeName = report.reference.replace(Regex("[^A-Za-z0-9._-]"), "_")
        val json = Json.encodeToString(ForensicReport.serializer(), report)
        var suffix = 1
        while (true) {
            val suffixPart = if (suffix == 1) "" else "_$suffix"
            val target = File(reportsSealed, "${safeName}_report$suffixPart.json")
            if (!target.createNewFile()) {
                suffix++
                continue
            }
            try {
                target.writeText(json)
                return target
            } catch (error: Exception) {
                target.delete()
                throw error
            }
        }
    }

    /** All previously generated reports, most recent first, for the Report Comparison screen. */
    fun listReports(): List<ForensicReport> {
        val files = reportsSealed.listFiles { f -> f.extension == "json" } ?: return emptyList()
        return files.mapNotNull { file ->
            try {
                Json.decodeFromString(ForensicReport.serializer(), file.readText())
            } catch (_: Exception) {
                null
            }
        }.sortedByDescending { it.createdAt }
    }

    fun storeConfig(name: String, json: String) {
        initialize()
        File(config, name).writeText(json)
    }

    fun loadConfig(name: String): String? {
        val file = File(config, name)
        return if (file.exists()) file.readText() else null
    }

    data class IntegrityEntry(val fileName: String, val sha512: String, val timestamp: String)

    /** Stable master key for this vault instance, supplied by Android Keystore in production. */
    fun defaultMasterKey(): SecretKey = keyProvider()

    /** Encrypted chat session at rest (AES-256-GCM), stored under chat_sessions as .json.enc. */
    fun storeChatSession(name: String, json: String, key: SecretKey) {
        initialize()
        val fileName = if (name.endsWith(".enc")) name else "$name.enc"
        File(chatSessions, fileName).writeBytes(VaultEncryption.encrypt(json.toByteArray(), key))
    }

    fun readChatSession(name: String, key: SecretKey): String {
        val fileName = if (name.endsWith(".enc")) name else "$name.enc"
        return String(VaultEncryption.decrypt(File(chatSessions, fileName).readBytes(), key))
    }

    /**
     * Deletes one artifact from the device by file name.
     *
     * Deliberately removes the on-device copy only. Any OpenTimestamps anchor
     * already submitted for it stays on the Bitcoin blockchain and any sealed
     * copy the user has shared elsewhere is untouched — deleting here reclaims
     * privacy and space, it does not and cannot retract a seal.
     *
     * The integrity manifest entry is left in place on purpose: it records that
     * an artifact with that hash was once vaulted, which is chain-of-custody
     * history. Rewriting history to hide a deletion is precisely what a forensic
     * tool must not do.
     *
     * @return true if a file was found and removed.
     */
    fun deleteEvidence(fileName: String): Boolean {
        val candidates = listOf(evidenceRaw, evidenceProcessed, reportsSealed, reportsDraft, findings, seals)
        var removed = false
        for (dir in candidates) {
            val f = File(dir, fileName)
            if (f.exists() && f.isFile) removed = f.delete() || removed
        }
        return removed
    }

    /**
     * Removes every stored artifact from this device.
     *
     * Clears evidence, reports, findings, seals and research. The integrity
     * manifest and the encrypted case memory are preserved for the same reason
     * as above: the record that evidence existed, and the conversation about it,
     * are themselves part of the account of what happened.
     *
     * @return the number of files removed.
     */
    fun emptyVault(): Int {
        var count = 0
        listOf(evidenceRaw, evidenceProcessed, reportsSealed, reportsDraft, seals, research, documentLinks).forEach { dir ->
            dir.listFiles()?.forEach { f -> if (f.isFile && f.delete()) count++ }
        }
        // findings holds the manifest alongside per-scan output; keep the manifest.
        findings.listFiles()?.forEach { f ->
            if (f.isFile && f.name != manifest.name && f.delete()) count++
        }
        return count
    }

    fun documentCount(): Int =
        (evidenceRaw.listFiles()?.size ?: 0) + (reportsSealed.listFiles()?.size ?: 0)

    fun integrityManifest(): List<IntegrityEntry> {
        if (!manifest.exists()) return emptyList()
        return manifest.readLines().filter { it.isNotBlank() }.map { line ->
            val file = line.substringAfter("\"file\":\"").substringBefore("\"")
            val hash = line.substringAfter("\"sha512\":\"").substringBefore("\"")
            val ts = line.substringAfter("\"timestamp\":\"", "").substringBefore("\"", "")
            IntegrityEntry(file, hash, ts)
        }
    }

    /** Re-compute SHA-512 for every entry in the manifest and report mismatches. */
    fun verifyIntegrity(): List<String> {
        val mismatches = mutableListOf<String>()
        integrityManifest().forEach { entry ->
            val file = runCatching { evidenceFile(entry.fileName) }.getOrElse {
                mismatches += "TAMPERED: ${entry.fileName}"
                return@forEach
            }
            if (!file.exists()) {
                mismatches += "MISSING: ${entry.fileName}"
            } else {
                try {
                    val current = if (VaultEncryption.isEncryptedEvidence(file)) {
                        VaultEncryption.hashEvidence(file, keyProvider())
                    } else {
                        Sha512.hash(file)
                    }
                    if (current != entry.sha512) mismatches += "TAMPERED: ${entry.fileName}"
                } catch (_: IllegalStateException) {
                    mismatches += "KEY_UNAVAILABLE: ${entry.fileName}"
                } catch (_: Exception) {
                    mismatches += "TAMPERED: ${entry.fileName}"
                }
            }
        }
        return mismatches
    }

    private fun evidenceFile(fileName: String): File {
        require(fileName.isNotBlank() && File(fileName).name == fileName && fileName != "." && fileName != "..") {
            "Evidence name must be a single file name"
        }
        return File(evidenceRaw, fileName)
    }

    private fun expectedHash(fileName: String): String? =
        integrityManifest().lastOrNull { it.fileName == fileName }?.sha512

    private fun hasEncryptedVaultData(): Boolean =
        evidenceRaw.listFiles()?.any { it.isFile && VaultEncryption.isEncryptedEvidence(it) } == true ||
            chatSessions.listFiles()?.any { it.isFile && it.extension == "enc" } == true

    private fun writeAtomically(target: File, write: (java.io.OutputStream) -> String): String {
        target.parentFile?.mkdirs()
        val temp = File.createTempFile("evidence-", ".tmp", target.parentFile)
        try {
            val result = temp.outputStream().use(write)
            replaceAtomically(temp, target)
            return result
        } catch (error: Exception) {
            temp.delete()
            throw error
        }
    }

    private fun replaceAtomically(source: File, destination: File) {
        try {
            Files.move(
                source.toPath(), destination.toPath(),
                StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE
            )
        } catch (_: AtomicMoveNotSupportedException) {
            Files.move(source.toPath(), destination.toPath(), StandardCopyOption.REPLACE_EXISTING)
        }
    }

    private fun appendManifest(fileName: String, hash: String) {
        val line = "{\"file\":\"$fileName\",\"sha512\":\"$hash\",\"timestamp\":\"${clock()}\"}"
        if (manifest.exists()) manifest.appendText("\n$line") else manifest.writeText(line)
    }
}
