package com.verumomnis.forensic

import androidx.test.core.app.ApplicationProvider
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.text.PDFTextStripper
import com.verumomnis.forensic.crypto.Sha512
import com.verumomnis.forensic.engine.ai.*
import com.verumomnis.forensic.pdf.ProtocolLayoutVerifier
import com.verumomnis.forensic.pdf.ProtocolV34PdfSealer
import com.verumomnis.forensic.seal.SealChain
import com.verumomnis.forensic.seal.SealV2IntegrityChecker
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.Instant

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class ProtocolV34PdfSealTest {
    private val constitutionText = "Constitution v8 test text — evidence before narrative."
    private val constitution = ConstitutionSnapshot("8.0", constitutionText, Sha512.hash(constitutionText))
    private val quoteA = "Alice: Paid R50,000 on 12/12/2026."
    private val quoteB = "Bob: No payment was made on 12/12/2026."
    private val prepared = Instant.parse("2026-12-23T22:00:00Z")
    private val sealedAt = Instant.parse("2026-12-23T22:06:23Z") // 24 Dec 2026 00:06:23 SAST
    private val savedRuntimes = mutableListOf<com.verumomnis.forensic.llm.Gemma3Runtime>()

    @Before
    fun setUp() {
        PDFBoxResourceLoader.init(ApplicationProvider.getApplicationContext())
    }

    @After
    fun tearDown() {
        if (savedRuntimes.isNotEmpty()) {
            com.verumomnis.forensic.llm.Gemma3RuntimeProvider.runtime = savedRuntimes.last()
        }
    }

    private fun doc(): SealedDocumentInput {
        val pages = listOf(quoteA, quoteB)
        val bytes = ("PDF-ORIGINAL-BYTES\n" + pages.joinToString("\n---PAGE---\n")).toByteArray()
        return SealedDocumentInput(
            id = "DOC1", title = "bundle.pdf", sealId = "VO-111122223333",
            originalSha512 = Sha512.hash(bytes),
            pages = pages.mapIndexed { i, p -> SealedPageText(i + 1, p, Sha512.hash(p)) },
            originalBytes = bytes
        )
    }

    private fun candidate(id: String = "P1") = RawCandidate(
        id = id, title = "Payment contradiction", classification = "D",
        sideA = RawSide("Alice", Anchor("DOC1", 1, quoteA)),
        sideB = RawSide("Bob", Anchor("DOC1", 2, quoteB)),
        contradiction = "These cannot both be true because Alice states payment of R50,000 was made and Bob states no payment was made.",
        track = LegalTrack.CIVIL
    )

    private class Model(private val list: List<RawCandidate>) : ConstitutionalAiModel {
        override val modelId = "v34-test-model"
        private var singleEmitted = false
        override fun extract(request: ExtractionRequest): ModelExtractionBatch {
            if (request.comparisonWindow != null) {
                return ModelExtractionBatch(emptyList(), Sha512.hash("cmp-${request.window.page}-${request.comparisonWindow!!.page}"), executiveSynthesis = "Bundle records a payment conflict.")
            }
            val out = if (!singleEmitted) list else emptyList()
            singleEmitted = true
            return ModelExtractionBatch(out, Sha512.hash("ext-${request.window.page}-${request.window.startOffset}"), executiveSynthesis = "Bundle records a payment conflict.")
        }
        override fun attack(candidate: Candidate, request: ExtractionRequest) =
            AntithesisResult("PASS", listOf("No reconciliation survives."), Sha512.hash("attack-${candidate.id}"))
    }

    private class Reviewer : HumanReviewer {
        override fun review(candidate: Candidate) = ReviewResult(
            verdict = "PASS", reasons = listOf("Checked against sealed pages."),
            reviewer = "Liam Highcock", reviewedAt = "2026-12-24T00:05:00Z"
        )
    }

    private fun buildEngineResult(extra: Boolean = false, human: HumanReviewer = Reviewer()) =
        ConstitutionalExtractionEngine.runExtraction(
            constitution = constitution,
            documents = listOf(doc()),
            model = Model(if (extra) listOf(candidate(), candidate("P2").copy(title = "Second payment contradiction", entryType = "FINDING")) else listOf(candidate())),
            reviewer = human,
            preparedAt = prepared,
            sealedAt = sealedAt
        )

    @Test
    fun reportAndLedgerPdfSealWithVerifiedLayoutIntegrityAndExactProtocolLines() {
        val r = buildEngineResult()
        assertEquals(ConstitutionalExtractionEngine.STATUS_LINE, r.releasedReport.lines().first())
        assertFalse(r.releasedReport.contains("pending", ignoreCase = true))
        assertFalse(r.releasedReport.contains("Critical", ignoreCase = true))
        assertFalse(r.releasedReport.contains("draft", ignoreCase = true))
        assertFalse(r.releasedReport.contains("%"))
        assertTrue(r.releasedReport.contains("R-01 [D] — Payment contradiction"))

        val reportPdf = ProtocolV34PdfSealer.buildAndSeal("REPORT", r.releasedReport, r.manifest)
        val ledgerPdf = ProtocolV34PdfSealer.buildAndSeal("LEDGER", r.ledgerReport, r.manifest)

        assertTrue("Report layout violations: ${reportPdf.layoutViolations}", reportPdf.layoutVerified)
        assertTrue("Ledger layout violations: ${ledgerPdf.layoutViolations}", ledgerPdf.layoutVerified)
        assertTrue(reportPdf.selfIntegrityMatch)
        assertTrue(ledgerPdf.selfIntegrityMatch)
        assertNotEquals(reportPdf.sealId, ledgerPdf.sealId)
        assertNotEquals(reportPdf.sealId, "VO-111122223333")

        listOf(reportPdf to r.manifest.reportSealId, ledgerPdf to r.manifest.ledgerSealId).forEach { (pdf, sealId) ->
            PDDocument.load(pdf.pdfBytes).use { doc ->
                assertEquals(pdf.pageCount, doc.numberOfPages)
                val parsed = SealChain.parseSubject(doc.documentInformation.subject)
                assertEquals(sealId, parsed?.sealId)
                assertEquals(pdf.origTextSha512, parsed?.origHash)
                val stripper = PDFTextStripper().apply { sortByPosition = false }
                val lastText = stripper.getText(doc).lines().map { it.trim() }.last { it.isNotEmpty() }
                assertEquals(ConstitutionalExtractionEngine.FINAL_LINE, lastText)
                val coverText = PDFTextStripper().apply { startPage = 1; endPage = 1 }.getText(doc)
                assertTrue(coverText.contains("24 Dec 2026"))
                assertTrue(coverText.contains("SAST"))
            }
            assertEquals(pdf.sha512, Sha512.hash(pdf.pdfBytes))
        }
    }

    @Test
    fun closedHumanGateStillProducesReadableVerifiedLayoutPdfWithoutForbiddenWording() {
        val r = buildEngineResult(human = MissingHumanReviewer())
        assertFalse(r.release.authorized)
        assertFalse(r.releasedReport.contains("pending", ignoreCase = true))
        assertTrue(r.releasedReport.contains(ConstitutionalExtractionEngine.STATUS_GATE_CLOSED))
        val pdf = ProtocolV34PdfSealer.buildAndSeal("REPORT", r.releasedReport, r.manifest)
        assertTrue(pdf.layoutViolations.joinToString(), pdf.layoutVerified)
        assertTrue(pdf.selfIntegrityMatch)
    }

    @Test
    fun sealDisciplineEditProducesNewReportAndLedgerSeals() {
        val r1 = buildEngineResult(extra = false)
        val r2 = buildEngineResult(extra = true)
        assertNotEquals(r1.releasedReport, r2.releasedReport)
        assertNotEquals(r1.manifest.reportSealId, r2.manifest.reportSealId)
        assertNotEquals(r1.manifest.ledgerSealId, r2.manifest.ledgerSealId)
        assertNotEquals(r2.manifest.reportSealId, "VO-111122223333")
    }

    @Test
    fun fakeRuntimeJsonFenceStrippingAndProtocolV34PromptWorks() {
        val saved = com.verumomnis.forensic.llm.Gemma3RuntimeProvider.runtime
        savedRuntimes += saved
        val fake = object : com.verumomnis.forensic.llm.Gemma3Runtime {
            override val modelName = "fake-v34"
            override fun isAvailable() = true
            override fun generate(prompt: String, maxTokens: Int): String {
                assertTrue(prompt.contains("VO-33126E9986AC"))
                return if (prompt.contains("\"verdict\"")) {
                    "```json\n{\"verdict\":\"PASS\",\"reasons\":[\"No reconciliation.\"]}\n```"
                } else {
                    """```json
                    {"executiveSynthesis":"One payment conflict.","missingDocuments":[],"candidates":[{"id":"P1","title":"Payment contradiction","classification":"D","sideA":{"actor":"Alice","anchor":{"documentId":"DOC1","page":1,"quote":"$quoteA"}},"sideB":{"actor":"Bob","anchor":{"documentId":"DOC1","page":2,"quote":"$quoteB"}},"contradiction":"These cannot both be true because Alice states payment was made and Bob states no payment was made.","entryType":"CONTRADICTION","track":"CIVIL"}]}
                    ```""".trimIndent()
                }
            }
        }
        com.verumomnis.forensic.llm.Gemma3RuntimeProvider.runtime = fake
        val result = ConstitutionalExtractionEngine.runExtraction(
            constitution = constitution, documents = listOf(doc()),
            model = GemmaConstitutionalAiModel(fake), reviewer = Reviewer(),
            preparedAt = prepared, sealedAt = sealedAt
        )
        assertEquals(1, result.manifest.findings.size)
        assertEquals(result.manifest.findings.single().let { "${it.contextReason} || antithesis=${it.antithesis}" }, "R", result.manifest.findings.single().placement)
    }

    @Test
    fun layoutVerifierRejectsDashesMergedPagesOrphanTagsSplitTitlesAndBadFooterOrLastLine() {
        val goodFooter = listOf(
            ProtocolLayoutVerifier.FOOTER_LINE_1,
            ProtocolLayoutVerifier.FOOTER_LINE_2,
            "VERUM OMNIS SEALED ORIGINAL | Seal: VO-ABC123 | page 1/1"
        )
        val basePage = (goodFooter + listOf("'Doc Title' (PDF p. 1)", "PDF page: 1", ConstitutionalExtractionEngine.FINAL_LINE)).joinToString("\n")
        assertTrue(ProtocolLayoutVerifier.verifyPages(listOf(basePage), listOf("'Doc Title' (PDF p. 1)"), "VO-ABC123").passed)

        val badCases = listOf(
            basePage.replace("PDF page: 1", "Some text PDF page: 1"),
            basePage + "\nSome trailing words —",
            basePage + "\n[Person: Alice]",
            basePage + "\n-",
            basePage.replace("PDF page: 1", "PDF pages: 1"),
            basePage.replace("VERUM OMNIS SEALED ORIGINAL | Seal: VO-ABC123 | page 1/1", "VERUM OMNIS SEALED ORIGINAL | Seal: VO-OTHER | page 1/1"),
            basePage.replace(ConstitutionalExtractionEngine.FINAL_LINE, "wrong ending"),
            basePage + "\nfragment' (PDF p. 3)"
        )
        badCases.forEach { bad ->
            assertFalse("Expected layout violation for $bad", ProtocolLayoutVerifier.verifyPages(listOf(bad), emptyList(), "VO-ABC123").passed)
        }
    }
}
