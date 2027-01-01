package com.verumomnis.forensic

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Color
import androidx.test.core.app.ApplicationProvider
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import com.tom_roush.pdfbox.pdmodel.graphics.image.LosslessFactory
import com.tom_roush.pdfbox.pdmodel.graphics.image.PDImageXObject
import com.tom_roush.pdfbox.text.PDFTextStripper
import com.verumomnis.forensic.engine.PdfOcrExtractor
import com.verumomnis.forensic.engine.PdfOcrPages
import com.verumomnis.forensic.engine.PictureArea
import com.verumomnis.forensic.model.PageReadStatus
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream

/** Real PDFs through the real parser; only the recognition is a stand-in. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class PdfPicturesInRealPdfTest {
    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val asked = mutableListOf<Pair<Int, PictureArea>>()

    @Before fun setUp() = PDFBoxResourceLoader.init(app)

    private fun image(doc: PDDocument, shade: Int): PDImageXObject {
        val bitmap = Bitmap.createBitmap(300, 200, Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(Color.rgb(shade, shade, 255 - shade))
        return LosslessFactory.createFromImage(doc, bitmap)
    }

    private fun PDPageContentStream.line(text: String, x: Float, y: Float) {
        beginText(); setFont(PDType1Font.HELVETICA, 10f); newLineAtOffset(x, y); showText(text); endText()
    }

    private fun pdf(draw: (PDDocument) -> Unit): ByteArray = PDDocument().use { doc ->
        draw(doc)
        ByteArrayOutputStream().also { doc.save(it) }.toByteArray()
    }

    private fun PDDocument.page(rotation: Int = 0, crop: PDRectangle? = null, draw: PDPageContentStream.() -> Unit) {
        val page = PDPage(PDRectangle(600f, 800f)).apply { this.rotation = rotation; crop?.let { cropBox = it } }
        addPage(page)
        PDPageContentStream(this, page).use { it.draw() }
    }

    private fun extract(bytes: ByteArray) = PdfOcrExtractor(app).apply {
        ocrSource = {
            object : PdfOcrPages {
                override val pageCount = PDDocument.load(bytes).use { it.numberOfPages }
                override fun recognise(index: Int): String = error("the whole page is not needed")
                override fun recognisePicture(index: Int, picture: PictureArea): String {
                    asked += index to picture
                    return "Words in the picture."
                }
                override fun close() {}
            }
        }
    }.extractWithCoverage(bytes)

    private val typed = "A typed page with quite enough words of its own to be read as text."

    @Test fun aPictureUnderTypedTextIsFoundWhereItStandsAndTextOverAPictureMeansItWasRead() {
        val bytes = pdf { doc ->
            doc.page { line(typed, 50f, 750f); drawImage(image(doc, 10), 60f, 80f, 300f, 400f) }
            doc.page { drawImage(image(doc, 20), 60f, 80f, 500f, 600f); line("Recognised: $typed", 80f, 500f) }
            doc.page { line(typed, 50f, 750f); drawImage(image(doc, 30), 50f, 50f, 40f, 30f) }
        }
        val result = extract(bytes)
        val (index, area) = asked.single()
        assertEquals(0, index)
        assertEquals(0.1f, area.left, 0.001f)
        assertEquals(0.6f, area.right, 0.001f)
        assertEquals(0.4f, area.top, 0.001f)
        assertEquals(0.9f, area.bottom, 0.001f)
        assertEquals("$typed\n\nWords in the picture.", result.coverage.pages[0].extractedText)
        assertEquals("Recognised: $typed", result.coverage.pages[1].extractedText)
        assertFalse(result.coverage.incomplete)
    }

    @Test fun aTurnedAndCroppedPageGivesThePlaceAsItIsShown() {
        val bytes = pdf { doc ->
            doc.page(rotation = 90) { line(typed, 50f, 750f); drawImage(image(doc, 10), 0f, 0f, 300f, 200f) }
            doc.page(crop = PDRectangle(100f, 100f, 400f, 400f)) { line(typed, 110f, 480f); drawImage(image(doc, 20), 100f, 100f, 200f, 100f) }
            doc.page(rotation = 270) { line(typed, 50f, 750f); drawImage(image(doc, 30), 0f, 0f, 300f, 200f) }
        }
        extract(bytes)
        fun sides(i: Int) = asked.first { it.first == i }.second.let { listOf(it.left, it.top, it.right, it.bottom).map { v -> Math.round(v * 100) } }
        assertEquals(listOf(0, 0, 25, 50), sides(0))
        assertEquals(listOf(0, 75, 50, 100), sides(1))
        assertEquals(listOf(75, 50, 100, 100), sides(2))
    }

    @Test fun aScannedPageWithAStampedFooterIsRead() {
        val footer = "Confidential - Registry Case #4711 - not for public use"
        val bytes = pdf { doc ->
            repeat(3) { i -> doc.page { line("$typed Part $i.", 50f, 750f); line("And a second typed line.", 50f, 700f); line(footer, 150f, 20f) } }
            doc.page { drawImage(image(doc, 40), 0f, 0f, 600f, 800f); line(footer, 150f, 20f) }
            doc.page { line(footer, 150f, 20f) }
        }
        val pages = extract(bytes).coverage.pages
        assertEquals(listOf(3), asked.map { it.first })
        assertEquals(PageReadStatus.OCR, pages[3].status)
        assertTrue("Words in the picture." in pages[3].extractedText!!)
        assertEquals(PageReadStatus.TEXT_LAYER, pages[4].status)
    }

    @Test fun aPageStoredInStripsIsOnePictureAndTwoOfOneSizeAreNotTakenForEachOther() {
        val bytes = pdf { doc ->
            doc.page { (0..3).forEach { i -> drawImage(image(doc, 50 + i), 0f, 600f - 200f * i, 600f, 200f) } }
            doc.page { line(typed, 50f, 750f); drawImage(image(doc, 90), 60f, 80f, 300f, 200f) }
            doc.page { line(typed, 50f, 750f); drawImage(image(doc, 91), 60f, 80f, 300f, 200f) }
            doc.page { line(typed, 50f, 750f); drawImage(image(doc, 91), 60f, 80f, 300f, 200f) }
        }
        val areas = PDDocument.load(bytes).use { com.verumomnis.forensic.engine.PdfPagePictures.on(it.getPage(0)) }
        assertEquals(1f, areas.single().bottom, 0.001f)
        assertEquals(800, areas.single().pixelHeight)
        PdfOcrExtractor(app).apply {
            ocrSource = { object : PdfOcrPages {
                override val pageCount = 4
                override fun recognise(index: Int) = "The scanned page."
                override fun recognisePicture(index: Int, picture: PictureArea): String { asked += index to picture; return "Words." }
                override fun close() {}
            } }
        }.extractWithCoverage(bytes)
        assertEquals(listOf(1, 2), asked.map { it.first })
    }

    @Test fun aPictureWrittenIntoThePageAndOneInsideAFormAreFound() {
        val bytes = pdf { doc ->
            doc.page {
                line(typed, 50f, 750f)
                drawImage(com.tom_roush.pdfbox.pdmodel.graphics.image.PDInlineImage(
                    com.tom_roush.pdfbox.cos.COSDictionary().apply {
                        setInt(com.tom_roush.pdfbox.cos.COSName.W, 100); setInt(com.tom_roush.pdfbox.cos.COSName.H, 100)
                        setInt(com.tom_roush.pdfbox.cos.COSName.BPC, 8); setItem(com.tom_roush.pdfbox.cos.COSName.CS, com.tom_roush.pdfbox.cos.COSName.G)
                    }, ByteArray(10000) { 7 }, com.tom_roush.pdfbox.pdmodel.PDResources()), 60f, 80f, 300f, 400f)
            }
        }
        extract(bytes)
        assertEquals(0.6f, asked.single().second.right, 0.001f)
    }

    @Test fun aPageWhoseDrawingBreaksOffIsNotCalledRead() {
        val bytes = pdf { doc ->
            doc.page { line(typed, 50f, 750f) }
            val form = com.tom_roush.pdfbox.pdmodel.graphics.form.PDFormXObject(doc)
            form.resources = com.tom_roush.pdfbox.pdmodel.PDResources().apply { add(image(doc, 20)) }
            // Draws itself for ever, so the picture inside is never reached.
            val self = form.resources.add(form)
            form.bBox = PDRectangle(600f, 800f)
            form.contentStream.createOutputStream().use { it.write("/${self.name} Do".toByteArray()) }
            val page = doc.getPage(0)
            PDPageContentStream(doc, page, PDPageContentStream.AppendMode.APPEND, true).use { it.drawForm(form) }
        }
        val page = extract(bytes).coverage.pages.single()
        assertTrue(page.picturesUnread > 0)
        assertEquals(typed, page.extractedText)
    }

    @Test fun theRenderedStripShowsThePictureAndNothingElse() {
        val area = PictureArea(0.1f, 0.4f, 0.6f, 0.9f, 1000, 1500, "a")
        val corners = floatArrayOf(60f, 320f, 360f, 720f)
        PdfOcrExtractor.placing(area, 600, 800, 3f, 0).mapPoints(corners)
        assertArrayEquals(floatArrayOf(0f, 0f, 900f, 1200f), corners, 0.01f)
        val second = floatArrayOf(60f, 320f + 100f)
        PdfOcrExtractor.placing(area, 600, 800, 3f, 300).mapPoints(second)
        assertArrayEquals(floatArrayOf(0f, 0f), second, 0.01f)
    }

    @Test fun theTypedTextItselfIsUnchanged() {
        val bytes = pdf { doc -> doc.page { line(typed, 50f, 750f); line("Second  line, with two columns", 50f, 720f); line("here", 400f, 720f) } }
        val plain = PDDocument.load(bytes).use { PDFTextStripper().getText(it).trim() }
        assertEquals(plain, extract(bytes).text)
    }
}
