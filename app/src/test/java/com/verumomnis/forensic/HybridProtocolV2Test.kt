package com.verumomnis.forensic

import com.verumomnis.forensic.crypto.Sha512
import com.verumomnis.forensic.engine.ReportGenerator
import com.verumomnis.forensic.engine.ai.*
import com.verumomnis.forensic.model.BehavioralAnalysis
import com.verumomnis.forensic.model.Contradiction
import com.verumomnis.forensic.model.ContradictionCategory
import com.verumomnis.forensic.model.ContradictionClaim
import com.verumomnis.forensic.model.FinancialAnalysis
import com.verumomnis.forensic.model.ForensicFindings
import com.verumomnis.forensic.model.Severity
import com.verumomnis.forensic.model.TaxResult
import org.junit.Assert.*
import org.junit.Test
import java.time.Instant

/** Behaviour locks for sealed Hybrid Protocol v2 (VO-AD96C92E8278). */
class HybridProtocolV2Test {
    private val now = "2026-12-24T00:10:00Z"
    private val quoteA = "Alice: Paid R50,000 on 12/12/2026."
    private val quoteB = "Bob: No payment was made on 12/12/2026."
    private val constitutionText = "Constitution v8 test text"
    private val constitution = ConstitutionSnapshot("8.0", constitutionText, Sha512.hash(constitutionText))
    private val finalLine = "The verdict on any named person is reserved for the court."

    private fun doc(
        pages: List<String> = listOf("$quoteA\n$quoteB"),
        track: String = LegalTrack.CIVIL
    ): SealedDocumentInput {
        val bytes = pages.joinToString("\n---PAGE---\n").toByteArray()
        return SealedDocumentInput(
            id = "DOC1", title = "bundle.pdf", sealId = "VO-111122223333",
            originalSha512 = Sha512.hash(bytes),
            pages = pages.mapIndexed { i, p -> SealedPageText(i + 1, p, Sha512.hash(p)) },
            originalBytes = bytes, track = track
        )
    }

    private fun paired(
        contradiction: String = "These cannot both be true because Alice states payment of R50,000 was made and Bob states no payment was made.",
        reconciliation: String = "",
        tamper: AllegedTampering? = null
    ) = RawCandidate(
        id = "P1", title = "Payment contradiction", classification = "D",
        sideA = RawSide("Alice", Anchor("DOC1", 1, quoteA)),
        sideB = RawSide("Bob", Anchor("DOC1", 1, quoteB)),
        contradiction = contradiction, reconciliationReason = reconciliation,
        allegedTampering = tamper, track = LegalTrack.CIVIL
    )

    private fun review(verdict: String = "PASS") = ReviewResult(
        verdict = verdict,
        reasons = listOf("Compared against sealed page text."),
        reviewer = "Liam Highcock",
        reviewedAt = now
    )

    private class FakeModel(
        private val batch: ModelExtractionBatch,
        private val attackResult: AntithesisResult = AntithesisResult("PASS", listOf("No reconciliation survives."), "a".repeat(128))
    ) : ConstitutionalAiModel {
        override val modelId = "v2-test-model"
        override fun extract(request: ExtractionRequest): ModelExtractionBatch = batch
        override fun attack(candidate: Candidate, request: ExtractionRequest) = attackResult
    }

    private class FixedReviewer(private val result: ReviewResult) : HumanReviewer {
        override fun review(candidate: Candidate): ReviewResult = result
    }

    private fun run(
        candidates: List<RawCandidate>,
        pages: List<String> = listOf("$quoteA\n$quoteB"),
        reviewer: ReviewResult? = review(),
        synthesis: String = "",
        missing: List<String> = emptyList(),
        attack: AntithesisResult = AntithesisResult("PASS", listOf("No reconciliation survives."), "a".repeat(128)),
        track: String = LegalTrack.CIVIL
    ): ConstitutionalExtractionResult {
        val model = FakeModel(ModelExtractionBatch(candidates, "b".repeat(128), null, missing, synthesis), attack)
        val human: HumanReviewer = if (reviewer == null) MissingHumanReviewer() else FixedReviewer(reviewer)
        return ConstitutionalExtractionEngine.runExtraction(
            constitution, listOf(doc(pages, track)), model, human, track = track
        )
    }

    @Test
    fun producesTwoDocumentsAndReadableReportIsNotBlockedByPendingHumanReview() {
        val r = run(listOf(paired()), reviewer = null)
        assertFalse(r.release.authorized)
        assertEquals(ConstitutionalExtractionEngine.STATUS_PENDING, r.status)
        assertTrue(r.releasedReport.isNotBlank())
        assertTrue(r.ledgerReport.isNotBlank())

        // Four-part page-8 flow + all §09 Report sections present and in order.
        val report = r.releasedReport
        val order = listOf(
            "EXECUTIVE SYNTHESIS",
            "1. THE STORY THE RECORD TELLS",
            "ONE CHRONOLOGY",
            "2. WHAT THE DOCUMENTS ACTUALLY SAY",
            "3. WHERE THE RECORD CONTRADICTS ITSELF",
            "4. WHAT THE RECORD DOES NOT SHOW",
            "BACKGROUND CHARTER OR CONTRACT SCHEDULE",
            "DUPLICATE MAP",
            "TABLES — FINANCIAL RECONCILIATION, MISSING DOCUMENTS, REJECTED OR NOT-FOUND REGISTER",
            "ENGINE VERIFICATION LEDGER",
            "COVERAGE LEDGER"
        )
        var lastIdx = -1
        order.forEach { heading ->
            val idx = report.indexOf(heading)
            assertTrue("Missing or out-of-order heading <$heading>", idx > lastIdx)
            lastIdx = idx
        }
        // Side-by-side [D]-test pair is visible even though release gate is closed.
        assertContains(report, "Quote A")
        assertContains(report, "Quote B")
        assertContains(report, quoteA)
        assertContains(report, quoteB)
        assertContains(report, "ENGINE-ACCEPTED — CONSTITUTIONAL REVIEW PENDING")
        assertFalse(report.contains("CONSTITUTIONALLY VERIFIED — DOCUMENTED"))
        assertContains(report, "Anchoring: not performed")
        assertContains(report, "Verify at verumglobal.foundation/verify.html")
        assertContains(report, "dismissed on standing only")

        assertEquals(finalLine, report.lines().last())
        assertEquals(finalLine, r.ledgerReport.lines().last())
        assertEquals(Sha512.hash(r.releasedReport), r.release.completeReportSha512)
        assertEquals(Sha512.hash(r.ledgerReport), r.manifest.ledgerSha512)
    }

    @Test
    fun dTestSeparatesTrueNegationFromFalsePairingAndKeepsContextWithReason() {
        val falsePair = paired(
            contradiction = "Different payment occasions are both recorded.",
            reconciliation = "Passage A records a December payment while Passage B addresses a separate November statement."
        )
        val r = run(listOf(falsePair))
        assertTrue(r.release.authorized) // human PASS reviewed it as context
        assertEquals("I", r.manifest.findings.single().contextTier)
        assertEquals(ConstitutionalExtractionEngine.STATUS_PENDING, r.manifest.findings.single().states.constitutionalState)

        val verifiedRegister = sectionOf(r.releasedReport, "CONTRADICTION REGISTER", "SIDE-BY-SIDE [D]-TEST PAIRS")
        assertFalse("False pairing must not be in verified Contradiction register", verifiedRegister.contains(quoteA))
        assertContains(r.releasedReport, "[I] context")
        assertContains(r.releasedReport, "Passage A records a December payment")
        assertContains(r.ledgerReport, "Passage A records a December payment")
        assertEquals(finalLine, r.releasedReport.lines().last())
    }

    @Test
    fun trueDContradictionAppearsInVerifiedRegisterWithExplicitSentence() {
        val r = run(listOf(paired()))
        assertTrue(r.release.authorized)
        assertEquals(ConstitutionalExtractionEngine.STATUS_VERIFIED, r.status)
        val register = sectionOf(r.releasedReport, "CONTRADICTION REGISTER", "SIDE-BY-SIDE [D]-TEST PAIRS")
        assertContains(register, "[D] 1. Payment contradiction")
        assertContains(register, "These cannot both be true because Alice states payment of R50,000 was made")
        assertContains(register, "CONSTITUTIONALLY VERIFIED")
        assertEquals(finalLine, r.releasedReport.lines().last())
    }

    @Test
    fun quotationOnAnotherPageOfSealedBundleIsKeptWithCorrectPageNoted() {
        val q = "Signed by Daniel on 14/12/2026."
        val pages = listOf("Cover page without signature.", "Middle page.", q)
        val raw = RawCandidate(
            id = "CROSS", title = "Signature fact", classification = "D",
            sideA = RawSide("Daniel", Anchor("DOC1", 1, q)),
            sideB = null,
            contradiction = "Daniel signed on the recorded date."
        )
        val r = run(listOf(raw), pages = pages)
        val finding = r.manifest.findings.single()
        assertEquals(3, finding.candidate.sideA.page)
        assertEquals(1, finding.candidate.sideA.citedPage)
        assertEquals("EXACT_OTHER_PAGE", finding.candidate.sideA.matchMethod)
        assertContains(r.releasedReport, "PDF page 3")
        assertContains(r.releasedReport, "correct page noted")
    }

    @Test
    fun unrelocatedSideAQuoteLineRemovedLoggedAndFindingRetainedInBothDocuments() {
        val bad = "This quotation is nowhere inside the sealed bundle."
        val raw = paired().copy(sideA = RawSide("Alice", Anchor("DOC1", 1, bad)))
        val r = run(listOf(raw))
        assertTrue(r.manifest.findings.isEmpty())
        assertEquals(1, r.manifest.retainedFlagged.size)
        assertFalse(r.release.authorized)

        val rej = r.manifest.rejections.single { it.stage == "GATE_A_UNSUPPORTED_LINE" }
        assertTrue(rej.citedQuotes.contains(bad))
        assertTrue(rej.reason.isNotBlank())
        // Rejected or not-found register in Report lists the removed line with reason.
        assertContains(r.releasedReport, bad)
        assertContains(r.releasedReport, "Removed or cited line (not verified as an anchor)")
        // Finding itself is kept and flagged in Report context section and in Ledger.
        assertContains(r.releasedReport, "[I] retained flagged entry")
        assertContains(r.ledgerReport, "This quotation is nowhere inside the sealed bundle.")
        assertEquals(finalLine, r.ledgerReport.lines().last())
    }

    @Test
    fun unrelocatedSideBLineRemovedFindingKeptAsContextNeverDeleted() {
        val badB = "Bob never said this exact sentence."
        val raw = paired().copy(sideB = RawSide("Bob", Anchor("DOC1", 1, badB)))
        val r = run(listOf(raw))
        assertEquals(1, r.manifest.findings.size)
        val f = r.manifest.findings.single()
        assertNull(f.candidate.sideB)
        assertEquals("I", f.contextTier)
        assertFalse(r.release.authorized)
        assertTrue(r.manifest.rejections.any { it.stage == "GATE_A_UNSUPPORTED_LINE" && it.citedQuotes.contains(badB) })
        assertContains(r.ledgerReport, badB)
        assertContains(r.ledgerReport, "Bob")
    }

    @Test
    fun failedAntithesisAndFailedHumanReviewAreRetainedAsFlaggedContext() {
        val r = run(
            listOf(paired()),
            reviewer = review("FAIL"),
            attack = AntithesisResult("FAIL", listOf("Both quotes concern separate invoices."), "a".repeat(128))
        )
        assertFalse(r.release.authorized)
        assertEquals(1, r.manifest.findings.size)
        val f = r.manifest.findings.single()
        assertEquals("I", f.contextTier)
        assertEquals(ConstitutionalExtractionEngine.STATUS_PENDING, f.states.constitutionalState)
        assertTrue(r.manifest.rejections.any { it.stage == "ANTITHESIS" })
        assertContains(r.releasedReport, "separate invoices")
        assertContains(r.ledgerReport, "separate invoices")
    }

    @Test
    fun backgroundClausesDuplicateMapMissingDocumentsAndSynthesisRenderedWithoutNarrativeDuplication() {
        val page = "$quoteA\nClause 4.2: notice in writing."
        val pages = listOf(page, "unique middle page", page)
        val bg = RawCandidate(
            id = "BG1", title = "Notice clause", classification = "D",
            sideA = RawSide("Contract", Anchor("DOC1", 1, "Clause 4.2: notice in writing.")),
            sideB = null, contradiction = "Notice must be given in writing.",
            entryType = "BACKGROUND_CLAUSE", clause = "4.2", documentType = "Contract"
        )
        val r = run(
            listOf(bg), pages = pages,
            synthesis = "The bundle records a payment dispute and a written notice clause.",
            missing = listOf("Signed annexure B (referred to but not in bundle)")
        )
        assertContains(r.releasedReport, "The bundle records a payment dispute and a written notice clause.")
        val bgSection = sectionOf(r.releasedReport, "BACKGROUND CHARTER OR CONTRACT SCHEDULE", "DUPLICATE MAP")
        assertContains(bgSection, "4.2")
        assertContains(bgSection, "Notice must be given in writing")
        // One chronology heading only in Report.
        assertEquals(1, r.releasedReport.split("ONE CHRONOLOGY").size - 1)
        val dupSection = sectionOf(r.releasedReport, "DUPLICATE MAP", "TABLES —")
        assertContains(dupSection, "DOC1 page 1")
        assertContains(dupSection, "DOC1 page 3")
        assertContains(r.releasedReport, "Signed annexure B (referred to but not in bundle)")
    }

    @Test
    fun anchorFieldsNeverInventMissingMetadata() {
        val r = run(listOf(paired()))
        assertContains(r.releasedReport, "Document type: Not stated in source")
        assertContains(r.releasedReport, "Clause or paragraph: Not stated in source")
        assertContains(r.ledgerReport, "Not stated in source")

        val emailRaw = paired().copy(
            documentType = "Email", recipient = "bob@example.org",
            subject = "Settlement", anchorDate = "12/12/2026"
        )
        val emailRun = run(listOf(emailRaw))
        assertContains(emailRun.ledgerReport, "Recipient: bob@example.org")
        assertContains(emailRun.ledgerReport, "Subject: Settlement")
    }

    @Test
    fun crossTrackQuoteContentIsNeverBorrowedIntoAnotherTrackDocument() {
        val crossSecret = "CRIMINAL-ONLY-QUOTE-NEVER-BORROW"
        val cross = paired().copy(
            track = LegalTrack.CRIMINAL,
            sideA = RawSide("CriminalActor", Anchor("DOC1", 1, crossSecret))
        )
        val r = run(listOf(cross), track = LegalTrack.CIVIL)
        assertEquals("TRACK_SEPARATION", r.manifest.rejections.single().stage)
        assertFalse(r.releasedReport.contains(crossSecret))
        assertFalse(r.ledgerReport.contains(crossSecret))
        assertTrue(r.release.checks.first { it.name == "ZERO_SILENT_DROPS" }.passed)
    }

    @Test
    fun noScoresOrPercentagesAndExactFinalLineInReportGeneratorSealedBody() {
        val r = run(listOf(paired()))
        assertFalse(r.releasedReport.contains("%"))
        assertFalse(r.ledgerReport.contains("%"))
        assertFalse(r.releasedReport.contains("Confidence:"))
        assertFalse(r.releasedReport.contains("/10"))

        val claimA = ContradictionClaim(quoteA, "bundle.pdf", "DOC1", 1, 1, Sha512.hash(quoteA))
        val claimB = ContradictionClaim(quoteB, "bundle.pdf", "DOC1", 1, 2, Sha512.hash(quoteB))
        val findings = ForensicFindings(
            documentsAnalyzed = 1,
            evidenceAtoms = emptyList(),
            contradictions = listOf(
                Contradiction(
                    contradictionId = "C-1", brainSource = "B1", category = ContradictionCategory.OTHER,
                    respondent = "Alice", claimA = claimA, claimB = claimB, severity = Severity.HIGH,
                    legalSignificance = "Review required", councilStatus = "ACCEPTED",
                    timestamp = now
                )
            ),
            timeline = emptyList(),
            legalMappings = emptyList(),
            jurisdiction = "ZA",
            financial = FinancialAnalysis(
                companyTax = TaxResult(1000.0, 0.27, 270.0, "ZAR", "ZA")
            ),
            behavioral = BehavioralAnalysis(score = 0.85),
            brainVerdicts = mapOf("B1" to "ACCEPTED")
        )
        val sealed = ReportGenerator.generate(
            findings = findings, caseName = "V2TEST", now = Instant.parse(now),
            constitutionalAi = r, constitutionalAiStatus = r.status
        )
        assertFalse("No % may appear in sealed report body", sealed.body.contains("%"))
        assertFalse(sealed.body.contains("/10"))
        assertFalse(sealed.body.contains("Confidence:"))
        assertFalse(sealed.body.contains("Behavioural score:"))
        assertEquals(finalLine, sealed.body.trimEnd().lines().last())
        assertTrue(sealed.body.contains("VO-AD96C92E8278"))
    }

    private fun sectionOf(text: String, startMarker: String, endMarker: String): String {
        val start = text.indexOf(startMarker)
        val end = text.indexOf(endMarker, startIndex = start + startMarker.length)
        assertTrue("Section $startMarker missing", start >= 0)
        assertTrue("Section $endMarker missing", end > start)
        return text.substring(start, end)
    }

    private fun assertContains(actual: String, expected: String) {
        assertTrue("Expected <$expected> inside <$actual>", actual.contains(expected))
    }
}
