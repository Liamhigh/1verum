package com.verumomnis.forensic.engine

import com.verumomnis.forensic.model.Confidence
import com.verumomnis.forensic.model.Contradiction
import com.verumomnis.forensic.model.ContradictionCategory
import com.verumomnis.forensic.model.ContradictionClaim
import com.verumomnis.forensic.model.ContradictionType
import com.verumomnis.forensic.model.Severity
import com.verumomnis.forensic.model.StatementType
import java.time.Instant
import java.util.Locale

/**
 * B1 Contradiction Brain (build spec Section 9). Extracts statements, groups them
 * by subject, and flags opposing statements as contradictions — anchored to a
 * person, page and statute, severity-scored, and categorised into the 7 canonical
 * categories. Also runs a set of explicit high-signal rules. Fully deterministic.
 */
object ContradictionExtractor {

    private data class ExplicitRule(
        val patternA: Regex,
        val patternB: Regex,
        val category: ContradictionCategory,
        val type: ContradictionType,
        val severity: Severity,
        val legalSignificance: String
    )

    private val EXPLICIT_RULES = listOf(
        ExplicitRule(
            Regex("""(deal|transaction)\s+(fell\s+through|did\s+not\s+proceed|collapsed)""", RegexOption.IGNORE_CASE),
            Regex("""(proceeded|went\s+ahead|completed|finalised|finalized)\s+(with\s+)?(the\s+)?(deal|transaction|export)""", RegexOption.IGNORE_CASE),
            ContradictionCategory.CONTRACT_VALIDITY, ContradictionType.IMPLIED_CONTRADICTION, Severity.CRITICAL,
            "The extracted statements differ on whether the transaction proceeded; this is an automated indicator, not a finding of intent."
        ),
        ExplicitRule(
            Regex("""never\s+received\s+(any\s+)?payment|no\s+payment\s+was\s+(made|outstanding)""", RegexOption.IGNORE_CASE),
            Regex("""payment\s+(was\s+)?(made|received|transferred|paid)|paid\s+r""", RegexOption.IGNORE_CASE),
            ContradictionCategory.COMPENSATION, ContradictionType.DIRECT_NEGATION, Severity.VERY_HIGH,
            "The extracted statements differ on whether payment occurred; this is an automated indicator, not a finding of concealment."
        ),
        ExplicitRule(
            Regex("""no\s+(knowledge|awareness)\s+of""", RegexOption.IGNORE_CASE),
            Regex("""(was\s+)?(aware|informed|notified|knew)\s+(of|about)""", RegexOption.IGNORE_CASE),
            ContradictionCategory.PERJURY, ContradictionType.DIRECT_NEGATION, Severity.HIGH,
            "The extracted statements differ about knowledge or awareness; context requires human review."
        )
    )

    fun extract(documents: List<EvidenceDocument>, now: Instant): List<Contradiction> {
        // Read once: splitting a long bundle into statements is the slowest part on a phone.
        val statements = EntityExtractor.statements(documents)
        val raw = mutableListOf<Contradiction>()
        raw += explicitContradictions(documents, statements, now)
        raw += subjectContradictions(statements, now)
        raw += deniedExistence(documents, now)
        raw += signatureConflicts(documents, now)

        // Deterministic de-duplication by claim text pair, then stable ordering by
        // severity (CRITICAL first) and re-number the IDs.
        val seen = HashSet<String>()
        val deduped = raw.filter { c ->
            val key = (c.claimA.text + "||" + c.claimB.text).lowercase(Locale.ROOT)
            val rev = (c.claimB.text + "||" + c.claimA.text).lowercase(Locale.ROOT)
            if (seen.contains(key) || seen.contains(rev)) false else { seen.add(key); true }
        }
        return deduped
            .sortedBy { it.severity.ordinal }
            .mapIndexed { i, c -> c.copy(contradictionId = "C-%03d".format(i + 1)) }
    }

    // ---- Explicit rules ----

    private fun explicitContradictions(
        documents: List<EvidenceDocument>, statements: List<Statement>, now: Instant
    ): List<Contradiction> {
        val results = mutableListOf<Contradiction>()
        val asserted = statements.filter { EvidenceTextQuality.isAssertedProposition(it.text) }
        for (rule in EXPLICIT_RULES) {
            val matchesA = matchingStatements(documents, asserted, rule.patternA)
            val matchesB = matchingStatements(documents, asserted, rule.patternB)
            val pair = matchesA.asSequence().flatMap { a ->
                matchesB.asSequence().map { b -> a to b }
            }.firstOrNull { (a, b) ->
                !(a.docIndex == b.docIndex && a.page == b.page && a.line == b.line) &&
                    EvidenceTextQuality.hasOpposingProposition(a.text, b.text)
            } ?: continue
            val (a, b) = pair
            val respondent = EntityExtractor.authorOfClaim(b.doc, b.text, b.page, b.line)
                ?: EntityExtractor.authorOfClaim(a.doc, a.text, a.page, a.line) ?: "Unidentified person"
            results += Contradiction(
                contradictionId = "C-000",
                brainSource = "B1-ContradictionBrain",
                category = rule.category,
                type = rule.type,
                respondent = respondent,
                claimA = a.toClaim(StatementType.CLAIM),
                claimB = b.toClaim(StatementType.CLAIM),
                severity = rule.severity,
                description = "${a.text.trim()} ↔ ${b.text.trim()}",
                legalSignificance = rule.legalSignificance,
                applicableLaw = emptyList(),
                confidence = Confidence.VERY_HIGH,
                patternIndicator = false,
                timestamp = now.toString()
            )
        }
        return results
    }

    private data class LineHit(val docIndex: Int, val doc: EvidenceDocument, val page: Int, val line: Int, val text: String) {
        fun toClaim(type: StatementType) = ContradictionClaim(
            text = text.trim(), source = doc.fileName, evidenceId = doc.evidenceId,
            page = page, line = line, sha512 = doc.sha512, statementType = type
        )
    }

    private fun matchingStatements(
        documents: List<EvidenceDocument>, asserted: List<Statement>, pattern: Regex
    ): List<LineHit> =
        asserted.filter { pattern.containsMatchIn(it.text) }.map { statement ->
                LineHit(
                    documents.indexOfFirst { it.evidenceId == statement.doc.evidenceId },
                    statement.doc, statement.page, statement.line, statement.text
                )
        }

    // ---- "No such thing ever existed" beside a passage that treats it as real ----

    private fun deniedExistence(documents: List<EvidenceDocument>, now: Instant): List<Contradiction> =
        DeniedExistence.pairs(documents).map { (denial, other) ->
            passagePair(denial, other,
                SubjectClassifier.subjectOf(denial.text).takeIf { it != ContradictionCategory.OTHER } ?: ContradictionCategory.CONTRACT_VALIDITY,
                "One passage says this did not exist and the other speaks of it as existing; this is an automated indicator, and the context requires human review.", now)
        }

    // ---- "Signed by the parties" beside "never countersigned" ----

    private fun signatureConflicts(documents: List<EvidenceDocument>, now: Instant): List<Contradiction> =
        SignatureConflict.pairs(documents).map { (signed, missing) ->
            passagePair(missing, signed, ContradictionCategory.SIGNATURE_STATUS,
                "One passage says the parties signed this document and the other says a signature is missing; this is an automated indicator. Compare both with the document's own signature page and the signed original.", now)
        }

    private fun passagePair(
        denial: DeniedExistence.Passage, other: DeniedExistence.Passage, category: ContradictionCategory, significance: String, now: Instant
    ): Contradiction {
        fun claim(passage: DeniedExistence.Passage, type: StatementType) = ContradictionClaim(
            text = passage.text, source = passage.doc.fileName, evidenceId = passage.doc.evidenceId,
            page = passage.page, line = passage.line, sha512 = passage.doc.sha512, statementType = type
        )
        return Contradiction(
            contradictionId = "C-000",
            brainSource = "B1-ContradictionBrain",
            category = category,
            type = ContradictionType.DIRECT_NEGATION,
            respondent = "Unidentified person",
            claimA = claim(denial, StatementType.DENIAL),
            claimB = claim(other, StatementType.CLAIM),
            severity = Severity.HIGH,
            description = "${denial.text} ↔ ${other.text}",
            legalSignificance = significance,
            applicableLaw = emptyList(),
            confidence = Confidence.HIGH,
            patternIndicator = false,
            timestamp = now.toString()
        )
    }

    // ---- Subject-based statement pairing ----

    private fun subjectContradictions(allStatements: List<Statement>, now: Instant): List<Contradiction> {
        val statements = allStatements
            .filter { it.subject != ContradictionCategory.OTHER && it.polarity != 0 }
        val bySubject = statements.groupBy { it.subject }
        val results = mutableListOf<Contradiction>()

        for ((subject, group) in bySubject) {
            val negatives = group.filter { it.polarity < 0 }
            val positives = group.filter { it.polarity > 0 }
            for (neg in negatives) {
                for (pos in positives) {
                    if (neg.page == pos.page && neg.line == pos.line && neg.doc.evidenceId == pos.doc.evidenceId) continue
                    if (!EvidenceTextQuality.hasOpposingProposition(neg.text, pos.text)) continue
                    val severity = severity(neg, pos)
                    val type = contradictionType(neg, pos)
                    val respondent = EntityExtractor.authorOfClaim(pos.doc, pos.text, pos.page, pos.line)
                        ?: EntityExtractor.authorOfClaim(neg.doc, neg.text, neg.page, neg.line) ?: "Unidentified person"
                    results += Contradiction(
                        contradictionId = "C-000",
                        brainSource = "B1-ContradictionBrain",
                        category = subject,
                        type = type,
                        respondent = respondent,
                        claimA = ContradictionClaim(neg.text, neg.doc.fileName, neg.doc.evidenceId, neg.page, neg.line, neg.doc.sha512, neg.statementType),
                        claimB = ContradictionClaim(pos.text, pos.doc.fileName, pos.doc.evidenceId, pos.page, pos.line, pos.doc.sha512, pos.statementType),
                        severity = severity,
                        description = legalSignificanceFor(subject),
                        legalSignificance = legalSignificanceFor(subject),
                        applicableLaw = emptyList(),
                        confidence = if (severity == Severity.CRITICAL) Confidence.VERY_HIGH else Confidence.HIGH,
                        patternIndicator = supportsRacketeering(neg, pos),
                        timestamp = now.toString()
                    )
                }
            }
        }
        return results
    }

    /** Severity scoring (build spec Section 9.3). */
    private fun severity(a: Statement, b: Statement): Severity {
        var score = 0
        if (a.statementType == StatementType.SWORN_STATEMENT || b.statementType == StatementType.SWORN_STATEMENT) score += 40
        if (a.statementType == StatementType.CONTEMPORANEOUS || b.statementType == StatementType.CONTEMPORANEOUS) score += 30
        if (involvesFinancial(a, b)) score += 20
        if (involvesBlankSignature(a, b)) score += 25
        if (supportsRacketeering(a, b)) score += 15
        return when {
            score >= 70 -> Severity.CRITICAL
            score >= 55 -> Severity.VERY_HIGH
            score >= 40 -> Severity.HIGH
            score >= 25 -> Severity.MODERATE
            else -> Severity.LOW
        }
    }

    private fun contradictionType(a: Statement, b: Statement): ContradictionType {
        val actionWords = Regex("""paid|collected|demanded|signed|accepted|proceeded|escalated|removed""", RegexOption.IGNORE_CASE)
        val eitherAction = actionWords.containsMatchIn(a.text) || actionWords.containsMatchIn(b.text) ||
            a.statementType == StatementType.DEMAND || b.statementType == StatementType.DEMAND
        return when {
            eitherAction -> ContradictionType.ACTION_VS_WORDS
            kotlin.math.abs(a.polarity) == 1 && kotlin.math.abs(b.polarity) == 1 -> ContradictionType.DIRECT_NEGATION
            else -> ContradictionType.IMPLIED_CONTRADICTION
        }
    }

    private fun involvesFinancial(a: Statement, b: Statement): Boolean {
        val r = Regex("""\br\s?\d|fee|payment|deposit|rent|million""", RegexOption.IGNORE_CASE)
        return r.containsMatchIn(a.text) || r.containsMatchIn(b.text)
    }

    private fun involvesBlankSignature(a: Statement, b: Statement): Boolean {
        val r = Regex("""blank|countersign|unsigned|not signed|never signed""", RegexOption.IGNORE_CASE)
        return r.containsMatchIn(a.text) || r.containsMatchIn(b.text)
    }

    private fun supportsRacketeering(a: Statement, b: Statement): Boolean {
        val r = Regex("""racketeer|pattern|five-step|enterprise""", RegexOption.IGNORE_CASE)
        return r.containsMatchIn(a.text) || r.containsMatchIn(b.text)
    }

    private fun legalSignificanceFor(subject: ContradictionCategory): String = when (subject) {
        ContradictionCategory.GOODWILL_VALUE -> "Denial of compensable goodwill contradicted by conduct treating goodwill as a valuable asset."
        ContradictionCategory.CONTRACT_VALIDITY -> "Reliance on contract terms while denying the contract's existence or validity."
        ContradictionCategory.SIGNATURE_STATUS -> "Document presented as binding despite a missing or blank signature."
        ContradictionCategory.SECTION_12B -> "Asserted PPA compliance without the mandatory Section 12B arbitration referral."
        ContradictionCategory.COMPENSATION -> "Simultaneous denial of compensable value and demand for payment for that value."
        ContradictionCategory.PERJURY -> "Sworn statement to court contradicted by sealed contemporaneous evidence."
        ContradictionCategory.COERCION -> "Narrative of consent contradicted by a contemporaneous record of duress or isolation."
        ContradictionCategory.OTHER -> "Material contradiction between two statements."
    }

}
