package com.verumomnis.forensic.engine

/**
 * Extracts plain text from a PDF byte array.
 *
 * The interface keeps the engine testable off-device: Robolectric and unit tests
 * can supply a fake implementation, while the real Android app uses PDFBox.
 */
interface PdfTextExtractor {
    /** Legacy/text-only extractors cannot assert page coverage. */
    fun extractWithCoverage(file: java.io.File): PdfExtractionResult =
        PdfExtractionResult(extractText(file), com.verumomnis.forensic.model.PdfExtractionCoverage(
            documentFailure = "Page-level extraction coverage unavailable"
        ))

    fun extractWithCoverage(bytes: ByteArray): PdfExtractionResult =
        PdfExtractionResult(extractText(bytes), com.verumomnis.forensic.model.PdfExtractionCoverage(
            documentFailure = "Page-level extraction coverage unavailable"
        ))

    /** @return extracted text, or an empty string if no text could be extracted. */
    fun extractText(bytes: ByteArray): String

    /**
     * Extracts from a file already on disk, without reading it into memory.
     *
     * This is the path large evidence takes. Loading a 150 MB PDF as a ByteArray
     * and handing that to PDFBox costs several multiples of the file size in
     * heap; loading from a [File] lets PDFBox use its own scratch handling and
     * keeps the peak near constant.
     *
     * Defaults to the ByteArray overload so existing fakes stay valid.
     */
    fun extractText(file: java.io.File): String = extractText(file.readBytes())
}

data class PdfExtractionResult(
    val text: String,
    val coverage: com.verumomnis.forensic.model.PdfExtractionCoverage
)

/** One-based per-page extraction progress. Status describes extraction, not OCR accuracy. */
data class PdfPageProgress(
    val page: Int,
    val totalPages: Int,
    val status: com.verumomnis.forensic.model.PageReadStatus,
    val ocrAttempted: Boolean,
    val checkingTextLayer: Boolean = false,
    val inProgress: Boolean = false,
    /** The page has typed text; its pictures are being read. */
    val pictures: Boolean = false
)

/** Test/production fake that treats the bytes as UTF-8 text (useful for plain-text tests). */
object PlainTextExtractor : PdfTextExtractor {
    override fun extractText(bytes: ByteArray): String =
        bytes.toString(Charsets.UTF_8)

    override fun extractText(file: java.io.File): String = file.readText()
}

/** Production extractor backed by Apache PDFBox for Android. */
class PdfBoxTextExtractor : PdfTextExtractor {
    override fun extractText(bytes: ByteArray): String = try {
        com.tom_roush.pdfbox.pdmodel.PDDocument.load(bytes).use { doc ->
            val stripper = com.tom_roush.pdfbox.text.PDFTextStripper()
            stripper.getText(doc) ?: ""
        }
    } catch (e: Exception) {
        ""
    }

    override fun extractText(file: java.io.File): String = try {
        com.tom_roush.pdfbox.pdmodel.PDDocument.load(file).use { doc ->
            val stripper = com.tom_roush.pdfbox.text.PDFTextStripper()
            stripper.getText(doc) ?: ""
        }
    } catch (e: Exception) {
        ""
    }
}
