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
    /** For each page, how many pictures [PdfPagePictures.toRead] left out. */
    picturesLeftOut: List<Int> = emptyList(),
    maxPictures: Int = PdfOcrExtractor.DEFAULT_MAX_PICTURES,
    /** What [RepeatedLines.stamps] found laid over the pages. */
    stamps: Set<String> = emptySet(),
    openOcr: () -> PdfOcrPages
): PdfExtractionResult {
    require(thinPageChars >= 0 && maxOcrPages >= 0 && maxPictures >= 0)
    val text = mutableListOf<String>()
    val provenance = mutableListOf<PageExtraction>()
    var session: PdfOcrPages? = null
    var failure: String? = null
    var count: Int? = if (pageCountKnown) layers.size else null
    val needsOcr = !pageCountKnown || layers.any { !EvidenceTextQuality.hasSubstantiveTextLayer(it, thinPageChars) } ||
        maxPictures > 0 && pictures.any { it.isNotEmpty() }
    val repeated = RepeatedLines.of(layers, stamps)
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
    var recognised = 0
    // The same picture placed at the same size on several pages is read once.
    val readPictures = HashMap<String, String>()
    try {
        for (index in 0 until (count ?: 0)) {
            val layer = layers.getOrNull(index).orEmpty()
            var output = layer
            var attempted = false
            val onPage = pictures.getOrNull(index).orEmpty()
            val ownText = EvidenceTextQuality.hasSubstantiveTextLayer(layer, thinPageChars)
            // A scan under nothing but a seal is read from its picture too: the limit on whole pages is for pages without any text.
            val sealedScan = !ownText && layer.trim().length >= thinPageChars && layer.lines().all { it.isBlank() || EvidenceTextQuality.isSealArtifact(it) || repeated.contains(it) } &&
                onPage.any { it.share >= FULL_PAGE }
            val toRead = if (ownText || sealedScan) onPage else emptyList()
            var picturesRead = 0
            var pictureChars = 0
            var withoutWords = 0
            val (status, reason) = when {
                toRead.isNotEmpty() -> {
                    val typed = EvidenceTextQuality.hasSubstantiveTextLayer(repeated.withoutRepeated(layer), thinPageChars)
                    val ocr = session
                    val words = mutableListOf<String>()
                    var onThisPage = 0
                    // Null where the picture could not be read, or the limit was reached.
                    fun read(recognise: (PdfOcrPages) -> String): String? {
                        if (ocr == null || recognised >= maxPictures || onThisPage >= PICTURES_PER_PAGE) return null
                        recognised++
                        onThisPage++
                        if (!attempted) onPageProgress(PdfPageProgress(
                            index + 1, count ?: 0, PageReadStatus.TEXT_LAYER, true, inProgress = true, pictures = true
                        ))
                        attempted = true
                        return try { recognise(ocr).trim() } catch (_: Exception) { null }
                    }
                    fun take(text: String?, pictures: Int) {
                        if (text == null) return
                        picturesRead += pictures
                        // On a scan, a stamp that is read back says nothing about the page under it.
                        val own = if (typed) text else text.lines().filterNot { repeated.contains(it) }.joinToString("\n")
                        if (EvidenceTextQuality.hasSubstantiveTextLayer(own, 1)) words += text else withoutWords += pictures
                    }
                    if (!typed && (toRead.size > PICTURES_PER_PAGE || toRead.any { it.lost })) {
                        // Nothing of its own is typed here, so a view of the whole page repeats nothing.
                        take(read { it.recognise(index) }, toRead.size)
                    } else for (picture in toRead) {
                        // Beside typed text a picture whose place is not known is named, not guessed at.
                        if (picture.lost) continue
                        val key = sizeKey(picture)
                        take(readPictures[key] ?: read { it.recognisePicture(index, picture) }
                            ?.also { if (it.isNotBlank()) readPictures[key] = it }, 1)
                    }
                    if (words.isNotEmpty()) {
                        val fromPictures = words.joinToString("\n\n")
                        pictureChars = fromPictures.length
                        output = "$layer\n\n$fromPictures"
                    }
                    pictureOutcome(
                        typed = typed,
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
                        val long = pictures.getOrNull(index).orEmpty().filterNot { it.lost }
                            .takeIf { page -> page.any { it.isLong } && page.size <= PICTURES_PER_PAGE }
                        val ocr = session
                        val recognised = long?.map { ocr.recognisePicture(index, it).trim() }?.filter { it.isNotBlank() }
                            ?.takeIf { it.isNotEmpty() }?.let { (listOf(layer.trim()) + it).filter(String::isNotBlank).joinToString("\n\n") }
                            ?: ocr.recognise(index).trim()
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
                pictureTextChars = pictureChars,
                picturesWithoutWords = withoutWords,
                picturesLeftOut = picturesLeftOut.getOrNull(index) ?: 0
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

/** More on one page than this is a page cut into tiles, or a sheet of icons. */
private const val PICTURES_PER_PAGE = 12

/** A picture that is the page, not one on it. */
private const val FULL_PAGE = 0.5f

/** The same bytes shown at another size can be read better or worse. */
private fun sizeKey(picture: PictureArea): String =
    "${picture.key} ${Math.round((picture.right - picture.left) * 50)} ${Math.round((picture.bottom - picture.top) * 50)}"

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
