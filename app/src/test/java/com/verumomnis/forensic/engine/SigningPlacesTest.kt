package com.verumomnis.forensic.engine

import com.verumomnis.forensic.engine.ai.AiRunControl
import com.verumomnis.forensic.engine.ai.AiStage
import com.verumomnis.forensic.engine.ai.UnlimitedAiRun
import com.verumomnis.forensic.engine.llm.AnswerForm
import com.verumomnis.forensic.llm.Gemma3Runtime
import com.verumomnis.forensic.llm.UnavailableGemma3Runtime
import org.junit.Assert.*
import org.junit.Test

/** What the pictures of the pages show where something is to be signed (KNOWN_BUGS BUG-026). */
class SigningPlacesTest {
    /** A drawn page: its print is grey bars where the words stand, [ink] is what a hand or a stamp added. */
    private class Page(val words: List<PageWord>, val ink: (Int, Int) -> Int? = { _, _ -> null })

    private fun words(text: String, left: Float, top: Float, height: Float = 9f): List<PageWord> {
        var x = left
        return text.split(" ").filter { it.isNotEmpty() }.map { word ->
            PageWord(word, PageBox(x, top, x + word.length * 5f, top + height)).also { x += word.length * 5f + 3f }
        }
    }

    private class Sight(val pages: Map<Int, Page>, val broken: Set<Int> = emptySet()) : PageSight {
        val drawn = mutableListOf<Int>()
        var closed = false
        override fun words(page: Int): PageWords {
            check(page !in broken) { "synthetic" }
            return PageWords(595f, 842f, pages.getValue(page).words)
        }

        override fun picture(page: Int, view: PageBox, widest: Int): PagePicture {
            drawn += page
            val scale = minOf(300f / 72, widest / maxOf(view.width, view.height))
            val w = (view.width * scale).toInt()
            val h = (view.height * scale).toInt()
            val rgb = ByteArray(w * h * 3) { 255.toByte() }
            val of = pages.getValue(page)
            for (y in 0 until h) for (x in 0 until w) {
                val px = view.left + x / scale
                val py = view.top + y / scale
                val print = of.words.any { px in it.box.left..it.box.right && py in it.box.top..it.box.bottom && ((px - it.box.left) * 2).toInt() % 5 < 2 }
                val tone = of.ink(px.toInt(), py.toInt()) ?: if (print) 40 else continue
                for (c in 0..2) rgb[3 * (y * w + x) + c] = tone.toByte()
            }
            return PagePicture(w, h, rgb, scale)
        }

        override fun close() { closed = true }
    }

    /** A slanting stroke from [x], [y] upwards, as a pen leaves it. */
    private fun stroke(x: Int, y: Int, rise: Int = 45): (Int, Int) -> Int? = { px, py -> if (py in y - rise..y && kotlin.math.abs(px - x - (y - py)) <= 1) 20 else null }

    /** What every form has: the line to sign on, a frame, and the pale mark printed behind the text. */
    private val form: (Int, Int) -> Int? = { x, y ->
        when {
            y == 690 && x in 380..500 -> 30
            (x == 560 && y in 600..800) || (y == 600 && x in 400..560) -> 30
            (x + y) % 90 < 25 -> 205
            else -> null
        }
    }

    private fun both(one: (Int, Int) -> Int?, other: (Int, Int) -> Int?): (Int, Int) -> Int? = { x, y -> one(x, y) ?: other(x, y) }

    private val label = words("Signature of Tenant", 385f, 695f)
    private val dateLine = words("Signed at Port Lyle on this", 60f, 300f) + words("day of", 270f, 300f) + words("2031", 420f, 300f)
    private val text = "Signature of Tenant"

    private fun places(vararg pages: Pair<Int, Page>, texts: Map<Int, String> = pages.associate { it.first to text }) =
        SigningPlaceReader(Sight(pages.toMap())).measure(texts)

    @Test fun aLineFrameOrPaleMarkIsNoSignatureAndAStrokeIsOne() {
        val read = places(1 to Page(label, form), 2 to Page(label, both(stroke(400, 700), form)))
        assertEquals(listOf(false, true), read.places.map { it.ink })
        assertEquals(listOf("Signature of Tenant"), read.places.map { it.label }.distinct())
        assertTrue(read.places.all { it.seen == null && it.date.isEmpty() })
    }

    @Test fun aSignatureAcrossItsLabelIsFoundByWhatIsLeftOfTheLabel() {
        val left = label.takeLast(1)
        val texts = mapOf(1 to "Rent is due.\nSignature of Tenant", 2 to "Rent is due.\nTenant", 3 to "The rent is paid by the Tenant", 4 to "Notice\nTenant")
        val elsewhere = Page(words("Tenant", 60f, 100f), form)
        val read = places(1 to Page(label, form), 2 to Page(left, both(stroke(400, 700), form)), 3 to Page(left), 4 to elsewhere, texts = texts)
        assertEquals(listOf(1 to false, 2 to true), read.places.map { it.page to it.ink })
        assertEquals("the same word elsewhere on a page is no signing place", emptyList<Int>(), read.notLookedAt)
        assertEquals(emptyList<Int>(), read.noneFound)
        val scrawled = places(5 to Page(words("S~g", 385f, 695f)), texts = mapOf(5 to "Rent is due.\nSignature"))
        assertEquals("the reader is sent to look at a label that has no place", listOf(5), scrawled.noneFound)
        val prose = Page(words("signature of the Tenant may be asked for", 60f, 100f))
        assertEquals(SigningReadings(emptyList()), places(1 to prose, texts = mapOf(1 to "signature of the Tenant may be asked for")))
    }

    @Test fun smallInitialsAreLeftOpenAndNeverCalledEmpty() {
        val read = places(1 to Page(label, both(stroke(430, 688, 15), form)))
        assertEquals(listOf<Boolean?>(null), read.places.map { it.ink })
        assertTrue(plain(read).contains("\"Signature of Tenant\": open, look at the page: PDF page: 1"))
    }

    @Test fun aPageWithOnlyADateLineIsLookedAt() {
        val dated = Page(words("Dated at Port Lyle on this", 60f, 300f) + words("day of", 270f, 300f) + words("2031", 420f, 300f))
        assertEquals(listOf(SigningKind.DATE to false), places(1 to dated, texts = mapOf(1 to "Dated at Port Lyle on this day of 2031")).places.map { it.kind to it.ink })
    }

    @Test fun theSpaceForDayAndMonthIsEmptyOrFilledIn() {
        val texts = mapOf(1 to "Signed at Port Lyle on this day of 2031", 2 to "Signed at Port Lyle on this day of 2031")
        val read = places(1 to Page(dateLine), 2 to Page(dateLine, both(stroke(225, 308, 12), stroke(330, 308, 12))), texts = texts)
        assertEquals(listOf(false, true), read.places.map { it.ink })
        assertEquals("Signed at Port Lyle on this day of 2031", read.places.first().label)
        // Words read where the hand wrote are no part of the line's name.
        val garbled = Page(dateLine + words("Qx", 215f, 300f), stroke(225, 308, 12))
        assertEquals("Signed at Port Lyle on this day of 2031", places(1 to garbled, texts = texts.minus(2)).places.single().label)
    }

    @Test fun thePrintedNameSaysWhosePlaceItIs() {
        val page = Page(words("TERN HARBOUR TRADING LTD", 380f, 695f) + words("(Lessor)", 380f, 712f) + words("(duly authorised)", 380f, 729f) + words("AS WITNESSES:", 60f, 640f) +
            words("1.", 60f, 665f) + words("2.", 60f, 700f), both(stroke(90, 668, 30), form))
        val read = places(1 to page, texts = mapOf(1 to "(duly authorised)"))
        assertEquals(mapOf("AS WITNESSES" to true, "TERN HARBOUR TRADING LTD, Lessor, duly authorised" to false), read.places.associate { it.label to it.ink })
    }

    @Test fun rowsOfASlantedScanAreStillRows() {
        val slanted = dateLine.map { it.copy(box = it.box.copy(top = it.box.top - it.box.left * 0.04f, bottom = it.box.bottom - it.box.left * 0.04f)) }
        assertEquals(SigningKind.DATE, SigningPlaces.find(PageWords(595f, 842f, slanted + words("Another line of print below it", 60f, 318f))).single().kind)
        assertEquals("Signed at Port Lyle on this day of 2031", SigningPlaces.find(PageWords(595f, 842f, slanted + words("Another line of print below it", 60f, 318f))).single().label)
    }

    @Test fun aPageThatCannotBeOpenedOrIsLeftOutIsNamed() {
        val sight = Sight(mapOf(1 to Page(label), 2 to Page(label), 3 to Page(label)), broken = setOf(1))
        val read = SigningPlaceReader(sight, mostPages = 2).measure((1..3).associateWith { text } + (4 to "Nothing of the kind."))
        assertEquals(listOf(1, 3), read.notLookedAt)
        assertEquals(listOf(2), read.places.map { it.page })
    }

    /** Answers from [answers] by the words of the question. */
    private class Seeing(val answers: Map<String, String>, val opens: Boolean = true) : Gemma3Runtime {
        val asked = mutableListOf<String>()
        var closed = 0
        override val modelName = "test-seeing"
        override fun isAvailable() = true
        override fun generate(prompt: String, maxTokens: Int): String? = null
        override fun openPictures() = opens
        override fun closePictures() { closed++ }
        override fun <T> look(picture: PagePicture, question: String, answer: (AnswerForm) -> T): T? {
            asked += question
            val wanted = answers.entries.firstOrNull { it.key in question }?.value ?: return null
            return answer(object : AnswerForm {
                override fun add(text: String) = Unit
                override fun write(maxTokens: Int) = ""
                override fun choose(options: List<String>) = options.indexOf(wanted).also { check(it >= 0) { "$wanted is none of $options" } }
            })
        }
    }

    private fun plain(signing: SigningReadings) = SigningPlacesReport.blocks(signing).joinToString("\n") {
        when (it) { is V527Block.Bullets -> it.lines().joinToString("\n"); is V527Block.Paragraph -> it.text; else -> it.toString() }
    }

    @Test fun whereEngineAndAiDoNotAgreeThePlaceStaysOpen() {
        val sight = Sight(mapOf(1 to Page(label, form), 2 to Page(label, both(stroke(400, 700), form)), 3 to Page(dateLine, both(stroke(225, 308, 12), stroke(330, 308, 12)))))
        val reader = SigningPlaceReader(sight)
        reader.measure(mapOf(1 to text, 2 to text, 3 to "Signed at Port Lyle on this day of 2031"))
        val ai = Seeing(mapOf("signature line" to "Signed", "date line" to "Filled", "Which day" to "11th", "Which month" to "December"))
        val read = reader.look(ai, UnlimitedAiRun)
        assertEquals("dates come first: only the AI can read them", listOf(true, true, true), ai.asked.take(3).mapIndexed { i, it -> listOf("date line", "Which day", "Which month")[i] in it })
        assertEquals(1, ai.closed)
        assertEquals(3, read.aiPlaces)
        val report = plain(read)
        assertTrue(report, report.contains("\"Signature of Tenant\": marked by hand or stamp on PDF page: 2; open, look at the page: PDF page: 1"))
        assertTrue(report, report.contains("is filled in. The AI read the handwriting as 11th December. That is a reading, not a quotation"))
    }

    @Test fun withoutAnAiThatSeesTheEngineAnswersAlone() {
        val reader = SigningPlaceReader(Sight(mapOf(1 to Page(label, form))))
        val measured = reader.measure(mapOf(1 to text))
        assertEquals(measured, reader.look(UnavailableGemma3Runtime, UnlimitedAiRun))
        val blind = Seeing(emptyMap(), opens = false)
        assertEquals(measured, reader.look(blind, UnlimitedAiRun))
        assertTrue(blind.asked.isEmpty())
        val report = plain(measured)
        assertTrue(report, report.contains("\"Signature of Tenant\": empty on PDF page: 1"))
        assertFalse(report, report.contains("AI"))
        // A page that will not draw a second time costs the AI that place, not the report its measurement.
        val once = object : PageSight by Sight(mapOf(1 to Page(label, form))) {
            val inner = Sight(mapOf(1 to Page(label, form)))
            var left = 1
            override fun picture(page: Int, view: PageBox, widest: Int): PagePicture { check(left-- > 0) { "synthetic" }; return inner.picture(page, view, widest) }
        }
        val fragile = SigningPlaceReader(once)
        assertEquals(fragile.measure(mapOf(1 to text)), fragile.look(Seeing(mapOf("signature line" to "Blank")), UnlimitedAiRun))
        // An AI that gives no answer leaves the engine's measurement as it is.
        assertEquals(measured, reader.look(Seeing(emptyMap()), UnlimitedAiRun))
    }

    @Test fun theAiStopsWhenItsTimeIsUp() {
        val reader = SigningPlaceReader(Sight((1..5).associateWith { Page(label, form) }))
        reader.measure((1..5).associateWith { text })
        val ai = Seeing(mapOf("signature line" to "Blank"))
        var left = 2
        val run = object : AiRunControl by UnlimitedAiRun {
            override fun mayStart(stage: AiStage) = stage == AiStage.LOOKING && left-- > 0
        }
        val read = reader.look(ai, run)
        assertEquals(2, read.aiPlaces)
        assertEquals(1, ai.closed)
        assertEquals(List(5) { false }, read.places.map { it.ink })
    }
}
