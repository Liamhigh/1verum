package com.verumomnis.forensic.engine

import java.text.Normalizer
import java.util.Locale

/**
 * Screening-only checks. Never rewrite stored evidence, quotations, source hashes,
 * or page text to make an interpretation pass. Rejected fragments remain in the vault.
 */
object EvidenceTextQuality {
    fun comparisonKey(text: String): String =
        Normalizer.normalize(text, Normalizer.Form.NFKC)
            .lowercase(Locale.ROOT).replace(Regex("""\s+"""), " ").trim()

    fun isUsableClaim(text: String): Boolean {
        val value = text.trim()
        if (value.isBlank() || value.any { it == '\u0000' || it == '\uFFFD' }) return false
        if (value.any { it.isISOControl() && !it.isWhitespace() }) return false
        val lower = comparisonKey(value)
        if (Regex("""^(?:file|filename|attachment|source file)\s*:""").containsMatchIn(lower)) return false
        if (Regex("""^[\w .()'’–—&/-]+\.(?:pdf|docx?|png|jpe?g)\s*$""").matches(lower)) return false
        if ("verum omnis" in lower && Regex("""seal|patent|pending|constitution|forensics for truth""").containsMatchIn(lower)) return false
        if ("government departments" in lower && "courts" in lower && "banks" in lower) return false
        return true
    }

    fun isDistinctUsablePair(a: String, b: String): Boolean =
        isUsableClaim(a) && isUsableClaim(b) && comparisonKey(a) != comparisonKey(b)

    /**
     * Different wording is not a contradiction. Require both a shared proposition
     * and opposing polarity; a shared broad subject or dissimilar wording is insufficient.
     */
    fun hasOpposingProposition(a: String, b: String): Boolean {
        if (!isDistinctUsablePair(a, b)) return false
        val failedTransaction = Regex("""\b(?:deal|transaction)\s+(?:fell through|collapsed|did not proceed)\b""", RegexOption.IGNORE_CASE)
        val completedTransaction = Regex("""\b(?:completed|finalised|finalized|proceeded with)\s+(?:(?:the|that)\s+)?(?:deal|transaction)\b""", RegexOption.IGNORE_CASE)
        fun failedOnly(value: String) = failedTransaction.containsMatchIn(value) && !completedTransaction.containsMatchIn(value)
        fun completedOnly(value: String) = completedTransaction.containsMatchIn(value) && !failedTransaction.containsMatchIn(value)
        if ((failedOnly(a) && completedOnly(b)) || (failedOnly(b) && completedOnly(a))) return true
        fun words(value: String) = Regex("""[\p{L}\p{N}']+""").findAll(comparisonKey(value))
            .map { it.value }.toSet()
        val aw = words(a)
        val bw = words(b)
        val negations = setOf("no", "not", "never", "false", "deny", "denies", "denied", "refuse", "refused", "none", "without", "didn't", "wasn't")
        if (aw.any { it in negations } == bw.any { it in negations }) return false
        val nonSpecific = setOf("this", "that", "with", "from", "have", "been", "were", "they", "their", "said", "states", "stated", "claims", "claimed", "would", "could", "should", "there", "which", "about", "either", "party", "under", "before", "after")
        val shared = aw.intersect(bw).filter { it.length >= 4 && it !in nonSpecific && it !in negations }
        return shared.size >= 2
    }
}
