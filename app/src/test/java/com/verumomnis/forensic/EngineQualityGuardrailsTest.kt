package com.verumomnis.forensic

import com.verumomnis.forensic.engine.*
import com.verumomnis.forensic.engine.contradiction.*
import com.verumomnis.forensic.model.*
import org.junit.Assert.*
import org.junit.Test
import java.time.Instant

class EngineQualityGuardrailsTest {
    private val now = Instant.parse("2026-11-25T20:56:04Z")
    private val stamp = "Verum Omnis patent Pending | abcdef1234567890".padEnd(110, '.')
    private fun doc(text: String, pages: List<Pair<Int, String>> = emptyList()) = EvidenceDocument(
        "DOC001", "synthetic.pdf", "pdf", text, "a".repeat(128),
        gps = GpsRecord(-30.84, 30.36, timestamp = now.toString()),
        extractionCoverage = pages.takeIf { it.isNotEmpty() }?.let {
            PdfExtractionCoverage(totalPages = it.maxOf { p -> p.first }, pages = it.map { (page, content) ->
                PageExtraction(page, PageReadStatus.TEXT_LAYER, "embedded_text", content.length,
                    content.length, extractedText = content)
            })
        }
    )
    private fun ocr(text: String) = object : PdfOcrPages {
        override val pageCount = 1
        override fun recognise(index: Int) = text
        override fun close() {}
    }

    @Test fun longStampAloneTriggersOcrInsteadOfClaimingCoverage() {
        var opened = false
        val result = extractPdfPages(listOf(stamp), true, 30, 200) {
            opened = true
            ocr("Visible addendum recovered from the original image.")
        }
        assertTrue(opened)
        assertEquals(PageReadStatus.OCR, result.coverage.pages.single().status)
        assertEquals(stamp.length, result.coverage.pages.single().textLayerChars)
        assertTrue(result.text.contains("Visible addendum"))
    }

    @Test fun recognisingOnlyTheStampLeavesThePageUnread() {
        val result = extractPdfPages(listOf(stamp), true, 30, 200) { ocr(stamp) }
        assertEquals(PageReadStatus.UNREAD, result.coverage.pages.single().status)
        assertEquals("ocr_returned_only_artifacts", result.coverage.pages.single().reason)
        assertTrue(result.coverage.incomplete)
        assertEquals(stamp, result.coverage.pages.single().extractedText)
    }

    @Test fun substantiveTextAndStampAreKeptWithoutUnnecessaryOcr() {
        val source = "Original embedded evidence text long enough to read without OCR.\n$stamp"
        val result = extractPdfPages(listOf(source), true, 30, 200) { error("not needed") }
        assertEquals(PageReadStatus.TEXT_LAYER, result.coverage.pages.single().status)
        assertEquals(source, result.coverage.pages.single().extractedText)
        assertFalse(EvidenceTextQuality.isSealArtifact("Verum Omnis patent Pending. The evidence discusses lethal targeting."))
    }

    @Test fun headingsAndBroadTopicOverlapAreNotOpposingFacts() {
        assertFalse(EvidenceTextQuality.hasOpposingProposition(
            "Greensky Ornamentals", "The disputed email claims they deny Greensky Ornamentals access."
        ))
        assertFalse(EvidenceTextQuality.hasOpposingProposition(
            "TRANSFER OF SHARES", "The Company's General Manager shall record the transfer."
        ))
        val findings = ForensicService.scan(listOf(doc(
            "TRANSFER OF SHARES\nThe Company's General Manager shall record the transfer.\n" +
                "For verification purpose, please go to http://example.test/Auth/.\n" +
                "Any dispute about a clause of this Memorandum shall be settled amicably."
        )), now).findings
        assertTrue(findings.contradictions.isEmpty())
    }

    @Test fun aRefusalInAnotherSentenceDoesNotDenyTheRequest() {
        val asked = "Dana requested a private shareholder meeting multiple times. Sam refused, it was not held."
        assertFalse(EvidenceTextQuality.hasOpposingProposition(asked, "Dana requested a private shareholder meeting with Sam, which was ignored"))
        assertTrue(EvidenceTextQuality.hasOpposingProposition(
            "Dana requested a private shareholder meeting multiple times. It was held at noon.",
            "Dana never requested a private shareholder meeting with Sam"))
    }

    @Test fun explicitOpposingFactsAreNotLost() {
        assertTrue(EvidenceTextQuality.hasOpposingProposition(
            "The agreement was never binding.", "The agreement was binding and enforceable."
        ))
        val findings = ForensicService.scan(listOf(doc(
            "From: Morgan Lee\nThe deal collapsed.\nThe export proceeded with the deal."
        )), now).findings
        assertTrue(findings.contradictions.any {
            it.claimA.text.contains("collapsed") && it.claimB.text.contains("proceeded")
        })
    }

    @Test fun unknownDoesNotMeanTwoClaimsHaveTheSameActor() {
        val claims = listOf(
            EngineClaim("a", "CONTRACT_VALIDITY", "states", "The agreement was not binding.", "UNKNOWN"),
            EngineClaim("b", "CONTRACT_VALIDITY", "states", "The agreement was binding.", "UNKNOWN")
        )
        assertTrue(ContradictionDetectors.detectStatementVsStatement(claims).isEmpty())
    }

    @Test fun politeAndPrivateMeetingLanguageIsNotPsychologicalEvidence() {
        assertTrue(BehavioralBrain.analyze(listOf(doc(
            "Please help arrange an urgent private meeting with our witness. I work alone. ???"
        ))).isEmpty())
    }

    @Test fun specificExclusionIsPageAnchoredAndNeverCriticalOnKeywordsAlone() {
        val text = "They said no lawyers and no witnesses. I felt mentally broken."
        val finding = BehavioralBrain.analyze(listOf(doc(text, listOf(77 to text))))
        assertTrue(finding.manipulation.isNotEmpty())
        assertTrue((finding.manipulation + finding.stress).all {
            it.page == 77 && it.severity !in listOf(Severity.CRITICAL, Severity.VERY_HIGH, Severity.HIGH) &&
                it.context.contains("require review")
        })
    }

    @Test fun ordinaryCompanySalesDoNotTriggerProductOwnershipFirewall() {
        val assessment = GuardianBrain.analyze(listOf(doc(
            "$stamp\nA Greensky shareholder may sell shares and acquire another company."
        )), now = now)
        assertFalse(assessment.violations.any { it.type == GuardianViolationType.ANTI_PRIVATIZATION })
        assertTrue(GuardianBrain.analyze(listOf(doc(
            "We should sell shares in Verum to a private equity buyer."
        )), now = now).violations.any { it.type == GuardianViolationType.ANTI_PRIVATIZATION })
    }

    @Test fun singleNameSenderAndUnicodeNamesAreDiscoveredWithoutTreatingAddresseesAsSpeakers() {
        val source = doc("From: Vincent <client@example.test>\nName: Marius Nortjé\n" +
            "From: Kevin Lappeman <sender@example.test>\nBall's in your court Marius.")
        val names = EntityExtractor.extractPersons(listOf(source)).map { it.name }
        assertTrue("Vincent" in names)
        assertTrue("Marius Nortjé" in names)
        assertTrue("Kevin Lappeman" in names)
        assertNull(EntityExtractor.authorOfClaim(doc("Name: Marius Nortjé\nA clause about the company."), "A clause about the company.", 0, 2))
        assertEquals("Kevin Lappeman", EntityExtractor.authorOfClaim(source, "Ball's in your court Marius.", 0, 4))
    }

    @Test fun continuationPageUsesItsClosingSignatureButNotForAForwardedMessage() {
        val text = "The client proceeded with the deal.\n" +
            (1..12).joinToString("\n") { "Continuation line $it." } +
            "\nKind Regards,\nMorgan Lee\n\nOn Monday the other sender wrote:\nThe old quoted letter was not binding."
        val source = doc(text, listOf(60 to text))
        assertEquals("Morgan Lee", EntityExtractor.authorOfClaim(source, "The client proceeded with the deal.", 60, 1))
        assertNull(EntityExtractor.authorOfClaim(source, "The old quoted letter was not binding.", 60, 19))
        assertTrue(EntityExtractor.extractPersons(listOf(source)).any { it.name == "Morgan Lee" })
    }

    @Test fun allocationPatternIsGeneralArithmeticAndReprintsAreOneObservation() {
        val text = "Total Sales\nPrice:\u00a0\$28,000\nLoss to Export:\u00a0\$19,600 (70%)\nLoss to Partner:\u202f\$8,400\n(30%)"
        val result = FinancialPatternDetector.analyze(listOf(doc("$text\n$text", listOf(103 to text, 232 to text))))
        assertTrue(result.anomalies.isEmpty())
        assertEquals(1, result.observations.size)
        assertTrue(result.observations.single().contains("28000 USD"))
        assertTrue(result.observations.single().contains("103, 232"))
        assertTrue(result.observations.single().contains("not evidence of fabrication"))
        assertTrue(result.observations.single().contains("a".repeat(128)))
    }

    @Test fun incorrectAllocationIsFlaggedButMixedCurrenciesAreNotCompared() {
        val bad = "Total: USD 1000\nLoss: USD 650 (70%)\nLoss: USD 300 (30%)"
        assertEquals(1, FinancialPatternDetector.analyze(listOf(doc(bad))).anomalies.size)
        assertTrue(FinancialPatternDetector.analyze(listOf(doc(
            "Total: USD 1000\nLoss: ZAR 700 (70%)\nLoss: USD 300 (30%)"
        ))).anomalies.isEmpty())
    }

    @Test fun thematicMentionsAndGenericTransferHeadingsAreNotRelatedClaims() {
        val unrelated = listOf(
            EngineClaim("a", "OTHER", "states", "4. Cybercrime – Unauthorized Gmail Access", "UNKNOWN"),
            EngineClaim("b", "OTHER", "states", "WhatsApp screenshots and Google archive hack attempt.", "UNKNOWN"),
            EngineClaim("c", "OTHER", "states", "TRANSFER OF SHARES", "UNKNOWN"),
            EngineClaim("d", "OTHER", "states", "The General Manager must notify the terms of transfer.", "UNKNOWN")
        )
        assertTrue(ContradictionDetectors.detectDataBreachFraud(unrelated).isEmpty())
        assertTrue(ContradictionDetectors.detectFinancialIrregularity(unrelated).isEmpty())
    }

    @Test fun explicitInlineSendersAndActionSubjectsAreNotLostWhenUnknownPairingIsBlocked() {
        val claims = ClaimExtractor.extractClaims(ClaimExtractor.extractFromText(
            "From: Morgan Lee. I deny that Pat completed the deal.\n" +
                "From: Morgan Lee. I admit that Pat completed the deal.\n" +
                "ExampleCo demanded the operator forfeit goodwill.\n" +
                "The letter mentions Morgan Lee and Pat Taylor.", "synthetic"
        ))
        assertEquals(listOf("Morgan Lee", "Morgan Lee", "ExampleCo", "UNKNOWN"), claims.map { it.actor })
    }

    @Test fun negatedConsentMarkersDoNotReadAsConsent() {
        assertEquals(1, SubjectClassifier.polarity(ContradictionCategory.COERCION,
            "Morgan did not agree to exit gracefully."))
        assertEquals(1, SubjectClassifier.polarity(ContradictionCategory.COERCION,
            "Morgan was not grateful and was non-committal."))
        assertEquals(-1, SubjectClassifier.polarity(ContradictionCategory.COERCION,
            "Morgan was grateful and agreed to exit gracefully."))
    }

    @Test fun sourceLawIsDiscoveredWithoutPretendingItIsVerifiedOrChangingVenue() {
        val source = "UAE Commercial Companies Law – Federal Law No. 32 of 2021\n" +
            "Article 110(2): Shareholder rights.\nArticle 84: Duty to act in good faith."
        val findings = ForensicService.scan(listOf(doc(source, listOf(9 to source))), now).findings
        assertEquals("ZA-KZN", findings.jurisdiction)
        val citation = findings.legalMappings.single { it.contains("Source-cited law") }
        assertTrue(citation.contains("UNVERIFIED"))
        assertTrue(citation.contains("Article 110(2)") && citation.contains("Article 84"))
        assertTrue(citation.contains("page 9") && citation.contains("Venue mismatch"))
        assertTrue(findings.contradictions.isEmpty())
    }
}
