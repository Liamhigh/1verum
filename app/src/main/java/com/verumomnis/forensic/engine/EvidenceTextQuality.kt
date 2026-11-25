package com.verumomnis.forensic.engine

import java.text.Normalizer
import java.util.Locale

/**
 * Screening-only checks. Never rewrite stored evidence, quotations, source hashes,
 * or page text to make an interpretation pass. Rejected fragments remain in the vault.
 */
object EvidenceTextQuality {
    /** Recognise our own stamp, not the underlying evidence. Never alter stored bytes. */
    fun isSealArtifact(text: String): Boolean {
        val value = comparisonKey(text.replace("\u0000", ""))
        if (value.length > 220 || !Regex("""\bverum\s+omnis\b""").containsMatchIn(value)) return false
        val residue = value.replace(Regex("""verum\s+omnis|patent\s+pending|constitution|(?:ai\s+)?forensics\s+for\s+truth|\bseal\b|sha[- ]?512"""), "")
        // Metadata contains hashes, a version and ISO timestamps. Other prose
        // on a line mentioning the brand is not a stamp and must remain evidence.
        return residue.none { it.isLetter() && it !in "abcdefvtz" }
    }

    /** A long stamp does not establish that the visible page was extracted. */
    fun hasSubstantiveTextLayer(text: String?, minimumChars: Int): Boolean {
        val content = text.orEmpty().lineSequence().filterNot(::isSealArtifact).joinToString("\n").trim()
        return content.isNotBlank() && content.length >= minimumChars &&
            content.none { it == '\u0000' || it == '\uFFFD' }
    }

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
        if (isSealArtifact(value)) return false
        if ("government departments" in lower && "courts" in lower && "banks" in lower) return false
        if (Regex("""^(?:https?://|for verification purpose|for verification purposes)""").containsMatchIn(lower)) return false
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
        val deniedGoodwillValue = Regex("""\bno\s+compensable\s+goodwill\b|\bgoodwill\s+has\s+no\s+value\b""", RegexOption.IGNORE_CASE)
        val goodwillForfeiture = Regex("""\bforfeit\s+(?:the\s+)?goodwill\b|\bforfeiture\s+of\s+(?:the\s+)?goodwill\b""", RegexOption.IGNORE_CASE)
        // A specific value/forfeiture tension remains reviewable; unlike a
        // shared broad topic, these propositions refer to the same named asset.
        fun deniedOnly(value: String) = deniedGoodwillValue.containsMatchIn(value) && !goodwillForfeiture.containsMatchIn(value)
        fun forfeitedOnly(value: String) = goodwillForfeiture.containsMatchIn(value) && !deniedGoodwillValue.containsMatchIn(value)
        if ((deniedOnly(a) && forfeitedOnly(b)) || (deniedOnly(b) && forfeitedOnly(a))) return true
        // Names/headings cannot be one side of a factual contradiction.
        val predicate = Regex("""\b(?:is|isn't|are|aren't|was|wasn't|were|weren't|has|have|had|did|didn't|does|doesn't|will|would|shall|must|can|cannot|can't|never|den(?:y|ies|ied)|refus(?:e|es|ed)|confirm(?:s|ed)?|admit(?:s|ted)?|said|told|paid|received|signed|proceeded|collapsed|completed|binding|available)\b""", RegexOption.IGNORE_CASE)
        if (!predicate.containsMatchIn(a) || !predicate.containsMatchIn(b)) return false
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
        val nonSpecific = setOf("this", "that", "with", "from", "have", "been", "were", "they", "their", "said", "states", "stated", "claims", "claimed", "would", "could", "should", "there", "which", "about", "either", "party", "under", "before", "after", "company", "memorandum", "association", "general", "shareholder", "shareholders")
        val shared = aw.intersect(bw).filter { it.length >= 4 && it !in nonSpecific && it !in negations }
        return shared.size >= 2
    }
}
