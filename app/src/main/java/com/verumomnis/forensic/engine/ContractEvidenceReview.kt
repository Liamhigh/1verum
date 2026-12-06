package com.verumomnis.forensic.engine

import com.verumomnis.forensic.model.ContradictionClaim
import com.verumomnis.forensic.model.ContractEvidenceObservation

/**
 * Surface source clauses even when they do not contradict another proposition.
 * These records never add severity, council votes or adverse legal hypotheses.
 */
object ContractEvidenceReview {
    private data class Rule(val label: String, val pattern: Regex, val limitation: String)
    private val rules = listOf(
        Rule("Fee obligation",
            Regex("""\b(?:fee payable|shall pay|must be paid|initial franchise fee|against payment of an agreed figure)\b""", RegexOption.IGNORE_CASE),
            "An obligation or quoted fee is not proof that money was paid or that it priced goodwill."),
        Rule("Goodwill entitlement restriction",
            Regex("""\b(?:not be entitled to goodwill|no compensable goodwill|goodwill has no value)\b""", RegexOption.IGNORE_CASE),
            "Review the exact asset, parties and time restriction; a restriction at expiry does not contradict a right during the term."),
        Rule("Continuation after expiry",
            Regex("""\b(?:after expiration|after expiry)\b[\s\S]{0,300}\b(?:will|shall) continue\b""", RegexOption.IGNORE_CASE),
            "Continuation may depend on consent and notice. A fixed expiry date alone does not disprove a holding-over clause."),
        Rule("Asserted franchise expiry",
            Regex("""\bfranchise agreement\s+(?:(?:and the lease agreement\s+)?both\s+)?terminated\b""", RegexOption.IGNORE_CASE),
            "This is a source assertion, not a court finding. Compare the continuation clause, consent, subsequent trading and notices for the same agreement."),
        Rule("Consensual holding-over account",
            Regex("""\btacit relocation\b|\bwith the consent\b[\s\S]{0,200}\bremained in occupation\b""", RegexOption.IGNORE_CASE),
            "Consent to occupation and rent is relevant context, not automatic proof of consent to continue a franchise; distinguish lease and franchise rights."),
        Rule("Business valuation or allocation",
            Regex("""\b(?:value of the franchised business shall|price a willing|percentage of the value)\b""", RegexOption.IGNORE_CASE),
            "A conditional sale-value allocation does not establish entitlement to goodwill compensation at expiry.")
    )

    fun collect(documents: List<EvidenceDocument>): List<ContractEvidenceObservation> {
        val seen = mutableSetOf<String>()
        return EntityExtractor.statements(documents).mapNotNull { statement ->
            if (!EvidenceTextQuality.isUsableClaim(statement.text)) return@mapNotNull null
            val rule = rules.firstOrNull { it.pattern.containsMatchIn(statement.text) } ?: return@mapNotNull null
            val key = "${statement.doc.evidenceId}:${rule.label}:${EvidenceTextQuality.comparisonKey(statement.text)}"
            if (!seen.add(key)) return@mapNotNull null
            ContractEvidenceObservation(
                label = rule.label,
                source = ContradictionClaim(
                    statement.text, statement.doc.fileName, statement.doc.evidenceId,
                    statement.page, statement.line, statement.doc.sha512, statement.statementType
                ),
                limitation = rule.limitation + if (
                    !Regex("""[.!?;]["'”’]?$""").containsMatchIn(statement.text.trim())
                ) " Extracted wording may be incomplete; read the original page and adjoining clauses." else ""
            )
        }
    }
}
