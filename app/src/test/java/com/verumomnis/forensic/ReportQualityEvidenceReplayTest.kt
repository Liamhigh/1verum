package com.verumomnis.forensic

import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.verumomnis.forensic.crypto.Sha512
import com.verumomnis.forensic.engine.*
import com.verumomnis.forensic.model.GpsRecord
import org.junit.Assert.*
import org.junit.Assume.assumeNotNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File
import java.time.Instant

/**
 * Opt-in replay of private evidence, never committed as a test fixture.
 * Real PDFBox extraction and the production analysis pipeline; device OCR is NOT
 * simulated as successful. Pages requiring OCR explicitly remain unread here.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class ReportQualityEvidenceReplayTest {
    @Test fun suppliedBundleRecordsQualityWithoutChangingSourceBytes() {
        val path = System.getProperty("verum.qualityPdf")
        assumeNotNull(path)
        val source = File(requireNotNull(path))
        val before = Sha512.hash(source.readBytes())
        val app = RuntimeEnvironment.getApplication()
        PDFBoxResourceLoader.init(app)
        var ocrRequests = 0
        val extractor = PdfOcrExtractor(app).apply {
            ocrSource = {
                object : PdfOcrPages {
                    override val pageCount = 451
                    override fun recognise(index: Int): String { ocrRequests++; return "" }
                    override fun close() {}
                }
            }
        }
        val extraction = extractor.extractWithCoverage(source)
        System.getProperty("verum.qualityMetrics")?.let {
            File("$it.page103").writeText(extraction.coverage.pages[102].extractedText.orEmpty())
        }
        val now = Instant.parse("2026-11-25T20:56:04Z")
        val doc = EvidenceDocument(
            "DOC001", "local-bundle.pdf", "pdf", extraction.text, before,
            gps = GpsRecord(-30.84, 30.36, timestamp = now.toString()),
            extractionCoverage = extraction.coverage
        )
        val findings = ForensicService.scan(listOf(doc), now).findings
        val coreConflict = findings.contradictions.any {
            listOf(it.claimA.text, it.claimB.text).any { quote -> quote.contains("deal collapsed", true) } &&
                listOf(it.claimA.text, it.claimB.text).any { quote -> quote.contains("proceeded with the deal", true) }
        }
        val stats = buildString {
            appendLine("source_sha512=$before")
            appendLine("pages=${extraction.coverage.totalPages}")
            appendLine("ocr_pages_requested=$ocrRequests")
            appendLine("stamp_only_pages_requested=${extraction.coverage.pages.count { p ->
                p.ocrAttempted && p.textLayerChars >= 30 &&
                    p.extractedText.orEmpty().lineSequence().filterNot(EvidenceTextQuality::isSealArtifact).all { it.isBlank() }
            }}")
            appendLine("candidates=${findings.contradictions.size}")
            appendLine("core_transaction_conflict=$coreConflict")
            appendLine("attributed_candidates=${findings.contradictions.count { it.personLinkStatus == "IDENTIFIED_FROM_EXPLICIT_SOURCE_ATTRIBUTION" }}")
            appendLine("persons=${findings.extractedPersons.size}")
            appendLine("client_name_present=${findings.extractedPersons.any { it.name == "Vincent" }}")
            appendLine("critical_behavioral=${findings.behavioral?.manipulation.orEmpty().count { it.severity.name == "CRITICAL" }}")
            appendLine("financial=${findings.financial}")
            appendLine("allocation_correspondence=${findings.financial?.reviewObservations.orEmpty().any { it.contains("28000 USD") && it.contains("19600 USD") && it.contains("8400 USD") }}")
            appendLine("legal=${findings.legalMappings.joinToString(" | ")}")
            appendLine("guardian=${findings.guardian?.violations?.map { it.type }?.distinct()}")
            appendLine("accepted=${findings.contradictions.count { it.councilStatus == "ACCEPTED" }}")
            findings.contradictions.forEach {
                appendLine("pair=${it.contradictionId}:p${it.claimA.page}/p${it.claimB.page}:${it.type}")
            }
        }
        System.getProperty("verum.qualityMetrics")?.let { path ->
            File(path).writeText(stats)
            File("$path.pairs").writeText(findings.contradictions.joinToString("\n\n") {
                "${it.brainSource}: ${it.description}\nA: ${it.claimA.text}\nB: ${it.claimB.text}"
            })
        }
        assertEquals(451, extraction.coverage.totalPages)
        assertTrue("The real deal-collapsed/proceeded pair must remain visible.", coreConflict)
        assertTrue("Previously hidden addendum pages must now request OCR.", extraction.coverage.pages.take(6).all { it.ocrAttempted })
        assertTrue("The client must be discoverable from an explicit source context.", findings.extractedPersons.any { it.name == "Vincent" })
        assertTrue("The actual Unicode-spaced allocation must be visible without being labelled fraud.",
            findings.financial?.reviewObservations.orEmpty().any { it.contains("28000 USD") && it.contains("19600 USD") && it.contains("8400 USD") })
        assertFalse("Plain company transactions must not trigger product privatisation alerts.",
            findings.guardian?.violations.orEmpty().any { it.type == com.verumomnis.forensic.model.GuardianViolationType.ANTI_PRIVATIZATION })
        assertEquals("Never change the supplied evidence bytes.", before, Sha512.hash(source.readBytes()))
    }
}
