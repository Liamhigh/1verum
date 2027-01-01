package com.verumomnis.forensic

import com.verumomnis.forensic.crypto.Sha512
import com.verumomnis.forensic.engine.V527ReportComposer
import com.verumomnis.forensic.engine.V527ReportInput
import com.verumomnis.forensic.engine.V527ReportVerifier
import com.verumomnis.forensic.engine.ai.*
import com.verumomnis.forensic.engine.llm.AnswerForm
import com.verumomnis.forensic.llm.Gemma3Runtime
import com.verumomnis.forensic.work.ReportAiRun
import org.junit.Assert.*
import org.junit.Test
import java.time.Instant

/** The on-device AI fills in a form: it can only quote what stands on the page. Every name is invented. */
class AnswerFormsTest {
    private val agreement = """
        SALE OF SHARES AGREEMENT
        Made on 4 March 2031 between Orla Brandt ("the Seller") and Tern Harbour Trading Ltd ("the Buyer").
        1. The Seller sells 400 ordinary shares to the Buyer for R640,000.
        2. The price is payable in two instalments: R240,000 on signature and R400,000
        by 30 June 2031.
        Signed at Port Lyle on 4 March 2031.
    """.trimIndent()
    private val letter = """
        From: Marek Vane <m.vane@ternharbour.example>
        To: Orla Brandt
        Date: 11 July 2031 09:14
        I have your letter of 7 July. There is no second instalment outstanding. Nothing more is due.
        Nothing more is due.
        On Mon, 7 July 2031 at 08:05 Orla Brandt <orla@brandt.example> wrote:
    """.trimIndent()

    /** Writes [words] in turn and takes the first option that is open; [nothing] ends at once. */
    private class Runtime(val words: List<String> = listOf("Payment", "Orla Brandt"), val nothing: Boolean = false, val breaks: Boolean = false) : Gemma3Runtime {
        val prompts = mutableListOf<Pair<String, List<Int>>>()
        val offered = mutableListOf<List<String>>()
        override val modelName = "form"
        override val fillsForms = true
        override fun isAvailable() = true
        override fun generate(prompt: String, maxTokens: Int): String? = error("no free text is asked for")
        override fun <T> fill(prompt: String, maxTokens: Int, cuts: List<Int>, fill: (AnswerForm) -> T): T? {
            prompts += prompt to cuts
            if (breaks) return null
            var written = 0
            return fill(object : AnswerForm {
                override fun add(text: String) = Unit
                override fun write(maxTokens: Int) = words[written++ % words.size]
                override fun choose(options: List<String>): Int {
                    offered += options
                    return if (nothing) options.lastIndex else 0
                }
            })
        }
    }

    private val law = "Constitution: never invent a quotation."
    private val at = Instant.parse("2031-08-01T10:00:00Z")

    private fun extraction(runtime: Gemma3Runtime, run: AiRunControl = UnlimitedAiRun): ConstitutionalExtractionResult {
        val pages = listOf(agreement, letter)
        val bytes = pages.joinToString("\n").toByteArray()
        return ConstitutionalExtractionEngine.runExtraction(
            ConstitutionSnapshot("v8", law, Sha512.hash(law)),
            listOf(SealedDocumentInput("DOC1", "Bundle.pdf", "VO-TEST00000001", Sha512.hash(bytes),
                pages.mapIndexed { i, text -> SealedPageText(i + 1, text, Sha512.hash(text)) }, originalBytes = bytes)),
            GemmaConstitutionalAiModel(runtime), MissingHumanReviewer(), preparedAt = at, sealedAt = at, aiRun = run
        )
    }

    @Test
    fun onlyWholePassagesThatStandOnceOnThePageCanBeQuoted() {
        val first = AnswerForms.sentencesOf(agreement)
        assertEquals(listOf("Made on", "1. The Seller", "2. The price", "Signed at"), first.map { text -> listOf("Made on", "1. The Seller", "2. The price", "Signed at").first { text.startsWith(it) } })
        assertTrue("a passage runs on over the line", first[2].endsWith("by 30 June 2031."))
        val second = AnswerForms.sentencesOf(letter)
        assertEquals(listOf("I have your letter of 7 July.", "There is no second instalment outstanding."), second)
        (first + second).forEach { assertEquals(1, Regex.escape(it).toRegex().findAll(agreement + "\n" + letter).count()) }
        assertTrue(AnswerForms.sentencesOf("").isEmpty())
    }

    @Test
    fun everyQuotationIsExactAndANameThatIsNotInItIsNotPrinted() {
        val runtime = Runtime()
        val result = extraction(runtime)
        val found = result.manifest.findings.map { it.candidate }
        assertEquals(listOf(1, 1, 1, 2, 2), found.map { it.sideA.page })
        found.forEach { assertTrue(it.sideA.sourceText in listOf(agreement, letter)[it.sideA.page - 1]) }
        assertEquals("each has its own number", 5, found.map { it.id }.toSet().size)
        assertEquals("Orla Brandt", found[0].actorA)
        assertEquals("the name does not stand in the second quotation", AnswerForms.NOT_STATED, found[1].actorA)
        assertTrue("nothing is added to the words of the page", found.all { it.propositionVerified && it.contradiction == it.sideA.sourceText.replace(Regex("\\s+"), " ") })
    }

    @Test
    fun itIsAskedForNoJudgementAndTheReportSaysWhoComparedThePages() {
        val runtime = Runtime()
        val result = extraction(runtime)
        assertEquals("one question for each page", 2, runtime.prompts.size)
        assertEquals("the instructions are the same for every page", 1, runtime.prompts.map { (prompt, cuts) -> prompt.substring(0, cuts[1]) }.toSet().size)
        assertTrue(runtime.prompts.none { (prompt, cuts) -> prompt.substring(0, cuts[1]).contains("Orla") })
        assertTrue(result.manifest.coverageWarnings.any { "compared with each other by the engine's own checks" in it })
        assertTrue(result.manifest.findings.all { it.antithesis.failure == "ANTITHESIS_NOT_RUN" && it.verification.consensus != "ACCEPTED" })
    }

    @Test
    fun aPageWithNothingAndAnAnswerThatBreaksOffAreTwoDifferentThings() {
        val nothing = extraction(Runtime(nothing = true)).manifest
        assertTrue(nothing.findings.isEmpty() && nothing.rejections.isEmpty())
        val broken = extraction(Runtime(breaks = true)).manifest
        assertTrue(broken.findings.isEmpty())
        assertEquals(2, broken.rejections.count { it.reason == "MODEL_RETURNED_NO_RESPONSE" })
    }

    @Test
    fun allTheTimeGoesToReading() {
        var time = 0L
        val run = ReportAiRun(1000, { time }, readsOnly = true)
        assertTrue(run.mayStart(AiStage.READING))
        time = 950
        assertTrue(run.mayStart(AiStage.READING))
        time = 1000
        assertFalse(run.mayStart(AiStage.READING))
    }

    @Test
    fun theReportPrintsThePassagesWithTheStoryAndNotAsContradictions() {
        val input = V527ReportInput(
            sourceName = "Bundle.pdf", sourceSha512 = "ab".repeat(32), sourceSizeBytes = 1L, totalPages = 2,
            pageTexts = mapOf(1 to agreement, 2 to letter), constitutional = extraction(Runtime())
        )
        val composed = V527ReportComposer.build(input)
        val text = composed.plainText
        val section = text.substringAfter("Passages the AI Picked Out").substringBefore("Corroboration Quorum")
        assertTrue(section, "PDF page: 2 — Payment: \"There is no second instalment outstanding.\"" in section)
        assertTrue("5 engine-retained finding(s) entered report post-processing and 5 are rendered" in text)
        assertEquals(0, composed.promotedDCount)
        assertFalse("[I-01]" in text)
        val checked = V527ReportVerifier.verifyText(text, input.pageTexts)
        assertTrue(checked.failedTests.joinToString(), checked.passed)
    }
}
