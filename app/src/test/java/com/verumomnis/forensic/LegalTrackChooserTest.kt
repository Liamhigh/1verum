package com.verumomnis.forensic

import com.verumomnis.forensic.engine.ai.LegalTrack
import com.verumomnis.forensic.engine.ai.LegalTrackChooser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The track comes from the record; the person sealing is never asked. */
class LegalTrackChooserTest {
    private fun choose(vararg pages: String) = LegalTrackChooser.choose(pages.mapIndexed { i, text -> i + 1 to text })

    @Test fun aPoliceDocketIsReadOnTheCriminalTrack() {
        val choice = choose("SAPS statement, CAS 12/3/2026.", "The investigating officer took the docket.", "A bank slip.")
        assertEquals(LegalTrack.CRIMINAL, choice.track)
        assertNull(choice.note)
    }

    @Test fun courtPapersInAMoneyClaimAreCivil() {
        val choice = choose("The Applicant asks the Court for an interdict.", "The Respondent denies the breach of contract.")
        assertEquals(LegalTrack.CIVIL, choice.track)
        assertNull(choice.note)
    }

    @Test fun aRecordThatSpeaksOfNoCaseIsCivil() {
        assertEquals(LegalTrack.CIVIL, choose("Supply agreement between two companies.", "").track)
        assertEquals(LegalTrack.CIVIL, LegalTrackChooser.choose(emptyList()).track)
    }

    @Test fun aMixedRecordNamesThePagesOfTheOtherTrack() {
        val choice = choose("The Plaintiff claims damages.", "The Defendant pleads.", "The Applicant replies.",
            "A criminal complaint was opened.", "Letter to the public prosecutor.")
        assertEquals(LegalTrack.CIVIL, choice.track)
        assertTrue(choice.note!!, choice.note!!.contains("criminal case (PDF pages 4-5)"))
    }
}
