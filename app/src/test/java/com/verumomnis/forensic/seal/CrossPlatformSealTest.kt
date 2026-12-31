package com.verumomnis.forensic.seal

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Cross-check: website-sealed files are read by the Android verifier, and an
 * Android-sealed file carries the website markers.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class CrossPlatformSealTest {
    private fun resource(name: String): ByteArray =
        requireNotNull(javaClass.classLoader!!.getResourceAsStream("websample/" + name)) { name }.readBytes()

    @Test
    fun websiteSealedFilesAreRecognisedByAndroid() {
        for (name in listOf("web-private-sealed.pdf", "web-optin-sealed.pdf")) {
            val bytes = resource(name)
            val result = SealVerifier.verify(bytes)
            assertTrue(name + " " + result.verdict + " " + result.reason, result.verdict == SealVerifier.Verdict.SEAL_FOUND || result.verdict == SealVerifier.Verdict.VERIFIED)
            val check = SealedExportGateway.verifySealedPdf(bytes)
            assertTrue(name + " " + check, check is SealedExportGateway.PdfSealCheck.SealedV2 || check is SealedExportGateway.PdfSealCheck.SealedLegacy)
        }
    }

    @Test
    fun androidSealedFileCarriesWebsiteMarkers() {
        val original = resource("sample-evidence.pdf")
        val sealed = DocumentSealer.seal(
            original,
            DocumentSealer.SealOptions(timestampMs = 1_767_139_200_000L, anchorToBlockchain = false)
        ).sealedPdf
        val parsed = SealVerifier.parseSeal(sealed)
        assertTrue("scheme " + parsed?.scheme, parsed?.scheme == "v2")
        val subject = com.tom_roush.pdfbox.pdmodel.PDDocument.load(sealed).use { it.documentInformation.subject.orEmpty() }
        assertTrue(subject, subject.contains("OTS:DELIVERED-FILE-SHA256") || sealed.toString(Charsets.ISO_8859_1).contains("OTS:DELIVERED-FILE-SHA256"))
        val result = SealVerifier.verify(sealed)
        assertTrue(result.reason, result.verdict == SealVerifier.Verdict.SEAL_FOUND || result.verdict == SealVerifier.Verdict.VERIFIED)
        assertEquals(true, SealedExportGateway.verifySealedPdf(sealed).isSealed)
    }
}
