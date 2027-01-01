package com.verumomnis.forensic.engine

import com.verumomnis.forensic.engine.DeniedExistence.LETTERS
import com.verumomnis.forensic.engine.DeniedExistence.Located
import com.verumomnis.forensic.engine.DeniedExistence.Passage
import com.verumomnis.forensic.engine.DeniedExistence.WORD
import java.time.LocalDate

/**
 * One passage says that a document was signed by its parties; another says of the same document that
 * a signature is missing. The pair is raised for a person to weigh against the signature page and the
 * signed original: it does not say which passage is right.
 */
object SignatureConflict {
    private const val BEFORE = """((?:$WORD\s+){0,4}?$WORD)"""
    private const val PARTIES = """(?:the|both|all)\s+(?:the\s+)?parties(?:\s+hereto)?"""
    private val SIGNED = listOf(
        Regex("""((?:$WORD\s+){0,4}$WORD),?\s+(?:(?:which\s+)?(?:was|were|is|has\s+been|had\s+been)\s+)?(?:duly\s+|fully\s+)?signed\s+by\s+$PARTIES\b""", RegexOption.IGNORE_CASE),
        Regex("""\b$PARTIES\s+(?:have\s+|had\s+|both\s+)?(?:duly\s+)?signed\s+(?:the|an?|this|that)\s+$BEFORE(?=[,.;]|\s+(?:on|dated|in)\b|$)""", RegexOption.IGNORE_CASE)
    )
    /** A plain statement that somebody did not sign, and the word "unsigned" before a document's name. */
    private val NOT_SIGNED = listOf(
        Regex("""\bnever\s+(?:counter-?)?signed\s+(?:the|an?|this|that|his|her|their|its)\s+((?:$WORD\s+){0,4}$WORD)""", RegexOption.IGNORE_CASE),
        Regex("""((?:$WORD\s+){0,4}$WORD)\s+(?:(?:was|were|is|has\s+been|had\s+been)\s+(?:never|not)|remains?)\s+(?:counter-?signed|signed|unsigned)\b""", RegexOption.IGNORE_CASE)
    )
    private val UNSIGNED = Regex("""\b(?:unsigned|uncountersigned)\s+((?:$WORD\s+){0,4}$WORD)""", RegexOption.IGNORE_CASE)
    /** Terms of a contract say what must be signed, not what was. */
    private val TERM = Regex("""\b(?:shall|must|unless|until|when|once|upon|to\s+be|hereby)\b""", RegexOption.IGNORE_CASE)
    private val WORDS = Regex("""[\p{L}]+""")
    private const val MAX_PER_STATEMENT = 3

    private class Said(val located: Located, val thing: Set<String>, val dates: Set<LocalDate>, val plain: Boolean)

    fun pairs(documents: List<EvidenceDocument>): List<Pair<Passage, Passage>> {
        val all = documents.flatMap(DeniedExistence::passages)
        val signed = all.mapNotNull { said(it, signedThing(it.passage.text), true) }
        if (signed.isEmpty()) return emptyList()
        val missing = all.mapNotNull { found -> said(found, missingThing(found.passage.text), NOT_SIGNED.any { it.containsMatchIn(found.passage.text) }) }
        if (missing.isEmpty()) return emptyList()
        val names = DeniedExistence.properNames(documents)
        // Each dated passage is looked at once, however many statements there are.
        val dated = HashMap<LocalDate, MutableList<Pair<Located, Set<String>>>>()
        val wanted = signed.flatMap { it.dates }.toSet()
        all.forEach { found ->
            val dates = datesIn(found.passage.text).filter { it in wanted }
            if (dates.isNotEmpty()) kinds(found.passage.text).let { kinds -> dates.forEach { dated.getOrPut(it) { mutableListOf() } += found to kinds } }
        }
        val missingByKind = HashMap<String, MutableList<Said>>()
        missing.forEach { said -> said.thing.forEach { missingByKind.getOrPut(it) { mutableListOf() } += said } }
        val out = mutableListOf<Pair<Passage, Passage>>()
        val seen = HashSet<String>()
        for (claim in signed) {
            if (!seen.add(key(claim.located.passage.text))) continue
            // Whoever the record names beside the same document with the same date is a party to look for.
            val people = (claim.dates.flatMap { dated[it].orEmpty() }.filter { same(claim.thing, it.second) }.map { it.first } + claim.located).distinct()
                .flatMap { DeniedExistence.namesIn(it.passage.text, names) }.filterNot { name -> claim.thing.any { it.startsWith(name.take(5)) || name.startsWith(it) } }.toSet()
            claim.thing.flatMap { missingByKind[it].orEmpty() }.distinct().filter { other ->
                other.located !== claim.located &&
                    (claim.dates.isEmpty() || other.dates.isEmpty() || claim.dates.any(other.dates::contains)) &&
                    (claim.dates.any(other.dates::contains) || names(other.located.passage.text, people))
            }.sortedWith(compareByDescending<Said> { it.plain }.thenBy { it.located.passage.doc.evidenceId }.thenBy { it.located.passage.page }.thenBy { it.located.passage.line }).distinctBy { key(it.located.passage.text) }
                .distinctBy { it.located.passage.doc.evidenceId to it.located.passage.page }.take(MAX_PER_STATEMENT)
                .forEach { out += claim.located.passage to it.located.passage }
        }
        return out
    }

    /** The name of the document said to be signed by its parties, or null. */
    internal fun signedThing(text: String): String? = stated(text) { sentence ->
        SIGNED.firstNotNullOfOrNull { it.find(sentence) }?.takeUnless { m ->
            upTo(sentence, m).let { TERM.containsMatchIn(it) || DeniedExistence.NEGATION.containsMatchIn(it) }
        }?.groupValues?.get(1)
    }

    /** The name of the document said to lack a signature, or null. */
    internal fun missingThing(text: String): String? = stated(text) { sentence ->
        (NOT_SIGNED.firstNotNullOfOrNull { it.find(sentence) } ?: UNSIGNED.find(sentence))
            ?.takeUnless { TERM.containsMatchIn(upTo(sentence, it)) }?.groupValues?.get(1)
    }

    /** What is said after the signing ("when they met", "and was not amended") does not take it back. */
    private fun upTo(sentence: String, match: MatchResult) = sentence.substring(0, match.range.last + 1)

    private fun stated(text: String, find: (String) -> String?): String? {
        if (text.trimEnd().endsWith("?")) return null
        return text.split(rx("""(?<=[.!?])\s+(?=[\p{Lu}(])""")).firstNotNullOfOrNull { sentence ->
            if (DeniedExistence.NOT_STATED_AS_FACT.containsMatchIn(sentence)) null else find(sentence)
        }
    }

    private fun said(found: Located, thing: String?, plain: Boolean): Said? =
        thing?.let(::kinds)?.takeIf { it.isNotEmpty() }?.let { Said(found, it, datesIn(found.passage.text), plain) }

    /** What names the kind of document: its own words, and its initials where it is known by them ("MOU"). */
    internal fun kinds(name: String): Set<String> {
        val words = WORDS.findAll(name).map { it.value }.toList()
        val own = words.filter { it.length >= 5 && it.lowercase() !in DeniedExistence.GENERAL }.map { it.lowercase().take(maxOf(5, it.length - 2)) }
        val short = words.map { it.removeSuffix("s") }.filter { it.length in 2..5 && it.all(Char::isUpperCase) }
        val initials = (0 until words.size - 2).filter { i -> words[i][0].isUpperCase() && words[i].length > 3 && words[i + 2][0].isUpperCase() }
            .map { i -> "${words[i][0]}${words[i + 1][0]}${words[i + 2][0]}".uppercase() }
        return (own + short + initials).toSet()
    }

    private fun same(a: Set<String>, b: Set<String>) = a.any { it in b }

    private fun names(text: String, people: Set<String>): Boolean {
        // "Blue Fern" and "BlueFern" are one name.
        val squashed = text.lowercase().filter { it.isLetter() }
        val words = LETTERS.findAll(text).map { it.value.lowercase() }.toSet()
        return people.any { it in words || it.length >= 6 && it in squashed }
    }

    private fun datesIn(text: String): Set<LocalDate> = DatedPassages.datesIn(text)

    private fun key(text: String) = text.lowercase().filter { it.isLetterOrDigit() }
}
