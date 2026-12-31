package com.verumomnis.forensic.seal

import android.content.Context
import android.graphics.Bitmap
import androidx.test.core.app.ApplicationProvider
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.LuminanceSource
import com.google.zxing.MultiFormatReader
import com.google.zxing.common.HybridBinarizer
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotationLink
import com.tom_roush.pdfbox.rendering.PDFRenderer
import com.tom_roush.pdfbox.text.PDFTextStripper
import java.util.TimeZone
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Batch 1 parity: the Android front cover QR text must equal, byte for byte, the
 * text decoded from front covers sealed by the website (webdocsol main f3cc96c,
 * seal-document.html voCoverQrText / buildSealedPDF), sealing the same file
 * "Sample evidence.pdf" (SHA-512 693d9d10...392abf).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class CoverSealRecordTest {

    private val sha512 = "693d9d10bfc02be99cf622268c1b13702ef53ca0edff30ec5617f53fbcdf93aa" +
        "92187903f71202b1a361ec4574759ef0f13407de7bab850d97f3a1eae9392abf"
    private val jhb = TimeZone.getTimeZone("Africa/Johannesburg")

    private fun resource(name: String): ByteArray =
        javaClass.classLoader!!.getResourceAsStream("website-cover-qr/$name")!!.use { it.readBytes() }

    private fun websiteText(name: String) = String(resource(name), Charsets.UTF_8)

    @Test
    fun coverTextMatchesWebsitePrivateSample() {
        val text = CoverSealRecord.build(
            CoverSealRecord.Input(
                sealId = "VO-693D9D10BFC0",
                sealedAt = CoverSealRecord.formatSealedAt(1798685843000L, jhb),
                pages = 3,
                sha512 = sha512,
                sealType = "private"
            )
        )
        assertEquals(websiteText("cover-private.txt"), text)
    }

    @Test
    fun coverTextMatchesWebsiteOptInSample() {
        val text = CoverSealRecord.build(
            CoverSealRecord.Input(
                sealId = "VO-693D9D10BFC0",
                sealedAt = CoverSealRecord.formatSealedAt(1798685919000L, jhb),
                pages = 3,
                sha512 = sha512,
                optIn = true,
                gps = "-30.790123,30.420456",
                gpsAccuracyM = 12,
                device = "Linux x86_64|8|Africa/Johannesburg",
                identity = SealMetadataCodec.SealIdentity(n = "Test Sealer"),
                sealType = "private"
            )
        )
        assertEquals(websiteText("cover-optin.txt"), text)
    }

    @Test
    fun detailsStayOutUnlessOptedIn() {
        val text = CoverSealRecord.build(
            CoverSealRecord.Input(
                sealId = "VO-693D9D10BFC0",
                sealedAt = "x",
                pages = 3,
                sha512 = sha512,
                optIn = false,
                gps = "-30.790123,30.420456",
                gpsAccuracyM = 12,
                device = "Android|8|Africa/Johannesburg",
                identity = SealMetadataCodec.SealIdentity(n = "Test Sealer", e = "a@b.c"),
                sealType = "private"
            )
        )
        assertTrue(!text.contains("GPS") && !text.contains("Test Sealer") && !text.contains("Device"))
    }

    @Test
    fun pageCodeLinkMatchesWebsite() {
        assertEquals(
            "https://verumglobal.foundation/verify.html?h=693d9d10bfc02be99cf622268c1b1370&m=eyJzZWFsSWQiOiJWTy02OTNEOUQxMEJGQzAifQ%3D%3D",
            CoverSealRecord.pageCodeLink(sha512, "VO-693D9D10BFC0")
        )
    }

    @Test
    fun parserReadsWebsiteCoverCodesAndRejectsOthers() {
        val p = CoverSealRecord.parse(websiteText("cover-optin.txt"))
        assertNotNull(p)
        assertEquals("VO-693D9D10BFC0", p!!.sealId)
        assertEquals(sha512, p.sha512)
        assertEquals("3 (this cover is page 1)", p.pages)
        assertEquals("private (free tier)", p.sealType)
        assertEquals(
            "https://verumglobal.foundation/verify.html?h=693d9d10bfc02be99cf622268c1b1370&s=VO-693D9D10BFC0",
            p.verifyUrl
        )
        assertTrue(p.detailLines.any { it.startsWith("Sealer: Test Sealer") })
        assertNotNull(CoverSealRecord.parse(websiteText("cover-private.txt")))
        assertNull(CoverSealRecord.parse("https://verumglobal.foundation/verify.html?h=693d9d10bfc02be99cf622268c1b1370"))
        assertNull(CoverSealRecord.parse("hello world"))
        assertNull(CoverSealRecord.parse(null))
    }

    @Test
    fun parserNeverOffersAForeignLink() {
        val forged = websiteText("cover-private.txt").replace(
            "https://verumglobal.foundation/verify.html?h=", "https://evil.example/verify.html?h="
        )
        val p = CoverSealRecord.parse(forged)!!
        assertTrue(p.verifyUrl!!.startsWith("https://verumglobal.foundation/verify.html?h="))
    }

    private class BitmapSource(bmp: Bitmap) : LuminanceSource(bmp.width, bmp.height) {
        private val lum = ByteArray(bmp.width * bmp.height)
        init {
            val px = IntArray(bmp.width * bmp.height)
            bmp.getPixels(px, 0, bmp.width, 0, 0, bmp.width, bmp.height)
            for (i in px.indices) {
                val c = px[i]
                lum[i] = ((((c shr 16) and 0xff) + ((c shr 8) and 0xff) + (c and 0xff)) / 3).toByte()
            }
        }
        override fun getRow(y: Int, row: ByteArray?): ByteArray {
            val r = if (row == null || row.size < width) ByteArray(width) else row
            System.arraycopy(lum, y * width, r, 0, width)
            return r
        }
        override fun getMatrix(): ByteArray = lum
    }

    private fun decodeQr(bmp: Bitmap): String? = runCatching {
        MultiFormatReader().decode(
            BinaryBitmap(HybridBinarizer(BitmapSource(bmp))),
            mapOf(DecodeHintType.TRY_HARDER to true)
        ).text
    }.getOrNull()

    private fun sealSample(optIn: Boolean, password: String? = null): DocumentSealer.SealedDocument {
        val context = ApplicationProvider.getApplicationContext<Context>()
        return DocumentSealer.sealWithBundledWatermark(
            context,
            resource("sample-evidence.pdf"),
            DocumentSealer.SealOptions(
                timestampMs = 1798685843000L,
                sealType = "private",
                identity = SealMetadataCodec.SealIdentity(n = "Test Sealer"),
                gpsLat = "-30.790123",
                gpsLng = "30.420456",
                gpsAccuracyM = 12,
                device = "Linux x86_64|8|Africa/Johannesburg",
                password = password,
                includeIdentityAndGpsInQr = optIn,
                originalName = "Sample evidence.pdf",
                anchorToBlockchain = false,
                timeZone = jhb
            )
        )
    }

    @Test
    fun sealedPdfCarriesWebsiteCoverQrMarkerFooterAndLinks() {
        val sealed = sealSample(optIn = false)
        PDDocument.load(sealed.sealedPdf).use { doc ->
            assertEquals(3, doc.numberOfPages)
            val subject = doc.documentInformation.subject ?: ""
            assertTrue(subject, subject.endsWith("|OTS:DELIVERED-FILE-SHA256"))
            val coverText = PDFTextStripper().apply { startPage = 1; endPage = 1 }.getText(doc)
            assertTrue(coverText, coverText.contains("SEALED BUNDLE"))
            assertTrue(coverText, coverText.contains("31/12/2026 04:57:23 Africa/Johannesburg"))
            assertTrue(coverText, coverText.contains("3 (this cover is page 1)"))
            assertTrue(coverText, coverText.contains("not printed on a shareable cover"))
            assertTrue(coverText, !coverText.contains("Test Sealer"))
            val page2 = PDFTextStripper().apply { startPage = 2; endPage = 2 }.getText(doc)
            assertTrue(page2, page2.contains("anchored to the Bitcoin blockchain (confirmation normally takes a couple of hours)"))
            assertTrue(page2, page2.contains("page 2/3"))
            assertTrue(page2, page2.contains("scan the code or verify at"))

            val renderer = PDFRenderer(doc)
            val coverQr = decodeQr(renderer.renderImageWithDPI(0, 150f))
            assertEquals(websiteText("cover-private.txt"), coverQr)
            val full = renderer.renderImageWithDPI(1, 300f)
            val pageQr = decodeQr(full) ?: decodeQr(Bitmap.createBitmap(full, full.width / 2, 0, full.width / 2, full.height / 6))
            assertEquals(CoverSealRecord.pageCodeLink(sha512, sealed.sealId), pageQr)

            for (i in 0 until doc.numberOfPages) {
                val links = doc.getPage(i).annotations.filterIsInstance<PDAnnotationLink>()
                assertTrue("page " + (i + 1) + " links", links.isNotEmpty())
            }
        }
    }

    @Test
    fun sealedPdfOptInPrintsSealerDetailsAndCoverQrMatchesWebsite() {
        val sealed = sealSample(optIn = true)
        PDDocument.load(sealed.sealedPdf).use { doc ->
            val coverText = PDFTextStripper().apply { startPage = 1; endPage = 1 }.getText(doc)
            assertTrue(coverText, coverText.contains("Test Sealer"))
            assertTrue(coverText, coverText.contains("(accuracy 12m)"))
            val coverQr = decodeQr(PDFRenderer(doc).renderImageWithDPI(0, 150f))
            assertEquals(websiteText("cover-optin.txt").replace("04:58:39", "04:57:23"), coverQr)
        }
    }

    @Test
    fun passwordProtectedSealKeepsCoverInsideTheEncryptedFile() {
        val sealed = sealSample(optIn = false, password = "correct horse")
        assertTrue(sealed.passwordProtected)
        assertEquals(4, sealed.pageCount)
        PDDocument.load(sealed.sealedPdf, "correct horse").use { doc ->
            assertTrue(doc.isEncrypted)
            assertEquals(4, doc.numberOfPages)
            val coverQr = decodeQr(PDFRenderer(doc).renderImageWithDPI(0, 150f))
            assertNotNull(coverQr)
            assertTrue(coverQr!!, coverQr.contains("Pages: 4 (this cover is page 1)"))
        }
    }
}
