package com.verumomnis.forensic.engine.contradiction

import com.verumomnis.forensic.engine.EvidenceTextQuality
import com.verumomnis.forensic.engine.rx
import com.verumomnis.forensic.engine.SourceStatements
import java.security.MessageDigest

/**
 * Claim Extractor — v5.2.9.
 * Extracts evidence atoms from text, then converts to Claims
 * with subject/actor/statement-type detection.
 */
object ClaimExtractor {

    private val SUBJECT_KEYWORDS = mapOf(
        "GOODWILL_VALUE" to listOf("goodwill", "brand fee", "entrenched value"),
        "CONTRACT_VALIDITY" to listOf("contract", "agreement", "binding", "countersign", "lease", "deal", "transaction"),
        "SIGNATURE_STATUS" to listOf("signature", "signed", "blank", "unsigned"),
        "SECTION_12B" to listOf("section 12B", "arbitration", "referral", "Business Zone"),
        "COMPENSATION" to listOf("fee", "payment", "rent", "compensation", "deposit"),
        "PERJURY" to listOf("perjury", "Constitutional Court", "sworn", "CCT", "affidavit"),
        "COERCION" to listOf("coerce", "threat", "intimidate", "suppress", "silence"),
        "RACKETEERING" to listOf("pattern", "systematic", "multiple victims", "scheme")
    )

    /** Extract evidence atoms from text content — no file I/O. */
    fun extractFromText(text: String, sourceName: String, injectedTs: Long? = null): List<EngineEvidenceAtom> {
        val md = MessageDigest.getInstance("SHA-512")
        return SourceStatements.spans(text)
            .map { span ->
                val line = span.text
                EngineEvidenceAtom(
                    artifactHash = md.digest(line.toByteArray()).joinToString("") { "%02x".format(it) },
                    pageNumber = 0,
                    lineNumber = span.line,
                    timestamp = injectedTs,
                    sourcePath = sourceName,
                    content = line,
                    fileType = EngineFileType.TXT
                )
            }
            .toList()
    }

    /** Hash a corpus of evidence texts for blockchain anchoring. */
    fun hashCorpus(texts: List<String>): String {
        val md = MessageDigest.getInstance("SHA-512")
        for (t in texts) md.update(t.toByteArray())
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    /** Convert EvidenceAtoms to Claims with subject/actor/statement-type detection. */
    fun extractClaims(atoms: List<EngineEvidenceAtom>, caseConfig: CaseConfig? = null): List<EngineClaim> {
        return atoms.filter { EvidenceTextQuality.isUsableClaim(it.content) }.mapIndexed { i, atom ->
            val subject = detectSubject(atom.content, caseConfig)
            val actor = detectActor(atom.content)
            EngineClaim(
                id = "claim-${i + 1}",
                subject = subject,
                predicate = "states",
                value = atom.content,
                actor = actor,
                date = atom.timestamp,
                sourceType = detectStatementType(atom.content),
                sourceLocation = "${atom.sourcePath} p.${atom.pageNumber} line ${atom.lineNumber}",
                documentId = atom.sourcePath,
                sha512Hash = atom.artifactHash,
                pageNumber = atom.pageNumber
            )
        }
    }

    private fun detectSubject(text: String, caseConfig: CaseConfig?): String {
        val lower = text.lowercase()
        // Case config overrides
        caseConfig?.legalSubjects?.forEach { (subj, keywords) ->
            if (keywords.any { lower.contains(it.lowercase()) }) return subj.uppercase().replace(" ", "_")
        }
        // Default keyword detection
        SUBJECT_KEYWORDS.forEach { (subj, keywords) ->
            if (keywords.any { lower.contains(it.lowercase()) }) return subj
        }
        return "OTHER"
    }

    private fun detectActor(text: String): String {
        // A case-configuration name appearing anywhere in a sentence is a mention,
        // not a speaker. In particular, "your court, Morgan" addresses Morgan.
        val inlineSender = rx(
            """^\s*(?i:From)\s*:\s*([A-Z][\p{L}'’.-]+(?:[ \t]+[A-Z][\p{L}'’.-]+){0,3})\.\s+(?i:I|we)\s+(?i:deny|admit|confirm|state|acknowledge)\b"""
        ).find(text)
        if (inlineSender != null) return inlineSender.groupValues[1].trim().trimEnd('.')
        val attribution = rx(
            """^\s*(?:[-•]\s*)?(?:(?i:On)\s+\d{1,2}\s+[A-Za-z]+\s+\d{4}\s+)?([A-Z][\p{L}'’.-]+(?:[ \t]+[A-Z][\p{L}'’.-]+){0,3})\s+(?i:states|stated|says|said|denies|denied|admits|admitted|confirms|confirmed|testified|wrote|alleges|alleged|demanded|demands|requested|requests|paid|collected|required|requires)\b"""
        ).find(text)
        if (attribution != null) return attribution.groupValues[1]
        return "UNKNOWN"
    }

    private fun detectStatementType(text: String): EngineStatementType {
        val lower = text.lowercase()
        return when {
            rx("""\b(?:court|judgment)\s+(?:held|found|ordered|ruled|records|states)\b|\btestified\s+(?:in|before)\s+(?:the\s+)?court\b""")
                .containsMatchIn(lower) ->
                EngineStatementType.JUDICIAL_RECORD
            lower.contains("sworn") || lower.contains("affidavit") || lower.contains("under oath") ->
                EngineStatementType.SWORN_STATEMENT
            lower.contains("admit") || lower.contains("confess") -> EngineStatementType.ADMISSION
            lower.contains("deny") || lower.contains("reject") || lower.contains("false") ->
                EngineStatementType.DENIAL
            lower.contains("demand") || lower.contains("require") -> EngineStatementType.DEMAND
            lower.contains("promise") || lower.contains("guarantee") -> EngineStatementType.PROMISE
            lower.contains("threat") || lower.contains("intimidate") -> EngineStatementType.THREAT
            lower.contains("clause") || lower.contains("section") || lower.contains("agreement") ->
                EngineStatementType.CONTRACT_CLAUSE
            else -> EngineStatementType.CLAIM
        }
    }
}
