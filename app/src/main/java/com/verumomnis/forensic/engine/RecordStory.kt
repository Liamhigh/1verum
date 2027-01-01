package com.verumomnis.forensic.engine

/**
 * The story of a sealed bundle, told by its own documents: which documents it holds, in the order
 * they are bound, who each one is between, what it says and how it is signed. Everything printed in
 * quotation marks is the document's own text with its page. Nothing is weighed or concluded here.
 */
object RecordStory {
    data class Passage(val page: Int, val text: String)

    data class Part(
        val firstPage: Int,
        val lastPage: Int,
        /** The document's own heading; empty where it has none. */
        val title: String,
        /** The words a part without a heading opens with. */
        val opening: String,
        val parties: List<Passage>,
        val passages: List<Passage>,
        val signing: List<Passage>,
        /** Printed mail: one message or a thread of them. */
        val mail: Boolean,
        /** An earlier part with the same heading and nearly the same words. */
        val sameWordsAs: Part? = null,
        /** In a second copy [passages] holds only what the first does not; this many more were found. */
        val moreChanges: Int = 0
    )

    data class Message(val page: Int, val from: String, val to: String, val sent: String, val subject: String, val opens: String)
    data class Sum(val amount: String, val passage: Passage)
    data class NamedLaw(val name: String, val pages: List<Int>)

    private const val MOST_PASSAGES = 260
    private const val PASSAGE_CHARS = 360
    private const val ALL_PASSAGES = 10_000
    private const val MOST_CHANGES = 12

    /** What kind of document a heading names. It only finds where a document begins; it decides nothing about it. */
    private val DOCUMENT_NOUN = Regex(
        """\b(?:agreement|memorandum|lease|deed|affidavit|complaint|notice|invoice|contract|certificate|order|judgment|judgement|summons|minutes|resolution|declaration|power of attorney|receipt|quotation|statement|report|letter|policy|undertaking|settlement|application|particulars of claim|heads of argument)\b""",
        RegexOption.IGNORE_CASE
    )
    private val COURT_HEADING = Regex("""^IN THE\b.*\b(?:COURT|COMMISSION|TRIBUNAL)\b""", RegexOption.IGNORE_CASE)
    private val CLAUSE_START = Regex("""^(?:\(?\d+(?:[.,]\d+)*[.)]?\s|\(?[a-z][.)]\s|section\b|part\b|annexure\b|schedule\b|re\b|ref\b)""", RegexOption.IGNORE_CASE)
    private val MAIL_FROM = Regex("""^From\s*:\s*(\S.*)$""", RegexOption.IGNORE_CASE)
    /** Mail printed from a browser: the sender and the time stand on one line, with "To:" under it. */
    private val PRINTED_FROM = Regex("""^(\S[^<>]{1,70}<[^<>\s]+@[^<>\s]+>)\s+((?:\w{3,9},\s)?\d{1,2}\s\w{3,9}\s\d{4},?\s(?:at\s)?\d.*)$""")
    private val MESSAGE_COUNT = Regex("""^\d+ messages?$""")
    private val MAIL_FIELD = Regex("""^(To|Sent|Date|Subject|Cc|Bcc)\s*:\s*(.*)$""", RegexOption.IGNORE_CASE)
    private val SALUTATION = Regex("""^(?:Dear\b|To whom it may concern\b)""", RegexOption.IGNORE_CASE)
    private val SUBJECT_LINE = Regex("""^(?:RE|REF|SUBJECT)\b\s*[:.–-]\s*\S.*$""", RegexOption.IGNORE_CASE)
    private val FIRST_OF = Regex("""^(?:page\s*)?1\s*(?:of|/)\s*\d+$""", RegexOption.IGNORE_CASE)
    private val RECITAL = Regex("""^WHEREAS\b""")
    private val BETWEEN = Regex("""\bbetween\b\s*:?\s*-?\s*$""", RegexOption.IGNORE_CASE)
    private val SIGNING_LINE = Regex("""^(?:VERIFY SEAL\s+)?(?:.{0,40}\s)?(?:thus\s+done\s+and\s+)?signed\s+(?:at|on|and)\b.{0,80}\b(?:day|20\d{2})\b|^signed\s+at\b.{2,60}\bon\s+this\b|^on\s+this\b.{0,20}\bday\b|\bsworn\s+to\b.{0,20}\bsigned\s+before\b""", RegexOption.IGNORE_CASE)
    private val FAREWELL = Regex("""^(?:yours\s+(?:sincerely|faithfully|truly)|kind regards|regards)\b""", RegexOption.IGNORE_CASE)
    /** A day written in by hand is not in the words that were read. */
    private val NO_DAY = Regex("""\bon\s+this\b(?!\D{0,12}\d)|\bon\s+(?:this\s+)?the\s+day\s+of\b|\bon\s+this\b\D{0,12}\bday\b""", RegexOption.IGNORE_CASE)
    internal val MONEY = Regex("""(?:\b(?:R|ZAR|USD|AED|EUR|GBP)\s?|[$€£]\s?)\d{1,3}(?:[ ,]\d{3})+(?:[.,]\d{2})?\b|(?:\b(?:R|ZAR|USD|AED|EUR|GBP)\s?|[$€£]\s?)(?:\d+(?:[.,]\d{1,2})?\s?(?:million|billion|m|bn)|\d{3,}(?:[.,]\d{1,2})?)\b""", RegexOption.IGNORE_CASE)
    private val TERM = Regex("""\b(?:\d+|one|two|three|five|ten|fifteen)\s*(?:\([^)]{1,16}\)\s*)?(?:year|month)s?\b""", RegexOption.IGNORE_CASE)
    private val DUTY = Regex("""\bshall\s+(?:not\b|be\s+(?:entitled|obliged|liable)\b)|\bno\s+(?:right|claim)\b|\bhereby\s+(?:confirm|agree|give|notify)\b|\bterminat""", RegexOption.IGNORE_CASE)
    private val ACT = Regex("""\b((?:[A-Z][\p{L}'’&-]*,?\s+(?:(?:and|of|the|for|on|in|to)\s+)*){1,8}Act)\b(?:\s*,)?(?:\s+\(?(?:No\.?\s*)?(\d{1,3}\s+of\s+\d{4})\)?)?""")
    private val LAW = Regex("""\bFederal\s+(?:Decree[- ]?)?Law\s*(?:No\.?\s*)?\(?\d+\)?\s*(?:of|/)\s*\d{4}""", RegexOption.IGNORE_CASE)

    /** The lines of each page that are the page's own: no stamp, no repeated header, no crumbs of a watermark. */
    internal fun ownLines(pageTexts: Map<Int, String>): Map<Int, List<String>> {
        val lines = pageTexts.toSortedMap().mapValues { (_, text) -> text.lines().map { it.replace(rx("[\\s\\u00a0\\u200b]+"), " ").trim() } }
        val running = lines.values.flatMap { page -> page.filter { it.isNotEmpty() }.map(::shape).distinct() }
            .groupingBy { it }.eachCount().filterValues { it >= maxOf(6, pageTexts.size / 5) }.keys
        return lines.mapValues { (_, page) ->
            page.map { if (it.count(Char::isLetterOrDigit) < 3 || shape(it) in running || EvidenceTextQuality.isSealArtifact(it)) "" else it }
        }
    }

    private fun shape(line: String) = line.lowercase().replace(rx("\\d+"), "#")
    private fun plain(line: String) = line.lowercase().filter { it.isLetterOrDigit() }

    /** How a page opens a document. [key] is the same for every page that repeats the same heading. */
    private class Start(val page: Int, val title: String, val mail: Boolean) {
        val key = plain(title.replace(rx("""(?i)^(?:(?:subject|re|fw|fwd)\s*:\s*)+"""), ""))
    }

    fun parts(pageTexts: Map<Int, String>): List<Part> {
        val pages = ownLines(pageTexts).filterValues { page -> page.any { it.isNotEmpty() } }
        if (pages.isEmpty()) return emptyList()
        val starts = mutableListOf<Start>()
        val linesAtTop = mutableSetOf<String>()
        var signed = false
        var closed = false
        pages.forEach { (page, lines) ->
            val own = lines.filter { it.isNotEmpty() }
            val opens = opening(page, own)
            val current = starts.lastOrNull()
            val begins = when {
                current == null -> true
                opens != null && opens.mail -> !current.mail || opens.key.isNotEmpty() && opens.key != current.key
                // A cover sheet is followed by the same heading on the page after it.
                // After a signed or closed last page the same heading is a second document under that name.
                opens != null -> (signed || closed) && !current.mail && opens.key.isNotEmpty() || opens.key !in linesAtTop &&
                    !(current.page == page - 1 && current.key.isNotEmpty() && (current.key in opens.key || opens.key in current.key))
                // After a signed last page a page that does not carry on with a clause or a sentence is another
                // document, unless it is one more page of signatures.
                else -> (signed || closed && !current.mail) && own.take(12).none(SIGNING_LINE::containsMatchIn) && own.first().first().isLetter() && !own.first().first().isLowerCase() &&
                    (own.take(2).any(RECITAL::containsMatchIn) || own.take(3).none(CLAUSE_START::containsMatchIn))
            }
            if (begins) {
                starts += opens ?: Start(page, "", false)
                linesAtTop.clear()
            }
            own.take(12).forEach { linesAtTop += plain(it) }
            opens?.let { linesAtTop += it.key }
            signed = own.any(SIGNING_LINE::containsMatchIn)
            closed = own.any(FAREWELL::containsMatchIn)
        }
        val parts = mutableListOf<Part>()
        val wordsOf = mutableMapOf<Part, Set<String>>()
        val most = (MOST_PASSAGES / starts.size).coerceIn(2, 8)
        starts.forEachIndexed { index, start ->
            val last = starts.getOrNull(index + 1)?.let { next -> pages.keys.last { it < next.page } } ?: pages.keys.last()
            val inside = pages.filterKeys { it in start.page..last }
            val part = describe(start, last, inside, if (start.mail) minOf(most, 4) else most)
            val words = words(inside)
            val copied = parts.firstOrNull { earlier ->
                earlier.sameWordsAs == null && plain(earlier.title) == plain(part.title) && (part.title.isNotEmpty() || earlier.opening == part.opening) &&
                    alike(wordsOf.getValue(earlier), words)
            }
            // A second copy is where a changed sum or date would be: what does not stand in the first is given.
            parts += if (copied == null) part else plain(pages.filterKeys { it in copied.firstPage..copied.lastPage }.values.flatten().joinToString(" ")).let { first ->
                val changed = describe(start, last, inside, ALL_PASSAGES).passages.filterNot { plain(it.text.removeSuffix("…")) in first }
                part.copy(sameWordsAs = copied, passages = changed.take(MOST_CHANGES), moreChanges = (changed.size - MOST_CHANGES).coerceAtLeast(0))
            }
            wordsOf[parts.last()] = words
        }
        return parts
    }

    /** The heading a document opens with, or null where nothing on the page shows that one begins. */
    private fun opening(page: Int, own: List<String>): Start? {
        fun document(title: String) = Start(page, title, false)
        val head = own.take(14)
        head.take(6).firstOrNull(COURT_HEADING::containsMatchIn)?.let { court ->
            val kind = own.take(25).firstOrNull { it != court && isHeading(it) }
            return document(if (kind == null) court else "$court — $kind")
        }
        val from = head.take(7).indexOfFirst { MAIL_FROM.containsMatchIn(it) || PRINTED_FROM.containsMatchIn(it) }
        if (from >= 0 && (head.drop(from + 1).take(5).any(MAIL_FIELD::containsMatchIn) || head.any { '@' in it })) {
            val count = head.take(from).indexOfFirst(MESSAGE_COUNT::matches)
            val subject = if (count > 0) head[count - 1] else
                own.take(20).firstNotNullOfOrNull { line -> MAIL_FIELD.find(line)?.takeIf { it.groupValues[1].equals("subject", true) } }?.groupValues?.get(2)
                    // A mail program that prints no "Subject:" puts the subject above the sender.
                    ?: head.take(from).joinToString(" ").takeIf { from in 1..3 && it.first().isUpperCase() && it.length <= 120 }
            return Start(page, subject.orEmpty().trim(), true)
        }
        head.take(8).indexOfFirst(::isHeading).takeIf { it >= 0 }?.let { at ->
            // What the heading is about may stand in brackets under it.
            val next = head.getOrNull(at + 1).orEmpty()
            return document(if (next.startsWith("(") && next.endsWith(")")) "${head[at]} $next" else head[at])
        }
        val letterhead = own.take(12).any { '@' in it || rx("""(?i)\btel\b|\bp\.?\s?o\.?\s?box\b""").containsMatchIn(it) }
        if (letterhead && own.take(30).any { SALUTATION.containsMatchIn(it) || SUBJECT_LINE.containsMatchIn(it) }) {
            val about = own.take(30).firstOrNull(SUBJECT_LINE::containsMatchIn).orEmpty()
            return if (about.startsWith("subject", ignoreCase = true)) Start(page, about.substring(7).trimStart(' ', ':'), true) else document(about)
        }
        if ((own.take(3) + own.takeLast(3)).any(FIRST_OF::matches)) return document(own.firstOrNull { it.count(Char::isLetter) >= 8 }.orEmpty())
        return null
    }

    private fun isHeading(line: String): Boolean {
        val letters = line.filter(Char::isLetter)
        if (letters.length < 5 || !DOCUMENT_NOUN.containsMatchIn(line) || CLAUSE_START.containsMatchIn(line)) return false
        if (line.last() in ".,;:" || line.split(' ').size !in 2..10 && !line.equals("affidavit", true) && !line.equals("complaint", true)) return false
        // "THE EFFECT OF CANCELLATION OF THE LEASE" heads a chapter; "NOTICE OF CANCELLATION" heads a document.
        val before = line.substring(0, DOCUMENT_NOUN.find(line)!!.range.first).lowercase()
        if (rx("""^(?:the|this)\b|\b(?:of|to|in|on|for|under)\b""").containsMatchIn(before)) return false
        return letters.count(Char::isUpperCase) >= letters.length * 0.8
    }

    private fun describe(start: Start, last: Int, pages: Map<Int, List<String>>, most: Int): Part {
        val first = pages.values.first().filter { it.isNotEmpty() }
        val candidates = mutableListOf<Triple<Int, Int, String>>()
        val signing = mutableListOf<Passage>()
        pages.forEach { (page, lines) ->
            // "Date:" alone is a place to fill in only where a signature is asked for.
            val blanks = lines.filter(BLANK_LINE::containsMatchIn)
            if (blanks.any { it.startsWith("sign", ignoreCase = true) }) signing += Passage(page, blanks.distinct().joinToString(" / "))
            DatedPassages.sentences(lines).forEach { (_, sentence) ->
                val text = sentence.replace(rx("\\s+"), " ").trim().trimStart('•', '·', '>', '*', '-', '–', ' ')
                if (SIGNING_LINE.containsMatchIn(text) && text.length < 200) {
                    signing += Passage(page, text)
                    return@forEach
                }
                if (text.length !in 40..1200 || text.count(Char::isLetter) < text.length * 0.6 || MAIL_FIELD.containsMatchIn(text)) return@forEach
                // Who wrote and when is given with the messages; a heading is given as the heading.
                if ('@' in text && (text.endsWith("wrote:") || PRINTED_FROM.containsMatchIn(text)) || text.length < start.title.length + 80 && start.key.isNotEmpty() && start.key in plain(text)) return@forEach
                val weight = (if (MONEY.containsMatchIn(text)) 4 else 0) + (if (DatedPassages.datesIn(text).isNotEmpty()) 3 else 0) +
                    (if (DUTY.containsMatchIn(text)) 2 else 0) + (if (TERM.containsMatchIn(text)) 1 else 0) + (if (page == start.page) 1 else 0) -
                    // The letters of a watermark read into the words: a cleaner passage says the same better.
                    (if (rx("""\p{Ll}\p{Lu}{2,}""").containsMatchIn(text)) 2 else 0)
                if (weight >= 2) candidates += Triple(weight, page, text)
            }
        }
        val ranked = candidates.withIndex().distinctBy { plain(it.value.third) }
            .sortedWith(compareByDescending<IndexedValue<Triple<Int, Int, String>>> { it.value.first }.thenBy { it.index })
        // How a document ends is as much part of what it says as how it begins.
        val ending = ranked.firstOrNull { it.value.second == last && last > start.page }
        val chosen = (listOfNotNull(ending) + ranked).distinct().take(most).sortedBy { it.index }
            .map { Passage(it.value.second, DatedPassages.cutAtWord(it.value.third, PASSAGE_CHARS)) }
        val opening = if (start.title.isNotEmpty() && chosen.isNotEmpty()) "" else
            DatedPassages.cutAtWord(first.filter { it.count(Char::isLetter) >= 4 && plain(it) != plain(start.title) }.take(4).joinToString(" "), 220)
        return Part(start.page, last, DatedPassages.cutAtWord(start.title, 200), opening, parties(pages), chosen, signing.distinctBy { plain(it.text) }, start.mail)
    }

    /** The names that stand under "between", as printed. */
    private fun parties(pages: Map<Int, List<String>>): List<Passage> {
        val (page, lines) = pages.entries.first().let { it.key to it.value.filter { line -> line.isNotEmpty() } }
        val at = lines.take(14).indexOfFirst { BETWEEN.containsMatchIn(it) }
        if (at < 0) return emptyList()
        return lines.drop(at + 1).take(24).filter { line ->
            val letters = line.filter(Char::isLetter)
            letters.length >= 8 && !line.startsWith("(") && letters.count(Char::isUpperCase) >= letters.length * 0.7 &&
                !rx("""(?i)registration|^vat\b|^whereas|represented|^and$""").containsMatchIn(line) && !isHeading(line)
        }.take(4).map { Passage(page, it) }
    }

    private fun words(pages: Map<Int, List<String>>) =
        pages.values.flatten().flatMap { it.lowercase().split(rx("[^\\p{L}\\p{N}]+")) }.filter { it.length > 3 }.toSet()

    /** Measured against the longer one, so a short document is no copy of a long one that holds its words. */
    private fun alike(one: Set<String>, two: Set<String>): Boolean =
        minOf(one.size, two.size) > 40 && one.count { it in two } >= maxOf(one.size, two.size) * 0.7

    /** Every message whose header stands in the record, as it is printed there. */
    fun messages(pageTexts: Map<Int, String>): List<Message> {
        val found = linkedMapOf<String, Message>()
        ownLines(pageTexts).forEach { (page, lines) ->
            val own = lines.filter { it.isNotEmpty() }
            own.forEachIndexed { index, line ->
                val printed = PRINTED_FROM.find(line)
                val from = (printed ?: MAIL_FROM.find(line))?.groupValues?.get(1) ?: return@forEachIndexed
                val fields = mutableMapOf<String, String>()
                printed?.let { fields["sent"] = it.groupValues[2] }
                var end = index
                for (i in index + 1..minOf(index + 14, own.lastIndex)) {
                    if (MAIL_FROM.containsMatchIn(own[i]) || PRINTED_FROM.containsMatchIn(own[i])) break
                    val field = MAIL_FIELD.find(own[i])
                    if (field != null) { fields.putIfAbsent(field.groupValues[1].lowercase(), field.groupValues[2].trim()); end = i }
                }
                if (fields.keys.none { it == "to" || it == "sent" || it == "date" }) return@forEachIndexed
                val above = (1..3).firstOrNull { MESSAGE_COUNT.matches(own.getOrNull(index - it).orEmpty()) }?.let { own.getOrNull(index - it - 1) }.orEmpty()
                val opens = own.drop(end + 1).filterNot { '@' in it || SALUTATION.containsMatchIn(it) }.take(3).joinToString(" ")
                val message = Message(
                    page, from.trim(), fields["to"].orEmpty(), (fields["sent"] ?: fields["date"]).orEmpty(),
                    fields["subject"]?.ifBlank { null } ?: above, DatedPassages.cutAtWord(opens, 180)
                )
                found.putIfAbsent(plain(message.from + message.sent + message.subject) + "|" + plain(opens).take(40), message)
            }
        }
        return found.values.toList()
    }

    /** Each sum of money the record names, with the sentence it first stands in. */
    fun sums(pageTexts: Map<Int, String>): List<Sum> {
        val found = linkedMapOf<String, Sum>()
        ownLines(pageTexts).forEach { (page, lines) ->
            DatedPassages.sentences(lines).forEach { (_, sentence) ->
                val text = sentence.replace(rx("\\s+"), " ").trim()
                if (text.count(Char::isLetter) < 30) return@forEach
                MONEY.findAll(text).forEach { m ->
                    val key = m.value.lowercase().filter { it.isLetterOrDigit() || it in "$€£" }.removeSuffix("00".takeIf { ".00" in m.value } ?: "")
                    if (key.count(Char::isDigit) >= 3 || "illion" in m.value) {
                        val near = text.substring(0, m.range.first).length
                        val from = if (near > 200) text.indexOf(' ', near - 160).coerceAtLeast(0) + 1 else 0
                        found.putIfAbsent(key, Sum(m.value.trim(), Passage(page, (if (from > 0) "…" else "") + DatedPassages.cutAtWord(text.substring(from), 300))))
                    }
                }
            }
        }
        return found.values.toList()
    }

    /** The laws the record itself names. The engine has not checked that they apply. */
    fun laws(pageTexts: Map<Int, String>): List<NamedLaw> {
        val pages = linkedMapOf<String, MutableList<Int>>()
        val names = mutableMapOf<String, String>()
        ownLines(pageTexts).forEach { (page, lines) ->
            val text = lines.filter { it.isNotEmpty() }.joinToString(" ")
            ACT.findAll(text).filter { it.groupValues[2].isNotEmpty() }.forEach { m ->
                // The same Act is found by its number, however much of its name stands before it.
                val number = m.groupValues[2].replace(rx("\\s+"), " ")
                val name = m.groupValues[1].replace(rx("\\s+"), " ").replace(rx("""^(?:The|Under|In|Of|And|See)\s+"""), "")
                if (names[number].let { it == null || name.length < it.length && name.split(' ').size >= 2 }) names[number] = name
                pages.getOrPut(number) { mutableListOf() } += page
            }
            LAW.findAll(text).forEach { m ->
                val name = m.value.replace(rx("\\s+"), " ")
                names.putIfAbsent(name, name)
                pages.getOrPut(name) { mutableListOf() } += page
            }
        }
        return pages.map { (key, on) -> NamedLaw(if (names.getValue(key) == key) key else "${names.getValue(key)} $key", on.distinct()) }
    }

    /** A place to sign or date with nothing typed beside it. */
    private val BLANK_LINE = Regex("""^(?:signature|signed|date)\s*(?::\s*[_.\s]*|[_.]{3,})$""", RegexOption.IGNORE_CASE)

    fun isBlank(signing: Passage): Boolean = signing.text.split(" / ").all(BLANK_LINE::matches)

    fun hasNoDay(signing: Passage): Boolean = NO_DAY.containsMatchIn(signing.text) && DatedPassages.datesIn(signing.text).isEmpty()
}
