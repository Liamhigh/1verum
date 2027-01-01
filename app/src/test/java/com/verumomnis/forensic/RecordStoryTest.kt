package com.verumomnis.forensic

import com.verumomnis.forensic.engine.RecordStory
import com.verumomnis.forensic.engine.V527ReportComposer
import com.verumomnis.forensic.engine.V527ReportInput
import com.verumomnis.forensic.engine.V527ReportVerifier
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The engine tells the story of a bundle by itself, in the documents' own words (1 January 2027). Every name is invented. */
class RecordStoryTest {
    private val agreement = listOf(
        """
        MEMORANDUM OF UNDERSTANDING
        (in respect of the Tern Harbour Garage)
        made and entered into by and between
        TERN HARBOUR TRADING (PTY) LTD
        and
        BRANDT MOTORS CC
        1. The Operator runs a garage at the corner of R61 and Mill Road, as set out in this memorandum.
        """,
        """
        3.1 The fee payable by the Operator shall be the sum of Two Million Rand (R 2 000 000.00) and excludes value added tax.
        3.2 The Operator shall not be entitled to goodwill under any circumstances at the end of the period of five (5) years.
        4. The parties shall meet at least once in each quarter to go through the books of the garage and the stock that it holds.
        5. Any notice that either party gives to the other shall be in writing and shall be delivered by hand at the garage itself.
        Signed at Durban on this
        WITNESSES
        day of
        2018
        """
    )
    private val lease = """
        AGREEMENT OF LEASE
        Concluded by and between:
        PALM ROW PROPERTIES (PTY) LTD
        The lease shall commence on 1 August 2019 and shall terminate on the 31st of July 2024.
        """
    private val letter = listOf(
        """
        P.O. Box 11, Durban
        Attention: Orla Brandt
        RE - Notice of termination and undertaking to vacate
        6. We agreed to give you six (6) months' notice which is effective from the 1st o f February 2026.
        Therefore, your agreement terminates on the 31st o f July 2026.
        """,
        """
        8. We thank you for the spirit in which you have dealt with this matter.
        Yours faithfully
        M Vane
        I hereby confirm that I shall vacate as agreed between the parties on the 31st o f July 2026.
        Name: Orla Brandt
        Signature:
        Date:
        """
    )
    private val mail = """
        Rent from January
        1 message
        Orla Brandt <orla@brandt.example> Tue, 06 Jan 2026 at 09:14
        To: Marek Vane <marek@tern.example>
        The rent was raised from R18 940.96 to R19 405.60 without a word to me.
        """
    private val record = (agreement + lease + letter + mail + agreement).map { it.trimIndent() }
    private val pages = record.mapIndexed { index, text -> index + 1 to text }.toMap()

    private fun report() = V527ReportComposer.build(
        V527ReportInput(sourceName = "Bundle.pdf", sourceSha512 = "ab", sourceSizeBytes = 100L, totalPages = pages.size, pageTexts = pages)
    ).plainText

    @Test
    fun theBundleIsDividedIntoItsDocuments() {
        val parts = RecordStory.parts(pages)
        assertEquals(listOf(1 to 2, 3 to 3, 4 to 5, 6 to 6, 7 to 8), parts.map { it.firstPage to it.lastPage })
        assertEquals("MEMORANDUM OF UNDERSTANDING (in respect of the Tern Harbour Garage)", parts[0].title)
        assertEquals(listOf("TERN HARBOUR TRADING (PTY) LTD", "BRANDT MOTORS CC"), parts[0].parties.map { it.text })
        assertTrue(parts[3].mail)
        assertEquals("Rent from January", parts[3].title)
        assertEquals("the second copy is known for one", parts[0], parts[4].sameWordsAs)
    }

    @Test
    fun theLetterThatEndsTheAgreementIsToldWithItsBlankSignature() {
        val letter = RecordStory.parts(pages)[2]
        val said = letter.passages.map { it.text }
        assertTrue(said.toString(), "Therefore, your agreement terminates on the 31st o f July 2026." in said)
        assertTrue("how it ends is told too", letter.passages.any { it.page == 5 && it.text.startsWith("I hereby confirm that I shall vacate") })
        assertTrue(RecordStory.isBlank(letter.signing.single()))
        val text = report()
        assertTrue(text.contains("Signing: \"Signature: / Date:\" (PDF page: 5). Nothing typed was read beside it."))
        assertTrue("a date a scan spaced out is dated", text.contains("• 31 July 2026 — "))
    }

    @Test
    fun aSigningLineWithNoDayIsSaidToHaveNone() {
        val signing = RecordStory.parts(pages)[0].signing.single()
        assertTrue(signing.text.startsWith("Signed at Durban on this"))
        assertTrue(RecordStory.hasNoDay(signing))
        assertFalse(RecordStory.hasNoDay(RecordStory.Passage(1, "Signed at Durban on this 11th day of December 2018")))
    }

    @Test
    fun everyBrainReturnsSomethingOrSaysThatItFoundNothing() {
        val text = report()
        (1..9).forEach { n -> assertEquals("B$n", 1, text.lines().count { it.startsWith("B$n ") }) }
        assertTrue(text.contains("B8 Recordings — no recording is in this record."))
        assertTrue(text.contains("From: \"Orla Brandt <orla@brandt.example>\"; To: \"Marek Vane <marek@tern.example>\"; Sent: \"Tue, 06 Jan 2026 at 09:14\"; Subject: \"Rent from January\""))
        assertTrue(text.contains("• R18 940.96 — "))
        assertFalse("a road is not a sum of money", text.contains("• R61 — "))
    }

    @Test
    fun everyQuotationStandsOnThePageItNamesAndTheReportPasses() {
        fun plain(text: String) = text.filter { it.isLetterOrDigit() }
        RecordStory.parts(pages).forEach { part ->
            (part.passages + part.parties + part.signing).forEach { said ->
                assertTrue(said.toString(), plain(said.text.trimEnd('…')) in plain(pages.getValue(said.page)))
            }
        }
        val checked = V527ReportVerifier.verifyText(report(), pages)
        assertTrue(checked.failedTests.joinToString(), checked.passed)
    }

    @Test
    fun aLeaseThatSpeaksOfAccessIsNotMatchedToTheCybercrimesAct() {
        val lease = mapOf(1 to "The Lessee shall give access to the forecourt and keep the sales data in its archive. South Africa.")
        val rows = V527ReportComposer.build(V527ReportInput(sourceName = "L.pdf", sourceSha512 = "ab", sourceSizeBytes = 1L, totalPages = 1, pageTexts = lease)).plainText.lines()
        assertTrue(rows.single { "Cybercrimes Act 19 of 2020" in it }.contains("No page matched by its words"))
    }
}
