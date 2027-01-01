package com.verumomnis.forensic.engine

import java.time.DateTimeException
import java.time.LocalDate

/**
 * The dated passages of a document, in date order, each word for word with the pages it stands on.
 * A date alone on its line says nothing by itself, so it is given with the sender and subject beside
 * it, or the title of a page that opens with it, and with the words that follow.
 */
object DatedPassages {
    /** [quoted] is false for an entry put together from several lines of one page. */
    data class Entry(val date: LocalDate, val text: String, val pages: List<Int>, val quoted: Boolean)

    private const val MONTH = "(Jan(?:uary)?|Feb(?:ruary)?|Mar(?:ch)?|Apr(?:il)?|May|June?|July?|Aug(?:ust)?|Sep(?:t(?:ember)?)?|Oct(?:ober)?|Nov(?:ember)?|Dec(?:ember)?)"
    /** "31st of July 2026", "11th day of December 2018"; a scan may space the small word out: "31st o f July". */
    private const val OF = """(?:day\s+)?(?:o\s?f\s+)?"""
    private val DAY_FIRST = Regex("""\b(\d{1,2})(?:\s?(?:st|nd|rd|th))?\s+$OF$MONTH\.?,?\s+((?:19|20)\d{2})\b""", RegexOption.IGNORE_CASE)
    private val MONTH_FIRST = Regex("""\b$MONTH\.?\s+(\d{1,2})(?:st|nd|rd|th)?,?\s+((?:19|20)\d{2})\b""", RegexOption.IGNORE_CASE)
    private val ISO = Regex("""\b((?:19|20)\d{2})[-/](\d{2})[-/](\d{2})\b""")
    private val MONTHS = listOf("jan", "feb", "mar", "apr", "may", "jun", "jul", "aug", "sep", "oct", "nov", "dec")

    /** Words that only introduce a date or name a weekday or a time. */
    private val DATE_FURNITURE = Regex(
        """\b(?:date|dated|sent|on|at|day|am|pm|(?:mon|tues?|wed(?:nes)?|thu(?:rs)?|fri|sat(?:ur)?|sun)(?:day)?|sast|gmt|utc)\b""",
        RegexOption.IGNORE_CASE
    )
    private val HEADER = Regex("""^\s*(From|To|Subject)\s*:\s*(\S.*)$""", RegexOption.IGNORE_CASE)
    private val ADDRESS = Regex("""^(?:.{0,200}[<\s])?[\w.+-]+@[\w.-]+>?\s*[,;]?$|^B?cc:""", RegexOption.IGNORE_CASE)
    /** What is left of a mail header broken over lines: a time, or a label with nothing after it. */
    private val HEADER_LEFTOVER = Regex("""(?:at\s+)?[\d:.\s]+(?:am|pm)?|(?:From|To|Cc|Bcc|Subject|Sent|Date)\s*:""", RegexOption.IGNORE_CASE)
    private val BULLET = Regex("""^(?:[•*>–-]\s|\d+[.)]\s|(?:date|sent|event|section)\s*:)""", RegexOption.IGNORE_CASE)
    private val RECIPIENT = Regex("^(?:To|Cc|Bcc)\\s*:", RegexOption.IGNORE_CASE)
    private val REPLY_LINE = Regex("""^>?\s*On\s+(?:(?:Mon|Tue|Wed|Thu|Fri|Sat|Sun)\b|\d{1,2}\s+\w{3}\w*\s+\d{4},\s+at\b)""")
    private val WROTE = Regex("""\bwrote\s*(?::|-+)$|\bwrote\s*--""")
    private const val MAX_CHARS = 420
    private const val FOLLOWING_CHARS = 180

    fun from(pageTexts: Map<Int, String>): List<Entry> {
        val found = LinkedHashMap<String, Entry>()
        fun add(entry: Entry) {
            val key = entry.date.toString() + "|" + entry.text.lowercase().filter { it.isLetterOrDigit() }
            val earlier = found[key]
            found[key] = if (earlier == null) entry else earlier.copy(pages = (earlier.pages + entry.pages).distinct().sorted())
        }
        // A line printed on page after page is the file's header or footer, not part of any passage.
        val running = pageTexts.values.flatMap { text -> text.lines().map { it.trim() }.filter { it.isNotEmpty() }.distinct() }
            .groupingBy { it }.eachCount().filterValues { it >= maxOf(6, pageTexts.size / 5) }.keys
        pageTexts.toSortedMap().forEach { (page, text) ->
            val lines = text.lines().map { it.trim() }.map { if (it in running) "" else it }
            sentences(lines).forEach sentence@{ (line, sentence) ->
                val quote = tidy(sentence)
                val (date, matched) = firstDate(quote) ?: return@sentence
                val lastLine = line + sentence.count { it == '\n' }
                val context = when {
                    !saysMoreThanADate(quote, matched) -> contextOf(lines, line, lastLine)
                    WROTE.containsMatchIn(quote) -> "\"$quote\" ${if ("[Quoted" in quote) "" else following(lines, lastLine)}".trim()
                    else -> null
                }
                if (context != null) add(Entry(date, context, listOf(page), false))
                else if (saysMoreThanADate(quote, matched)) add(Entry(date, cutAtWord(quote, MAX_CHARS), listOf(page), true))
            }
        }
        return found.values.sortedWith(compareBy<Entry> { it.date }.thenBy { it.pages.first() })
    }

    private fun tidy(text: String) = text.replace(rx("\\s+"), " ").trim().trimStart('•', '-', '–', '*', '>', ' ')

    private fun standsAlone(line: String): Boolean = line.isBlank() || EvidenceTextQuality.isSealArtifact(line) ||
        HEADER.containsMatchIn(line) || ADDRESS.containsMatchIn(line) || BULLET.containsMatchIn(line) || REPLY_LINE.containsMatchIn(line)

    /** Whole sentences with the line each starts on; a line that fills the page's width runs on into the next. */
    internal fun sentences(lines: List<String>): List<Pair<Int, String>> {
        // A long stamp under the page says nothing about how wide its text runs.
        val width = lines.filterNot(EvidenceTextQuality::isSealArtifact).maxOfOrNull { it.length } ?: 0
        val out = mutableListOf<Pair<Int, String>>()
        var index = 0
        while (index < lines.size) {
            val start = index
            val block = StringBuilder(lines[index])
            // "On <date>, <sender> wrote:" is one line of a printed reply, however the page breaks it.
            val replyEnd = if (!REPLY_LINE.containsMatchIn(lines[index])) null
                else (index..minOf(index + 3, lines.lastIndex)).firstOrNull { "wrote" in lines[it] }
            while (replyEnd != null && index < replyEnd) block.append('\n').append(lines[++index])
            while (replyEnd == null && index + 1 < lines.size && block.length < 1200 &&
                (lines[index].length >= width * 0.6 || lines[index].isNotBlank() && lines[index + 1].firstOrNull()?.isLowerCase() == true) &&
                !HEADER.containsMatchIn(lines[index]) && !block.endsWith(":") && !standsAlone(lines[index + 1])
            ) {
                index++
                block.append('\n').append(lines[index])
            }
            index++
            if (EvidenceTextQuality.isSealArtifact(lines[start])) continue
            var from = 0
            // A full stop after a short word is usually an abbreviation ("No.", "Mr."), not an end.
            val ends = rx("""[!?]\s+|[^\s.]{4,}\.\s+""").findAll(block).map { it.range.last + 1 } + block.length
            ends.forEach { end ->
                out += (start + block.substring(0, from).count { it == '\n' }) to block.substring(from, end).trim()
                from = end
            }
        }
        return out.filter { it.second.isNotBlank() }
    }

    private fun firstDate(text: String): Pair<LocalDate, String>? = dated(text).firstOrNull()

    /** Every date written out in [text]. */
    internal fun datesIn(text: String): Set<LocalDate> = dated(text).map { it.first }.toSet()

    private fun dated(text: String): Sequence<Pair<LocalDate, String>> {
        fun month(name: String) = MONTHS.indexOf(name.take(3).lowercase()) + 1
        val found = DAY_FIRST.findAll(text).map { m -> m to Triple(m.groupValues[3], month(m.groupValues[2]), m.groupValues[1]) } +
            MONTH_FIRST.findAll(text).map { m -> m to Triple(m.groupValues[3], month(m.groupValues[1]), m.groupValues[2]) } +
            ISO.findAll(text).map { m -> m to Triple(m.groupValues[1], m.groupValues[2].toInt(), m.groupValues[3]) }
        return found.sortedBy { it.first.range.first }.mapNotNull { (match, ymd) ->
            try {
                LocalDate.of(ymd.first.toInt(), ymd.second, ymd.third.toInt()) to match.value
            } catch (notADate: DateTimeException) {
                null
            }
        }
    }

    private fun saysMoreThanADate(quote: String, date: String): Boolean =
        quote.replace(date, " ").replace(DATE_FURNITURE, " ").count { it.isLetter() } >= 4

    /** What stands beside a date that is alone on its line. */
    private fun contextOf(lines: List<String>, index: Int, lastLine: Int): String? {
        val above = lines.subList(0, index).asReversed().filter { it.isNotBlank() }
        val headers = (above.take(3) + lines.drop(lastLine + 1).takeWhile { it.isNotBlank() }.take(3))
            .mapNotNull { HEADER.find(it) }.distinctBy { it.groupValues[1].lowercase() }
            .associate { it.groupValues[1].lowercase() to cutAtWord(it.groupValues[2].trim(), 140) }
        val sender = headers["from"] ?: printedSender(above)
        val title = lines.take(index).filter { it.isNotBlank() }
            .takeIf { it.size in 1..5 }?.first()?.takeIf { it.first().isUpperCase() && it.count(Char::isLetter) >= 8 && !standsAlone(it) }
        val span = rx("""\d{1,2}\s*[–-]\s*\d{1,2}\s+[A-Z][a-z]{2,}\.?\s+\d{4}""").find(lines[index])?.value
        val parts = listOfNotNull(
            span?.let { "Dates given: \"$it\"" },
            sender?.let { "From: \"$it\"" },
            headers["to"]?.let { "To: \"$it\"" },
            headers["subject"]?.let { "Subject: \"$it\"" },
            if (sender == null && headers.isEmpty()) title?.let { "Page headed: \"${cutAtWord(it, 160)}\"" } else null,
            following(lines, lastLine).ifBlank { null }
        )
        return parts.joinToString("; ").ifBlank { null }
    }

    /**
     * Printed mail gives the sender on the line above "To:" and the date. An address below "To:" is a
     * recipient whose line was wrapped, and is never taken for the sender.
     */
    private fun printedSender(above: List<String>): String? {
        val block = above.take(8).takeWhile { ADDRESS.containsMatchIn(it) || RECIPIENT.containsMatchIn(it) }.asReversed()
        val firstRecipient = block.indexOfFirst { RECIPIENT.containsMatchIn(it) }
        val sender = if (firstRecipient < 0) block.lastOrNull() else block.getOrNull(firstRecipient - 1)
        return sender?.takeUnless { it.endsWith(",") || it.endsWith(";") || ':' in it }
    }

    /** The first words after line [index]; empty where another message or date begins before any word. */
    private fun following(lines: List<String>, index: Int): String {
        val words = StringBuilder()
        for (line in lines.drop(index + 1)) {
            val plain = tidy(line)
            val passed = plain.isBlank() || EvidenceTextQuality.isSealArtifact(plain) || HEADER_LEFTOVER.matches(plain) ||
                RECIPIENT.containsMatchIn(plain) || plain.startsWith("Subject:", ignoreCase = true)
            if (passed) { if (words.isEmpty()) continue else break }
            val anotherBegins = HEADER.containsMatchIn(plain) || ADDRESS.containsMatchIn(plain) || plain.startsWith("[Quoted text") ||
                REPLY_LINE.containsMatchIn(plain) || firstDate(plain)?.let { !saysMoreThanADate(plain, it.second) } == true
            if (anotherBegins) break
            words.append(if (words.isEmpty()) "" else " ").append(plain)
            if (words.length >= FOLLOWING_CHARS) break
        }
        return if (words.isEmpty()) "" else "The text that follows reads: \"${cutAtWord(words.toString(), FOLLOWING_CHARS)}\""
    }

    /** Never ends in the middle of a word; a shortened text says so with an ellipsis. */
    fun cutAtWord(text: String, max: Int): String {
        if (text.length <= max) return text
        val cut = text.take(max)
        return cut.substring(0, cut.lastIndexOf(' ').takeIf { it > max / 2 } ?: max).trimEnd(' ', ',', ';', '(', '—', '-') + "…"
    }
}
