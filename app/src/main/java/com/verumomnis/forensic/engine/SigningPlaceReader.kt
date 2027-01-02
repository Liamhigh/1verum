package com.verumomnis.forensic.engine

import com.verumomnis.forensic.engine.ai.AiRunControl
import com.verumomnis.forensic.engine.ai.AiStage
import com.verumomnis.forensic.engine.llm.AnswerForm
import com.verumomnis.forensic.llm.Gemma3Runtime
import kotlinx.coroutines.CancellationException
import java.io.Closeable

/**
 * What stands at one signing place. [ink] is the engine's measurement and [seen] the on-device AI's answer
 * from the same picture: true for marked, false for empty, null where there is none. [date] is the day and
 * month as the AI read them from the handwriting. It is never evidence text: nothing is quoted or compared from it.
 */
data class SigningReading(
    val page: Int, val kind: SigningKind, val label: String, val ink: Boolean?, val seen: Boolean? = null, val date: String = ""
)

/**
 * What the look at the signing places gave. [notLookedAt]: pages that were left out or could not be opened.
 * [noneFound]: pages whose text has a label for a signature, but on whose picture no place for one could be made out.
 */
data class SigningReadings(
    val places: List<SigningReading>, val notLookedAt: List<Int> = emptyList(), val aiPlaces: Int = 0, val noneFound: List<Int> = emptyList()
)

/** The pictures of the pages of one PDF. */
internal interface PageSight : Closeable {
    fun words(page: Int): PageWords
    fun picture(page: Int, view: PageBox, widest: Int): PagePicture
}

/**
 * Looks at the picture of every page on which something is to be signed, witnessed or dated. The engine
 * measures ink on all of them; then, if the phone's AI is there and can see, it is asked about the same places.
 */
internal class SigningPlaceReader(
    private val sight: PageSight,
    private val mostPages: Int = MOST_PAGES,
    private val onPage: (Int, Int) -> Unit = { _, _ -> }
) {
    private class Found(val page: Int, val place: SigningPlace, var reading: SigningReading)

    private val found = mutableListOf<Found>()
    private val missed = mutableListOf<Int>()
    private var opened = emptySet<Int>()

    fun measure(pageTexts: Map<Int, String>): SigningReadings {
        val signers = pageTexts.values.flatMap(SigningPlaces::signers).toSet()
        val pages = pageTexts.filterValues { SigningPlaces.mayStandIn(it) || SigningPlaces.mayHide(it, signers) }.keys.sorted()
        val words = mutableMapOf<Int, PageWords>()
        pages.drop(mostPages).forEach(missed::add)
        pages.take(mostPages).forEachIndexed { index, page ->
            onPage(index + 1, minOf(pages.size, mostPages))
            try {
                words[page] = sight.words(page)
                SigningPlaces.find(words.getValue(page)).forEach { measure(page, it) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                missed += page
            }
        }
        val whole = found.map { words.getValue(it.page) to it.place }
        for ((page, read) in words) {
            val here = found.filter { it.page == page }.mapNotNull { it.place.mark }
            SigningPlaces.findHidden(read, whole, signers).filter { place -> here.none { kotlin.math.abs(it.middle - place.mark!!.middle) < place.print } }.forEach { place ->
                try {
                    measure(page, place)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    missed += page
                }
            }
        }
        opened = words.keys.filterTo(mutableSetOf()) { SigningPlaces.hasLabel(pageTexts.getValue(it)) }
        found.sortWith(compareBy({ it.page }, { it.place.view.top }, { it.place.view.left }))
        return result()
    }

    private fun measure(page: Int, place: SigningPlace) {
        val ink = InkCheck.at(place, sight.picture(page, place.view, widest(place)))
        found += Found(page, place, SigningReading(page, place.kind, place.label, ink))
    }

    /** The AI's turn, after [measure]. Handwritten dates first: only the AI can read those. */
    fun look(runtime: Gemma3Runtime, run: AiRunControl): SigningReadings {
        if (found.isEmpty() || !runtime.openPictures()) return result()
        try {
            val order = found.sortedBy { if (it.place.kind == SigningKind.DATE) 0 else 1 }
            for ((done, one) in order.withIndex()) {
                if (!run.mayStart(AiStage.LOOKING)) break
                run.starting(AiStage.LOOKING, done, order.size, one.page)
                val picture = try {
                    sight.picture(one.page, one.place.view, widest(one.place))
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    continue
                }
                val seen = when (one.place.kind) {
                    SigningKind.SIGNATURE -> runtime.look(picture, SIGNED) { it.choose(listOf("Signed", "Blank")) == 0 }
                    SigningKind.WITNESSES -> runtime.look(picture, WITNESSED) { it.choose(listOf("Signed", "Blank")) == 0 }
                    SigningKind.DATE -> runtime.look(picture, DATED) { it.choose(listOf("Filled", "Blank")) == 0 }
                }
                val date = if (one.place.kind != SigningKind.DATE || seen != true || one.reading.ink == false) "" else
                    listOfNotNull(pick(runtime, picture, DAY, DAYS), pick(runtime, picture, MONTH, MONTHS)).takeIf { it.size == 2 }?.joinToString(" ").orEmpty()
                one.reading = one.reading.copy(seen = seen, date = date)
            }
        } finally {
            runtime.closePictures()
        }
        return result()
    }

    private fun pick(runtime: Gemma3Runtime, picture: PagePicture, question: String, options: List<String>): String? =
        runtime.look(picture, question) { form: AnswerForm -> options.getOrNull(form.choose(options)) }

    private fun result() = SigningReadings(found.map { it.reading }, missed.distinct().sorted(), found.count { it.reading.seen != null },
        (opened - found.map { it.page }.toSet() - missed.toSet()).sorted())

    private fun widest(place: SigningPlace) = if (place.kind == SigningKind.DATE) 1000 else 700

    companion object {
        /** About a second a page on a phone. */
        const val MOST_PAGES = 150

        private const val SIGNED = "Look at the signature line. Is it signed by hand or blank? Answer with one word: Signed or Blank."
        private const val WITNESSED = "Look at the witness lines. Has any witness signed by hand, or are they all blank? Answer with one word: Signed or Blank."
        private const val DATED = "Look at the date line. Has the day or month been filled in by hand, or is it blank? Answer with one word: Filled or Blank."
        private const val DAY = "Which day of the month is written on this line? Answer with the day."
        private const val MONTH = "Which month is written on this line? Answer with the name of the month."
        private val DAYS = (1..31).map { day ->
            "$day" + when { day in 11..13 -> "th"; day % 10 == 1 -> "st"; day % 10 == 2 -> "nd"; day % 10 == 3 -> "rd"; else -> "th" }
        }
        private val MONTHS = java.time.Month.entries.map { it.getDisplayName(java.time.format.TextStyle.FULL, java.util.Locale.ENGLISH) }
    }
}
