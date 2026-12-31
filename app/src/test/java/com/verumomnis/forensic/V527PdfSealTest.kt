package com.verumomnis.forensic

import androidx.test.core.app.ApplicationProvider
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.text.PDFTextStripper
import com.verumomnis.forensic.core.V527Prompt
import com.verumomnis.forensic.crypto.Sha512
import com.verumomnis.forensic.engine.V527ReportComposer
import com.verumomnis.forensic.engine.V527ReportInput
import com.verumomnis.forensic.engine.V527ReportVerifier
import com.verumomnis.forensic.engine.ai.*
import com.verumomnis.forensic.pdf.ProtocolLayoutVerifier
import com.verumomnis.forensic.pdf.V527PdfSealer
import com.verumomnis.forensic.pdf.V527PdfVerifier
import com.verumomnis.forensic.seal.SealChain
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.Instant

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class V527PdfSealTest {
    private val quoteA = "Alice: Payment was made in full on 12 December 2026."
    private val quoteB = "Bob: No payment was made on 12 December 2026."
    private val constitutionText = "Test Constitution: evidence before narrative."
    private val constitution = ConstitutionSnapshot("8.0", constitutionText, Sha512.hash(constitutionText))

    @Before
    fun setUp() {
        PDFBoxResourceLoader.init(ApplicationProvider.getApplicationContext())
    }

    private fun engineResult(): ConstitutionalExtractionResult {
        val bytes = ("PDF-BYTES\n$quoteA\n---\n$quoteB").toByteArray()
        val doc = SealedDocumentInput(
            id = "DOC1", title = "bundle.pdf", sealId = "VO-111122223333",
            originalSha512 = Sha512.hash(bytes),
            pages = listOf(SealedPageText(1, quoteA, Sha512.hash(quoteA)), SealedPageText(2, quoteB, Sha512.hash(quoteB))),
            originalBytes = bytes
        )
        val model = object : ConstitutionalAiModel {
            override val modelId = "v527-pdf-test"
            private var emitted = false
            override fun extract(request: ExtractionRequest): ModelExtractionBatch {
                if (request.comparisonWindow != null) return ModelExtractionBatch(emptyList(), Sha512.hash("cmp"))
                val list = if (!emitted) listOf(
                    RawCandidate(
                        id = "P1", title = "Payment contradiction", classification = "D",
                        sideA = RawSide("Alice", Anchor("DOC1", 1, quoteA)),
                        sideB = RawSide("Bob", Anchor("DOC1", 2, quoteB)),
                        contradiction = "These cannot both be true because Alice states payment was made and Bob states no payment was made.",
                        track = LegalTrack.CIVIL
                    )
                ) else emptyList()
                emitted = true
                return ModelExtractionBatch(list, Sha512.hash("ext-${request.window.page}"))
            }
            override fun attack(candidate: Candidate, request: ExtractionRequest) =
                AntithesisResult("PASS", listOf("No reconciliation."), Sha512.hash("atk-${candidate.id}"))
        }
        val reviewer = object : HumanReviewer {
            override fun review(candidate: Candidate) = ReviewResult("PASS", listOf("Checked."), "Liam Highcock", "2026-12-24T00:00:00Z")
        }
        return ConstitutionalExtractionEngine.runExtraction(
            constitution = constitution, documents = listOf(doc), model = model, reviewer = reviewer,
            preparedAt = Instant.parse("2026-12-23T22:00:00Z"), sealedAt = Instant.parse("2026-12-23T22:06:23Z")
        )
    }

    @Test
    fun rendersNavyGoldSealedPdfWithFooterBandLastLineSealTruthAndVoSeal2Integrity() {
        val app = ApplicationProvider.getApplicationContext<android.content.Context>()
        val r = engineResult()
        val sealId = "VO-ABCDEF123456"
        val pages = mapOf(1 to quoteA, 2 to quoteB)
        val composed = V527ReportComposer.build(
            V527ReportInput(
                sourceName = "Case Bundle.pdf", sourceSha512 = "cd".repeat(32), sourceSizeBytes = 45678L, totalPages = 2,
                outerSealId = "VO-111122223333", pageTexts = pages, constitutional = r,
                reportSealId = sealId, reportReference = "VO-RPT-TEST",
                integrityIndicators = listOf("HIDDEN_OCR_TEXT_OVERLAY [E] — Hidden OCR font detected on PDF page: 1. Pages: PDF page: 1. Recommended examination: Forensic document examiner to compare text layer against rendered pixels")
            )
        )
        val textCheck = V527ReportVerifier.verifyText(composed.plainText, pages)
        assertTrue(textCheck.failedTests.joinToString(), textCheck.passed)

        val pdf = V527PdfSealer.buildAndSeal(
            app, composed, sealId, "24 December 2026 (SAST, UTC+2)",
            "https://verumglobal.foundation/verify.html?seal=$sealId", sourcePages = pages
        )
        assertTrue("Acceptance failures: ${pdf.acceptanceFailures} layout: ${pdf.layoutViolations}", pdf.pdfBytes.isNotEmpty())
        assertTrue("Layout violations: ${pdf.layoutViolations}", pdf.layoutVerified)
        assertTrue(pdf.selfIntegrityMatch)

        val layout = V527PdfVerifier.verifyPdf(pdf.pdfBytes, sealId)
        assertTrue("PDF layout failed: ${layout.violations}", layout.passed)

        PDDocument.load(pdf.pdfBytes).use { doc ->
            assertEquals(pdf.pageCount, doc.numberOfPages)
            assertEquals("Verum Omnis", doc.documentInformation.author)
            assertEquals(SealChain.PRODUCER, doc.documentInformation.producer)
            val parsed = SealChain.parseSubject(doc.documentInformation.subject)
            assertEquals(sealId, parsed?.sealId)
            assertEquals(pdf.origTextSha512, parsed?.origHash)
            assertNotNull(doc.getPage(0))

            val pageTexts = (1..doc.numberOfPages).map { p ->
                PDFTextStripper().apply { sortByPosition = false; startPage = p; endPage = p }.getText(doc)
            }
            val lastLine = pageTexts.last().lines().map { it.trim() }.last { it.isNotEmpty() }
            assertEquals(V527Prompt.CLOSING_LINE, lastLine)
            val bodyText = pageTexts.joinToString("\n") { raw ->
                raw.lines().filterNot { it.trim().let { t -> t == ProtocolLayoutVerifier.FOOTER_LINE_1 || t == ProtocolLayoutVerifier.FOOTER_LINE_2 || t.startsWith("VERUM OMNIS SEALED ORIGINAL |") } }.joinToString("\n")
            }
            assertFalse("pending outside footer: " + bodyText.lines().filter { it.contains("pending", true) }.take(3), bodyText.contains("pending", ignoreCase = true))
            assertFalse(bodyText.contains("CRITICAL"))
            assertTrue(bodyText.contains(V527Prompt.SEAL_TRUTH_PHRASE))
            assertTrue(bodyText.contains("These cannot both be true because"))
            assertTrue(bodyText.contains("Recommended examination:"))
            assertTrue(bodyText.contains("verify.html"))
        }
    }

}
