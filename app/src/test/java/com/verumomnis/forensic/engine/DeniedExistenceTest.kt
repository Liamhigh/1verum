package com.verumomnis.forensic.engine

import com.verumomnis.forensic.model.PageExtraction
import com.verumomnis.forensic.model.PageReadStatus
import com.verumomnis.forensic.model.PdfExtractionCoverage
import org.junit.Assert.*
import org.junit.Test
import java.time.Instant

/** "No such thing ever existed" beside a passage that treats it as real (KNOWN_BUGS BUG-021). Invented names. */
class DeniedExistenceTest {
    private fun doc(vararg pages: String) = EvidenceDocument(
        "DOC001", "synthetic.pdf", "pdf", pages.joinToString("\n"), "a".repeat(128),
        extractionCoverage = PdfExtractionCoverage(pages.size, pages.mapIndexed { i, t ->
            PageExtraction(i + 1, PageReadStatus.TEXT_LAYER, "embedded_text", t.length, t.length, extractedText = t)
        })
    )

    private val denial = "Dana,\nNo exclusivity agreement ever existed between Orrin Supply Co. and Bluefern\n" +
        "Trading or you. We sell to this buyer ourselves.\nCheers,\nMr. Orrin"
    private val chat = "Okay please\n18:16\nYour note has reached me. The line is clear. But Dana and\n" +
        "Marek are in the north with exclusivity. Only they can\nchange a price.\n18:36"
    private val second = "Noted with thanks. I will ask Dana to look at the order. Dana is Bluefern\n" +
        "Trading. They sell our goods here with exclusivity. I will write again\ntomorrow.\n18.57 ~\nHi Viktor\nWrong invoice\nRegards\nDana"

    private fun contradictions(vararg pages: String) =
        NineBrainEngine.analyze(listOf(doc(*pages)), now = Instant.parse("2027-01-01T08:00:00Z")).contradictions

    @Test fun theDenialIsSetBesideBothEarlierMessagesWithTheirPages() {
        val found = contradictions(chat, second, denial)
        assertEquals(listOf(3, 3), found.map { it.claimA.page })
        assertEquals(setOf(1, 2), found.map { it.claimB.page }.toSet())
        assertTrue(found.all { it.claimA.text.startsWith("No exclusivity agreement ever existed between Orrin Supply Co. and Bluefern Trading or you.") })
        assertTrue(found.any { it.claimB.text.endsWith("They sell our goods here with exclusivity.") && "Dana is Bluefern Trading." in it.claimB.text })
    }

    @Test fun theSignatureUnderTheNextMessageIsNotTheSenderOfThisOne() {
        val quote = "They sell our goods here with exclusivity."
        fun author(next: String) = EntityExtractor.authorOfClaim(doc("$quote I will write again.\n${next}Regards\nDana Marsh"), quote, 1, 1)
        assertEquals("Dana Marsh", author(""))
        assertNull(author("18.57 ~\nWrong invoice\n"))
        assertNull(author("Hi Viktor\nWrong invoice\n"))
    }

    @Test fun denialsThatNameDifferentPeopleAreTwoDenials() {
        fun lease(who: String) = "No lease agreement ever existed between the owner and $who for the house by the river."
        fun real(who: String) = "The lease with $who was signed by the owner and is in the file."
        val found = contradictions(real("Dana"), real("Petra"), lease("Dana"), lease("Petra"))
        assertEquals(setOf(1 to 3, 2 to 4), found.map { it.claimB.page to it.claimA.page }.toSet())
    }

    @Test fun aNameInCapitalsIsTheSameNameAndADenialReportedAfterwardsIsLeftOut() {
        assertEquals(1, contradictions("DANA is in charge of sales with exclusivity for the north.", denial).size)
        assertNull(DeniedExistence.deniedThing("No lease ever existed, Dana Marsh claims."))
        assertNotNull(DeniedExistence.deniedThing("No lease ever existed between us, apart from your claims."))
    }

    @Test fun aReportOfTheClaimAQuestionAndAConditionAreNotStatementsThatItWasReal() {
        assertTrue(contradictions("Orrin later claims that there was exclusivity with Dana.", "Was Dana given exclusivity?",
            "Dana would have exclusivity if Marek agreed to it.", "Dana has no exclusivity with Orrin.", denial).isEmpty())
    }

    @Test fun anotherMatterWithoutASharedNameIsNotPaired() {
        assertTrue(contradictions("Petra holds exclusivity for the northern region, and the board has confirmed it.", denial).isEmpty())
    }

    @Test fun aWordThatOnlyBeginsAlikeIsAnotherThingAndNoMentionWasMadeDeniesNothing() {
        assertTrue(contradictions("Dana is seeking full settlement and recognition of Dana's exclusion by Orrin.", denial).isEmpty())
        assertNull(DeniedExistence.deniedThing("No mention was made of the invoice Dana accepted."))
        assertTrue(DeniedExistence.treatsAsReal("Dana is the exclusive seller.", listOf("exclusivity")))
    }

    @Test fun aGeneralWordAloneNamesNothing() {
        assertNull(DeniedExistence.deniedThing("No agreement ever existed between Dana and Marek."))
        assertNull(DeniedExistence.deniedThing("There is no reason to wait."))
        assertEquals(listOf("lease"), DeniedExistence.deniedThing("There was never a lease agreement with Dana."))
        assertNull(DeniedExistence.deniedThing("No answering affidavit exists in any archive up to today."))
        assertNull(DeniedExistence.deniedThing("He claims that no lease ever existed."))
    }

    @Test fun theSameEmailPrintedTwiceIsOneDenial() {
        assertEquals(1, contradictions(chat, denial, denial).size)
    }
}
