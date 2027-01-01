package com.verumomnis.forensic.engine

import com.verumomnis.forensic.engine.EvidenceTextQuality.comparisonKey

/**
 * Headers and footers printed on page after page. They stay in the evidence; they only do not count
 * as the words of a page when the app decides whether its picture still has to be read.
 */
internal class RepeatedLines private constructor(private val keys: Set<String>) {

    /** True where [line], the first or last line or two of a page, is a repeated header or footer. */
    fun contains(line: String): Boolean = key(line) in keys

    /** The page's own words, without repeated headers and footers. */
    fun withoutRepeated(text: String): String {
        val lines = text.lines().filter { it.isNotBlank() }
        return lines.filterIndexed { index, line -> !(atEdge(index, lines.size) && contains(line)) }.joinToString("\n")
    }

    companion object {
        private const val MIN_PAGES = 3
        private const val EDGE_LINES = 2

        fun of(pages: List<String?>): RepeatedLines = RepeatedLines(
            pages.flatMap { text ->
                val lines = text.orEmpty().lines().filter { it.isNotBlank() }
                lines.filterIndexed { index, _ -> atEdge(index, lines.size) }.map(::key).filter { it.isNotEmpty() }.distinct()
            }.groupingBy { it }.eachCount().filterValues { it >= MIN_PAGES }.keys
        )

        private fun atEdge(index: Int, size: Int) = index < EDGE_LINES || index >= size - EDGE_LINES

        /** Page numbers differ from page to page in the same footer. */
        private fun key(line: String): String =
            comparisonKey(line).replace(rx("""\d+"""), "#").filter { it.isLetterOrDigit() || it == '#' }
    }
}
