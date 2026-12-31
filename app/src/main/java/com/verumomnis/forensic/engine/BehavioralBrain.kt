package com.verumomnis.forensic.engine

import com.verumomnis.forensic.model.BehavioralAnalysis
import com.verumomnis.forensic.model.BehavioralFinding
import com.verumomnis.forensic.model.Severity

/** B4 language screening, not a psychological assessment or proof of coercion. */
object BehavioralBrain {
    private val DENIAL = listOf(
        "that never happened", "i never said that", "you're imagining", "you are imagining",
        "you're misremembering", "you are misremembering", "that was never agreed", "you're overreacting"
    )
    // Politeness, urgency, punctuation and isolated "help"/"broken" are not stress evidence.
    private val DISTRESS = listOf("desperate", "devastated", "mentally broken", "can't take", "cannot take")
    // A witness, being alone or requesting a private meeting is not itself isolation.
    private val EXCLUSION = listOf(
        "don't bring a lawyer", "don't bring your lawyer", "no lawyers", "no witnesses",
        "removed my only witness", "removed the witness", "must come alone"
    )
    private val DISMISSIVE = listOf(
        "you're overreacting", "calm down", "it's just business", "don't take it personally", "you're too emotional"
    )

    private val patterns = (DENIAL + DISTRESS + EXCLUSION + DISMISSIVE).associateWith(::pattern)

    private fun pattern(term: String) = Regex(
        """(?<![\p{L}\p{N}_])""" + term.split(' ').joinToString("""[\s\p{Z}]+""") { Regex.escape(it) } +
            """(?![\p{L}\p{N}_])""", RegexOption.IGNORE_CASE
    )

    fun analyze(documents: List<EvidenceDocument>): BehavioralAnalysis {
        val denial = mutableListOf<BehavioralFinding>()
        val stress = mutableListOf<BehavioralFinding>()
        val manipulation = mutableListOf<BehavioralFinding>()
        val seen = mutableSetOf<String>()
        documents.forEach { doc ->
            val pages = doc.extractionCoverage?.pages.orEmpty().mapNotNull { p ->
                p.extractedText?.let { p.page to it }
            }.ifEmpty { listOf(0 to doc.text) }
            pages.forEach { (page, text) ->
                text.lineSequence().filterNot(EvidenceTextQuality::isSealArtifact).forEach { line ->
                    fun collect(terms: List<String>, type: String, severity: Severity, out: MutableList<BehavioralFinding>) {
                        terms.forEach { term ->
                            val hit = patterns.getValue(term).find(line) ?: return@forEach
                            val snippet = line.substring(
                                maxOf(0, hit.range.first - 70), minOf(line.length, hit.range.last + 71)
                            ).trim()
                            val key = "${doc.evidenceId}|$type|$term|${EvidenceTextQuality.comparisonKey(snippet)}"
                            if (seen.add(key)) out += BehavioralFinding(
                                type, term,
                                "Language marker only; speaker, quotation context and meaning require review. Excerpt: $snippet",
                                severity, doc.evidenceId, page
                            )
                        }
                    }
                    collect(DENIAL, "FACT_DENIAL", Severity.MODERATE, denial)
                    collect(DISTRESS, "STRESS_SIGNAL", Severity.LOW, stress)
                    collect(EXCLUSION, "EXCLUSION_LANGUAGE", Severity.MODERATE, manipulation)
                    collect(DISMISSIVE, "DISMISSIVE_LANGUAGE", Severity.LOW, manipulation)
                }
            }
        }
        return BehavioralAnalysis(denial, stress, manipulation,
            minOf(0.35, denial.size * 0.05 + stress.size * 0.02 + manipulation.size * 0.05))
    }
}
