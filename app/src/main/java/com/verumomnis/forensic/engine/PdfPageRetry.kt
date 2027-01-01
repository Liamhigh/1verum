package com.verumomnis.forensic.engine

import com.verumomnis.forensic.model.PageExtraction
import com.verumomnis.forensic.model.PageReadStatus
import com.verumomnis.forensic.model.PdfExtractionCoverage
import com.verumomnis.forensic.model.PdfRetryAttempt
import java.io.File

/** Finished attempts can still be unread/failed; this is not a count of verified readable pages. */
data class PdfRetryProgress(
    val completedPages: Int,
    val selectedPageTotal: Int,
    val currentOriginalPage: Int? = null
)

typealias PdfRetryExtraction = (
    File, PdfExtractionCoverage, PdfRetryAttempt, () -> Boolean, (PdfRetryProgress) -> Unit
) -> PdfExtractionResult

/** Strictly selected OCR: never reparses/relabels good pages or spends work on unselected pages. */
internal fun retryPdfPages(
    previous: PdfExtractionCoverage,
    attempt: PdfRetryAttempt,
    maxOcrPages: Int,
    isCancellationRequested: () -> Boolean = { false },
    onProgress: (PdfRetryProgress) -> Unit = {},
    openOcr: () -> PdfOcrPages
): PdfExtractionResult {
    val count = requireNotNull(previous.totalPages) { "Page count is unknown. Re-import the original PDF." }
    require(count > 0 && previous.pages.map { it.page }.sorted() == (1..count).toList()) {
        "Page coverage is missing or invalid. Re-import the original PDF."
    }
    val selected = attempt.selectedPages.toSet()
    require(selected.isNotEmpty() && selected.size == attempt.selectedPages.size)
    require(maxOcrPages in 1..PdfOcrExtractor.DEFAULT_MAX_OCR_PAGES && selected.size <= maxOcrPages) {
        "Select at most $maxOcrPages remaining pages per attempt."
    }
    require(previous.remainingPages.map { it.page }.containsAll(selected)) { "Only remaining pages can be retried." }
    require(previous.pages.none {
        it.extractedChars > 0 && it.extractedText == null
    }) { "Saved page text is unavailable. Re-import the original PDF before retrying." }

    onProgress(PdfRetryProgress(0, selected.size))
    var session: PdfOcrPages? = null
    var failure: String? = null
    var cancelled = isCancellationRequested()
    if (!cancelled) {
        try {
            session = openOcr()
            check(session.pageCount == count) { "PDF page counts disagree" }
            if (isCancellationRequested()) cancelled = true
        } catch (_: Exception) {
            try { session?.close() } catch (_: Exception) { }
            session = null
            failure = "PDF rendering or OCR initialisation failed, or page counts disagree"
        }
    }
    val pagesByNumber = previous.pages.associateBy { it.page }.toMutableMap()
    val processedPages = mutableListOf<Int>()
    try {
        for (page in previous.pages.sortedBy { it.page }) {
            if (page.page !in selected) continue
            if (cancelled || isCancellationRequested()) {
                cancelled = true
                break
            }
            val activeSession = session
            if (activeSession == null) {
                // Typed words that were read stay read; the picture is still named as unread.
                if (failure != null && !page.hasReadText) {
                    pagesByNumber[page.page] = page.copy(
                        status = PageReadStatus.FAILED,
                        reason = "retry_renderer_or_ocr_unavailable",
                        ocrAttempted = false
                    )
                }
                continue
            }
            onProgress(PdfRetryProgress(processedPages.size, selected.size, page.page))
            pagesByNumber[page.page] = try {
                val text = activeSession.recognise(page.page - 1).trim()
                if (page.hasReadText) withPictureWords(page, text) else if (text.isBlank()) page.copy(
                    status = PageReadStatus.UNREAD, reason = "retry_ocr_returned_no_text", ocrAttempted = true
                ) else page.copy(
                    status = PageReadStatus.OCR, reason = "on_device_ocr_retry",
                    extractedChars = text.length, extractedText = text, ocrAttempted = true,
                    // The whole page was read, its pictures with it.
                    picturesRead = page.picturesToRead, pictureTextChars = 0, picturesWithoutWords = 0
                )
            } catch (_: Exception) {
                if (page.hasReadText) page.copy(reason = "retry_page_render_or_ocr_failed", ocrAttempted = true)
                else page.copy(status = PageReadStatus.FAILED, reason = "retry_page_render_or_ocr_failed", ocrAttempted = true)
            }
            processedPages += page.page
            // Recognition has returned or failed; never advance while a page is in flight.
            onProgress(PdfRetryProgress(processedPages.size, selected.size))
            if (isCancellationRequested()) {
                cancelled = true
                break
            }
        }
    } finally {
        try { session?.close() } catch (_: Exception) { }
    }
    val pages = previous.pages.sortedBy { it.page }.map { pagesByNumber.getValue(it.page) }
    val coverage = previous.copy(
        pages = pages, ocrPageLimit = maxOcrPages,
        retryAttempt = attempt.copy(processedPages = processedPages, cancelled = cancelled),
        // Do not erase an unresolved parser/renderer disagreement from the original attempt.
        documentFailure = failure ?: previous.documentFailure
    )
    return PdfExtractionResult(pages.joinToString("\n") {
        val text = it.extractedText.orEmpty()
        if (it.status == PageReadStatus.OCR && text.isNotBlank()) "[OCR] $text" else text
    }.trim(), coverage)
}

/** The page is back only for a picture; what was read of it before is kept as it is. */
private val PageExtraction.hasReadText: Boolean
    get() = (status == PageReadStatus.TEXT_LAYER || status == PageReadStatus.OCR) && !extractedText.isNullOrBlank()

/** Adds the lines a view of the whole page gives beyond those the page has already. */
private fun withPictureWords(page: PageExtraction, text: String): PageExtraction {
    val before = page.extractedText.orEmpty()
    fun key(line: String) = line.lowercase().filter { it.isLetterOrDigit() }
    val known = key(before)
    val added = text.lines().filter { line -> key(line).let { it.isNotEmpty() && it !in known } }.joinToString("\n").trim()
    if (added.isEmpty()) return page.copy(reason = "retry_found_no_further_words_in_the_picture", ocrAttempted = true)
    val whole = "$before\n\n$added"
    return page.copy(
        reason = "embedded_text_and_ocr_retry_of_pictures", ocrAttempted = true, extractedText = whole, extractedChars = whole.length,
        picturesRead = page.picturesToRead,
        pictureTextChars = added.length + if (page.pictureTextChars > 0) page.pictureTextChars + 2 else 0
    )
}
