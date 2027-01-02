package com.verumomnis.forensic.engine

import kotlin.math.roundToInt

/** A box on a page in points (72 to the inch) from its top left corner. */
internal data class PageBox(val left: Float, val top: Float, val right: Float, val bottom: Float) {
    val width get() = right - left
    val height get() = bottom - top
    val middle get() = (top + bottom) / 2
}

internal data class PageWord(val text: String, val box: PageBox)

/** The printed words of one page with their places, as the phone's text reader found them in its picture. */
internal data class PageWords(val width: Float, val height: Float, val words: List<PageWord>)

/** Three bytes a point, row by row. [scale]: how many of these points make one point of the page. */
class PagePicture(val width: Int, val height: Int, val rgb: ByteArray, val scale: Float)

enum class SigningKind { SIGNATURE, WITNESSES, DATE }

/**
 * A place on a page that is there to be signed, witnessed or dated by hand. [view] is the part of the
 * page to look at, [print] the height of the print there and [gaps] the spaces left for day and month.
 */
internal data class SigningPlace(
    val kind: SigningKind, val label: String, val view: PageBox, val print: Float,
    val gaps: List<PageBox> = emptyList(), val gapsKnown: Boolean = false,
    /** Where the label itself stands, if it is one that says whose signature is wanted. */
    val mark: PageBox? = null
)

/** Finds the signing places of a page by what is printed at them. */
internal object SigningPlaces {
    private const val SIGNATURE_LABEL = """(?i)^signature(?:\s+of\b.{0,50})?\s*:?[\s_.]*$|^signatory\b.{0,60}$|^\W*duly\s+authori[sz]ed\W*$"""
    private const val WITNESS_LABEL = """(?i)^(?:as\s+)?witness(?:es)?\s*:?$|^witness\s+\d\s*:?[\s_.]*$"""
    private const val DATE_LINE = """(?i)^\W*(?:thus\s+\w+\s+and\s+)?signed\s+(?:at|on|and)\b.*\bday\b"""
    private const val ON_A_PAGE = """(?i)\bsignature\b|\bsignatory\b|\bduly\s+authori[sz]ed\b|\bwitness(?:es)?\s*:|^\s*(?:as\s+)?witness(?:es)?\s*$|\bsigned\s+(?:at|on)\b|\b(?:this|the)\b[\s\w.]{0,40}\bday\s+of\b"""
    private const val WIDEST_LABEL = 100

    /** The pages whose pictures are worth a look: their text speaks of signing, or has what a signature left of its label. */
    fun pages(pageTexts: Map<Int, String>): List<Int> {
        val signers = pageTexts.values.flatMap(::signers).toSet()
        return pageTexts.filterValues { mayStandIn(it) || mayHide(it, signers) }.keys.sorted()
    }

    private fun mayStandIn(text: String): Boolean = text.lineSequence().any { rx(ON_A_PAGE).containsMatchIn(it) }

    /** Whether a line of this text is by itself a label for a signature or a witness. */
    fun hasLabel(text: String): Boolean = text.lineSequence().map(String::trim).any {
        it.isNotEmpty() && it.first().let { c -> !c.isLetter() || c.isUpperCase() } && (rx(SIGNATURE_LABEL).matches(it) || rx(WITNESS_LABEL).matches(it))
    }

    /** The last words of the labels "Signature of ..." in this text: "franchisee". */
    fun signers(text: String): Set<String> = text.lineSequence()
        .mapNotNull { rx("(?i)^\\W*signature\\s+of\\s+(?:the\\s+)?(?:\\w+\\s+){0,3}?(\\w{4,30})\\W*$").find(it)?.groupValues?.get(1)?.lowercase() }.toSet()

    /** A signature written across its label hides most of it. What is left is a line that ends in the same word. */
    fun mayHide(text: String, signers: Set<String>): Boolean = signers.isNotEmpty() && text.lineSequence().any { line ->
        remains(line.split(rx("\\s+")).filter(String::isNotBlank), signers)
    }

    private fun remains(words: List<String>, signers: Set<String>): Boolean {
        val last = words.lastOrNull()?.lowercase()?.filter(Char::isLetter) ?: return false
        return last in signers && words.size <= 5 && words.dropLast(1).none { word ->
            val letters = word.lowercase().filter(Char::isLetter)
            letters.length > 3 && letters != "signature" && (0..letters.length - 4).none { letters.substring(it, it + 4) in "signature" }
        }
    }

    /** The labels that were read whole on other pages say where a hidden one stands, and how wide it is. */
    fun findHidden(page: PageWords, whole: List<Pair<PageWords, SigningPlace>>, signers: Set<String>): List<SigningPlace> {
        val known = whole.filter { (_, place) -> place.mark != null && place.label.lowercase().substringAfterLast(' ') in signers }
        return rows(page.words).flatMap(::pieces).filter { piece -> remains(piece.map { it.text }, signers) }.mapNotNull { piece ->
            val word = piece.last().box
            val (_, like) = known.filter { (other, place) -> kotlin.math.abs(place.mark!!.right / other.width - word.right / page.width) < 0.04f }
                .firstOrNull { (_, place) -> piece.joinToString(" ") { it.text } != place.label && place.label.lowercase().endsWith(piece.last().text.lowercase().filter(Char::isLetter)) } ?: return@mapNotNull null
            val mark = like.mark!!
            val right = word.right - mark.right
            val down = word.middle - mark.middle
            fun moved(box: PageBox) = PageBox(
                (box.left + right).coerceIn(0f, page.width), (box.top + down).coerceIn(0f, page.height),
                (box.right + right).coerceIn(0f, page.width), (box.bottom + down).coerceIn(0f, page.height)
            )
            like.copy(view = moved(like.view), mark = moved(mark))
        }
    }

    fun find(page: PageWords): List<SigningPlace> {
        val rows = rows(page.words)
        val pieces = rows.map(::pieces)
        fun view(left: Float, top: Float, right: Float, bottom: Float) = PageBox(
            left.coerceIn(0f, page.width), top.coerceIn(0f, page.height), right.coerceIn(0f, page.width), bottom.coerceIn(0f, page.height)
        )
        val found = mutableListOf<SigningPlace>()
        rows.forEachIndexed { index, row ->
            val line = row.joinToString(" ") { it.text }
            if (rx(DATE_LINE).containsMatchIn(line) || leavesRoomForADay(row)) found += date(row, ::view)
            for (piece in pieces[index]) {
                val text = piece.joinToString(" ") { it.text }.trim()
                if (text.length > WIDEST_LABEL) continue
                val box = around(piece)
                val print = box.height
                val middle = (box.left + box.right) / 2
                if (rx(WITNESS_LABEL).matches(text)) {
                    // Down to the next signing line, and no further right than the other party's column.
                    val next = rows.drop(index + 1).firstOrNull { later -> rx("(?i)^\\W*signed\\b").containsMatchIn(later.joinToString(" ") { it.text }) }
                    val bottom = minOf(box.top + 18 * print, next?.let { around(it).top } ?: page.height)
                    val column = pieces.drop(index).flatten().map(::around)
                        .filter { it.middle in box.top..bottom && it.left > box.left + 9 * print }.minOfOrNull { it.left } ?: page.width
                    val single = text.any(Char::isDigit)
                    found += if (single) SigningPlace(SigningKind.SIGNATURE, label(text), view(box.left, box.top - 4.5f * print, minOf(box.right + 20 * print, column), box.bottom + print), print)
                    else SigningPlace(SigningKind.WITNESSES, label(text), view(box.left - print, box.top - print / 2, minOf(box.left + 20 * print, column - print / 2), bottom), print)
                // A line of running text can begin with the word too, but then it does not begin with a capital.
                } else if (rx(SIGNATURE_LABEL).matches(text) && (text.first { it.isLetter() }.isUpperCase() || rx("(?i)duly").containsMatchIn(text))) {
                    val bare = text.filter(Char::isLetter).equals("signature", ignoreCase = true)
                    val beside = text.trimEnd('_', '.', ' ').endsWith(":")
                    val authorised = rx("(?i)duly").containsMatchIn(text)
                    val area = when {
                        beside || bare -> view(box.left - print, box.top - 4.5f * print, box.right + 24 * print, box.bottom + (if (bare) 3f else 1.5f) * print)
                        // The name and the office stand between the line and this label.
                        authorised -> view(middle - 12 * print, box.bottom - 12.5f * print, middle + 12 * print, box.bottom + print / 2)
                        else -> view(middle - maxOf(9.3f * print, box.width * 0.9f), box.middle - 7.4f * print, middle + maxOf(8.7f * print, box.width * 0.8f), box.middle + 1.3f * print)
                    }
                    val name = if (authorised) names(pieces.take(index).flatten(), box) + label(text) else label(text)
                    found += SigningPlace(SigningKind.SIGNATURE, name, area, print, mark = box.takeIf { !beside && !bare && !authorised })
                }
            }
        }
        return found.filter { it.view.width > 4 * it.print && it.view.height > 2 * it.print }
    }

    /** The name and office printed between the line and "(duly authorised)": they say whose place it is. */
    private fun names(above: List<List<PageWord>>, mark: PageBox): String {
        var from = mark
        return above.asReversed().mapNotNull { piece ->
            val box = around(piece)
            val text = piece.joinToString(" ") { it.text }
            val follows = box.bottom <= from.top + mark.height / 2 && from.top - box.bottom < 2.2f * mark.height && box.left < mark.right && box.right > mark.left
            if (!follows || text.count(Char::isLetter) < 4 || text.count(Char::isLetterOrDigit) * 10 < text.count { !it.isWhitespace() } * 7) null
            else { from = box; text }
        }.take(3).asReversed().joinToString("") { label(it) + ", " }
    }

    /** "this        day of": a space wide enough to write in. */
    private fun leavesRoomForADay(row: List<PageWord>): Boolean {
        val words = row.map { it.text.lowercase().filter(Char::isLetter) }
        val day = words.indexOf("day")
        return day > 0 && words.getOrNull(day + 1) == "of" && words[day - 1] in setOf("this", "the") &&
            row[day].box.left - row[day - 1].box.right > 2 * row[day].box.height
    }

    private fun date(row: List<PageWord>, view: (Float, Float, Float, Float) -> PageBox): SigningPlace {
        val box = around(row)
        val words = row.map { it.text.lowercase().filter(Char::isLetter) }
        val day = words.indexOf("day")
        val before = if (day > 0) words.take(day).indexOfLast { it == "this" || it == "the" } else -1
        val of = if (day >= 0) (day + 1 until words.size).firstOrNull { words[it] == "of" } ?: -1 else -1
        val print = (if (day >= 0) row[day].box else box).height
        val year = if (of >= 0) row.drop(of + 1).firstOrNull { rx("^\\W*(?:19|20)\\d{0,2}").containsMatchIn(it.text) } else null
        val gaps = buildList {
            fun gap(from: PageBox, to: Float) {
                if (to - from.right > print) add(view(from.right + print / 8, from.top - 1.6f * print, to - print / 8, from.bottom + 0.3f * print))
            }
            if (before >= 0) gap(row[before].box, row[day].box.left)
            if (of >= 0) gap(row[of].box, year?.box?.left ?: (row[of].box.right + 9 * print))
        }
        // What was written by hand is not read well as print, so it is left out of the name of the line.
        val line = row.filterIndexed { i, word -> i == before || i == day || gaps.none { (word.box.left + word.box.right) / 2 in it.left..it.right } }
        return SigningPlace(
            SigningKind.DATE, label(line.joinToString(" ") { it.text }), view(box.left - print, box.top - 4.3f * print, maxOf(box.right + print, box.left + 62 * print), box.bottom + 1.6f * print),
            print, gaps, gapsKnown = before >= 0 && of >= 0
        )
    }

    private fun label(text: String) = DatedPassages.cutAtWord(text.replace(rx("[_.]{3,}"), " ").replace(rx("\\s+"), " ").trim(' ', '(', ')', '{', '}', ':'), 90)

    private fun around(words: List<PageWord>) = PageBox(
        words.minOf { it.box.left }, words.minOf { it.box.top }, words.maxOf { it.box.right }, words.maxOf { it.box.bottom }
    )

    /** Words that stand beside one another, from left to right. */
    private fun rows(words: List<PageWord>): List<List<PageWord>> {
        val rows = mutableListOf<MutableList<PageWord>>()
        for (word in words.filter { it.text.isNotBlank() && it.box.height > 0 }.sortedWith(compareBy({ it.box.middle }, { it.box.left }))) {
            // A page that was scanned a little askew still has its words in rows: compare with the nearest one of each.
            val row = rows.takeLast(4).mapNotNull { row ->
                fun apart(other: PageWord) = maxOf(0f, word.box.left - other.box.right, other.box.left - word.box.right)
                val near = row.minByOrNull(::apart)!!
                val height = minOf(near.box.height, word.box.height)
                val off = kotlin.math.abs(near.box.middle - word.box.middle)
                if (off < minOf(height * 0.5f + apart(near) * 0.05f, height)) row to off else null
            }.minByOrNull { it.second }?.first
            if (row != null) row += word else rows += mutableListOf(word)
        }
        return rows.map { row -> row.sortedBy { it.box.left } }
    }

    /** A row cut where the space is wider than one between words. */
    private fun pieces(row: List<PageWord>): List<List<PageWord>> {
        val pieces = mutableListOf(mutableListOf(row.first()))
        row.zipWithNext { a, b ->
            if (b.box.left - a.box.right > 1.5f * minOf(a.box.height, b.box.height)) pieces += mutableListOf(b) else pieces.last() += b
        }
        return pieces
    }
}

/**
 * Measures whether ink stands at a signing place: strokes larger than the print around them, or marks in
 * the spaces left for day and month. Plain arithmetic on the picture. It cannot tell a signature from a stamp.
 */
internal object InkCheck {
    /** Darker than this part of the paper counts as ink. Pale marks printed behind the text do not. */
    private const val INK = 0.66f

    /** [onEdge]: how many of its points lie along the sides of the box around it, as those of a frame do. */
    private class Mark(val left: Int, val top: Int, val right: Int, val bottom: Int, val size: Int, val onEdge: Int) {
        val width get() = right - left + 1
        val height get() = bottom - top + 1
    }

    /**
     * True: ink stands there. False: none was measured. Null: it could not be told, because the spaces were not
     * made out or the largest mark is hardly larger than the print, as small initials are.
     */
    fun at(place: SigningPlace, picture: PagePicture): Boolean? {
        val print = place.print * picture.scale
        if (print < 4 || picture.width < 8 || picture.height < 8) return null
        val ink = ink(picture, print)
        if (place.kind != SigningKind.DATE) {
            val edge = if (place.kind == SigningKind.WITNESSES) 0.88f else 0.96f
            val tallest = marks(ink, picture.width, 0, 0, picture.width, picture.height).filter { mark ->
                mark.height >= 1.4f * print && mark.width >= 0.6f * print && mark.size < mark.width * mark.height * 0.3f && mark.onEdge < 0.8f * mark.size &&
                    (mark.left + mark.right) / 2f < edge * picture.width && mark.right > 0.04f * picture.width
            }.maxOfOrNull { it.height } ?: return false
            return if (tallest >= 2.2f * print) true else null
        }
        val written = place.gaps.any { gap ->
            val left = ((gap.left - place.view.left) * picture.scale).roundToInt().coerceIn(0, picture.width)
            val right = ((gap.right - place.view.left) * picture.scale).roundToInt().coerceIn(0, picture.width)
            val top = ((gap.top - place.view.top) * picture.scale).roundToInt().coerceIn(0, picture.height)
            val bottom = ((gap.bottom - place.view.top) * picture.scale).roundToInt().coerceIn(0, picture.height)
            right - left > 4 && bottom - top > 4 && marks(ink, picture.width, left, top, right, bottom).any {
                it.height >= 0.55f * print && it.size > print && it.height * 4 >= it.width
            }
        }
        return if (written) true else if (place.gapsKnown) false else null
    }

    /** The dark points, without the long straight lines of forms and frames. */
    private fun ink(picture: PagePicture, print: Float): BooleanArray {
        val w = picture.width
        val h = picture.height
        val grey = IntArray(w * h) { i ->
            fun part(at: Int) = picture.rgb[3 * i + at].toInt() and 0xff
            (part(0) * 30 + part(1) * 59 + part(2) * 11) / 100
        }
        val counts = IntArray(256)
        grey.forEach { counts[it]++ }
        var paper = 0
        var seen = 0
        while (paper < 255 && seen + counts[paper] <= grey.size / 2) seen += counts[paper++]
        val dark = BooleanArray(w * h) { grey[it] < paper * INK }
        val lines = BooleanArray(w * h)
        fun runs(outer: Int, inner: Int, longest: Float, at: (Int, Int) -> Int) {
            for (o in 0 until outer) {
                var from = 0
                for (i in 0..inner) if (i == inner || !dark[at(o, i)]) {
                    if (i - from > longest) for (k in from until i) lines[at(o, k)] = true
                    from = i + 1
                }
            }
        }
        runs(h, w, 8 * print) { y, x -> y * w + x }
        runs(w, h, 6 * print) { x, y -> y * w + x }
        return BooleanArray(w * h) { dark[it] && !lines[it] }
    }

    private fun marks(ink: BooleanArray, w: Int, left: Int, top: Int, right: Int, bottom: Int): List<Mark> {
        val done = BooleanArray(ink.size)
        val open = IntArray(ink.size)
        val all = IntArray(ink.size)
        val marks = mutableListOf<Mark>()
        for (y in top until bottom) for (x in left until right) {
            val start = y * w + x
            if (!ink[start] || done[start]) continue
            var l = x; var r = x; var t = y; var b = y; var size = 0; var waiting = 1
            open[0] = start
            done[start] = true
            while (waiting > 0) {
                val at = open[--waiting]
                val cx = at % w
                val cy = at / w
                all[size++] = at
                l = minOf(l, cx); r = maxOf(r, cx); t = minOf(t, cy); b = maxOf(b, cy)
                for (ny in maxOf(top, cy - 1)..minOf(bottom - 1, cy + 1)) for (nx in maxOf(left, cx - 1)..minOf(right - 1, cx + 1)) {
                    val next = ny * w + nx
                    if (ink[next] && !done[next]) { done[next] = true; open[waiting++] = next }
                }
            }
            val near = maxOf(3, minOf(r - l, b - t) / 20)
            val onEdge = (0 until size).count { i ->
                val px = all[i] % w
                val py = all[i] / w
                px - l <= near || r - px <= near || py - t <= near || b - py <= near
            }
            marks += Mark(l, t, r, b, size, onEdge)
        }
        return marks
    }
}
