package com.verumomnis.forensic.engine

/**
 * One passage says that something never existed; another speaks of the same thing as real. The rule
 * looks at the form of the denial, not at a list of subjects, so it holds for any matter. It raises
 * the pair for a person to weigh: it does not say which passage is right.
 */
object DeniedExistence {
    /** [line] is one-based, as in every other source anchor. */
    data class Passage(val doc: EvidenceDocument, val page: Int, val line: Int, val text: String)

    internal const val WORD = """[\p{L}][\p{L}'’-]*"""
    private const val THING = """((?:$WORD\s+){0,4}?$WORD)"""
    private val DENIALS = listOf(
        Regex("""\bno\s+$THING\s+(?:has\s+|have\s+|had\s+)?(?:ever\s+)?(?:existed|exists|exist)\b""", RegexOption.IGNORE_CASE),
        Regex("""\bno\s+$THING\s+(?:was|were|has\s+been|have\s+been|had\s+been)\s+(?:ever\s+)?(?:granted|agreed|signed|concluded|in\s+place|in\s+force)\b""", RegexOption.IGNORE_CASE),
        Regex("""\bthere\s+(?:is|was|were|are|has\s+been|have\s+been|had\s+been)\s+(?:never\s+(?:any\s+|an?\s+)?|no\s+)$THING\s+(?:agreement|contract|arrangement)\b""", RegexOption.IGNORE_CASE),
        Regex("""\bnever\s+(?:had|granted|gave|agreed\s+to|signed|entered\s+into)\s+(?:an?|any)\s+$THING\s+(?:agreement|contract|arrangement)\b""", RegexOption.IGNORE_CASE)
    )

    /** Words that do not say which thing is meant. */
    internal val GENERAL = setOf(
        "agreement", "agreements", "contract", "contracts", "arrangement", "arrangements", "such", "other", "formal", "written",
        "signed", "valid", "binding", "verbal", "evidence", "proof", "record", "reason", "doubt", "indication", "need", "point",
        "further", "issue", "problem", "question", "thing", "things", "kind", "type", "form", "between", "whatsoever", "single"
    )
    internal val NEGATION = Regex("""\b(?:no|not|never|none|without|nor|neither|cannot|\w+n['’]t)\b""", RegexOption.IGNORE_CASE)
    /** Reported, disputed, wished for or conditional: not a passage that treats the thing as real. */
    internal val NOT_STATED_AS_FACT = Regex(
        """\b(?:claim(?:s|ed|ing)?|alleg\w+|den(?:y|ies|ied|ying)|disput\w+|false|if|whether|would|could|should|might|may|propos\w+|suggest\w+|request\w*|want(?:s|ed)?|discuss\w*|negotiat\w+|absent|missing|lack(?:s|ed|ing)?)\b""",
        RegexOption.IGNORE_CASE
    )
    private val NOT_FOUND_THERE = Regex("""^\s+(?:in|on|at|within|among)\s+(?:any|the|this|that|these|those|our|your|my|his|her|their)\b""", RegexOption.IGNORE_CASE)
    private val REPORTED = Regex("""\b(?:claim(?:s|ed)?|alleg\w+|false|untrue|if|whether)\b""", RegexOption.IGNORE_CASE)
    /** "..., Dana claims": whoever the sentence reports comes after the words. */
    private val REPORTED_AFTER = Regex(""",\s*(?:(?i:he|she|they)|\p{Lu}[\p{L}'’-]+(?:\s+\p{Lu}[\p{L}'’-]+){0,2})\s+(?i:claims?|claimed|alleges?|alleged)\b""")
    private val LEANS_ON_PREVIOUS = Regex("""^(?:they|he|she|it|we|this|that|these|those)\b""", RegexOption.IGNORE_CASE)
    private val CALENDAR = setOf(
        "january", "february", "march", "april", "may", "june", "july", "august", "september", "october", "november", "december",
        "monday", "tuesday", "wednesday", "thursday", "friday", "saturday", "sunday"
    )
    internal val LETTERS = Regex("""[\p{L}]{3,}""")
    private val ADDRESS = Regex("""\S*(?:@|://|www\.)\S*""")
    private const val MAX_PER_DENIAL = 3

    internal class Located(val passage: Passage, val around: String)

    fun pairs(documents: List<EvidenceDocument>): List<Pair<Passage, Passage>> {
        val all = documents.flatMap(::passages)
        val denials = all.mapNotNull { found -> deniedThing(found.passage.text)?.let { found to it } }
        if (denials.isEmpty()) return emptyList()
        val names = properNames(documents)
        val out = mutableListOf<Pair<Passage, Passage>>()
        val seen = mutableListOf<Pair<Set<String>, Set<String>>>()
        // Only passages with a word that begins like the thing can speak of it.
        val byBeginning = HashMap<String, MutableList<Located>>()
        all.forEach { found ->
            LETTERS.findAll(found.passage.text.lowercase()).filter { it.value.length >= 5 }.map { it.value.take(5) }.distinct()
                .forEach { byBeginning.getOrPut(it) { mutableListOf() } += found }
        }
        for ((denial, thing) in denials) {
            // The same e-mail printed again further on is the same denial.
            if (!addIfNew(seen, denial.passage.text, names)) continue
            // The thing itself, written with a capital, is not a party.
            val named = namesIn(denial.around, names).filterNot { name -> thing.any { names(name, it) } }.toSet()
            val kept = mutableListOf<Pair<Set<String>, Set<String>>>()
            for (other in byBeginning[thing.first().take(5)].orEmpty()) {
                if (kept.size == MAX_PER_DENIAL) break
                if (other === denial || !treatsAsReal(other.passage.text, thing)) continue
                if (namesIn(other.around, names).none { it in named }) continue
                if (addIfNew(kept, other.passage.text, names)) out += denial.passage to other.passage
            }
        }
        return out
    }

    /** The words that name the thing said never to have existed, or null where nothing specific is denied. */
    internal fun deniedThing(text: String): List<String>? {
        if (text.trimEnd().endsWith("?")) return null
        val denial = DENIALS.firstNotNullOfOrNull { it.find(text) } ?: return null
        if (REPORTED_AFTER.containsMatchIn(text.substring(denial.range.last + 1))) return null
        // "No affidavit exists in any archive" says where a record was not found, not that it never was.
        if (NOT_FOUND_THERE.containsMatchIn(text.substring(denial.range.last + 1))) return null
        if (REPORTED.containsMatchIn(text.substring(0, denial.range.first))) return null
        return LETTERS.findAll(denial.groupValues[1].lowercase()).map { it.value }.filter { it.length >= 5 && it !in GENERAL }
            .toList().takeIf { it.isNotEmpty() }
    }

    internal fun treatsAsReal(text: String, thing: List<String>): Boolean {
        if (text.trimEnd().endsWith("?")) return false
        // Only the sentence that carries the words decides; the one before it is there for its names.
        val sentence = text.split(rx("""(?<=[.!?])\s+""")).lastOrNull { part -> thing.all { names(part, it) } } ?: return false
        return !NEGATION.containsMatchIn(sentence) && !NOT_STATED_AS_FACT.containsMatchIn(sentence) &&
            EvidenceTextQuality.isAssertedProposition(text)
    }

    /** "exclusive" and "exclusivity" name one thing, "exclusion" another: all but the last three letters must agree. */
    private fun names(sentence: String, word: String): Boolean {
        val stem = word.take(maxOf(5, word.length - 3))
        return LETTERS.findAll(sentence.lowercase()).any { it.value.startsWith(stem) }
    }

    internal fun passages(doc: EvidenceDocument): List<Located> {
        val pages = doc.extractionCoverage?.pages.orEmpty().mapNotNull { page -> page.extractedText?.let { page.page to it } }
            .ifEmpty { listOf(0 to doc.text) }
        return pages.flatMap { (page, text) ->
            val sentences = DatedPassages.sentences(text.lines().map { it.trim() })
            sentences.mapIndexed { index, (line, sentence) ->
                val previous = sentences.getOrNull(index - 1)
                // "They sell our goods" says who only together with the sentence it follows on from.
                val joined = previous != null && LEANS_ON_PREVIOUS.containsMatchIn(sentence) &&
                    previous.first + previous.second.count { it == '\n' } + 1 >= line
                val quote = if (joined) previous!!.second + " " + sentence else sentence
                val start = if (joined) previous!!.first else line
                Located(
                    Passage(doc, page, start + 1, quote.replace(rx("\\s+"), " ").trim()),
                    sentences.subList(maxOf(0, index - 1), minOf(sentences.size, index + 2)).joinToString("\n") { it.second }
                )
            }.filter { EvidenceTextQuality.isUsableClaim(it.passage.text) }
        }
    }

    /** A word is taken for a name where the record writes it with a capital more often than without. */
    internal fun properNames(documents: List<EvidenceDocument>): Set<String> {
        val balance = HashMap<String, Int>()
        // A stamp that prints a file's name on every page would outvote the way the record writes the name.
        fun words(text: String) = text.lineSequence().filterNot(EvidenceTextQuality::isSealArtifact).joinToString("\n").replace(ADDRESS, " ")
        documents.forEach { doc ->
            LETTERS.findAll(words(doc.text)).forEach { m ->
                // A heading in capitals says nothing about how the word is written elsewhere.
                if (!m.value.all(Char::isUpperCase)) balance.merge(m.value.lowercase(), if (m.value[0].isUpperCase()) 1 else -1, Int::plus)
            }
        }
        return balance.filter { it.value > 0 && it.key !in CALENDAR }.keys
    }

    internal fun namesIn(text: String, names: Set<String>): Set<String> =
        LETTERS.findAll(text.replace(ADDRESS, " ")).map { it.value }
            .filter { it[0].isUpperCase() }.map { it.lowercase() }.filter { it in names }.toSet()

    /** Nearly the same words are the same statement only where they name the same people. */
    private fun addIfNew(seen: MutableList<Pair<Set<String>, Set<String>>>, text: String, names: Set<String>): Boolean {
        val words = LETTERS.findAll(text.lowercase()).map { it.value }.toSet()
        val named = namesIn(text, names)
        if (seen.any { (other, who) -> who == named && other.intersect(words).size >= 0.8 * maxOf(other.size, words.size) }) return false
        seen += words to named
        return true
    }
}
