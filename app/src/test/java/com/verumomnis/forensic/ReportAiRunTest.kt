package com.verumomnis.forensic

import com.verumomnis.forensic.crypto.Sha512
import com.verumomnis.forensic.engine.ai.*
import com.verumomnis.forensic.engine.llm.GenerationProgress
import com.verumomnis.forensic.llm.Gemma3Runtime
import com.verumomnis.forensic.work.ReportAiRun
import kotlinx.coroutines.CancellationException
import org.junit.Assert.*
import org.junit.Test
import java.time.Instant
import java.util.UUID

/** The AI part of a report ends in good time, can be ended by hand, and says what it did not read. */
class ReportAiRunTest {
    private val minute = 60_000L
    private var time = 0L
    private val stops = mutableListOf<Boolean>()
    private fun aiRun() = ReportAiRun(30 * minute, { time }, { stops += it })

    private val law = "Constitution: never invent a quotation."
    private val constitution = ConstitutionSnapshot("v8", law, Sha512.hash(law))
    private val at = Instant.parse("2026-12-31T10:00:00Z")

    private fun document(pages: List<String>): SealedDocumentInput {
        val bytes = pages.joinToString("\n").toByteArray()
        return SealedDocumentInput(
            id = "DOC1", title = "Bundle.pdf", sealId = "VO-TEST00000001", originalSha512 = Sha512.hash(bytes),
            pages = pages.mapIndexed { i, text -> SealedPageText(i + 1, text, Sha512.hash(text)) },
            originalBytes = bytes, track = LegalTrack.CIVIL
        )
    }

    /** Answers every page with nothing found, takes [cost] for each, and records what it was asked. */
    private inner class Reader(val cost: Long, val candidate: RawCandidate? = null) : ConstitutionalAiModel {
        override val modelId = "reader"
        val pages = mutableListOf<Int>()
        var pairs = 0
        var attacks = 0
        override fun extract(request: ExtractionRequest): ModelExtractionBatch {
            time += cost
            if (request.comparisonWindow != null) pairs++ else pages += request.window.page
            val found = candidate?.takeIf { request.comparisonWindow == null && request.window.page == it.sideA.anchor.page }
            return ModelExtractionBatch(listOfNotNull(found), "b".repeat(128))
        }
        override fun attack(candidate: Candidate, request: ExtractionRequest): AntithesisResult {
            attacks++
            return AntithesisResult("PASS", listOf("It survives."), "a".repeat(128))
        }
    }

    private fun extraction(pages: List<String>, model: ConstitutionalAiModel, run: AiRunControl) =
        ConstitutionalExtractionEngine.runExtraction(
            constitution, listOf(document(pages)), model, MissingHumanReviewer(),
            preparedAt = at, sealedAt = at, maxSingleExtractions = 64, maxPairedComparisons = 2, aiRun = run
        )

    @Test
    fun aLongFileStopsAtTheLimitAndTheReportNamesThePagesNotRead() {
        val pages = (1..40).map { n ->
            when (n) {
                5 -> ""
                30 -> "On 3 May 2026 R50,000 was paid, and on 9 June 2026 R20,000 was paid."
                31 -> "On 4 May 2026 R1,000 was paid."
                else -> "A page with ordinary words on it and nothing more, number $n."
            }
        }
        val run = aiRun()
        val model = Reader(cost = 2 * minute)
        val result = extraction(pages, model, run)

        assertEquals("the pages with most dates and figures come first", listOf(30, 31), model.pages.take(2))
        assertFalse("a page without text is not sent", 5 in model.pages)
        assertEquals("reading ends at its share of the 30 minutes", 9, model.pages.size)
        val note = result.manifest.coverageWarnings.first()
        assertTrue(note, note.startsWith("AI page coverage: the on-device AI read 9 of the 39 pages that hold text"))
        assertTrue(note, note.contains("Read by the AI: ") && note.contains("30-31"))
        assertTrue(note, note.contains("Not read by the AI: "))
        assertTrue(note, note.contains("The AI has 30 minutes for each report on this phone"))
        assertTrue("the report itself says so", result.releasedReport.contains("AI page coverage: the on-device AI read 9 of the 39"))
        assertEquals("The AI read 9 of 39 pages. The report lists which. The other checks covered every page.", run.note())
        assertTrue("the whole AI part stays inside the limit", time <= 30 * minute)
    }

    @Test
    fun aShortFileIsReadInFullAndNothingIsSaidAboutALimit() {
        val pages = (1..3).map { "Page $it says that R${it}00 was paid on $it May 2026." }
        val limited = extraction(pages, Reader(1), aiRun())
        val unlimited = extraction(pages, Reader(1), UnlimitedAiRun)
        assertTrue(limited.manifest.coverageWarnings.none { it.contains("AI page") })
        assertEquals("a run inside the limit gives the same report", unlimited.releasedReport, limited.releasedReport)
        val run = aiRun()
        extraction(pages, Reader(1), run)
        assertNull(run.note())
    }

    @Test
    fun finishNowKeepsWhatWasReadAndHoldsWhatWasNotChecked() {
        val pages = listOf("Ann paid R50,000 on 3 May 2026.", "Nothing was paid by Ann on 3 May 2026.", "A closing page.")
        val pair = RawCandidate(
            id = "C1", title = "Payment", classification = "D", entryType = "CONTRADICTION",
            sideA = RawSide("Ann", Anchor("DOC1", 1, pages[0])),
            sideB = RawSide("Ben", Anchor("DOC1", 2, pages[1])),
            contradiction = "These cannot both be true because one says it was paid and the other says it was not."
        )
        val run = aiRun()
        val model = object : ConstitutionalAiModel {
            val inner = Reader(1, pair)
            override val modelId = "reader"
            override fun extract(request: ExtractionRequest): ModelExtractionBatch {
                if (inner.pages.size == 2) { // the user presses the button while page 3 is read
                    run.finishNow()
                    return ModelExtractionBatch(failure = "MODEL_RETURNED_NO_RESPONSE")
                }
                return inner.extract(request)
            }
            override fun attack(candidate: Candidate, request: ExtractionRequest) = inner.attack(candidate, request)
        }
        val result = extraction(pages, model, run)
        assertEquals(listOf(true), stops)
        assertEquals("nothing is asked after the button", 0, model.inner.attacks + model.inner.pairs)
        val finding = result.manifest.findings.single()
        assertEquals("an entry the AI has not checked is never a [D] finding", "I", finding.contextTier)
        assertTrue(finding.disclosedSignal)
        assertTrue(finding.antithesis.reasons.single().contains("did not get to check this entry"))
        assertTrue(result.manifest.rejections.none { it.reason.contains("MODEL_RETURNED_NO_RESPONSE") })
        val note = result.manifest.coverageWarnings.first()
        assertTrue(note, note.contains("read 2 of the 3 pages") && note.contains("Not read by the AI: 3."))
        assertTrue(note, note.contains("The person making the report chose to finish it"))
    }

    @Test
    fun aCallThatRunsPastTheLimitIsCutOff() {
        val run = aiRun()
        run.mayStart(AiStage.READING)
        run.starting(AiStage.READING, 0, 10, 4)
        time = 29 * minute
        run.checkTime()
        assertTrue(stops.isEmpty())
        time = 30 * minute
        run.checkTime()
        run.checkTime()
        assertEquals(listOf(true), stops)
        assertFalse(run.mayStart(AiStage.WRITING))
        run.release()
        assertEquals("the model answers again for chat and the next report", listOf(true, false), stops)
    }

    @Test
    fun theLookAtTheSigningPlacesLeavesTheRestOfTheTimeForThePages() {
        val run = aiRun()
        assertTrue(run.mayStart(AiStage.LOOKING))
        run.starting(AiStage.LOOKING, 2, 8, 31)
        assertEquals("AI looking at the signing places · page 31 · 3 of 8 · at most 30 min left", run.describe(null))
        time += 9 * minute
        assertTrue(run.mayStart(AiStage.LOOKING))
        time += 1 * minute
        assertFalse(run.mayStart(AiStage.LOOKING))
        assertTrue(run.mayStart(AiStage.READING))
        assertTrue("the bar does not go back", run.percent() >= 33)
        run.starting(AiStage.READING, 0, 10, 4)
        assertTrue(run.percent() >= 33)
    }

    @Test
    fun theBarDoesNotGoBackWhenThePagesComeAfterTheSigningPlaces() {
        val run = aiRun()
        run.mayStart(AiStage.LOOKING)
        run.starting(AiStage.LOOKING, 7, 8, 31)
        time += minute
        val before = run.percent()
        assertTrue("$before", before > 20)
        run.mayStart(AiStage.READING)
        run.starting(AiStage.READING, 0, 10, 4)
        assertTrue("${run.percent()} after $before", run.percent() >= before)
    }

    @Test(expected = CancellationException::class)
    fun aStoppedJobMakesNoReport() {
        val run = aiRun()
        run.abandon()
        extraction(listOf("Ann paid R50,000 on 3 May 2026."), Reader(1), run)
    }

    @Test
    fun theScreenSaysWhatTheAiIsDoing() {
        val run = aiRun()
        time = 4 * minute
        run.checkTime()
        assertEquals("Running the forensic checks on every page", run.describe(GenerationProgress()))
        assertTrue(run.mayStart(AiStage.READING))
        run.starting(AiStage.READING, 0, 20, 7)
        assertEquals("AI reading its instructions, only this once · 25%",
            run.describe(GenerationProgress(3_750, 16_000, 0, governingTotal = 15_000)))
        assertEquals("AI reading its instructions, only this once · 60% · about 5 min left",
            run.describe(GenerationProgress(9_000, 16_000, 0, governingTotal = 15_000, allRead = 9_000, allReadMillis = 450_000)))
        assertEquals("AI reading page 7 · 1 of 20 · at most 30 min left", run.describe(GenerationProgress(16_000, 16_000, 5)))
        time += 5 * minute + 1
        run.starting(AiStage.READING, 2, 20, 9)
        assertEquals("AI reading page 9 · 3 of 20 · at most 25 min left", run.describe(GenerationProgress(10, 16_000, 0)))
        run.starting(AiStage.COMPARING, 1, 4, 9)
        assertEquals("AI comparing pages · 2 of 4 · at most 25 min left", run.describe(null))
        assertTrue(run.percent() in 55..70)
        run.starting(AiStage.CHECKING, 0, 3)
        assertEquals("AI checking what it found · 1 of 3 · at most 25 min left", run.describe(null))
        val id = UUID.randomUUID()
        ReportAiRun.register(id, run)
        ReportAiRun.finishNow(id)
        ReportAiRun.unregister(id)
        assertEquals("Finishing the report with what the AI has read", run.describe(null))
    }

    @Test
    fun everyPromptOfARunStartsWithTheSameKeptText() {
        val seen = mutableListOf<Pair<String, List<Int>>>()
        val runtime = object : Gemma3Runtime {
            override val modelName = "cuts"
            override fun isAvailable() = true
            override fun generate(prompt: String, maxTokens: Int): String? = error("the cuts must be passed")
            override fun generate(prompt: String, maxTokens: Int, cuts: List<Int>): String {
                seen += prompt to cuts
                return if (cuts.size == 1) """{"verdict":"PASS","reasons":["It survives."]}"""
                else if (prompt.contains("END SEALED SOURCE B")) """{"candidates":[]}"""
                else """{"candidates":[{"id":"C1","title":"Payment","classification":"D","entryType":"FINDING","sideA":{"actor":"Ann","anchor":{"documentId":"DOC1","page":1,"quote":"Ann paid R50,000 on 3 May 2026."}},"contradiction":"Ann paid R50,000 on 3 May 2026.","legalProposals":[]}]}"""
            }
        }
        extraction(listOf("Ann paid R50,000 on 3 May 2026.", "Second page."), GemmaConstitutionalAiModel(runtime), UnlimitedAiRun)
        val reads = seen.filter { it.second.size == 2 }
        val attacks = seen.filter { it.second.size == 1 }
        assertTrue(reads.size >= 3 && attacks.isNotEmpty())
        assertEquals(1, reads.map { (prompt, cuts) -> prompt.substring(0, cuts[1]) }.toSet().size)
        assertEquals("the check shares the governing text", 1, seen.map { (prompt, cuts) -> prompt.substring(0, cuts[0]) }.toSet().size)
        assertTrue(seen.first().first.substring(0, seen.first().second[0]).contains(law))
        assertTrue("nothing of a page is kept", reads.none { (prompt, cuts) -> prompt.substring(0, cuts[1]).contains("Ann paid") })
    }

    @Test
    fun readingTheInstructionsTakesNoTimeFromThePages() {
        var done = GenerationProgress(governingMillis = 5_000)
        val run = ReportAiRun(30 * minute, { time }, { stops += it }, { done })
        assertTrue(run.mayStart(AiStage.READING))
        time = 25 * minute
        done = done.copy(governingMillis = 5_000 + 25 * 60_000)
        run.checkTime()
        assertFalse(run.ended())
        assertTrue("the pages still have all their time", run.mayStart(AiStage.READING))
        time += 17 * minute
        assertFalse(run.mayStart(AiStage.READING))
        time += 13 * minute
        run.checkTime()
        assertTrue(run.ended())
        assertTrue(run.endReason().contains("30 minutes"))
        run.pagesRead(4, 33)
        done = done.copy(allRead = 20_000, allReadMillis = 1_000_000, allWritten = 900, allWrittenMillis = 200_000)
        assertTrue(run.note()!!, run.note()!!.endsWith("AI speed on this phone: reads 20.0 and writes 4.5 tokens a second."))
    }

    @Test
    fun instructionsThatNeverEndHaveALimitOfTheirOwn() {
        var done = GenerationProgress()
        val run = ReportAiRun(30 * minute, { time }, { stops += it }, { done })
        run.mayStart(AiStage.READING)
        time = 60 * minute
        done = GenerationProgress(governingMillis = 60 * 60_000)
        run.checkTime()
        assertTrue(run.ended())
        assertTrue(run.endReason(), run.endReason().contains("still reading its own instructions"))
    }

    private fun answering(answer: String) = GemmaConstitutionalAiModel(object : Gemma3Runtime {
        override val modelName = "answers"
        override fun isAvailable() = true
        override fun generate(prompt: String, maxTokens: Int): String? =
            if (prompt.contains("BEGIN SEALED SOURCE A")) """{"verdict":"PASS","reasons":["It survives."]}""" else answer
    })

    private fun entry(id: String, quote: String) =
        """{"id":"$id","title":"Payment","classification":"D","entryType":"FINDING","sideA":{"actor":"Ann","anchor":{"documentId":"DOC1","page":1,"quote":"$quote"}},"contradiction":"$quote","legalProposals":[]}"""

    @Test
    fun anAnswerThatIsCutOffKeepsOnlyItsCompleteEntries() {
        val real = "Ann paid R50,000 on 3 May 2026."
        val invented = "Ann paid {nothing}."
        val cut = """{"executiveSynthesis":"","candidates":[${entry("C1", real)},${entry("C2", invented)},{"id":"C3","title":"Pay"""
        val result = extraction(listOf(real), answering(cut), UnlimitedAiRun)
        assertTrue(result.manifest.coverageWarnings.any { it.contains("length limit") && it.contains("2 complete entries") })
        assertEquals("the invented quotation is still refused", 1, result.manifest.findings.size)
        assertEquals(real, result.manifest.findings.single().candidate.sideA.sourceText)
        val broken = extraction(listOf(real), answering("""{"candidates":[${entry("C1", real)}],"extra":1}"""), UnlimitedAiRun)
        assertTrue("an answer that is wrong and not cut off is refused as before",
            broken.manifest.coverageWarnings.any { it.contains("STRICT_JSON_REJECTION") })
    }

    @Test
    fun theKeptTextIsTheSameOnBothTracks() {
        val kept = listOf(LegalTrack.CIVIL, LegalTrack.CRIMINAL).map { track ->
            var text = ""
            val runtime = object : Gemma3Runtime {
                override val modelName = "tracks"
                override fun isAvailable() = true
                override fun generate(prompt: String, maxTokens: Int): String? = null
                override fun generate(prompt: String, maxTokens: Int, cuts: List<Int>): String? {
                    text = prompt.substring(0, cuts.last())
                    assertTrue(prompt.substring(cuts.last()).contains("LEGAL TRACK: $track"))
                    return null
                }
            }
            ConstitutionalExtractionEngine.runExtraction(
                constitution, listOf(document(listOf("Page.")).copy(track = track)), GemmaConstitutionalAiModel(runtime),
                MissingHumanReviewer(), track = track, preparedAt = at, sealedAt = at
            )
            text
        }
        assertEquals(kept[0], kept[1])
    }
}
