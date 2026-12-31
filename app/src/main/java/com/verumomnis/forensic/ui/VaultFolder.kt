package com.verumomnis.forensic.ui

import com.verumomnis.forensic.model.OtsStatus
import java.io.File
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * Vault organisation for the redesigned Evidence Vault (spec §3.2, §4.1).
 *
 * Kept out of the screen so the grouping rules are testable without Compose.
 */
enum class VaultFolder(val label: String) {
    ALL("All"),
    RAW("Evidence"),
    PROCESSED("Reports"),
    SEALED("Sealed")
}

/**
 * One scan set: the artifacts a single scan produced, shown as one row.
 *
 * A scan yields a sealed original, a sealed report and a findings JSON. Listing
 * those as three loose files makes a vault of ten scans look like thirty
 * unrelated documents, and hides which report belongs to which evidence. They
 * are grouped here by seal reference so the vault reads as a case file.
 */
data class ScanSet(
    val id: String,
    val name: String,
    val folder: VaultFolder,
    val artifacts: List<VaultArtifact>,
    /** Contradictions found, when this set includes a report. */
    val contradictionCount: Int = 0,
    val timestamp: String = "",
    val sourceSha512: String? = null,
    val linkNotes: List<String> = emptyList(),
    val reportReference: String? = null,
    /** Absence of a linked result is not a successful clean scan. */
    val analysisKnown: Boolean = contradictionCount > 0,
    /** Website seal id when this set was linked to one. Older rows leave this empty. */
    val sealReference: String? = null,
    val passwordProtected: Boolean = false,
    /** Short anchor state for the metadata chip. Null when no timestamp was attempted. */
    val anchorLabel: String? = null
) {
    val flagged: Boolean get() = contradictionCount > 0
    val statusLabel: String get() = when {
        flagged -> "$contradictionCount potential contradiction indicator(s)"
        analysisKnown -> "Analysed · no contradiction indicators flagged"
        folder == VaultFolder.RAW -> "Raw evidence · not assessed here"
        folder == VaultFolder.SEALED -> "Sealed · analysis status unknown"
        else -> "Stored · analysis status unknown"
    }
    val initial: String get() = name.trim().firstOrNull()?.uppercase() ?: "?"
    val sizeBytes: Long get() = artifacts.sumOf { it.sizeBytes }
}

data class VaultArtifact(
    val fileName: String,
    val file: File,
    val kind: Kind,
    val sizeBytes: Long
) {
    val available: Boolean get() = file.isFile && file.length() > 0
    enum class Kind(val label: String) {
        ORIGINAL("Original evidence"),
        REPORT("Forensic report PDF"),
        FINDINGS("Findings JSON"),
        OTHER("Document"),
        SEALED_DOCUMENT("Sealed evidence PDF"),
        TIMESTAMP_PROOF("Bitcoin timestamp proof (.ots)"),
        SEAL_CERTIFICATE("Seal certificate"),
        PRIVATE_CERTIFICATE("Private certificate"),
        ANCHOR_CERTIFICATE("Blockchain anchor certificate")
    }
}

object VaultGrouping {

    /**
     * Groups loose vault files into scan sets.
     *
     * Artifacts are matched on their base name — a scan writes
     * `matter.pdf`, `matter_report.pdf` and `matter_findings.json`, so stripping
     * the known suffixes recovers the set. Anything unrecognised becomes a set of
     * one rather than being dropped: an artifact that is in the vault must be
     * visible in the vault, even if this code cannot classify it.
     */
    fun group(
        raw: List<File>,
        processed: List<File>,
        sealed: List<File>,
        contradictionsByRef: Map<String, Int> = emptyMap(),
        links: List<com.verumomnis.forensic.model.LinkedDocumentRecord> = emptyList(),
        resolvePath: (String) -> File = { File(it) },
        findings: List<File> = emptyList(),
        findingsByReportReference: Map<String, File> = emptyMap(),
        reportSealShortcodes: Map<String, String> = emptyMap(),
        certificates: List<File> = emptyList(),
        timestampProofs: List<File> = emptyList(),
        /** The document whose report is being made at this moment, if any. */
        activeLinkId: String? = null
    ): List<ScanSet> {
        val linkedPaths = mutableSetOf<String>()
        val linkedSets = links.map { link ->
            runCatching { resolvePath(link.sourcePath).canonicalPath }
                .getOrNull()
                ?.let(linkedPaths::add)
            fun artifact(path: String?, kind: VaultArtifact.Kind): VaultArtifact? = path?.let {
                val file = resolvePath(it)
                linkedPaths += file.canonicalPath
                VaultArtifact(file.name, file, kind, file.length())
            }
            fun relatedArtifact(file: File?, kind: VaultArtifact.Kind): VaultArtifact? = file?.let {
                linkedPaths += it.canonicalPath
                VaultArtifact(it.name, it, kind, it.length())
            }
            fun relatedBySealId(files: List<File>, sealIds: Set<String>): List<File> =
                files.filter { file ->
                    sealIds.any { sealId ->
                        sealId.isNotBlank() && file.nameWithoutExtension.endsWith(sealId, ignoreCase = true)
                    }
                }

            val reportReference = link.reportReference
            val reportShortcode = reportReference?.let(reportSealShortcodes::get)
            val relatedSealIds = setOfNotNull(link.sealId, reportShortcode)
            val matchingCertificates = relatedBySealId(certificates, relatedSealIds)
            val matchingProofs = relatedBySealId(timestampProofs, relatedSealIds)
            val artifacts = (listOfNotNull(
                artifact(link.sealedPdfPath, VaultArtifact.Kind.SEALED_DOCUMENT),
                artifact(link.reportPdfPath, VaultArtifact.Kind.REPORT),
                relatedArtifact(
                    reportReference?.let(findingsByReportReference::get),
                    VaultArtifact.Kind.FINDINGS
                ),
                artifact(link.sealCertificatePath, VaultArtifact.Kind.SEAL_CERTIFICATE),
                artifact(link.privateCertificatePath, VaultArtifact.Kind.PRIVATE_CERTIFICATE),
                artifact(link.anchorCertificatePath, VaultArtifact.Kind.ANCHOR_CERTIFICATE)
            ) + matchingCertificates
                .mapNotNull { relatedArtifact(it, VaultArtifact.Kind.SEAL_CERTIFICATE) } +
                listOfNotNull(artifact(link.timestampProofPath, VaultArtifact.Kind.TIMESTAMP_PROOF)) +
                matchingProofs
                    .mapNotNull { relatedArtifact(it, VaultArtifact.Kind.TIMESTAMP_PROOF) })
                .distinctBy { it.file.canonicalPath }
            ScanSet(
                id = "linked:${link.id}", name = link.sourceName,
                folder = if (link.sealedPdfPath != null || link.reportPdfPath != null) VaultFolder.SEALED else VaultFolder.RAW,
                artifacts = artifacts, timestamp = link.createdAt, sourceSha512 = link.sourceSha512,
                reportReference = reportReference,
                contradictionCount = reportReference?.let { contradictionsByRef[it] } ?: 0,
                analysisKnown = reportReference != null && reportReference in contradictionsByRef,
                sealReference = link.sealId,
                passwordProtected = link.passwordProtected ||
                    artifacts.any { it.fileName.contains("sealed-protected", ignoreCase = true) },
                anchorLabel = VaultLabels.anchorLabel(link.timestampSubmission, link.timestampProofPath != null || matchingProofs.isNotEmpty()),
                linkNotes = buildList {
                    val working = link.id == activeLinkId
                    if (link.reportPdfPath == null) add(
                        when {
                            !link.forensicRequested -> "Forensic report not requested"
                            working -> "The forensic report is being made now. It appears here when it is finished"
                            else -> "Forensic report PDF not saved"
                        }
                    )
                    if (link.sourceAlreadySealed) {
                        // Ruling 27: a sealed document put back in is read, never sealed again.
                        val home = links.firstOrNull {
                            it.id != link.id && it.sealedPdfPath != null && link.sealedSha512 != null &&
                                it.sealedSha512.equals(link.sealedSha512, ignoreCase = true)
                        }
                        add(
                            "This PDF was already sealed" + (link.sealId?.let { " ($it)" } ?: "") +
                                ", so it was not sealed again. " + (
                                if (home != null) "Its sealed copy, certificates and .ots receipt are under \"${home.sourceName}\""
                                else "Its certificates and .ots receipt are the ones made when it was sealed"
                            )
                        )
                        return@buildList
                    }
                    if (link.sealedPdfPath == null && working) {
                        add("The document is being sealed now")
                        return@buildList
                    }
                    if (link.sealedPdfPath == null) add("Sealed PDF not created")
                    if (artifacts.none { it.kind == VaultArtifact.Kind.SEAL_CERTIFICATE }) add("Seal certificate not saved")
                    if (link.timestampProofPath == null && matchingProofs.isEmpty()) add("Timestamp proof not saved")
                }
            )
        }
        val sets = linkedMapOf<String, MutableList<VaultArtifact>>()
        val folderOf = mutableMapOf<String, VaultFolder>()

        fun add(file: File, kind: VaultArtifact.Kind, folder: VaultFolder) {
            if (file.canonicalPath in linkedPaths) return
            val key = baseName(file.name)
            sets.getOrPut(key) { mutableListOf() } +=
                VaultArtifact(file.name, file, kind, file.length())
            // Sealed wins over processed wins over raw: a set is filed under the
            // most-advanced state any of its artifacts has reached.
            val current = folderOf[key]
            if (current == null || folder.ordinal > current.ordinal) folderOf[key] = folder
        }

        raw.forEach { add(it, kindOf(it.name, VaultFolder.RAW), VaultFolder.RAW) }
        processed.forEach { add(it, kindOf(it.name, VaultFolder.PROCESSED), VaultFolder.PROCESSED) }
        sealed.forEach { add(it, kindOf(it.name, VaultFolder.SEALED), VaultFolder.SEALED) }
        findings.forEach { add(it, VaultArtifact.Kind.FINDINGS, VaultFolder.SEALED) }
        certificates.forEach { add(it, VaultArtifact.Kind.SEAL_CERTIFICATE, VaultFolder.SEALED) }
        timestampProofs.forEach { add(it, VaultArtifact.Kind.TIMESTAMP_PROOF, VaultFolder.SEALED) }

        return linkedSets + sets.map { (key, artifacts) ->
            val sorted = artifacts.sortedBy { it.kind.ordinal }
            ScanSet(
                id = key,
                name = key,
                folder = folderOf[key] ?: VaultFolder.RAW,
                artifacts = sorted,
                linkNotes = listOf("Legacy filename grouping · document relationships were not recorded"),
                contradictionCount = contradictionsByRef[key] ?: 0,
                analysisKnown = contradictionsByRef.containsKey(key),
                sealReference = VaultLabels.sealRefFromName(sorted.joinToString(" ") { it.fileName }),
                passwordProtected = sorted.any { it.fileName.contains("sealed-protected", ignoreCase = true) },
                anchorLabel = VaultLabels.anchorLabel(
                    status = null,
                    proofSaved = sorted.any {
                        it.kind == VaultArtifact.Kind.TIMESTAMP_PROOF ||
                            it.kind == VaultArtifact.Kind.ANCHOR_CERTIFICATE
                    }
                )
            )
        }
    }

    /** Strips the suffixes a scan appends, so all three artifacts share a key. */
    fun baseName(fileName: String): String {
        var stem = fileName.substringBeforeLast('.', fileName)
        val suffixes = listOf(
            "-seal-certificate-PRIVATE-do-not-share",
            "-anchor-certificate",
            "-seal-certificate",
            "-sealed-protected",
            "-sealed",
            "_sealed",
            "_findings"
        )
        suffixes.forEach { suffix ->
            if (stem.endsWith(suffix, ignoreCase = true)) stem = stem.dropLast(suffix.length)
        }
        stem = stem
            .replace(Regex("_report(?:_\\d+)?$"), "")
            .removeSuffix("_report")
            .replace(Regex("(?i)-VO-[A-Za-z0-9-]+$"), "")
        return stem.trim().trim('-', '_')
    }

    private fun kindOf(fileName: String, folder: VaultFolder): VaultArtifact.Kind {
        val lower = fileName.lowercase()
        return when {
            lower.contains("private-do-not-share") -> VaultArtifact.Kind.PRIVATE_CERTIFICATE
            lower.contains("anchor-certificate") -> VaultArtifact.Kind.ANCHOR_CERTIFICATE
            lower.contains("seal-certificate") -> VaultArtifact.Kind.SEAL_CERTIFICATE
            lower.endsWith(".json") && lower.contains("finding") -> VaultArtifact.Kind.FINDINGS
            lower.endsWith(".json") && lower.startsWith("seal_") -> VaultArtifact.Kind.SEAL_CERTIFICATE
            lower.endsWith(".ots") -> VaultArtifact.Kind.TIMESTAMP_PROOF
            lower.contains("report") -> VaultArtifact.Kind.REPORT
            lower.contains("sealed") && lower.endsWith(".pdf") -> VaultArtifact.Kind.SEALED_DOCUMENT
            lower.endsWith(".pdf") && folder == VaultFolder.SEALED -> VaultArtifact.Kind.SEALED_DOCUMENT
            lower.endsWith(".pdf") || lower.endsWith(".txt") -> VaultArtifact.Kind.ORIGINAL
            else -> VaultArtifact.Kind.OTHER
        }
    }
}

/** Readable vault titles and search. File names on disk stay unchanged. */
object VaultLabels {
    private val whenFormat =
        DateTimeFormatter.ofPattern("d MMM yyyy, HH:mm 'UTC'", Locale.US).withZone(ZoneOffset.UTC)

    fun anchorLabel(status: OtsStatus?, proofSaved: Boolean): String? = when (status) {
        OtsStatus.CONFIRMED -> "Anchored, block confirmed"
        OtsStatus.PENDING -> "Anchored to Bitcoin"
        OtsStatus.OFFLINE -> "Anchor offline"
        OtsStatus.FAILED -> "Anchor not submitted"
        null -> if (proofSaved) "Timestamp proof saved" else null
    }

    fun sealRefFromName(name: String): String? =
        Regex("VO-[A-Za-z0-9]{6,}").find(name)?.value

    fun titleFromSource(sourceName: String): String {
        val leaf = sourceName.substringAfterLast('/').substringAfterLast('\\')
        var stem = leaf.replace(Regex("(?i)\\.pdf$"), "")
        val suffixes = listOf(
            "-seal-certificate-PRIVATE-do-not-share",
            "-anchor-certificate",
            "-seal-certificate",
            "-sealed-protected",
            "-sealed"
        )
        suffixes.forEach { suffix ->
            if (stem.endsWith(suffix, ignoreCase = true)) stem = stem.dropLast(suffix.length)
        }
        stem = stem
            .replace(Regex("(?i)[-_]sealed[-_](?:protected[-_])?[A-Za-z0-9._-]+[-_]\\d{10,}$"), "")
            .replace(Regex("(?i)[-_]forensic[-_]report.*$"), "")
            .replace(Regex("(?i)-VO-[A-Za-z0-9-]+$"), "")
            .replace('_', ' ')
            .replace(Regex("\\s+"), " ")
            .trim(' ', '-', '.')
        val title = stem.ifBlank { "Document" }
        return title.replaceFirstChar { if (it.isLowerCase()) it.titlecase(Locale.US) else it.toString() }
    }

    fun typeLabel(set: ScanSet): String = when {
        set.artifacts.any { it.kind == VaultArtifact.Kind.REPORT } -> "Forensic report"
        set.artifacts.any { it.kind == VaultArtifact.Kind.SEALED_DOCUMENT } -> "Sealed document"
        set.artifacts.any {
            it.kind == VaultArtifact.Kind.SEAL_CERTIFICATE ||
                it.kind == VaultArtifact.Kind.PRIVATE_CERTIFICATE ||
                it.kind == VaultArtifact.Kind.ANCHOR_CERTIFICATE
        } -> "Certificate"
        set.artifacts.any { it.kind == VaultArtifact.Kind.TIMESTAMP_PROOF } -> "Timestamp proof"
        set.folder == VaultFolder.RAW -> "Evidence"
        else -> "Document"
    }

    fun formatWhen(raw: String): String {
        if (raw.isBlank()) return ""
        val instant = runCatching { Instant.parse(raw) }.getOrNull() ?: return raw
        return whenFormat.format(instant)
    }

    fun headline(set: ScanSet): String {
        val parts = listOfNotNull(
            titleFromSource(set.name),
            typeLabel(set),
            formatWhen(set.timestamp).takeIf { it.isNotBlank() },
            set.sealReference?.takeIf { it.isNotBlank() }
        )
        return parts.joinToString(" · ")
    }

    fun matches(set: ScanSet, query: String): Boolean {
        val terms = query.trim().lowercase().split(Regex("\\s+")).filter { it.isNotEmpty() }
        if (terms.isEmpty()) return true
        val haystack = buildList {
            add(set.name)
            add(headline(set))
            add(set.statusLabel)
            add(set.sealReference.orEmpty())
            add(set.anchorLabel.orEmpty())
            set.artifacts.forEach {
                add(it.fileName)
                add(it.kind.label)
            }
        }.joinToString(" ").lowercase()
        return terms.all { haystack.contains(it) }
    }
}
