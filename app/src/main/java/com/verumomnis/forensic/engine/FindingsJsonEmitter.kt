package com.verumomnis.forensic.engine

import com.verumomnis.forensic.model.Contradiction
import com.verumomnis.forensic.model.ForensicFindings
import com.verumomnis.forensic.model.LegalReference
import com.verumomnis.forensic.model.JurisdictionSource
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import java.time.Instant

/**
 * Engine-to-G3 contract serializer for the G3 Hybrid Report Pipeline (GHRP).
 *
 * Serializes deterministic [ForensicFindings] into the Findings JSON schema
 * (v1.1.0) that Gemma 3 narrates from. Every record is anchored to a source
 * document, page/line, and SHA-512 hash. G3-raised candidates are recorded in
 * the identical format but labelled as pending verification.
 */
object FindingsJsonEmitter {

    const val FINDINGS_JSON_VERSION = "1.2.0"
    const val ENGINE_VERSION = com.verumomnis.forensic.engine.contradiction.EngineVersion.VALUE

    const val STATUS_ENGINE_VERIFIED = "ENGINE-VERIFIED"
    const val STATUS_ENGINE_CANDIDATE = "ENGINE CANDIDATE - PENDING VERIFICATION"
    const val STATUS_G3_CANDIDATE = "G3-RAISED CANDIDATE - PENDING VERIFICATION"
    const val STATUS_CANDIDATE_PROMOTED = "CANDIDATE PROMOTED - ENGINE-VERIFIED"
    const val STATUS_CANDIDATE_REJECTED = "CANDIDATE REJECTED - REASON LOGGED"

    @Serializable
    data class FindingsJsonDocument(
        val engine_version: String,
        val findings_json_version: String,
        val generated_utc: String,
        val source_bundle: String,
        val case_id: String = "",
        val case_ids: List<String> = emptyList(),
        val corpus_sha512: String = "",
        val jurisdiction: String = "",
        val jurisdiction_source: JurisdictionSource? = null,
        val engine_verified_count: Int = 0,
        val engine_candidate_count: Int = 0,
        val g3_candidate_count: Int = 0,
        val supplement_date: String? = null,
        val new_contradictions: Int? = null,
        val re_anchored_known: Int? = null,
        val integrity_findings: List<String> = emptyList(),
        val contradictions: List<FindingsJsonRecord>,
        val extraction_coverage: List<com.verumomnis.forensic.model.DocumentExtractionCoverage> = emptyList(),
        val coverage_warnings: List<String> = emptyList(),
        val contract_evidence: List<com.verumomnis.forensic.model.ContractEvidenceObservation> = emptyList()
    )

    @Serializable
    data class FindingsJsonRecord(
        val contradiction_id: String,
        val type: String,
        val severity: String,
        val confidence: String,
        val proposition_a_text: String,
        val proposition_a_actor: String,
        val proposition_b_text: String,
        val proposition_b_actor: String,
        val conflict_description: String,
        val source_document: String = "",
        val source_page: Int = 0,
        val source_line: Int = 0,
        val sha512_anchor: String = "",
        val extraction_method: String = "",
        val temporal_analysis: JsonElement? = null,
        val detected_fact: JsonElement? = null,
        val logical_pattern: JsonElement? = null,
        val legal_hypothesis: JsonElement? = null,
        val verification_status: String,
        val council_status: String = "NOT_RECORDED",
        val respondent: String = "Unidentified person",
        val person_link_status: String = "UNIDENTIFIED",
        val jurisdiction: String = "",
        val claim_a_source: String = "",
        val claim_a_page: Int = 0,
        val claim_a_line: Int = 0,
        val claim_a_quote: String = "",
        val claim_b_source: String = "",
        val claim_b_page: Int = 0,
        val claim_b_line: Int = 0,
        val claim_b_quote: String = "",
        val applicable_law: List<String> = emptyList(),
        val legal_references: List<LegalReference> = emptyList()
    )

    /** Vault filename for the findings JSON artefact produced by a scan. */
    fun findingsFileName(caseName: String, now: Instant): String {
        val timestamp = now.toString().take(19).replace(":", "-")
        return "findings_${caseName}_${timestamp}.json"
    }

    /**
     * Serialize a full [ForensicFindings] object into the findings JSON contract.
     *
     * [extraRecords] carries G3-raised candidates (already converted to this
     * schema via [fromContractRecord]); the tier counts are recomputed so the
     * document always states how many findings are engine-verified versus
     * pending candidates.
     */
    fun emit(
        findings: ForensicFindings,
        caseName: String,
        now: Instant,
        corpusSha512: String = "",
        extraRecords: List<FindingsJsonRecord> = emptyList()
    ): String {
        val records = findings.contradictions.map { contradictionToRecord(it) } + extraRecords
        val candidateCount = records.count { it.verification_status == STATUS_G3_CANDIDATE }
        val document = FindingsJsonDocument(
            engine_version = ENGINE_VERSION,
            findings_json_version = FINDINGS_JSON_VERSION,
            generated_utc = now.toString(),
            source_bundle = caseName,
            case_id = caseName,
            case_ids = listOf(caseName),
            corpus_sha512 = corpusSha512,
            jurisdiction = findings.jurisdiction,
            jurisdiction_source = findings.jurisdictionSource,
            engine_verified_count = records.count {
                it.verification_status == STATUS_ENGINE_VERIFIED || it.verification_status == STATUS_CANDIDATE_PROMOTED
            },
            engine_candidate_count = records.count { it.verification_status == STATUS_ENGINE_CANDIDATE },
            g3_candidate_count = candidateCount,
            integrity_findings = emptyList(),
            contradictions = records,
            contract_evidence = findings.contractEvidence,
            extraction_coverage = findings.extractionCoverage,
            coverage_warnings = findings.extractionCoverage.map { "${it.fileName}: ${it.coverage.summary()}" }
        )
        return Json { encodeDefaults = true }.encodeToString(document)
    }

    /**
     * Bridge from the GHRP contract record type produced by
     * [com.verumomnis.forensic.engine.contradiction.G3CandidateRegistry] into
     * this emitter's record type, so registry candidates merge into the
     * production findings document. One schema in the vault, two producers.
     */
    fun fromContractRecord(
        record: com.verumomnis.forensic.engine.contradiction.FindingsJsonEmitter.FindingsContradictionRecord
    ): FindingsJsonRecord = FindingsJsonRecord(
        contradiction_id = record.contradictionId,
        type = record.type,
        severity = record.severity,
        confidence = record.confidence,
        proposition_a_text = record.propositionAText,
        proposition_a_actor = record.propositionAActor,
        proposition_b_text = record.propositionBText,
        proposition_b_actor = record.propositionBActor,
        conflict_description = record.conflictDescription,
        source_document = record.sourceDocument,
        source_page = record.sourcePage,
        source_line = record.sourceLine,
        sha512_anchor = record.sha512Anchor,
        extraction_method = record.extractionMethod,
        temporal_analysis = null,
        detected_fact = null,
        logical_pattern = null,
        legal_hypothesis = null,
        verification_status = record.verificationStatus
    )

    /** Convert one deterministic-engine [Contradiction] into a findings JSON record. */
    fun contradictionToRecord(c: Contradiction): FindingsJsonRecord {
        val type = c.engineType.takeIf { it.isNotBlank() } ?: c.type.name
        val actorA = c.respondent.takeIf { it.isNotBlank() } ?: "Unidentified person"
        val actorB = actorA

        val detectedFact = buildJsonObject {
            put("fact_text", JsonPrimitive(c.description.ifBlank { c.claimA.text }))
            put("source_document", JsonPrimitive(c.claimA.source))
            put("source_page", JsonPrimitive(c.claimA.page))
            put("source_line", JsonPrimitive(c.claimA.line))
            put("sha512_hash", JsonPrimitive(c.claimA.sha512))
            put("extraction_method", JsonPrimitive("engine"))
            put("confidence", JsonPrimitive(c.confidence.name))
        }

        val logicalPattern = buildJsonObject {
            put("pattern_type", JsonPrimitive(type))
            put("pattern_description", JsonPrimitive(c.description.ifBlank { "Contradiction between ${c.claimA.source} and ${c.claimB.source}" }))
            put("supporting_facts", buildJsonArray {
                add(JsonPrimitive(c.claimA.text))
                add(JsonPrimitive(c.claimB.text))
            })
            put("contradiction_score", JsonNull)
            put("detector_version", JsonPrimitive(ENGINE_VERSION))
        }

        return FindingsJsonRecord(
            contradiction_id = c.contradictionId,
            type = type,
            severity = c.severity.name,
            confidence = c.confidence.name,
            proposition_a_text = c.claimA.text,
            proposition_a_actor = actorA,
            proposition_b_text = c.claimB.text,
            proposition_b_actor = actorB,
            conflict_description = c.description,
            source_document = c.claimA.source,
            source_page = c.claimA.page,
            source_line = c.claimA.line,
            sha512_anchor = c.claimA.sha512,
            extraction_method = "engine",
            temporal_analysis = null,
            detected_fact = detectedFact,
            logical_pattern = logicalPattern,
            legal_hypothesis = buildJsonObject {
                put("jurisdiction", JsonPrimitive(c.jurisdiction))
                put(
                    "requires_human_review",
                    JsonPrimitive(c.legalReferences.isEmpty() || c.legalReferences.any { it.requiresHumanReview })
                )
                put("references", Json.encodeToJsonElement(ListSerializer(LegalReference.serializer()), c.legalReferences))
            },
            verification_status = if (c.councilStatus == "ACCEPTED") STATUS_ENGINE_VERIFIED else STATUS_ENGINE_CANDIDATE,
            council_status = c.councilStatus,
            respondent = c.respondent,
            person_link_status = c.personLinkStatus,
            jurisdiction = c.jurisdiction,
            claim_a_source = c.claimA.source,
            claim_a_page = c.claimA.page,
            claim_a_line = c.claimA.line,
            claim_a_quote = c.claimA.text,
            claim_b_source = c.claimB.source,
            claim_b_page = c.claimB.page,
            claim_b_line = c.claimB.line,
            claim_b_quote = c.claimB.text,
            applicable_law = c.applicableLaw,
            legal_references = c.legalReferences
        )
    }

    /**
     * Record a contradiction G3 spotted in the sealed vault that the engine missed.
     *
     * The returned record is labelled [STATUS_G3_CANDIDATE] so it can never be
     * mistaken for an engine-verified finding. Promotion to engine-verified status
     * happens only after engine re-run or human sign-off.
     */
    fun raiseG3Candidate(
        candidateId: String,
        contradictionType: String,
        propositionAText: String,
        propositionBText: String,
        propositionAActor: String,
        propositionBActor: String,
        conflictDescription: String,
        sourceDocument: String,
        sourcePage: Int,
        sha512Anchor: String,
        severity: String = "MODERATE",
        confidence: String = "MODERATE",
        sourceLine: Int = 0,
        g3Model: String = "gemma-3-4b-it"
    ): FindingsJsonRecord {
        val extractionMethod = "G3 vault review ($g3Model) over sealed bundle"
        val detectedFact = buildJsonObject {
            put("fact_text", JsonPrimitive(conflictDescription))
            put("source_document", JsonPrimitive(sourceDocument))
            put("source_page", JsonPrimitive(sourcePage))
            put("source_line", JsonPrimitive(sourceLine))
            put("sha512_hash", JsonPrimitive(sha512Anchor))
            put("extraction_method", JsonPrimitive(extractionMethod))
            put("confidence", JsonPrimitive(confidence))
        }
        val logicalPattern = buildJsonObject {
            put("pattern_type", JsonPrimitive(contradictionType))
            put("pattern_description", JsonPrimitive(conflictDescription))
            put("supporting_facts", buildJsonArray {
                add(JsonPrimitive(propositionAText))
                add(JsonPrimitive(propositionBText))
            })
            put("contradiction_score", JsonNull)
            put("detector_version", JsonPrimitive("G3-CANDIDATE ($g3Model)"))
        }
        return FindingsJsonRecord(
            contradiction_id = candidateId,
            type = contradictionType,
            severity = severity,
            confidence = confidence,
            proposition_a_text = propositionAText,
            proposition_a_actor = propositionAActor,
            proposition_b_text = propositionBText,
            proposition_b_actor = propositionBActor,
            conflict_description = conflictDescription,
            source_document = sourceDocument,
            source_page = sourcePage,
            source_line = sourceLine,
            sha512_anchor = sha512Anchor,
            extraction_method = extractionMethod,
            temporal_analysis = null,
            detected_fact = detectedFact,
            logical_pattern = logicalPattern,
            legal_hypothesis = null,
            verification_status = STATUS_G3_CANDIDATE
        )
    }
}
