package com.verumomnis.forensic

import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import androidx.test.core.app.ApplicationProvider
import com.verumomnis.forensic.data.EvidenceDocument
import com.verumomnis.forensic.data.GpsCoordinates
import com.verumomnis.forensic.data.PdfIntegrityCheck
import com.verumomnis.forensic.data.PerjuryFlag
import com.verumomnis.forensic.data.ScanFinding
import com.verumomnis.forensic.engine.ForensicService
import com.verumomnis.forensic.engine.ProtocolV34
import com.verumomnis.forensic.engine.ReportGenerator
import com.verumomnis.forensic.pdf.PdfSealer
import com.verumomnis.forensic.pdf.ProtocolV34Pdf
import com.verumomnis.forensic.pdf.ProtocolV34PdfBuilder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = com.verumomnis.forensic.test.TestApplication::class)
class HybridProtocolV34Test {

    private fun sealedDoc(
        name: String,
        text: String,
        pages: Int = 1,
        hash: String = "a".repeat(128),
        date: String = "2026-12-01"
    ): EvidenceDocument {
        return EvidenceDocument(
            id = "doc-${name.hashCode().toUInt()}",
            fileName = name,
            originalFileName = name,
            mimeType = "application/pdf",
            sizeBytes = 4096,
            pageCount = pages,
            sha512 = hash,
            sealedSha512 = hash,
            sealId = "VO-TEST${(name.hashCode().toUInt() % 100000).toString().padStart(5, '0')}",
            caseName = "Test Matter",
            caseNumber = "CASE-1",
            investigator = "Test Investigator",
            dateCreated = date,
            dateSealed = date,
            extractionMethod = "TEXT_LAYER",
            extractedText = text,
            summary = "Summary of $name",
            entities = listOf("Alice Example"),
            findings = listOf(
                ScanFinding(
                    id = "F-${name.hashCode().toUInt()}",
                    title = "Sample finding for $name",
                    detail = "Detail with evidence quote from $name on page 1.",
                    severity = "MEDIUM",
                    category = "Contradiction",
                    sourceFile = name,
                    evidenceQuote = text.take(80),
                    pageNumber = 1,
                    confidence = 0.8
                )
            ),
            integrityChecks = listOf(
                PdfIntegrityCheck("Metadata consistency", true, "Consistent"),
                PdfIntegrityCheck("Text layer coverage", true, "Present")
            ),
            perjuryFlags = emptyList(),
            gpsCoordinates = null,
            sealVerified = true,
            visualIndicators = emptyList()
        )
    }

    @Test
    fun protocolConstantsAndCharterAreBound() {
        assertEquals("HYBRID-PROTOCOL-v3.4", ProtocolV34.PROTOCOL_ID)
        assertEquals("VO-33126E9986AC", ProtocolV34.PROTOCOL_SEAL_ID)
        assertEquals(ProtocolV34.CHARTER_CLAUSES, 14)
        assertTrue(ProtocolV34.charterDigest().isNotBlank())
        assertEquals(ProtocolV34.charterDigest(), ProtocolV34.charterDigest())
        assertTrue(ProtocolV34.versionBanner().contains("v3.4"))
        assertTrue(ProtocolV34.versionBanner().contains("VO-33126E9986AC"))
    }

    @Test
    fun reportGeneratorEmitsV34SectionsAndSealedOutputNames() {
        val docs = listOf(
            sealedDoc("alpha.pdf", "Alice said on 2026-12-01 that payment was made in full.", hash = "1".repeat(128)),
            sealedDoc("beta.pdf", "Bank statement shows payment of 5000 ZAR was not received.", hash = "2".repeat(128))
        )
        val outDir = ApplicationProvider.getApplicationContext<android.app.Application>().cacheDir
        val result = ReportGenerator.generate(
            context = ApplicationProvider.getApplicationContext(),
            caseName = "Test Matter",
            caseNumber = "CASE-1",
            investigator = "Test Investigator",
            documents = docs,
            perjuryFlags = listOf(
                PerjuryFlag(
                    id = "PF-1",
                    statementA = "Payment was made in full",
                    statementB = "Payment of 5000 ZAR was not received",
                    sourceA = "alpha.pdf",
                    sourceB = "beta.pdf",
                    dateA = "2026-12-01",
                    dateB = "2026-12-01",
                    severity = "HIGH",
                    explanation = "Statements about payment receipt conflict.",
                    pageA = 1,
                    pageB = 1,
                    quotedTextA = "payment was made in full",
                    quotedTextB = "payment of 5000 ZAR was not received",
                    aiModelUsed = "test"
                )
            ),
            outputDir = outDir
        )
        assertTrue(result.reportFile.exists())
        assertTrue(result.ledgerFile.exists())
        assertFalse(result.reportFile.name.endsWith(".PDF.pdf"))
        assertFalse(result.reportFile.name.contains(".."))
        assertTrue(result.reportFile.name.contains(ProtocolV34.REPORT_SUFFIX))
        assertTrue(result.ledgerFile.name.contains(ProtocolV34.LEDGER_SUFFIX))
        assertTrue(result.manifestFile.exists())
        assertTrue(result.findingsCount >= 0)
    }

    @Test
    fun pdfBuilderProducesReadablePagesWithSealedFooter() {
        val context = ApplicationProvider.getApplicationContext<android.app.Application>()
        val out = File(context.cacheDir, "v34-builder-test.pdf")
        if (out.exists()) out.delete()
        val lines = (1..160).map { "Line $it: forensic observation with verifiable detail for layout pagination." }
        ProtocolV34PdfBuilder.build(
            context = context,
            outputFile = out,
            title = "HYBRID PROTOCOL v3-4 FORENSIC REPORT",
            subtitle = "Protocol VO-33126E9986AC | Case TEST-1",
            bodyLines = lines,
            sealId = "VO-33126E9986AC",
            tierLabel = "PRIVATE SEAL — FREE TIER"
        )
        assertTrue(out.exists())
        assertTrue(out.length() > 2000)
        val pfd = ParcelFileDescriptor.open(out, ParcelFileDescriptor.MODE_READ_ONLY)
        PdfRenderer(pfd).use { renderer ->
            assertTrue(renderer.pageCount >= 2)
            val page = renderer.openPage(0)
            val bitmap = android.graphics.Bitmap.createBitmap(page.width, page.height, android.graphics.Bitmap.Config.ARGB_8888)
            page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
            assertTrue(bitmap.width > 0 && bitmap.height > 0)
            page.close()
        }
        pfd.close()
    }

    @Test
    fun pdfSealerSealsV34ReportAndPreservesSelfVerification() {
        val context = ApplicationProvider.getApplicationContext<android.app.Application>()
        val source = File(context.cacheDir, "v34-seal-source.pdf")
        if (source.exists()) source.delete()
        ProtocolV34PdfBuilder.build(
            context = context,
            outputFile = source,
            title = "PROTOCOL V3-4 REPORT",
            subtitle = "Seal integrity test",
            bodyLines = listOf("Finding one", "Finding two", "Verdict on any named person is reserved for the court."),
            sealId = "VO-33126E9986AC",
            tierLabel = "PRIVATE SEAL — FREE TIER"
        )
        val sealed = PdfSealer.sealDocument(
            context = context,
            inputFile = source,
            caseName = "Test Matter",
            caseNumber = "CASE-1",
            investigator = "Test Investigator",
            originalFileName = "v34-seal-source.pdf"
        )
        assertNotNull(sealed)
        assertTrue(sealed!!.sealId.startsWith("VO-"))
        assertTrue(sealed.sealedFile.exists())
        assertTrue(sealed.sealedFile.name.endsWith("-sealed.pdf"))
        assertFalse(sealed.sealedFile.name.endsWith(".PDF.pdf"))
        assertEquals(128, sealed.sealSha512.length)
        assertTrue(sealed.selfVerified)
        assertEquals("truth of the record", PdfSealer.SEAL_TRUTH_PHRASE)
    }

    @Test
    fun visualAndOcrFindingsAreLabelledAsIndicatorsNotProof() {
        val doc = sealedDoc("visual.pdf", "Signed statement text", pages = 3)
        val enriched = doc.copy(
            visualIndicators = listOf(
                "Page 2: ELA variance cluster (indicator only; does not prove forgery)",
                "Page 3: OCR layer mismatch indicator"
            ),
            integrityChecks = doc.integrityChecks + listOf(
                PdfIntegrityCheck("Visual pixel screening", true, "Screened 3 pages; indicators require examiner review")
            )
        )
        val flags = ForensicService.buildPerjuryFlags(listOf(doc, enriched), emptyList())
        assertTrue(flags.isEmpty())
        val summary = ProtocolV34.coverageSummary(listOf(enriched))
        assertTrue(summary.contains("3"))
        assertFalse(summary.lowercase().contains("proves forgery"))
    }

    @Test
    fun chronologyAndEntityMergeRemainDeterministic() {
        val d1 = sealedDoc("one.pdf", "On 2026-01-05 Alice Example emailed Bob Example about invoice 100.", hash = "3".repeat(128))
        val d2 = sealedDoc("two.pdf", "On 2026-02-10 Bob Example replied that invoice 100 was unpaid.", hash = "4".repeat(128))
        val dates = ForensicService.extractChronologyDates(listOf(d1, d2))
        assertTrue(dates.contains("2026-01-05"))
        assertTrue(dates.contains("2026-02-10"))
        val iso = SimpleDateFormat("yyyy-MM-dd", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }
        assertNotNull(iso.parse(dates.first()))
        assertTrue(Date().time > iso.parse("2026-01-05")!!.time)
    }

    @Test
    fun protocolManifestAndDisclaimersContainRequiredLines() {
        val docs = listOf(sealedDoc("doc.pdf", "Sample content"))
        val manifest = ProtocolV34.buildManifest(
            caseName = "Matter",
            caseNumber = "CN-9",
            sealId = "VO-ABC123",
            documents = docs,
            reportSha512 = "f".repeat(128),
            ledgerSha512 = "e".repeat(128),
            aiModelId = "LFM3-1.7B",
            aiUsed = false,
            notes = listOf("fallback deterministic composer used")
        )
        assertTrue(manifest.contains("VO-ABC123"))
        assertTrue(manifest.contains(ProtocolV34.PROTOCOL_SEAL_ID))
        assertTrue(manifest.contains("verumglobal.foundation/verify.html"))
        assertTrue(manifest.contains("court"))
        assertFalse(manifest.contains("court-ready"))
        assertTrue(ProtocolV34.VERIFICATION_URL == "https://verumglobal.foundation/verify.html")
    }

    private fun assertContains(haystack: String, needle: String) {
        assertTrue("Expected <$needle> inside <$haystack>", haystack.contains(needle))
    }

    private fun assertContainsAll(haystack: String, needles: List<String>) {
        for (expected in needles) {
            assertContains(haystack, expected)
        }
    }

    @Test
    fun forensicServiceFallbackAnalysisKeepsSourcePresence() {
        val docs = listOf(
            sealedDoc("source-a.pdf", "Invoice 77 was paid on 12 January 2026 by Alice Example."),
            sealedDoc("source-b.pdf", "Ledger entry for invoice 77 states unpaid balance.")
        )
        val analyzed = ForensicService.ensureFallbackFindings(docs)
        assertEquals(docs.size, analyzed.size)
        assertTrue(analyzed.all { it.findings.isNotEmpty() })
        for (item in analyzed) {
            for (f in item.findings) {
                assertTrue(f.sourceFile.isNotBlank())
            }
        }
    }

    @Test
    fun b2VisualScreeningHonoursCapsAndReportsCoverage() {
        val docs = (1..5).map { sealedDoc("doc$it.pdf", "Text on page 1 of document $it", pages = 10, hash = it.toString().repeat(128).take(128)) }
        val result = ForensicService.b2CoverageReport(docs, maxPages = 12)
        assertTrue(result.contains("B2"))
        assertTrue(result.contains("12") || result.contains("cap"))
    }

    @Test
    fun namesAreNormalisedBeforeSealingOutput() {
        assertEquals("Report.PDF", com.verumomnis.forensic.util.SealedOutputNames.normalizePdfName("Report.PDF"))
        assertEquals("Report-sealed.pdf", com.verumomnis.forensic.util.SealedOutputNames.sealedName("Report.PDF"))
        assertEquals("Case_Report-sealed.pdf", com.verumomnis.forensic.util.SealedOutputNames.sealedName("Case Report.pdf"))
    }

    private fun assertStringEquals(expected: String, actual: String) {
        assertEquals(expected, actual)
    }

    @Test
    fun emptyInputProducesCleanDeterministicOutput() {
        val coverage = ProtocolV34.coverageSummary(emptyList())
        assertContains(coverage, "0")
        val manifest = ProtocolV34.buildManifest(
            caseName = "Empty",
            caseNumber = "E-1",
            sealId = "VO-EMPTY",
            documents = emptyList(),
            reportSha512 = "0".repeat(128),
            ledgerSha512 = "0".repeat(128),
            aiModelId = "none",
            aiUsed = false,
            notes = emptyList()
        )
        assertStringEquals(false, manifest.contains("court-ready"))
    }
}
