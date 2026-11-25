package com.verumomnis.forensic.engine

/**
 * Discover what the source alleges about law. Never promote a dossier's citation
 * to verified authority, change the governing venue, or unblock a council vote.
 */
internal object SourceLegalCitations {
    private val federal = Regex("""(?:Federal\s+(?:Decree[- ]?)?Law)\s*(?:No\.?\s*)?\d+\s+(?:of\s+\d{4}|/\s*\d{4})""", RegexOption.IGNORE_CASE)
    private val article = Regex("""\bArt(?:icle)?\.?\s*\d+(?:\s*\(\d+\))?""", RegexOption.IGNORE_CASE)

    fun discover(documents: List<EvidenceDocument>, venue: String): List<String> {
        val citations = linkedSetOf<String>()
        documents.forEach { doc ->
            val pages = doc.extractionCoverage?.pages.orEmpty().mapNotNull { p ->
                p.extractedText?.let { p.page to it }
            }.ifEmpty { listOf(0 to doc.text) }
            pages.forEach { (page, text) ->
                federal.findAll(text).forEach { law ->
                    val nearby = text.substring(maxOf(0, law.range.first - 100), minOf(text.length, law.range.last + 550))
                    val uae = Regex("""\bUAE\b|United Arab Emirates""", RegexOption.IGNORE_CASE).containsMatchIn(nearby)
                    val following = text.substring(law.range.last + 1, minOf(text.length, law.range.last + 550))
                    val nextLaw = federal.find(following)?.range?.first ?: following.length
                    val articles = article.findAll(following.take(nextLaw)).map { it.value }.distinct().joinToString(", ")
                    citations += buildString {
                        append("Source-cited law — UNVERIFIED: ")
                        if (uae) append("UAE ")
                        append(law.value.replace(Regex("""\s+"""), " "))
                        if (articles.isNotBlank()) append("; $articles")
                        append(". ${doc.evidenceId} / ${doc.fileName}, ")
                        append(if (page > 0) "page $page" else "page unknown")
                        append("; source SHA-512 ${doc.sha512}. ")
                        append("A citation in the evidence is not independently verified law or proof of applicability.")
                        if (uae && !venue.startsWith("UAE")) {
                            append(" Venue mismatch for review: the source cites UAE law but the current venue is $venue; GPS does not decide governing law.")
                        }
                    }
                }
            }
        }
        return citations.toList()
    }
}
