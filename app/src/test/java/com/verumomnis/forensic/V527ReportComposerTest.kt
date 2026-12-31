package com.verumomnis.forensic

import com.verumomnis.forensic.core.V527Prompt
import com.verumomnis.forensic.crypto.Sha512
import com.verumomnis.forensic.engine.V527ReportComposer
import com.verumomnis.forensic.engine.V527ReportInput
import com.verumomnis.forensic.engine.V527ReportVerifier
import com.verumomnis.forensic.engine.ai.*
import org.junit.Assert.*
import org.junit.Test
import java.time.Instant

class V527ReportComposerTest {
    private val quoteA = "Alice: Payment was made in full on 12 December 2026."
    private val quoteB = "Bob: No payment was made on 12 December 2026."
    private val constitutionText = "Test Constitution: evidence before narrative."
    private val constitution = ConstitutionSnapshot("test", constitutionText, Sha512.hash(constitutionText))

    private fun doc() = SealedDocumentInput(
        id = "DOC1", title = "bundle.pdf", sealId = "VO-111122223333",
        originalSha512 = Sha512.hash("$quoteA\n$quoteB".toByteArray()),
        pages = listOf(SealedPageText(1, quoteA, Sha512.hash(quoteA)), SealedPageText(2, quoteB, Sha512.hash(quoteB))),
        originalBytes = "$quoteA\n$quoteB".toByteArray()
    )

    private class Model(private val cands: List<RawCandidate>) : ConstitutionalAiModel {
        override val modelId = "v527-test-model"
        private var emitted = false
        override fun extract(request: ExtractionRequest): ModelExtractionBatch {
            if (request.comparisonWindow != null) return ModelExtractionBatch(emptyList(), Sha512.hash("cmp"))
            val out = if (!emitted) cands else emptyList()
            emitted = true
            return ModelExtractionBatch(out, Sha512.hash("ext-${request.window.page}"), missingDocuments = listOf("Original bank statement from December 2026"), executiveSynthesis = "Payment conflict recorded.")
        }
        override fun attack(candidate: Candidate, request: ExtractionRequest) =
            AntithesisResult("PASS", listOf("No reconciliation survives."), Sha512.hash("atk-${candidate.id}"))
    }

    private class Reviewer : HumanReviewer {
        override fun review(candidate: Candidate) = ReviewResult("PASS", listOf("Checked."), "Liam Highcock", "2026-12-24T00:00:00Z")
    }

    private fun runEngine(extraContextPair: Boolean = false): ConstitutionalExtractionResult {
        val c1 = RawCandidate(
            id = "P1", title = "Payment contradiction", classification = "D",
            sideA = RawSide("Alice", Anchor("DOC1", 1, quoteA)),
            sideB = RawSide("Bob", Anchor("DOC1", 2, quoteB)),
            contradiction = "These cannot both be true because Alice states payment was made and Bob states no payment was made.",
            track = LegalTrack.CIVIL
        )
        val list = mutableListOf(c1)
        if (extraContextPair) {
            list += c1.copy(
                id = "P2", title = "Context pair held for reconciliation",
                reconciliationReason = "Bob may refer to a later instalment than Alice."
            )
        }
        return ConstitutionalExtractionEngine.runExtraction(
            constitution = constitution, documents = listOf(doc()),
            model = Model(list), reviewer = Reviewer(),
            preparedAt = Instant.parse("2026-12-23T22:00:00Z"), sealedAt = Instant.parse("2026-12-23T22:06:23Z")
        )
    }

    @Test
    fun promotedContradictionPassesAllAcceptanceTestsT1ToT14() {
        val r = runEngine()
        assertTrue("Expected at least one R placement from engine, got " + r.manifest.findings.map { it.placement }, r.manifest.findings.any { it.placement == "R" })
        val input = V527ReportInput(
            sourceName = "Case Bundle.pdf", sourceSha512 = "ab".repeat(32), sourceSizeBytes = 123456L, totalPages = 2,
            pageTexts = mapOf(1 to quoteA, 2 to quoteB),
            constitutional = r,
            reportSealId = "VO-REPORT12345",
            integrityIndicators = listOf("WEEKDAY_DATE_MISMATCH [E] — Mismatched weekday pairing. Pages: PDF page: 1. Recommended examination: Forensic document examiner to compare original bank record"),
            b2SummaryLines = listOf("B2 SEAL AUDIT: 2 PDF page(s) audited; 1 %%EOF marker(s).")
        )
        val composed = V527ReportComposer.build(input)
        assertEquals(1, composed.promotedDCount)
        assertEquals(1, composed.manifestInCount)
        assertEquals(1, composed.manifestOutCount)
        val v = V527ReportVerifier.verifyText(composed.plainText, input.pageTexts)
        assertTrue("Acceptance failures: ${v.failedTests}\n${composed.plainText.take(4000)}", v.passed)
        assertTrue(composed.plainText.contains("Original bank statement from December 2026"))
        assertTrue(composed.plainText.trimEnd().endsWith(V527Prompt.CLOSING_LINE))
        assertTrue(composed.plainText.contains(V527Prompt.SEAL_TRUTH_PHRASE))
        assertTrue(composed.plainText.contains("Recommended examination:"))
        assertTrue(composed.plainText.contains("Anchoring: not performed"))
        val anchored = V527ReportComposer.build(input.copy(hasOtsReceipt = true))
        assertTrue(V527ReportVerifier.verifyText(anchored.plainText, input.pageTexts, sourceHasReceipt = true).passed)
        // "Anchored" without a receipt, and "not performed" with one, are both refused.
        assertEquals(listOf("T8"), V527ReportVerifier.verifyText(anchored.plainText, input.pageTexts).failedTests.map { it.substringBefore(":") })
        assertEquals(listOf("T8"), V527ReportVerifier.verifyText(composed.plainText, input.pageTexts, sourceHasReceipt = true).failedTests.map { it.substringBefore(":") })
        assertFalse(composed.plainText.contains("85–88"))
        assertFalse(composed.plainText.contains("4/2020"))
    }

    @Test
    fun reTiersMissingSourceQuoteToContextWithoutDeleting() {
        val r = runEngine(extraContextPair = true)
        val composed = V527ReportComposer.build(
            V527ReportInput(
                sourceName = "Case Bundle.pdf", sourceSha512 = "ab".repeat(32), sourceSizeBytes = 1L, totalPages = 2,
                pageTexts = mapOf(1 to quoteA, 2 to "This page does not contain the quoted text."),
                constitutional = r
            )
        )
        assertEquals(0, composed.promotedDCount)
        assertEquals(composed.manifestInCount, composed.contextICount)
        assertEquals(r.manifest.findings.size, composed.manifestInCount)
        val v = V527ReportVerifier.verifyText(composed.plainText, mapOf(1 to quoteA, 2 to "This page does not contain the quoted text."))
        assertTrue(v.failedTests.joinToString(), v.passed)
        assertTrue(composed.plainText.contains("failed source-presence re-check"))
        assertFalse(composed.plainText.contains("[D-01]"))
    }

    @Test
    fun emptyAiManifestStillProducesAcceptancePassingReport() {
        val input = V527ReportInput(
            sourceName = "Empty.pdf", sourceSha512 = "", sourceSizeBytes = 100L, totalPages = 1,
            constitutional = null, legacyFindings = null,
            integrityIndicators = emptyList(), pageTexts = mapOf(1 to "Page one text")
        )
        val composed = V527ReportComposer.build(input)
        val v = V527ReportVerifier.verifyText(composed.plainText, input.pageTexts)
        assertTrue("Acceptance failures: ${v.failedTests}", v.passed)
    }
}
