package com.verumomnis.forensic.engine

import kotlin.math.ceil

/** How a picture is rendered for reading, and how the words of a long one are put together again. */
internal object PictureStrips {
    data class Strip(val top: Int, val height: Int)
    data class Plan(val scale: Float, val width: Int, val strips: List<Strip>)

    /** [scale] in the result is pixels for each point of the page. */
    fun plan(
        shownWidth: Float, shownHeight: Float, pixelWidth: Int, maxSide: Int, leastScale: Float,
        tall: Float, strip: Int, overlap: Int, maxStrips: Int
    ): Plan {
        val own = pixelWidth / shownWidth.coerceAtLeast(1f)
        val wanted = maxOf(own * 2, leastScale)
        val whole = minOf(wanted, maxSide / shownWidth.coerceAtLeast(1f), maxSide / shownHeight.coerceAtLeast(1f))
        // One view of an ordinary picture is sharp enough; a long screenshot would shrink to nothing.
        if (shownHeight < shownWidth * tall || whole >= own) return Plan(
            whole, size(shownWidth * whole, maxSide), listOf(Strip(0, size(shownHeight * whole, maxSide)))
        )
        val step = strip - overlap
        val scale = minOf(own, maxSide / shownWidth.coerceAtLeast(1f), (step * maxStrips + overlap) / shownHeight)
        val height = size(shownHeight * scale, Int.MAX_VALUE)
        val count = ceil((height - overlap).coerceAtLeast(1) / step.toFloat()).toInt().coerceIn(1, maxStrips)
        return Plan(scale, size(shownWidth * scale, maxSide), (0 until count).map { i ->
            Strip(i * step, minOf(strip, (height - i * step).coerceAtLeast(1)))
        })
    }

    private fun size(value: Float, max: Int): Int = ceil(value).toInt().coerceIn(1, max)

    /** Strips overlap: lines both of them hold are kept once. Nothing else is dropped. */
    fun join(parts: List<String>): String {
        val lines = mutableListOf<String>()
        parts.forEachIndexed { index, part ->
            val next = part.lines()
            val before = if (index == 0) emptySet() else lines.takeLast(OVERLAP_LINES).map(::key).filter { it.length >= MIN_KEY }.toSet()
            val lastShared = next.take(OVERLAP_LINES).indexOfLast { key(it) in before }
            lines += next.filterIndexed { i, line -> !(i <= lastShared && key(line) in before) }
        }
        return lines.joinToString("\n").trim()
    }

    private fun key(line: String) = line.lowercase().filter { it.isLetterOrDigit() }
    private const val OVERLAP_LINES = 12
    private const val MIN_KEY = 4
}
