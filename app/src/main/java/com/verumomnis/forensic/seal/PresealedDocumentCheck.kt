package com.verumomnis.forensic.seal

import com.verumomnis.forensic.model.SealScanVerdict

/**
 * Decides, before sealing, whether a selected PDF is an already-sealed Verum
 * Omnis original.
 *
 * A verified original is never sealed again: resealing would give old content
 * a new seal time and make the record look later (or earlier) than it is. Only
 * two outcomes count as "verified original":
 *  - the exact file bytes match a sealed PDF already recorded in this vault; or
 *  - the VO-SEAL2 self-integrity check recomputes and matches the embedded hash.
 *
 * A file that names a seal in its own seal record and does not match it (edited,
 * saved again by another tool, or an older seal that cannot be checked) is not
 * sealed until the person says so: a quiet new seal would give an altered copy a
 * clean record. See [Outcome.namesSealItDoesNotMatch].
 *
 * A file that only shows seal footers on its pages (a combined bundle or a
 * print-out) is a NEW document. The earlier seal IDs are recorded so the report
 * can reference them without claiming they cover it.
 */
object PresealedDocumentCheck {

    enum class Status { NOT_SEALED, VERIFIED_ORIGINAL, CONTAINS_EARLIER_SEAL }

    data class Outcome(
        val status: Status,
        /** SHA-512 of the exact selected file bytes. */
        val fileSha512: String,
        val sealId: String? = null,
        /** Original pre-seal content hash carried by the seal, when present. */
        val originalContentSha512: String? = null,
        /** Seal IDs detected in the file that do not (or cannot be shown to) cover it. */
        val earlierSealIds: List<String> = emptyList(),
        /** Plain-language basis for the decision, suitable for the report. */
        val basis: String,
        /** True when the file's own seal record names a seal this file was not shown to match. */
        val namesSealItDoesNotMatch: Boolean = false,
        /** Said to the person after the file name, when [namesSealItDoesNotMatch]. */
        val copyNotice: String = ""
    )

    /**
     * @param knownSealedSha512 SHA-512 values of sealed PDFs already saved in this vault.
     */
    fun classify(bytes: ByteArray, knownSealedSha512: Set<String>): Outcome {
        val fileHash = SealHasher.sha512Hex(bytes)
        val known = knownSealedSha512.any { it.equals(fileHash, ignoreCase = true) }
        val scan = runCatching { SealVerifier.verifyWithQr(bytes, null) }.getOrNull()
        val sealId = scan?.seal?.sealId?.takeIf { it.isNotBlank() }
        val chain = scan?.seal?.chain.orEmpty()

        if (known) {
            return Outcome(
                status = Status.VERIFIED_ORIGINAL,
                fileSha512 = fileHash,
                sealId = sealId,
                originalContentSha512 = scan?.originalHash,
                basis = "Exact byte match to a sealed PDF already recorded in this device's Evidence Vault" +
                    (sealId?.let { " (seal $it)" } ?: "") + "."
            )
        }
        if (scan == null) return Outcome(Status.NOT_SEALED, fileHash, basis = "No Verum Omnis seal detected.")

        return when (scan.verdict) {
            SealScanVerdict.MATCH -> Outcome(
                status = Status.VERIFIED_ORIGINAL,
                fileSha512 = fileHash,
                sealId = sealId,
                originalContentSha512 = scan.originalHash,
                basis = "VO-SEAL2 self-integrity check passed: the sealed file's SHA-512 was recomputed and " +
                    "matches the hash embedded in seal ${sealId ?: "(unknown ID)"}. The file has not changed since sealing."
            )
            SealScanVerdict.NO_SEAL -> Outcome(Status.NOT_SEALED, fileHash, basis = "No Verum Omnis seal detected.")
            else -> Outcome(
                status = Status.CONTAINS_EARLIER_SEAL,
                fileSha512 = fileHash,
                earlierSealIds = (listOfNotNull(sealId) + chain).distinct(),
                namesSealItDoesNotMatch = scan.seal?.scheme != "footer",
                copyNotice = if (scan.verdict == SealScanVerdict.LEGACY) {
                    "carries an older seal${sealId?.let { " ($it)" }.orEmpty()} that cannot be checked against this file."
                } else {
                    "names seal ${sealId ?: "(number not readable)"} and does not match it. It may have been changed, " +
                        "or saved again by another app, since it was sealed."
                },
                basis = when (scan.verdict) {
                    SealScanVerdict.TAMPERED ->
                        "The file carries seal ${sealId ?: "(unknown ID)"}, but its bytes no longer match that seal. " +
                            "It is treated as a new document; the earlier seal does not cover this file."
                    SealScanVerdict.LEGACY ->
                        "The file carries legacy seal ${sealId ?: "(unknown ID)"}, which cannot prove this exact file is unchanged " +
                            "and it is not an exact copy of a sealed file in this vault. It is treated as a new document."
                    else ->
                        "The file contains Verum Omnis seal material (${sealId ?: "seal ID not readable"}) but no integrity check " +
                            "can show it is the unaltered sealed original — for example a combined bundle or a re-saved copy. " +
                            "It is treated as a new document; the earlier seal does not cover this file."
                }
            )
        }
    }

    private val FOOTER_SEAL_RE = Regex("""(?:Seal:\s*|VERUM\s+OMNIS\s+SEAL\s*\|\s*)(VO-[0-9A-Za-z-]{6,40})""", RegexOption.IGNORE_CASE)

    /** A seal ID printed in page text, with the 1-based pages where it appears. */
    data class PageSealReference(val sealId: String, val pages: List<Int>)

    /**
     * Find seal IDs printed on pages (e.g. footers of sealed documents that were
     * combined into a bundle). Excludes [ownSealIds] — the seal that covers this file.
     */
    fun findPageSealReferences(
        pages: List<Pair<Int, String>>,
        ownSealIds: Set<String> = emptySet()
    ): List<PageSealReference> {
        val byId = linkedMapOf<String, MutableSet<Int>>()
        pages.forEach { (page, text) ->
            FOOTER_SEAL_RE.findAll(text).forEach { match ->
                val id = match.groupValues[1].uppercase().trimEnd('-')
                if (ownSealIds.none { it.equals(id, ignoreCase = true) }) {
                    byId.getOrPut(id) { sortedSetOf() }.add(page)
                }
            }
        }
        return byId.map { (id, p) -> PageSealReference(id, p.sorted()) }
    }
}
