package com.verumomnis.forensic.seal

import android.content.Context
import androidx.core.content.FileProvider
import androidx.test.core.app.ApplicationProvider
import com.tom_roush.pdfbox.cos.COSArray
import com.tom_roush.pdfbox.cos.COSBase
import com.tom_roush.pdfbox.cos.COSDictionary
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.cos.COSObject
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.text.PDFTextStripper
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.ByteArrayOutputStream
import java.io.File
import java.time.Instant
import java.util.Collections
import java.util.IdentityHashMap
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class AudioSealTest {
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
    fun audioIsSealedUnchangedAndCertificateNamesItsHash() {
        val audio = "voice-note-bytes".toByteArray()
        val item = AudioSeal.sealOne(ctx, "note.opus", audio, 1_767_000_000_000L, anchor = null)
        assertTrue(item.bytes.contentEquals(audio))
        assertEquals(SealHasher.sha512Hex(audio), item.sha512)
        assertEquals("VO-" + item.sha512.take(12).uppercase(), item.sealId)
        val text = PDDocument.load(item.certificate).use { PDFTextStripper().getText(it) }
        assertTrue(text.replace(" ", "").replace("\n", "").contains(item.sha512.take(32)))
    }

    @Test
    fun photoPageRecordsOriginalHash() {
        val pdf = AudioSeal.photoToPdf("shot.png", png)
        val text = PDDocument.load(pdf).use { PDFTextStripper().getText(it) }
        assertTrue(text.contains("Original file SHA-512"))
        assertTrue(text.replace(" ", "").contains(SealHasher.sha512Hex(png).take(20)))
    }

    @Test
    fun gatewayAllowsAudioOnlyWithItsCertificate() {
        val audio = ByteArray(32) { it.toByte() }
        val item = AudioSeal.sealOne(ctx, "clip.m4a", audio, 1_767_000_000_000L, anchor = null)
        val dir = File(ctx.cacheDir, "audio-test").apply { mkdirs() }
        val original = File(dir, "clip.m4a").apply { writeBytes(audio) }
        val cert = File(dir, "clip-" + item.sealId + "-seal-certificate.pdf").apply { writeBytes(item.certificate) }
        val alone = SealedExportGateway.prepareBundleForExport(ctx, item.sealId, listOf(original))
        assertTrue(alone is SealedExportGateway.ExportDecision.Blocked)
        val together = SealedExportGateway.prepareBundleForExport(ctx, item.sealId, listOf(original, cert))
        assertTrue(together.toString(), together is SealedExportGateway.ExportDecision.Allowed)
    }

    private val sealedAt = Instant.parse("2026-12-31T08:00:00Z")
    private val png = android.util.Base64.decode(
        "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mP8z8BQDwAEhQGAhKmMIQAAAABJRU5ErkJggg==",
        android.util.Base64.DEFAULT
    )

    private fun words(pdf: ByteArray): String = PDDocument.load(pdf).use { PDFTextStripper().getText(it) }
    private fun joined(pdf: ByteArray): String = words(pdf).filterNot { it.isWhitespace() }
    private fun recordings(count: Int) = (1..count).map {
        AudioSeal.sealOne(ctx, "PTT-20261231-WA%04d.opus".format(it), "note $it".toByteArray(), sealedAt.toEpochMilli(), anchor = null)
    }

    @Test
    fun certificatesPrintBothHashesWholeAndDoNotSplitWords() {
        val item = recordings(1).single()
        for (certificate in listOf(item.certificate, item.privateCertificate)) {
            assertTrue(joined(certificate).contains(item.sha512))
            assertTrue(joined(certificate).contains(item.sha256))
        }
        val lines = words(item.certificate).lines().map { it.trim() }
        assertTrue(lines.toString(), lines.none { it.endsWith("accu") || it.startsWith("ses ") })
    }

    @Test
    fun onlyThePrivateCertificateHoldsTheSealersDetails() {
        val item = AudioSeal.sealOne(
            ctx, "note.opus", "voice".toByteArray(), sealedAt.toEpochMilli(), anchor = null,
            privateDetails = AudioSeal.PrivateDetails(
                SealMetadataCodec.SealIdentity(n = "Thandi Voorbeeld", id = "ID-000-TEST"), gps = "-30.5, 30.5", device = "Test device"
            )
        )
        val private = words(item.privateCertificate)
        listOf("Thandi Voorbeeld", "ID-000-TEST", "-30.5, 30.5", "Test device").forEach {
            assertTrue(it, private.contains(it))
            assertFalse(it, words(item.certificate).contains(it))
        }
    }

    @Test
    fun custodyLogListsEveryRecordingWithItsWholeLine() {
        val items = recordings(40)
        val pdf = AudioSeal.custodyPdf(ctx, items, sealedAt, "chat.txt")
        val text = joined(pdf)
        items.forEach { assertTrue(it.name, text.contains(AudioSeal.custodyLine(it, sealedAt))) }
        assertTrue(PDDocument.load(pdf).use { it.numberOfPages } > 3)
    }

    @Test
    fun chatPagesKeepEveryLetterAndNeverPrintAQuestionMark() {
        val chat = "[31/12/2026, 08:00] Zoë Müller: Señor, ça va – “oui” €50\n" +
            "[31/12/2026, 08:01] Łukasz: Zażółć gęślą jaźń\n" +
            "[31/12/2026, 08:02] Иван: Привет, деньги отправлены\n" +
            "[31/12/2026, 08:03] Zoë Müller: agreed \uD83D\uDC4D\uD83C\uDFFD done\n" +
            "[31/12/2026, 08:04] سارة: تم الدفع اليوم"
        val bytes = chat.toByteArray()
        val pdf = AudioSeal.chatTextPdf(ctx, "чат.txt", bytes, sealedAt)
        val text = words(pdf)
        listOf("Zoë Müller: Señor, ça va – “oui” €50", "Zażółć gęślą jaźń", "Иван: Привет, деньги отправлены", "agreed", "done")
            .forEach { assertTrue("$it in $text", text.contains(it)) }
        assertFalse(text, text.contains("?"))
        assertTrue(joined(pdf).contains(SealHasher.sha512Hex(bytes)))
        // The emoji and the Arabic line are pictures; their characters are recorded behind them.
        val behind = actualTexts(pdf)
        assertTrue(behind.toString(), behind.any { it == "\uD83D\uDC4D\uD83C\uDFFD" })
        assertTrue(behind.toString(), behind.any { it.contains("تم الدفع اليوم") })
    }

    @Test
    fun aWordWiderThanThePageIsContinuedNotCut() {
        val long = "https://example.org/" + "a1b2c3d4".repeat(60)
        assertTrue(joined(AudioSeal.chatTextPdf(ctx, "chat.txt", long.toByteArray(), sealedAt)).contains(long))
    }

    private fun actualTexts(pdf: ByteArray): List<String> {
        val found = mutableListOf<String>()
        fun walk(base: COSBase?, seen: MutableSet<COSBase>) {
            val value = if (base is COSObject) base.`object` else base
            if (value == null || !seen.add(value)) return
            when (value) {
                is COSDictionary -> {
                    value.getString(COSName.ACTUAL_TEXT)?.let { found += it }
                    value.values.forEach { walk(it, seen) }
                }
                is COSArray -> value.forEach { walk(it, seen) }
            }
        }
        PDDocument.load(pdf).use {
            walk(it.documentCatalog.cosObject, Collections.newSetFromMap(IdentityHashMap()))
        }
        return found
    }

    private fun zipOf(files: List<Pair<String, ByteArray>>): ByteArray = ByteArrayOutputStream().also { out ->
        ZipOutputStream(out).use { zip ->
            files.forEach { (name, bytes) -> zip.putNextEntry(ZipEntry(name)); zip.write(bytes); zip.closeEntry() }
        }
    }.toByteArray()

    private fun freshDirectory(name: String) = File(ctx.cacheDir, name).apply { deleteRecursively() }

    @Test
    fun everyFileInAZipIsReadOrNamed() {
        val files = (1..120).map { "Media/PTT-$it.opus" to "note $it".toByteArray() } +
            listOf("empty.opus" to ByteArray(0), "__MACOSX/._chat.txt" to byteArrayOf(1), "_chat.txt" to "last".toByteArray())
        val zip = AudioSeal.unpackZip(zipOf(files).inputStream(), freshDirectory("unzip-test"))
        assertEquals(121, zip.files.size)
        assertEquals("last", zip.files.single { it.name == "_chat.txt" }.file.readText())
        assertEquals(2, zip.notRead.size)
        assertTrue(zip.notRead.toString(), zip.notRead.any { it.startsWith("empty.opus") })
    }

    @Test
    fun aZipThatIsTooLargeIsRefusedWholeWithAReason() {
        val zip = zipOf(listOf("a.opus" to ByteArray(600), "b.opus" to ByteArray(600)))
        val error = runCatching { AudioSeal.unpackZip(zip.inputStream(), freshDirectory("unzip-large"), maxBytes = 1000) }.exceptionOrNull()
        assertTrue(error is AudioSeal.ZipTooLarge)
        assertTrue(error!!.message!!.contains("Nothing was sealed"))
    }

    @Test
    fun aLongPhotoNameIsPrintedWhole() {
        val name = "Größe-" + "very-long-photo-name-".repeat(12) + "Ж.png"
        assertTrue(joined(AudioSeal.photoToPdf(name, png, ctx)).contains(name))
    }

    @Test
    fun chatExportLineIsTiedToTheVoiceNote() {
        val chat = "[31/12/2026, 08:00:00] Larry Seethal: PTT-20261231-WA0001.opus (file attached)"
        val hit = AudioSeal.manifestLineFor(chat, "PTT-20261231-WA0001.opus")
        assertTrue(hit != null)
        assertEquals("Larry Seethal", hit!!.sender)
    }

}
