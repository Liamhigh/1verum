package com.verumomnis.forensic.engine

/** Read wrapped prose without changing source text or inventing page boundaries. */
object SourceStatements {
    data class Span(val line: Int, val text: String)

    fun spans(text: String): List<Span> {
        val out = mutableListOf<Span>()
        var pending = StringBuilder()
        var start = 0
        fun flush() {
            if (pending.isNotEmpty()) out += Span(start, pending.toString())
            pending = StringBuilder()
        }
        text.lines().forEachIndexed { index, raw ->
            val value = raw.trim()
            if (value.isBlank() || EvidenceTextQuality.isSealArtifact(value)) {
                flush()
                return@forEachIndexed
            }
            val boundary = Regex("""^(?:\d+(?:\.\d+)*[.)]?|From:.*|To:.*|Subject:.*)$""", RegexOption.IGNORE_CASE).matches(value) ||
                Regex("""^\d+(?:\.\d+)+\s""").containsMatchIn(value) ||
                value.filter(Char::isLetter).let { it.isNotBlank() && it.all(Char::isUpperCase) }
            val continuation = pending.isNotEmpty() && !boundary &&
                !Regex("""[.!?;:]["'”’]?$""").containsMatchIn(pending.toString()) &&
                (value.firstOrNull()?.isLowerCase() == true ||
                    Regex("""\b(?:the|of|to|by|and|contract|one|two|three|four|five|six|seven|eight|nine|ten|hundred|thousand|million|billion)\s*$""", RegexOption.IGNORE_CASE).containsMatchIn(pending)) &&
                pending.length + value.length <= 1200
            if (!continuation) flush()
            if (pending.isEmpty()) start = index + 1 else pending.append('\n')
            pending.append(value)
        }
        flush()
        return out
    }
}
