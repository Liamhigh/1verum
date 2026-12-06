package com.verumomnis.forensic

import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.verumomnis.forensic.crypto.Sha512
import com.verumomnis.forensic.engine.*
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File
import java.time.Instant

/** Opt-in private source replay; never substitutes successful OCR for unread images. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class AllFuelsEvidenceReplayTest {
    @Test fun sourceClausesAndFalseMatchesAreCheckedAgainstTheOriginalPdf() {
        val path = System.getenv("VERUM_SOURCE_PDF")
        assumeTrue(path != null)
        val source = File(requireNotNull(path))
        val before = Sha512.hash(source)
        PDFBoxResourceLoader.init(RuntimeEnvironment.getApplication())
        val expectedPageCount = PDDocument.load(source).use { it.numberOfPages }
        val extractor = PdfOcrExtractor(RuntimeEnvironment.getApplication()).apply {
            ocrSource = {
                object : PdfOcrPages {
                    override val pageCount = expectedPageCount
                    override fun recognise(index: Int): String = ""
                    override fun close() {}
                }
            }
        }
        val extraction = extractor.extractWithCoverage(source)
        val doc = EvidenceDocument(
            "DOC001", "source.pdf", "pdf", extraction.text, before,
            extractionCoverage = extraction.coverage
        )
        val now = Instant.parse("2026-12-06T16:10:02Z")
        val findings = ForensicService.scan(documents = listOf(doc), now = now, selectedVenueCode = "ZA-KZN").findings
        val report = ReportGenerator.generate(findings, "Source evidence replay", now)
        val output = File(System.getProperty("user.dir"), "../generated-artifacts/forensic-review").canonicalFile
        output.mkdirs()
        File(output, "source-replay-findings.json").writeText(Json.encodeToString(findings))
        File(output, "source-replay-report.txt").writeText(report.body)
        File(output, "source-replay-summary.txt").writeText(buildString {
            appendLine("pages=$expectedPageCount")
            appendLine("source_sha512=$before")
            appendLine("ocr_attempted=${extraction.coverage.pages.count { it.ocrAttempted }}")
            appendLine("candidates=${findings.contradictions.size}")
            appendLine("accepted=${findings.contradictions.count { it.councilStatus == "ACCEPTED" }}")
            appendLine("contract_observations=${findings.contractEvidence.size}")
            findings.contractEvidence.forEach { appendLine("${it.label}:page=${it.source.page}:line=${it.source.line}") }
            findings.contradictions.forEach {
                appendLine("candidate:${it.engineType}:${it.claimA.page}/${it.claimB.page}:${it.description}")
            }
        })
        assertEquals(339, expectedPageCount)
        assertEquals(before, Sha512.hash(source))
        assertTrue(findings.contractEvidence.any { it.source.page == 49 && it.label == "Fee obligation" })
        assertTrue(findings.contractEvidence.any {
            it.source.page == 50 && it.label == "Goodwill entitlement restriction" &&
                it.source.text.contains("Period", ignoreCase = true)
        })
        assertTrue(findings.contractEvidence.any {
            it.source.page == 144 && it.label == "Business valuation or allocation"
        })
        assertFalse(findings.contradictions.any {
            it.claimA.text.contains("If goodwill had no value", true) ||
                it.claimB.text.contains("If goodwill had no value", true)
        })
        assertFalse(findings.contradictions.any {
            setOf(it.claimA.page, it.claimB.page) == setOf(52, 112) ||
                setOf(it.claimA.page, it.claimB.page) == setOf(111, 326)
        })
        assertTrue(extraction.coverage.pages.any { it.page == 338 && it.ocrAttempted })
    }
}
