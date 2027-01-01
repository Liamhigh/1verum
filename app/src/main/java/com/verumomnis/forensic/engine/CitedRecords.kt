package com.verumomnis.forensic.engine

/**
 * A record can rely on another document by its reference number and not hold that document. This
 * finds such numbers by how they are written: cited after the name of a document, and carried by no
 * page as that page's own reference.
 */
object CitedRecords {
    data class Missing(val kind: String, val reference: String, val pages: List<Int>)

    private const val REFERENCE = """([A-Z]{2,}[A-Z0-9]*(?:[-/][A-Z0-9]{2,})+)(?![-/]?[A-Za-z0-9])"""
    private val CITED = Regex(
        """\b(?i:(report|affidavit|letter|certificate|statement|agreement|memorandum|opinion|judgment|invoice))\s*(?i:no\.?|number|ref(?:erence)?\.?)?\s*[:(\[]?\s*$REFERENCE"""
    )
    private val ANY = Regex("(?<![A-Za-z0-9/-])$REFERENCE")
    /** "Reference: X", "Seal X", "Report No. X": the page names itself. */
    private val OWN_LABEL = Regex("""(?i)\b(?:reference|ref|seal|id|number|no)\b\s*[.:#|]*\s*$""")
    private const val MIN_LENGTH = 10
    private const val MIN_DIGITS = 4
    private const val LABEL_LETTERS = 16

    fun notInBundle(pageTexts: Map<Int, String>, ownNames: Collection<String> = emptyList()): List<Missing> {
        val kinds = linkedMapOf<String, String>()
        val pages = HashMap<String, MutableSet<Int>>()
        val carried = HashSet<String>()
        pageTexts.toSortedMap().forEach { (page, text) ->
            val joined = text.replace(rx("\\s+"), " ")
            CITED.findAll(joined).forEach { m -> if (specific(m.groupValues[2])) kinds.putIfAbsent(m.groupValues[2], m.groupValues[1].lowercase()) }
            text.lines().forEach { line ->
                ANY.findAll(line).forEach { m ->
                    val reference = m.groupValues[1]
                    pages.getOrPut(reference) { sortedSetOf() } += page
                    val before = line.substring(0, m.range.first)
                    val beside = before + line.substring(m.range.last + 1)
                    if (OWN_LABEL.containsMatchIn(before) ||
                        beside.count { it.isLetter() } <= LABEL_LETTERS && ':' !in before && '(' !in before && ',' !in beside) carried += reference
                }
            }
        }
        return kinds.filterKeys { reference -> reference !in carried && ownNames.none { reference in it } }
            .map { (reference, kind) -> Missing(kind.replaceFirstChar { it.uppercase() }, reference, pages[reference].orEmpty().toList()) }
    }

    private fun specific(reference: String) = reference.length >= MIN_LENGTH && reference.count { it.isDigit() } >= MIN_DIGITS
}
