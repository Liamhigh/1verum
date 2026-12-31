package com.verumomnis.forensic.research

import com.verumomnis.forensic.model.OtsStatus
import java.io.File

enum class ResearchStage(val label: String) {
    PLANNING("Planning queries"),
    SEARCHING("Searching free public sources"),
    FETCHING("Reading and hashing sources"),
    SYNTHESISING("Synthesising on-device"),
    VALIDATING("Checking anchors and neutrality"),
    SEALING("Sealing report PDF (VO-SEAL2)"),
    ANCHORING("Submitting digest to OpenTimestamps"),
    COMPLETE("Sealed report ready"),
    CANCELLED("Research cancelled"),
    FAILED("Research failed")
}

data class ResearchProgress(
    val stage: ResearchStage,
    val detail: String,
    val completedSteps: Int = 0,
    val totalSteps: Int = 7,
    val sourcesFound: Int = 0,
    val sourcesRead: Int = 0
) {
    val fraction: Float get() = if (totalSteps <= 0) 0f else (completedSteps.toFloat() / totalSteps).coerceIn(0f, 1f)
}

data class VaultDocumentInput(
    val fileName: String,
    val sealId: String,
    val sha512: String,
    val pageCount: Int,
    val extractedText: String
)

data class ResearchRequest(
    val question: String,
    val jurisdiction: String = "Global",
    val includeSealedVaultDocs: Boolean = false,
    val vaultDocuments: List<VaultDocumentInput> = emptyList(),
    val userUrls: List<String> = emptyList(),
    val timestampMs: Long = System.currentTimeMillis()
)

data class ResearchPlan(
    val question: String,
    val jurisdiction: String,
    val subquestions: List<String>,
    val queries: List<String>
)

data class SearchHit(
    val provider: String,
    val title: String,
    val url: String,
    val snippet: String,
    val publishedDate: String = "publication date not stated"
)

enum class SourceKind {
    EXTERNAL_WEB,
    SEALED_VAULT_DOC
}

enum class SourceFetchStatus {
    READ_FULL,
    SNIPPET_ONLY,
    PAYWALLED,
    FAILED
}

data class RetrievedSource(
    val sourceId: String,
    val kind: SourceKind,
    val title: String,
    val publisher: String,
    val authorOrRole: String,
    val url: String,
    val publishedDate: String,
    val retrievedUtc: String,
    val retrievedSast: String,
    val sha512: String,
    val locatorNote: String,
    val fullText: String,
    val fetchStatus: SourceFetchStatus,
    val sealId: String? = null
) {
    fun inlineAnchor(locator: String = locatorNote): String = when (kind) {
        SourceKind.EXTERNAL_WEB ->
            "[$sourceId — external web source — $authorOrRole — $publisher, $title — $url — $publishedDate — retrieved $retrievedSast ($retrievedUtc) — $locator]"
        SourceKind.SEALED_VAULT_DOC ->
            "[$sourceId — sealed user document — $title, seal ${sealId ?: "recorded"} — $locator]"
    }
}

data class AnchoredFinding(
    val id: String,
    val statement: String,
    val verbatimQuote: String,
    val sourceId: String,
    val anchorLine: String
)

data class TimelineItem(
    val date: String,
    val event: String,
    val sourceId: String,
    val anchorLine: String
)

data class SourceConflict(
    val topic: String,
    val statementA: String,
    val sourceA: String,
    val statementB: String,
    val sourceB: String
)

data class MethodRecord(
    val subquestions: List<String>,
    val queries: List<String>,
    val providersUsed: List<String>,
    val sourcesFound: Int,
    val sourcesRead: Int,
    val sourcesUnavailable: Int,
    val modelName: String,
    val promptSpec: String = "AI and Forensic Engine Standard v2.0 (seal VO-98209308AC65)"
)

data class DeepResearchReport(
    val reportId: String,
    val question: String,
    val jurisdiction: String,
    val generatedUtc: String,
    val generatedSast: String,
    val summaryPoints: List<String>,
    val method: MethodRecord,
    val findings: List<AnchoredFinding>,
    val timeline: List<TimelineItem>,
    val conflicts: List<SourceConflict>,
    val whatSourcesDoNotShow: List<String>,
    val followUpQuestions: List<String>,
    val externalSources: List<RetrievedSource>,
    val sealedVaultSources: List<RetrievedSource>,
    val neutralityLine: String = DEFAULT_NEUTRALITY_LINE,
    val alibiLockLine: String = DEFAULT_ALIBI_LOCK_LINE
) {
    companion object {
        const val DEFAULT_NEUTRALITY_LINE =
            "This report states what the retrieved external sources and any user-supplied sealed records show. " +
                "Each statement is anchored to its source, URL or seal ID, retrieval date, and locator. " +
                "External web sources are labelled as external and never alter the user's sealed record. " +
                "The report does not accuse, does not assess intent, does not assign scores, and does not issue a verdict."

        const val DEFAULT_ALIBI_LOCK_LINE =
            "Alibi Lock: a seal proves the truth of the record — it fixes this report as an exact byte-for-byte copy " +
                "as it existed at the anchored timestamp, and it can never be changed. Anyone who alters the record can only " +
                "do so afterwards, and the alteration carries a later timestamp and breaks the seal. " +
                "(Source: The Alibi Lock white paper, 15 Dec 2026, seal VO-F7AAA98CE680.)"
    }
}

data class SealedDeepResearchResult(
    val report: DeepResearchReport,
    val sealedPdfFile: File,
    val sealId: String,
    val sha512: String,
    val sealedSha512: String,
    val verifyUrl: String,
    val otsStatus: OtsStatus,
    val otsProofFile: File?,
    val otsMessage: String
) {
    /** Sharing is held until an OpenTimestamps calendar has accepted the digest. */
    val canShareNow: Boolean
        get() = otsStatus == OtsStatus.PENDING || otsStatus == OtsStatus.CONFIRMED
}
