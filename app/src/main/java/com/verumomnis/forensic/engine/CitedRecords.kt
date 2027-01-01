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
    private const val KIND = """(?:report|affidavit|letter|certificate|statement|agreement|memorandum|opinion|judgment|invoice|document)"""
    private const val LABEL = """(?:reference|ref|seal|id|number|no)"""
    /** "Report Reference: X" at the start of a line: the page names itself. "See the letter, reference X" does not. */
    private val OWN_LABEL = Regex("""(?i)^\W*(?:$KIND\s+)?$LABEL(?:\s+(?:id|number|no))?\b\s*[.:#|]*\s*$""")
    /** "REPORT X" or X alone: the page's own title or footer where it stands at the edge of the page. */
    private val TITLE = Regex("""(?i)^\W*(?:$KIND\b(?:\s+(?:no|number)\b\.?)?)?\W*$""")
    /** Nothing follows the number, or only the next field of a heading ("Date: ..."). A sentence that goes on is a citation. */
    private val ENDS_THERE = Regex("""^(?:\s*(?:$|[|•·–—-].*)|\s{2,}\S.*|\s+(?i:dated?|page)\b.*|\s+[\p{L} ]{1,25}:.*)""")
    private const val MIN_LENGTH = 10
    private const val MIN_DIGITS = 4
    private const val EDGE_LINES = 4

    fun notInBundle(pageTexts: Map<Int, String>, ownNames: Collection<String> = emptyList()): List<Missing> {
        val kinds = linkedMapOf<String, String>()
        val pages = HashMap<String, MutableSet<Int>>()
        val carried = HashSet<String>()
        pageTexts.toSortedMap().forEach { (page, text) ->
            val joined = text.replace(rx("\\s+"), " ")
            CITED.findAll(joined).forEach { m -> if (specific(m.groupValues[2])) kinds.putIfAbsent(m.groupValues[2], m.groupValues[1].lowercase()) }
            val lines = text.lines().filter { it.isNotBlank() }
            lines.forEachIndexed { index, line ->
                ANY.findAll(line).forEach { m ->
                    val reference = m.groupValues[1]
                    pages.getOrPut(reference) { sortedSetOf() } += page
                    val before = line.substring(0, m.range.first)
                    val edge = index < EDGE_LINES || index >= lines.size - EDGE_LINES
                    if (ENDS_THERE.matches(line.substring(m.range.last + 1)) &&
                        (OWN_LABEL.matches(before) || edge && TITLE.matches(before)) || EvidenceTextQuality.isSealArtifact(line)) carried += reference
                }
            }
        }
        // The name of the file itself is compared whole: "X-ANNEXES" is not X.
        ownNames.forEach { name -> ANY.findAll(name).forEach { carried += it.groupValues[1] } }
        return kinds.filterKeys { it !in carried }
            .map { (reference, kind) -> Missing(kind.replaceFirstChar { it.uppercase() }, reference, pages[reference].orEmpty().toList()) }
    }

    private fun specific(reference: String) = reference.length >= MIN_LENGTH && reference.count { it.isDigit() } >= MIN_DIGITS
}
