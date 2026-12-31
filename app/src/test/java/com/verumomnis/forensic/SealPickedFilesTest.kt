package com.verumomnis.forensic

import android.app.Application
import android.net.Uri
import android.os.Looper
import androidx.core.content.FileProvider
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.text.PDFTextStripper
import com.verumomnis.forensic.identity.IdentityService
import com.verumomnis.forensic.identity.InMemoryIdentityKeyStore
import com.verumomnis.forensic.model.OtsStatus
import com.verumomnis.forensic.seal.DocumentSealer
import com.verumomnis.forensic.seal.OpenTimestampsClient
import com.verumomnis.forensic.seal.SealHasher
import com.verumomnis.forensic.ui.DocumentSealServices
import com.verumomnis.forensic.ui.SealIdentityInput
import com.verumomnis.forensic.ui.VerumViewModel
import com.verumomnis.forensic.vault.EvidenceVault
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.time.Instant
import java.util.concurrent.TimeUnit
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

/** Sealing through the media picker, and a chosen PDF that no longer matches its seal. No network. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SealPickedFilesTest {
    private val app get() = RuntimeEnvironment.getApplication() as Application
    private val now = Instant.parse("2026-12-31T08:00:00Z")
    private val png = android.util.Base64.decode(
        "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mP8z8BQDwAEhQGAhKmMIQAAAABJRU5ErkJggg==",
        android.util.Base64.DEFAULT
    )
    private var online = true

    /** A stand-in receipt: the .ots header followed by the SHA-256 it was asked to stamp. */
    private fun receiptFor(file: ByteArray): ByteArray =
        byteArrayOf(0) + "OpenTimestamps".toByteArray() + byteArrayOf(0, 0) + "Proof".toByteArray() + byteArrayOf(0) +
            SealHasher.sha256Hex(file).toByteArray()

    private val viewModel by lazy {
        VerumViewModel(
            application = app,
            identityService = IdentityService(app, InMemoryIdentityKeyStore()),
            vault = EvidenceVault(File(app.filesDir, "vault"),
                masterKeyProvider = { javax.crypto.spec.SecretKeySpec(ByteArray(32) { 7 }, "AES") }),
            documentSealServices = DocumentSealServices(
                seal = { bytes, options -> DocumentSealer.sealWithBundledWatermark(app, bytes, options) },
                extractText = { "" },
                anchor = { OpenTimestampsClient.OtsResult.Failure("Offline fixture") },
                anchorDelivered = { bytes ->
                    if (online) OpenTimestampsClient.OtsResult.Success("fixture calendar", receiptFor(bytes))
                    else OpenTimestampsClient.OtsResult.Failure("Offline fixture", OtsStatus.OFFLINE)
                }
            )
        )
    }

    @Before
    fun clearFileProviderStaticCache() {
        runCatching {
            val field = FileProvider::class.java.getDeclaredField("sCache")
            field.isAccessible = true
            (field.get(null) as? MutableMap<*, *>)?.clear()
        }
    }

    private fun chosen(name: String, bytes: ByteArray): Uri =
        Uri.fromFile(File(File(app.cacheDir, "chosen").apply { mkdirs() }, name).apply { writeBytes(bytes) })

    private fun chosenZip(name: String, files: List<Pair<String, ByteArray>>): Uri {
        val uri = chosen(name, ByteArray(0))
        ZipOutputStream(File(uri.path!!).outputStream()).use { zip ->
            files.forEach { (entry, bytes) -> zip.putNextEntry(ZipEntry(entry)); zip.write(bytes); zip.closeEntry() }
        }
        return uri
    }

    private fun sharedBundle(): Map<String, ByteArray> {
        val staged = File(app.cacheDir, "share-sealed").listFiles().orEmpty().single { it.name.endsWith(".zip") }
        return ZipFile(staged).use { zip -> zip.entries().toList().associate { it.name to zip.getInputStream(it).readBytes() } }
    }

    private fun words(pdf: ByteArray) = PDDocument.load(pdf).use { PDFTextStripper().getText(it) }

    @Test
    fun aPhotoIsTimestampedAsTheFinishedSealedFileAndTheReceiptTravelsWithIt() {
        val message = viewModel.sealPickedFiles(app, listOf(chosen("shot.png", png)), false, now = now)
        val bundle = sharedBundle()
        val sealed = bundle.getValue("shot-sealed.pdf")
        assertArrayEquals(receiptFor(sealed), bundle.getValue("shot-sealed.ots"))
        assertTrue(message, message.startsWith("Sealed 1 of 1 files."))
        assertFalse(message, message.contains("Not timestamped"))
    }

    @Test
    fun aPhotoSealedOfflineIsReportedAsNotTimestamped() {
        online = false
        val message = viewModel.sealPickedFiles(app, listOf(chosen("shot.png", png)), false, now = now)
        assertTrue(message, message.contains("Not timestamped: no calendar could be reached."))
        assertTrue(sharedBundle().keys.none { it.endsWith(".ots") })
    }

    @Test
    fun aLargeChatExportIsSealedWholeAndTheRestIsNamed() {
        val voice = (1..45).map { "PTT-20261231-WA%04d.opus".format(it) to "note $it".toByteArray() }
        val chat = "[31/12/2026, 08:00:00] Иван: PTT-20261231-WA0045.opus (file attached)"
        val zip = chosenZip(
            "chat.zip",
            voice + listOf("sticker.webp" to byteArrayOf(1, 2), "copy/PTT-20261231-WA0001.opus" to "another".toByteArray(), "_chat.txt" to chat.toByteArray())
        )
        val steps = mutableListOf<String>()
        val message = viewModel.sealPickedFiles(app, listOf(zip), false, now = now) { steps += it }

        assertTrue(message, message.startsWith("Sealed 47 of 48 files.\nNot sealed: sticker.webp"))
        val bundle = sharedBundle()
        // Two recordings with one name are both there, each unchanged.
        assertEquals(46, bundle.keys.count { it.endsWith(".opus") })
        assertEquals("another", bundle.getValue("PTT-20261231-WA0001_2.opus").decodeToString())
        assertEquals("note 1", bundle.getValue("PTT-20261231-WA0001.opus").decodeToString())
        assertNotNull(bundle["chat-chat-export-sealed.pdf"])
        val report = words(bundle.getValue("voice-note-evidence-report-sealed.pdf"))
        assertTrue(report, report.contains("sent by Иван"))
        assertTrue(steps.toString(), steps.any { it.startsWith("Sealing 47 of 48") })
    }

    @Test
    fun privateCertificatesAreKeptOnTheDeviceAndLeftOutOfTheBundle() {
        viewModel.setIdentity(SealIdentityInput("Thandi Voorbeeld", "ID-000-TEST", "", ""))
        val message = viewModel.sealPickedFiles(app, listOf(chosen("note.opus", "voice".toByteArray())), false, now = now)
        val saved = File(app.filesDir, "vault/reports/sealed").listFiles().orEmpty()
            .single { it.name.endsWith("-seal-certificate-PRIVATE-do-not-share.pdf") }
        assertTrue(words(saved.readBytes()).contains("Thandi Voorbeeld"))
        assertTrue(message, message.contains("Private certificates saved on this device: 1."))
        val bundle = sharedBundle()
        assertTrue(bundle.keys.toString(), bundle.keys.none { it.contains("PRIVATE", ignoreCase = true) })
        assertTrue(bundle.filterKeys { it.endsWith(".pdf") }.values.none { words(it).contains("Thandi Voorbeeld") })
    }

    private fun await(predicate: () -> Boolean) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30)
        while (!predicate() && System.nanoTime() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(10)
        }
        assertTrue("Sealing did not finish within the test deadline", predicate())
    }

    @Test
    fun anAlteredSealedPdfIsNotSealedUntilThePersonSaysSo() {
        val original = javaClass.classLoader!!.getResourceAsStream("website-cover-qr/sample-evidence.pdf")!!.use { it.readBytes() }
        val sealed = DocumentSealer.sealWithBundledWatermark(
            app, original, DocumentSealer.SealOptions(timestampMs = now.toEpochMilli(), anchorToBlockchain = false, originalName = "deed.pdf")
        )
        val altered = sealed.sealedPdf + "\n% changed after sealing".toByteArray()
        viewModel.selectPdfForSealing(altered, "deed-sealed.pdf", altered.size.toLong())
        viewModel.sealDocument(now.plusSeconds(60))
        await { !viewModel.state.value.sealBusy }

        assertTrue(viewModel.state.value.sealCopyNeedsConfirm)
        assertEquals(null, viewModel.state.value.sealResult)
        assertTrue(viewModel.state.value.sealError, viewModel.state.value.sealError.contains("Nothing was sealed."))
        assertTrue(viewModel.state.value.sealError.contains(sealed.sealId))
        assertTrue(File(app.filesDir, "vault/reports/sealed").listFiles().orEmpty().isEmpty())

        viewModel.sealCopyAsNewDocument(now.plusSeconds(120))
        await { viewModel.state.value.sealResult != null && !viewModel.state.value.sealBusy }
        assertFalse(viewModel.state.value.sealCopyNeedsConfirm)
        assertTrue(viewModel.state.value.sealNotice, viewModel.state.value.sealNotice.contains(sealed.sealId))
    }
}
