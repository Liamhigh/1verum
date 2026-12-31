package com.verumomnis.forensic

import com.verumomnis.forensic.engine.*
import com.verumomnis.forensic.engine.contradiction.*
import com.verumomnis.forensic.model.*
import com.verumomnis.forensic.update.DownloadedRules
import org.junit.Assert.*
import org.junit.After
import org.junit.Test
import java.time.Instant

/** Failure shapes independently checked against the supplied source pages. */
class ForensicEvidenceMatchingTest {
    private val now = Instant.parse("2026-12-06T16:10:02Z")
    private fun claim(id: String, text: String, actor: String = "UNKNOWN",
                      type: EngineStatementType = EngineStatementType.CLAIM) =
        EngineClaim(id, "CONTRACT_VALIDITY", "states", text, actor, sourceType = type,
            documentId = "bundle", sha512Hash = id)

    @After fun resetRules() { ContradictionDetectors.downloadedRulesProvider = { null } }

    @Test fun rhetoricalQuestionIsNotAGoodwillDenial() {
        val question = "If goodwill had no value, why did All Fuels include a clause specifically taking it away?"
        assertFalse(EvidenceTextQuality.isAssertedProposition(question))
        assertFalse(EvidenceTextQuality.hasOpposingProposition(question,
            "The goodwill forfeiture clause is an admission that the underlying right has value worth capturing."))
    }

    @Test fun aFeeMentionDoesNotCancelAnExplicitValueDenial() {
        assertEquals(-1, SubjectClassifier.polarity(ContradictionCategory.GOODWILL_VALUE,
            "The operators have no compensable goodwill for the R3.8M extension fee."))
        assertEquals(1, SubjectClassifier.polarity(ContradictionCategory.GOODWILL_VALUE,
            "The operators have compensable goodwill for the R3.8M extension fee."))
    }

    @Test fun aLongSealOverlayDoesNotMakeAnImagePageReadable() {
        val stamp = "Verum Omnis Sealed Evidence\nSource: allfuels NPA.PDF\nPage 8 of 310\n" +
            "VERUM OMNIS SEAL | case-ae76fb345af43329a368858b | ae76fb345af43329...77f3ac68 | ae76fb34\n" +
            "8/310\nVERIFY SEAL"
        assertFalse(EvidenceTextQuality.hasSubstantiveTextLayer(stamp, 30))
        assertTrue(EvidenceTextQuality.hasSubstantiveTextLayer(stamp + "\nThe lessee shall pay the rental amount on the first day of every month.", 30))
    }

    @Test fun contentsHeadingsDoNotEstablishAssetRecognitionOrDenial() {
        assertTrue(ContradictionDetectors.detectAssetValueDenial(listOf(
            claim("a", "7.1 Evidentiary Value of the Goodwill Forfeiture Clause for Law Enforcement"),
            claim("b", "3.1 28 Years of Goodwill Destroyed Without Compensation")
        )).isEmpty())
    }

    @Test fun ownerAndTenantAreNotTheSamePropertyParty() {
        assertTrue(ContradictionDetectors.detectConditionalClauseMisinvoked(listOf(
            claim("a", "(hereinafter referred to as \"Palmbili/Lessor\") under a Head Lease."),
            claim("b", "The Franchisee is not the owner of the Premises, but is the lessee in terms of a Lease. " +
                "Should the Lease terminate, this Agreement shall terminate.")
        )).isEmpty())
        assertTrue(ContradictionDetectors.detectConditionalClauseMisinvoked(listOf(
            claim("a", "The Franchisee is the lessee and this agreement shall terminate when its lease ends.", "Morgan"),
            claim("b", "The Franchisor is the owner of the premises.", "Morgan")
        )).isEmpty())
    }

    @Test fun samePartyOwnershipConflictRemainsReviewableWithoutDeclaringTerminationVoid() {
        val found = ContradictionDetectors.detectConditionalClauseMisinvoked(listOf(
            claim("a", "Morgan is the lessee and termination of this agreement follows when the lease ends.", "Morgan"),
            claim("b", "Morgan is the owner of the premises.", "Morgan")
        ))
        assertEquals(1, found.size)
        assertFalse(found.single().logicalPattern.patternDescription.contains("is void"))
    }

    @Test fun narrativeAboutAnotherCaseDoesNotContradictAnIntellectualPropertyClause() {
        val found = ContradictionDetectors.detectJudicialVsDocumentary(listOf(
            claim("a", "The court found the agreement had simply lapsed. The franchisee was evicted.",
                type = EngineStatementType.JUDICIAL_RECORD),
            claim("b", "The Franchisee does not, by virtue of this Franchise Agreement, obtain or have any right in the Trademarks.",
                type = EngineStatementType.CONTRACT_CLAUSE)
        ))
        assertTrue(found.isEmpty())
    }

    @Test fun contractualHypotheticalDoesNotEstablishThatAPaymentWasNotMade() {
        assertFalse(EvidenceTextQuality.hasOpposingProposition(
            "referred to in the Particular Terms paid by the Franchisee less all costs",
            "if any indebtedness of the Franchisee is not paid when due and such non-payment gives the creditor a right"))
    }

    @Test fun oppositePaymentWordsRequireTheSameInvoice() {
        assertFalse(EvidenceTextQuality.hasOpposingProposition(
            "Morgan states invoice 123 was paid.", "Morgan states invoice 456 was not paid."))
        assertTrue(EvidenceTextQuality.hasOpposingProposition(
            "Morgan states invoice 123 was paid.", "Morgan states invoice 123 was not paid."))
    }

    @Test fun actualOpposingAssertionsSurviveAndDistinctPairsAreNotCollapsedByUnknownActor() {
        val assertions = listOf(
            "Morgan states the export agreement was binding.",
            "Morgan states the export agreement was not binding.",
            "Morgan states the service agreement was binding.",
            "Morgan states the service agreement was not binding."
        )
        val findings = ForensicService.scan(listOf(EvidenceDocument(
            "DOC001", "bundle.pdf", "pdf", assertions.joinToString("\n"), "a".repeat(128)
        )), now).findings
        assertTrue(findings.contradictions.any { it.claimA.text.contains("export") && it.claimB.text.contains("export") })
        assertTrue(findings.contradictions.any { it.claimA.text.contains("service") && it.claimB.text.contains("service") })
        assertFalse(findings.contradictions.any {
            (it.claimA.text.contains("export") && it.claimB.text.contains("service")) ||
                (it.claimA.text.contains("service") && it.claimB.text.contains("export"))
        })
    }

    @Test fun eachSideOfAPairNamesOnlyTheSpeakerItsOwnPageGives() {
        val pages = listOf("Case summary\nThe export agreement was binding on the buyer.", "From: Dana Mokoena\nThe export agreement was not binding on the buyer.")
        val coverage = PdfExtractionCoverage(totalPages = 2, pages = pages.mapIndexed { i, t ->
            PageExtraction(i + 1, PageReadStatus.TEXT_LAYER, "embedded_text", t.length, t.length, extractedText = t)
        })
        val found = ForensicService.scan(listOf(EvidenceDocument(
            "DOC001", "bundle.pdf", "pdf", pages.joinToString("\n\n"), "a".repeat(128), extractionCoverage = coverage
        )), now).findings.contradictions
        assertTrue(found.isNotEmpty())
        found.flatMap { listOf(it.claimA, it.claimB) }.forEach { assertEquals(if (it.page == 2) "Dana Mokoena" else null, it.speaker) }
    }

    @Test fun wrappedClauseRetainsScopeAndStartingLine() {
        val text = "7.\nThe Operator shall not be entitled to goodwill under any circumstances, at the end of the Contract\nPeriod which is for Five (5) years only."
        val spans = SourceStatements.spans(text)
        assertEquals(2, spans.last().line)
        assertTrue(spans.last().text.contains("at the end of the Contract\nPeriod"))
        val atoms = ClaimExtractor.extractFromText(text, "bundle")
        assertTrue(atoms.last().content.contains("Five (5) years only"))
    }

    @Test fun sourceClausesArePublishedAsObservationsNotFabricatedContradictions() {
        val text = "The fee payable to All Fuels by the Operator in respect of the site shall be the sum of\nThree Million Eight Hundred Thousand Rand (R 3 800 000.00) and excludes VAT.\n\n" +
            "The Operator shall not be entitled to goodwill under any circumstances, at the end of the Contract\nPeriod which is for Five (5) years only."
        val doc = EvidenceDocument("DOC001", "bundle.pdf", "pdf", text, "a".repeat(128))
        val findings = ForensicService.scan(listOf(doc), now).findings
        assertEquals(2, findings.contractEvidence.size)
        assertTrue(findings.contractEvidence.any { it.label == "Fee obligation" })
        assertTrue(findings.contractEvidence.any { it.source.text.contains("Five (5) years only") })
        assertTrue(findings.contradictions.isEmpty())
        val report = ReportGenerator.generate(findings, "Fixture", now)
        assertTrue(report.body.contains("SOURCE CONTRACT CLAUSES"))
        assertEquals(findings.contractEvidence, report.contractEvidence)
        assertTrue(com.verumomnis.forensic.engine.FindingsJsonEmitter.emit(findings, "Fixture", now).contains("contract_evidence"))
    }
}
