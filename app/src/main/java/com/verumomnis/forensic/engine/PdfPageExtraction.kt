package com.verumomnis.forensic.engine

import com.verumomnis.forensic.model.PageExtraction
import com.verumomnis.forensic.model.PageReadStatus
import com.verumomnis.forensic.model.PdfExtractionCoverage
import java.io.Closeable

/** Device OCR boundary; tests substitute recognition, not the PDF text-layer parser. */
internal interface PdfOcrPages : Closeable {
    val pageCount: Int
    fun recognise(index: Int): String
    /** Reads one picture at its own sharpness instead of the whole page. */
    fun recognisePicture(index: Int, picture: PictureArea): String = recognise(index)
}

/** Shared, deterministic merge policy. Null layers denote parsing failures, not blank pages. */
internal fun extractPdfPages(
    layers: List<String?>,
    pageCountKnown: Boolean,
    thinPageChars: Int,
    maxOcrPages: Int,
    onPageProgress: (PdfPageProgress) -> Unit = {},
    /** For each page, the pictures whose words are not in its text layer ([PdfPagePictures.toRead]). */
    pictures: List<List<PictureArea>> = emptyList(),
    maxPicturePages: Int = PdfOcrExtractor.DEFAULT_MAX_PICTURE_PAGES,
    openOcr: () -> PdfOcrPages
): PdfExtractionResult {
    require(thinPageChars >= 0 && maxOcrPages >= 0 && maxPicturePages >= 0)
    val text = mutableListOf<String>()
    val provenance = mutableListOf<PageExtraction>()
    var session: PdfOcrPages? = null
    var failure: String? = null
    var count: Int? = if (pageCountKnown) layers.size else null
    val needsOcr = !pageCountKnown || layers.any { !EvidenceTextQuality.hasSubstantiveTextLayer(it, thinPageChars) } ||
        maxPicturePages > 0 && pictures.any { it.isNotEmpty() }
    val repeated = RepeatedLines.of(layers)
    if (needsOcr) {
        try {
            session = openOcr()
            if (count != null && count != session.pageCount) failure = "PDF parser and renderer page counts disagree"
            count = maxOf(count ?: 0, session.pageCount)
        } catch (_: Exception) {
            failure = "PDF rendering or OCR initialisation failed"
        }
    }
    var attempts = 0
    var picturePages = 0
    // The same picture placed on several pages is read once.
    val readPictures = HashMap<String, String>()
    try {
        for (index in 0 until (count ?: 0)) {
            val layer = layers.getOrNull(index).orEmpty()
            var output = layer
            var attempted = false
            val toRead = if (EvidenceTextQuality.hasSubstantiveTextLayer(layer, thinPageChars)) pictures.getOrNull(index).orEmpty() else emptyList()
            var picturesRead = 0
            var pictureChars = 0
            val (status, reason) = when {
                toRead.isNotEmpty() -> {
                    val ocr = session
                    val words = mutableListOf<String>()
                    if (ocr != null && picturePages < maxPicturePages) {
                        picturePages++
                        attempted = true
                        onPageProgress(PdfPageProgress(
                            index + 1, count ?: 0, PageReadStatus.TEXT_LAYER, true, inProgress = true, pictures = true
                        ))
                        for (picture in toRead) {
                            val text = readPictures[picture.key] ?: try {
                                ocr.recognisePicture(index, picture).trim().also { readPictures[picture.key] = it }
                            } catch (_: Exception) { continue }
                            picturesRead++
                            if (EvidenceTextQuality.hasSubstantiveTextLayer(text, 1)) words += text
                        }
                    }
                    if (words.isNotEmpty()) {
                        val fromPictures = words.joinToString("\n\n")
                        pictureChars = fromPictures.length
                        output = "$layer\n\n$fromPictures"
                    }
                    pictureOutcome(
                        typed = EvidenceTextQuality.hasSubstantiveTextLayer(repeated.withoutRepeated(layer), thinPageChars),
                        unread = toRead.size - picturesRead, words = words.isNotEmpty(), attempted = attempted
                    )
                }
                EvidenceTextQuality.hasSubstantiveTextLayer(layer, thinPageChars) ->
                    PageReadStatus.TEXT_LAYER to "embedded_text"
                attempts >= maxOcrPages ->
                    PageReadStatus.SKIPPED to "ocr_page_limit"
                session == null ->
                    PageReadStatus.FAILED to "renderer_or_ocr_unavailable"
                else -> {
                    // Count failures too: broken pages must not defeat the OCR work cap.
                    attempts++
                    attempted = true
                    onPageProgress(PdfPageProgress(
                        index + 1, count ?: 0, PageReadStatus.OCR, true, inProgress = true
                    ))
                    try {
                        // A long screenshot shown small on its page cannot be read from a view of the whole page.
                        val long = pictures.getOrNull(index).orEmpty().takeIf { page -> page.any { it.isLong } }
                        val ocr = session
                        val recognised = (long?.joinToString("\n\n") { ocr.recognisePicture(index, it).trim() }?.takeIf { it.isNotBlank() }
                            ?: ocr.recognise(index)).trim()
                        if (recognised.isNotBlank()) output = recognised
                        if (!EvidenceTextQuality.hasSubstantiveTextLayer(recognised, 1))
                            PageReadStatus.UNREAD to if (recognised.isBlank()) "ocr_returned_no_text" else "ocr_returned_only_artifacts"
                        else {
                            output = recognised
                            PageReadStatus.OCR to "on_device_ocr"
                        }
                    } catch (_: Exception) {
                        PageReadStatus.FAILED to "page_render_or_ocr_failed"
                    }
                }
            }
            provenance += PageExtraction(
                page = index + 1,
                status = status,
                reason = reason,
                textLayerChars = layer.length,
                extractedChars = output.length,
                ocrAttempted = attempted,
                textLayerFailed = layers.getOrNull(index) == null,
                extractedText = output.takeIf { it.isNotBlank() },
                picturesToRead = toRead.size,
                picturesRead = picturesRead,
                pictureTextChars = pictureChars
            )
            onPageProgress(PdfPageProgress(index + 1, count ?: 0, status, attempted))
            text += if (status == PageReadStatus.OCR) "[OCR] $output" else output
        }
    } finally {
        try { session?.close() } catch (_: Exception) { /* Extraction result remains valid. */ }
    }
    return PdfExtractionResult(text.joinToString("\n").trim(), PdfExtractionCoverage(
        count, provenance, maxOcrPages, thinPageChars, failure
    ))
}

/**
 * What a page with pictures comes to. [typed] is false where its only typed text is a header or footer
 * repeated through the file: then the picture is the page, and it counts as read only if its words were.
 */
private fun pictureOutcome(typed: Boolean, unread: Int, words: Boolean, attempted: Boolean): Pair<PageReadStatus, String> = when {
    typed -> PageReadStatus.TEXT_LAYER to when {
        unread > 0 -> "embedded_text_but_a_picture_was_not_read"
        words -> "embedded_text_and_ocr_of_pictures"
        else -> "embedded_text_and_no_words_found_in_pictures"
    }
    words -> PageReadStatus.OCR to "on_device_ocr_of_pictures"
    !attempted -> PageReadStatus.SKIPPED to "picture_not_read"
    unread > 0 -> PageReadStatus.FAILED to "page_render_or_ocr_failed"
    else -> PageReadStatus.UNREAD to "ocr_returned_no_text"
}
