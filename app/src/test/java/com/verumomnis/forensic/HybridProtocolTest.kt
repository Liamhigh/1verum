package com.verumomnis.forensic

import com.verumomnis.forensic.crypto.Sha512
import com.verumomnis.forensic.engine.ai.*
import com.verumomnis.forensic.seal.SealV2IntegrityChecker
import org.junit.Assert.*
import org.junit.Test

/** Hybrid Protocol v3-4 lineage behaviour locks (originally v2 VO-AD96C92E8278). */
class HybridProtocolTest {
    private val now = "2026-12-23T20:00:00Z"
    private val quoteA = "Alice: Paid R50,000 on 12/12/2026."
    private val quoteB = "Bob: No payment was made on 12/12/2026."
    private val text = "$quoteA\n$quoteB"
    private val constitutionText = "Sealed v8 rules for test"
    private val constitution = ConstitutionSnapshot("8.0", constitutionText, Sha512.hash(constitutionText))

    private val law = VerifiedLegalReference(
        "Test Act", "s 3", "ZA", "https://example.gov.za/act", "Reviewer", now
    )

    private fun doc(
        track: String = LegalTrack.CIVIL,
        pageOne: String = quoteA,
        pageTwo: String = quoteB
    ): SealedDocumentInput {
        val pages = listOf(pageOne, pageTwo)
        val bytes = pages.joinToString("\n").toByteArray()
        return SealedDocumentInput(
            id = "DOC1", title = "sealed.pdf", sealId = "VO-ABCDEF123456",
            originalSha512 = Sha512.hash(bytes),
            pages = pages.mapIndexed { i, t -> SealedPageText(i + 1, t, Sha512.hash(t)) },
            originalBytes = bytes, track = track
        )
    }

    private fun raw(
        textA: String = quoteA,
        contradiction: String = "These cannot both be true because Alice states payment was made and Bob states no payment was made.",
        title: String = "Payment contradiction",
        track: String? = null,
        tamper: AllegedTampering? = null,
        proposals: List<LegalProposal> = emptyList()
    ) = RawCandidate(
        id = "C1", title = title, classification = "D",
        sideA = RawSide("Alice", Anchor("DOC1", 1, textA)),
        sideB = RawSide("Bob", Anchor("DOC1", 2, quoteB)),
        contradiction = contradiction, allegedTampering = tamper,
        legalProposals = proposals, track = track
    )

    private fun review(material: Boolean = false) = ReviewResult(
        verdict = "PASS", reasons = listOf("Checked against sealed pages."),
        reviewer = "Investigator of record", reviewedAt = now,
        legalReferences = if (material) listOf(law) else emptyList(),
        legallyMaterial = material
    )

    private class Model(private val candidates: List<RawCandidate>) : ConstitutionalAiModel {
        override val modelId = "test-model"
        private var emitted = false
        override fun extract(request: ExtractionRequest): ModelExtractionBatch {
            val out = if (request.comparisonWindow == null && !emitted) candidates else emptyList()
            if (out.isNotEmpty()) emitted = true
            return ModelExtractionBatch(out, "b".repeat(128))
        }
        override fun attack(candidate: Candidate, request: ExtractionRequest): AntithesisResult =
            AntithesisResult("PASS", listOf("Unreconciled."), "a".repeat(128))
    }

    private class Reviewer(private val r: ReviewResult) : HumanReviewer {
        override fun review(candidate: Candidate): ReviewResult = r
    }

    @Test
    fun unrelocatedPropositionFigureAndPageReference_lineRemovedFindingKeptAndFlagged() {
        val figureRun = ConstitutionalExtractionEngine.runExtraction(
            constitution, listOf(doc()),
            Model(listOf(raw(contradiction = "Bob owed R99,999 instead."))),
            Reviewer(review())
        )
        assertEquals(1, figureRun.manifest.findings.size)
        val flagged = figureRun.manifest.findings.single()
        assertEquals("I", flagged.contextTier)
        assertFalse(flagged.candidate.propositionVerified)
        val fRej = figureRun.manifest.rejections.single { it.stage == "GATE_A_UNSUPPORTED_LINE" }
        assertContains(fRej.reason, "date/figure")
        assertFalse(figureRun.release.authorized)
        assertTrue(figureRun.ledgerReport.contains("Bob owed R99,999 instead."))

        val pageRun = ConstitutionalExtractionEngine.runExtraction(
            constitution, listOf(doc()),
            Model(listOf(raw(contradiction = "As recorded on page 9, payment conflicted."))),
            Reviewer(review())
        )
        assertEquals(1, pageRun.manifest.findings.size)
        assertFalse(pageRun.manifest.findings.single().candidate.propositionVerified)
        assertContains(pageRun.manifest.rejections.single { it.stage == "GATE_A_UNSUPPORTED_LINE" }.reason, "page reference")
    }

    @Test
    fun civilAndCriminalTracksAreSeparatedEndToEnd() {
        try {
            ConstitutionalExtractionEngine.runExtraction(
                constitution, listOf(doc(LegalTrack.CIVIL), doc(LegalTrack.CRIMINAL)),
                Model(listOf(raw())), Reviewer(review()), track = LegalTrack.CIVIL
            )
            fail("Mixed-track corpus must be refused")
        } catch (e: IllegalArgumentException) {
            assertNotNull(e.message)
        }

        // Explicit cross-track candidate rejected by TRACK_SEPARATION.
        val crossCandidate = raw(track = LegalTrack.CRIMINAL)
        val crossRun = ConstitutionalExtractionEngine.runExtraction(
            constitution, listOf(doc(LegalTrack.CIVIL)), Model(listOf(crossCandidate)),
            Reviewer(review()), track = LegalTrack.CIVIL
        )
        assertEquals("TRACK_SEPARATION", crossRun.manifest.rejections.single().stage)

        val criminalQuote = "Alice: Criminal count was 2 charges on 13/12/2026."
        val crimDoc = doc(LegalTrack.CRIMINAL, pageOne = criminalQuote, pageTwo = "Bob: Disputed.")
        val crimRaw = raw(textA = criminalQuote, contradiction = "These cannot both be true because one states a charge count and the other disputes it.")
            .copy(sideB = RawSide("Bob", Anchor("DOC1", 2, "Bob: Disputed.")))
        val crimRun = ConstitutionalExtractionEngine.runExtraction(
            constitution, listOf(crimDoc), Model(listOf(crimRaw)),
            Reviewer(review()), track = LegalTrack.CRIMINAL
        )
        assertTrue(crimRun.release.authorized)
        assertEquals(LegalTrack.CRIMINAL, crimRun.manifest.track)
        assertContains(crimRun.releasedReport, "LEGAL TRACK: CRIMINAL")
    }

    @Test
    fun chronologySortsDatesFromQuotes_andUnverifiedLeadsAreLabelled() {
        val lead = LegalProposal("POPIA", "s 11", "ZA", "https://example.gov.za/popia")
        val result = ConstitutionalExtractionEngine.runExtraction(
            constitution, listOf(doc()), Model(listOf(raw(proposals = listOf(lead)))),
            Reviewer(review(material = false))
        )
        assertTrue(result.release.authorized)
        assertTrue(result.manifest.chronology.isNotEmpty())
        assertEquals("2026-12-12", result.manifest.chronology.first().sortKey)
        assertEquals("2026-12-12", result.manifest.chronology.maxOf { it.sortKey })
        assertContains(result.releasedReport, "UNVERIFIED LEAD ONLY")
        assertContains(result.releasedReport, "Materiality state: NOT ATTESTED")
    }

    @Test
    fun legallyMaterialRequiresAttestationAndCompleteLaws() {
        val attested = ConstitutionalExtractionEngine.runExtraction(
            constitution, listOf(doc()), Model(listOf(raw())), Reviewer(review(material = true))
        )
        assertTrue(attested.release.authorized)
        assertEquals(ConstitutionalExtractionEngine.STATUS_MATERIAL, attested.manifest.findings.single().states.materialityState)
        assertEquals("The verdict on any named person is reserved for the court.", attested.releasedReport.trim().lines().last())
        assertEquals("The verdict on any named person is reserved for the court.", attested.ledgerReport.trim().lines().last())
    }

    @Test
    fun integritySignalDirectsExaminationOfOriginal_andBrokenVoSeal2StructureEstablishesTamper() {
        val signalRun = ConstitutionalExtractionEngine.runExtraction(
            constitution, listOf(doc()), Model(listOf(raw(tamper = AllegedTampering("METADATA", "Suspicious tool")))),
            Reviewer(review())
        )
        assertEquals("INTEGRITY_SIGNAL", signalRun.manifest.findings.single().candidate.tamperStatus)
        assertContains(signalRun.releasedReport, "Examine the original document directly")

        val placeholderHex = ("VO-SEAL2|" + SealV2IntegrityChecker.HASH_PLACEHOLDER)
            .map { it.code.toString(16).uppercase().padStart(4, '0') }.joinToString("")
        val base = "%PDF-1.7\n$placeholderHex\n%%EOF\n".toByteArray(Charsets.US_ASCII)
        val (sealedHash, sealedBytes) = SealV2IntegrityChecker.embedSealedHash(base)
        assertTrue(SealV2IntegrityChecker.check(sealedBytes, sealedHash).match)
        val altered = sealedBytes + "\nALTERED-BYTES".toByteArray(Charsets.US_ASCII)
        assertFalse(SealV2IntegrityChecker.check(altered, sealedHash).match)

        val inspector = SourceStructuralInspector(java.time.Instant.parse(now))
        val baseCrimeBytes = altered
        val customDoc = SealedDocumentInput(
            id = "DOC1", title = "sealed.pdf", sealId = "VO-ABCDEF123456",
            originalSha512 = Sha512.hash(baseCrimeBytes),
            pages = listOf(SealedPageText(1, text, Sha512.hash(text))),
            originalBytes = baseCrimeBytes, track = LegalTrack.CIVIL
        )
        val customRaw = raw(tamper = AllegedTampering("ALTERATION", "Bytes changed after seal")).copy(
            sideB = RawSide("Bob", Anchor("DOC1", 1, quoteB))
        )
        val tamperRun = ConstitutionalExtractionEngine.runExtraction(
            constitution, listOf(customDoc), Model(listOf(customRaw)),
            Reviewer(review()),
            structuralInspector = inspector
        )
        val candidate = tamperRun.manifest.findings.single().candidate
        assertEquals("TAMPER_ESTABLISHED", candidate.tamperStatus)
        assertEquals("VO-SEAL2_SELF_INTEGRITY_RECOMPUTATION", candidate.structuralProof?.method)
        assertNotNull(candidate.structuralProof?.proofSha512)
    }

    private fun assertContains(actual: String, expected: String) {
        assertTrue("Expected <$expected> inside <$actual>", actual.contains(expected))
    }
}
