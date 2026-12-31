package com.verumomnis.forensic.engine.ai

/**
 * Chooses the legal track from the record itself; the person sealing is not asked.
 *
 * It counts the pages that carry the words of a criminal case and the pages that carry the
 * words of a civil case. The record is read on the criminal track only when more pages speak
 * of a criminal case. A record that speaks of neither, such as a contract, is civil. The
 * choice says how the record is read, and nothing about any person in it.
 */
object LegalTrackChooser {
    private val criminal = Regex(
        """\bSAPS\b|\bCAS(?:\s+(?:No\.?|Number))?\s*:?\s*\d{1,4}/\d{1,2}/\d{4}|\bcharge sheet\b|\bthe accused\b|\bthe state v\b|""" +
            """\bcriminal (?:case|complaint|charges?|proceedings|matter|docket|court)\b|\bpublic prosecut(?:or|ions?)\b|""" +
            """\bprosecuting authority\b|\binvestigating officer\b|\bDPCI\b|\bindictment\b|\bcrown court\b|\bpolice (?:report|statement|docket)\b""",
        RegexOption.IGNORE_CASE
    )
    private val civil = Regex(
        """\bplaintiffs?\b|\brespondents?\b|\bapplicants?\b|\bdefendants?\b|\bnotice of motion\b|\bfounding affidavit\b|""" +
            """\bbreach of contract\b|\bdamages\b|\bcivil (?:case|claim|court|proceedings|matter|action)\b|\binterdict\b|\binjunction\b|""" +
            """\bliquidat(?:ion|or)\b|\bletter of demand\b""",
        RegexOption.IGNORE_CASE
    )

    /** [note] is a sentence for the report when the record holds both kinds, otherwise null. */
    data class Choice(val track: String, val note: String?)

    fun choose(pages: List<Pair<Int, String>>): Choice {
        val criminalPages = pages.filter { criminal.containsMatchIn(it.second) }.map { it.first }
        val civilPages = pages.filter { civil.containsMatchIn(it.second) }.map { it.first }
        val isCriminal = criminalPages.size > civilPages.size
        val other = (if (isCriminal) civilPages else criminalPages).distinct()
        val note = if (other.isEmpty()) null else {
            val (chosen, left) = if (isCriminal) "criminal" to "civil" else "civil" to "criminal"
            "The AI read this record on the $chosen track, chosen from its contents. The record also speaks of a " +
                "$left case (PDF pages ${ConstitutionalExtractionEngine.pageRanges(other)}). The two tracks are kept apart, so the " +
                "AI's findings in this report are $chosen-track findings only."
        }
        return Choice(if (isCriminal) LegalTrack.CRIMINAL else LegalTrack.CIVIL, note)
    }
}
