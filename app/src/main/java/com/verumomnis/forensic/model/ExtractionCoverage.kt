package com.verumomnis.forensic.model

import kotlinx.serialization.Serializable

/** Page numbers are one-based and always refer to the original PDF, not merged text. */
@Serializable
enum class PageReadStatus { TEXT_LAYER, OCR, UNREAD, FAILED, SKIPPED }

/** A derivative extraction, never a replacement for the source or an earlier report. */
@Serializable
data class PdfRetryAttempt(
    val id: String,
    val createdAt: String,
    val selectedPages: List<Int>,
    val parentAttemptId: String? = null,
    val priorReportReference: String? = null,
    /** Original page numbers whose OCR call finished during this attempt. */
    val processedPages: List<Int> = emptyList(),
    /** True when the user stopped this attempt before it finished normally. */
    val cancelled: Boolean = false
)

@Serializable
data class PageExtraction(
    val page: Int,
    val status: PageReadStatus,
    val reason: String,
    val textLayerChars: Int = 0,
    val extractedChars: Int = 0,
    val ocrAttempted: Boolean = false,
    val textLayerFailed: Boolean = false,
    /** Exact extracted text for this original page; null for legacy coverage records. */
    val extractedText: String? = null,
    /** Pictures on this page whose words are not in the text layer, and how many of them were read. */
    val picturesToRead: Int = 0,
    val picturesRead: Int = 0,
    /** Letters at the end of [extractedText] that came from those pictures. */
    val pictureTextChars: Int = 0,
    /** Read, and no words came back: a photograph, or words the recogniser could not make out. */
    val picturesWithoutWords: Int = 0,
    /** Not read by themselves: small, a background, part of a larger picture, or with typed text standing on them. */
    val picturesLeftOut: Int = 0
) {
    val picturesUnread: Int get() = (picturesToRead - picturesRead).coerceAtLeast(0)

    val textSource: String get() = when (status) {
        PageReadStatus.TEXT_LAYER -> if (pictureTextChars > 0) "Embedded PDF text, and on-device OCR of the pictures" else "Embedded PDF text"
        PageReadStatus.OCR -> "On-device OCR"
        else -> "No extracted text saved"
    }
}

@Serializable
data class PdfExtractionCoverage(
    /** Null means neither parser nor renderer could establish the page count. */
    val totalPages: Int? = null,
    val pages: List<PageExtraction> = emptyList(),
    val ocrPageLimit: Int = 200,
    val thinPageChars: Int = 30,
    val documentFailure: String? = null,
    val retryAttempt: PdfRetryAttempt? = null
) {
    val remainingPages: List<PageExtraction> get() = pages.filter {
        it.status == PageReadStatus.UNREAD || it.status == PageReadStatus.FAILED || it.status == PageReadStatus.SKIPPED || it.picturesUnread > 0
    }

    val incomplete: Boolean get() = documentFailure != null || totalPages == null || totalPages == 0 ||
        pages.size != totalPages || pages.any { it.status !in setOf(PageReadStatus.TEXT_LAYER, PageReadStatus.OCR) || it.picturesUnread > 0 }

    fun summary(): String = buildString {
        retryAttempt?.let {
            append("NEW OCR RETRY ATTEMPT ${it.id} at ${it.createdAt}; selected original pages: ${it.selectedPages.joinToString(", ")}. ")
            if (it.cancelled) {
                append("CANCELLED: OCR finished for ${it.processedPages.size} of ${it.selectedPages.size} selected page(s). ")
                val unprocessed = it.selectedPages.filterNot { page -> page in it.processedPages }
                if (unprocessed.isNotEmpty()) {
                    append("Unprocessed selected pages remain in their prior coverage state and were not read. ")
                } else {
                    append("All selected pages finished before cancellation; report generation was stopped. ")
                }
            }
            append("PDF-only derivative analysis; other case evidence was not re-analysed. Earlier sealed reports remain unchanged. ")
            it.priorReportReference?.let { ref -> append("Prior report: $ref. ") }
        }
        append(if (incomplete) "WARNING — incomplete PDF coverage. " else "PDF extraction coverage. ")
        append("Pages: ${totalPages ?: "unknown"}; ")
        append("text layer: ${pages.count { it.status == PageReadStatus.TEXT_LAYER }}; ")
        append("OCR: ${pages.count { it.status == PageReadStatus.OCR }}; ")
        append("unread: ${pages.count { it.status == PageReadStatus.UNREAD }}; ")
        append("failed: ${pages.count { it.status == PageReadStatus.FAILED }}; ")
        append("deliberately skipped: ${pages.count { it.status == PageReadStatus.SKIPPED }}. ")
        val picturePages = pages.filter { it.status == PageReadStatus.TEXT_LAYER && it.picturesRead > 0 }
        if (picturePages.isNotEmpty()) append("Pictures on ${picturePages.size} page(s) with typed text were also read by OCR. ")
        val unreadPictures = pages.filter { it.status == PageReadStatus.TEXT_LAYER && it.picturesUnread > 0 }.map { it.page }
        if (unreadPictures.isNotEmpty()) append("The typed text was read, but a picture was not, on page(s) ${unreadPictures.joinToString(", ")}. ")
        val noWords = pages.filter { it.status == PageReadStatus.TEXT_LAYER && it.picturesWithoutWords > 0 }.map { it.page }
        if (noWords.isNotEmpty()) append("OCR found no words in a picture on page(s) ${noWords.joinToString(", ")}; look at those pictures by eye. ")
        val leftOut = pages.count { it.picturesLeftOut > 0 }
        if (leftOut > 0) append("On $leftOut page(s) a picture was not read by itself because it is small, is a background, is part of a larger picture, or has typed text standing on it. ")
        documentFailure?.let { append("$it. ") }
        if (incomplete) append("Unread, failed, skipped or unknown pages were not fully analysed. A zero-indicator result is not a clean-content assurance. ")
        append("Results apply only to extracted text. OCR can omit or misread text, handwriting, tables and images; it is not proof of completeness or accuracy. ")
        append("OCR is attempted below $thinPageChars text-layer characters, repeated headers and footers not counted, and for each picture whose words are not in the text, at up to 200 dpi with a 2600-pixel dimension cap, and at most $ocrPageLimit page attempts per document (including failures). Review original pages manually.")
    }
}

@Serializable
data class DocumentExtractionCoverage(
    val evidenceId: String,
    val fileName: String,
    val sha512: String,
    val coverage: PdfExtractionCoverage,
    /** Monotonic per source hash, across both full re-imports and selective retries. */
    val revision: Int = 0,
    val recordedAt: String? = null,
    /** Independently persisted hashes of the exact page text later supplied to AI. */
    val pageTextSha512: Map<Int, String> = emptyMap()
)
