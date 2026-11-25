package com.verumomnis.forensic.engine

import com.verumomnis.forensic.model.PageReadStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PdfPageExtractionProgressTest {
    @Test
    fun reportsProgressForTextPagesAndForOcrAfterEachOriginalPage() {
        val updates = mutableListOf<PdfPageProgress>()
        val result = extractPdfPages(
            layers = listOf("A sufficiently long embedded text layer for page one.", ""),
            pageCountKnown = true,
            thinPageChars = 30,
            maxOcrPages = 10,
            onPageProgress = updates::add,
            openOcr = {
                object : PdfOcrPages {
                    override val pageCount = 2
                    override fun recognise(index: Int) = "Recognised text on scanned page two."
                    override fun close() = Unit
                }
            }
        )

        assertEquals(
            listOf(
                PdfPageProgress(1, 2, PageReadStatus.TEXT_LAYER, ocrAttempted = false),
                PdfPageProgress(2, 2, PageReadStatus.OCR, ocrAttempted = true, inProgress = true),
                PdfPageProgress(2, 2, PageReadStatus.OCR, ocrAttempted = true)
            ),
            updates
        )
        assertTrue(result.text.contains("Recognised text on scanned page two."))
    }
}
