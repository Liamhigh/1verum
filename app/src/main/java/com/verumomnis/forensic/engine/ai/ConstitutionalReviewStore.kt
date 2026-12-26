package com.verumomnis.forensic.engine.ai

import com.verumomnis.forensic.crypto.Sha512
import com.verumomnis.forensic.vault.EvidenceVault
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File

/** Append-only, source-bound human review and legal attestation records. */
object ConstitutionalReviewStore {
    private const val filePrefix = "constitutional_human_review_"
    private val json = Json { encodeDefaults = true; ignoreUnknownKeys = false }

    @Serializable
    data class PersistedReview(
        val candidateKey: String,
        val sourceBinding: String,
        val recordedAt: String,
        val review: ReviewResult,
        /** Monotonic decision order; wall-clock timestamps are evidence, not ordering authority. */
        val revision: Long = 0
    )

    /**
     * Bind the exact ordered proposition, not merely two unordered quotations. Derived
     * tamper status/proof and the transport candidate id do not change review identity.
     */
    fun candidateKey(candidate: Candidate): String {
        val semantic = candidate.copy(id = "", tamperStatus = "NOT_CLAIMED", structuralProof = null, tamperSignalNote = "")
        return Sha512.hash(json.encodeToString(Candidate.serializer(), semantic))
    }

    fun sourceBinding(
        candidate: Candidate,
        sourceDocumentSha512: Map<String, String>,
        pageTextSha512: Map<String, String>
    ): String = listOfNotNull(candidate.sideA, candidate.sideB).map { anchor ->
        val documentHash = requireNotNull(sourceDocumentSha512[anchor.documentId])
        val pageKey = "${anchor.documentId}:${anchor.page}"
        val pageHash = requireNotNull(pageTextSha512[pageKey])
        "${anchor.documentId}:${anchor.page}:$documentHash:$pageHash"
    }.distinct().sorted().joinToString("|")

    @Synchronized
    fun save(
        vault: EvidenceVault,
        candidate: Candidate,
        sourceDocumentSha512: Map<String, String>,
        pageTextSha512: Map<String, String>,
        review: ReviewResult,
        recordedAt: String
    ): File {
        require(recordedAt.isNotBlank())
        val key = candidateKey(candidate)
        val binding = sourceBinding(candidate, sourceDocumentSha512, pageTextSha512)
        val nextRevision = readReviews(vault)
            .filter { it.candidateKey == key && it.sourceBinding == binding }
            .maxOfOrNull { it.revision }?.plus(1) ?: 1
        val record = PersistedReview(
            candidateKey = key,
            sourceBinding = binding,
            recordedAt = recordedAt,
            review = review,
            revision = nextRevision
        )
        val identity = Sha512.hash("${record.candidateKey}|${record.sourceBinding}").take(32)
        // Unique retention means a later attestation never rewrites an earlier decision.
        return vault.storeFindingUnique(
            "$filePrefix$identity.json",
            json.encodeToString(record)
        )
    }

    private fun readReviews(vault: EvidenceVault): List<PersistedReview> =
        vault.findings.listFiles { file ->
            file.isFile && file.name.startsWith(filePrefix) && file.extension == "json"
        }.orEmpty().map { file ->
            // Malformed review history must fail closed, not disappear silently.
            json.decodeFromString<PersistedReview>(file.readText())
        }

    class VaultHumanReviewer(
        private val vault: EvidenceVault,
        private val sourceDocumentSha512: Map<String, String>,
        private val pageTextSha512: Map<String, String>
    ) : HumanReviewer {
        override fun review(candidate: Candidate): ReviewResult {
            val key = candidateKey(candidate)
            val binding = runCatching {
                sourceBinding(candidate, sourceDocumentSha512, pageTextSha512)
            }.getOrNull() ?: return MissingHumanReviewer().review(candidate)
            val matching = readReviews(vault).filter {
                it.candidateKey == key && it.sourceBinding == binding
            }
            return matching.maxWithOrNull(
                compareBy<PersistedReview> { it.revision }.thenBy { it.recordedAt }
            )?.review ?: MissingHumanReviewer().review(candidate)
        }
    }
}
