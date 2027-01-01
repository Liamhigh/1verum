package com.verumomnis.forensic.engine.ai

import com.verumomnis.forensic.crypto.Sha512
import com.verumomnis.forensic.llm.Gemma3Runtime
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/** JSON adapter for the one shared on-device model (Hybrid Protocol v3-4). */
class GemmaConstitutionalAiModel(
    private val runtime: Gemma3Runtime
) : ConstitutionalAiModel {
    override val modelId: String = runtime.modelName

    /**
     * The on-device model reads and quotes a page well. Whether two statements can both be true, or
     * whether an entry of its own is wrong, it cannot tell (ON_DEVICE_LLM_ARCHITECTURE.md has the
     * test), so it is not asked.
     */
    override val judges: Boolean get() = !runtime.fillsForms

    private val json = Json {
        ignoreUnknownKeys = false
        isLenient = false
        encodeDefaults = true
    }

    override fun extract(request: ExtractionRequest): ModelExtractionBatch {
        if (!runtime.isAvailable()) return ModelExtractionBatch(failure = "NO_AI_MODEL")
        val governing = governingText(request)
        val method = methodText(request)
        val prompt = governing + method + buildSourceText(request)
        val cuts = listOf(governing.length, governing.length + method.length)
        if (runtime.fillsForms) {
            if (request.comparisonWindow != null) return ModelExtractionBatch(failure = "MODEL_DOES_NOT_COMPARE_PAGES")
            var answer = ""
            val entries = runtime.fill(prompt, ANSWER_TOKENS, cuts) { form ->
                val forms = AnswerForms(form)
                forms.findings(request).also { answer = forms.transcript }
            } ?: return ModelExtractionBatch(failure = "MODEL_RETURNED_NO_RESPONSE")
            return ModelExtractionBatch(candidates = entries, rawResponseSha512 = Sha512.hash(answer))
        }
        val response = runtime.generate(prompt, ANSWER_TOKENS, cuts)
            ?: return ModelExtractionBatch(failure = "MODEL_RETURNED_NO_RESPONSE")
        val responseHash = Sha512.hash(response)
        if (response.isBlank()) return ModelExtractionBatch(rawResponseSha512 = responseHash, failure = "EMPTY_MODEL_RESPONSE")
        return try {
            val envelope = decodeLenientEnvelope(response)
            ModelExtractionBatch(
                candidates = envelope.candidates,
                rawResponseSha512 = responseHash,
                missingDocuments = envelope.missingDocuments,
                executiveSynthesis = envelope.executiveSynthesis
            )
        } catch (error: Exception) {
            val complete = completeEntries(response)
            if (complete.isNotEmpty()) {
                return ModelExtractionBatch(complete, responseHash, cutShort = true)
            }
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
        if (!judges) return AntithesisResult(
            verdict = "INSUFFICIENT",
            reasons = listOf("The on-device AI reads and quotes; it is not asked to judge."),
            failure = "ANTITHESIS_NOT_RUN"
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
        val governing = governingText(request)
        val prompt = governing + buildString {
            if (paired) {
                appendLine("Attack this paired contradiction under Hybrid Protocol v3-4 (seal VO-33126E9986AC, carrying forward v3-3; §06). Search for false pairing: reconciliation, exception, different occasion, different document or subject, or one passage merely adding context so both quotations can be true.")
                appendLine("Also search for missing context, misattribution, or misreading. A mechanical byte-for-byte quote match never validates the substance of a contradiction.")
            } else {
                appendLine("Attack this standalone source finding under Hybrid Protocol v3-4 (seal VO-33126E9986AC). Search for missing context, misattribution, alternative meaning, or extraction error. A contradiction is not required.")
            }
            appendLine("PASS means the candidate survives your attack as framed; FAIL means it is defeated or falsely paired; INSUFFICIENT means the attack cannot decide.")
            appendLine("Do not supply structural proof, scores, percentages or confidence ratings, and do not verify law. Give plain reasons.")
            appendLine("CANDIDATE:")
            appendLine(json.encodeToString(candidate))
            appendSealedSource("SEALED SOURCE A", request.document, request.window)
            if (paired && secondDocument != null && secondWindow != null) {
                appendSealedSource("SEALED SOURCE B", secondDocument, secondWindow)
            }
            appendLine("OUTPUT ONLY JSON: {\"verdict\":\"PASS|FAIL|INSUFFICIENT\",\"reasons\":[\"...\"]}")
        }
        val response = runtime.generate(prompt, ATTACK_TOKENS, listOf(governing.length))
            ?: return AntithesisResult(
                verdict = "INSUFFICIENT",
                reasons = listOf("The model returned no antithesis response."),
                failure = "MODEL_RETURNED_NO_RESPONSE"
            )
        val responseHash = Sha512.hash(response)
        return try {
            val attack = decodeLenientAttack(response)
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

    /**
     * What every prompt starts with, word for word, so the phone reads it once and saves the
     * model's memory of it (voinference_core.h). Nothing about a page or a report may be added
     * here or in [methodText]: it would be read again each time, and saved outside the vault.
     */
    private fun governingText(request: ExtractionRequest): String = buildString {
        appendLine("GOVERNING CONSTITUTION — READ IN FULL BEFORE ANY SEALED SOURCE TEXT")
        appendLine("Version: ${request.constitution.version}")
        appendLine("SHA-512: ${request.constitution.sha512}")
        appendLine(request.constitution.text)
        appendLine("END GOVERNING CONSTITUTION")
        appendLine("SYSTEM INSTRUCTION (Standard v2.0 section 12): ${com.verumomnis.forensic.core.StandardV2Prompt.SYSTEM_INSTRUCTION}")
        append(com.verumomnis.forensic.core.StandardV2Prompt.reportContext())
    }

    /** What every page and every comparison shares after [governingText], in every report. */
    private fun methodText(request: ExtractionRequest): String = buildString {
        appendLine("INSTRUCTION: ${request.instruction}")
        appendLine("GOVERNING METHOD: Hybrid Protocol v3-4 (seal VO-33126E9986AC, carrying forward v3-3). You are the paralegal reading the sealed record; the deterministic engine only confirms that quotes exist in the sealed source and never adjudicates meaning.")
        appendLine("Gate A is byte-for-byte: every quote must be an exact unique substring of a sealed page (no paraphrase, no ellipses, no normalisation, no invented text). Cite the PDF page you read it on.")
        appendLine("The [D] test (v3-4): label a pair a [D] candidate where the quotes are two separate passages (on different PDF pages, in different documents, or two separate passages on one page; founder ruling 31 December 2026), B negates A and you can state that explicitly as 'These cannot both be true because ...' in contradiction. Never force a [D] label where quotes concern different occasions, documents or subjects, or where one adds context: for those, put a plain reconciliationReason so the entry is held as [I] context (never cut).")
        appendLine("Findings (§02, §07): a standalone finding does not require a contradiction (Master Prompt v3 §4 applies to general documentary findings, never merged into the [D] register). Background charter or contract clauses go in entryType BACKGROUND_CLAUSE with clause and a one-line effect — not separate court questions.")
        appendLine("Every date, figure (amount/number) and page reference in title and contradiction MUST appear inside the quoted text (and page references must match anchored page numbers); an unsupported line will be removed and logged while the finding is kept and flagged.")
        appendLine("Anchoring (§08): name actor (sender/author/speaker), recipient, anchorDate, subject, documentType and clause only when actually present in the supplied source. Leave unknown fields as empty strings — never guess or invent a field.")
        appendLine("Status and verdict discipline (§10): no scores, no percentages, no confidence bands. State documented facts; never name anyone guilty and leave verdicts to the court. allegedTampering is an integrity signal only; the engine's structural inspection decides whether alteration is established.")
        appendLine("classification: D for direct documentary content, I for clearly labelled inference, E for extraction/integrity observation.")
        appendLine("Legal proposals are unverified leads only. Never include structuralProof. Never invent a quotation, speaker, account, page, or statute.")
        append(com.verumomnis.forensic.core.V527Prompt.extractionRulesBlock())
        // The app writes the shape of the answer and the AI fills it in, so it is only told what goes where.
        if (runtime.fillsForms) appendLine("THE ANSWER: you are given one sealed page. Answer in JSON with the most material passages of that page first, at most three: statements, communications, contract provisions, dated events, amounts and roles. For each: a short title that says what it is about; the quote, one sentence exactly as it stands on the page; who says or does it, by the name that stands in the quote; and its kind, FINDING or BACKGROUND_CLAUSE. Leave a field empty where the page does not say. If nothing on the page is material, return an empty candidates array.")
    }

    private fun buildSourceText(request: ExtractionRequest): String = buildString {
        if (runtime.fillsForms) {
            appendLine("LEGAL TRACK: ${request.document.track}. Use only this page, and no memory, as evidence.")
            appendLine("Document: ${request.document.id} | ${request.document.title} | page ${request.window.page}")
            appendLine("BEGIN SEALED SOURCE")
            appendLine(request.window.text)
            appendLine("END SEALED SOURCE")
            append("Give the three most material passages of this page, or fewer if it has fewer.")
            return@buildString
        }
        val secondDocument = request.comparisonDocument
        val secondWindow = request.comparisonWindow
        appendLine("LEGAL TRACK: ${request.document.track} — extract only ${request.document.track}-track material; never borrow content across civil and criminal tracks.")
        if (secondDocument == null || secondWindow == null) {
            appendLine("Only the following hash-bound sealed source window may be used for new facts. Do not use memory as evidence.")
            appendSealedSource("SEALED SOURCE", request.document, request.window)
            appendLine("Extract every material statement, communication, contract provision, dated event, amount, role and contradiction. For a standalone finding, omit sideB and put its material proposition in contradiction and entryType FINDING (or BACKGROUND_CLAUSE for background clauses).")
            appendLine("If nothing material is visible in this window, return an empty candidates array. Provide executiveSynthesis only as a short plain reading grounded in the supplied quotes (leave empty on tiny windows if unnecessary) and missingDocuments only when the record itself refers to a document not supplied.")
        } else {
            appendLine("Only the following two hash-bound sealed source windows may be used for new facts. Do not use memory as evidence.")
            appendLine("Compare both windows, including across pages and documents. Each quote must come from its named side.")
            appendSealedSource("SEALED SOURCE A", request.document, request.window)
            appendSealedSource("SEALED SOURCE B", secondDocument, secondWindow)
            appendLine("Return paired candidates visible between these windows: true [D] contradictions (contradiction starting with 'These cannot both be true because ...') AND candidate pairs held as context (entryType CONTRADICTION with reconciliationReason explaining how both can be true). Do not return standalone findings in this paired pass.")
        }
        appendLine("OUTPUT ONLY ONE JSON OBJECT with this shape (sideB and optional anchor fields omitted when absent or blank):")
        val sideBDocument = secondDocument ?: request.document
        val sideBWindow = secondWindow ?: request.window
        appendLine("""{"executiveSynthesis":"...","missingDocuments":["..."],"candidates":[{"id":"...","title":"...","classification":"D","entryType":"CONTRADICTION","sideA":{"actor":"...","anchor":{"documentId":"${request.document.id}","page":${request.window.page},"quote":"exact source quote"}},"sideB":{"actor":"...","anchor":{"documentId":"${sideBDocument.id}","page":${sideBWindow.page},"quote":"exact opposing quote"}},"contradiction":"These cannot both be true because ...","reconciliationReason":"","documentType":"","recipient":"","subject":"","clause":"","anchorDate":"","track":"${request.document.track}","allegedTampering":null,"legalProposals":[]}]}""")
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

    private fun cleanJsonCandidate(raw: String): String {
        var t = raw.trim()
        if (t.startsWith("```")) {
            t = t.removePrefix("```json").removePrefix("```JSON").removePrefix("```").trim()
            if (t.endsWith("```")) t = t.dropLast(3).trim()
        }
        return t
    }

    private fun decodeLenientEnvelope(raw: String): ExtractionEnvelope {
        val cleaned = cleanJsonCandidate(raw)
        val first = cleaned.indexOf('{')
        val last = cleaned.lastIndexOf('}')
        val candidates = buildList {
            add(cleaned)
            if (first >= 0 && last > first) add(cleaned.substring(first, last + 1))
        }
        var lastError: Exception? = null
        for (c in candidates.distinct()) {
            try { return json.decodeFromString<ExtractionEnvelope>(c) } catch (e: Exception) { lastError = e }
        }
        throw (lastError ?: IllegalArgumentException("No JSON object in model response"))
    }

    /**
     * The entries that were written to their end in an answer that was cut off. Nothing is
     * repaired or guessed: an entry that does not read as it stands is left out, and the
     * quotations of the others are checked against the sealed page like any other.
     */
    private fun completeEntries(raw: String): List<RawCandidate> {
        val from = Regex("\"candidates\"\\s*:\\s*\\[").find(raw)?.range?.last ?: return emptyList()
        val found = mutableListOf<RawCandidate>()
        var depth = 0
        var start = -1
        var inText = false
        var i = from + 1
        while (i < raw.length) {
            val c = raw[i]
            when {
                inText && c == '\\' -> i++
                c == '"' -> inText = !inText
                inText -> Unit
                c == '{' -> if (depth++ == 0) start = i
                c == '}' -> if (depth > 0 && --depth == 0) {
                    runCatching { json.decodeFromString<RawCandidate>(raw.substring(start, i + 1)) }.onSuccess { found += it }
                }
                c == ']' && depth == 0 -> return emptyList() // not cut off: the fault is elsewhere
            }
            i++
        }
        return found
    }

    private fun decodeLenientAttack(raw: String): AntithesisEnvelope {
        val cleaned = cleanJsonCandidate(raw)
        val first = cleaned.indexOf('{')
        val last = cleaned.lastIndexOf('}')
        val candidates = buildList {
            add(cleaned)
            if (first >= 0 && last > first) add(cleaned.substring(first, last + 1))
        }
        var lastError: Exception? = null
        for (c in candidates.distinct()) {
            try {
                val decoded = json.decodeFromString<AntithesisEnvelope>(c)
                return decoded.copy(verdict = decoded.verdict.trim().uppercase())
            } catch (e: Exception) { lastError = e }
        }
        throw (lastError ?: IllegalArgumentException("No JSON object in antithesis response"))
    }

    private companion object {
        // Writing is the slow part on a phone: 2,048 tokens for one page is many minutes.
        // About three entries fit; an answer that is cut off keeps its complete ones.
        const val ANSWER_TOKENS = 1024
        const val ATTACK_TOKENS = 512
    }

    @Serializable
    private data class ExtractionEnvelope(
        val candidates: List<RawCandidate> = emptyList(),
        val missingDocuments: List<String> = emptyList(),
        val executiveSynthesis: String = ""
    )

    @Serializable
    private data class AntithesisEnvelope(val verdict: String, val reasons: List<String>)
}
