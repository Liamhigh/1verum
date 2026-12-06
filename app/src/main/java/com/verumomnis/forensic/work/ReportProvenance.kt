package com.verumomnis.forensic.work

import com.verumomnis.forensic.model.LinkedDocumentRecord
import com.verumomnis.forensic.model.OtsStatus
import com.verumomnis.forensic.seal.PresealedDocumentCheck
import java.time.Instant

/**
 * Plain-language provenance lines tying a forensic report to the exact sealed
 * document it analysed. They are rendered inside the sealed report body, so a
 * report cannot later be presented as covering a different file or an earlier
 * time than the one recorded here.
 */
object ReportProvenance {

    fun lines(
        link: LinkedDocumentRecord,
        analysedSha512: String,
        reportTime: Instant,
        pageSealReferences: List<PresealedDocumentCheck.PageSealReference> = emptyList(),
        earlierReportReferences: List<String> = emptyList()
    ): List<String> = buildList {
        add("Source file: ${link.sourceName}")
        if (link.sourceAlreadySealed) {
            add("The submitted file was already a Verum Omnis sealed document" +
                (link.sealId?.let { " (seal $it)" } ?: "") +
                ". It was verified as the original sealed file and was NOT sealed again.")
            link.sealCheckBasis?.let { add("Seal verification: $it") }
            add("Analysed file SHA-512 (the sealed original): $analysedSha512")
        } else {
            add("Analysed content SHA-512 (original file before sealing): $analysedSha512")
            if (link.sealId != null || link.sealedSha512 != null) {
                add("Sealed once on this device as seal ${link.sealId ?: "(ID not recorded)"}" +
                    (link.sealedAt?.let { " at $it (device clock)" } ?: "") + ".")
            }
            link.sealedSha512?.let { add("Sealed PDF SHA-512: $it") }
            add("The analysed pages are the same content as the sealed PDF; the seal adds only the watermark, QR code and footers, which are excluded from analysis.")
        }
        if (link.earlierSealIds.isNotEmpty()) {
            add("Earlier Verum Omnis seal(s) detected in this file: ${link.earlierSealIds.joinToString(", ")}. " +
                "They do not cover this file as a whole.")
            link.sealCheckBasis?.takeIf { !link.sourceAlreadySealed }?.let { add("Seal check: $it") }
        }
        pageSealReferences.forEach { ref ->
            add("Sealed material printed in this file: seal ${ref.sealId} on page(s) ${formatPages(ref.pages)}. " +
                "Verify that sealed document separately on the Verification Hub.")
        }
        when (link.timestampSubmission) {
            OtsStatus.PENDING -> add("Seal fingerprint submitted to OpenTimestamps; Bitcoin confirmation pending.")
            OtsStatus.CONFIRMED -> add("Seal fingerprint has an OpenTimestamps proof recorded.")
            null -> Unit
            else -> add("No usable OpenTimestamps proof was obtained for the seal.")
        }
        if (earlierReportReferences.isNotEmpty()) {
            add("Earlier forensic report(s) on this document, kept unchanged: ${earlierReportReferences.joinToString(", ")}.")
        }
        add("Report generated: $reportTime (device clock at the time of this analysis). " +
            "This report time is not an external timestamp; the report fingerprint is submitted to OpenTimestamps separately.")
    }

    internal fun formatPages(pages: List<Int>): String {
        if (pages.isEmpty()) return "-"
        val ranges = mutableListOf<String>()
        var start = pages.first()
        var prev = start
        for (p in pages.drop(1) + Int.MIN_VALUE) {
            if (p == prev + 1) { prev = p; continue }
            ranges += if (start == prev) "$start" else "$start–$prev"
            start = p
            prev = p
        }
        return ranges.joinToString(", ")
    }
}
