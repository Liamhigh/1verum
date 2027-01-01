package com.verumomnis.forensic.engine.ai

import kotlinx.serialization.Serializable
import kotlinx.serialization.Transient

/** Legal track separation (Hybrid Protocol v2, §10): civil and criminal tracks never mix. */
object LegalTrack {
    const val CIVIL = "CIVIL"
    const val CRIMINAL = "CRIMINAL"
    fun isValid(value: String): Boolean = value == CIVIL || value == CRIMINAL
}

/** The exact governing text supplied to the model before any sealed source text. */
@Serializable
data class ConstitutionSnapshot(
    val version: String,
    val text: String,
    val sha512: String
)

@Serializable
data class Anchor(
    val documentId: String,
    val page: Int,
    val quote: String
)

@Serializable
data class RawSide(
    val actor: String,
    val anchor: Anchor
)

/** AI proposals never contain structural proof or self-granted legal verification. */
@Serializable
data class AllegedTampering(
    val anomalyType: String,
    val description: String
)

@Serializable
data class LegalProposal(
    val citation: String,
    val section: String = "",
    val jurisdiction: String = "",
    val authoritativeUrl: String = ""
)

/**
 * AI extraction output (Hybrid Protocol v2). Every new field has a default so strict
 * JSON decoding never forces an invented value (§08: never invent a field).
 */
@Serializable
data class RawCandidate(
    val id: String,
    val title: String,
    /** D = documentary, I = inference, E = extraction/integrity observation. */
    val classification: String,
    val sideA: RawSide,
    /** Null for a material single-source finding; present for a paired candidate. */
    val sideB: RawSide? = null,
    /** A standalone finding's material proposition, or the paired conflict / "These cannot both be true because ..." sentence. */
    val contradiction: String,
    val allegedTampering: AllegedTampering? = null,
    val legalProposals: List<LegalProposal> = emptyList(),
    val track: String? = null,
    /** CONTRADICTION, FINDING or BACKGROUND_CLAUSE (blank = engine infers from sideB). */
    val entryType: String = "",
    /** Why a paired entry is held as [I] context when both quotes can be true (§06). */
    val reconciliationReason: String = "",
    val documentType: String = "",
    val recipient: String = "",
    val subject: String = "",
    val clause: String = "",
    val anchorDate: String = ""
)

@Serializable
data class SealedPageText(
    val page: Int,
    val text: String,
    val textSha512: String
)

@Serializable
data class ExtractionGap(
    val page: Int,
    val reason: String
)

@Serializable
data class SealedDocumentInput(
    val id: String,
    val title: String,
    val sealId: String,
    val originalSha512: String,
    val pages: List<SealedPageText>,
    val gaps: List<ExtractionGap> = emptyList(),
    @Transient val originalBytes: ByteArray = ByteArray(0),
    val track: String = LegalTrack.CIVIL,
    /** True only when a real OpenTimestamps (.ots) receipt exists for this document (§03, §10). */
    val hasOtsReceipt: Boolean = false
)

@Serializable
data class SealedDocumentInspection(
    val id: String,
    val originalSha512: String,
    @Transient val originalBytes: ByteArray = ByteArray(0)
)

@Serializable
data class StructuralProof(
    val inspector: String,
    val inspectedAt: String,
    val method: String,
    val reasons: List<String>,
    val proofSha512: String
)

@Serializable
data class SourceWindow(
    val documentId: String,
    val page: Int,
    val startOffset: Int,
    val endOffset: Int,
    val text: String
)

@Serializable
data class ExtractionRequest(
    val constitution: ConstitutionSnapshot,
    val instruction: String,
    val document: SealedDocumentInput,
    val window: SourceWindow,
    /** Present for cross-window/page/document comparisons and two-sided antithesis. */
    val comparisonDocument: SealedDocumentInput? = null,
    val comparisonWindow: SourceWindow? = null
) {
    init {
        require((comparisonDocument == null) == (comparisonWindow == null)) {
            "Comparison document and window must be supplied together."
        }
    }
}

@Serializable
data class ModelExtractionBatch(
    val candidates: List<RawCandidate> = emptyList(),
    val rawResponseSha512: String = "",
    val failure: String? = null,
    val missingDocuments: List<String> = emptyList(),
    /** The AI's paralegal reading of the bundle; the engine adds nothing to it (§09). */
    val executiveSynthesis: String = "",
    /** The answer reached its length limit. [candidates] holds the entries that were complete. */
    val cutShort: Boolean = false
)

@Serializable
data class AntithesisResult(
    val verdict: String,
    val reasons: List<String>,
    val rawResponseSha512: String = "",
    val failure: String? = null
)

/** Human-supplied authority, checked for completeness again at release. */
@Serializable
data class VerifiedLegalReference(
    val citation: String,
    val section: String,
    val jurisdiction: String,
    val authoritativeUrl: String,
    val verifiedBy: String,
    val verifiedAt: String
)

@Serializable
data class ReviewResult(
    val verdict: String,
    val reasons: List<String>,
    val reviewer: String,
    val reviewedAt: String,
    val legalReferences: List<VerifiedLegalReference> = emptyList(),
    val legallyMaterial: Boolean = false
)

interface ConstitutionalAiModel {
    val modelId: String

    /**
     * False: the model reads and quotes single pages and is asked for no judgement. It compares no
     * pages and does not [attack] what it found; the engine's own checks do the comparing.
     */
    val judges: Boolean get() = true
    fun extract(request: ExtractionRequest): ModelExtractionBatch
    fun attack(candidate: Candidate, request: ExtractionRequest): AntithesisResult
}

interface HumanReviewer {
    fun review(candidate: Candidate): ReviewResult
}

interface StructuralInspector {
    fun inspect(document: SealedDocumentInspection, claim: AllegedTampering): StructuralProof?
}

@Serializable
data class ResolvedAnchor(
    val documentId: String,
    val page: Int,
    val sourceText: String,
    val startOffset: Int,
    val endOffset: Int,
    val quoteSha512: String,
    val matchMethod: String,
    /** Page originally cited by the AI; equals [page] unless cross-page relocation applied (§07). */
    val citedPage: Int = 0,
    val pageCorrectionNote: String = "",
    val continuationNote: String = ""
)

@Serializable
data class Candidate(
    val id: String,
    val title: String,
    val classification: String,
    val actorA: String,
    /** Null for a material single-source finding; present for a paired contradiction. */
    val actorB: String? = null,
    val sideA: ResolvedAnchor,
    val sideB: ResolvedAnchor? = null,
    /** A standalone finding's material proposition, or the conflict for a paired candidate. */
    val contradiction: String,
    val allegedTampering: AllegedTampering? = null,
    val tamperStatus: String = "NOT_CLAIMED",
    val structuralProof: StructuralProof? = null,
    val legalProposals: List<LegalProposal> = emptyList(),
    val track: String = LegalTrack.CIVIL,
    val tamperSignalNote: String = "",
    val entryType: String = "FINDING",
    /** True when B negates A is stated explicitly as "cannot both be true because ..." (§06). */
    val dTestPassed: Boolean = false,
    val reconciliationReason: String = "",
    /** False when an unsupported proposition line was removed and logged (§07). */
    val propositionVerified: Boolean = true,
    val sideBRemovedReason: String = "",
    val documentType: String = "",
    val recipient: String = "",
    val subject: String = "",
    val clause: String = "",
    val anchorDate: String = ""
)

@Serializable
data class IndependentReviewRecord(
    val verdict: String,
    val reasons: List<String>,
    val reviewer: String,
    val reviewedAt: String,
    val legalReferences: List<VerifiedLegalReference> = emptyList(),
    val legallyMaterial: Boolean = false
)

@Serializable
data class TripleVerificationRecord(
    val thesis: String,
    val antithesis: String,
    val independentReview: String,
    val synthesis: String,
    val consensus: String,
    val antithesisReasons: List<String> = emptyList()
)

@Serializable
data class FindingStates(
    val engineState: String,
    val constitutionalState: String,
    val materialityState: String
)

@Serializable
data class Finding(
    val candidate: Candidate,
    val antithesis: AntithesisResult,
    val review: IndependentReviewRecord?,
    val verification: TripleVerificationRecord,
    val disclosedSignal: Boolean = false,
    val states: FindingStates = FindingStates("", "", ""),
    /** "D" for verified two-sided contradictions; "I" for context entries (never cut, §06/§07). */
    val contextTier: String = "D",
    val contextReason: String = "",
    val publicId: String = "",
    val placement: String = "",
    val whyMaterial: String = ""
)

@Serializable
data class RejectionRecord(
    val candidateId: String,
    val title: String,
    val stage: String,
    val reason: String,
    val citedPages: List<Int> = emptyList(),
    val citedQuotes: List<String> = emptyList()
)

/** A finding kept and flagged because its primary quotation could not be relocated (§07). */
@Serializable
data class RetainedFlaggedFinding(
    val candidateId: String,
    val title: String,
    val originalClassification: String,
    val tier: String = "I",
    val proposition: String,
    val actorA: String,
    val actorB: String? = null,
    val citedPageA: Int,
    val citedPageB: Int? = null,
    val track: String,
    val reason: String,
    val removedLines: List<String> = emptyList()
)

@Serializable
data class ReleaseCheck(
    val name: String,
    val passed: Boolean,
    val detail: String
)

@Serializable
data class ReleaseAuthorization(
    val authorized: Boolean,
    val checks: List<ReleaseCheck>,
    val reportPrefixSha512: String,
    val completeReportSha512: String,
    val withholdingReasons: List<String> = emptyList()
)

@Serializable
data class DecisionTrailRecord(
    val candidateKey: String,
    val title: String,
    val track: String,
    val gateA: String,
    val tamperStatus: String,
    val antithesisVerdict: String,
    val antithesisResponseSha512: String,
    val reviewVerdict: String,
    val reviewReviewer: String,
    val reviewTimestamp: String,
    val consensus: String,
    val constitutionalState: String,
    val materialityState: String
)

@Serializable
data class ChronologyEntry(
    val dateText: String,
    val sortKey: String,
    val actor: String,
    val documentId: String,
    val page: Int,
    val quote: String,
    val quoteSha512: String,
    val constitutionalState: String
)

@Serializable
data class RunManifest(
    val constitutionSha512: String,
    val corpusSha512: String,
    val modelId: String,
    val extractionInstruction: String,
    val sourceDocumentSha512: Map<String, String>,
    val pageTextSha512: Map<String, String>,
    val modelResponseSha512: List<String>,
    val rawCandidateCount: Int,
    val findings: List<Finding>,
    val rejections: List<RejectionRecord>,
    val coverageWarnings: List<String>,
    val reportPrefixSha512: String = "",
    val completeReportSha512: String = "",
    val constitutionVersion: String = "8.0",
    val track: String = LegalTrack.CIVIL,
    val sourceSealIds: Map<String, String> = emptyMap(),
    val decisionTrail: List<DecisionTrailRecord> = emptyList(),
    val decisionTrailSha512: String = "",
    val chronology: List<ChronologyEntry> = emptyList(),
    val protocolSealId: String = "VO-33126E9986AC",
    val protocolVersion: String = "3-4",
    val anchoringStatus: String = "Anchoring: not performed",
    val retainedFlagged: List<RetainedFlaggedFinding> = emptyList(),
    val missingDocuments: List<String> = emptyList(),
    val executiveSynthesis: String = "",
    /** Raw candidates excluded at Gate A structural checks or deduplicated (each in rejections). */
    val excludedCandidateCount: Int = 0,
    val ledgerSha512: String = "",
    val preparedAtIso: String = "",
    val sealedAtIso: String = "",
    val dateLine: String = "",
    val reportSealId: String = "",
    val ledgerSealId: String = "",
    val pagesExamined: Int = 0,
    val reconciliationStatement: String = ""
)

@Serializable
data class ConstitutionalExtractionResult(
    val status: String,
    val manifest: RunManifest,
    /**
     * The Report (Hybrid Protocol v2 §09): short, readable, always populated and ending
     * with the court-verdict line. `release.authorized` states whether the release gate
     * opened; human review status is disclosed, never used to blank the readable report.
     */
    val releasedReport: String,
    val release: ReleaseAuthorization,
    val withholdingReasons: List<String>,
    /** The Ledger: sealed complete record keeping every finding, entry and line (§09). */
    val ledgerReport: String = ""
)

class MissingHumanReviewer : HumanReviewer {
    override fun review(candidate: Candidate): ReviewResult = ReviewResult(
        verdict = "INSUFFICIENT",
        reasons = emptyList(),
        reviewer = "",
        reviewedAt = "",
        legalReferences = emptyList()
    )
}

class NoStructuralInspector : StructuralInspector {
    override fun inspect(
        document: SealedDocumentInspection,
        claim: AllegedTampering
    ): StructuralProof? = null
}
