package com.verumomnis.forensic.engine

import com.verumomnis.forensic.model.ContradictionCategory
import com.verumomnis.forensic.model.PageExtraction
import com.verumomnis.forensic.model.PageReadStatus
import com.verumomnis.forensic.model.PdfExtractionCoverage
import org.junit.Assert.*
import org.junit.Test
import java.time.Instant

/** A document called signed in one place and unsigned in another (KNOWN_BUGS BUG-022). Invented names. */
class SignatureConflictTest {
    private fun doc(vararg pages: String) = EvidenceDocument(
        "DOC001", "synthetic.pdf", "pdf", pages.joinToString("\n"), "a".repeat(128),
        extractionCoverage = PdfExtractionCoverage(pages.size, pages.mapIndexed { i, t ->
            PageExtraction(i + 1, PageReadStatus.TEXT_LAYER, "embedded_text", t.length, t.length, extractedText = t)
        })
    )

    private fun found(vararg pages: String) =
        NineBrainEngine.analyze(listOf(doc(*pages)), now = Instant.parse("2027-01-01T08:00:00Z")).contradictions

    private val offer = "BlueFern presented Mr. Marsh with a Memorandum of Understanding dated 4 March 2019 and a lease."
    private val terms = "Special Conditions: Payment of the fee as recorded in\nthe Memorandum of Understanding signed by the\nparties on the 4 March 2019."
    private val denial = "Blue Fern never countersigned the MOU."

    @Test fun theAgreementThatCallsTheMemorandumSignedIsSetBesideTheStatementThatItNeverWas() {
        val pair = found(offer, denial, terms).single { it.category == ContradictionCategory.SIGNATURE_STATUS }
        assertEquals(denial, pair.claimA.text)
        assertEquals(2, pair.claimA.page)
        assertEquals(3, pair.claimB.page)
        assertTrue("signed by the parties on the 4 March 2019" in pair.claimB.text)
        assertTrue("signature page" in pair.legalSignificance)
    }

    @Test fun theUnsignedDocumentOfSomebodyElseOrOfAnotherDateIsNotThisOne() {
        fun pairs(vararg pages: String) = SignatureConflict.pairs(listOf(doc(*pages)))
        assertTrue(pairs(offer, "The unsigned MOU of Petra Oakes is kept in the other file.", terms).isEmpty())
        assertTrue(pairs(offer, "Blue Fern never signed the Memorandum of Understanding of 9 May 2020.", terms).isEmpty())
        assertTrue(pairs(offer, "Blue Fern never countersigned the lease.", terms).isEmpty())
        assertEquals(1, pairs(offer, "The clause in the unsigned MOU of Mr. Marsh is relied on by nobody.", terms).size)
    }

    @Test fun theFileNameStampedOnEveryPageDoesNotHideTheNameOfTheFirm() {
        val stamp = "Source: bluefern papers.PDF Page 7 of 90"
        val pages = listOf(offer, denial, terms).map { "$it\n$stamp" } + List(5) { stamp }
        assertEquals(1, SignatureConflict.pairs(listOf(doc(*pages.toTypedArray()))).size)
    }

    @Test fun onePageIsSetBesideTheStatementOnce() {
        val twice = "$denial It relied on the memorandum all the same.\nThe unsigned MOU of Mr. Marsh is in the file."
        assertEquals(1, SignatureConflict.pairs(listOf(doc(offer, twice, terms))).size)
    }

    @Test fun aTermAQuestionAndAClaimAreNotStatementsThatItWasSigned() {
        assertNull(SignatureConflict.signedThing("No change is valid unless the Memorandum of Understanding is signed by the parties."))
        assertNull(SignatureConflict.signedThing("The lease must be signed by both parties."))
        assertNull(SignatureConflict.signedThing("Was the lease signed by both parties?"))
        assertNull(SignatureConflict.signedThing("She claims the lease was signed by both parties."))
        assertNotNull(SignatureConflict.signedThing("The lease was signed by both parties when they met and was not amended."))
        assertNull(SignatureConflict.signedThing("No lease was signed by both parties."))
        assertNotNull(SignatureConflict.signedThing("The lease was duly signed by both parties."))
        assertNotNull(SignatureConflict.signedThing("Both parties signed the lease on 4 March 2019."))
        assertNull(SignatureConflict.missingThing("An agreement that was not signed by both parties may not bind them."))
    }

    @Test fun aDocumentIsKnownByItsWordsAndItsInitialsButNotByTheWordAgreement() {
        assertTrue("MOU" in SignatureConflict.kinds("the Memorandum of Understanding"))
        assertTrue("MOU" in SignatureConflict.kinds("unsigned MOUs"))
        assertTrue(SignatureConflict.kinds("the signed agreement").isEmpty())
    }
}
