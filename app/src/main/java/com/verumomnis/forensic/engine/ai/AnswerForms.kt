package com.verumomnis.forensic.engine.ai

import com.verumomnis.forensic.engine.llm.AnswerForm
import com.verumomnis.forensic.engine.rx

/**
 * The form the on-device AI fills in. The app writes the fixed parts of the answer, and where a
 * quotation belongs only the next words of a sentence that stands on the sealed page are open to the
 * AI, so it cannot misquote. It decides which passages are material and gives each a short label. It is
 * not asked what a passage means: in tests it turned the buyer who pays into the seller who pays, and
 * the document's own words need no retelling.
 * Every gate of [ConstitutionalExtractionEngine] still applies to what comes back.
 */
internal class AnswerForms(private val form: AnswerForm) {
    private val written = StringBuilder()

    /** The whole answer as the model saw it, for its fingerprint. */
    val transcript: String get() = written.toString()

    private fun add(text: String) {
        form.add(text)
        written.append(text)
    }

    private fun write(maxTokens: Int): String {
        val raw = form.write(maxTokens)
        written.append(raw)
        return plain(raw)
    }

    private fun choose(options: List<String>): Int = form.choose(options).also { written.append(options[it]) }

    /** Has the AI quote one of [left]. */
    private fun quote(left: MutableList<String>): String = left.removeAt(choose(left.map { spaced(it) + "\"" }))

    /** What is material on one page. */
    fun findings(request: ExtractionRequest): List<RawCandidate> {
        val sentences = sentencesOf(request.window.text).toMutableList()
        val found = mutableListOf<RawCandidate>()
        add("{\"candidates\":[")
        while (sentences.isNotEmpty()) {
            val first = found.isEmpty()
            val more = (if (first) "" else ",") + "{\"title\":\""
            if (found.size == MOST_FINDINGS) break
            // It may find nothing, but a page that has one material passage is asked for a second.
            if (found.size == 1) add(more) else if (choose(listOf(more, "]}")) == 1) break
            val title = sentence(write(TITLE_TOKENS)).trimEnd('.')
            add("\",\"quote\":\"")
            val quote = quote(sentences)
            add(",\"who says it\":\"")
            val actor = stated(write(NAME_TOKENS), quote).ifEmpty { NOT_STATED }
            add("\",\"kind\":\"")
            val kind = KINDS[choose(KINDS.map { "$it\"}" })]
            found += RawCandidate(
                id = "P${request.window.page}-${request.window.startOffset}-${found.size + 1}", title = title.ifEmpty { spaced(quote).take(80) }, classification = "D",
                sideA = RawSide(actor, Anchor(request.document.id, request.window.page, quote)),
                contradiction = spaced(quote), track = request.document.track, entryType = kind
            )
        }
        return found
    }

    companion object {
        private const val MOST_FINDINGS = 3
        private const val NAME_TOKENS = 14
        private const val TITLE_TOKENS = 20
        private const val MOST_SENTENCE_CHARS = 420
        const val NOT_STATED = "Not stated in document"
        /** A message, a numbered clause, a bullet or a field of a letter is not the rest of the line above it. */
        private val STARTS_ANEW = Regex("""^\s*(?:\[?\d{1,4}[./:)-]|[•*–-]\s|[A-Z][A-Za-z ]{1,20}:\s)""")
        private val KINDS = listOf("FINDING", "BACKGROUND_CLAUSE")

        private val LETTER_HEAD = Regex("""^(?:From|To|Sent|Date|Subject|Cc|Bcc)\s*:|\bwrote:\s*$""", RegexOption.IGNORE_CASE)

        private fun isHeading(text: String): Boolean {
            val words = text.split(rx("\\s+")).filter { it.length > 3 && it.first().isLetter() }
            return text.last().isLetterOrDigit() && words.count { it.first().isUpperCase() } >= words.size * 0.7
        }

        private fun spaced(text: String) = text.replace(rx("\\s+"), " ").trim()

        private fun plain(raw: String) = spaced(raw.replace("\\\"", "\"").replace("\\n", " ").replace("\\\\", "\\"))

        /** What was cut off by the limit ends at its last whole sentence if it has one. */
        private fun sentence(text: String): String {
            val end = text.lastIndexOf(". ")
            return if (text.endsWith("…") && end > 0) text.substring(0, end + 1) else text
        }

        /** A name counts only if it stands in the quotation; nothing is filled in by guess. */
        private fun stated(value: String, source: String): String {
            val wanted = spaced(value).trim(' ', '.', ',', ';')
            return wanted.takeIf { it.length >= 2 && spaced(source).contains(it, ignoreCase = true) }.orEmpty()
        }

        /**
         * The passages of a page that can be quoted, each exactly as it stands there and only where it
         * stands there once. A line that fills the width of the page runs on into the next. A heading
         * or the sender line of a letter is not a passage.
         */
        fun sentencesOf(text: String): List<String> {
            val lines = mutableListOf<IntRange>()
            var from = 0
            while (from <= text.length) {
                val end = text.indexOf('\n', from).let { if (it < 0) text.length else it }
                lines += from until end
                from = end + 1
            }
            val width = lines.maxOf { it.count() }
            val out = mutableListOf<String>()
            var index = 0
            while (index < lines.size) {
                val start = lines[index].first
                while (index + 1 < lines.size && text.substring(lines[index + 1]).isNotBlank() &&
                    !rx("""[.!?]["”)]?\s*$""").containsMatchIn(text.substring(lines[index])) &&
                    !STARTS_ANEW.containsMatchIn(text.substring(lines[index + 1])) &&
                    lines[index].last - start < MOST_SENTENCE_CHARS * 3 &&
                    (lines[index].count() >= width * 0.6 || text.substring(lines[index + 1]).trim().first().isLowerCase())) index++
                val block = text.substring(start, lines[index].last + 1)
                var at = 0
                // A full stop after a short word is usually an abbreviation ("No.", "Mr."), not an end.
                (rx("""[!?]\s+|[^\s.]{4,}\.\s+""").findAll(block).map { it.range.last + 1 } + block.length).forEach { end ->
                    var piece = block.substring(at, end).trim()
                    at = end
                    while (piece.length > MOST_SENTENCE_CHARS) {
                        val cut = piece.lastIndexOfAny(charArrayOf(' ', '\n'), MOST_SENTENCE_CHARS).takeIf { it > 0 } ?: MOST_SENTENCE_CHARS
                        out += piece.substring(0, cut).trim()
                        piece = piece.substring(cut).trim()
                    }
                    out += piece
                }
                index++
            }
            return out.filter { it.count(Char::isLetter) >= 8 && it.split(rx("\\s+")).size >= 4 && it.any(Char::isLowerCase) &&
                !LETTER_HEAD.containsMatchIn(it) && !isHeading(it) && text.indexOf(it) == text.lastIndexOf(it) }.distinct()
        }
    }
}
