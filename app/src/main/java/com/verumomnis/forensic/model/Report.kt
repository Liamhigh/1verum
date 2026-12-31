package com.verumomnis.forensic.model

import kotlinx.serialization.Serializable

/** A potential legal-significance row derived from an automated screening indicator. */
@Serializable
data class OffenceRow(
    val offence: String,
    val person: String,
    val applicableLaw: List<String>,
    val evidenceAnchor: String,
    val confidence: Confidence
)

/**
 * A reviewable forensic report (Part IX). Every reported indicator is anchored to a
 * person, a page number and an applicable law/statute.
 */
@Serializable
data class ForensicReport(
    val reference: String,
    val title: String,
    val classification: String,
    val createdAt: String,
    val jurisdiction: String,
    val jurisdictionSource: JurisdictionSource? = null,
    val extractedPersons: List<ExtractedPerson> = emptyList(),
    val executiveSummary: String,
    val contradictions: List<Contradiction>,
    val timeline: List<TimelineEvent>,
    val legalFramework: List<String>,
    val offenceMatrix: List<OffenceRow>,
    val financial: FinancialAnalysis? = null,
    val mediaExhibits: List<MediaExhibit> = emptyList(),
    val findingsJsonPath: String = "",
    val extractionCoverage: List<DocumentExtractionCoverage> = emptyList(),
    val seal: SealRecord,
    val body: String,
    val gemmaNarrative: String = "",
    /**
     * Contradictions found by pairing live OJRS judicial research against the sealed
     * evidence (see JudicialPairingService). Advisory, externally-sourced, and — like
     * [gemmaNarrative] — deliberately NOT part of the seal: [seal] is computed over
     * [body] alone, before this section is appended.
     */
    val judicialFindings: List<Contradiction> = emptyList(),
    /** Rendered prose for [judicialFindings], ready to append after [body]. */
    val judicialCrossReferenceSection: String = "",
    /** Source-file and seal provenance (also rendered inside the sealed [body]). */
    val sourceProvenance: List<String> = emptyList(),
    val contractEvidence: List<ContractEvidenceObservation> = emptyList(),
    /** Fifth Edition AI result; released text is included in [body], withheld findings are not. */
    val constitutionalAi: com.verumomnis.forensic.engine.ai.ConstitutionalExtractionResult? = null,
    val constitutionalAiStatus: String = "NOT_RUN",
    /**
     * External web verification of legal authorities (cases and statutes) cited in the
     * bundle or report. Deliberately NOT part of the sealed [body]: external web checks
     * never alter, supplement, or rewrite the sealed evidence record.
     */
    val citationChecks: List<CitationCheckResult> = emptyList(),
    /** Rendered external legal-authority check section, kept outside the sealed [body]. */
    val citationCheckSection: String = ""
)
