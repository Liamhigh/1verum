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
        if (rx("""^(?:verum omnis sealed evidence|verify seal|private seal\s*[-–—]+\s*free tier(?:\s.*)?|verum omnis sealed original\b.*(?:verumglobal\.foundation|\bseal:\s*vo-).*|sha-?512\s*(?:\(partial\))?\s*:.*|source:\s*.+\.pdf(?:\s+page\s+\d+\s+of\s+\d+)?|page\s+\d+\s+of\s+\d+|\d+/\d+|seal:\s*vo-[a-z0-9]+.*|verumglobal\.foundation\s*\|.*)$""")
                .matches(value)) return true
        if (value.startsWith("verum omnis seal |") &&
            rx("""\b(?:case-|seal-|sha-?512|[a-f0-9]{12,})""").containsMatchIn(value)) return true
        if (value.length > 220 || !rx("""\bverum\s+omnis\b""").containsMatchIn(value)) return false
        val residue = value.replace(rx("""verum\s+omnis|patent\s+pending|constitution|(?:ai\s+)?forensics\s+for\s+truth|\bseal\b|sha[- ]?512"""), "")
        // Metadata contains hashes, a version and ISO timestamps. Other prose
        // on a line mentioning the brand is not a stamp and must remain evidence.
        return residue.none { it.isLetter() && it !in "abcdefvtz" }
    }

    /** A long stamp does not establish that the visible page was extracted. */
    fun hasSubstantiveTextLayer(text: String?, minimumChars: Int): Boolean {
        val content = text.orEmpty().lineSequence().filterNot(::isSealArtifact).joinToString("\n").trim()
        return content.isNotBlank() && content.length >= minimumChars &&
            content.none { it == '\u0000' || it == '\uFFFD' || (it.isISOControl() && !it.isWhitespace()) }
    }

    fun comparisonKey(text: String): String =
        (if (text.all { it.code < 128 }) text else Normalizer.normalize(text, Normalizer.Form.NFKC))
            .lowercase(Locale.ROOT).replace(rx("""\s+"""), " ").trim()

    fun isUsableClaim(text: String): Boolean {
        val value = text.trim()
        if (value.isBlank() || value.any { it == '\u0000' || it == '\uFFFD' }) return false
        if (value.any { it.isISOControl() && !it.isWhitespace() }) return false
        val lower = comparisonKey(value)
        if (rx("""^(?:file|filename|attachment|source file)\s*:""").containsMatchIn(lower)) return false
        if (rx("""^[\w .()'’–—&/-]+\.(?:pdf|docx?|png|jpe?g)\s*$""").matches(lower)) return false
        if (isSealArtifact(value)) return false
        if ("government departments" in lower && "courts" in lower && "banks" in lower) return false
        if (rx("""^(?:https?://|for verification purpose|for verification purposes)""").containsMatchIn(lower)) return false
        return true
    }

    fun isDistinctUsablePair(a: String, b: String): Boolean =
        isUsableClaim(a) && isUsableClaim(b) && comparisonKey(a) != comparisonKey(b)

    /** Questions, section titles and conditional boilerplate are not asserted events. */
    fun isAssertedProposition(text: String): Boolean {
        if (!isUsableClaim(text)) return false
        val value = comparisonKey(text)
        if (value.endsWith("?")) return false
        if (rx("""^(?:\d+(?:\.\d+)*[.)]?\s+)?(?:if|whether|should|suppose|assuming|why|how|what|when|where)\b""")
                .containsMatchIn(value)) return false
        if (rx("""^(?:\d+(?:\.\d+)*[.)]?\s+)?(?:table of contents|contents|claim [ab]:|thesis:|antithesis:|synthesis:)""")
                .containsMatchIn(value)) return false
        return rx("""\b(?:is|isn't|are|aren't|was|wasn't|were|weren't|has|have|had|did|didn't|does|doesn't|will|would|shall|must|can|cannot|can't|never|den(?:y|ies|ied)|refus(?:e|es|ed)|confirm(?:s|ed)?|admit(?:s|ted)?|said|stated|states|told|paid|received|signed|proceeded|fell|collapsed|completed|binding|available|owns|owned|purchased|acquired|exists?|existed)\b""")
            .containsMatchIn(value)
    }

    /**
     * Different wording is not a contradiction. Require both a shared proposition
     * and opposing polarity; a shared broad subject or dissimilar wording is insufficient.
     */
    fun hasOpposingProposition(a: String, b: String): Boolean {
        if (!isDistinctUsablePair(a, b)) return false
        if (!isAssertedProposition(a) || !isAssertedProposition(b)) return false
        fun agreementQualifier(text: String): String? =
            rx("""\b([\p{L}]+)\s+(?:agreement|contract)\b""")
                .findAll(comparisonKey(text)).map { it.groupValues[1] }
                .firstOrNull { it !in setOf("the", "this", "that", "a", "an", "any", "binding", "valid", "written", "signed", "unsigned", "said", "such", "new", "original", "underlying") }
        val qualifierA = agreementQualifier(a)
        val qualifierB = agreementQualifier(b)
        if (qualifierA != null && qualifierB != null && qualifierA != qualifierB) return false
        fun transactionRefs(text: String): Set<String> =
            rx("""\b(?:invoice|transaction|account)\s*(?:number|no\.?|#)?\s*([a-z0-9-]*\d[a-z0-9-]*)\b""")
                .findAll(comparisonKey(text)).map { it.groupValues[1] }.toSet()
        val refsA = transactionRefs(a)
        val refsB = transactionRefs(b)
        if (refsA.isNotEmpty() && refsB.isNotEmpty() && refsA.intersect(refsB).isEmpty()) return false
        // A forfeiture clause and an extension fee do not logically prove a
        // compensable goodwill interest, criminal intent, or inconsistent facts.
        // Require opposing assertions, not that legal inference.
        // Names/headings cannot be one side of a factual contradiction.
        val predicate = rx("""\b(?:is|isn't|are|aren't|was|wasn't|were|weren't|has|have|had|did|didn't|does|doesn't|will|would|shall|must|can|cannot|can't|never|den(?:y|ies|ied)|refus(?:e|es|ed)|confirm(?:s|ed)?|admit(?:s|ted)?|said|told|paid|received|signed|proceeded|fell|collapsed|completed|binding|available)\b""", RegexOption.IGNORE_CASE)
        if (!predicate.containsMatchIn(a) || !predicate.containsMatchIn(b)) return false
        val failedTransaction = rx("""\b(?:deal|transaction)\s+(?:fell through|collapsed|did not proceed)\b""", RegexOption.IGNORE_CASE)
        val completedTransaction = rx("""\b(?:completed|finalised|finalized|proceeded with)\s+(?:(?:the|that)\s+)?(?:deal|transaction)\b""", RegexOption.IGNORE_CASE)
        fun failedOnly(value: String) = failedTransaction.containsMatchIn(value) && !completedTransaction.containsMatchIn(value)
        fun completedOnly(value: String) = completedTransaction.containsMatchIn(value) && !failedTransaction.containsMatchIn(value)
        if ((failedOnly(a) && completedOnly(b)) || (failedOnly(b) && completedOnly(a))) return true
        fun words(value: String) = rx("""[\p{L}\p{N}']+""").findAll(comparisonKey(value))
            .map { it.value }.toSet()
        val aw = words(a)
        val bw = words(b)
        val negations = setOf("no", "not", "never", "false", "deny", "denies", "denied", "refuse", "refused", "none", "without", "didn't", "wasn't")
        if (aw.any { it in negations } == bw.any { it in negations }) return false
        val nonSpecific = setOf("this", "that", "with", "from", "have", "been", "were", "they", "their", "said", "states", "stated", "claims", "claimed", "would", "could", "should", "there", "which", "about", "either", "party", "under", "before", "after", "company", "memorandum", "association", "general", "shareholder", "shareholders", "franchisee", "franchisor", "agreement", "clause", "terms", "contract")
        val shared = aw.intersect(bw).filter { it.length >= 4 && it !in nonSpecific && it !in negations }
        // A shared document/party label cannot bridge unrelated predicates.
        val binding = rx("""\bbinding\b|\benforceable\b""")
        if (binding.containsMatchIn(comparisonKey(a)) && binding.containsMatchIn(comparisonKey(b))) return true
        val substantiveA = aw.filter { it.length >= 4 && it !in nonSpecific && it !in negations }.toSet()
        val substantiveB = bw.filter { it.length >= 4 && it !in nonSpecific && it !in negations }.toSet()
        // A refusal in another sentence does not deny this one: "She asked for a meeting. He refused."
        // agrees with "She asked for a meeting".
        fun deniedWhereShared(text: String): Boolean {
            val sentences = text.split(rx("""[.!?;]\s+""")).map(::words)
            val most = sentences.maxOf { sentence -> sentence.count { it in shared } }
            return sentences.any { sentence -> sentence.count { it in shared } == most && sentence.any { it in negations } }
        }
        return shared.size >= 2 && deniedWhereShared(a) != deniedWhereShared(b) &&
            shared.size.toDouble() / minOf(substantiveA.size, substantiveB.size).coerceAtLeast(1) >= 0.6
    }
}
