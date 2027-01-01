package com.verumomnis.forensic

import com.verumomnis.forensic.engine.AudioEvidence
import com.verumomnis.forensic.engine.NineBrainEngine
import com.verumomnis.forensic.engine.RecordStory
import com.verumomnis.forensic.engine.V527ReportComposer
import com.verumomnis.forensic.engine.V527ReportInput
import com.verumomnis.forensic.engine.V527ReportVerifier
import com.verumomnis.forensic.model.*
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
    fun aSecondCopyIsToldWithWhatIsDifferentInIt() {
        val changed = agreement.map { it.replace("R 2 000 000.00", "R 3 000 000.00") }
        val both = (agreement + lease + changed).map { it.trimIndent() }.mapIndexed { i, text -> i + 1 to text }.toMap()
        val copy = RecordStory.parts(both).last()
        assertEquals(1, copy.sameWordsAs?.firstPage)
        assertEquals(1, copy.passages.size)
        assertTrue("R 3 000 000.00" in copy.passages.single().text && copy.passages.single().page == 5)
        // A short document is no copy of a long one that holds its words.
        val short = agreement + lease + agreement[1].lines().take(4).joinToString("\n", "MEMORANDUM OF UNDERSTANDING\n(in respect of the Tern Harbour Garage)\n") { it.trim() }
        assertTrue(RecordStory.parts(short.map { it.trimIndent() }.mapIndexed { i, text -> i + 1 to text }.toMap()).all { it.sameWordsAs == null })
    }

    @Test
    fun twoLettersUnderOneHeadingAreTwoDocuments() {
        val letters = mapOf(
            1 to "NOTICE OF MEETING\nThe members shall meet on 4 March 2031 at the hall in Port Lyle to approve the accounts.\nYours faithfully\nM Vane",
            2 to "NOTICE OF MEETING\nThe members shall meet on 9 June 2031 at the hall in Port Lyle to choose a new chair.\nYours faithfully\nM Vane"
        )
        assertEquals(listOf(1, 2), RecordStory.parts(letters).map { it.firstPage })
    }

    @Test
    fun twoMessagesOfOneDayAreTwoAndOneMessagePrintedTwiceIsOne() {
        fun message(words: String) = "From: Orla Brandt <orla@brandt.example>\nTo: Marek Vane <marek@tern.example>\nDate: 6 January 2026\nSubject: Rent\n$words"
        val first = message("The rent was raised without a word to me.")
        val found = RecordStory.messages(mapOf(1 to first, 2 to message("I have now paid it under protest."), 3 to first))
        assertEquals(listOf(1, 2), found.map { it.page })
    }

    @Test
    fun recordingsAndWarningsAreReportedAsTheyWere() {
        val findings = ForensicFindings(
            documentsAnalyzed = 1, evidenceAtoms = emptyList(), contradictions = emptyList(), timeline = emptyList(),
            legalMappings = emptyList(), jurisdiction = "", brainVerdicts = emptyMap(),
            audio = AudioAnalysis(2, true, 1, emptyList(), emptyList(), emptyList(), "Good morning."),
            guardian = GuardianAssessment(violations = listOf(GuardianViolation(GuardianViolationType.COERCION_ATTEMPT, Severity.HIGH, "A test")), hardStopRequired = true)
        )
        val text = V527ReportComposer.build(
            V527ReportInput(sourceName = "Bundle.pdf", sourceSha512 = "ab", sourceSizeBytes = 100L, totalPages = pages.size, pageTexts = pages, legacyFindings = findings)
        ).plainText
        assertTrue("B8 Recordings — 2 sound recording(s) were examined." in text)
        assertTrue("B9 Check on the others — raised 1 warning(s) about this run, with a stop." in text)
    }

    @Test
    fun aRecordingThatGaveNothingIsNotSaidToBeMissing() {
        fun text(audio: List<AudioEvidence>) = V527ReportComposer.build(
            V527ReportInput(sourceName = "Bundle.pdf", sourceSha512 = "ab", sourceSizeBytes = 100L, totalPages = pages.size, pageTexts = pages,
                legacyFindings = NineBrainEngine.analyze(emptyList(), audio, now = java.time.Instant.parse("2027-01-01T10:00:00Z")))
        ).plainText
        assertTrue("sound was examined; no words were read from it" in text(listOf(AudioEvidence(id = "A1", fileName = "note.m4a", sha512 = "cd"))))
        assertTrue("B8 Recordings — no recording was examined for this report." in text(emptyList()))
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
        assertTrue(text.contains("B8 Recordings — no recording was examined for this report."))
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
