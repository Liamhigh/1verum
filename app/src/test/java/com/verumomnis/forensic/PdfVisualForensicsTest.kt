package com.verumomnis.forensic

import android.graphics.Color
import androidx.test.core.app.ApplicationProvider
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.cos.COSDictionary
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import com.tom_roush.pdfbox.pdmodel.graphics.image.PDImageXObject
import com.verumomnis.forensic.engine.DocumentForensicsBrain
import com.verumomnis.forensic.engine.EvidenceDocument
import com.verumomnis.forensic.engine.PdfStructuralForensics
import com.verumomnis.forensic.engine.PixelScreening
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import java.util.Calendar
import java.util.GregorianCalendar
import kotlin.random.Random

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class PdfVisualForensicsTest {
    @Before
    fun setUp() {
        PDFBoxResourceLoader.init(ApplicationProvider.getApplicationContext())
    }

    private fun tinyPng(): ByteArray = android.util.Base64.decode(
        "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mNk+M9QDwADhgGAWjR9awAAAABJRU5ErkJggg==",
        android.util.Base64.DEFAULT
    )

    private fun buildPdf(block: (PDDocument) -> Unit): ByteArray {
        val out = ByteArrayOutputStream()
        PDDocument().use { d ->
            block(d)
            d.save(out)
        }
        return out.toByteArray()
    }

    private fun addTextPage(doc: PDDocument, font: PDType1Font = PDType1Font.HELVETICA, text: String = "Contract payment term clause sample text"): PDPage {
        val page = PDPage(PDRectangle.A4)
        doc.addPage(page)
        PDPageContentStream(doc, page).use { cs ->
            cs.beginText()
            cs.setFont(font, 12f)
            cs.newLineAtOffset(50f, 750f)
            cs.showText(text)
            cs.endText()
        }
        return page
    }

    @Test
    fun structuralPassFlagsDateInversionGeometryFontImageAndNeverWordImage() {
        val bytes = buildPdf { doc ->
            val info = doc.documentInformation
            info.creator = "Photoshop 25.0"
            info.creationDate = GregorianCalendar(2026, Calendar.MARCH, 10)
            info.modificationDate = GregorianCalendar(2026, Calendar.MARCH, 1)
            addTextPage(doc, PDType1Font.HELVETICA)
            val p2 = PDPage(PDRectangle(300f, 300f))
            doc.addPage(p2)
            val img = PDImageXObject.createFromByteArray(doc, tinyPng(), "embedded")
            PDPageContentStream(doc, p2).use { cs ->
                cs.drawImage(img, 20f, 20f, 100f, 100f)
                cs.beginText()
                cs.setFont(PDType1Font.TIMES_ROMAN, 12f)
                cs.newLineAtOffset(20f, 200f)
                cs.showText("second page appended scan")
                cs.endText()
            }
            val names = COSDictionary()
            val embedded = COSDictionary()
            embedded.setItem(COSName.getPDFName("Names"), com.tom_roush.pdfbox.cos.COSArray().apply {
                add(com.tom_roush.pdfbox.cos.COSString("attached.pdf"))
                add(COSDictionary())
            })
            names.setItem(COSName.getPDFName("EmbeddedFiles"), embedded)
            doc.documentCatalog.cosObject.setItem(COSName.getPDFName("Names"), names)
        }
        val report = PdfStructuralForensics.analyzeBytes(bytes, "case-sample.pdf")
        assertTrue(report.readable)
        assertEquals(2, report.pageCount)
        assertTrue(report.signals.any { it.startsWith("METADATA_DATE_INVERSION:") && it.contains("case-sample.pdf") })
        assertTrue(report.signals.any { it.startsWith("CREATOR_TOOL_EDITOR_MARKER:") })
        assertTrue(report.signals.any { it.startsWith("PAGE_GEOMETRY_OUTLIER:") && it.contains("PDF page 2") })
        assertTrue(report.signals.any { it.startsWith("PAGE_FONT_SET_CHANGE:") && it.contains("PDF page 1") })
        assertTrue(report.signals.any { it.startsWith("IMAGE_EMBEDDED_IN_PDF:") && it.contains("PDF page 2") })
        assertTrue(report.signals.any { it.startsWith("PDF_EMBEDDED_FILES:") })
        assertTrue(report.summaryLines.any { it.contains("B2 STRUCTURAL COVERAGE") })
        assertFalse(report.signals.any { it.contains("%") })

        // Regression: the English word "image" in normal text must never produce IMAGE_EMBEDDED_IN_PDF.
        val plain = buildPdf { doc ->
            addTextPage(doc, text = "This paragraph mentions image evidence once in ordinary prose.")
        }
        val plainReport = PdfStructuralForensics.analyzeBytes(plain, "plain.pdf")
        assertFalse(plainReport.signals.any { it.startsWith("IMAGE_EMBEDDED_IN_PDF:") })
        val brainResult = DocumentForensicsBrain.analyze(
            listOf(
                EvidenceDocument(
                    evidenceId = "DOC1", fileName = "plain.pdf", type = "pdf",
                    text = "The word image appears in this sentence about an image.",
                    sha512 = "a".repeat(128), originalBytes = plain
                )
            )
        )
        assertFalse(brainResult.signals.any { it.startsWith("IMAGE_EMBEDDED_IN_PDF:") })
    }

    @Test
    fun embeddedImageDetectionIsRealAndSignalsAlwaysCarryExamineOriginalDisclaimer() {
        val bytes = buildPdf { doc ->
            val p = addTextPage(doc)
            val img = PDImageXObject.createFromByteArray(doc, tinyPng(), "stamp")
            PDPageContentStream(doc, p, PDPageContentStream.AppendMode.APPEND, true).use { cs -> cs.drawImage(img, 100f, 100f, 80f, 80f) }
        }
        val report = PdfStructuralForensics.analyzeBytes(bytes, "stamp.pdf")
        val imageSignals = report.signals.filter { it.startsWith("IMAGE_EMBEDDED_IN_PDF:") }
        assertTrue(imageSignals.isNotEmpty())
        assertTrue(imageSignals.all { it.contains("PDF page 1") && it.contains("visual observation") })
    }

    @Test
    fun pixelCopyMoveDetectsPastedPatchAndRejectsUniformPage() {
        val w = 320
        val h = 240
        val rnd = Random(7)
        val pixels = IntArray(w * h) { Color.rgb(245, 245, 245) }
        // Draw textured ink patch at (16,16) size 160x96 and duplicate it at (176,48) (dx=160, dy=32, multiples of 16).
        for (y in 0 until 96) {
            for (x in 0 until 160) {
                val ink = if (rnd.nextInt(100) < 35) rnd.nextInt(120) else 245
                pixels[(16 + y) * w + (16 + x)] = Color.rgb(ink, ink, ink)
            }
        }
        for (y in 0 until 96) {
            for (x in 0 until 160) {
                pixels[(48 + y) * w + (176 + x)] = pixels[(16 + y) * w + (16 + x)]
            }
        }
        assertTrue(PixelScreening.copyMoveCandidate(pixels, w, h))
        assertFalse(PixelScreening.copyMoveCandidate(IntArray(w * h) { Color.WHITE }, w, h))
    }

    @Test
    fun blockBoundaryAndOcrMismatchMetricsBehave() {
        val w = 128
        val h = 128
        val px = IntArray(w * h) { i ->
            val x = i % w
            val y = i / w
            val v = if (x % 8 == 0) 230 else 40 + ((y % 2) * 2)
            Color.rgb(v, v, v)
        }
        assertTrue(PixelScreening.elevatedBlockBoundaries(px, w, h) > 0)
        assertEquals(0, PixelScreening.elevatedBlockBoundaries(IntArray(w * h) { Color.WHITE }, w, h))

        val layer = "alpha bravo charlie delta echo foxtrot golf hotel india juliet kilo lima"
        val other = "zebra xylophone whisper velvet uniform tango sierra romeo quebec papa oscar november"
        assertTrue(PixelScreening.ocrTextLayerMismatch(layer, other))
        assertFalse(PixelScreening.ocrTextLayerMismatch(layer, layer))
    }

    @Test
    fun malformedPdfBytesReportUnparseableSignalWithoutThrowing() {
        val report = PdfStructuralForensics.analyzeBytes(ByteArray(64) { 65 }, "broken.pdf")
        assertFalse(report.readable)
        assertTrue(report.signals.first().startsWith("PDF_STRUCTURE_UNREADABLE:"))
    }
}
