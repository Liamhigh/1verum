package com.verumomnis.forensic.engine

import com.verumomnis.forensic.engine.EvidenceTextQuality.comparisonKey

/**
 * Headers and footers printed on page after page, and [stamps] laid over pages. They stay in the
 * evidence; they only do not count as the words of a page when the app decides whether its picture
 * still has to be read.
 */
internal class RepeatedLines private constructor(private val edges: Set<String>, private val stamps: Set<String>) {

    /** True where [line] is part of a stamp, or is a repeated header or footer standing at the edge of its page. */
    fun contains(line: String): Boolean = key(line).let { it in edges || it in stamps }

    /** The page's own words, without repeated headers, footers and stamps. */
    fun withoutRepeated(text: String): String {
        val lines = text.lines().filter { it.isNotBlank() }
        return lines.filterIndexed { index, line ->
            val key = key(line)
            !(key in stamps || atEdge(index, lines.size) && key in edges)
        }.joinToString("\n")
    }

    companion object {
        private const val MIN_PAGES = 3
        private const val EDGE_LINES = 2

        fun of(pages: List<String?>, stamps: Set<String> = emptySet()): RepeatedLines = RepeatedLines(
            pages.flatMap { text ->
                val lines = text.orEmpty().lines().filter { it.isNotBlank() }
                lines.filterIndexed { index, _ -> atEdge(index, lines.size) }.map(::key).filter { it.isNotEmpty() }.distinct()
            }.groupingBy { it }.eachCount().filterValues { it >= MIN_PAGES }.keys,
            stamps
        )

        /**
         * A stamp stands at the same place on page after page, wherever on the page that is, while the
         * rest of those pages differs. Copies of one page count once: its own words are not a stamp.
         */
        fun stamps(pages: List<List<PlacedLine>>): Set<String> = pages.distinctBy { page -> page.map { key(it.text) } }
            .flatMap { page -> page.mapNotNull { line -> line.start?.let { key(line.text) to it } }.filter { it.first.isNotEmpty() }.distinct() }
            .groupingBy { it }.eachCount().filterValues { it >= MIN_PAGES }.keys.map { it.first }.toSet()

        private fun atEdge(index: Int, size: Int) = index < EDGE_LINES || index >= size - EDGE_LINES

        /** Page numbers differ from page to page in the same footer. */
        private fun key(line: String): String =
            comparisonKey(line).replace(rx("""\d+"""), "#").filter { it.isLetterOrDigit() || it == '#' }
    }
}
