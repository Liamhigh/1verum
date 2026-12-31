package com.verumomnis.forensic

import android.app.Application
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.text.PDFTextStripper
import com.tom_roush.pdfbox.text.TextPosition
import com.verumomnis.forensic.seal.AnchorWording
import com.verumomnis.forensic.seal.CertificateBundle
import com.verumomnis.forensic.seal.SealMetadataCodec
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class CertificateBundleTest {
    private val app get() = RuntimeEnvironment.getApplication() as Application
    private val before = "0123456789abcdef".repeat(8)
    private val delivered = "fedcba9876543210".repeat(8)
    private val digest = "a1b2c3d4".repeat(8)

    private fun build(name: String = "Lease agreement.pdf", chain: List<String> = emptyList()) = CertificateBundle.build(
        CertificateBundle.Input(
            sourceName = name, sealId = "VO-0123456789AB", originalSha512 = before, originalSha256 = digest.reversed(),
            deliveredSha512 = delivered, deliveredSha256 = digest, sealedAtMs = 1_798_744_539_000L, sealType = "private",
            verifyUrl = "https://verumglobal.foundation/verify.html?h=${before.take(32)}&m=" + "eyJ2IjoiMS4yIn0".repeat(6),
            pageCount = 12, passwordProtected = false, identityPublishedInQr = false,
            identity = SealMetadataCodec.SealIdentity(n = "Zoë Müller", id = "0001", a = "1 Example Street", e = "zoe@example.org"),
            gps = "-1.0, 2.0", gpsAccuracyM = 5, device = "Test phone", otsAccepted = true, otsDigest = digest, priorChain = chain
        ), app
    )

    @org.junit.Before fun start() = com.tom_roush.pdfbox.android.PDFBoxResourceLoader.init(app)

    /** Every printed line of every page as (page, baseline, height). */
    private fun baselines(pdf: ByteArray): List<Triple<Int, Float, Float>> = PDDocument.load(pdf).use { doc ->
        val out = mutableListOf<Triple<Int, Float, Float>>()
        object : PDFTextStripper() {
            override fun processTextPosition(t: TextPosition) {
                if (t.unicode.isNotBlank()) out += Triple(currentPageNo, t.yDirAdj, t.fontSizeInPt)
                super.processTextPosition(t)
            }
        }.getText(doc)
        out.distinct()
    }

    private fun text(pdf: ByteArray) = PDDocument.load(pdf).use { PDFTextStripper().getText(it) }

    @Test fun noLineOfACertificateIsPrintedOverAnother() {
        val made = build(chain = List(40) { "VO-EARLIER%04d".format(it) })
        mapOf("seal" to made.sealCertificate, "private" to made.privateCertificate, "anchor" to made.anchorCertificate!!).forEach { (name, pdf) ->
            baselines(pdf).groupBy { it.first }.values.forEach { page ->
                val lines = page.sortedBy { it.second }
                assertTrue(name, lines.last().second < 842f - 30f)
                lines.zipWithNext { a, b ->
                    if (b.second - a.second > 0.5f) assertTrue("$name: $a and $b", b.second - a.second >= b.third)
                }
                // One size to a baseline: a label and its value never share one.
                page.groupBy { it.second }.forEach { (y, at) -> assertEquals("$name at $y", 1, at.map { it.third }.distinct().size) }
            }
        }
    }

    @Test fun everyRowIsPrintedAndEachHashIsWhole() {
        val made = build()
        val dir = java.io.File("${System.getProperty("java.io.tmpdir")}/verum-build-1verum/app/screenshots").apply { mkdirs() }
        java.io.File(dir, "seal-certificate.pdf").writeBytes(made.sealCertificate)
        java.io.File(dir, "private-certificate.pdf").writeBytes(made.privateCertificate)
        java.io.File(dir, "anchor-certificate.pdf").writeBytes(made.anchorCertificate!!)
        val seal = text(made.sealCertificate)
        listOf(before, delivered).flatMap { it.chunked(64) }.plus(listOf(digest, digest.reversed()))
            .forEach { assertTrue(it, seal.lines().any { line -> line.trim() == it }) }
        assertTrue(seal.contains("Verum Omnis never accuses or issues verdicts. This certificate records the seal"))
        assertFalse("identity stays out of the shareable certificate", seal.contains("Example Street"))
        assertTrue(text(made.privateCertificate).contains("Zoë Müller"))
        PDDocument.load(made.sealCertificate).use {
            assertEquals("SEAL-CERT|$before|VO-0123456789AB|OTS:$digest", it.documentInformation.subject)
        }
    }

    @Test fun theAnchorCertificateSaysAnchoredAndNeverPending() {
        val anchor = text(build().anchorCertificate!!).replace(Regex("\\s+"), " ")
        assertTrue(anchor, anchor.contains(AnchorWording.ANCHORED_IN_FULL))
        assertFalse(anchor.contains("pending", ignoreCase = true))
    }

    @Test fun aReportSaysAnchoredOnlyWhenTheReceiptIsThere() {
        val pending = com.verumomnis.forensic.model.OtsStatus.PENDING
        assertTrue(AnchorWording.hasReceipt(pending, "seals/a.ots"))
        assertFalse(AnchorWording.hasReceipt(pending, null))
        assertFalse(AnchorWording.hasReceipt(com.verumomnis.forensic.model.OtsStatus.OFFLINE, "seals/a.ots"))
        assertFalse(AnchorWording.hasReceipt(null, "seals/a.ots"))
    }
}
