package com.verumomnis.forensic

import com.verumomnis.forensic.engine.DatedPassages
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

/** The report's timeline: date order, each passage once with all its pages, whole sentences. */
class DatedPassagesTest {
    @Test
    fun passagesComeInDateOrderAndACopyIsOneEntryWithBothPages() {
        val sentence = "On 9 March 2025 Dana Mokoena left the group."
        val found = DatedPassages.from(mapOf(7 to sentence, 2 to "The order was placed on March 1, 2025 by the buyer.", 3 to sentence, 5 to "Paid on 2025-03-05 by transfer."))
        assertEquals(listOf(1, 5, 9).map { LocalDate.of(2025, 3, it) }, found.map { it.date })
        assertEquals(listOf(3, 7), found.last().pages)
        assertEquals(sentence, found.last().text)
    }

    @Test
    fun aSentenceBrokenAtTheEndOfALineIsGivenWhole() {
        val found = DatedPassages.from(mapOf(1 to "This section holds the formal email dated April 1, 2025, notifying Blue Reef\nOrnamentals that the agreement ends."))
        assertEquals("This section holds the formal email dated April 1, 2025, notifying Blue Reef Ornamentals that the agreement ends.", found.single().text)
    }

    @Test
    fun aDateAloneIsGivenWithWhoWroteAndWhatFollows() {
        val mail = "Dana Mokoena <dana@example.com>\nTo: Sam Reed <sam@example.com>\n\nWed, 02 Apr 2025 at 20:16\n\nIs tomorrow good for you?"
        val text = DatedPassages.from(mapOf(1 to mail)).single().text
        assertEquals("From: \"Dana Mokoena <dana@example.com>\"; To: \"Sam Reed <sam@example.com>\"; The text that follows reads: \"Is tomorrow good for you?\"", text)
    }

    @Test
    fun aWrappedRecipientIsNeverNamedAsTheSender() {
        val mail = "To: Sam Reed <sam@example.com>,\nPat Lee <pat@example.com>\n\nWed, 02 Apr 2025 at 20:16\n\nIs tomorrow good for you?"
        assertFalse(DatedPassages.from(mapOf(1 to mail)).single().text.contains("From:"))
    }

    @Test
    fun aHiddenMessageDoesNotBorrowTheWordsOfTheNextOne() {
        val page = "On Mon, 12 May 2025 15:25:47 +0400 Sam Reed <sam@example.com> wrote --\n[Quoted text hidden]\n\n" +
            "Dana Mokoena <dana@example.com>\nTo: Sam Reed <sam@example.com>\n\nTue, 13 May 2025 at 08:00\n\nThe goods never arrived."
        val found = DatedPassages.from(mapOf(4 to page))
        assertFalse(found.first().text, found.first().text.contains("goods"))
        assertTrue(found.last().text, found.last().text.contains("Dana Mokoena") && found.last().text.contains("The goods never arrived."))
    }

    @Test
    fun aDateThatSaysNothingIsLeftOutAndAnImpossibleOneIsNotADate() {
        assertTrue(DatedPassages.from(mapOf(1 to "Date: 16 April 2025", 2 to "The meeting of 31 February 2025 was minuted.")).isEmpty())
    }

    @Test
    fun aRangeOfDaysIsShownAsTheDocumentGivesIt() {
        val found = DatedPassages.from(mapOf(1 to "Date: 3–7 Mar 2025\nEvent: Duties refused\n\nDate: 8 Mar 2025\nEvent: Invoice sent"))
        assertEquals(listOf("Dates given: \"3–7 Mar 2025\"; The text that follows reads: \"Event: Duties refused\"", "The text that follows reads: \"Event: Invoice sent\""), found.map { it.text })
    }

    @Test
    fun aLongPassageIsShortenedBetweenWords() {
        val cut = DatedPassages.cutAtWord("alpha beta gamma delta", 14)
        assertEquals("alpha beta…", cut)
    }

    @Test fun aLongStampUnderThePageDoesNotBreakItsSentences() {
        val page = "Following the pattern in the first report, the seller gave Mr. Marsh a Memorandum of\n" +
            "Understanding dated 4 March 2019 and a lease.\n" +
            "PRIVATE SEAL - FREE TIER verumglobal.foundation/verify.html  |  With its .ots receipt, anchored to the Bitcoin blockchain (confirmation normally takes a couple of hours)\n" +
            "VERUM OMNIS SEALED ORIGINAL  |  Seal: VO-AAAAAAAAAAAA  |  SHA-512: aaaaaaaaaaaaaaaa...  |  01/01/2027 14:40:08 Africa/Johannesburg  |  page 9/40"
        assertEquals("Following the pattern in the first report, the seller gave Mr. Marsh a Memorandum of Understanding dated 4 March 2019 and a lease.",
            DatedPassages.from(mapOf(1 to page)).single().text)
    }
}
