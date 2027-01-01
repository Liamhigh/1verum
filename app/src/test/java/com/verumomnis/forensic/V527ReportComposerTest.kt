package com.verumomnis.forensic

import com.verumomnis.forensic.core.V527Prompt
import com.verumomnis.forensic.crypto.Sha512
import com.verumomnis.forensic.engine.V527ReportComposer
import com.verumomnis.forensic.engine.V527ReportInput
import com.verumomnis.forensic.engine.V527ReportVerifier
import com.verumomnis.forensic.engine.ai.*
import com.verumomnis.forensic.model.*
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
            b2SummaryLines = listOf("B2 SEAL AUDIT: 2 PDF page(s) audited; end-of-file markers: 1.")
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

    private fun enginePair() = Contradiction(
        contradictionId = "C1", brainSource = "B1", type = ContradictionType.IMPLIED_CONTRADICTION, respondent = "Dana Mokoena",
        claimA = ContradictionClaim("Told the deal collapsed.", "f.pdf", "DOC001", page = 1, sha512 = "a"),
        claimB = ContradictionClaim("The deal went ahead.", "f.pdf", "DOC001", page = 2, sha512 = "a", speaker = "Dana Mokoena"),
        severity = Severity.HIGH, legalSignificance = "The statements differ on whether the transaction proceeded; " + "considered ".repeat(30),
        timestamp = "2026-12-31T00:00:00Z"
    )

    private fun engineOnlyInput() = V527ReportInput(
        sourceName = "Case.pdf", sourceSha512 = "ab", sourceSizeBytes = 100L, totalPages = 2,
        pageTexts = mapOf(
            1 to "Told the deal collapsed. The licence was issued in Dubai on 9 March 2025. The 5% deposit was critical on 2 May 2025.",
            2 to "The deal went ahead. A complaint was opened in South Africa on 1 March 2025."
        ),
        legacyFindings = ForensicFindings(
            documentsAnalyzed = 1, evidenceAtoms = emptyList(), contradictions = listOf(enginePair()), timeline = emptyList(),
            legalMappings = emptyList(), jurisdiction = "", brainVerdicts = emptyMap()
        ),
        integrityIndicators = listOf("PAGE_FONT_SET_CHANGE: Case.pdf PDF pages [3, 42, 43] (274 page(s) total) use fonts absent from PDF page 1 — integrity signal; new chapters or appended pages also change fonts, examine original"),
        b2SummaryLines = listOf("B2 SEAL AUDIT: 2 PDF page(s) audited", "B2 VISUAL COVERAGE: Case.pdf — 1 of 2 page(s) screened (page cap 1)")
    )

    @Test
    fun enginePairsAreCountedEverywhereAndEachStatementNamesOnlyItsOwnSpeaker() {
        val composed = V527ReportComposer.build(engineOnlyInput())
        val text = composed.plainText
        val v = V527ReportVerifier.verifyText(text, engineOnlyInput().pageTexts)
        assertTrue("Acceptance failures: ${v.failedTests}", v.passed)
        assertTrue(text.contains("promoted to [D]; 1 context"))
        assertTrue(text.contains("1 engine-retained finding(s) entered report post-processing and 1 are rendered"))
        assertTrue(text.contains("context/re-tiered entries: 1;"))
        assertTrue(text.lines().single { it.startsWith("Statement A:") }.contains("Person: Not stated on PDF page: 1"))
        assertTrue(text.lines().single { it.startsWith("Statement B:") }.contains("Person: Dana Mokoena"))
        assertTrue("no word is cut in half", text.lines().single { it.startsWith("Reason held") }.endsWith(" considered…"))
    }

    @Test
    fun aPairTheEngineFoundStandsBesideTheAiEntriesAndIsNotPrintedTwice() {
        fun pair(a: String, b: String) = engineOnlyInput().legacyFindings!!.copy(contradictions = listOf(enginePair().let {
            it.copy(claimA = it.claimA.copy(text = a), claimB = it.claimB.copy(text = b))
        }))
        val pages = mapOf(1 to "$quoteA The lease was signed.", 2 to "$quoteB The lease was never signed.")
        val input = V527ReportInput(sourceName = "Case.pdf", sourceSha512 = "ab".repeat(32), sourceSizeBytes = 1L, totalPages = 2, pageTexts = pages, constitutional = runEngine())
        val other = V527ReportComposer.build(input.copy(legacyFindings = pair("The lease was signed.", "The lease was never signed.")))
        assertEquals(1, other.promotedDCount)
        assertTrue(other.plainText.contains("[I-LEG-1]") && other.plainText.contains("2 engine-retained finding(s) entered report post-processing and 2 are rendered"))
        val checked = V527ReportVerifier.verifyText(other.plainText, pages)
        assertTrue(checked.failedTests.joinToString(), checked.passed)
        assertFalse(V527ReportComposer.build(input.copy(legacyFindings = pair(quoteA, quoteB))).plainText.contains("I-LEG"))
    }

    @Test
    fun timelineIsInDateOrderWithPagesAndKeepsTheDocumentsOwnWords() {
        val entries = V527ReportComposer.build(engineOnlyInput()).plainText.lines().filter { it.startsWith("• ") && it.contains("2025 — ") }
        assertEquals(listOf("1 March 2025", "9 March 2025", "2 May 2025"), entries.map { it.removePrefix("• ").substringBefore(" — ") })
        assertTrue(entries[0].endsWith("(PDF page: 2)"))
        assertTrue("evidence is never reworded", entries[2].contains("\"The 5% deposit was critical on 2 May 2025.\""))
    }

    @Test
    fun eachCountryTheRecordNamesHasItsLawAndEachNoteStandsOnce() {
        val text = V527ReportComposer.build(engineOnlyInput()).plainText
        assertTrue(text.contains("Jurisdictions Mapped | United Arab Emirates and South Africa"))
        assertTrue(text.lines().any { it.startsWith("UAE | ") } && text.lines().any { it.startsWith("South Africa | ") })
        val onlyUae = V527ReportComposer.build(engineOnlyInput().copy(jurisdictionLabel = "United Arab Emirates")).plainText
        assertFalse(onlyUae.lines().any { it.startsWith("South Africa | ") })
        assertEquals(1, Regex("page cap 1").findAll(text).count())
        assertTrue(text.contains("FI-01 [PAGE_FONT_SET_CHANGE] [E] — Pages: PDF page: 3, PDF page: 42, PDF page: 43 "))
        assertTrue(text.contains("examine original.\n"))
        assertFalse(text.contains("Anchoring | Anchoring"))
        assertFalse(text.contains("Observation: [E]"))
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
