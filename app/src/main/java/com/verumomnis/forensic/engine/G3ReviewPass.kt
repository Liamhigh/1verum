package com.verumomnis.forensic.engine

import com.verumomnis.forensic.crypto.Sha512
import com.verumomnis.forensic.engine.ai.AiRunControl
import com.verumomnis.forensic.engine.ai.Candidate
import com.verumomnis.forensic.engine.ai.ConstitutionSnapshot
import com.verumomnis.forensic.engine.ai.ConstitutionalExtractionEngine
import com.verumomnis.forensic.engine.ai.ConstitutionalExtractionResult
import com.verumomnis.forensic.engine.ai.ExtractionGap
import com.verumomnis.forensic.engine.ai.GemmaConstitutionalAiModel
import com.verumomnis.forensic.engine.ai.HumanReviewer
import com.verumomnis.forensic.engine.ai.LegalTrack
import com.verumomnis.forensic.engine.ai.MissingHumanReviewer
import com.verumomnis.forensic.engine.ai.NoStructuralInspector
import com.verumomnis.forensic.engine.ai.SealedDocumentInput
import com.verumomnis.forensic.engine.ai.SealedPageText
import com.verumomnis.forensic.engine.ai.StructuralInspector
import com.verumomnis.forensic.engine.ai.UnlimitedAiRun
import com.verumomnis.forensic.engine.contradiction.G3CandidateRegistry
import com.verumomnis.forensic.llm.Gemma3Runtime
import com.verumomnis.forensic.llm.Gemma3RuntimeProvider
import com.verumomnis.forensic.model.DocumentExtractionCoverage
import com.verumomnis.forensic.model.ForensicFindings
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.time.Instant

/**
 * Fifth Edition AI-first sealed-source extraction. G3 is a legacy pipeline name,
 * not a claim that Gemma 3 is the active model. Legacy candidate promotion is not used.
 */
object G3ReviewPass {
    data class ReviewOutcome(
        val registry: G3CandidateRegistry,
        val candidateRecords: List<FindingsJsonEmitter.FindingsJsonRecord> = emptyList(),
        val constitutionalResult: ConstitutionalExtractionResult? = null,
        val status: String
    )

    fun review(
        documents: List<EvidenceDocument>,
        findings: ForensicFindings,
        now: Instant,
        runtime: Gemma3Runtime = Gemma3RuntimeProvider.runtime,
        constitution: ConstitutionSnapshot? = null,
        reviewer: HumanReviewer = MissingHumanReviewer(),
        structuralInspector: StructuralInspector = NoStructuralInspector(),
        originalBytes: (EvidenceDocument) -> ByteArray? = { it.originalBytes },
        coverageBinding: (EvidenceDocument) -> DocumentExtractionCoverage? = { null },
        /** Direct non-vault tests may reconstruct only when the declared hash authenticates the bytes. */
        allowTextByteFallback: Boolean = true,
        track: String = LegalTrack.CIVIL,
        corpusSealId: String? = null,
        maxPairedComparisons: Int = Int.MAX_VALUE,
        maxSingleExtractions: Int = Int.MAX_VALUE,
        preparedAt: Instant = now,
        sealedAt: Instant = now,
        extraGapsByDoc: Map<String, List<String>> = emptyMap(),
        aiRun: AiRunControl = UnlimitedAiRun
    ): ReviewOutcome {
        require(LegalTrack.isValid(track)) { "Invalid legal track: $track" }
        val registry = G3CandidateRegistry(runtime.modelName)
        if (documents.isEmpty()) return ReviewOutcome(registry, status = "NO_SEALED_DOCUMENTS")
        if (!runtime.isAvailable()) return ReviewOutcome(registry, status = "NO_AI_MODEL")
        if (constitution == null) return ReviewOutcome(registry, status = "CONSTITUTION_V8_UNAVAILABLE")
        if (Sha512.hash(constitution.text) != constitution.sha512) {
            return ReviewOutcome(registry, status = "CONSTITUTION_V8_HASH_MISMATCH")
        }
        val duplicateId = documents.groupingBy { it.evidenceId }.eachCount()
            .entries.firstOrNull { it.value > 1 }?.key
        if (duplicateId != null) {
            return ReviewOutcome(registry, status = "DUPLICATE_SEALED_DOCUMENT_ID:$duplicateId")
        }

        val sealed = documents.map { doc ->
            if (doc.track != null && doc.track != track) {
                return ReviewOutcome(registry, status = "TRACK_MISMATCH:${doc.evidenceId}")
            }
            val vaulted = try {
                originalBytes(doc)
            } catch (error: Exception) {
                return ReviewOutcome(
                    registry,
                    status = "ORIGINAL_BYTES_READ_FAILED:${doc.evidenceId}:" +
                        (error.message ?: error.javaClass.simpleName)
                )
            }
            val bytes = vaulted ?: if (allowTextByteFallback) {
                doc.text.toByteArray(Charsets.UTF_8).takeIf { Sha512.hash(it) == doc.sha512 }
            } else null
            if (bytes == null || bytes.isEmpty()) {
                return ReviewOutcome(registry, status = "ORIGINAL_BYTES_UNAVAILABLE:${doc.evidenceId}")
            }
            if (Sha512.hash(bytes) != doc.sha512) {
                return ReviewOutcome(registry, status = "ORIGINAL_BYTES_HASH_MISMATCH:${doc.evidenceId}")
            }
            bindDocument(doc, bytes, coverageBinding(doc), track, corpusSealId, extraGapsByDoc[doc.evidenceId].orEmpty())
                ?: return ReviewOutcome(registry, status = "SEALED_PAGE_BINDING_FAILED:${doc.evidenceId}")
        }
        val result = ConstitutionalExtractionEngine.runExtraction(
            constitution = constitution,
            documents = sealed,
            model = GemmaConstitutionalAiModel(runtime),
            reviewer = reviewer,
            structuralInspector = structuralInspector,
            track = track,
            preparedAt = preparedAt,
            sealedAt = sealedAt,
            maxPairedComparisons = maxPairedComparisons,
            maxSingleExtractions = maxSingleExtractions,
            aiRun = aiRun
        )
        return ReviewOutcome(registry, constitutionalResult = result, status = result.status)
    }

    private fun bindDocument(
        doc: EvidenceDocument,
        bytes: ByteArray,
        persistedCoverage: DocumentExtractionCoverage?,
        track: String,
        corpusSealId: String?,
        extraGaps: List<String> = emptyList()
    ): SealedDocumentInput? {
        val isPdf = doc.type.equals("pdf", true) || doc.type.equals("application/pdf", true) ||
            doc.fileName.endsWith(".pdf", true)
        val pages: List<SealedPageText>
        val gaps = extraGaps.map { ExtractionGap(0, it) }.toMutableList()
        if (isPdf) {
            val coverage = doc.extractionCoverage ?: return null
            // A caller-supplied coverage object is not authentication. Require the
            // independently persisted source-hash and page-text binding from the vault.
            val persisted = persistedCoverage ?: return null
            // Ingestion predates scan-time evidence IDs (and historically stores an empty
            // one). Authenticate by original hash, exact coverage, and every page-text hash.
            if (persisted.sha512 != doc.sha512 || persisted.coverage != coverage) return null
            if (coverage.totalPages == null || coverage.pages.isEmpty()) return null
            val ordered = coverage.pages.sortedBy { it.page }
            if (ordered.map { it.page } != (1..ordered.size).toList()) return null
            if (coverage.totalPages != ordered.size) return null
            if (persisted.pageTextSha512.keys != ordered.map { it.page }.toSet()) return null
            pages = ordered.map { page ->
                val text = page.extractedText.orEmpty()
                val textHash = Sha512.hash(text)
                if (persisted.pageTextSha512[page.page] != textHash) return null
                if (text.isBlank()) gaps += ExtractionGap(page.page, "${page.status}:${page.reason}")
                SealedPageText(page.page, text, textHash)
            }
            coverage.documentFailure?.let { gaps += ExtractionGap(0, it) }
        } else {
            val decoded = try {
                Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString()
            } catch (_: CharacterCodingException) {
                return null
            }
            // The text sent to AI must be the exact sealed byte sequence, not a
            // re-encoded extraction or a normalised copy that merely has a similar hash.
            if (decoded != doc.text || decoded.toByteArray(Charsets.UTF_8).contentNotEquals(bytes)) return null
            pages = listOf(SealedPageText(1, decoded, Sha512.hash(decoded)))
        }
        return SealedDocumentInput(
            id = doc.evidenceId,
            title = doc.fileName,
            sealId = doc.sealId?.takeIf { it.isNotBlank() } ?: corpusSealId ?: "VAULT-CORPUS-${doc.sha512.take(16)}",
            originalSha512 = doc.sha512,
            pages = pages,
            gaps = gaps,
            originalBytes = bytes,
            track = track,
            hasOtsReceipt = doc.hasOtsReceipt
        )
    }

    private fun ByteArray.contentNotEquals(other: ByteArray): Boolean = !contentEquals(other)
}
