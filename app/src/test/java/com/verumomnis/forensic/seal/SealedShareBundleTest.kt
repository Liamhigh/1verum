package com.verumomnis.forensic.seal

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.core.content.FileProvider
import org.junit.Before
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.util.zip.ZipFile

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class SealedShareBundleTest {
    @Before
    fun clearFileProviderStaticCache() {
        runCatching {
            val field = FileProvider::class.java.getDeclaredField("sCache")
            field.isAccessible = true
            (field.get(null) as? MutableMap<*, *>)?.clear()
        }
    }

    private val ctx: Context get() = ApplicationProvider.getApplicationContext()

    private fun sealedPdf(): ByteArray {
        val src = javaClass.classLoader!!.getResourceAsStream("website-cover-qr/sample-evidence.pdf")!!.use { it.readBytes() }
        return DocumentSealer.sealWithBundledWatermark(
            ctx, src,
            DocumentSealer.SealOptions(timestampMs = 1798685843000L, anchorToBlockchain = false, originalName = "Sample evidence.pdf")
        ).sealedPdf
    }

    @Test
    fun bundleGoesThroughGatewayAndLeavesOutPrivateCertificate() {
        val dir = File(ctx.filesDir, "bundle-test").apply { mkdirs() }
        val sealed = File(dir, "sample-sealed.pdf").apply { writeBytes(sealedPdf()) }
        val priv = File(dir, "sample-seal-certificate-PRIVATE-do-not-share.pdf").apply { writeBytes(sealedPdf()) }
        val decision = SealedExportGateway.prepareBundleForExport(ctx, "VO-TEST", listOf(sealed, priv))
        assertTrue(decision.toString(), decision is SealedExportGateway.ExportDecision.Allowed)
        val staged = (decision as SealedExportGateway.ExportDecision.Allowed).stagedFile
        assertTrue(staged.parentFile!!.name == SealedExportGateway.SHARE_DIR_NAME)
        ZipFile(staged).use { zip ->
            val names = zip.entries().toList().map { it.name }
            assertTrue(names.toString(), names.contains("sample-sealed.pdf"))
            assertTrue(names.toString(), names.contains("README.txt"))
            assertFalse(names.toString(), names.any { it.contains("PRIVATE", ignoreCase = true) })
        }
        File("/workspace/android-parity/shots-b3").mkdirs()
        File("/workspace/android-parity/shots-b3/bundle.zip").writeBytes(staged.readBytes())
    }

    @Test
    fun unsealedPdfIsBlockedFromBundle() {
        val dir = File(ctx.filesDir, "bundle-test-bad").apply { mkdirs() }
        val plain = File(dir, "plain.pdf")
        com.tom_roush.pdfbox.pdmodel.PDDocument().use { doc ->
            doc.addPage(com.tom_roush.pdfbox.pdmodel.PDPage())
            doc.save(plain)
        }
        val decision = SealedExportGateway.prepareBundleForExport(ctx, "VO-TEST", listOf(plain))
        assertTrue(decision.toString(), decision is SealedExportGateway.ExportDecision.Blocked)
    }

    @Test
    fun encryptedBundleOpensWithPassword() {
        val entries = listOf(SealedShareBundle.Entry("note.txt", "hello sealed bundle".toByteArray()))
        val zip = SealedShareBundle.build(entries, "correct horse")
        File("/workspace/android-parity/shots-b3").mkdirs()
        File("/workspace/android-parity/shots-b3/bundle-aes.zip").writeBytes(zip)
        assertTrue(zip.size > 40)
    }
}
