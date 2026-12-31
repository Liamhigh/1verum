package com.verumomnis.forensic.seal

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.text.PDFTextStripper
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class AudioSealTest {
    private val ctx: Context get() = ApplicationProvider.getApplicationContext()

    @Test
    fun audioIsSealedUnchangedAndCertificateNamesItsHash() {
        val audio = "voice-note-bytes".toByteArray()
        val item = AudioSeal.sealOne(ctx, "note.opus", audio, 1_767_000_000_000L, anchor = false)
        assertTrue(item.bytes.contentEquals(audio))
        assertEquals(SealHasher.sha512Hex(audio), item.sha512)
        assertEquals("VO-" + item.sha512.take(12).uppercase(), item.sealId)
        val text = PDDocument.load(item.certificate).use { PDFTextStripper().getText(it) }
        assertTrue(text.replace(" ", "").replace("\n", "").contains(item.sha512.take(32)))
    }

    @Test
    fun photoPageRecordsOriginalHash() {
        val png = android.util.Base64.decode(
            "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mP8z8BQDwAEhQGAhKmMIQAAAABJRU5ErkJggg==",
            android.util.Base64.DEFAULT
        )
        val pdf = AudioSeal.photoToPdf("shot.png", png)
        val text = PDDocument.load(pdf).use { PDFTextStripper().getText(it) }
        assertTrue(text.contains("Original file SHA-512"))
        assertTrue(text.replace(" ", "").contains(SealHasher.sha512Hex(png).take(20)))
    }

    @Test
    fun gatewayAllowsAudioOnlyWithItsCertificate() {
        val audio = ByteArray(32) { it.toByte() }
        val item = AudioSeal.sealOne(ctx, "clip.m4a", audio, 1_767_000_000_000L, anchor = false)
        val dir = File(ctx.cacheDir, "audio-test").apply { mkdirs() }
        val original = File(dir, "clip.m4a").apply { writeBytes(audio) }
        val cert = File(dir, "clip-" + item.sealId + "-seal-certificate.pdf").apply { writeBytes(item.certificate) }
        val alone = SealedExportGateway.prepareBundleForExport(ctx, item.sealId, listOf(original))
        assertTrue(alone is SealedExportGateway.ExportDecision.Blocked)
        val together = SealedExportGateway.prepareBundleForExport(ctx, item.sealId, listOf(original, cert))
        assertTrue(together.toString(), together is SealedExportGateway.ExportDecision.Allowed)
    }

    @Test
    fun scopeLineDoesNotSplitWords() {
        val lines = AudioSeal.wrapWords("The audio bytes are the evidence and were not modified. Verum Omnis never accuses or issues verdicts.", 78)
        assertTrue(lines.joinToString(" | "), lines.none { it.endsWith("accu") || it.startsWith("ses") })
        assertTrue(lines.any { it.contains("accuses") })
    }

    @Test
    fun chatExportLineIsTiedToTheVoiceNote() {
        val chat = "[31/12/2026, 08:00:00] Larry Seethal: PTT-20261231-WA0001.opus (file attached)"
        val hit = AudioSeal.manifestLineFor(chat, "PTT-20261231-WA0001.opus")
        assertTrue(hit != null)
        assertEquals("Larry Seethal", hit!!.sender)
    }

}
