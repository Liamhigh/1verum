package com.verumomnis.forensic.engine

import com.verumomnis.forensic.crypto.EvidenceSealer
import com.verumomnis.forensic.crypto.EvidenceSealer.VerificationResult
import com.verumomnis.forensic.crypto.Sha512
import com.verumomnis.forensic.engine.ai.ConstitutionSnapshot
import com.verumomnis.forensic.engine.ai.ConstitutionalExtractionResult
import com.verumomnis.forensic.engine.ai.ConstitutionalReviewStore
import com.verumomnis.forensic.engine.ai.HumanReviewer
import com.verumomnis.forensic.engine.ai.LegalTrack
import com.verumomnis.forensic.engine.ai.SourceStructuralInspector
import com.verumomnis.forensic.engine.ai.MissingHumanReviewer
import com.verumomnis.forensic.engine.ai.NoStructuralInspector
import com.verumomnis.forensic.engine.ai.StructuralInspector
import com.verumomnis.forensic.engine.contradiction.G3CandidateRegistry
import com.verumomnis.forensic.llm.Gemma3RuntimeProvider
import com.verumomnis.forensic.model.ForensicFindings
import com.verumomnis.forensic.model.GpsRecord
import com.verumomnis.forensic.model.MediaKind
import com.verumomnis.forensic.model.SealRecord
import com.verumomnis.forensic.vault.EvidenceVault
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.time.Instant

/**
 * Result of a complete forensic scan: findings plus the seal over the evidence
 * set. [g3Registry] holds any candidates Gemma 3 raised during the post-scan
 * vault review so they can later be promoted or rejected; it is null-safe to
 * ignore when no runtime is installed (the registry is then simply empty).
 */
data class ScanResult(
    val findings: ForensicFindings,
    val seal: SealRecord,
    val g3Registry: com.verumomnis.forensic.engine.contradiction.G3CandidateRegistry? = null,
    val constitutionalAiResult: ConstitutionalExtractionResult? = null,
    val constitutionalAiStatus: String = "NOT_RUN",
    val constitutionalAiJsonPath: String? = null
)

/**
 * Orchestrates the forensic pipeline (Part IV): ingest documents, run the
 * deterministic 9-Brain analysis, and cryptographically seal the evidence set.
 * Pure Kotlin so it is fully unit-testable off-device.
 */
object ForensicService {

    private val sealJson = Json { encodeDefaults = true }

    fun ingest(
        evidenceId: String,
        fileName: String,
        type: String,
        bytes: ByteArray,
        gps: GpsRecord? = null,
        revenue: Double? = null,
        expenses: Double? = null
    ): EvidenceDocument = EvidenceDocument(
        evidenceId = evidenceId,
        fileName = fileName,
        type = type,
        text = String(bytes, Charsets.UTF_8),
        sha512 = Sha512.hash(bytes),
        gps = gps,
        revenue = revenue,
        expenses = expenses,
        originalBytes = bytes.copyOf()
    )

    fun ingestAudio(
        id: String,
        fileName: String,
        bytes: ByteArray,
        gps: GpsRecord? = null,
        transcript: String? = null,
        creationDateMillis: Long? = null,
        modificationDateMillis: Long? = null,
        sampleRates: List<Int> = emptyList(),
        silenceGapsSec: List<Double> = emptyList()
    ): AudioEvidence = AudioEvidence(
        id = id, fileName = fileName, sha512 = Sha512.hash(bytes), gps = gps, transcript = transcript,
        creationDateMillis = creationDateMillis, modificationDateMillis = modificationDateMillis,
        sampleRates = sampleRates, silenceGapsSec = silenceGapsSec
    )

    fun ingestMedia(
        id: String,
        fileName: String,
        kind: MediaKind,
        bytes: ByteArray,
        mimeType: String,
        capturedAt: String,
        deviceGps: GpsRecord? = null,
        exifGps: GpsRecord? = null,
        exifTimestamp: String? = null,
        width: Int? = null,
        height: Int? = null,
        durationMs: Long? = null
    ): MediaEvidence = MediaEvidence(
        id = id, fileName = fileName, kind = kind, sha512 = Sha512.hash(bytes), mimeType = mimeType,
        capturedAt = capturedAt, deviceGps = deviceGps, exifGps = exifGps, exifTimestamp = exifTimestamp,
        width = width, height = height, durationMs = durationMs
    )

    /** Backward-compatible overload (documents only). */
    fun scan(documents: List<EvidenceDocument>, now: Instant): ScanResult =
        scan(documents, emptyList(), emptyList(), now)

    /** Backward-compatible overload (documents + audio). */
    fun scan(documents: List<EvidenceDocument>, audio: List<AudioEvidence>, now: Instant): ScanResult =
        scan(documents, audio, emptyList(), now)

    /**
     * Run the full forensic pipeline. When [vault] is supplied, the engine also
     * persists the raw evidence documents (evidence/raw + integrity manifest
     * entries) and the seal record (seals/) into the vault; when [caseName] is
     * supplied it additionally emits a findings.json artefact under findings/,
     * following the G3 Hybrid Report Pipeline contract.
     */
    fun scan(
        documents: List<EvidenceDocument>,
        audio: List<AudioEvidence> = emptyList(),
        media: List<MediaEvidence> = emptyList(),
        now: Instant,
        vault: EvidenceVault? = null,
        caseName: String = "",
        selectedVenueCode: String? = null,
        constitution: ConstitutionSnapshot? = null,
        reviewer: HumanReviewer = MissingHumanReviewer(),
        structuralInspector: StructuralInspector = SourceStructuralInspector(now),
        track: String = LegalTrack.CIVIL
    ): ScanResult {
        require(LegalTrack.isValid(track)) { "Invalid legal track: $track" }
        require(documents.all { it.track == null || it.track == track }) { "Evidence documents do not all belong to the selected $track track." }
        val trackedDocuments = documents.map { if (it.track == null) it.copy(track = track) else it }
        val findings = NineBrainEngine.analyze(documents, audio, media, now, selectedVenueCode).copy(
            extractionCoverage = documents.mapNotNull { doc ->
                val coverage = doc.extractionCoverage ?: if (
                    doc.type.equals("pdf", ignoreCase = true) ||
                    doc.type.equals("application/pdf", ignoreCase = true) ||
                    doc.fileName.endsWith(".pdf", ignoreCase = true)
                ) {
                    com.verumomnis.forensic.model.PdfExtractionCoverage(
                        documentFailure = "Page-level extraction coverage unavailable"
                    )
                } else null
                coverage?.let {
                    com.verumomnis.forensic.model.DocumentExtractionCoverage(doc.evidenceId, doc.fileName, doc.sha512, it)
                }
            }
        )
        val councilFindings = BrainCouncil.evaluate(findings)
        // Seal the deterministic fingerprint of the entire evidence set (docs + audio + media).
        val corpusFingerprint = (documents.map { it.sha512 } + audio.map { it.sha512 } + media.map { it.sha512 })
            .joinToString("|")
        val corpusHash = Sha512.hash(corpusFingerprint)
        val reference = "VO-AF-${now.toString().take(10).replace("-", "")}-FOR"
        val seal = EvidenceSealer.sealFromHash(
            sha512 = corpusHash,
            documentType = "forensic_report",
            documentReference = reference,
            nowInstant = now
        )
        // Preserve and authenticate original bytes under their content hash before AI.
        // Positional IDs and filenames are legacy locations, never content identities.
        val preservationFailures = mutableListOf<String>()
        vault?.let { v ->
            documents.forEach { doc ->
                try {
                    preserveOriginal(v, doc)
                } catch (error: Exception) {
                    preservationFailures += "${doc.evidenceId}: ${error.message ?: error.javaClass.simpleName}"
                }
            }
        }
        val coverageRecords = vault?.listPdfExtractions().orEmpty()
        val effectiveReviewer = if (vault != null && reviewer is MissingHumanReviewer) {
            ConstitutionalReviewStore.VaultHumanReviewer(
                vault = vault,
                sourceDocumentSha512 = documents.associate { it.evidenceId to it.sha512 },
                pageTextSha512 = documents.flatMap { doc ->
                    val pages = doc.extractionCoverage?.pages?.map { page ->
                        page.page to page.extractedText.orEmpty()
                    } ?: listOf(1 to doc.text)
                    pages.map { (page, text) -> "${doc.evidenceId}:$page" to Sha512.hash(text) }
                }.toMap()
            )
        } else reviewer
        val g3Review = if (preservationFailures.isNotEmpty()) {
            G3ReviewPass.ReviewOutcome(
                registry = G3CandidateRegistry(Gemma3RuntimeProvider.runtime.modelName),
                status = "ORIGINAL_PRESERVATION_FAILED:${preservationFailures.joinToString("|")}"
            )
        } else G3ReviewPass.review(
            documents = trackedDocuments,
            findings = councilFindings,
            now = now,
            constitution = constitution,
            reviewer = effectiveReviewer,
            structuralInspector = structuralInspector,
            originalBytes = { doc ->
                if (vault == null) {
                    // Constitutional service scans require vault-preserved originals;
                    // an in-memory array or preview string is not that preservation proof.
                    null
                } else {
                    val name = originalNames(doc).firstOrNull(vault::hasEvidence)
                    // Missing locations may be tried; read/decryption/integrity failures
                    // propagate to G3ReviewPass and are disclosed as AI withholding.
                    if (name == null) null else vault.readEvidence(name)
                }
            },
            coverageBinding = { doc ->
                coverageRecords.firstOrNull { record ->
                    record.sha512 == doc.sha512 && record.coverage == doc.extractionCoverage
                }
            },
            // Service scans never promote preview text into original evidence. Only
            // direct non-vault G3 unit callers may opt into hash-checked reconstruction.
            allowTextByteFallback = false,
            track = track,
            corpusSealId = seal.shortcode
        )
        var constitutionalAiJsonPath: String? = null
        var verifiedAiResult: com.verumomnis.forensic.engine.ai.ConstitutionalExtractionResult? = null
        vault?.let { v ->
            // Persist the seal record over the evidence corpus for later verification.
            runCatching { v.storeSeal("seal_${seal.shortcode}.json", sealJson.encodeToString(seal)) }
            if (caseName.isNotBlank()) {
                val fileName = FindingsJsonEmitter.findingsFileName(caseName, now)
                val findingsJson = FindingsJsonEmitter.emit(
                    councilFindings, caseName, now,
                    corpusSha512 = corpusHash,
                    extraRecords = g3Review.candidateRecords
                )
                v.storeFinding(fileName, findingsJson)
                val auditTrail = g3Review.registry.auditTrail()
                if (auditTrail.isNotEmpty()) {
                    val auditJson = buildString {
                        appendLine("[")
                        auditTrail.forEachIndexed { i, entry ->
                            append("  {\"action\":\"${entry.action}\",\"candidate_id\":\"${entry.candidateId}\",")
                            append("\"detail\":${jsonString(entry.detail)},\"utc\":\"${entry.utc}\"}")
                            appendLine(if (i < auditTrail.size - 1) "," else "")
                        }
                        append("]")
                    }
                    v.storeFinding("g3_audit_${FindingsJsonEmitter.findingsFileName(caseName, now).removeSuffix(".json")}.json", auditJson)
                }
            }
            g3Review.constitutionalResult?.let { aiResult ->
                val manifestName = FindingsJsonEmitter.findingsFileName(caseName.ifBlank { "uncased" }, now)
                val file = v.storeFindingUnique(
                    "constitutional_ai_$manifestName", sealJson.encodeToString(aiResult)
                )
                constitutionalAiJsonPath = file.absolutePath
                // Hybrid Protocol v2 §09: persist the two documents (Report and Ledger).
                runCatching {
                    val stem = manifestName.removeSuffix(".json")
                    v.storeFindingUnique("constitutional_report_$stem.txt", aiResult.releasedReport)
                    v.storeFindingUnique("constitutional_ledger_$stem.txt", aiResult.ledgerReport)
                }
                // Release gate (Hybrid Protocol v2 §10): membership alone never releases.
                // Re-read the persisted decision trail and review record from the
                // vault and require exact hash identity before releasing findings.
                val persistedOk = runCatching {
                    val reloaded = sealJson.decodeFromString(
                        com.verumomnis.forensic.engine.ai.ConstitutionalExtractionResult.serializer(),
                        file.readText()
                    )
                    reloaded.manifest.completeReportSha512 == aiResult.release.completeReportSha512 &&
                        reloaded.release.reportPrefixSha512 == aiResult.release.reportPrefixSha512 &&
                        reloaded.manifest.decisionTrailSha512 == aiResult.manifest.decisionTrailSha512 &&
                        reloaded.manifest.decisionTrailSha512.isNotBlank() &&
                        reloaded.release.authorized == aiResult.release.authorized
                }.getOrDefault(false)
                // v2: readable Report and Ledger stay readable; release authorization
                // stays CLOSED when the persisted review record cannot be verified.
                verifiedAiResult = if (persistedOk) aiResult else aiResult.copy(
                    status = com.verumomnis.forensic.engine.ai.ConstitutionalExtractionEngine.STATUS_PENDING,
                    release = aiResult.release.copy(
                        authorized = false,
                        withholdingReasons = aiResult.withholdingReasons +
                            "PERSISTED_VERIFICATION_RECORD: the persisted decision trail or review record could not be verified."
                    ),
                    withholdingReasons = aiResult.withholdingReasons +
                        "PERSISTED_VERIFICATION_RECORD: the persisted decision trail or review record could not be verified."
                )
            }
        }
        val aiOut = verifiedAiResult
        return ScanResult(
            findings = councilFindings,
            seal = seal,
            g3Registry = g3Review.registry,
            constitutionalAiResult = aiOut,
            constitutionalAiStatus = aiOut?.status ?: g3Review.status,
            constitutionalAiJsonPath = constitutionalAiJsonPath
        )
    }

    private fun preserveOriginal(vault: EvidenceVault, document: EvidenceDocument) {
        val supplied = document.originalBytes
        // Never let a mismatched caller-supplied array occupy its claimed hash slot.
        if (supplied != null) {
            check(Sha512.hash(supplied) == document.sha512) {
                "Uploaded original bytes do not match the declared SHA-512; nothing was stored."
            }
        }
        val contentName = contentAddressedOriginalName(document)
        if (supplied != null && !vault.hasEvidence(contentName)) {
            vault.storeEvidence(contentName, supplied)
        } else if (supplied == null && !vault.hasEvidence(contentName)) {
            val legacyName = originalNames(document).drop(1).firstOrNull(vault::hasEvidence)
                ?: throw IllegalStateException("Authenticated original bytes are unavailable in the vault.")
            val legacy = vault.readEvidence(legacyName)
            check(Sha512.hash(legacy) == document.sha512) {
                "Legacy original $legacyName does not match the sealed SHA-512."
            }
            vault.storeEvidence(contentName, legacy)
        }
        val persisted = vault.readEvidence(contentName)
        check(Sha512.hash(persisted) == document.sha512) {
            "Persisted original does not match the sealed SHA-512."
        }
        if (supplied != null) {
            check(persisted.contentEquals(supplied)) { "Persisted original differs from the uploaded source." }
        }
    }

    private fun contentAddressedOriginalName(document: EvidenceDocument): String =
        "original_${document.sha512}"

    private fun originalNames(document: EvidenceDocument): List<String> = listOf(
        contentAddressedOriginalName(document),
        "${document.evidenceId}_${document.fileName}",
        document.fileName,
        "pdf_source_${document.sha512}.pdf"
    ).distinct()

    private fun jsonString(s: String): String = buildString {
        append('"')
        for (ch in s) {
            when {
                ch == '\\' -> append("\\\\")
                ch == '"' -> append("\\\"")
                ch == '\n' -> append("\\n")
                ch == '\r' -> append("\\r")
                ch == '\t' -> append("\\t")
                ch < ' ' -> append("\\u%04x".format(ch.code))
                else -> append(ch)
            }
        }
        append('"')
    }

    fun verify(bytes: ByteArray, seal: SealRecord): VerificationResult =
        EvidenceSealer.verify(bytes, seal)
}
