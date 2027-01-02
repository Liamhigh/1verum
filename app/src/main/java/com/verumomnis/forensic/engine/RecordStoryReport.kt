package com.verumomnis.forensic.engine

import com.verumomnis.forensic.engine.RecordStory.Part
import com.verumomnis.forensic.engine.ai.Candidate

/**
 * Prints [RecordStory] in the report: each document of the bundle in its own words, then what each of
 * the nine brains returned, including where it returned nothing. Quotations are never reworded.
 */
internal object RecordStoryReport {
    private const val MOST_MESSAGES = 80
    private const val MOST_SUMS = 60
    private const val MOST_SIGNINGS = 6
    private const val MOST_TONE = 12

    fun blocks(parts: List<Part>, input: V527ReportInput): List<V527Block> =
        story(parts, input.signing?.places.orEmpty().map { it.page }.toSet()) + brains(parts, input)

    /** The passages the AI picked out on the pages it read, in the words of the page. */
    fun readings(entries: List<Candidate>, label: (String) -> String): List<V527Block> = listOf(
        V527Block.Heading("02C", "Passages the AI Picked Out"),
        V527Block.Paragraph(
            "On the pages it read, the AI picked out these passages as the most material. The few words before each quotation are the AI's label [I]. " +
                "The quotation is the document's own and was confirmed on its page, character for character."
        ),
        V527Block.Bullets(entries.sortedWith(compareBy({ it.sideA.documentId }, { it.sideA.page }, { it.sideA.startOffset })).map { entry ->
            "PDF page: ${entry.sideA.page} — ${label(entry.title)}: \"${entry.sideA.sourceText.replace(rx("\\s+"), " ").trim()}\""
        }, verbatim = true)
    )

    private fun span(part: Part) =
        if (part.firstPage == part.lastPage) "PDF page: ${part.firstPage}" else "PDF page: ${part.firstPage} to PDF page: ${part.lastPage}"

    private fun quoted(passage: RecordStory.Passage) = "\"${passage.text}\" (PDF page: ${passage.page})"

    private fun story(parts: List<Part>, lookedAt: Set<Int>): List<V527Block> = buildList {
        add(V527Block.Heading("02A", "The Story of the Sealed Record, Document by Document"))
        add(V527Block.Paragraph(
            "The sealed bundle is the record. It holds ${parts.size} document(s), given here in the order they are bound. Words in quotation marks are the document's own, each with its page. " +
                "Where a passage is long or a document has many, the ones that carry its sums, dates, periods and duties are given. What a document says is stated as what it says; its truth is for the court. " +
                "A document bound more than once is given at its first copy: lay the copies side by side for any difference."
        ))
        parts.forEachIndexed { index, part ->
            val kind = if (part.mail) "Messages" else "Document"
            add(V527Block.Paragraph("$kind ${index + 1} — ${span(part)}"))
            val lines = mutableListOf<String>()
            val earlier = part.sameWordsAs
            val heading = part.title.ifEmpty { part.opening }
            if (earlier != null) {
                lines += "\"$heading\" — another copy: most of its words also stand in document ${parts.indexOf(earlier) + 1} (${span(earlier)})"
                lines += part.passages.map { "Not read in that copy, which may be a difference in the document or in the reading: ${quoted(it)}" }
                if (part.moreChanges > 0) lines += "${part.moreChanges} further passage(s) of this copy were not read in the other one. Lay the two side by side."
            } else {
                if (part.title.isNotEmpty()) lines += (if (part.mail) "Subject: " else "Headed: ") + "\"${part.title}\""
                if (part.parties.isNotEmpty()) lines += "Between: " + part.parties.joinToString("; ") { "\"${it.text}\"" } + " (PDF page: ${part.parties.first().page})"
                if (part.opening.isNotEmpty()) lines += "Opens: \"${part.opening}\" (PDF page: ${part.firstPage})"
                lines += part.passages.map(::quoted)
            }
            lines += part.signing.take(MOST_SIGNINGS).map { line ->
                val hand = if (line.page in lookedAt) "What the picture of the page shows there is in section 02D" else "Handwriting is not read by the engine: look at the page"
                "Signing: " + quoted(line) + when {
                    RecordStory.isBlank(line) ->
                        ". Nothing typed was read beside it. $hand"
                    RecordStory.hasNoDay(line) -> ". No day was read in it. $hand"
                    else -> ""
                }
            }
            if (part.signing.size > MOST_SIGNINGS) lines += "\"${part.signing[MOST_SIGNINGS].text}\" and ${part.signing.size - MOST_SIGNINGS - 1} further signing line(s) stand on " +
                V527ReportComposer.pageList(part.signing.drop(MOST_SIGNINGS).map { it.page })
            if (lines.isNotEmpty()) add(V527Block.Bullets(lines, verbatim = true))
        }
    }

    private fun brains(parts: List<Part>, input: V527ReportInput): List<V527Block> = buildList {
        val findings = input.legacyFindings
        fun brain(title: String, returned: String, quotes: List<String> = emptyList()) {
            add(V527Block.Paragraph("$title — $returned"))
            if (quotes.isNotEmpty()) add(V527Block.Bullets(quotes, verbatim = true))
        }
        add(V527Block.Heading("02B", "The Nine-Brain Reading"))
        add(V527Block.Paragraph("What each brain looked for in the record and what it returned. A brain that found nothing says so. That is what the check returned on the text that was read; it is not a statement that the record holds nothing."))

        val pairs = findings?.contradictions.orEmpty().size
        brain("B1 Contradictions", if (pairs == 0) "no two passages that the engine's own rules set against each other were found. Passages an AI picked out, if one ran, are in section 02C."
            else "$pairs pair(s) of passages that do not sit together. Each is given in section 04 with both quotations.")

        val undated = parts.flatMap { it.signing }.filter(RecordStory::hasNoDay).map { it.page }
        val copies = parts.count { it.sameWordsAs != null }
        brain("B2 Documents", "${parts.size} document(s) in ${input.totalPages} page(s)" +
            (if (copies > 0) "; $copies of them repeat(s) an earlier one" else "") +
            (if (undated.isNotEmpty()) "; signing lines in which no day was read stand on ${V527ReportComposer.pageList(undated)}" else "") +
            ". What the examination of the pages and the file showed is in sections 02 and 05.")

        val messages = RecordStory.messages(input.pageTexts)
        brain("B3 Communications", if (messages.isEmpty()) "no message with a sender and a date was read in this record."
            else "${messages.size} message(s), in the order they stand in the record." + (if (messages.size > MOST_MESSAGES) " The first $MOST_MESSAGES are given." else ""),
            messages.take(MOST_MESSAGES).map { m ->
                listOfNotNull("From: \"${m.from}\"", m.to.ifBlank { null }?.let { "To: \"$it\"" }, m.sent.ifBlank { null }?.let { "Sent: \"$it\"" },
                    m.subject.ifBlank { null }?.let { "Subject: \"$it\"" }, m.opens.ifBlank { null }?.let { "Opens: \"$it\"" }).joinToString("; ") + " (PDF page: ${m.page})"
            })

        val tone = findings?.behavioral?.let { it.gaslighting + it.stress + it.manipulation }.orEmpty().filter { it.context.isNotBlank() }
            .distinctBy { it.context.lowercase().filter(Char::isLetterOrDigit) }
        brain("B4 Language and pressure", if (tone.isEmpty()) "no passage was marked for its tone."
            else "${tone.size} passage(s) whose wording expresses feeling, pressure or urgency. What the writer meant is not concluded." + (if (tone.size > MOST_TONE) " The first $MOST_TONE are given." else ""),
            tone.take(MOST_TONE).map { "\"${DatedPassages.cutAtWord(it.context.replace(rx("\\s+"), " ").trim(), 300)}\" (PDF page: ${it.page})" })

        val dated = DatedPassages.from(input.pageTexts)
        brain("B5 Timeline", if (dated.isEmpty()) "no passage with a full date was read."
            else "${dated.size} dated passage(s), from ${day(dated.first().date)} to ${day(dated.last().date)}. They are given in date order in section 03.")

        val sums = RecordStory.sums(input.pageTexts)
        brain("B6 Money", if (sums.isEmpty()) "no sum of money was read in a sentence of this record."
            else "${sums.size} different sum(s) of money, each where it first stands. The engine does not add them up: whether they belong together is for the reader." + (if (sums.size > MOST_SUMS) " The first $MOST_SUMS are given." else ""),
            sums.take(MOST_SUMS).map { "${it.amount.replace("%", "")} — ${quoted(it.passage)}" })

        val laws = RecordStory.laws(input.pageTexts)
        brain("B7 Law", if (laws.isEmpty()) "the record names no Act with its number. Provisions for screening are in section 07."
            else "${laws.size} law(s) that the record itself names, as it names them. Whether each is current and applies has not been checked here. Provisions for screening are in section 07.",
            laws.map { "\"${it.name}\" (${V527ReportComposer.pageList(it.pages)})" })

        val heard = findings?.audio?.filesAnalyzed ?: 0
        val seen = findings?.mediaExhibits.orEmpty().size
        // The engine keeps no audio findings where a recording gave it nothing; its verdict still says that one was there.
        val silent = heard == 0 && findings?.brainVerdicts?.get("B8-Audio")?.startsWith("N/A") == false
        brain("B8 Recordings", if (heard + seen == 0 && !silent) "no recording was examined for this report."
            else listOfNotNull("$heard sound recording(s) were examined".takeIf { heard > 0 },
                "sound was examined; no words were read from it and no sign of tampering was returned".takeIf { silent }, "$seen picture or video exhibit(s) came with this record".takeIf { seen > 0 }).joinToString("; ") + ".")
        val warned = findings?.guardian?.violations.orEmpty().size
        val stopped = findings?.guardian?.hardStopRequired == true
        brain("B9 Check on the others", if (warned == 0 && !stopped) "raised no warning about this run. It makes no finding of its own."
            else "raised $warned warning(s) about this run" + (if (stopped) ", with a stop" else "") + ". It makes no finding of its own.")
    }

    private fun day(date: java.time.LocalDate) = date.format(java.time.format.DateTimeFormatter.ofPattern("d MMMM uuuu", java.util.Locale.ENGLISH))
}
