package com.verumomnis.forensic

import com.verumomnis.forensic.engine.*
import com.verumomnis.forensic.engine.contradiction.*
import com.verumomnis.forensic.model.*
import org.junit.Assert.*
import org.junit.Test
import kotlinx.serialization.json.Json
import kotlinx.serialization.decodeFromString
import java.time.Instant

/** Synthetic fixtures reproducing failure shapes from a supplied device report. */
class ReportQualityRegressionTest {
    private val now = Instant.parse("2026-11-25T12:00:00Z")
    private fun doc(text: String) = EvidenceDocument(
        evidenceId = "DOC001", fileName = "bundle.pdf", type = "pdf",
        text = text, sha512 = "a".repeat(128)
    )
    private fun claim(id: String, text: String, type: EngineStatementType = EngineStatementType.CLAIM) =
        EngineClaim(id, "CONTRACT_VALIDITY", "states", text, "Morgan Lee", sourceType = type)

    @Test fun artifactsAreNotClaimInputsAndSourceTextIsUnchanged() {
        val source = listOf(
            "Federal and Local Government Departments, Courts, Banks and other commercial entities and",
            "File: Section_12_Witness_Statement.pdf",
            "V\u0000e\u0000r\u0000u\u0000m\u0000 Omnis patent Pending",
            "Verum Omnis patent Pending",
            "Morgan Lee states the export agreement was binding."
        ).joinToString("\n")
        val atoms = ClaimExtractor.extractFromText(source, "source.pdf")
        val claims = ClaimExtractor.extractClaims(atoms)
        assertEquals(1, claims.size)
        assertEquals("Morgan Lee", claims.single().actor)
        assertEquals(5, atoms.last().lineNumber)
        assertEquals(source, doc(source).text)
    }

    @Test fun selfComparisonsAreNotPublishedAsContradictions() {
        val findings = ForensicService.scan(listOf(doc(
            "Morgan Lee states the expired contract requires a final payment.\n" +
                "Morgan Lee states the expired contract requires a final payment."
        )), now).findings
        assertTrue(findings.contradictions.all {
            EvidenceTextQuality.comparisonKey(it.claimA.text) != EvidenceTextQuality.comparisonKey(it.claimB.text)
        })
    }

    @Test fun formattingDoesNotMakeIdenticalTextAConflict() {
        assertFalse(EvidenceTextQuality.isDistinctUsablePair("Final demand was sent.", " FINAL   DEMAND was sent. "))
    }

    @Test fun unrelatedJudicialAndDocumentTextDoNotConflict() {
        val claims = listOf(
            claim("a", "The court records a hearing about the export contract.", EngineStatementType.JUDICIAL_RECORD),
            claim("b", "The agreement clause provides a postal delivery address.", EngineStatementType.CONTRACT_CLAUSE)
        )
        assertTrue(ContradictionDetectors.detectJudicialVsDocumentary(claims).isEmpty())
    }

    @Test fun genuineOpposingJudicialPropositionsAreRetained() {
        val claims = listOf(
            claim("a", "The agreement was never binding on either party.", EngineStatementType.JUDICIAL_RECORD),
            claim("b", "The agreement clause confirms the contract is binding and enforceable.", EngineStatementType.CONTRACT_CLAUSE)
        )
        assertEquals(1, ContradictionDetectors.detectJudicialVsDocumentary(claims).size)
    }

    @Test fun explicitDatedTransactionAttributionsRemainReviewable() {
        val report = VerumContradictionEngine(caseId = "QUALITY").processFromTexts(listOf(
            "On 10 March 2025 Morgan stated the deal fell through and the client was never invoiced.",
            "On 6 April 2025 Morgan admitted that Pat completed the deal on 13 March 2025."
        ))
        assertTrue(report.contradictions.any {
            it.propositionAActor == "Morgan" && it.propositionBActor == "Morgan" &&
            EvidenceTextQuality.isDistinctUsablePair(it.propositionAText, it.propositionBText)
        })
    }

    @Test fun courtMentionAloneDoesNotEstablishJudicialRecord() {
        val claims = ClaimExtractor.extractClaims(ClaimExtractor.extractFromText(
            "Banks and courts provide public services.\nThe court held the agreement was binding.", "source"
        ))
        assertEquals(EngineStatementType.CLAIM, claims[0].sourceType)
        assertEquals(EngineStatementType.JUDICIAL_RECORD, claims[1].sourceType)
    }

    @Test fun addresseeAndInstitutionMentionsAreNotSpeakers() {
        val claims = ClaimExtractor.extractClaims(ClaimExtractor.extractFromText(
            "I remain honest. Ball's in your court Morgan Lee.\n" +
                "The notice mentions RAKEZ and Morgan Lee.\nMorgan Lee stated the agreement was binding.",
            "source"
        ), getCaseConfig("greensky"))
        assertEquals(listOf("UNKNOWN", "UNKNOWN", "Morgan Lee"), claims.map { it.actor })
    }

    @Test fun lowerCaseProseIsNotAFullPersonName() {
        val people = EntityExtractor.extractPersons(listOf(doc(
            "From: have your\nFrom: accounting firm has\nFrom: Morgan Lee\nFrom: Pat Taylor"
        ))).map { it.name }
        assertEquals(listOf("Morgan Lee", "Pat Taylor"), people)
    }

    @Test fun aDossierDoesNotInheritItsFirstSenderForEveryClaim() {
        val source = doc("From: Morgan Lee\nThe agreement was binding.\n" +
            (1..12).joinToString("\n") { "Unrelated dossier content $it." } +
            "\nFrom: Pat Taylor\nThe agreement was not binding.")
        assertEquals("Pat Taylor", EntityExtractor.authorOfClaim(source, "The agreement was not binding.", 0, 16))
        assertNull(EntityExtractor.authorOfClaim(source, "Unrelated dossier content 12.", 0, 14))
    }

    @Test fun substringsAndOneClaimCannotProvePostExpiryEnforcement() {
        assertTrue(ContradictionDetectors.detectPostExpiryEnforcement(listOf(
            claim("a", "Morgan Lee states the amended contract is binding."),
            claim("b", "Morgan Lee states the contract requires payment.")
        )).isEmpty())
        assertTrue(ContradictionDetectors.detectPostExpiryEnforcement(listOf(
            claim("a", "The expired agreement requires payment.")
        )).isEmpty())
    }

    @Test fun fileLevelSignalsAndUnrelatedDatesDoNotApproveAClaimPair() {
        val candidate = Contradiction(
            contradictionId = "C-001", brainSource = "B1",
            category = ContradictionCategory.CONTRACT_VALIDITY, type = ContradictionType.DIRECT_NEGATION,
            respondent = "Unidentified person",
            claimA = ContradictionClaim("The export agreement was not binding.", "bundle.pdf", "DOC001", 1, 1, "a"),
            claimB = ContradictionClaim("The export agreement was binding.", "bundle.pdf", "DOC001", 2, 1, "a"),
            severity = Severity.HIGH, description = "Candidate", legalSignificance = "Review required",
            applicableLaw = emptyList(), confidence = Confidence.HIGH, timestamp = now.toString()
        )
        val findings = ForensicFindings(
            documentsAnalyzed = 1, jurisdiction = "ZA",
            evidenceAtoms = emptyList(), legalMappings = emptyList(), brainVerdicts = emptyMap(),
            contradictions = listOf(candidate),
            documentForensics = listOf("DOC001 metadata creator tool warning"),
            timeline = listOf(TimelineEvent(
                eventId = "E1", dateTime = "2026-01-01", description = "Unrelated event in the same bundle",
                evidenceId = "DOC001", sha512 = "a"
            ))
        )
        val evaluated = BrainCouncil.evaluate(findings)
        assertNotEquals("ACCEPTED", evaluated.contradictions.single().councilStatus)
        assertFalse(evaluated.contradictions.single().confirmingBrains.contains("B2-DocumentBrain"))
        assertFalse(evaluated.contradictions.single().confirmingBrains.contains("B5-TimelineBrain"))
        val emitted = Json.decodeFromString<com.verumomnis.forensic.engine.FindingsJsonEmitter.FindingsJsonDocument>(
            com.verumomnis.forensic.engine.FindingsJsonEmitter.emit(evaluated, "Fixture", now)
        )
        assertEquals(0, emitted.engine_verified_count)
        assertEquals(1, emitted.engine_candidate_count)
        assertEquals(
            com.verumomnis.forensic.engine.FindingsJsonEmitter.STATUS_ENGINE_CANDIDATE,
            emitted.contradictions.single().verification_status
        )
        assertEquals("INSUFFICIENT", emitted.contradictions.single().council_status)
        val report = ReportGenerator.generate(evaluated, "Fixture", now)
        assertTrue(report.executiveSummary.contains("1 distinct text-pair candidate"))
        assertTrue(report.executiveSummary.contains("0 met the engine's corroboration rules"))
    }
}
