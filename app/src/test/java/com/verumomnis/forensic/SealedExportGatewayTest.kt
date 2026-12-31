package com.verumomnis.forensic

import android.app.Application
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.verumomnis.forensic.model.OtsStatus
import com.verumomnis.forensic.seal.DocumentSealer
import com.verumomnis.forensic.seal.SealedExportGateway
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import androidx.core.content.FileProvider
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class SealedExportGatewayTest {

    @Before
    fun clearFileProviderStaticCache() {
        runCatching {
            val field = FileProvider::class.java.getDeclaredField("sCache")
            field.isAccessible = true
            (field.get(null) as? MutableMap<*, *>)?.clear()
        }
    }

    private val app: Application
        get() = RuntimeEnvironment.getApplication()

    private fun blankPdfBytes(): ByteArray = PDDocument().use { doc ->
        doc.addPage(PDPage())
        ByteArrayOutputStream().use { out ->
            doc.save(out)
            out.toByteArray()
        }
    }

    private fun sealedPdfBytes(): ByteArray {
        val raw = blankPdfBytes()
        val sealed = DocumentSealer.seal(
            raw,
            DocumentSealer.SealOptions(
                timestampMs = 1_767_168_000_000L,
                originalName = "test.pdf",
                anchorToBlockchain = false
            )
        )
        return sealed.sealedPdf
    }

    @Test
    fun blocksUnsealedJsonAndUnsealedPdfWhenWrappingDisabled() {
        val jsonFile = File(app.cacheDir, "findings_raw.json").apply {
            writeText("{\"findings\":[1,2,3]}")
        }
        val pdfFile = File(app.cacheDir, "plain_unsealed.pdf").apply {
            writeBytes(blankPdfBytes())
        }

        val jsonDecision = SealedExportGateway.prepareForExport(app, jsonFile, wrapIfUnsealed = false)
        assertTrue(jsonDecision is SealedExportGateway.ExportDecision.Blocked)

        val pdfDecision = SealedExportGateway.prepareForExport(app, pdfFile, wrapIfUnsealed = false)
        assertTrue(pdfDecision is SealedExportGateway.ExportDecision.Blocked)
    }

    @Test
    fun rejectsTamperedVoSeal2Pdf() {
        val bytes = sealedPdfBytes()
        val tampered = bytes.copyOf()
        val idx = (tampered.size / 2).coerceAtLeast(10)
        tampered[idx] = (tampered[idx].toInt() xor 0xFF).toByte()
        val check = SealedExportGateway.verifySealedPdf(tampered)
        assertFalse(check.isSealed)
    }

    @Test
    fun allowsValidVoSeal2PdfAndStagesInShareSealedDir() {
        val file = File(app.cacheDir, "valid_sealed.pdf").apply { writeBytes(sealedPdfBytes()) }
        val decision = SealedExportGateway.prepareForExport(app, file, wrapIfUnsealed = false)
        assertTrue(decision is SealedExportGateway.ExportDecision.Allowed)
        val allowed = decision as SealedExportGateway.ExportDecision.Allowed
        assertFalse(allowed.wrappedIntoSealedPdf)
        assertEquals("application/pdf", allowed.mimeType)
        assertEquals(
            File(app.cacheDir, SealedExportGateway.SHARE_DIR_NAME).canonicalFile,
            allowed.stagedFile.parentFile?.canonicalFile
        )
    }

    @Test
    fun wrapsUnsealedFindingsJsonIntoValidVoSeal2Pdf() {
        val jsonFile = File(app.cacheDir, "findings_case.json").apply {
            writeText("{\"contradictions\":[{\"id\":\"C-01\",\"fact\":\"Anchored fact\"}]}")
        }
        val decision = SealedExportGateway.prepareForExport(app, jsonFile, wrapIfUnsealed = true)
        assertTrue(decision is SealedExportGateway.ExportDecision.Allowed)
        val allowed = decision as SealedExportGateway.ExportDecision.Allowed
        assertTrue(allowed.wrappedIntoSealedPdf)
        assertTrue(allowed.stagedFile.name.endsWith("_sealed.pdf"))
        val check = SealedExportGateway.verifySealedPdf(allowed.stagedFile.readBytes())
        assertTrue("Wrapped JSON must verify as VO-SEAL2 sealed PDF, got $check", check is SealedExportGateway.PdfSealCheck.SealedV2)
    }

    @Test
    fun holdsSharingUntilOpenTimestampsCalendarAcceptsDigest() {
        val file = File(app.cacheDir, "report_sealed.pdf").apply { writeBytes(sealedPdfBytes()) }

        for (blockedStatus in listOf(null, OtsStatus.OFFLINE, OtsStatus.FAILED)) {
            val held = SealedExportGateway.prepareForExport(
                context = app,
                sourceFile = file,
                otsStatus = blockedStatus,
                requireOtsAccepted = true
            )
            assertTrue("Expected Held for status $blockedStatus, got $held", held is SealedExportGateway.ExportDecision.Held)
        }

        for (okStatus in listOf(OtsStatus.PENDING, OtsStatus.CONFIRMED)) {
            val allowed = SealedExportGateway.prepareForExport(
                context = app,
                sourceFile = file,
                otsStatus = okStatus,
                requireOtsAccepted = true
            )
            assertTrue("Expected Allowed for status $okStatus, got $allowed", allowed is SealedExportGateway.ExportDecision.Allowed)
        }
    }

    @Test
    fun allowsValidOtsReceiptAndBlocksFakeOts() {
        val header = byteArrayOf(
            0x00, 0x4f, 0x70, 0x65, 0x6e, 0x54, 0x69, 0x6d, 0x65, 0x73, 0x74, 0x61, 0x6d, 0x70, 0x73,
            0x00, 0x00, 0x50, 0x72, 0x6f, 0x6f, 0x66, 0x00, 0x01
        )
        val validOts = File(app.cacheDir, "receipt.ots").apply { writeBytes(header) }
        val fakeOts = File(app.cacheDir, "fake.ots").apply { writeText("not an ots file") }

        assertTrue(SealedExportGateway.prepareForExport(app, validOts) is SealedExportGateway.ExportDecision.Allowed)
        assertTrue(SealedExportGateway.prepareForExport(app, fakeOts) is SealedExportGateway.ExportDecision.Blocked)
    }
}
