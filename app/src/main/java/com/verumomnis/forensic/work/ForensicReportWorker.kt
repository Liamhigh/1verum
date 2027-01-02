package com.verumomnis.forensic.work

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.work.CoroutineWorker
import androidx.work.Data
import androidx.work.ForegroundInfo
import androidx.work.WorkerParameters
import com.verumomnis.forensic.MainActivity
import com.verumomnis.forensic.R
import com.verumomnis.forensic.engine.EvidenceDocument
import com.verumomnis.forensic.engine.FindingsJsonEmitter
import com.verumomnis.forensic.engine.ForensicService
import com.verumomnis.forensic.engine.PageSight
import com.verumomnis.forensic.engine.PdfOcrExtractor
import com.verumomnis.forensic.engine.PdfPageSight
import com.verumomnis.forensic.engine.ReportGenerator
import com.verumomnis.forensic.engine.SigningPlaceReader
import com.verumomnis.forensic.engine.SigningPlaces
import com.verumomnis.forensic.engine.SigningReadings
import com.verumomnis.forensic.identity.IdentityService
import com.verumomnis.forensic.model.GpsRecord
import com.verumomnis.forensic.pdf.SealedPdfExporter
import com.verumomnis.forensic.vault.EvidenceVault
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChangedBy
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.time.Instant

/**
 * Continues PDF extraction and report generation independently of the Activity.
 * The source remains in the encrypted evidence vault; only its fingerprint and
 * non-secret link metadata are stored in WorkManager's input database.
 */
class ForensicReportWorker @JvmOverloads internal constructor(
    context: Context,
    params: WorkerParameters,
    private val vault: EvidenceVault = EvidenceVault(context),
    private val identity: IdentityService = IdentityService(context),
    private val extractPdf: (File, (com.verumomnis.forensic.engine.PdfPageProgress) -> Unit) -> com.verumomnis.forensic.engine.PdfExtractionResult =
        { file, progress -> PdfOcrExtractor(context, onPageProgress = progress).extractWithCoverage(file) },
    private val writeReport: (com.verumomnis.forensic.model.ForensicReport, String) -> File =
        { report, sourceName -> SealedPdfExporter(context).exportReport(report, sourceName) },
    private val anchorReport: (String) -> com.verumomnis.forensic.model.OtsAnchorResult =
        { hash -> com.verumomnis.forensic.blockchain.OpenTimestampsService.anchor(hash) },
    private val ensureAiModel: suspend (Context) -> com.verumomnis.forensic.engine.llm.ModelProvisionOutcome =
        { ctx -> com.verumomnis.forensic.engine.llm.ModelAutoProvisioner.ensureForReport(ctx) },
    private val aiLimitMillis: Long = ReportAiRun.LIMIT_MILLIS,
    private val openPages: (File) -> PageSight = { PdfPageSight(it) }
) : CoroutineWorker(context, params) {
    companion object {
        const val INPUT_SOURCE_SHA512 = "source_sha512"
        const val INPUT_SOURCE_NAME = "source_name"
        const val INPUT_LINK_ID = "link_id"
        const val INPUT_VENUE_CODE = "venue_code"
        const val INPUT_GPS_LATITUDE = "gps_latitude"
        const val INPUT_GPS_LONGITUDE = "gps_longitude"
        const val INPUT_GPS_ACCURACY = "gps_accuracy"
        const val INPUT_GPS_ALTITUDE = "gps_altitude"
        const val INPUT_GPS_TIMESTAMP = "gps_timestamp"

        const val PROGRESS_STAGE = "stage"
        const val PROGRESS_DETAIL = "detail"
        const val PROGRESS_PERCENT = "percent"
        const val PROGRESS_PAGE = "page"
        const val PROGRESS_TOTAL_PAGES = "total_pages"
        /** True while the AI is at work, so the report can be finished early. */
        const val PROGRESS_AI_WORKING = "ai_working"

        const val OUTPUT_REFERENCE = "report_reference"
        const val OUTPUT_REPORT_PATH = "report_path"
        const val OUTPUT_OTS_PATH = "report_ots_path"
        const val OUTPUT_SCAN_PATH = "scan_snapshot_path"
        const val OUTPUT_PDF_PATH = "report_pdf_path"
        const val OUTPUT_SOURCE_NAME = "source_name"
        const val OUTPUT_LINK_ID = "link_id"
        const val OUTPUT_ERROR = "error"
        const val OUTPUT_AI_NOTE = "ai_note"
        const val STAGE_AI_MODEL = "On-device AI"
        const val STAGE_ANALYSING = "Analysing evidence"

        /** Not a fault: the person has not turned the phone's AI on. */
        const val NOTE_AI_OFF = "The forensic engine made this report, from every page it could read. " +
            "The AI on this phone is turned off, so no AI took part."

        private const val CHANNEL_ID = "forensic_report_progress"
        private const val CHANNEL_NAME = "Forensic report progress"
    }

    private val notificationId = (id.hashCode() and 0x3fffffff).coerceAtLeast(1)
    private val notifications by lazy { NotificationManagerCompat.from(applicationContext) }
    private var savedReportPath: String? = null
    private var savedReference: String? = null
    private var savedScanPath: String? = null

    override suspend fun getForegroundInfo(): ForegroundInfo {
        createNotificationChannel()
        return foregroundInfo("Starting report", "Preparing the sealed evidence", 1)
    }

    override suspend fun doWork(): Result {
        createNotificationChannel()
        setForeground(foregroundInfo("Starting report", "Preparing the sealed evidence", 1))

        val sha512 = inputData.getString(INPUT_SOURCE_SHA512).orEmpty()
        val sourceName = inputData.getString(INPUT_SOURCE_NAME).orEmpty()
        val linkId = inputData.getString(INPUT_LINK_ID).orEmpty()
        val venueCode = inputData.getString(INPUT_VENUE_CODE)
        val gpsLatitude = inputData.getDouble(INPUT_GPS_LATITUDE, Double.NaN)
        val gpsLongitude = inputData.getDouble(INPUT_GPS_LONGITUDE, Double.NaN)
        val gps = if (gpsLatitude.isFinite() && gpsLongitude.isFinite()) {
            GpsRecord(
                latitude = gpsLatitude,
                longitude = gpsLongitude,
                accuracy = inputData.getDouble(INPUT_GPS_ACCURACY, 0.0),
                altitude = inputData.getDouble(INPUT_GPS_ALTITUDE, 0.0),
                timestamp = inputData.getString(INPUT_GPS_TIMESTAMP).orEmpty()
            )
        } else null
        if (!sha512.matches(Regex("[a-fA-F0-9]{128}")) || sourceName.isBlank() || linkId.isBlank()) {
            return failure("The saved report job is missing required source information.")
        }

        val sourceFile = File(applicationContext.cacheDir, "forensic-report-$id.pdf")
        try {
            val sourceArtifact = File(vault.evidenceRaw, "pdf_source_$sha512.pdf")
            require(sourceArtifact.isFile) { "The saved original PDF could not be found in the vault." }
            publish("Waiting for seal", "Keeping the report job active while the sealed PDF is saved", 2)
            var sealedLink: com.verumomnis.forensic.model.LinkedDocumentRecord? = null
            for (attempt in 0 until 300) {
                if (isStopped) throw CancellationException("Report work was stopped.")
                val link = vault.listDocumentLinks().firstOrNull { it.id == linkId }
                    // The vault was emptied or this document was deleted: stop now
                    // instead of holding the screen in a waiting state.
                    ?: error("This document is no longer in the Evidence Vault. No report was created.")
                val sealedFile = link.sealedPdfPath?.let { path ->
                    runCatching { vault.resolveDocumentPath(path) }.getOrNull()
                }
                // A verified already-sealed original is analysed as-is; it is never resealed.
                if (link.sourceAlreadySealed || sealedFile?.isFile == true && sealedFile.length() > 0L) {
                    sealedLink = link
                    break
                }
                delay(2_000)
            }
            val linkForReport = requireNotNull(sealedLink) {
                "The sealed PDF was not ready within ten minutes. The original remains in the vault."
            }
            vault.materializeEvidence(sourceArtifact.name, sourceFile)
            require(com.verumomnis.forensic.crypto.Sha512.hash(sourceFile).equals(sha512, ignoreCase = true)) {
                "The saved original PDF fingerprint did not match; analysis stopped."
            }

            publish("Extracting PDF", "Reading original pages", 5)
            val extraction = extractPdf(sourceFile) { progress ->
                if (isStopped) throw CancellationException("Report work was stopped.")
                val percent = if (progress.totalPages > 0) {
                    if (progress.checkingTextLayer) 5 + 15 * progress.page / progress.totalPages
                    else (20 + (50 * (progress.page - if (progress.inProgress) 1 else 0) / progress.totalPages)).coerceIn(20, 70)
                } else 8
                val detail = when {
                    progress.checkingTextLayer -> "Checking PDF text · page ${progress.page} of ${progress.totalPages}"
                    progress.inProgress && progress.pictures -> "Reading the picture on page ${progress.page} of ${progress.totalPages} with on-device OCR"
                    progress.inProgress -> "Reading scanned page ${progress.page} of ${progress.totalPages} with on-device OCR"
                    progress.status == com.verumomnis.forensic.model.PageReadStatus.OCR -> "OCR page ${progress.page} done (${progress.page}/${progress.totalPages})"
                    progress.status == com.verumomnis.forensic.model.PageReadStatus.TEXT_LAYER -> "Page ${progress.page} read from PDF text (${progress.page}/${progress.totalPages})"
                    else -> "Page ${progress.page} of ${progress.totalPages}: ${progress.status.name.lowercase()} · review required"
                }
                publish(
                    "Extracting PDF",
                    detail,
                    percent,
                    progress.page,
                    progress.totalPages
                )
            }
            publish("Visual B2 check", "Inspecting PDF structure, page pixels and running OCR cross-checks", 71)
            val visual = runCatching {
                com.verumomnis.forensic.engine.PdfVisualForensics(applicationContext).inspectPdf(
                    sourceFile, extraction.coverage, sourceName = sourceName,
                    onProgress = { stage, done, total -> publish(stage, "Visual B2 screening page $done of $total", 71, done, total) }
                )
            }.getOrNull()
            val baseCoverage = extraction.coverage
            var mergedAny = false
            val mergedPages = baseCoverage.pages.map { pe ->
                val ocr = visual?.ocrTextByPage?.get(pe.page)
                if (!ocr.isNullOrBlank() && pe.extractedText.isNullOrBlank() &&
                    pe.status in setOf(com.verumomnis.forensic.model.PageReadStatus.UNREAD,
                        com.verumomnis.forensic.model.PageReadStatus.FAILED,
                        com.verumomnis.forensic.model.PageReadStatus.SKIPPED)
                ) {
                    mergedAny = true
                    pe.copy(
                        status = com.verumomnis.forensic.model.PageReadStatus.OCR,
                        reason = "visual B2 OCR cross-check",
                        extractedText = ocr,
                        extractedChars = ocr.length,
                        ocrAttempted = true
                    )
                } else pe
            }
            val effectiveCoverage = if (mergedAny) baseCoverage.copy(pages = mergedPages) else baseCoverage
            val effectiveText = if (mergedAny) {
                mergedPages.sortedBy { it.page }.mapNotNull { it.extractedText?.takeIf { t -> t.isNotBlank() } }.joinToString("\n\n")
            } else extraction.text
            vault.storePdfExtraction("DOC001", sourceName, sha512, effectiveCoverage)
            require(effectiveText.isNotBlank()) {
                "No readable text was extracted. No report was created. ${extraction.coverage.summary()}"
            }

            var aiNote: String? = null
            val phoneAiOn = com.verumomnis.forensic.engine.llm.ModelAutoProvisioner.isTurnedOn(applicationContext)
            if (!phoneAiOn && !com.verumomnis.forensic.llm.Gemma3RuntimeProvider.runtime.isAvailable()) {
                aiNote = NOTE_AI_OFF
            } else if (!com.verumomnis.forensic.llm.Gemma3RuntimeProvider.runtime.isAvailable()) {
                publish(STAGE_AI_MODEL, "Checking that the AI model is on this phone", 72)
                val outcome = coroutineScope {
                    val watcher = launch {
                        com.verumomnis.forensic.engine.llm.ModelAutoProvisioner.status
                            .filter {
                                it.state == com.verumomnis.forensic.engine.llm.ModelProvisionStatus.State.RUNNING ||
                                    it.state == com.verumomnis.forensic.engine.llm.ModelProvisionStatus.State.WAITING_FOR_WIFI
                            }
                            .distinctUntilChangedBy { it.state to (it.progress * 100).toInt() }
                            .collect { publish(STAGE_AI_MODEL, it.detail, 72) }
                    }
                    try {
                        ensureAiModel(applicationContext)
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (error: Exception) {
                        android.util.Log.w("ForensicReportWorker", "The AI model could not be prepared", error)
                        null
                    } finally {
                        watcher.cancel()
                    }
                }
                if (outcome?.ready != true) {
                    aiNote = "This report was made without the on-device AI. " +
                        (outcome?.status?.detail ?: "The AI model could not be prepared.") +
                        " When Settings says the model is loaded, scan the document again."
                }
            }
            publish(
                STAGE_ANALYSING,
                if (aiNote == null || aiNote == NOTE_AI_OFF) "Running the forensic checks on every page" else "Running the forensic checks without the on-device AI",
                73
            )
            // Workers may restart before an Activity exists. Use the same verified
            // local rules and already-installed runtime as an interactive scan.
            val ruleRegistry = com.verumomnis.forensic.update.RuleRegistry.getInstance(applicationContext)
            val localRules = com.verumomnis.forensic.update.LocalRuleStore.getInstance(applicationContext)
            com.verumomnis.forensic.engine.contradiction.ContradictionDetectors.downloadedRulesProvider = {
                com.verumomnis.forensic.update.DownloadedRules.merged(
                    ruleRegistry.currentRules(), localRules.promotedRules()
                )
            }
            if (phoneAiOn && !com.verumomnis.forensic.llm.Gemma3RuntimeProvider.runtime.isAvailable()) {
                com.verumomnis.forensic.llm.LlamaCppGemma3Runtime.discover(applicationContext.filesDir)?.let {
                    com.verumomnis.forensic.llm.Gemma3RuntimeProvider.runtime = it
                }
            }
            val runtime = com.verumomnis.forensic.llm.Gemma3RuntimeProvider.runtime
            val aiRun = ReportAiRun(aiLimitMillis, setModelStopped = runtime::setStopped, progress = runtime::progress, readsOnly = runtime.fillsForms)
            // Report time is the time of THIS analysis, never the earlier seal time.
            val now = Instant.now()
            val pageSealReferences = com.verumomnis.forensic.seal.PresealedDocumentCheck.findPageSealReferences(
                extraction.coverage.pages.mapNotNull { page -> page.extractedText?.let { page.page to it } },
                ownSealIds = setOfNotNull(linkForReport.sealId)
            )
            val earlierReports = vault.listDocumentLinks()
                .filter { other ->
                    other.id != linkId && !other.reportReference.isNullOrBlank() &&
                        (other.sourceSha512.equals(sha512, ignoreCase = true) ||
                            other.sealedSha512?.equals(sha512, ignoreCase = true) == true ||
                            (linkForReport.sealedSha512 != null &&
                                other.sealedSha512?.equals(linkForReport.sealedSha512, ignoreCase = true) == true))
                }
                .mapNotNull { it.reportReference }
                .distinct()
            val provenance = ReportProvenance.lines(
                link = linkForReport,
                analysedSha512 = sha512,
                reportTime = now,
                pageSealReferences = pageSealReferences,
                earlierReportReferences = earlierReports
            )
            val document = EvidenceDocument(
                evidenceId = "DOC001",
                fileName = sourceName,
                type = "pdf",
                text = effectiveText,
                sha512 = sha512,
                gps = gps,
                creatorTool = visual?.creatorTool,
                extractionCoverage = effectiveCoverage,
                visualForensicSignals = visual?.signals.orEmpty(),
                visualForensicSummary = visual?.summaryLines.orEmpty(),
                originalBytes = linkForReport.sourcePath?.let { path ->
                    runCatching { vault.readDocumentBytes(path) }.getOrNull()
                },
                sealId = linkForReport.sealId,
                hasOtsReceipt = com.verumomnis.forensic.seal.AnchorWording.hasReceipt(linkForReport.timestampSubmission, linkForReport.timestampProofPath)
            )
            val pageTextsMap = effectiveCoverage.pages.mapNotNull { pe ->
                pe.extractedText?.takeIf { it.isNotBlank() }?.let { pe.page to it }
            }.toMap()
            val signing = readSigningPlaces(sourceFile, pageTextsMap, runtime, aiRun)
            var analysisStep = 0
            val scan = withAi(aiRun) {
                ForensicService.scan(
                    documents = listOf(document),
                    now = now,
                    vault = vault,
                    caseName = com.verumomnis.forensic.pdf.SealedOutputNames.sourceStem(sourceName),
                    selectedVenueCode = venueCode,
                    constitution = com.verumomnis.forensic.core.AndroidConstitutionV8.load(applicationContext),
                    aiRun = aiRun,
                    onStep = { step ->
                        if (isStopped) throw CancellationException("Report work was stopped.")
                        analysisStep++
                        publish(STAGE_ANALYSING, step, (73 + analysisStep).coerceAtMost(85))
                    }
                )
            }
            if (aiNote == null) aiNote = aiRun.note()
            val signedScanSeal = identity.signSeal(scan.seal)?.let { scan.seal.copy(identityProof = it) }
                ?: scan.seal
            val snapshotFile = File(vault.findings, "report_work_$id.json")
            snapshotFile.writeText(Json.encodeToString(
                ReportWorkSnapshot(
                    scan.findings, signedScanSeal, scan.g3Registry?.allRecords().orEmpty(),
                    scan.constitutionalAiResult ?: scan.protocolExtractionResult, scan.constitutionalAiStatus, scan.constitutionalAiJsonPath
                )
            ))
            savedScanPath = snapshotFile.absolutePath

            publish("Writing report", "Preparing the sealed forensic PDF", 86)
            val device = identity.deviceIdentity() ?: identity.initializeDevice()
            val caseStem = com.verumomnis.forensic.pdf.SealedOutputNames.sourceStem(sourceName)
            val findingsName = FindingsJsonEmitter.findingsFileName(caseStem, now)
            val findingsPath = File(vault.findings, findingsName).absolutePath
            // The on-device AI picks out passages; the engine tells the story. In tests its own prose changed who paid whom.
            val writeWithAi = runtime.isAvailable() && !runtime.fillsForms && aiRun.mayStart(com.verumomnis.forensic.engine.ai.AiStage.WRITING)
            if (writeWithAi) aiRun.starting(com.verumomnis.forensic.engine.ai.AiStage.WRITING, 0, 1)
            val unsigned = withAi(aiRun) { ReportGenerator.generate(
                findings = scan.findings,
                caseName = com.verumomnis.forensic.pdf.SealedOutputNames.sourceStem(sourceName),
                now = now,
                deviceId = device.deviceId,
                publicKeyFingerprint = device.publicKeyFingerprint,
                findingsJsonPath = findingsPath,
                narrativeWriter = com.verumomnis.forensic.engine.NarrativeWriterSelector.select(
                    reportWriterModel = null,
                    hasResearch = false,
                    gemma3RuntimeAvailable = writeWithAi
                ),
                sourceProvenance = provenance,
                constitutionalAi = scan.constitutionalAiResult ?: scan.protocolExtractionResult,
                constitutionalAiStatus = scan.constitutionalAiStatus
            ) }
            val signedReport = identity.signSeal(unsigned.seal)?.let { proof ->
                unsigned.copy(seal = unsigned.seal.copy(identityProof = proof))
            } ?: unsigned
            savedReportPath = vault.storeReport(signedReport).absolutePath
            vault.storeSeal(
                "seal_${signedReport.seal.shortcode}.json",
                Json.encodeToString(signedReport.seal)
            )
            savedReference = signedReport.reference
            val parentLink = vault.listDocumentLinks().singleOrNull { it.id == linkId }
                ?: error("The source document's vault record is missing.")
            vault.saveDocumentLink(parentLink.copy(reportReference = signedReport.reference))
            vault.storeFinding(
                "${signedReport.reference}_${now.toEpochMilli()}_report.txt",
                signedReport.body
            )
            val legacyPdf = vault.retainReportPdf(writeReport(signedReport, sourceName))

            // Primary forensic report PDF: AI Rules v5.2.7 (v3-4 aligned) navy-and-gold memo report,
            // composed from the v3-4 extraction manifest, B2 visual/OCR/structural audit and v5.2.7
            // integrity detectors, acceptance-verified (T1–T14) and VO-SEAL2 sealed.
            publish("Writing report", "Composing and sealing v5.2.7 forensic report PDF", 87)
            val v527SealId = "VO-" + com.verumomnis.forensic.crypto.Sha512.hash("v527-${sha512}-${now.toEpochMilli()}").take(12).uppercase()
            val zdtSast = java.time.ZonedDateTime.ofInstant(now, java.time.ZoneId.of("Africa/Johannesburg"))
            val dateLineV527 = zdtSast.format(java.time.format.DateTimeFormatter.ofPattern("d MMMM uuuu", java.util.Locale.ENGLISH)) + " (SAST, UTC+2)"
            val textLayerCount = effectiveCoverage.pages.count { it.textLayerChars > 0 || it.status == com.verumomnis.forensic.model.PageReadStatus.TEXT_LAYER }
            val ocrCount = effectiveCoverage.pages.count { it.status == com.verumomnis.forensic.model.PageReadStatus.OCR || it.picturesRead > 0 }
            val unreadPages = effectiveCoverage.pages.filter { it.status == com.verumomnis.forensic.model.PageReadStatus.UNREAD || it.status == com.verumomnis.forensic.model.PageReadStatus.FAILED }.map { it.page }
            val jurText = com.verumomnis.forensic.engine.V527ReportComposer.jurisdictionsNamed(pageTextsMap.values)
            val v527Composed = com.verumomnis.forensic.engine.V527ReportComposer.build(
                com.verumomnis.forensic.engine.V527ReportInput(
                    sourceName = sourceName,
                    sourceSha512 = sha512,
                    sourceSizeBytes = runCatching { linkForReport.sourcePath?.let { vault.resolveDocumentPath(it) }?.takeIf { it.isFile }?.length() }.getOrNull() ?: 0L,
                    totalPages = effectiveCoverage.totalPages ?: pageTextsMap.size,
                    outerSealId = visual?.outerSealId ?: linkForReport.sealId,
                    creatorTool = visual?.creatorTool,
                    producerTool = visual?.producerTool,
                    creationDateText = visual?.creationDateText,
                    modificationDateText = visual?.modificationDateText,
                    sealRanges = visual?.sealRanges.orEmpty(),
                    textLayerPages = textLayerCount,
                    ocrPages = ocrCount,
                    pagesPixelScreened = visual?.pagesVisuallyScreened ?: 0,
                    pagesOcrCrossChecked = visual?.pagesOcrCrossChecked ?: 0,
                    pagesStructurallyInspected = visual?.pagesStructurallyInspected ?: (effectiveCoverage.totalPages ?: pageTextsMap.size),
                    unreadPageNumbers = unreadPages,
                    extractionCoverageSummary = effectiveCoverage.summary(),
                    integrityIndicators = visual?.signals ?: document.visualForensicSignals,
                    b2SummaryLines = visual?.summaryLines ?: scan.b2VisualSummary,
                    pageTexts = pageTextsMap,
                    signing = signing,
                    constitutional = scan.constitutionalAiResult ?: scan.protocolExtractionResult,
                    legacyFindings = scan.findings,
                    sourceSealId = linkForReport.sealId,
                    reportReference = signedReport.reference,
                    reportSealId = v527SealId,
                    ledgerSealId = scan.protocolLedgerSealId ?: (scan.constitutionalAiResult ?: scan.protocolExtractionResult)?.manifest?.ledgerSealId.orEmpty(),
                    jurisdictionLabel = jurText,
                    hasOtsReceipt = com.verumomnis.forensic.seal.AnchorWording.hasReceipt(linkForReport.timestampSubmission, linkForReport.timestampProofPath),
                    aiModelLine = run {
                        val m = (scan.constitutionalAiResult ?: scan.protocolExtractionResult)?.manifest?.modelId
                        when {
                            m.isNullOrBlank() || m == com.verumomnis.forensic.engine.ai.ConstitutionalExtractionEngine.NO_MODEL_ID ->
                                "AI model: none ran for this report (" + (if (aiNote == NOTE_AI_OFF) "the AI on this phone is turned off" else "no on-device model was available") + "). The findings were produced by the deterministic forensic engine on this device. Evidence was processed on this device."
                            else ->
                                "AI model: $m, run on this device. Evidence was processed on this device and was not sent off the device for analysis."
                        }
                    },
                    now = zdtSast
                )
            )
            val v527Sealed = com.verumomnis.forensic.pdf.V527PdfSealer.buildAndSeal(
                applicationContext, v527Composed, v527SealId, dateLineV527,
                "https://verumglobal.foundation/verify.html?seal=$v527SealId",
                sourcePages = pageTextsMap
            )
            val v527ReportFile: File? = if (v527Sealed.pdfBytes.isNotEmpty()) {
                val targetName = com.verumomnis.forensic.pdf.SealedOutputNames.forensicReport(sourceName, v527SealId)
                val dst = com.verumomnis.forensic.pdf.SealedOutputNames.createUniqueFile(vault.reportsSealed, targetName)
                dst.outputStream().use { it.write(v527Sealed.pdfBytes) }
                vault.storeSeal(
                    "seal_${v527SealId}.json",
                    org.json.JSONObject()
                        .put("sealId", v527SealId)
                        .put("kind", "REPORT_V527")
                        .put("voSeal2Hash", v527Sealed.voSeal2Hash)
                        .put("sha512", v527Sealed.sha512)
                        .put("origTextSha512", v527Sealed.origTextSha512)
                        .put("pageCount", v527Sealed.pageCount)
                        .put("layoutVerified", v527Sealed.layoutVerified)
                        .put("protocolSealId", "VO-33126E9986AC")
                        .put("rulesVersion", "v5.2.7 (v3-4 aligned)")
                        .put("rulesHandoverSealId", "VO-6AE3D1034652")
                        .put("promotedDCount", v527Composed.promotedDCount)
                        .put("contextICount", v527Composed.contextICount)
                        .put("indicatorCount", v527Composed.indicatorCount)
                        .put("anchoring", "not performed")
                        .put("verifyUrl", "https://verumglobal.foundation/verify.html")
                        .toString()
                )
                dst
            } else {
                android.util.Log.e("ForensicReportWorker", "v5.2.7 PDF seal did not pass verification: layout=${v527Sealed.layoutViolations} acceptance=${v527Sealed.acceptanceFailures}")
                null
            }
            // Primary report link and UI output open the v3-4 sealed Report PDF (layout-verified,
            // VO-SEAL2 sealed); legacy companion export stays retained in reportsSealed as well.
            val reportPdfToLink: File = runCatching {
                val protoPath = if (v527ReportFile != null && v527ReportFile.isFile && v527ReportFile.length() > 0L) v527ReportFile.absolutePath else scan.protocolReportPdfPath
                val src = protoPath?.let { File(it) }
                if (src != null && src.isFile && src.length() > 0L) {
                    val targetName = if (v527ReportFile != null && src.absolutePath == v527ReportFile.absolutePath) src.name else com.verumomnis.forensic.pdf.SealedOutputNames.forensicReport(
                        sourceName, scan.protocolReportSealId ?: src.nameWithoutExtension
                    )
                    val dst = com.verumomnis.forensic.pdf.SealedOutputNames.createUniqueFile(vault.reportsSealed, targetName)
                    src.inputStream().use { input -> dst.outputStream().use { output -> input.copyTo(output) } }
                    dst
                } else legacyPdf
            }.getOrDefault(legacyPdf)
            val link = vault.listDocumentLinks().singleOrNull { it.id == linkId }
                ?: error("The source document's vault record is missing.")
            vault.saveDocumentLink(
                link.copy(
                    reportReference = signedReport.reference,
                    reportPdfPath = vault.documentPath(reportPdfToLink)
                )
            )

            publish("Timestamp", "Submitting the forensic report fingerprint", 98)
            val anchor = anchorReport(signedReport.seal.sha512)
            val anchorFile = File(vault.seals, "report_work_$id.ots.json")
            anchorFile.writeText(Json.encodeToString(anchor))
            anchor.otsProofBase64?.takeIf { it.isNotBlank() }?.let {
                vault.storeOtsProof(signedReport.seal.shortcode, it)
            }
            publish("Complete", "Report saved to the Evidence Vault", 100)
            postCompletionNotification(sourceName, signedReport.reference)
            return Result.success(
                Data.Builder()
                    .putString(OUTPUT_REFERENCE, signedReport.reference)
                    .putString(OUTPUT_REPORT_PATH, savedReportPath)
                    .putString(OUTPUT_OTS_PATH, anchorFile.absolutePath)
                    .putString(OUTPUT_SCAN_PATH, savedScanPath)
                    .putString(OUTPUT_PDF_PATH, reportPdfToLink.absolutePath)
                    .putString(OUTPUT_SOURCE_NAME, sourceName)
                    .putString(OUTPUT_LINK_ID, linkId)
                    .putString(OUTPUT_AI_NOTE, aiNote)
                    .build()
            )
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            android.util.Log.e("ForensicReportWorker", "Report generation failed", error)
            val message = error.message?.takeIf { it.isNotBlank() }
                ?: "The report could not be completed. The sealed source PDF remains in the vault."
            postFailureNotification(sourceName, message)
            return failure(message)
        } finally {
            sourceFile.delete()
        }
    }

    /**
     * Runs [work], a long call into the AI, while showing what it is doing. The call itself
     * cannot be interrupted, so a stopped job tells the model to give up its answer.
     */
    private suspend fun <T> withAi(run: ReportAiRun, work: () -> T): T = coroutineScope {
        val runtime = com.verumomnis.forensic.llm.Gemma3RuntimeProvider.runtime
        if (!runtime.isAvailable()) return@coroutineScope work()
        ReportAiRun.register(id, run)
        var finished = false
        val watcher = launch(Dispatchers.IO) {
            var shown = ""
            try {
                while (true) {
                    delay(2_000)
                    run.checkTime()
                    val text = run.describe(runtime.progress())
                    if (text != shown) {
                        shown = text
                        publish(STAGE_ANALYSING, text, 73 + 12 * run.percent() / 100, aiWorking = !run.ended())
                    }
                }
            } finally {
                if (!finished) run.abandon()
            }
        }
        try {
            work()
        } finally {
            finished = true
            watcher.cancel()
            withContext(NonCancellable) { watcher.join() }
            run.release()
            ReportAiRun.unregister(id)
        }
    }

    /**
     * The engine looks at the picture of each page that is to be signed or dated; the AI, where there is one, looks
     * after it. A page that cannot be opened is named in the report, and never stops it.
     */
    private suspend fun readSigningPlaces(
        source: File, pageTexts: Map<Int, String>, runtime: com.verumomnis.forensic.llm.Gemma3Runtime, aiRun: ReportAiRun
    ): SigningReadings? = withContext(Dispatchers.IO) {
        val pages = SigningPlaces.pages(pageTexts)
        if (pages.isEmpty()) return@withContext null
        var reader: SigningPlaceReader? = null
        try {
            openPages(source).use { sight ->
                val looking = SigningPlaceReader(sight) { page, of ->
                    if (isStopped) throw CancellationException("Report work was stopped.")
                    publish(STAGE_ANALYSING, "Looking at the signing places · page $page of $of", 73)
                }
                val measured = looking.measure(pageTexts)
                reader = looking
                if (!runtime.isAvailable()) measured else withAi(aiRun) { looking.look(runtime, aiRun) }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            android.util.Log.w("ForensicReportWorker", "The signing places could not be looked at", error)
            reader?.readings() ?: SigningReadings(emptyList(), notLookedAt = pages)
        }
    }

    private fun publish(
        stage: String,
        detail: String,
        percent: Int,
        page: Int = 0,
        totalPages: Int = 0,
        aiWorking: Boolean = false
    ) {
        val progress = Data.Builder()
            .putString(PROGRESS_STAGE, stage)
            .putString(PROGRESS_DETAIL, detail)
            .putInt(PROGRESS_PERCENT, percent)
            .putInt(PROGRESS_PAGE, page)
            .putInt(PROGRESS_TOTAL_PAGES, totalPages)
            .putBoolean(PROGRESS_AI_WORKING, aiWorking)
            .build()
        setProgressAsync(progress)
        runCatching {
            notifications.notify(notificationId, progressNotification(stage, detail, percent))
        }
    }

    private fun failure(message: String) = Result.failure(
        Data.Builder()
            .putString(OUTPUT_ERROR, message.take(2000))
            .putString(OUTPUT_REFERENCE, savedReference)
            .putString(OUTPUT_REPORT_PATH, savedReportPath)
            .putString(OUTPUT_SOURCE_NAME, inputData.getString(INPUT_SOURCE_NAME))
            .putString(OUTPUT_SCAN_PATH, savedScanPath)
            .putString(OUTPUT_LINK_ID, inputData.getString(INPUT_LINK_ID))
            .build()
    )

    private fun foregroundInfo(stage: String, detail: String, percent: Int): ForegroundInfo {
        val notification = progressNotification(stage, detail, percent)
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ForegroundInfo(notificationId, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            ForegroundInfo(notificationId, notification)
        }
    }

    private fun progressNotification(stage: String, detail: String, percent: Int) =
        NotificationCompat.Builder(applicationContext, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setContentTitle("Verum Omnis · Forensic report")
            .setContentText("$stage — $detail")
            .setStyle(NotificationCompat.BigTextStyle().bigText("$stage — $detail"))
            .setProgress(100, percent.coerceIn(0, 100), false)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(openAppPendingIntent())
            .build()

    private fun postCompletionNotification(sourceName: String, reference: String) {
        runCatching {
            notifications.notify(
                notificationId + 1,
                NotificationCompat.Builder(applicationContext, CHANNEL_ID)
                    .setSmallIcon(R.drawable.ic_launcher_foreground)
                    .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
                    .setContentTitle("Forensic report ready")
                    .setContentText("$sourceName · $reference")
                    .setAutoCancel(true)
                    .setContentIntent(openAppPendingIntent())
                    .build()
            )
        }
    }

    private fun postFailureNotification(sourceName: String, message: String) {
        runCatching {
            notifications.notify(
                notificationId + 1,
                NotificationCompat.Builder(applicationContext, CHANNEL_ID)
                    .setSmallIcon(R.drawable.ic_launcher_foreground)
                    .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
                    .setContentTitle("Forensic report needs attention")
                    .setContentText(sourceName.ifBlank { message })
                    .setStyle(NotificationCompat.BigTextStyle().bigText(message))
                    .setAutoCancel(true)
                    .setContentIntent(openAppPendingIntent())
                    .build()
            )
        }
    }

    private fun openAppPendingIntent(): PendingIntent {
        val intent = Intent(applicationContext, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra("open_evidence_vault", true)
        }
        return PendingIntent.getActivity(
            applicationContext,
            notificationId,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val manager = applicationContext.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            manager.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, CHANNEL_NAME, NotificationManager.IMPORTANCE_LOW).apply {
                    description = "Shows forensic PDF extraction progress and report completion."
                }
            )
        }
    }
}
