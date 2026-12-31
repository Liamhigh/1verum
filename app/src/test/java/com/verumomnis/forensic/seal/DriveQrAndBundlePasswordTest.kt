package com.verumomnis.forensic.seal

import android.content.Context
import android.graphics.Bitmap
import androidx.core.content.FileProvider
import androidx.test.core.app.ApplicationProvider
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.rendering.PDFRenderer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.io.FileOutputStream

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class DriveQrAndBundlePasswordTest {
    private val ctx: Context get() = ApplicationProvider.getApplicationContext()

    @Before
    fun clearFileProviderStaticCache() {
        runCatching {
            val field = FileProvider::class.java.getDeclaredField("sCache")
            field.isAccessible = true
            (field.get(null) as? MutableMap<*, *>)?.clear()
        }
    }

    @Test
    fun driveLinksAreRewrittenAndOtherHostsRejected() {
        val ok = DriveQrPage.parseDriveLink("See https://drive.google.com/file/d/1AbCdEfGhIjKlMnOp/view?usp=sharing")
        assertTrue(ok.error, ok.ok)
        assertEquals("https://drive.google.com/file/d/1AbCdEfGhIjKlMnOp/view", ok.url)
        assertFalse(DriveQrPage.parseDriveLink("https://evil-drive.google.com/file/d/1AbCdEfGhIjKlMnOp/view").ok)
        assertFalse(DriveQrPage.parseDriveLink("https://example.com/drive.google.com/file/d/1AbCdEfGhIjKlMnOp/view").ok)
        val pdf = DriveQrPage.build(ok.url, "Sample evidence.pdf")
        val out = File("/workspace/android-parity/shots-b3").apply { mkdirs() }
        File(out, "drive-qr-page.pdf").writeBytes(pdf)
        PDDocument.load(pdf).use {
            val bmp: Bitmap = PDFRenderer(it).renderImageWithDPI(0, 110f)
            FileOutputStream(File(out, "drive-qr-page.png")).use { o -> bmp.compress(Bitmap.CompressFormat.PNG, 100, o) }
        }
    }

    @Test
    fun wrongZipPasswordIsRejectedWhenThePdfCanBeOpened() {
        val src = javaClass.classLoader!!.getResourceAsStream("website-cover-qr/sample-evidence.pdf")!!.use { it.readBytes() }
        val sealed = DocumentSealer.sealWithBundledWatermark(
            ctx, src,
            DocumentSealer.SealOptions(
                timestampMs = 1798685843000L,
                anchorToBlockchain = false,
                originalName = "Sample evidence.pdf",
                password = "correct horse"
            )
        ).sealedPdf
        val dir = File(ctx.filesDir, "pw-bundle").apply { mkdirs() }
        val file = File(dir, "sample-sealed-protected.pdf").apply { writeBytes(sealed) }
        val bad = SealedExportGateway.prepareBundleForExport(ctx, "VO-PW", listOf(file), "wrong password")
        assertTrue(bad.toString(), bad is SealedExportGateway.ExportDecision.Blocked)
        val good = SealedExportGateway.prepareBundleForExport(ctx, "VO-PW", listOf(file), "correct horse")
        assertTrue(good.toString(), good is SealedExportGateway.ExportDecision.Allowed)
    }

    @Test
    fun otsTextCopyIsAcceptedOnlyWhenItIsAReceipt() {
        val proof = javaClass.classLoader!!.getResourceAsStream("ots/v2-confirmed.ots")!!.use { it.readBytes() }
        val dir = File(ctx.cacheDir, "ots-text").apply { mkdirs() }
        val good = File(dir, "receipt.ots.txt").apply { writeBytes(proof) }
        val allowed = SealedExportGateway.prepareForExport(ctx, good)
        assertTrue(allowed.toString(), allowed is SealedExportGateway.ExportDecision.Allowed)
        assertTrue((allowed as SealedExportGateway.ExportDecision.Allowed).stagedFile.name.endsWith(".ots.txt"))
        val bad = File(dir, "notes.ots.txt").apply { writeText("not a receipt") }
        val blocked = SealedExportGateway.prepareForExport(ctx, bad)
        assertTrue(blocked.toString(), blocked is SealedExportGateway.ExportDecision.Blocked)
    }
}
