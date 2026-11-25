package com.verumomnis.forensic.engine

import java.math.BigDecimal

/** Bounded, source-local arithmetic. A matching allocation is a review lead, not fraud. */
internal object FinancialPatternDetector {
    data class Result(val anomalies: List<String>, val observations: List<String>)
    private data class Amount(val value: BigDecimal, val currency: String, val match: MatchResult)
    private data class Allocation(val amount: BigDecimal, val percent: BigDecimal)
    private data class Pattern(
        val doc: EvidenceDocument, val total: Amount, val parts: List<Allocation>,
        val pages: MutableSet<Int> = linkedSetOf()
    )
    private val money = Regex(
        """(?<![\p{L}\p{N}])(?:US\$|USD|\$|ZAR|AED|R)[ \t\r\n]*([0-9]{1,3}(?:,[0-9]{3})+(?:\.[0-9]{1,2})?|[0-9]+(?:\.[0-9]{1,2})?)(?![\d,.])""",
        RegexOption.IGNORE_CASE
    )
    private val totalLabel = Regex("""\b(?:total(?:\s+sales)?(?:\s+price)?|sales\s+price|price)\s*:\s*$""", RegexOption.IGNORE_CASE)
    private val percent = Regex("""^\s*\(?\s*(\d{1,3}(?:\.\d+)?)\s*%\s*\)?""")
    private val tolerance = BigDecimal("0.02")

    fun analyze(documents: List<EvidenceDocument>): Result {
        val patterns = linkedMapOf<String, Pattern>()
        documents.forEach { doc ->
            val pages = doc.extractionCoverage?.pages.orEmpty().mapNotNull { p ->
                p.extractedText?.let { p.page to it }
            }.ifEmpty { listOf(0 to doc.text) }
            pages.forEach { (page, rawText) ->
                // PDFBox commonly preserves NBSP/narrow NBSP after a label.
                // Normalise only this derived analysis buffer, never source text.
                val text = rawText.replace('\u00a0', ' ').replace('\u202f', ' ')
                val amounts = money.findAll(text).mapNotNull { hit ->
                    val number = hit.groupValues[1].replace(",", "").toBigDecimalOrNull() ?: return@mapNotNull null
                    val currency = when (hit.value.takeWhile { !it.isDigit() }.trim().uppercase()) {
                        "$", "US$", "USD" -> "USD"
                        "R", "ZAR" -> "ZAR"
                        else -> "AED"
                    }
                    Amount(number, currency, hit)
                }.toList()
                amounts.forEachIndexed totalLoop@{ index, total ->
                    if (total.value <= BigDecimal.ZERO) return@totalLoop
                    val before = text.substring(maxOf(0, total.match.range.first - 70), total.match.range.first)
                    if (!totalLabel.containsMatchIn(before)) return@totalLoop
                    val parts = amounts.drop(index + 1).takeWhile {
                        it.match.range.first - total.match.range.last <= 1200
                    }.take(2).mapNotNull { child ->
                        if (child.currency != total.currency) return@mapNotNull null
                        val after = text.substring(child.match.range.last + 1, minOf(text.length, child.match.range.last + 35))
                        val share = percent.find(after)?.groupValues?.get(1)?.toBigDecimalOrNull() ?: return@mapNotNull null
                        if (share <= BigDecimal.ZERO || share >= BigDecimal(100)) return@mapNotNull null
                        Allocation(child.value, share)
                    }
                    if (parts.size != 2 || (parts.sumOf { it.percent } - BigDecimal(100)).abs() > tolerance) return@totalLoop
                    val key = "${doc.evidenceId}|${total.currency}|${total.value}|${parts.joinToString()}"
                    patterns.getOrPut(key) { Pattern(doc, total, parts) }.pages += page
                }
            }
        }
        val anomalies = mutableListOf<String>()
        val observations = mutableListOf<String>()
        patterns.values.forEach { p ->
            fun BigDecimal.display() = stripTrailingZeros().toPlainString()
            val matches = p.parts.all {
                (it.amount - p.total.value * it.percent / BigDecimal(100)).abs() <= tolerance
            } && (p.parts.sumOf { it.amount } - p.total.value).abs() <= tolerance
            val allocation = p.parts.joinToString(" + ") { "${it.amount.display()} ${p.total.currency} (${it.percent.display()}%)" }
            val source = "${p.doc.evidenceId} / ${p.doc.fileName}, " +
                if (p.pages.all { it > 0 }) "page(s) ${p.pages.joinToString(", ")}" else "page unknown"
            val anchor = "$source; source SHA-512 ${p.doc.sha512}"
            if (matches) observations +=
                "Allocation correspondence: $allocation = ${p.total.value.display()} ${p.total.currency}. " +
                "The figures match the quoted percentage split. This is not evidence of fabrication, actual loss, payment or wrongdoing. $anchor"
            else anomalies +=
                "Arithmetic mismatch requiring review: $allocation does not match the quoted total " +
                "${p.total.value.display()} ${p.total.currency} and its percentages. This alone does not establish wrongdoing. $anchor"
        }
        return Result(anomalies, observations)
    }
}
