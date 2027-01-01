package com.verumomnis.forensic.engine

import com.verumomnis.forensic.crypto.EvidenceSealer
import com.verumomnis.forensic.crypto.EvidenceSealer.VerificationResult
import com.verumomnis.forensic.crypto.Sha512
import com.verumomnis.forensic.engine.ai.ConstitutionSnapshot
import com.verumomnis.forensic.engine.ai.ConstitutionalExtractionResult
import com.verumomnis.forensic.engine.ai.ConstitutionalReviewStore
import com.verumomnis.forensic.engine.ai.HumanReviewer
import com.verumomnis.forensic.engine.ai.LegalTrack
import com.verumomnis.forensic.engine.ai.SourceStructuralInspector
import com.verumomnis.forensic.engine.ai.MissingHumanReviewer
import com.verumomnis.forensic.engine.ai.NoStructuralInspector
import com.verumomnis.forensic.engine.ai.StructuralInspector
import com.verumomnis.forensic.engine.contradiction.G3CandidateRegistry
import com.verumomnis.forensic.llm.Gemma3RuntimeProvider
import com.verumomnis.forensic.model.ForensicFindings
import com.verumomnis.forensic.model.GpsRecord
import com.verumomnis.forensic.model.MediaKind
import com.verumomnis.forensic.model.SealRecord
import com.verumomnis.forensic.vault.EvidenceVault
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.time.Instant

/**
 * Result of a complete forensic scan: findings plus the seal over the evidence
 * set. [g3Registry] holds any candidates Gemma 3 raised during the post-scan
 * vault review so they can later be promoted or rejected; it is null-safe to
 * ignore when no runtime is installed (the registry is then simply empty).
 */
data class ScanResult(
    val findings: ForensicFindings,
    val seal: SealRecord,
    val g3Registry: com.verumomnis.forensic.engine.contradiction.G3CandidateRegistry? = null,
    val constitutionalAiResult: ConstitutionalExtractionResult? = null,
    val constitutionalAiStatus: String = "NOT_RUN",
    val constitutionalAiJsonPath: String? = null,
    val protocolExtractionResult: ConstitutionalExtractionResult? = null,
    val protocolReportPdfPath: String? = null,
    val protocolReportSealId: String? = null,
    val protocolReportSha512: String? = null,
    val protocolLedgerPdfPath: String? = null,
    val protocolLedgerSealId: String? = null,
    val protocolLayoutVerified: Boolean = false,
    val protocolReportPages: Int = 0,
    val b2VisualSummary: List<String> = emptyList()
)

/**
 * Orchestrates the forensic pipeline (Part IV): ingest documents, run the
 * deterministic 9-Brain analysis, and cryptographically seal the evidence set.
 * Pure Kotlin so it is fully unit-testable off-device.
 */
object ForensicService {

    private val sealJson = Json { encodeDefaults = true }

    fun ingest(
        evidenceId: String,
        fileName: String,
        type: String,
        bytes: ByteArray,
        gps: GpsRecord? = null,
        revenue: Double? = null,
        expenses: Double? = null
    ): EvidenceDocument = EvidenceDocument(
        evidenceId = evidenceId,
        fileName = fileName,
        type = type,
        text = String(bytes, Charsets.UTF_8),
        sha512 = Sha512.hash(bytes),
        gps = gps,
        revenue = revenue,
        expenses = expenses,
        originalBytes = bytes.copyOf()
    )

    fun ingestAudio(
        id: String,
        fileName: String,
        bytes: ByteArray,
        gps: GpsRecord? = null,
        transcript: String? = null,
        creationDateMillis: Long? = null,
        modificationDateMillis: Long? = null,
        sampleRates: List<Int> = emptyList(),
        silenceGapsSec: List<Double> = emptyList()
    ): AudioEvidence = AudioEvidence(
        id = id, fileName = fileName, sha512 = Sha512.hash(bytes), gps = gps, transcript = transcript,
        creationDateMillis = creationDateMillis, modificationDateMillis = modificationDateMillis,
        sampleRates = sampleRates, silenceGapsSec = silenceGapsSec
    )

    fun ingestMedia(
        id: String,
        fileName: String,
        kind: MediaKind,
        bytes: ByteArray,
        mimeType: String,
        capturedAt: String,
        deviceGps: GpsRecord? = null,
        exifGps: GpsRecord? = null,
        exifTimestamp: String? = null,
        width: Int? = null,
        height: Int? = null,
        durationMs: Long? = null
    ): MediaEvidence = MediaEvidence(
        id = id, fileName = fileName, kind = kind, sha512 = Sha512.hash(bytes), mimeType = mimeType,
        capturedAt = capturedAt, deviceGps = deviceGps, exifGps = exifGps, exifTimestamp = exifTimestamp,
        width = width, height = height, durationMs = durationMs
    )

    /** Backward-compatible overload (documents only). */
    fun scan(documents: List<EvidenceDocument>, now: Instant): ScanResult =
        scan(documents, emptyList(), emptyList(), now)

    /** Backward-compatible overload (documents + audio). */
    fun scan(documents: List<EvidenceDocument>, audio: List<AudioEvidence>, now: Instant): ScanResult =
        scan(documents, audio, emptyList(), now)

    /**
     * Run the full forensic pipeline. When [vault] is supplied, the engine also
     * persists the raw evidence documents (evidence/raw + integrity manifest
     * entries) and the seal record (seals/) into the vault; when [caseName] is
     * supplied it additionally emits a findings.json artefact under findings/,
     * following the G3 Hybrid Report Pipeline contract.
     */
    fun scan(
        documents: List<EvidenceDocument>,
        audio: List<AudioEvidence> = emptyList(),
        media: List<MediaEvidence> = emptyList(),
        now: Instant,
        vault: EvidenceVault? = null,
        caseName: String = "",
        selectedVenueCode: String? = null,
        constitution: ConstitutionSnapshot? = null,
        reviewer: HumanReviewer = MissingHumanReviewer(),
        structuralInspector: StructuralInspector = SourceStructuralInspector(now),
        /** Null: chosen from the contents of the record, see LegalTrackChooser. */
        track: String? = null,
        maxAiSingleWindows: Int = 64,
        maxAiPairedWindows: Int = 48,
        aiRun: com.verumomnis.forensic.engine.ai.AiRunControl = com.verumomnis.forensic.engine.ai.UnlimitedAiRun,
        /** Told which part of the work begins, so a long analysis never looks stopped. */
        onStep: (String) -> Unit = {}
    ): ScanResult {
        val chosenTrack = com.verumomnis.forensic.engine.ai.LegalTrackChooser.choose(
            documents.flatMap { doc ->
                doc.extractionCoverage?.pages?.map { it.page to it.extractedText.orEmpty() } ?: listOf(1 to doc.text)
            }
        ).let { choice ->
            val given = track ?: documents.firstNotNullOfOrNull { it.track }
            if (given == null) choice else com.verumomnis.forensic.engine.ai.LegalTrackChooser.Choice(given, null)
        }
        @Suppress("NAME_SHADOWING")
        val track = chosenTrack.track
        require(LegalTrack.isValid(track)) { "Invalid legal track: $track" }
        require(documents.all { it.track == null || it.track == track }) { "Evidence documents do not all belong to the selected $track track." }
        val trackedDocuments = documents.map { if (it.track == null) it.copy(track = track) else it }
        val findings = NineBrainEngine.analyze(documents, audio, media, now, selectedVenueCode, onStep).copy(
            extractionCoverage = documents.mapNotNull { doc ->
                val coverage = doc.extractionCoverage ?: if (
                    doc.type.equals("pdf", ignoreCase = true) ||
                    doc.type.equals("application/pdf", ignoreCase = true) ||
                    doc.fileName.endsWith(".pdf", ignoreCase = true)
                ) {
                    com.verumomnis.forensic.model.PdfExtractionCoverage(
                        documentFailure = "Page-level extraction coverage unavailable"
                    )
                } else null
                coverage?.let {
                    com.verumomnis.forensic.model.DocumentExtractionCoverage(doc.evidenceId, doc.fileName, doc.sha512, it)
                }
            }
        )
        val councilFindings = BrainCouncil.evaluate(findings)
        // Seal the deterministic fingerprint of the entire evidence set (docs + audio + media).
        val corpusFingerprint = (documents.map { it.sha512 } + audio.map { it.sha512 } + media.map { it.sha512 })
            .joinToString("|")
        val corpusHash = Sha512.hash(corpusFingerprint)
        val reference = "VO-AF-${now.toString().take(10).replace("-", "")}-FOR"
        val seal = EvidenceSealer.sealFromHash(
            sha512 = corpusHash,
            documentType = "forensic_report",
            documentReference = reference,
            nowInstant = now
        )
        // Preserve and authenticate original bytes under their content hash before AI.
        // Positional IDs and filenames are legacy locations, never content identities.
        onStep("Checking the original in the vault against its fingerprint")
        val preservationFailures = mutableListOf<String>()
        vault?.let { v ->
            documents.forEach { doc ->
                try {
                    preserveOriginal(v, doc)
                } catch (error: Exception) {
                    preservationFailures += "${doc.evidenceId}: ${error.message ?: error.javaClass.simpleName}"
                }
            }
        }
        val coverageRecords = vault?.listPdfExtractions().orEmpty()
        val effectiveReviewer = if (vault != null && reviewer is MissingHumanReviewer) {
            ConstitutionalReviewStore.VaultHumanReviewer(
                vault = vault,
                sourceDocumentSha512 = documents.associate { it.evidenceId to it.sha512 },
                pageTextSha512 = documents.flatMap { doc ->
                    val pages = doc.extractionCoverage?.pages?.map { page ->
                        page.page to page.extractedText.orEmpty()
                    } ?: listOf(1 to doc.text)
                    pages.map { (page, text) -> "${doc.evidenceId}:$page" to Sha512.hash(text) }
                }.toMap()
            )
        } else reviewer
        val g3Review = if (preservationFailures.isNotEmpty()) {
            G3ReviewPass.ReviewOutcome(
                registry = G3CandidateRegistry(Gemma3RuntimeProvider.runtime.modelName),
                status = "ORIGINAL_PRESERVATION_FAILED:${preservationFailures.joinToString("|")}"
            )
        } else G3ReviewPass.review(
            documents = trackedDocuments,
            findings = councilFindings,
            now = now,
            constitution = constitution,
            reviewer = effectiveReviewer,
            structuralInspector = structuralInspector,
            originalBytes = { doc ->
                if (vault == null) {
                    // Constitutional service scans require vault-preserved originals;
                    // an in-memory array or preview string is not that preservation proof.
                    null
                } else {
                    val name = originalNames(doc).firstOrNull(vault::hasEvidence)
                    // Missing locations may be tried; read/decryption/integrity failures
                    // propagate to G3ReviewPass and are disclosed as AI withholding.
                    if (name == null) null else vault.readEvidence(name)
                }
            },
            coverageBinding = { doc ->
                coverageRecords.firstOrNull { record ->
                    record.sha512 == doc.sha512 && record.coverage == doc.extractionCoverage
                }
            },
            // Service scans never promote preview text into original evidence. Only
            // direct non-vault G3 unit callers may opt into hash-checked reconstruction.
            allowTextByteFallback = false,
            track = track,
            corpusSealId = seal.shortcode,
            maxPairedComparisons = maxAiPairedWindows,
            // Where the AI has a time limit, that alone says how many pages it reads: a faster phone reads more.
            maxSingleExtractions = if (aiRun.limited) Int.MAX_VALUE else maxAiSingleWindows,
            preparedAt = now,
            sealedAt = now,
            extraGapsByDoc = trackedDocuments.associate { it.evidenceId to it.visualForensicSummary + listOfNotNull(chosenTrack.note.takeIf { _ -> it === trackedDocuments.first() }) },
            aiRun = aiRun
        )
        var constitutionalAiJsonPath: String? = null
        var verifiedAiResult: com.verumomnis.forensic.engine.ai.ConstitutionalExtractionResult? = null
        var protocolFallbackResult: ConstitutionalExtractionResult? = null
        var protocolReportPdfPath: String? = null
        var protocolReportSealId: String? = null
        var protocolReportSha512: String? = null
        var protocolLedgerPdfPath: String? = null
        var protocolLedgerSealId: String? = null
        var protocolLayoutVerified = false
        var protocolReportPages = 0
        vault?.let { v ->
            // Persist the seal record over the evidence corpus for later verification.
            runCatching { v.storeSeal("seal_${seal.shortcode}.json", sealJson.encodeToString(seal)) }
            if (caseName.isNotBlank()) {
                val fileName = FindingsJsonEmitter.findingsFileName(caseName, now)
                val findingsJson = FindingsJsonEmitter.emit(
                    councilFindings, caseName, now,
                    corpusSha512 = corpusHash,
                    extraRecords = g3Review.candidateRecords
                )
                v.storeFinding(fileName, findingsJson)
                val auditTrail = g3Review.registry.auditTrail()
                if (auditTrail.isNotEmpty()) {
                    val auditJson = buildString {
                        appendLine("[")
                        auditTrail.forEachIndexed { i, entry ->
                            append("  {\"action\":\"${entry.action}\",\"candidate_id\":\"${entry.candidateId}\",")
                            append("\"detail\":${jsonString(entry.detail)},\"utc\":\"${entry.utc}\"}")
                            appendLine(if (i < auditTrail.size - 1) "," else "")
                        }
                        append("]")
                    }
                    v.storeFinding("g3_audit_${FindingsJsonEmitter.findingsFileName(caseName, now).removeSuffix(".json")}.json", auditJson)
                }
            }
            g3Review.constitutionalResult?.let { aiResult ->
                val manifestName = FindingsJsonEmitter.findingsFileName(caseName.ifBlank { "uncased" }, now)
                val file = v.storeFindingUnique(
                    "constitutional_ai_$manifestName", sealJson.encodeToString(aiResult)
                )
                constitutionalAiJsonPath = file.absolutePath
                // Hybrid Protocol v2 §09: persist the two documents (Report and Ledger).
                runCatching {
                    val stem = manifestName.removeSuffix(".json")
                    v.storeFindingUnique("constitutional_report_$stem.txt", aiResult.releasedReport)
                    v.storeFindingUnique("constitutional_ledger_$stem.txt", aiResult.ledgerReport)
                }
                // Release gate (Hybrid Protocol v2 §10): membership alone never releases.
                // Re-read the persisted decision trail and review record from the
                // vault and require exact hash identity before releasing findings.
                val persistedOk = runCatching {
                    val reloaded = sealJson.decodeFromString(
                        com.verumomnis.forensic.engine.ai.ConstitutionalExtractionResult.serializer(),
                        file.readText()
                    )
                    reloaded.manifest.completeReportSha512 == aiResult.release.completeReportSha512 &&
                        reloaded.release.reportPrefixSha512 == aiResult.release.reportPrefixSha512 &&
                        reloaded.manifest.decisionTrailSha512 == aiResult.manifest.decisionTrailSha512 &&
                        reloaded.manifest.decisionTrailSha512.isNotBlank() &&
                        reloaded.release.authorized == aiResult.release.authorized
                }.getOrDefault(false)
                // v2: readable Report and Ledger stay readable; release authorization
                // stays CLOSED when the persisted review record cannot be verified.
                verifiedAiResult = if (persistedOk) aiResult else aiResult.copy(
                    status = com.verumomnis.forensic.engine.ai.ConstitutionalExtractionEngine.STATUS_PENDING,
                    release = aiResult.release.copy(
                        authorized = false,
                        withholdingReasons = aiResult.withholdingReasons +
                            "PERSISTED_VERIFICATION_RECORD: the persisted decision trail or review record could not be verified."
                    ),
                    withholdingReasons = aiResult.withholdingReasons +
                        "PERSISTED_VERIFICATION_RECORD: the persisted decision trail or review record could not be verified."
                )
            }
        }
        onStep("Writing the forensic report and the Ledger")
        val aiFailureStatus = g3Review.status
        val snap = constitution
        if (verifiedAiResult == null && snap != null && preservationFailures.isEmpty() &&
            (aiFailureStatus == "NO_AI_MODEL" || aiFailureStatus.startsWith("SEALED_PAGE_BINDING_FAILED:"))
        ) {
            protocolFallbackResult = runCatching {
                val fallbackDocs = mutableListOf<com.verumomnis.forensic.engine.ai.SealedDocumentInput>()
                trackedDocuments.forEach { doc ->
                    val v = vault ?: return@forEach
                    val bytes = runCatching { v.readEvidence("original_${doc.sha512}") }.getOrNull() ?: return@forEach
                    val cov = doc.extractionCoverage
                    val pages = mutableListOf<com.verumomnis.forensic.engine.ai.SealedPageText>()
                    val gaps = doc.visualForensicSummary.map { com.verumomnis.forensic.engine.ai.ExtractionGap(0, it) }.toMutableList()
                    val isPdf = doc.type.equals("pdf", true) || doc.type.equals("application/pdf", true) || doc.fileName.endsWith(".pdf", true)
                    if (isPdf && cov?.totalPages != null && cov.pages.isNotEmpty() && cov.totalPages == cov.pages.size &&
                        cov.pages.sortedBy { it.page }.map { it.page } == (1..cov.pages.size).toList()
                    ) {
                        cov.pages.sortedBy { it.page }.forEach { pe ->
                            val t = pe.extractedText.orEmpty()
                            if (t.isBlank()) gaps += com.verumomnis.forensic.engine.ai.ExtractionGap(pe.page, "${pe.status}:${pe.reason}")
                            pages += com.verumomnis.forensic.engine.ai.SealedPageText(pe.page, t, Sha512.hash(t))
                        }
                        cov.documentFailure?.let { gaps += com.verumomnis.forensic.engine.ai.ExtractionGap(0, it) }
                    } else if (!isPdf) {
                        val decoded = String(bytes, Charsets.UTF_8)
                        if (decoded.isNotBlank() && decoded.toByteArray(Charsets.UTF_8).contentEquals(bytes)) {
                            pages += com.verumomnis.forensic.engine.ai.SealedPageText(1, decoded, Sha512.hash(decoded))
                        }
                    }
                    if (pages.isNotEmpty()) {
                        fallbackDocs += com.verumomnis.forensic.engine.ai.SealedDocumentInput(
                            id = doc.evidenceId,
                            title = doc.fileName,
                            sealId = doc.sealId?.takeIf { it.isNotBlank() } ?: seal.shortcode,
                            originalSha512 = doc.sha512,
                            pages = pages,
                            gaps = gaps,
                            originalBytes = bytes,
                            track = track,
                            hasOtsReceipt = doc.hasOtsReceipt
                        )
                    }
                }
                val uniqueDocs = fallbackDocs.distinctBy { it.id }
                if (uniqueDocs.isEmpty()) null else com.verumomnis.forensic.engine.ai.ConstitutionalExtractionEngine.runExtraction(
                    constitution = snap,
                    documents = uniqueDocs,
                    model = object : com.verumomnis.forensic.engine.ai.ConstitutionalAiModel {
                        override val modelId: String = com.verumomnis.forensic.engine.ai.ConstitutionalExtractionEngine.NO_MODEL_ID
                        override fun extract(request: com.verumomnis.forensic.engine.ai.ExtractionRequest) =
                            com.verumomnis.forensic.engine.ai.ModelExtractionBatch(
                                failure = "ON_DEVICE_AI_MODEL_UNAVAILABLE: $aiFailureStatus"
                            )
                        override fun attack(
                            candidate: com.verumomnis.forensic.engine.ai.Candidate,
                            request: com.verumomnis.forensic.engine.ai.ExtractionRequest
                        ) = com.verumomnis.forensic.engine.ai.AntithesisResult(
                            verdict = "INSUFFICIENT",
                            reasons = listOf("On-device AI model unavailable ($aiFailureStatus); antithesis not run."),
                            failure = "AI_MODEL_UNAVAILABLE"
                        )
                    },
                    reviewer = MissingHumanReviewer(),
                    structuralInspector = structuralInspector,
                    track = track,
                    preparedAt = now,
                    sealedAt = now,
                    maxSingleExtractions = 1,
                    maxPairedComparisons = 0
                )
            }.getOrNull()
        }
        val protocolAiForPdf = verifiedAiResult ?: protocolFallbackResult
        vault?.let { v ->
            if (protocolAiForPdf != null) {
                val sourceDisplay = trackedDocuments.firstOrNull()?.fileName ?: caseName.ifBlank { "document" }
                runCatching {
                    val reportPdf = com.verumomnis.forensic.pdf.ProtocolV34PdfSealer.buildAndSeal(
                        "REPORT", protocolAiForPdf.releasedReport, protocolAiForPdf.manifest
                    )
                    if (!reportPdf.layoutVerified) android.util.Log.e("ForensicService", "Protocol REPORT layout failed: " + reportPdf.layoutViolations.joinToString(" | "))
                    if (reportPdf.layoutVerified && reportPdf.pdfBytes.isNotEmpty()) {
                        val f = com.verumomnis.forensic.pdf.SealedOutputNames.createUniqueFile(
                            v.reportsSealed,
                            com.verumomnis.forensic.pdf.SealedOutputNames.protocolReport(sourceDisplay, reportPdf.sealId)
                        )
                        f.writeBytes(reportPdf.pdfBytes)
                        protocolReportPdfPath = f.absolutePath
                        protocolReportSealId = reportPdf.sealId
                        protocolReportSha512 = reportPdf.sha512
                        protocolLayoutVerified = true
                        protocolReportPages = reportPdf.pageCount
                        v.storeSeal("seal_${reportPdf.sealId}.json", org.json.JSONObject()
                            .put("sealId", reportPdf.sealId).put("kind", "REPORT")
                            .put("voSeal2Hash", reportPdf.voSeal2Hash).put("sha512", reportPdf.sha512)
                            .put("origTextSha512", reportPdf.origTextSha512).put("pageCount", reportPdf.pageCount)
                            .put("layoutVerified", reportPdf.layoutVerified).put("dateLine", reportPdf.dateLine)
                            .put("anchoring", "not performed").put("verifyUrl", reportPdf.verifyUrl)
                            .put("protocolSealId", protocolAiForPdf.manifest.protocolSealId).toString())
                        v.storeFinding("protocol_report_${reportPdf.sealId}.txt", protocolAiForPdf.releasedReport)
                    }
                }.onFailure { android.util.Log.e("ForensicService", "Protocol REPORT PDF seal threw", it) }
                runCatching {
                    val ledgerPdf = com.verumomnis.forensic.pdf.ProtocolV34PdfSealer.buildAndSeal(
                        "LEDGER", protocolAiForPdf.ledgerReport, protocolAiForPdf.manifest
                    )
                    if (!ledgerPdf.layoutVerified) android.util.Log.e("ForensicService", "Protocol LEDGER layout failed: " + ledgerPdf.layoutViolations.joinToString(" | "))
                    if (ledgerPdf.layoutVerified && ledgerPdf.pdfBytes.isNotEmpty()) {
                        val f = com.verumomnis.forensic.pdf.SealedOutputNames.createUniqueFile(
                            v.reportsSealed,
                            com.verumomnis.forensic.pdf.SealedOutputNames.protocolLedger(sourceDisplay, ledgerPdf.sealId)
                        )
                        f.writeBytes(ledgerPdf.pdfBytes)
                        protocolLedgerPdfPath = f.absolutePath
                        protocolLedgerSealId = ledgerPdf.sealId
                        v.storeSeal("seal_${ledgerPdf.sealId}.json", org.json.JSONObject()
                            .put("sealId", ledgerPdf.sealId).put("kind", "LEDGER")
                            .put("voSeal2Hash", ledgerPdf.voSeal2Hash).put("sha512", ledgerPdf.sha512)
                            .put("origTextSha512", ledgerPdf.origTextSha512).put("pageCount", ledgerPdf.pageCount)
                            .put("layoutVerified", ledgerPdf.layoutVerified).put("dateLine", ledgerPdf.dateLine)
                            .put("anchoring", "not performed").put("verifyUrl", ledgerPdf.verifyUrl)
                            .put("protocolSealId", protocolAiForPdf.manifest.protocolSealId).toString())
                        v.storeFinding("protocol_ledger_${ledgerPdf.sealId}.txt", protocolAiForPdf.ledgerReport)
                    }
                }.onFailure { android.util.Log.e("ForensicService", "Protocol LEDGER PDF seal threw", it) }
            }
        }
        val aiOut = verifiedAiResult
        return ScanResult(
            findings = councilFindings,
            seal = seal,
            g3Registry = g3Review.registry,
            constitutionalAiResult = aiOut,
            constitutionalAiStatus = aiOut?.status ?: g3Review.status,
            constitutionalAiJsonPath = constitutionalAiJsonPath,
            protocolExtractionResult = protocolAiForPdf,
            protocolReportPdfPath = protocolReportPdfPath,
            protocolReportSealId = protocolReportSealId,
            protocolReportSha512 = protocolReportSha512,
            protocolLedgerPdfPath = protocolLedgerPdfPath,
            protocolLedgerSealId = protocolLedgerSealId,
            protocolLayoutVerified = protocolLayoutVerified && protocolLedgerPdfPath != null,
            protocolReportPages = protocolReportPages,
            b2VisualSummary = trackedDocuments.flatMap { it.visualForensicSummary }
        )
    }

    private fun preserveOriginal(vault: EvidenceVault, document: EvidenceDocument) {
        val supplied = document.originalBytes
        // Never let a mismatched caller-supplied array occupy its claimed hash slot.
        if (supplied != null) {
            check(Sha512.hash(supplied) == document.sha512) {
                "Uploaded original bytes do not match the declared SHA-512; nothing was stored."
            }
        }
        val contentName = contentAddressedOriginalName(document)
        if (supplied != null && !vault.hasEvidence(contentName)) {
            vault.storeEvidence(contentName, supplied)
        } else if (supplied == null && !vault.hasEvidence(contentName)) {
            val legacyName = originalNames(document).drop(1).firstOrNull(vault::hasEvidence)
                ?: throw IllegalStateException("Authenticated original bytes are unavailable in the vault.")
            val legacy = vault.readEvidence(legacyName)
            check(Sha512.hash(legacy) == document.sha512) {
                "Legacy original $legacyName does not match the sealed SHA-512."
            }
            vault.storeEvidence(contentName, legacy)
        }
        val persisted = vault.readEvidence(contentName)
        check(Sha512.hash(persisted) == document.sha512) {
            "Persisted original does not match the sealed SHA-512."
        }
        if (supplied != null) {
            check(persisted.contentEquals(supplied)) { "Persisted original differs from the uploaded source." }
        }
    }

    private fun contentAddressedOriginalName(document: EvidenceDocument): String =
        "original_${document.sha512}"

    private fun originalNames(document: EvidenceDocument): List<String> = listOf(
        contentAddressedOriginalName(document),
        "${document.evidenceId}_${document.fileName}",
        document.fileName,
        "pdf_source_${document.sha512}.pdf"
    ).distinct()

    private fun jsonString(s: String): String = buildString {
        append('"')
        for (ch in s) {
            when {
                ch == '\\' -> append("\\\\")
                ch == '"' -> append("\\\"")
                ch == '\n' -> append("\\n")
                ch == '\r' -> append("\\r")
                ch == '\t' -> append("\\t")
                ch < ' ' -> append("\\u%04x".format(ch.code))
                else -> append(ch)
            }
        }
        append('"')
    }

    fun verify(bytes: ByteArray, seal: SealRecord): VerificationResult =
        EvidenceSealer.verify(bytes, seal)
}
