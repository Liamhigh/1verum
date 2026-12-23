package com.verumomnis.forensic.engine.ai

import com.verumomnis.forensic.crypto.Sha512
import com.verumomnis.forensic.llm.Gemma3Runtime
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/** Strict JSON-only adapter for the one shared on-device model. */
class GemmaConstitutionalAiModel(
    private val runtime: Gemma3Runtime
) : ConstitutionalAiModel {
    override val modelId: String = runtime.modelName

    private val json = Json {
        ignoreUnknownKeys = false
        isLenient = false
        encodeDefaults = true
    }

    override fun extract(request: ExtractionRequest): ModelExtractionBatch {
        if (!runtime.isAvailable()) return ModelExtractionBatch(failure = "NO_AI_MODEL")
        val prompt = buildExtractionPrompt(request)
        val response = runtime.generate(prompt, maxTokens = 3072)
            ?: return ModelExtractionBatch(failure = "MODEL_RETURNED_NO_RESPONSE")
        val responseHash = Sha512.hash(response)
        if (response.isBlank()) return ModelExtractionBatch(rawResponseSha512 = responseHash, failure = "EMPTY_MODEL_RESPONSE")
        return try {
            val envelope = json.decodeFromString<ExtractionEnvelope>(response)
            ModelExtractionBatch(envelope.candidates, responseHash)
        } catch (error: Exception) {
            ModelExtractionBatch(
                rawResponseSha512 = responseHash,
                failure = "STRICT_JSON_REJECTION: ${error.message ?: error.javaClass.simpleName}"
            )
        }
    }

    override fun attack(candidate: Candidate, request: ExtractionRequest): AntithesisResult {
        if (!runtime.isAvailable()) return AntithesisResult(
            verdict = "INSUFFICIENT",
            reasons = listOf("No AI model was available for the antithesis pass."),
            failure = "NO_AI_MODEL"
        )
        val secondDocument = request.comparisonDocument
        val secondWindow = request.comparisonWindow
        val paired = candidate.sideB != null
        if (paired && (secondDocument == null || secondWindow == null)) return AntithesisResult(
            verdict = "INSUFFICIENT",
            reasons = listOf("Both authenticated source contexts are required for a paired contradiction."),
            failure = "TWO_SIDED_SOURCE_REQUIRED"
        )
        if (!paired && (secondDocument != null || secondWindow != null)) return AntithesisResult(
            verdict = "INSUFFICIENT",
            reasons = listOf("A standalone finding requires exactly one authenticated source context."),
            failure = "SINGLE_SOURCE_CONTEXT_REQUIRED"
        )
        val prompt = buildString {
            appendLine("GOVERNING CONSTITUTION — READ BEFORE THE CANDIDATE AND SEALED SOURCE")
            appendLine(request.constitution.text)
            appendLine("END GOVERNING CONSTITUTION")
            if (paired) {
                appendLine("Attack this paired contradiction. Search for reconciliation, exception, missing context, or misreading.")
            } else {
                appendLine("Attack this standalone source finding. Search for missing context, misattribution, alternative meaning, or extraction error. A contradiction is not required.")
            }
            appendLine("PASS means the candidate survives your attack; FAIL means it is defeated; INSUFFICIENT means the attack cannot decide.")
            appendLine("Do not supply structural proof or verify law. Give reasons.")
            appendLine("CANDIDATE:")
            appendLine(json.encodeToString(candidate))
            appendSealedSource("SEALED SOURCE A", request.document, request.window)
            if (paired && secondDocument != null && secondWindow != null) {
                appendSealedSource("SEALED SOURCE B", secondDocument, secondWindow)
            }
            appendLine("OUTPUT ONLY JSON: {\"verdict\":\"PASS|FAIL|INSUFFICIENT\",\"reasons\":[\"...\"]}")
        }
        val response = runtime.generate(prompt, maxTokens = 1024)
            ?: return AntithesisResult(
                verdict = "INSUFFICIENT",
                reasons = listOf("The model returned no antithesis response."),
                failure = "MODEL_RETURNED_NO_RESPONSE"
            )
        val responseHash = Sha512.hash(response)
        return try {
            val attack = json.decodeFromString<AntithesisEnvelope>(response)
            AntithesisResult(attack.verdict, attack.reasons, responseHash)
        } catch (error: Exception) {
            AntithesisResult(
                verdict = "INSUFFICIENT",
                reasons = listOf("Strict antithesis JSON rejection: ${error.message ?: error.javaClass.simpleName}"),
                rawResponseSha512 = responseHash,
                failure = "STRICT_JSON_REJECTION"
            )
        }
    }

    internal fun buildExtractionPrompt(request: ExtractionRequest): String = buildString {
        appendLine("GOVERNING CONSTITUTION — READ IN FULL BEFORE ANY SEALED SOURCE TEXT")
        appendLine("Version: ${request.constitution.version}")
        appendLine("SHA-512: ${request.constitution.sha512}")
        appendLine(request.constitution.text)
        appendLine("END GOVERNING CONSTITUTION")
        appendLine("INSTRUCTION: ${request.instruction}")
        appendLine("LEGAL TRACK: ${request.document.track} — extract only ${request.document.track}-track material; never borrow content across civil and criminal tracks.")
        appendLine("Gate A is byte-for-byte: quote must be an exact unique substring of the sealed page (no paraphrase, no ellipses, no normalisation).")
        appendLine("Every date, figure (amount/number) and page reference in title and contradiction MUST appear inside the quoted text (and page references must match anchored page numbers).")
        appendLine("allegedTampering is an integrity signal only; the engine's structural inspection decides whether alteration is established.")
        val secondDocument = request.comparisonDocument
        val secondWindow = request.comparisonWindow
        if (secondDocument == null || secondWindow == null) {
            appendLine("Only the following hash-bound sealed source window may be used. Do not use memory as evidence.")
            appendSealedSource("SEALED SOURCE", request.document, request.window)
            appendLine("Extract every material statement, communication, contract provision, dated event, amount, role and contradiction. A standalone finding does not require a conflict or second quote.")
            appendLine("For a standalone finding, omit sideB and put its material proposition in contradiction. Preserve the speaker or exported account, exact quotation, documentId and one-based page.")
            appendLine("For a paired contradiction, include sideA and sideB with two distinct exact quotations and identified actors.")
            appendLine("For emails and chats, preserve the named sender/account, timestamp and message or thread detail when visible. For contracts and affidavits, preserve the party/deponent and clause/paragraph detail when visible.")
        } else {
            appendLine("Only the following two hash-bound sealed source windows may be used. Do not use memory as evidence.")
            appendLine("Compare both windows, including across pages and documents. Each quote must come from its named side.")
            appendSealedSource("SEALED SOURCE A", request.document, request.window)
            appendSealedSource("SEALED SOURCE B", secondDocument, secondWindow)
            appendLine("Return every documentary contradiction visible between or within these windows. Include sideA and sideB, each with an identified actor, exact quote, documentId and one-based page. Do not return standalone findings in this paired pass.")
        }
        appendLine("classification: D for direct documentary content, I for clearly labelled inference, E for extraction/integrity observation.")
        appendLine("Legal proposals are unverified leads only. Never include structuralProof. Never invent a quotation, speaker, account, page, or statute.")
        appendLine("If nothing material is visible, return an empty candidates array.")
        appendLine("OUTPUT ONLY ONE JSON OBJECT with this shape (sideB is omitted for a standalone finding):")
        val sideBDocument = secondDocument ?: request.document
        val sideBWindow = secondWindow ?: request.window
        appendLine("""{"candidates":[{"id":"...","title":"...","classification":"D","sideA":{"actor":"...","anchor":{"documentId":"${request.document.id}","page":${request.window.page},"quote":"exact source quote"}},"sideB":{"actor":"...","anchor":{"documentId":"${sideBDocument.id}","page":${sideBWindow.page},"quote":"exact opposing quote"}},"contradiction":"standalone material proposition or paired conflict","track":"${request.document.track}","allegedTampering":null,"legalProposals":[]}]}""")
    }

    private fun StringBuilder.appendSealedSource(
        label: String,
        document: SealedDocumentInput,
        window: SourceWindow
    ) {
        appendLine("Document: ${document.id} | ${document.title} | seal ${document.sealId}")
        appendLine("Original file SHA-512: ${document.originalSha512}")
        appendLine("Page: ${window.page} | offsets ${window.startOffset}-${window.endOffset}")
        appendLine("BEGIN $label")
        appendLine(window.text)
        appendLine("END $label")
    }

    @Serializable
    private data class ExtractionEnvelope(val candidates: List<RawCandidate>)

    @Serializable
    private data class AntithesisEnvelope(val verdict: String, val reasons: List<String>)
}
