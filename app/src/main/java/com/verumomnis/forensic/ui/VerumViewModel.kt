package com.verumomnis.forensic.ui

import android.app.ActivityManager
import android.app.Application
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.content.FileProvider
import android.provider.OpenableColumns
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.LiveData
import androidx.lifecycle.Observer
import androidx.lifecycle.viewModelScope
import androidx.work.WorkInfo
import androidx.work.WorkManager
import com.verumomnis.forensic.blockchain.BlockchainService
import com.verumomnis.forensic.blockchain.OpenTimestampsService
import com.verumomnis.forensic.core.Constitution
import com.verumomnis.forensic.core.ConstitutionalPrompt
import com.verumomnis.forensic.core.DeviceTier
import com.verumomnis.forensic.core.Llm
import com.verumomnis.forensic.core.LlmRole
import com.verumomnis.forensic.core.ModelLoader
import com.verumomnis.forensic.engine.ai.Candidate
import com.verumomnis.forensic.engine.ai.ConstitutionalReviewStore
import com.verumomnis.forensic.engine.ai.ReviewResult
import com.verumomnis.forensic.engine.llm.Gemma3NativeReportWriter
import com.verumomnis.forensic.engine.llm.LlamaModel
import com.verumomnis.forensic.engine.llm.ModelCatalog
import com.verumomnis.forensic.engine.llm.SharedModelHolder
import com.verumomnis.forensic.engine.llm.ModelAutoProvisioner
import com.verumomnis.forensic.engine.llm.ModelDownloadManager
import com.verumomnis.forensic.llm.Gemma3RuntimeProvider
import com.verumomnis.forensic.llm.LlamaCppGemma3Runtime
import com.verumomnis.forensic.crypto.EvidenceSealer
import com.verumomnis.forensic.crypto.EvidenceSealer.VerificationResult
import com.verumomnis.forensic.identity.IdentityService
import com.verumomnis.forensic.engine.AntiHarassmentMonitor
import com.verumomnis.forensic.engine.AudioEvidence
import com.verumomnis.forensic.engine.EmailModule
import com.verumomnis.forensic.engine.EvidenceDocument
import com.verumomnis.forensic.engine.FindingsJsonEmitter
import com.verumomnis.forensic.engine.ForensicService
import com.verumomnis.forensic.engine.GuardianBrain
import com.verumomnis.forensic.engine.JurisdictionService
import com.verumomnis.forensic.engine.MediaEvidence
import com.verumomnis.forensic.engine.ReportGenerator
import com.verumomnis.forensic.engine.ScanResult
import com.verumomnis.forensic.engine.TaxModule
import com.verumomnis.forensic.model.ForensicFindings
import com.verumomnis.forensic.model.ForensicReport
import com.verumomnis.forensic.model.GuardianAssessment
import com.verumomnis.forensic.model.GpsRecord
import com.verumomnis.forensic.model.ResearchFindings
import com.verumomnis.forensic.model.ResearchTrigger
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import com.verumomnis.forensic.model.HarassmentVerdict
import com.verumomnis.forensic.model.OtsAnchorResult
import com.verumomnis.forensic.model.OtsStatus
import com.verumomnis.forensic.model.OtsVerifyResult
import com.verumomnis.forensic.model.SealedEmail
import com.verumomnis.forensic.core.SettingsRepository
import com.verumomnis.forensic.ojrs.DeepResearchEngine
import com.verumomnis.forensic.ojrs.JudicialPairingService
import com.verumomnis.forensic.ojrs.WebSearchService
import com.verumomnis.forensic.model.Contradiction
import com.verumomnis.forensic.model.BundleDocumentProvenance
import com.verumomnis.forensic.trust.TrustEngine
import com.verumomnis.forensic.trust.TrustScore
import com.verumomnis.forensic.pdf.SealedPdfExporter
import com.verumomnis.forensic.pdf.SealedOutputNames
import com.verumomnis.forensic.pdf.PdfBundleBuilder
import com.verumomnis.forensic.pdf.PdfBundleInput
import com.verumomnis.forensic.security.SilenceLedger
import com.verumomnis.forensic.seal.AudioSeal
import com.verumomnis.forensic.seal.DocumentSealer
import com.verumomnis.forensic.seal.OpenTimestampsClient
import com.verumomnis.forensic.seal.SealMetadataCodec
import com.verumomnis.forensic.seal.SealVerifier
import com.verumomnis.forensic.seal.AnchorUpgrader
import com.verumomnis.forensic.vault.CaseMemory
import com.verumomnis.forensic.vault.EvidenceVault
import com.verumomnis.forensic.work.ForensicReportWorkScheduler
import com.verumomnis.forensic.work.ForensicReportWorker
import com.verumomnis.forensic.work.DocumentSealScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import kotlinx.coroutines.launch
import java.io.File
import java.time.Instant
import java.util.TimeZone
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean

data class FileEntry(
    val name: String,
    val type: String,
    val status: String,
    val sha512: String = "",
    val gps: String = ""
)

/**
 * The one user-facing name for the AI, per the redesign spec §1 (locked branding).
 *
 * Every non-user chat author must be this string. The underlying model — Gemma 3,
 * Phi-3, Gemma 4 — is an implementation detail chosen by [ModelLoader] and must
 * never reach the screen. `UiState.communicator` still holds the real model name
 * because prompt selection depends on it; it is just never rendered.
 */
const val VERUM_OMNIS = "Verum Omnis"

data class ChatMessage(val author: String, val text: String, val fromUser: Boolean, val timestampMs: Long = System.currentTimeMillis())

/**
 * A file that has been picked and validated but not yet added to the sealed case.
 * The user sees a preview and must confirm before sealing.
 */
data class PendingFilePreview(
    val fileName: String,
    val mimeType: String,
    val sizeBytes: Long,
    val sha512: String,
    val displayText: String,
    val isMedia: Boolean,
    val mediaEvidence: MediaEvidence? = null,
    val documentText: String = "",
    val extractionCoverage: com.verumomnis.forensic.model.PdfExtractionCoverage? = null
)

enum class SealPipelineStepStatus { PENDING, PROCESSING, COMPLETE, ERROR }

data class SealPipelineStep(
    val name: String,
    val label: String,
    val detail: String = "",
    val status: SealPipelineStepStatus = SealPipelineStepStatus.PENDING
)

data class SealBundleSourceSelection(
    val temporaryFile: File,
    val provenance: BundleDocumentProvenance
)

data class SealIdentityInput(
    val fullName: String = "",
    val idNumber: String = "",
    val address: String = "",
    val email: String = ""
)

data class SavedSealOutput(val label: String, val file: java.io.File)

data class SealResult(
    val sealedPdf: ByteArray,
    val otsProof: ByteArray?,
    val sealId: String,
    val sha256: String,
    val sha512: String,
    val verifyUrl: String,
    val priorChain: List<String>,
    val pageCount: Int,
    /** Actual sealing time (epoch ms) — SealMetadata.t, as encoded in the QR. */
    val sealedAtMs: Long,
    val timestampSubmission: OtsStatus? = null,
    val timestampVerification: OtsVerifyResult? = null
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (javaClass != other?.javaClass) return false
        other as SealResult
        return sealId == other.sealId &&
            sha256 == other.sha256 &&
            sha512 == other.sha512 &&
            verifyUrl == other.verifyUrl &&
            priorChain == other.priorChain &&
            pageCount == other.pageCount &&
            sealedAtMs == other.sealedAtMs &&
            timestampSubmission == other.timestampSubmission &&
            timestampVerification == other.timestampVerification &&
            sealedPdf.contentEquals(other.sealedPdf) &&
            (otsProof == null && other.otsProof == null || otsProof != null && other.otsProof != null && otsProof.contentEquals(other.otsProof))
    }
    override fun hashCode(): Int {
        var result = sealId.hashCode()
        result = 31 * result + sha256.hashCode()
        result = 31 * result + sha512.hashCode()
        result = 31 * result + verifyUrl.hashCode()
        result = 31 * result + priorChain.hashCode()
        result = 31 * result + pageCount
        result = 31 * result + sealedAtMs.hashCode()
        result = 31 * result + (timestampSubmission?.hashCode() ?: 0)
        result = 31 * result + (timestampVerification?.hashCode() ?: 0)
        result = 31 * result + sealedPdf.contentHashCode()
        result = 31 * result + (otsProof?.contentHashCode() ?: 0)
        return result
    }
}

data class VerifyResult(
    val verdict: SealVerifier.Verdict,
    val seal: com.verumomnis.forensic.seal.SealChain.ParsedSealSubject?,
    val reason: String,
    val isEncrypted: Boolean = false,
    val expectedHash: String? = null
)

data class UiState(
    val pdfReviewRecords: List<com.verumomnis.forensic.model.DocumentExtractionCoverage> = emptyList(),
    val pdfRetryBusy: Boolean = false,
    val pdfRetryCanCancel: Boolean = false,
    val pdfRetryCancelRequested: Boolean = false,
    val pdfRetryProgress: com.verumomnis.forensic.engine.PdfRetryProgress? = null,
    val pdfRetrySourceName: String = "",
    val pdfRetryMessage: String = "",
    val pdfRetryResult: com.verumomnis.forensic.engine.PdfRetryResult? = null,
    /** Recovered retry states from durable page-coverage and report snapshots. */
    val pdfRetryRecoveries: List<com.verumomnis.forensic.engine.PdfRetryResult> = emptyList(),
    val deviceRamGb: Int = 6,
    val deviceTier: DeviceTier = DeviceTier.STANDARD,
    val models: List<Llm> = emptyList(),
    /** 0f..1f per model name while downloading; 1f once verified + loaded. */
    val modelDownloadProgress: Map<String, Float> = emptyMap(),
    /** What the on-device AI model is doing now, in words, wherever it was started from. */
    val modelProvision: com.verumomnis.forensic.engine.llm.ModelProvisionStatus =
        com.verumomnis.forensic.engine.llm.ModelProvisionStatus(),
    /** The Settings switch for the AI on this phone. */
    val phoneAiEnabled: Boolean = false,
    /** What the AI's files take up on this phone. */
    val phoneAiBytes: Long = 0,
    /** Set when the finished report was made without the on-device AI, with the reason. */
    val sealAiNote: String = "",
    val modelsLoaded: Set<String> = emptySet(),
    val communicator: String = "",
    val reportWriter: String = "",
    val gps: GpsRecord? = null,
    /** True when a location fix was attempted and none could be obtained (spec §4.4). */
    val gpsUnavailable: Boolean = false,
    // Landing stat tiles (spec §3.1) — real vault counts, never literals.
    val vaultSealedCount: Int = 0,
    val vaultVerifiedCount: Int = 0,
    val vaultFlaggedCount: Int = 0,
    val recentActivity: List<RecentActivity> = emptyList(),
    /** Vault contents grouped into scan sets (spec §4.1). */
    val scanSets: List<ScanSet> = emptyList(),
    val reportDocumentLinkIds: List<String> = emptyList(),
    val jurisdiction: String = "ZA-KZN",
    /** Optional case-specific investigator choice; null means GPS suggestion/fallback. */
    val selectedVenueCode: String? = null,
    val files: List<FileEntry> = emptyList(),
    val scanning: Boolean = false,
    val scanResult: ScanResult? = null,
    val scanLog: String = "Awaiting evidence. Select a case file to begin a forensic scan.",
    val chat: List<ChatMessage> = emptyList(),
    val report: ForensicReport? = null,
    /** PDF export is a separate sealed copy; raw evidence remains untouched. */
    val reportPdfFile: File? = null,
    val reportPdfGenerating: Boolean = false,
    val reportPdfError: String = "",
    /** Original upload name used for the matching report PDF export. */
    val reportPdfSourceName: String = "",
    val emails: List<SealedEmail> = emptyList(),
    val emailStatus: String = "Draft a sealed forensic email. The sealed PDF is generated into the vault and handed to your mail app — you choose the recipient and press send yourself.",
    val otsResult: OtsAnchorResult? = null,
    val otsStatus: String = "Evidence seal not yet anchored to Bitcoin (OpenTimestamps).",
    val anchoring: Boolean = false,
    val findingsJsonPath: String = "",
    /** G3-raised candidates for the current case (GHRP two-tier rule). */
    val g3Candidates: List<com.verumomnis.forensic.engine.contradiction.FindingsJsonEmitter.FindingsContradictionRecord> = emptyList(),
    val trustScore: TrustScore? = null,
    val identityStatus: String = "Identity not initialized.",
    val identityFingerprint: String = "",
    val systemPrompt: String = ConstitutionalPrompt.coreDirective(),
    val pendingFiles: List<PendingFilePreview> = emptyList(),
    val sealStage: SealStage = SealStage.IDLE,
    val guardianBlock: GuardianAssessment? = null,
    /** Last PDF sealed with the website-compatible VO-DSS-1.2 layer. */
    val websiteSealedFile: java.io.File? = null,
    val websiteSealStatus: String = "",
    /** VO-DSS-1.2 Seal Document screen state. */
    val sealPdfBytes: ByteArray? = null,
    val sealPdfName: String = "",
    val sealPdfSize: Long = 0L,
    val sealPdfLoading: Boolean = false,
    val sealBundleSources: List<SealBundleSourceSelection> = emptyList(),
    val sealType: String = "private",
    /** Sealing mode mirroring the website: "seal-only" (default) or "forensic". */
    val sealMode: String = "seal-only",
    val sealIdentity: SealIdentityInput = SealIdentityInput(),
    /** Off by default. Identity and GPS stay on the Private Certificate. */
    val includeIdentityInQr: Boolean = false,
    val passwordProtect: Boolean = false,
    val sealPassword: String = "",
    val sealPasswordConfirm: String = "",
    val sealOrganisation: String = "",
    val sealPipeline: List<SealPipelineStep> = defaultSealPipeline(),
    val sealResult: SealResult? = null,
    val sealOutputs: List<SavedSealOutput> = emptyList(),
    val sealError: String = "",
    /** The chosen PDF names a seal it does not match; sealing waits for the person to decide. */
    val sealCopyNeedsConfirm: Boolean = false,
    val sealBusy: Boolean = false,
    /** Outputs are linked to this request, never to an unrelated earlier scan. */
    val sealForensicRequested: Boolean = false,
    val sealForensicRunning: Boolean = false,
    val sealForensicError: String = "",
    /** Non-error outcome note, e.g. an already-sealed original that was not sealed again. */
    val sealNotice: String = "",
    /** The selected PDF was a verified sealed original; it is analysed without resealing. */
    val sealSourceAlreadySealed: Boolean = false,
    /** Later Bitcoin anchor of a verified sealed original: SUBMITTED, OFFLINE or "" (not tried). */
    val laterAnchorStatus: String = "",
    val laterAnchorBusy: Boolean = false,
    /** When a calendar accepted the digest (this device's clock, UTC ISO-8601). */
    val laterAnchorSubmittedAtUtc: String = "",
    val laterAnchorMessage: String = "",
    /** The .ots receipt written for sharing; the sealed PDF itself is never rewritten. */
    val laterAnchorReceiptFile: java.io.File? = null,
    val sealReportReference: String = "",
    val forensicWorkStage: String = "",
    val forensicWorkDetail: String = "",
    val forensicAiWorking: Boolean = false,
    val forensicWorkPercent: Int = 0,
    val forensicWorkPage: Int = 0,
    val forensicWorkTotalPages: Int = 0,
    /** Verify Document screen state. */
    val verifyHashInput: String = "",
    val verifyFileBytes: ByteArray? = null,
    val verifyFileName: String = "",
    val verifyResult: VerifyResult? = null,
    val verifyBusy: Boolean = false,
    /** Deep research findings from OJRS + web search. */
    val researchFindings: ResearchFindings? = null,
    val researching: Boolean = false,
    /** On-device sealed deep research report state. */
    val deepResearchProgress: com.verumomnis.forensic.research.ResearchProgress? = null,
    val sealedDeepResearchResult: com.verumomnis.forensic.research.SealedDeepResearchResult? = null,
    val deepResearchStatusNotice: String = "",
    /** External legal authority citation-check results (web sources — NOT part of the sealed record). */
    val citationCheckReport: com.verumomnis.forensic.model.CitationCheckReport? = null,
    val checkingCitations: Boolean = false,
    /** QR seal scanner state. */
    val scanSealQrPayload: com.verumomnis.forensic.seal.QrScanPayload? = null,
    val scanSealPdfBytes: ByteArray? = null,
    val scanSealPdfName: String = "",
    val scanSealResult: com.verumomnis.forensic.model.SealScanResult? = null,
    val scanSealBusy: Boolean = false,
    /** Proactive AI review of an uploaded/shared email or file against the vault. */
    val incomingReview: com.verumomnis.forensic.chat.IncomingEvidenceReview? = null,
    val proposedEmailReply: com.verumomnis.forensic.chat.ProposedEmailReply? = null,
    val sealedEmailReply: com.verumomnis.forensic.chat.SealedEmailReplyResult? = null,
    val emailReplyBusy: Boolean = false,
    val emailReplyStatusNotice: String = "",
    /** Read-only archived chat sessions stored in the vault. */
    val archivedChats: List<com.verumomnis.forensic.chat.ArchivedChatSession> = emptyList(),
    val chatArchiveNotice: String = ""
) {
    companion object {
        fun defaultSealPipeline(): List<SealPipelineStep> = listOf(
            SealPipelineStep("GPS + Device", "GPS + Device", "Capturing location & device fingerprint"),
            SealPipelineStep("SHA-256", "SHA-256", "Hash of the original upload"),
            SealPipelineStep("OpenTimestamps", "OpenTimestamps", "SHA-256 of the delivered file"),
            SealPipelineStep("A4 Watermark", "A4 Watermark", "Full-page background at 20% opacity"),
            SealPipelineStep("Clean QR Code", "Clean QR Code", "Public verify link. Identity and GPS stay private unless you opt in"),
            SealPipelineStep("Seal Footer", "Seal Footer", "Hash + timestamp on every page"),
            SealPipelineStep("Finalize", "Finalize", "Preparing sealed PDF package"),
            SealPipelineStep("SHA-512", "SHA-512", "Verum Forensic Fingerprint (final verification)")
        )
    }
}

class VerumViewModel(
    application: Application,
    private val identityService: IdentityService = IdentityService(application),
    private val blockchainService: BlockchainService = OpenTimestampsService,
    private val vault: EvidenceVault = EvidenceVault(application),
    seedSampleCase: Boolean = false,
    private val reportPdfWriter: (ForensicReport, String?) -> File = { report, sourceName ->
        SealedPdfExporter(application).exportReport(report, sourceName)
    },
    private val documentSealServices: DocumentSealServices = DocumentSealServices.onDevice(application),
    private val pdfPageRetry: com.verumomnis.forensic.engine.PdfRetryExtraction =
        { file, previous, attempt, isCancellationRequested, onProgress ->
            com.verumomnis.forensic.engine.PdfOcrExtractor(application)
                .retryPages(file, previous, attempt, isCancellationRequested, onProgress)
        },
    private val pdfPagePreview: com.verumomnis.forensic.pdf.PdfPagePreview =
        com.verumomnis.forensic.pdf.PdfPagePreview(vault, application.cacheDir)
) : AndroidViewModel(application) {

    /** Constructor used by Android's default ViewModelProvider factory. */
    constructor(application: Application) : this(
        application,
        IdentityService(application),
        OpenTimestampsService,
        EvidenceVault(application),
        false
    )

    private val _state = MutableStateFlow(UiState())
    val state: StateFlow<UiState> = _state.asStateFlow()
    @Volatile private var activePdfRetryCancellation: AtomicBoolean? = null
    private var forensicWorkObserver: Observer<WorkInfo?>? = null
    private var forensicWorkLiveData: LiveData<WorkInfo?>? = null
    @Volatile private var disposed = false

    private val documents = mutableListOf<EvidenceDocument>()
    private var activeCaseName: String = "Matter"
    private val audios = mutableListOf<AudioEvidence>()
    private val medias = mutableListOf<MediaEvidence>()
    private val harassmentMonitor = AntiHarassmentMonitor()
    private val silenceLedger = SilenceLedger(context = getApplication())
    private val modelDownloadManager = ModelDownloadManager(getApplication())
    private var reportWriterModel: LlamaModel? = null
    private var communicatorModel: LlamaModel? = null

    /**
     * Loads models that are already on disk, without downloading anything.
     *
     * Called on launch. Without it a model present and verified in storage stays
     * unused until the user opens Settings and asks for a download it does not
     * need — so a device that had a working narrative writer behaved exactly
     * like one that had none.
     */
    fun loadInstalledModels() {
        if (!SettingsRepository(getApplication()).phoneAiEnabled) return
        val models = _state.value.models.ifEmpty { ModelLoader.loadModels(_state.value.deviceRamGb) }
        val communicatorName = ModelLoader.communicator(models).name
        viewModelScope.launch(Dispatchers.IO) {
            for (llm in models) {
                if (llm.name in _state.value.modelsLoaded) continue
                // Whichever variant is on disk — the slot may hold either size.
                val spec = ModelCatalog.variantsForName(llm.name)
                    .firstOrNull { modelDownloadManager.isComplete(it) } ?: continue
                val loaded = SharedModelHolder.getOrLoad(modelDownloadManager.modelFile(spec), nCtx = 24576) ?: continue
                if (!SettingsRepository(getApplication()).phoneAiEnabled) {
                    SharedModelHolder.unload() // switched off while it was loading
                    return@launch
                }
                if (llm.role == LlmRole.REPORT_WRITER) reportWriterModel = loaded
                if (llm.name == communicatorName) communicatorModel = loaded
                _state.update {
                    it.copy(
                        modelsLoaded = it.modelsLoaded + llm.name,
                        modelDownloadProgress = it.modelDownloadProgress + (llm.name to 1f)
                    )
                }
            }
            if (reportWriterModel == null && communicatorModel == null) {
                // Manual/legacy side-loading uses one instance as well; MainActivity
                // deliberately does not open a second copy before this ViewModel runs.
                LlamaCppGemma3Runtime.discover(getApplication<Application>().filesDir)
                    ?.let { Gemma3RuntimeProvider.runtime = it }
            }
            adoptFallbackCommunicator()
            installHybridEngineRuntime()
        }
    }

    /**
     * Lets a loaded model answer chat when the designated communicator is absent.
     *
     * [ModelLoader.communicator] chooses from the device's *catalogue*, not from
     * what is installed, so on a mid-range handset it names Phi-3 whether or not
     * Phi-3 was ever downloaded. When it was not, the communicator slot stayed
     * null and chat fell through to canned text — while a perfectly capable
     * report writer sat loaded in memory, unreachable. A model that is present
     * should answer.
     */
    private fun adoptFallbackCommunicator() {
        if (communicatorModel == null) communicatorModel = reportWriterModel
    }

    /**
     * Hands the loaded model to the hybrid forensic engine.
     *
     * The engine's AI seam is [Gemma3RuntimeProvider]: `G3ReviewPass` (which
     * raises candidate contradictions the deterministic detectors missed) and
     * `ReportWriter.writeNarrative` both read through it. Until this call
     * existed nothing ever wrote to that provider from a working code path, so
     * the provider stayed [com.verumomnis.forensic.llm.UnavailableGemma3Runtime]
     * and the hybrid engine never ran on any device — while chat worked,
     * because chat talks to [communicatorModel] directly. Loading a model must
     * light up the hybrid engine, not only the conversation.
     *
     * The report writer is preferred (it is the model chosen for long-form
     * forensic work); the communicator is used when it is the only one loaded.
     * The SAME loaded instance is wrapped — never a second copy of the weights.
     */
    private var autoReadyAnnounced = false

    /**
     * If the person has turned the phone's AI on, provisions the one on-device AI model via
     * WorkManager (network-constrained, SHA-256 verified) and adopts the shared loaded
     * instance into this ViewModel without loading a second copy of the weights.
     */
    private fun observeAutoModelProvisioning() {
        _state.update { it.copy(phoneAiEnabled = SettingsRepository(getApplication()).phoneAiEnabled) }
        runCatching { ModelAutoProvisioner.enqueueAutoDownload(getApplication<Application>()) }
        refreshPhoneAiSize()
        viewModelScope.launch {
            ModelAutoProvisioner.status.collect { st ->
                val spec = ModelCatalog.forName("LFM3") ?: return@collect
                val llmName = spec.displayName
                _state.update { it.copy(modelProvision = st) }
                if (st.state == com.verumomnis.forensic.engine.llm.ModelProvisionStatus.State.RUNNING) {
                    _state.update { it.copy(modelDownloadProgress = it.modelDownloadProgress + (llmName to st.progress)) }
                } else if (st.isReady) {
                    SharedModelHolder.currentModel()?.let { shared ->
                        if (reportWriterModel == null) reportWriterModel = shared
                        if (communicatorModel == null) communicatorModel = shared
                    }
                    _state.update {
                        it.copy(
                            modelsLoaded = it.modelsLoaded + llmName,
                            modelDownloadProgress = it.modelDownloadProgress + (llmName to 1f)
                        )
                    }
                    adoptFallbackCommunicator()
                    installHybridEngineRuntime()
                    if (!autoReadyAnnounced) {
                        autoReadyAnnounced = true
                        postAi("Verum Omnis is loaded and ready.")
                    }
                }
            }
        }
    }

    private fun installHybridEngineRuntime() {
        val model = reportWriterModel ?: communicatorModel ?: SharedModelHolder.currentModel() ?: return
        Gemma3RuntimeProvider.runtime = LlamaCppGemma3Runtime.wrap(model, SharedModelHolder.MODEL_PUBLIC_NAME)
    }

    /**
     * The Settings switch. Off is where every phone starts: no download, no memory used, and the
     * forensic engine makes the report by itself. It cannot change while a report is being made.
     */
    fun setPhoneAi(on: Boolean) {
        val app = getApplication<Application>()
        if (_state.value.sealForensicRunning) return
        SettingsRepository(app).phoneAiEnabled = on
        _state.update { it.copy(phoneAiEnabled = on) }
        ModelAutoProvisioner.enqueueAutoDownload(app) // cancels a waiting download when off
        if (on) {
            loadInstalledModels()
            return
        }
        reportWriterModel = null
        communicatorModel = null
        _state.update { it.copy(modelsLoaded = emptySet(), modelDownloadProgress = emptyMap()) }
        viewModelScope.launch(Dispatchers.IO) {
            ModelAutoProvisioner.release(app)
            refreshPhoneAiSize()
        }
    }

    /** Frees the space of the AI's files. Offered only while the switch is off. */
    fun removePhoneAiFiles() {
        viewModelScope.launch(Dispatchers.IO) {
            ModelAutoProvisioner.removeFiles(getApplication<Application>())
            refreshPhoneAiSize()
        }
    }

    private fun refreshPhoneAiSize() {
        viewModelScope.launch(Dispatchers.IO) {
            val bytes = runCatching { ModelAutoProvisioner.storedBytes(getApplication<Application>()) }.getOrDefault(0)
            _state.update { it.copy(phoneAiBytes = bytes) }
        }
    }

    /**
     * The Settings button. It goes through the same single, locked path as the automatic
     * download, so two downloads never write to one file, and [observeAutoModelProvisioning]
     * adopts the model once it is loaded.
     */
    fun downloadAndLoadModels() {
        viewModelScope.launch(Dispatchers.IO) {
            val outcome = ModelAutoProvisioner.ensureModel(getApplication<Application>())
            if (outcome.status.state == com.verumomnis.forensic.engine.llm.ModelProvisionStatus.State.FAILED) {
                postAi(outcome.status.detail + " Reports still generate without it, without the AI part.")
            }
        }
    }

    fun useMobileDataForModel() = ModelAutoProvisioner.useMobileData(getApplication<Application>())

    fun continueReportWithoutAi() = ModelAutoProvisioner.continueReportWithoutAi()

    private fun activeReportWork(): UUID? = reportWorkPrefs().getString(ForensicReportWorkScheduler.PREF_WORK_ID, null)
        ?.let { runCatching { UUID.fromString(it) }.getOrNull() }

    /** Ends the AI part of the running report; the report is then made from what the AI has read. */
    fun finishReportNow() {
        activeReportWork()?.let(com.verumomnis.forensic.work.ReportAiRun::finishNow)
        _state.update { it.copy(forensicAiWorking = false, forensicWorkDetail = "Finishing the report with what the AI has read") }
    }

    /** Stops the running report. The sealed document stays in the vault and can be scanned again. */
    fun stopReport() {
        activeReportWork()?.let { WorkManager.getInstance(getApplication()).cancelWorkById(it) }
    }

    /**
     * [findings] is null when nothing has been sealed yet — the standalone-chat
     * case (spec §3.7). The model still answers, but the prompt tells it plainly
     * that there is no sealed evidence so it cannot cite any.
     */
    private fun askCommunicatorModel(model: LlamaModel, query: String, findings: ForensicFindings?) {
        viewModelScope.launch(Dispatchers.IO) {
            // 512 tokens is a page of prose per chat turn, and on-device every token
            // is seconds of wall clock. A conversational answer needs a fraction of
            // that; the sealed report is where length belongs, not the chat.
            val answer = model.complete(buildCommunicatorPrompt(query, findings), maxTokens = 200).trim()
            postAi(answer.ifEmpty { "INSUFFICIENT: the on-device model produced no output for that question." })
        }
    }

    /** Shared-model communication contract in ON_DEVICE_LLM_ARCHITECTURE.md. */
    private fun buildCommunicatorPrompt(query: String, findings: ForensicFindings?): String = buildString {
        // Identity stated as fact, because the model cannot be trained to know it.
        // Given only a job description ("the forensic evidence communicator for
        // Verum Omnis") the model filled the gap and introduced itself as a person
        // it invented — "I am Elias Thorne" — on a device holding sealed evidence.
        // A fabricated human name attached to forensic output discredits everything
        // around it. Constitution §4's 10-word cap governs *behaviour* instructions;
        // this is a fact the model must be given, and it costs four words.
        appendLine("You are Verum Omnis, acting as a forensic paralegal under the AI and Forensic Engine Standard v2.0 (seal VO-98209308AC65).")
        appendLine("Never use any other name for yourself, and never invent a persona.")
        appendLine("Explain what the sealed bundle shows. Everything in the bundle is sealed and anchored to the Bitcoin blockchain and cannot be altered.")
        appendLine("Alibi Lock: a seal proves the truth of the record — an exact byte-for-byte copy of the evidence at the anchored timestamp.")
        appendLine("State facts anchored to document and page. Never accuse, never assess intent, and never give a verdict — the court draws the conclusion.")
        appendLine("Findings are stated as fact and never softened to might, possibly, appears to or suggests. What is only an inference is labelled [I] and kept apart.")
        appendLine("Where the record is silent, say \"Not established on this record.\" No scores, percentages, severity ratings or confidence levels.")
        appendLine("External web citation checks verify legal authorities (cases and statutes) only; they are never part of the sealed record.")
        if (findings == null) {
            // Standalone chat: no report is open. The model must not imply it has
            // read anything, but it may still answer general/legal questions.
            appendLine("SEALED EVIDENCE: no finished report is open in this chat. ${vaultStanding()}")
            appendLine("You therefore have NO document findings to cite. Do not claim otherwise.")
            appendLine("You may still answer general questions about the Constitution, the")
            appendLine("forensic process, and the law, and may suggest sealing evidence first.")
        } else {
            appendLine("JURISDICTION: ${findings.jurisdiction}")
            appendLine("Never give clean-content assurance; conclusions apply only to extracted text.")
            findings.extractionCoverage.forEach { appendLine("${it.fileName}: ${it.coverage.summary()}") }
            appendLine("CONTRADICTIONS:")
            findings.contradictions.take(10).forEach { c ->
                appendLine("- ${c.contradictionId}: \"${c.claimA.text}\" vs \"${c.claimB.text}\"")
            }
        }
        appendLine("QUESTION: $query")
    }

    fun mediaCount(): Int = medias.size

    private fun initializeIdentity() {
        val device = identityService.initializeDevice()
        _state.update {
            it.copy(
                identityStatus = "Device identity ${device.deviceId.take(8)}… initialized",
                identityFingerprint = device.publicKeyFingerprint.take(16)
            )
        }
    }

    /** Sign a seal with the device identity and compute the resulting trust score. */
    private fun signAndUpdateSeal(seal: com.verumomnis.forensic.model.SealRecord): com.verumomnis.forensic.model.SealRecord {
        val proof = identityService.signSeal(seal) ?: return seal
        return seal.copy(identityProof = proof)
    }

    private fun computeTrustScore() {
        val findings = _state.value.scanResult?.findings ?: return
        val identityProof = _state.value.report?.seal?.identityProof
            ?: _state.value.scanResult?.seal?.identityProof
        val score = TrustEngine.compute(findings, identityProof, _state.value.otsResult)
        _state.update { it.copy(trustScore = score) }
    }

    companion object {
        /** Retired hard-coded recipient — must never be used as a default again. */
        private const val LEGACY_DEFAULT_RECIPIENT = "admin@verumglobal.foundation"
    }

    init {
        initializeIdentity()
        configureDevice(detectDeviceRamGb())
        loadInstalledModels()
        observeAutoModelProvisioning()
        if (seedSampleCase) seedSampleCase()

        // The case record persists. A matter runs for months, so the thread of
        // the conversation is restored from the vault rather than reset — the
        // greeting is only shown to someone starting out.
        val restored = CaseMemory.load(vault).map {
            ChatMessage(author = it.author, text = it.text, fromUser = it.fromUser)
        }
        _state.update { s ->
            s.copy(
                chat = restored.ifEmpty {
                    listOf(
                        ChatMessage(
                            author = VERUM_OMNIS,
                            // Never name the underlying model here — spec §1 locks the
                            // user-facing identity to "Verum Omnis" alone.
                            text = "Truth for All. I am Verum Omnis, your on-device forensic AI (Constitution v${Constitution.VERSION}).\n\n" +
                                "Communication mode: UNRESTRICTED under the Constitution. I will answer directly and cite sealed evidence. " +
                                "Anything you add with + goes straight to the forensic engine — SHA-512 sealed, GPS-anchored and stored " +
                                "in the vault before I ever see it. I only read the SEALED case file, then help with the narrative, " +
                                "timeline and legal strategy. Nothing leaves here unsealed.",
                            fromUser = false
                        )
                    )
                }
            )
        }

        restoreForensicReportWork()
        refreshVaultStats()
        upgradePendingAnchors()

        // Persist every change to the transcript. Collected for the ViewModel's
        // lifetime so a turn is saved as soon as it lands: a forensic scan can
        // run for minutes and the user may leave the app at any point, so
        // waiting for a clean shutdown would lose exactly the sessions that
        // matter most.
        viewModelScope.launch {
            _state.map { it.chat }
                .distinctUntilChanged()
                .collect { chat ->
                    withContext(Dispatchers.IO) {
                        CaseMemory.save(
                            vault,
                            chat.map { CaseMemory.Turn(it.author, it.text, it.fromUser) }
                        )
                    }
                }
        }
    }

    private fun restoreForensicReportWork() {
        val prefs = getApplication<Application>()
            .getSharedPreferences(ForensicReportWorkScheduler.PREFS, android.content.Context.MODE_PRIVATE)
        val id = prefs.getString(ForensicReportWorkScheduler.PREF_WORK_ID, null)
            ?.let { runCatching { UUID.fromString(it) }.getOrNull() } ?: return
        val sourceName = prefs.getString(ForensicReportWorkScheduler.PREF_SOURCE_NAME, "").orEmpty()
        val linkId = prefs.getString(ForensicReportWorkScheduler.PREF_LINK_ID, null)
        // Check the saved job before showing it as running. WorkManager's live
        // status never emits "not found" for an unknown ID, so a pruned or
        // cancelled job (e.g. after Empty Vault) would otherwise leave the Seal
        // screen on "Restoring report progress" forever.
        viewModelScope.launch(Dispatchers.IO) {
            val info = runCatching { WorkManager.getInstance(getApplication()).getWorkInfoById(id).get() }.getOrNull()
            val documentPresent = linkId == null ||
                runCatching { vault.listDocumentLinks().any { it.id == linkId } }.getOrDefault(true)
            withContext(Dispatchers.Main) {
                when {
                    info == null -> clearActiveReportWork(id)
                    !documentPresent -> {
                        WorkManager.getInstance(getApplication()).cancelWorkById(id)
                        clearActiveReportWork(id)
                    }
                    else -> restoreForensicReportWork(id, sourceName)
                }
            }
        }
    }

    private fun restoreForensicReportWork(id: UUID, sourceName: String) {
        if (disposed) return
        _state.update {
            it.copy(
                sealPdfName = sourceName,
                reportPdfSourceName = sourceName,
                sealForensicRequested = true,
                sealForensicRunning = true,
                sealBusy = true,
                sealPipeline = it.sealPipeline.withForensicStep(
                    SealPipelineStepStatus.PROCESSING,
                    "Restoring report progress"
                )
            )
        }
        observeForensicReportWork(id)
    }

    private fun observeForensicReportWork(id: UUID) {
        // Initial sealing can finish after its screen has been destroyed. The
        // queued worker must continue, but must not reattach a cleared ViewModel.
        if (disposed) return
        forensicWorkObserver?.let { observer ->
            forensicWorkLiveData?.removeObserver(observer)
        }
        val observer = Observer<WorkInfo?> { info ->
            if (info == null) {
                // WorkManager no longer knows this job (pruned, cancelled with the
                // vault, or reinstalled). Nothing is running: reset for a new scan.
                detachForensicWorkObserver()
                clearActiveReportWork(id)
                _state.update { it.resetSealProgress() }
                return@Observer
            }
            val terminal = info.state.isFinished
            if (terminal) {
                // Finished jobs must not be restored on the next launch, and must
                // not keep the screen busy. Saved reports and vault files are kept.
                detachForensicWorkObserver()
                clearActiveReportWork(id)
                refreshVaultStats()
            }
            val data = if (terminal) info.outputData else info.progress
            val stage = data.getString(ForensicReportWorker.PROGRESS_STAGE).orEmpty()
                .ifBlank { if (info.state == WorkInfo.State.SUCCEEDED) "Complete" else "Preparing report" }
            val detail = data.getString(ForensicReportWorker.PROGRESS_DETAIL).orEmpty()
                .ifBlank {
                    if (info.state == WorkInfo.State.SUCCEEDED) "Report saved to the Evidence Vault"
                    else if (terminal) data.getString(ForensicReportWorker.OUTPUT_ERROR)
                        ?: "Report job stopped; saved evidence was kept"
                    else "Waiting for background processing"
                }
            val percent = data.getInt(ForensicReportWorker.PROGRESS_PERCENT, if (terminal) 100 else 0)
            val page = data.getInt(ForensicReportWorker.PROGRESS_PAGE, 0)
            val totalPages = data.getInt(ForensicReportWorker.PROGRESS_TOTAL_PAGES, 0)
            val running = info.state == WorkInfo.State.ENQUEUED ||
                info.state == WorkInfo.State.BLOCKED || info.state == WorkInfo.State.RUNNING
            _state.update { current ->
                current.copy(
                    sealForensicRequested = true,
                    sealBusy = running || terminal && !data.getString(ForensicReportWorker.OUTPUT_REPORT_PATH).isNullOrBlank(),
                    sealForensicRunning = running,
                    reportPdfGenerating = running,
                    forensicWorkStage = stage,
                    forensicWorkDetail = detail,
                    forensicAiWorking = running && data.getBoolean(ForensicReportWorker.PROGRESS_AI_WORKING, false),
                    forensicWorkPercent = percent.coerceIn(0, 100),
                    forensicWorkPage = page,
                    forensicWorkTotalPages = totalPages,
                    sealStage = if (running) SealStage.SCANNING
                    else if (info.state == WorkInfo.State.SUCCEEDED) SealStage.DONE else current.sealStage,
                    sealPipeline = current.sealPipeline.withForensicStep(
                        if (info.state == WorkInfo.State.SUCCEEDED) SealPipelineStepStatus.COMPLETE
                        else if (running) SealPipelineStepStatus.PROCESSING
                        else SealPipelineStepStatus.ERROR,
                        detail
                    )
                )
            }
            when (info.state) {
                WorkInfo.State.SUCCEEDED -> loadCompletedForensicWork(data)
                WorkInfo.State.FAILED -> {
                    if (!data.getString(ForensicReportWorker.OUTPUT_REPORT_PATH).isNullOrBlank()) {
                        loadCompletedForensicWork(data, failed = true)
                    } else _state.update {
                        it.copy(
                            sealForensicError = data.getString(ForensicReportWorker.OUTPUT_ERROR)
                                ?: "The forensic report could not be completed. The sealed document remains in the vault.",
                            reportPdfGenerating = false
                        )
                    }
                }
                WorkInfo.State.CANCELLED -> _state.update {
                    it.copy(
                        sealForensicError = "The forensic report job was stopped. The sealed document remains in the vault.",
                        reportPdfGenerating = false
                    )
                }
                else -> Unit
            }
        }
        forensicWorkObserver = observer
        val liveData = WorkManager.getInstance(getApplication()).getWorkInfoByIdLiveData(id)
        forensicWorkLiveData = liveData
        liveData.observeForever(observer)
    }

    private fun loadCompletedForensicWork(data: androidx.work.Data, failed: Boolean = false) {
        val reference = data.getString(ForensicReportWorker.OUTPUT_REFERENCE).orEmpty()
        val sourceName = data.getString(ForensicReportWorker.OUTPUT_SOURCE_NAME).orEmpty()
        val pdfPath = data.getString(ForensicReportWorker.OUTPUT_PDF_PATH).orEmpty()
        val reportPath = data.getString(ForensicReportWorker.OUTPUT_REPORT_PATH).orEmpty()
        val linkId = data.getString(ForensicReportWorker.OUTPUT_LINK_ID).orEmpty()
        viewModelScope.launch(Dispatchers.IO) {
            val report = runCatching {
                val file = File(reportPath)
                vault.documentPath(file)
                Json.decodeFromString(ForensicReport.serializer(), file.readText())
            }.getOrNull()
            val pdf = File(pdfPath).takeIf { it.isFile && it.length() > 0L }
            val link = vault.listDocumentLinks().firstOrNull { it.id == linkId }
            val scan = data.getString(ForensicReportWorker.OUTPUT_SCAN_PATH)?.let { path ->
                runCatching {
                    val file = File(path)
                    vault.documentPath(file)
                    Json.decodeFromString(com.verumomnis.forensic.work.ReportWorkSnapshot.serializer(), file.readText())
                }.getOrNull()
            }
            val anchor = data.getString(ForensicReportWorker.OUTPUT_OTS_PATH)?.let { path ->
                runCatching { Json.decodeFromString(OtsAnchorResult.serializer(), File(path).readText()) }.getOrNull()
            }
            _state.update {
                it.copy(
                    report = report,
                    scanResult = scan?.let { saved ->
                        ScanResult(
                            findings = saved.findings,
                            seal = saved.seal,
                            g3Registry = com.verumomnis.forensic.engine.contradiction.G3CandidateRegistry.restore(saved.candidates),
                            constitutionalAiResult = saved.constitutionalAi,
                            constitutionalAiStatus = saved.constitutionalAiStatus,
                            constitutionalAiJsonPath = saved.constitutionalAiJsonPath
                        )
                    },
                    findingsJsonPath = report?.findingsJsonPath.orEmpty(),
                    g3Candidates = scan?.candidates.orEmpty(),
                    sealReportReference = reference,
                    sealBusy = false,
                    sealForensicRunning = false,
                    reportPdfFile = pdf,
                    reportPdfGenerating = false,
                    reportPdfError = if (pdf == null) "The report was created, but its PDF could not be loaded from the vault." else "",
                    reportPdfSourceName = sourceName,
                    reportDocumentLinkIds = listOfNotNull(link?.id),
                    sealPdfName = sourceName,
                    websiteSealedFile = link?.sealedPdfPath?.let { path ->
                        runCatching { vault.resolveDocumentPath(path) }.getOrNull()
                    },
                    sealAiNote = data.getString(ForensicReportWorker.OUTPUT_AI_NOTE).orEmpty(),
                    sealForensicError = if (failed) data.getString(ForensicReportWorker.OUTPUT_ERROR).orEmpty() else "",
                    otsResult = anchor ?: it.otsResult,
                    jurisdiction = report?.jurisdiction ?: it.jurisdiction,
                    files = if (link == null) it.files else listOf(
                        FileEntry(sourceName, "pdf",
                            if (report?.extractionCoverage?.any { c -> c.coverage.incomplete } == true)
                                "scanned · incomplete page coverage" else "scanned",
                            link.sourceSha512)
                    ),
                    scanLog = if (report?.extractionCoverage?.any { c -> c.coverage.incomplete } == true)
                        "Report saved · WARNING: incomplete page coverage; see report"
                        else "Forensic report saved to the Evidence Vault",
                    sealPipeline = it.sealPipeline.withForensicStep(
                        SealPipelineStepStatus.COMPLETE,
                        if (pdf == null) "Report saved; PDF needs attention"
                        else if (report?.extractionCoverage?.any { c -> c.coverage.incomplete } == true)
                            "Report saved with incomplete page coverage — review warnings"
                        else "Report saved to the Evidence Vault"
                    )
                )
            }
            computeTrustScore()
            loadPdfPageReview()
            refreshVaultStats()
        }
    }

    private fun reportWorkPrefs() = getApplication<Application>()
        .getSharedPreferences(ForensicReportWorkScheduler.PREFS, android.content.Context.MODE_PRIVATE)

    /** Clears the active-job marker only when it still refers to [id] (or unconditionally when null). */
    private fun clearActiveReportWork(id: UUID?) {
        val prefs = reportWorkPrefs()
        val active = prefs.getString(ForensicReportWorkScheduler.PREF_WORK_ID, null)
        if (id == null || active == id.toString()) prefs.edit().clear().apply()
    }

    private fun detachForensicWorkObserver() {
        forensicWorkObserver?.let { observer -> forensicWorkLiveData?.removeObserver(observer) }
        forensicWorkObserver = null
        forensicWorkLiveData = null
    }

    /** Transient Seal-screen progress only; reports, seals and vault records are untouched. */
    private fun UiState.resetSealProgress(): UiState = copy(
        sealPdfBytes = null,
        sealPdfName = "",
        sealPdfSize = 0L,
        sealPdfLoading = false,
        sealBundleSources = emptyList(),
        sealResult = null,
        sealError = "",
        sealCopyNeedsConfirm = false,
        sealNotice = "",
        sealSourceAlreadySealed = false,
        laterAnchorStatus = "",
        laterAnchorSubmittedAtUtc = "",
        laterAnchorMessage = "",
        laterAnchorReceiptFile = null,
        sealPipeline = UiState.defaultSealPipeline(),
        sealBusy = false,
        sealForensicRequested = false,
        sealForensicRunning = false,
        sealForensicError = "",
        sealAiNote = "",
        sealReportReference = "",
        reportPdfGenerating = false,
        forensicWorkStage = "",
        forensicAiWorking = false,
        forensicWorkDetail = "",
        forensicWorkPercent = 0,
        forensicWorkPage = 0,
        forensicWorkTotalPages = 0
    )

    private fun List<SealPipelineStep>.withForensicStep(
        status: SealPipelineStepStatus,
        detail: String
    ): List<SealPipelineStep> {
        val updated = SealPipelineStep("Forensic report", "Forensic report", detail, status)
        return if (any { it.name == updated.name }) map { if (it.name == updated.name) updated else it }
        else this + updated
    }

    override fun onCleared() {
        disposed = true
        if (!_state.value.sealBusy && !_state.value.sealForensicRunning) {
            _state.value.sealBundleSources.forEach { it.temporaryFile.delete() }
        }
        forensicWorkObserver?.let { observer ->
            forensicWorkLiveData?.removeObserver(observer)
        }
        super.onCleared()
    }

    fun postEngine(text: String) {
        _state.update { it.copy(chat = it.chat + ChatMessage(VERUM_OMNIS, text, fromUser = false)) }
    }

    private fun postAi(text: String) {
        _state.update { it.copy(chat = it.chat + ChatMessage(VERUM_OMNIS, text, fromUser = false)) }
    }

    /** A document picked from the + menu goes to the engine (not the chat AI). */
    fun ingestDocument(fileName: String, mimeType: String, text: String) {
        val type = when {
            mimeType.contains("pdf") -> "pdf"
            mimeType.startsWith("text") -> "document"
            else -> "document"
        }
        ingestText(fileName, type, text)
    }

    /**
     * Seal everything added so far through the forensic engine and store it in the
     * vault (findings JSON + forensic report). Only now may the AI read the case.
     */
    fun sealCase(now: Instant = Instant.now(), caseName: String = "Matter", awaitReportPdf: Boolean = false, documentLinkId: String? = null) {
        if (documents.isEmpty() && audios.isEmpty() && medias.isEmpty()) {
            postEngine("Nothing to seal yet — add evidence with the + button first.")
            _state.update { it.copy(sealStage = SealStage.IDLE) }
            return
        }
        _state.update { it.copy(sealStage = SealStage.SCANNING) }
        runScan(now, caseName)
        _state.update { it.copy(sealStage = SealStage.SEALING) }
        storeFindingsJson()
        generateReportSync(caseName = caseName, now = now, awaitReportPdf = awaitReportPdf, documentLinkId = documentLinkId)
        signSealsAndAnchor()
        _state.update { it.copy(sealStage = SealStage.ANCHORING) }
        val r = _state.value.scanResult
        val reportPdfSaved = _state.value.reportPdfFile?.let { it.isFile && it.length() > 0L } == true
        postEngine(
            "Sealed ${_state.value.files.size} item(s) into the vault. " +
                "SHA-512 + GPS recorded, findings JSON written, forensic report generated" +
                (if (reportPdfSaved) " and PDF saved" else "; report PDF still needs to be created") +
                (r?.let { " (seal ${it.seal.shortcode})" } ?: "") +
                ". The AI may now read the sealed case file."
        )
    }

    /** Sign the current scan and report seals with the device identity, then anchor. */
    private fun signSealsAndAnchor() {
        _state.value.scanResult?.let { result ->
            val signed = signAndUpdateSeal(result.seal)
            _state.update { it.copy(scanResult = result.copy(seal = signed)) }
        }
        _state.value.report?.let { report ->
            val signed = signAndUpdateSeal(report.seal)
            _state.update { it.copy(report = report.copy(seal = signed)) }
        }
        computeTrustScore()
        anchorSealToBitcoin(auto = true)
    }

    /**
     * Serialize and vault the current findings as a raw machine-readable dump.
     * This is a convenience artefact only — [UiState.findingsJsonPath] keeps
     * pointing at the GHRP findings-JSON contract file written by [runScan],
     * which is what the report writer and Gemma 3 narrate from. (Overwriting
     * that path here previously made the G3 candidate tier unreadable.)
     */
    private fun storeFindingsJson() {
        val findings = _state.value.scanResult?.findings ?: return
        val reference = _state.value.scanResult?.seal?.documentReference ?: "findings"
        val fileName = "${reference}_findings.json"
        val json = Json { prettyPrint = true }.encodeToString(findings)
        vault.storeFinding(fileName, json)
    }

    /**
     * Promote a G3-raised candidate after human sign-off (GHRP two-tier rule).
     * The candidate's proposition pair becomes a local engine rule via
     * [com.verumomnis.forensic.update.LocalRuleStore], so the deterministic
     * engine itself detects the contradiction on the next scan — Gemma 3's
     * catch is folded back into the engine.
     */
    fun promoteG3Candidate(candidateId: String, now: Instant = Instant.now()) {
        val registry = _state.value.scanResult?.g3Registry ?: run {
            postEngine("No G3 candidate registry for this case — run a scan first.")
            return
        }
        runCatching {
            val promoted = registry.promote(candidateId, method = "human_signoff", utc = now.toString())
            com.verumomnis.forensic.update.LocalRuleStore.getInstance(getApplication())
                .addPromotedCandidate(promoted)
            vault.storeFinding(
                "g3_promotion_${candidateId}_${now.toString().take(19).replace(":", "-")}.json",
                "{\"action\":\"PROMOTED\",\"candidate_id\":\"$candidateId\",\"method\":\"human_signoff\",\"utc\":\"$now\"}"
            )
            _state.update { it.copy(g3Candidates = registry.allRecords()) }
            postEngine(
                "Candidate $candidateId PROMOTED — its proposition pair is now a local engine rule. " +
                    "The deterministic engine will detect it directly on the next scan."
            )
        }.onFailure { postEngine("Cannot promote $candidateId: ${it.message}") }
    }

    /** Reject a G3-raised candidate. The reason is sealed with it — never deleted. */
    fun rejectG3Candidate(candidateId: String, reason: String, now: Instant = Instant.now()) {
        val registry = _state.value.scanResult?.g3Registry ?: run {
            postEngine("No G3 candidate registry for this case — run a scan first.")
            return
        }
        runCatching {
            registry.reject(candidateId, reason, utc = now.toString())
            vault.storeFinding(
                "g3_rejection_${candidateId}_${now.toString().take(19).replace(":", "-")}.json",
                "{\"action\":\"REJECTED\",\"candidate_id\":\"$candidateId\",\"reason\":${Json.encodeToString(reason)},\"utc\":\"$now\"}"
            )
            _state.update { it.copy(g3Candidates = registry.allRecords()) }
            postEngine("Candidate $candidateId REJECTED — reason sealed with the record.")
        }.onFailure { postEngine("Cannot reject $candidateId: ${it.message}") }
    }

    /** Verify an uploaded file's hash against the sealed vault. */
    fun verifyUploaded(fileName: String, sha512: String) {
        val vaulted = documents.map { it.sha512 } + audios.map { it.sha512 } + medias.map { it.sha512 }
        val msg = when {
            vaulted.contains(sha512) -> "VERIFIED · $fileName matches a sealed vault record (SHA-512 ${sha512.take(12)}…)."
            _state.value.scanResult?.seal?.sha512 == sha512 -> "VERIFIED · matches the case seal."
            else -> "NOT FOUND · $fileName (SHA-512 ${sha512.take(12)}…) is not in this sealed vault. If it claims a Verum seal, the content may be TAMPERED."
        }
        postEngine(msg)
    }

    /**
     * Deep research: searches judicial databases (SAFLII, CourtListener, BAILII, etc.)
     * and the open web for court cases, statutes, and company information relevant
     * to the sealed evidence. Results are stored in [researchFindings] and can be
     * incorporated into reports.
     */
    private var sealedDeepResearchJob: kotlinx.coroutines.Job? = null

    /**
     * Launch an on-device Deep Research Report from Ask Verum Omnis chat.
     * Searches free public sources (Option A1), synthesises strictly on-device (Option B1),
     * automatically seals the PDF (VO-SEAL2), and submits the digest to OpenTimestamps.
     */
    fun startSealedDeepResearch(
        question: String,
        jurisdiction: String = _state.value.jurisdiction.ifBlank { "Global" },
        includeSealedVaultDocs: Boolean = false,
        now: Instant = Instant.now()
    ) {
        val trimmed = question.trim()
        if (trimmed.isBlank()) return
        val assessment = GuardianBrain.validatePrompt(trimmed)
        if (assessment.hardStopRequired) {
            blockForGuardian(assessment)
            return
        }
        sealedDeepResearchJob?.cancel()
        _state.update {
            it.copy(
                chat = it.chat + ChatMessage("You", "Deep research: $trimmed", fromUser = true),
                researching = true,
                deepResearchStatusNotice = "",
                deepResearchProgress = com.verumomnis.forensic.research.ResearchProgress(
                    com.verumomnis.forensic.research.ResearchStage.PLANNING,
                    "Starting on-device deep research…",
                    0, 7
                )
            )
        }
        val activeModel = communicatorModel ?: reportWriterModel
        val completer = activeModel?.let { m ->
            com.verumomnis.forensic.research.OnDeviceTextCompleter { prompt, maxTokens ->
                m.complete(prompt, maxTokens)
            }
        }
        val modelLabel = activeModel?.let { "On-device ${it.name} (llama.cpp)" }
            ?: "On-device deterministic anchored extractor"
        val vaultInputs = if (includeSealedVaultDocs) {
            documents.map { doc ->
                com.verumomnis.forensic.research.VaultDocumentInput(
                    fileName = doc.fileName,
                    sealId = _state.value.scanResult?.seal?.sealId ?: "VAULT-RECORDED",
                    sha512 = doc.sha512,
                    pageCount = 1,
                    extractedText = doc.text
                )
            }
        } else emptyList()

        sealedDeepResearchJob = viewModelScope.launch(Dispatchers.IO) {
            try {
                val pipeline = com.verumomnis.forensic.research.DeepResearchPipeline(
                    completer = completer,
                    modelName = modelLabel,
                    nowProvider = { now }
                )
                val result = pipeline.run(
                    context = getApplication(),
                    vault = vault,
                    request = com.verumomnis.forensic.research.ResearchRequest(
                        question = trimmed,
                        jurisdiction = jurisdiction,
                        includeSealedVaultDocs = includeSealedVaultDocs,
                        vaultDocuments = vaultInputs,
                        timestampMs = now.toEpochMilli()
                    ),
                    onProgress = { prog ->
                        _state.update { it.copy(deepResearchProgress = prog) }
                    }
                )
                _state.update {
                    it.copy(
                        researching = false,
                        deepResearchProgress = null,
                        sealedDeepResearchResult = result,
                        deepResearchStatusNotice = ""
                    )
                }
                refreshVaultStats()
                postAi(
                    "Deep research report sealed (${result.sealId}) with ${result.report.findings.size} anchored finding(s) " +
                        "from ${result.report.externalSources.size} external web source(s). ${result.otsMessage}"
                )
            } catch (_: kotlinx.coroutines.CancellationException) {
                _state.update {
                    it.copy(
                        researching = false,
                        deepResearchProgress = null,
                        deepResearchStatusNotice = "Deep research cancelled. No unsealed report was saved."
                    )
                }
                postAi("Deep research cancelled. No unsealed report was saved.")
            } catch (e: Exception) {
                _state.update {
                    it.copy(
                        researching = false,
                        deepResearchProgress = null,
                        deepResearchStatusNotice = "Deep research failed: ${e.message ?: "unknown error"}"
                    )
                }
                postAi("Deep research could not complete: ${e.message ?: "unknown error"}. Nothing unsealed was saved.")
            }
        }
    }

    fun cancelDeepResearch() {
        sealedDeepResearchJob?.cancel()
        sealedDeepResearchJob = null
    }

    fun openSealedDeepResearch(context: Context) {
        val res = _state.value.sealedDeepResearchResult ?: return
        when (val d = com.verumomnis.forensic.seal.SealedExportGateway.openExternal(
            context = context,
            sourceFile = res.sealedPdfFile,
            otsStatus = res.otsStatus,
            requireOtsAccepted = true,
            wrapIfUnsealed = false
        )) {
            is com.verumomnis.forensic.seal.SealedExportGateway.ExportDecision.Held ->
                _state.update { it.copy(deepResearchStatusNotice = d.reason) }
            is com.verumomnis.forensic.seal.SealedExportGateway.ExportDecision.Blocked ->
                _state.update { it.copy(deepResearchStatusNotice = d.reason) }
            is com.verumomnis.forensic.seal.SealedExportGateway.ExportDecision.Allowed ->
                _state.update { it.copy(deepResearchStatusNotice = "") }
        }
    }

    fun shareSealedDeepResearch(context: Context) {
        val res = _state.value.sealedDeepResearchResult ?: return
        when (val d = com.verumomnis.forensic.seal.SealedExportGateway.share(
            context = context,
            sourceFile = res.sealedPdfFile,
            chooserTitle = "Share sealed deep research report",
            subject = "Verum Omnis Sealed Deep Research Report (${res.sealId})",
            otsStatus = res.otsStatus,
            requireOtsAccepted = true,
            wrapIfUnsealed = false
        )) {
            is com.verumomnis.forensic.seal.SealedExportGateway.ExportDecision.Held ->
                _state.update { it.copy(deepResearchStatusNotice = d.reason) }
            is com.verumomnis.forensic.seal.SealedExportGateway.ExportDecision.Blocked ->
                _state.update { it.copy(deepResearchStatusNotice = d.reason) }
            is com.verumomnis.forensic.seal.SealedExportGateway.ExportDecision.Allowed ->
                _state.update { it.copy(deepResearchStatusNotice = "") }
        }
    }

    fun retryDeepResearchOts() {
        val current = _state.value.sealedDeepResearchResult ?: return
        if (!current.sealedPdfFile.isFile) return
        _state.update { it.copy(deepResearchStatusNotice = "Retrying OpenTimestamps submission…") }
        viewModelScope.launch(Dispatchers.IO) {
            val bytes = current.sealedPdfFile.readBytes()
            when (val ots = documentSealServices.anchorDelivered(bytes)) {
                is OpenTimestampsClient.OtsResult.Success -> {
                    if (ots.proof.isNotEmpty()) {
                        vault.storeOtsProof(current.sealId, java.util.Base64.getEncoder().encodeToString(ots.proof))
                        val binFile = File(vault.seals, "${current.sealId}_delivered.ots").apply { writeBytes(ots.proof) }
                        _state.update {
                            it.copy(
                                sealedDeepResearchResult = current.copy(
                                    otsStatus = ots.status,
                                    otsProofFile = binFile,
                                    otsMessage = "OpenTimestamps calendar accepted digest (${ots.calendar.ifBlank { "public calendar" }}). Ready to share."
                                ),
                                deepResearchStatusNotice = ""
                            )
                        }
                    }
                }
                is OpenTimestampsClient.OtsResult.Failure -> {
                    _state.update {
                        it.copy(deepResearchStatusNotice = "Still unable to reach OpenTimestamps: ${ots.error}")
                    }
                }
            }
        }
    }

    internal fun setDeepResearchUiPreview(
        progress: com.verumomnis.forensic.research.ResearchProgress? = null,
        result: com.verumomnis.forensic.research.SealedDeepResearchResult? = null,
        notice: String = ""
    ) {
        _state.update {
            it.copy(
                deepResearchProgress = progress,
                sealedDeepResearchResult = result,
                deepResearchStatusNotice = notice
            )
        }
    }

    fun deepResearch(now: Instant = Instant.now()) {
        if (!SettingsRepository(getApplication()).ojrsEnabled) {
            postAi("Online Judicial Retrieval (OJRS) is disabled. Enable it in Settings to run deep research.")
            return
        }
        // The seal/findings prep that used to sit here now runs inside the IO
        // coroutine below: sealing triggers the G3 review pass, which is
        // on-device LLM inference and must never block the caller's thread.
        _state.update { it.copy(researching = true) }
        postAi("Initiating deep research across judicial databases and the open web… This may take a moment.")

        viewModelScope.launch(Dispatchers.IO) {
            // Sealing (and the G3 review pass inside it) can run on-device LLM
            // inference — it must happen here, never on the caller's thread.
            if (_state.value.scanResult == null) sealCase(now)
            val findings = _state.value.scanResult?.findings ?: run {
                _state.update { it.copy(researching = false) }
                return@launch
            }
            val caseRef = _state.value.scanResult?.seal?.documentReference ?: "Matter"
            val jurisdiction = _state.value.jurisdiction
            try {
                val research = DeepResearchEngine.research(
                    findings = findings,
                    caseReference = caseRef,
                    jurisdiction = jurisdiction,
                    trigger = ResearchTrigger.USER_REQUEST
                )

                _state.update { it.copy(researchFindings = research, researching = false) }

                // Build and post the chat summary
                val summary = DeepResearchEngine.buildChatSummary(research)
                postAi(summary)

                // Also post a brief engine message about vault storage
                val judicialCount = research.judicialCases.size
                val webCount = research.webResults.size
                val statuteCount = research.applicableStatutes.size
                postEngine(
                    "Deep research complete: $judicialCount judicial case(s), $webCount web source(s), " +
                        "$statuteCount statute(s) found. Confidence: ${research.researchConfidence.name}. " +
                        "All findings stored in the vault as advisory research only."
                )

            } catch (e: Exception) {
                _state.update { it.copy(researching = false) }
                postAi("Deep research encountered an error: ${e.message}. The sealed evidence remains intact. " +
                    "You can retry research or proceed with the existing findings.")
            }
        }
    }

    /**
     * External legal authority citation check (Standard v2.0 paralegal rules).
     *
     * Extracts formal case and statute citations on-device from [queryText] (if it contains
     * citations) or from the sealed bundle's documents and active report. Only the normalized
     * citation strings leave the device — never document text, file names, or personal data.
     *
     * Starting jurisdiction is resolved from the scan's GPS coordinates (or selected venue),
     * plus every additional jurisdiction engaged by the cited authorities (e.g. SA + UAE).
     * Results are stored strictly outside the sealed report body as external web sources.
     */
    fun checkCitations(
        queryText: String? = null,
        service: com.verumomnis.forensic.ojrs.CitationCheckService = com.verumomnis.forensic.ojrs.CitationCheckService()
    ) {
        if (!SettingsRepository(getApplication()).ojrsEnabled) {
            postAi("Online legal citation checking is disabled because Online Judicial Retrieval (OJRS) is off in Settings. Enable OJRS in Settings to check legal authorities online.")
            return
        }
        val stateSnap = _state.value
        val (startingCountry, _) = com.verumomnis.forensic.ojrs.LegalCitationExtractor.resolveStartingJurisdiction(
            gps = stateSnap.gps,
            venueCode = stateSnap.selectedVenueCode ?: stateSnap.jurisdiction
        )
        val fromQuery = queryText?.let {
            com.verumomnis.forensic.ojrs.LegalCitationExtractor.extractFromText(
                text = it,
                sourceDocument = "Chat query",
                defaultJurisdiction = startingCountry
            )
        }.orEmpty()
        val citations = if (fromQuery.isNotEmpty()) {
            fromQuery
        } else {
            val fromDocs = com.verumomnis.forensic.ojrs.LegalCitationExtractor.extractFromDocuments(
                documents = documents.toList(),
                defaultJurisdiction = startingCountry
            )
            val fromReport = stateSnap.report?.let { rep ->
                val legalText = (rep.legalFramework + listOf(rep.body)).joinToString("\n")
                com.verumomnis.forensic.ojrs.LegalCitationExtractor.extractFromText(
                    text = legalText,
                    sourceDocument = rep.reference,
                    defaultJurisdiction = startingCountry
                )
            }.orEmpty()
            (fromDocs + fromReport).distinctBy { "${it.jurisdiction}|${it.kind}|${it.normalizedCitation.uppercase()}" }
        }

        if (citations.isEmpty()) {
            postAi("No formal case or statute citations were found to check. Seal a document containing legal authorities, or type a citation such as 'check citation [2020] ZASCA 60'.")
            return
        }

        _state.update { it.copy(checkingCitations = true) }
        postAi("Checking ${citations.size} legal citation(s) against free open legal databases… Only the citation strings leave this device; your sealed record stays on-device.")

        viewModelScope.launch(Dispatchers.IO) {
            try {
                val checkReport = service.checkAll(
                    citations = citations,
                    gps = stateSnap.gps,
                    venueCode = stateSnap.selectedVenueCode ?: stateSnap.jurisdiction
                )
                val renderedSection = service.formatReportSection(checkReport)
                _state.update { cur ->
                    cur.copy(
                        citationCheckReport = checkReport,
                        checkingCitations = false,
                        // Attach outside the sealed body so the sealed record is never altered.
                        report = cur.report?.copy(
                            citationChecks = checkReport.results,
                            citationCheckSection = renderedSection
                        )
                    )
                }
                postAi(service.formatChatSummary(checkReport))
            } catch (e: Exception) {
                _state.update { it.copy(checkingCitations = false) }
                postAi("External citation check encountered an error: ${e.message}. Your sealed record is unchanged.")
            }
        }
    }

    /** Tax return: Verum fee is 50% of the local accountant benchmark. */
    fun runTaxReturn(entityType: String, jurisdiction: String, revenue: Double, expenses: Double, income: Double, age: Int) {
        val (label, tax) = if (entityType == "individual") {
            "Individual" to TaxModule.calculateIndividualTaxZA(income, age)
        } else {
            "Company" to TaxModule.calculateCompanyTaxZA(revenue, expenses)
        }
        val accountant = TaxModule.estimateAccountantFee(jurisdiction, "tax_return", "moderate", if (entityType == "individual") "individual" else "corporate")
        val verum = TaxModule.verumServiceFee(jurisdiction, "tax_return", "moderate", if (entityType == "individual") "individual" else "corporate")
        postEngine(
            "$label tax (${tax.jurisdiction}): liability R%,.2f. ".format(tax.taxLiability) +
                "Accountant benchmark in $jurisdiction ≈ R%,.0f; Verum Omnis fee is 50%% = R%,.0f. Sealed to the vault."
                    .format(accountant.estimatedFee, verum.estimatedFee)
        )
    }

    /**
     * Actual physical RAM in GB, for the device-tier logic in [ModelLoader].
     *
     * This used to be hard-coded to 6, so every device claimed the same tier: a
     * 2 GB phone would try to load models it cannot hold, and a 16 GB flagship
     * would never load Gemma 4 at all. DeviceTier/ModelLoader were correct all
     * along — they were simply fed a constant.
     *
     * Rounds to nearest rather than truncating: `totalMem` reports slightly less
     * than the nominal figure once the kernel and GPU take their reservation, so
     * a nominal 8 GB device reports ~7.6 GB and would otherwise be demoted out
     * of the flagship tier it belongs to.
     */
    private fun detectDeviceRamGb(): Int = runCatching {
        val am = getApplication<Application>()
            .getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val info = ActivityManager.MemoryInfo().also { am.getMemoryInfo(it) }
        val gb = info.totalMem.toDouble() / (1024.0 * 1024.0 * 1024.0)
        Math.round(gb).toInt().coerceAtLeast(1)
    }.getOrDefault(2) // Unknown device: assume the low tier, never over-claim.

    fun configureDevice(ramGb: Int) {
        val models = ModelLoader.loadModels(ramGb)
        val communicator = ModelLoader.communicator(models)
        val prompt = when (communicator.name) {
            "LFM3", "MiniCPM5" -> ConstitutionalPrompt.communicatorStandard()
            else -> ConstitutionalPrompt.coreDirective()
        }
        _state.update {
            it.copy(
                deviceRamGb = ramGb,
                deviceTier = DeviceTier.forRam(ramGb),
                models = models,
                communicator = communicator.name,
                reportWriter = ModelLoader.reportWriter(models).name,
                systemPrompt = prompt
            )
        }
    }

    /**
     * Recomputes the landing tiles from what is actually in the vault.
     *
     * Sealed counts vaulted artifacts; flagged counts reports carrying
     * contradictions; incomplete extraction must never count as verified.
     * Reading the vault rather than tracking counters
     * means the tiles cannot drift from reality.
     */
    fun refreshVaultStats() {
        viewModelScope.launch(Dispatchers.IO) {
            val reports = runCatching { vault.listReports() }.getOrDefault(emptyList())
            val sealed = runCatching { vault.documentCount() }.getOrDefault(0)
            val flagged = reports.count { it.contradictions.isNotEmpty() }
            val recent = reports
                .sortedByDescending { it.createdAt }
                .take(2)
                .map { r ->
                    RecentActivity(
                        id = r.reference,
                        name = r.title.ifBlank { r.reference },
                        subtitle = if (r.extractionCoverage.any { it.coverage.incomplete }) {
                            "Sealed · incomplete page coverage"
                        } else if (r.contradictions.isEmpty()) {
                            "Sealed · no indicators in extracted text"
                        } else {
                            "${r.contradictions.size} contradiction(s) flagged"
                        },
                        flagged = r.contradictions.isNotEmpty()
                    )
                }
            // Contradiction counts keyed by the same base name the grouper uses,
            // so a set shows the findings of the report that belongs to it.
            val byRef = buildMap {
                reports.forEach { report ->
                    put(report.reference, report.contradictions.size)
                    put(VaultGrouping.baseName(report.reference), report.contradictions.size)
                }
            }
            val findingsFiles = vault.findings.listFiles { file ->
                file.isFile && file.extension.equals("json", ignoreCase = true) &&
                    file.name.contains("finding", ignoreCase = true)
            }?.toList().orEmpty()
            val findingsByReference = reports.mapNotNull { report ->
                File(report.findingsJsonPath).takeIf { file ->
                    file.isFile && file.canonicalFile.parentFile == vault.findings.canonicalFile
                }?.let { report.reference to it }
            }.toMap()
            val certificates = vault.seals.listFiles { file ->
                file.isFile && file.name.startsWith("seal_") &&
                    file.extension.equals("json", ignoreCase = true)
            }?.toList().orEmpty()
            val timestampProofs = vault.seals.listFiles { file ->
                file.isFile && file.extension.equals("ots", ignoreCase = true)
            }?.toList().orEmpty()
            val reportSealShortcodes = reports.associate { it.reference to it.seal.shortcode }
            val sets = runCatching {
                VaultGrouping.group(
                    // Keep operational scratch files and unsealed originals in
                    // private storage; the user-facing vault is the sealed bundle.
                    raw = emptyList(),
                    processed = emptyList(),
                    sealed = vault.reportsSealed.listFiles { file ->
                        file.isFile && file.extension.equals("pdf", ignoreCase = true)
                    }?.toList().orEmpty(),
                    contradictionsByRef = byRef,
                    links = vault.listDocumentLinks(),
                    resolvePath = vault::resolveDocumentPath,
                    findings = findingsFiles,
                    findingsByReportReference = findingsByReference,
                    reportSealShortcodes = reportSealShortcodes,
                    certificates = certificates,
                    timestampProofs = timestampProofs,
                    activeLinkId = reportWorkPrefs().getString(ForensicReportWorkScheduler.PREF_LINK_ID, null)
                )
            }.getOrDefault(emptyList())

            val archived = runCatching {
                com.verumomnis.forensic.chat.ChatArchiveManager.listArchivedSessions(vault)
            }.getOrDefault(emptyList())

            _state.update {
                it.copy(
                    vaultSealedCount = sealed,
                    vaultVerifiedCount = reports.count { r ->
                        r.contradictions.isEmpty() && r.extractionCoverage.none { it.coverage.incomplete }
                    },
                    vaultFlaggedCount = flagged,
                    recentActivity = recent,
                    scanSets = sets,
                    archivedChats = archived
                )
            }
        }
    }

    /**
     * Removes one scan set from this device, then refreshes the vault view.
     *
     * On-device copies only: an OpenTimestamps anchor already submitted stays on
     * the blockchain, and the integrity manifest keeps its record that the
     * artifact existed. Deleting reclaims privacy and space; it does not retract
     * a seal, and it must not rewrite history.
     */
    fun deleteScanSet(set: ScanSet) {
        viewModelScope.launch(Dispatchers.IO) {
            val targetLink = set.id.takeIf { it.startsWith("linked:") }
                ?.removePrefix("linked:")
                ?.let { id -> vault.listDocumentLinks().firstOrNull { it.id == id } }
            val sharedPaths = vault.listDocumentLinks().filter { "linked:${it.id}" != set.id }
                .flatMap {
                    listOfNotNull(it.sourcePath, it.sealedPdfPath, it.reportPdfPath, it.timestampProofPath) +
                        it.bundleSources.mapNotNull { source -> source.sourcePath }
                }
                .map { vault.resolveDocumentPath(it).canonicalPath }.toSet()
            val targetFiles = set.artifacts.map { it.file } +
                targetLink?.bundleSources.orEmpty().mapNotNull { it.sourcePath }
                    .map { vault.resolveDocumentPath(it) }
            targetFiles.distinctBy { it.canonicalPath }
                .filter { it.canonicalPath !in sharedPaths }
                .forEach { vault.delete(it) }
            if (set.id.startsWith("linked:")) {
                vault.delete(File(vault.documentLinks, "${set.id.removePrefix("linked:")}.json"))
            }
            refreshVaultStats()
        }
    }

    /** Clears every stored artifact from this device. See [EvidenceVault.emptyVault]. */
    fun emptyVault() {
        // Stop any report job for documents that are about to be removed, so the
        // Seal screen is ready for a new document instead of waiting on them.
        WorkManager.getInstance(getApplication()).cancelAllWorkByTag(ForensicReportWorkScheduler.TAG)
        detachForensicWorkObserver()
        clearActiveReportWork(null)
        val stagedBundleFiles = _state.value.sealBundleSources.map { it.temporaryFile }
        stagedBundleFiles.forEach { it.delete() }
        _state.update { it.resetSealProgress() }
        viewModelScope.launch(Dispatchers.IO) {
            runCatching { vault.emptyVault() }
            refreshVaultStats()
        }
    }

    /**
     * Completes the Bitcoin anchor for any seal still awaiting attestation.
     *
     * OpenTimestamps returns a pending proof at seal time; confirmation arrives
     * an hour or two later and requires a second call the app never made, so
     * every seal stayed pending indefinitely. Run on launch and on demand, this
     * closes that gap without the user needing to know an upgrade step exists.
     *
     * Network work, so failures are expected and silent — an offline attempt
     * leaves the pending proof untouched.
     */
    fun upgradePendingAnchors() {
        viewModelScope.launch(Dispatchers.IO) {
            val upgrader = AnchorUpgrader(vault)
            val outcomes = runCatching { upgrader.upgradeAllPending() }
                .getOrDefault(emptyList())
            val docs = runCatching { upgrader.upgradeDocumentProofs() }.getOrDefault(emptyList())
            val confirmed = outcomes.count { it.newlyConfirmed } + docs.count { it.newlyConfirmed }
            if (confirmed > 0) {
                postEngine(
                    "Bitcoin attestation confirmed for $confirmed sealed document(s). " +
                        "Their timestamps are now independently verifiable."
                )
                refreshVaultStats()
            }
        }
    }

    fun setGps(gps: GpsRecord) {
        _state.update { it.copy(gps = gps, gpsUnavailable = false) }
    }

    /**
     * No usable fix was obtained (spec §4.4). Recorded explicitly so the seal
     * metadata and QR detail can show "location unavailable" instead of a stale
     * or placeholder coordinate — a wrong location on forensic evidence is worse
     * than none.
     */
    fun setGpsUnavailable() {
        _state.update { it.copy(gps = null, gpsUnavailable = true) }
    }

    fun setSealStage(stage: SealStage) {
        _state.update { it.copy(sealStage = stage) }
    }

    fun clearGuardianBlock() {
        _state.update { it.copy(guardianBlock = null) }
    }

    /** Log a B9 hard-stop to the Silence Ledger and block the UI until the user acts. */
    private fun blockForGuardian(assessment: GuardianAssessment, now: Instant = Instant.now()) {
        if (assessment.violations.isNotEmpty()) {
            silenceLedger.appendAll(assessment, now)
        }
        _state.update { it.copy(guardianBlock = assessment) }
    }

    /** Show picked files to the user for preview before sealing. */
    fun setPendingFiles(files: List<PendingFilePreview>) {
        _state.update { it.copy(pendingFiles = files, sealStage = SealStage.IDLE) }
    }

    /** Discard the pending preview without sealing. */
    fun clearPendingFiles() {
        _state.update { it.copy(pendingFiles = emptyList(), sealStage = SealStage.IDLE) }
    }

    /** Saved gaps also remain available after a restart or an all-unread ingest. */
    fun loadPdfPageReview() {
        viewModelScope.launch(Dispatchers.IO) { refreshPdfRetrySnapshot(clearBusy = false) }
    }

    /** Rendering the original is independent of extraction and never starts a retry. */
    suspend fun loadPdfPagePreview(
        record: com.verumomnis.forensic.model.DocumentExtractionCoverage,
        pageNumber: Int
    ): android.graphics.Bitmap = kotlinx.coroutines.withContext(Dispatchers.IO) {
        pdfPagePreview.load(record, pageNumber)
    }

    /** Loads retry provenance/report state together so disk errors cannot leave recovery busy forever. */
    private fun refreshPdfRetrySnapshot(clearBusy: Boolean) {
        try {
            val records = vault.listPdfExtractions()
            val retryRecords = records.filter { it.coverage.retryAttempt != null }
            val savedReports = vault.listReports()
            val service = pdfRetryService()
            val recoveries = retryRecords.mapNotNull { record ->
                runCatching { service.recoverSaved(record, savedReports) }.getOrNull()
            }
            _state.update { current ->
                val activeAttempt = current.pdfRetryResult?.record?.coverage?.retryAttempt?.id
                current.copy(
                    pdfRetryBusy = if (clearBusy) false else current.pdfRetryBusy,
                    pdfReviewRecords = records,
                    pdfRetryRecoveries = recoveries,
                    pdfRetryResult = if (activeAttempt == null) current.pdfRetryResult else
                        recoveries.firstOrNull { it.record.coverage.retryAttempt?.id == activeAttempt }
                )
            }
        } catch (_: Exception) {
            _state.update {
                it.copy(
                    pdfRetryBusy = if (clearBusy) false else it.pdfRetryBusy,
                    pdfRetryMessage = "Saved OCR retry status could not be reloaded. The saved page data and earlier reports were not changed; check storage and reopen this screen."
                )
            }
        }
    }

    private fun pdfRetryService() = com.verumomnis.forensic.engine.PdfRetryService(
        vault,
        getApplication<Application>().cacheDir,
        pdfPageRetry,
        reportPdfWriter,
        signReport = { it.copy(seal = signAndUpdateSeal(it.seal)) },
        constitution = com.verumomnis.forensic.core.AndroidConstitutionV8.load(getApplication())
    )

    @Synchronized
    fun retryPdfPages(source: com.verumomnis.forensic.model.DocumentExtractionCoverage, pages: List<Int>) {
        val current = _state.value
        if (current.pdfRetryBusy || current.sealBusy || current.scanning || current.reportPdfGenerating) return
        val cancellation = AtomicBoolean(false)
        activePdfRetryCancellation = cancellation
        _state.update {
            it.copy(
                pdfRetryBusy = true,
                pdfRetryCanCancel = true,
                pdfRetryCancelRequested = false,
                pdfRetryProgress = com.verumomnis.forensic.engine.PdfRetryProgress(0, pages.size),
                pdfRetrySourceName = source.fileName,
                pdfRetryMessage = "Reading selected original pages on this device. Cancel stops after the current page and saves only completed pages.",
                pdfRetryResult = null
            )
        }
        val priorReference = current.report?.takeIf { report ->
            report.extractionCoverage.any { it.sha512 == source.sha512 }
        }?.reference ?: source.coverage.retryAttempt?.priorReportReference
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val result = pdfRetryService().retry(
                    source, pages, priorReference,
                    isCancellationRequested = cancellation::get,
                    onProgress = { progress ->
                        _state.update { it.copy(pdfRetryProgress = progress) }
                    },
                    onExtractionFinished = {
                        _state.update { it.copy(pdfRetryCanCancel = false, pdfRetryCancelRequested = false) }
                    }
                )
                _state.update {
                    it.copy(
                        pdfRetryResult = result,
                        pdfRetryMessage = result.message,
                        pdfRetryRecoveries = (it.pdfRetryRecoveries.filterNot { existing ->
                            existing.record.coverage.retryAttempt?.id == result.record.coverage.retryAttempt?.id
                        } + result)
                    )
                }
            } catch (e: Exception) {
                _state.update { it.copy(pdfRetryMessage =
                    "Page retry did not complete. ${e.message.orEmpty()} Earlier reports and original evidence were not changed.") }
            } finally {
                activePdfRetryCancellation = null
                _state.update {
                    it.copy(pdfRetryCanCancel = false, pdfRetryCancelRequested = false,
                        pdfRetryProgress = null, pdfRetrySourceName = "")
                }
                refreshPdfRetrySnapshot(clearBusy = true)
                refreshVaultStats()
            }
        }
    }

    /** Stops OCR cooperatively after the current page; it never cancels persistence or closes a live renderer. */
    fun cancelPdfRetry() {
        val cancellation = activePdfRetryCancellation ?: return
        if (cancellation.compareAndSet(false, true)) {
            _state.update {
                it.copy(
                    pdfRetryCanCancel = false,
                    pdfRetryCancelRequested = true,
                    pdfRetryMessage = "Stopping after the current OCR page. Completed page text will be saved; unprocessed pages will remain unchanged."
                )
            }
        }
    }

    /** Resume findings/report generation from saved page text; never re-runs OCR. */
    fun resumePdfRetryReport(record: com.verumomnis.forensic.model.DocumentExtractionCoverage) {
        runPdfRetryRecovery(record, resumeReport = true)
    }

    /** Retry exporting a report snapshot already persisted for this OCR attempt. */
    fun retryPdfReviewExport(record: com.verumomnis.forensic.model.DocumentExtractionCoverage) {
        runPdfRetryRecovery(record, resumeReport = false)
    }

    private fun runPdfRetryRecovery(
        record: com.verumomnis.forensic.model.DocumentExtractionCoverage,
        resumeReport: Boolean
    ) {
        if (_state.value.pdfRetryBusy || _state.value.sealBusy || _state.value.scanning ||
            _state.value.reportPdfGenerating
        ) return
        _state.update { it.copy(pdfRetryBusy = true) }
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val service = pdfRetryService()
                val result = if (resumeReport) service.resumeReport(record)
                    else service.retryReportPdf(record)
                _state.update {
                    it.copy(
                        pdfRetryResult = result,
                        pdfRetryMessage = result.message,
                        pdfRetryRecoveries = (it.pdfRetryRecoveries.filterNot { existing ->
                            existing.record.coverage.retryAttempt?.id ==
                                result.record.coverage.retryAttempt?.id
                        } + result)
                    )
                }
            } catch (_: Exception) {
                _state.update {
                    it.copy(pdfRetryMessage = if (resumeReport) {
                        "Saved page text remains available, but report recovery failed. Check storage and resume again. Earlier reports and original evidence were unchanged."
                    } else {
                        "The saved retry report remains unchanged, but its PDF could not be exported. Check storage and retry export."
                    })
                }
            } finally {
                refreshPdfRetrySnapshot(clearBusy = true)
                refreshVaultStats()
            }
        }
    }

    private data class StoredSealBundle(
        val link: com.verumomnis.forensic.model.LinkedDocumentRecord,
        val sealedFile: File,
        val outputs: List<SavedSealOutput>
    )

    private fun storeSealOutputs(
        link: com.verumomnis.forensic.model.LinkedDocumentRecord,
        sourceName: String,
        result: com.verumomnis.forensic.seal.DocumentSealer.SealedDocument,
        ots: OpenTimestampsClient.OtsResult?,
        identity: SealMetadataCodec.SealIdentity?,
        gps: GpsRecord?,
        device: String?,
        includeInQr: Boolean,
        passwordProtected: Boolean
    ): StoredSealBundle {
        runCatching { com.tom_roush.pdfbox.android.PDFBoxResourceLoader.init(getApplication()) }
        val directory = websiteSealDir()
        val sealedFile = SealedOutputNames.createUniqueFile(
            directory, SealedOutputNames.websiteSealedPdf(sourceName, passwordProtected)
        )
        sealedFile.writeBytes(result.sealedPdf)
        val outputs = mutableListOf(SavedSealOutput("Sealed document", sealedFile))
        val deliveredSha512 = com.verumomnis.forensic.seal.SealHasher.sha512Hex(result.sealedPdf)
        val deliveredSha256 = com.verumomnis.forensic.seal.SealHasher.sha256Hex(result.sealedPdf)
        var updated = link.copy(
            sealedPdfPath = vault.documentPath(sealedFile),
            sealId = result.sealId,
            sealedSha512 = deliveredSha512,
            sealedAt = Instant.ofEpochMilli(result.metadata.t).toString(),
            passwordProtected = passwordProtected,
            identityInPublicQr = includeInQr
        )
        val proof = (ots as? OpenTimestampsClient.OtsResult.Success)?.proof?.takeIf { it.isNotEmpty() }
        if (proof != null) {
            val proofFile = SealedOutputNames.createUniqueFile(
                directory, SealedOutputNames.websiteTimestampProof(sourceName, result.sealId)
            )
            proofFile.writeBytes(proof)
            updated = updated.copy(timestampProofPath = vault.documentPath(proofFile))
            outputs += SavedSealOutput("OpenTimestamps proof", proofFile)
        }
        val certificates = runCatching {
            com.verumomnis.forensic.seal.CertificateBundle.build(
                com.verumomnis.forensic.seal.CertificateBundle.Input(
                    sourceName = sourceName,
                    sealId = result.sealId,
                    originalSha512 = result.sha512,
                    originalSha256 = result.sha256,
                    deliveredSha512 = deliveredSha512,
                    deliveredSha256 = deliveredSha256,
                    sealedAtMs = result.metadata.t,
                    sealType = result.metadata.type,
                    org = result.metadata.org,
                    verifyUrl = result.verifyUrl,
                    pageCount = result.pageCount,
                    passwordProtected = passwordProtected,
                    identityPublishedInQr = includeInQr,
                    identity = identity,
                    gps = gps?.let { "${it.latitude}, ${it.longitude}" },
                    gpsAccuracyM = gps?.accuracy?.takeIf { it > 0 }?.let { Math.round(it).toInt() },
                    device = device,
                    otsAccepted = proof != null,
                    otsDigest = if (proof != null) deliveredSha256 else null,
                    priorChain = result.priorChain
                ),
                getApplication<Application>()
            )
        }.getOrNull()
        if (certificates != null) {
            val sealCert = SealedOutputNames.createUniqueFile(directory, SealedOutputNames.sealCertificate(sourceName))
            sealCert.writeBytes(certificates.sealCertificate)
            val privateCert = SealedOutputNames.createUniqueFile(directory, SealedOutputNames.privateCertificate(sourceName))
            privateCert.writeBytes(certificates.privateCertificate)
            outputs += SavedSealOutput("Seal certificate", sealCert)
            outputs += SavedSealOutput("Private certificate", privateCert)
            val anchorPath = certificates.anchorCertificate?.let { bytes ->
                val anchor = SealedOutputNames.createUniqueFile(
                    directory, SealedOutputNames.anchorCertificate(sourceName, result.sealId)
                )
                anchor.writeBytes(bytes)
                outputs += SavedSealOutput("Blockchain anchor certificate", anchor)
                vault.documentPath(anchor)
            }
            updated = updated.copy(
                sealCertificatePath = vault.documentPath(sealCert),
                privateCertificatePath = vault.documentPath(privateCert),
                anchorCertificatePath = anchorPath
            )
        }
        vault.saveDocumentLink(updated)
        return StoredSealBundle(updated, sealedFile, outputs)
    }

    private fun websiteSealDir(): File =
        File(getApplication<Application>().filesDir, "vault/reports/sealed").apply { mkdirs() }

    /** SHA-512 of sealed PDFs already in this vault with the given size (cheap pre-filter). */
    private fun knownSealedSha512(size: Long): Set<String> {
        val recorded = runCatching { vault.listDocumentLinks() }.getOrDefault(emptyList())
        val fromLinks = recorded.mapNotNull { it.sealedSha512 }
        val fromFiles = websiteSealDir().listFiles().orEmpty()
            .filter { it.isFile && it.length() == size && it.name.endsWith(".pdf", ignoreCase = true) }
            .mapNotNull { runCatching { com.verumomnis.forensic.crypto.Sha512.hash(it) }.getOrNull() }
        return (fromLinks + fromFiles).map { it.lowercase() }.toSet()
    }

    /**
     * The selected PDF is a verified sealed original. It is NOT sealed again.
     * With a report requested, the sealed original itself is preserved and analysed,
     * and the report cites its seal. Returns the scheduled report work ID, if any.
     */
    private suspend fun handleVerifiedSealedOriginal(
        bytes: ByteArray,
        name: String,
        now: Instant,
        forensic: Boolean,
        request: UiState,
        check: com.verumomnis.forensic.seal.PresealedDocumentCheck.Outcome
    ): UUID? {
        val sealId = check.sealId ?: runCatching {
            vault.listDocumentLinks().firstOrNull { it.sealedSha512.equals(check.fileSha512, ignoreCase = true) }?.sealId
        }.getOrNull()
        val sealLabel = sealId?.let { "seal $it" } ?: "its existing seal"
        val checkStep = SealPipelineStep(
            "Seal check", "Seal check",
            "Verified original · $sealLabel · not sealed again",
            SealPipelineStepStatus.COMPLETE
        )
        if (!forensic) {
            _state.update {
                it.copy(
                    sealBusy = false,
                    sealSourceAlreadySealed = true,
                    sealPipeline = listOf(checkStep),
                    sealNotice = "This PDF is already sealed ($sealLabel) and was verified as the unaltered original. " +
                        "It was not sealed again. Choose \"Seal document with forensic report\" to analyse it."
                )
            }
            postEngine("Already-sealed original verified ($sealLabel). Not sealed again.")
            return null
        }
        val sourceHash = vault.preservePdfSource(bytes)
        val link = newDocumentLink(name, sourceHash, now, true).copy(
            sourceAlreadySealed = true,
            sealId = sealId,
            sealedSha512 = check.fileSha512,
            sealCheckBasis = check.basis
        )
        vault.saveDocumentLink(link)
        _state.update {
            it.copy(
                sealSourceAlreadySealed = true,
                sealPipeline = listOf(
                    checkStep,
                    SealPipelineStep("Forensic report", "Forensic report",
                        "Analysing the verified sealed original", SealPipelineStepStatus.PROCESSING)
                ),
                reportPdfSourceName = name,
                sealNotice = "This PDF is already sealed ($sealLabel) and was verified as the unaltered original. " +
                    "It was not sealed again; a new forensic report is being prepared that cites this seal."
            )
        }
        val workId = ForensicReportWorkScheduler.enqueue(
            context = getApplication(),
            sourceSha512 = sourceHash,
            sourceName = name,
            linkId = link.id,
            selectedVenueCode = request.selectedVenueCode,
            gps = request.gps
        )
        reportWorkPrefs().edit()
            .putString(ForensicReportWorkScheduler.PREF_WORK_ID, workId.toString())
            .putString(ForensicReportWorkScheduler.PREF_LINK_ID, link.id)
            .putString(ForensicReportWorkScheduler.PREF_SOURCE_NAME, name)
            .apply()
        withContext(Dispatchers.Main) { observeForensicReportWork(workId) }
        postEngine("Already-sealed original verified ($sealLabel). Not sealed again; forensic report continues in the background.")
        refreshVaultStats()
        return workId
    }

    private fun newDocumentLink(name: String, hash: String, now: Instant, forensic: Boolean) =
        com.verumomnis.forensic.model.LinkedDocumentRecord(
            id = java.util.UUID.randomUUID().toString(),
            sourceName = name,
            sourceSha512 = hash,
            createdAt = now.toString(),
            sourcePath = vault.documentPath(File(vault.evidenceRaw, "pdf_source_$hash.pdf")),
            forensicRequested = forensic
        ).also { vault.saveDocumentLink(it) }

    private fun deviceString(): String {
        val cores = Runtime.getRuntime().availableProcessors()
        return "Android|$cores|${TimeZone.getDefault().id}"
    }

    fun uriFileName(uri: Uri, context: Context): String {
        var name: String? = null
        context.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) {
                val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (idx >= 0) name = cursor.getString(idx)
            }
        }
        return name?.takeIf { it.isNotBlank() } ?: uri.lastPathSegment?.substringAfterLast('/') ?: "sealed_document.pdf"
    }

    /**
     * Seal an arbitrary PDF with the website-compatible VO-DSS-1.2 layer.
     * The sealed PDF is written to vault/reports/sealed and exposed for sharing.
     */
    fun sealDocumentWebsiteFormat(uri: Uri, context: Context, now: Instant = Instant.now()) {
        viewModelScope.launch(Dispatchers.IO) {
            _state.update { it.copy(websiteSealStatus = "Reading PDF…", websiteSealedFile = null) }
            runCatching {
                val originalName = uriFileName(uri, context)
                val bytes = context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
                    ?: throw IllegalStateException("Could not read $originalName")
                val sourceHash = vault.preservePdfSource(bytes)
                var link = newDocumentLink(originalName, sourceHash, now, false)
                val gps = _state.value.gps
                val formIdentity = _state.value.sealIdentity
                val includeInQr = _state.value.includeIdentityInQr
                val sealIdentity = SealMetadataCodec.SealIdentity(
                    n = formIdentity.fullName.takeIf { it.isNotBlank() },
                    id = formIdentity.idNumber.takeIf { it.isNotBlank() },
                    a = formIdentity.address.takeIf { it.isNotBlank() },
                    e = formIdentity.email.takeIf { it.isNotBlank() }
                )
                val device = deviceString()
                val result = DocumentSealer.sealWithBundledWatermark(
                    context = context,
                    originalPdfBytes = bytes,
                    options = DocumentSealer.SealOptions(
                        timestampMs = now.toEpochMilli(),
                        sealType = "private",
                        identity = sealIdentity,
                        gpsLat = gps?.latitude?.toString(),
                        gpsLng = gps?.longitude?.toString(),
                        gpsAccuracyM = gps?.accuracy?.takeIf { it > 0 }?.let { Math.round(it).toInt() },
                        device = device,
                        originalName = originalName,
                        anchorToBlockchain = false,
                        includeIdentityAndGpsInQr = includeInQr
                    )
                )
                val ots = runCatching { documentSealServices.anchorDelivered(result.sealedPdf) }.getOrElse {
                    OpenTimestampsClient.OtsResult.Failure("Timestamp submission failed.", OtsStatus.FAILED)
                }
                val timestampSubmission = when (ots) {
                    is OpenTimestampsClient.OtsResult.Success ->
                        if (ots.proof.isEmpty()) OtsStatus.FAILED else ots.status
                    is OpenTimestampsClient.OtsResult.Failure -> ots.status
                }
                link = link.copy(
                    timestampSubmission = timestampSubmission,
                    timestampVerification = (ots as? OpenTimestampsClient.OtsResult.Success)?.verification
                )
                val stored = storeSealOutputs(
                    link, originalName, result, ots, sealIdentity, gps, device, includeInQr, passwordProtected = false
                )
                _state.update {
                    it.copy(
                        websiteSealedFile = stored.sealedFile,
                        sealOutputs = stored.outputs,
                        websiteSealStatus = "Sealed ${originalName} → ${result.sealId} (${result.pageCount} page(s)). Saved to vault/reports/sealed."
                    )
                }
                postEngine("Website-format seal complete: ${result.sealId} · ${result.verifyUrl}")
                refreshVaultStats()
            }.onFailure { e ->
                _state.update { it.copy(websiteSealStatus = "Seal failed: ${e.message}", websiteSealedFile = null) }
                postEngine("Website-format seal failed: ${e.message}")
            }
        }
    }

    /** Share the last website-format sealed PDF via the system's PDF chooser. */

    /**
     * Later Bitcoin anchoring for a verified sealed original (for example one
     * sealed offline). Only when PresealedDocumentCheck says VERIFIED_ORIGINAL.
     * The PDF is read only: never sealed again, never re-watermarked, bytes
     * unchanged. Only SHA-256 of the exact file goes to the calendars, and the
     * .ots receipt is written as a separate file.
     */
    fun anchorSealedOriginalLater() {
        val st = _state.value
        val bytes = st.sealPdfBytes ?: return
        if (!st.sealSourceAlreadySealed || st.laterAnchorBusy || st.laterAnchorStatus == "SUBMITTED") return
        _state.update { it.copy(laterAnchorBusy = true, laterAnchorMessage = "") }
        com.verumomnis.forensic.work.DocumentSealScope.scope.launch {
            val before = com.verumomnis.forensic.seal.SealHasher.sha512Hex(bytes)
            val check = com.verumomnis.forensic.seal.PresealedDocumentCheck.classify(
                bytes, knownSealedSha512(bytes.size.toLong())
            )
            if (check.status != com.verumomnis.forensic.seal.PresealedDocumentCheck.Status.VERIFIED_ORIGINAL) {
                _state.update {
                    it.copy(laterAnchorBusy = false, laterAnchorStatus = "",
                        laterAnchorMessage = "This file is not a verified sealed original, so it was not anchored.")
                }
                return@launch
            }
            val result = com.verumomnis.forensic.seal.OpenTimestampsClient.submitDeliveredFile(bytes)
            val unchanged = com.verumomnis.forensic.seal.SealHasher.sha512Hex(bytes) == before
            when (result) {
                is com.verumomnis.forensic.seal.OpenTimestampsClient.OtsResult.Success -> {
                    val submittedAt = java.time.Instant.now().toString()
                    val sealId = check.sealId ?: "verum-omnis-seal"
                    val dir = java.io.File(getApplication<Application>().filesDir, "vault/reports/sealed").apply { mkdirs() }
                    var file = java.io.File(dir, "$sealId-later-anchor.ots")
                    var n = 2
                    while (file.exists()) { file = java.io.File(dir, "$sealId-later-anchor-$n.ots"); n++ }
                    file.writeBytes(result.proof)
                    // Keep the later receipt with the sealed document's vault record so the
                    // launch-time upgrade can confirm its Bitcoin block and write the
                    // updated anchor certificate. The sealed PDF itself is not touched.
                    runCatching {
                        val sha = com.verumomnis.forensic.seal.SealHasher.sha512Hex(bytes)
                        vault.listDocumentLinks().firstOrNull { it.sealedSha512.equals(sha, ignoreCase = true) }?.let { link ->
                            if (link.timestampProofPath == null) {
                                vault.saveDocumentLink(link.copy(
                                    timestampProofPath = vault.documentPath(file),
                                    timestampSubmission = com.verumomnis.forensic.model.OtsStatus.PENDING
                                ))
                            }
                        }
                    }
                    _state.update {
                        it.copy(
                            laterAnchorBusy = false,
                            laterAnchorStatus = "SUBMITTED",
                            laterAnchorSubmittedAtUtc = submittedAt,
                            laterAnchorReceiptFile = file,
                            laterAnchorMessage = "Anchored to the Bitcoin blockchain by its .ots receipt: an OpenTimestamps calendar accepted this sealed file's digest at " +
                                submittedAt + " (UTC). Confirmation normally follows within a couple of hours. The existing seal was kept: the file was not sealed again " +
                                "and no watermark was added" + (if (unchanged) ", so its bytes are unchanged." else ".") +
                                " The seal time is the sealing device's clock; the anchor submission time is when the calendar accepted the digest, " +
                                "which can be later when a file sealed offline is anchored afterwards. Once confirmed, the Bitcoin block proves the fingerprint existed no later than that block."
                        )
                    }
                }
                is com.verumomnis.forensic.seal.OpenTimestampsClient.OtsResult.Failure -> {
                    _state.update {
                        it.copy(laterAnchorBusy = false, laterAnchorStatus = "OFFLINE",
                            laterAnchorMessage = "Bitcoin anchor: not submitted — " + result.error + " The sealed file was not changed.")
                    }
                }
            }
        }
    }

    fun shareLaterAnchorReceipt(context: Context) {
        _state.value.laterAnchorReceiptFile?.takeIf { it.isFile }?.let {
            com.verumomnis.forensic.pdf.SealedPdfExporter(context).share(it)
        }
    }


    /** A file chosen for sealing, or one from a chosen ZIP. Read when its turn comes. */
    private class PickedFile(val name: String, val read: () -> ByteArray?)

    /**
     * Seals voice notes, videos, photos and chat exports, and shares them as one bundle.
     * Every chosen file is either sealed or named in the returned message.
     */
    fun sealPickedFiles(
        context: Context,
        uris: List<Uri>,
        transcribe: Boolean,
        zipPassword: String? = null,
        now: Instant = Instant.now(),
        onProgress: (String) -> Unit = {}
    ): String {
        val unpacked = File(context.cacheDir, "audio-seal-unpacked").apply { deleteRecursively() }
        return try {
            sealPickedFiles(context, uris, transcribe, zipPassword, now, onProgress, unpacked)
        } finally {
            unpacked.deleteRecursively()
        }
    }

    private fun sealPickedFiles(
        context: Context,
        uris: List<Uri>,
        transcribe: Boolean,
        zipPassword: String?,
        now: Instant,
        onProgress: (String) -> Unit,
        unpackDirectory: File
    ): String {
        val picked = mutableListOf<PickedFile>()
        val notSealed = mutableListOf<String>()
        uris.forEachIndexed { index, uri ->
            val name = runCatching {
                context.contentResolver.query(uri, null, null, null, null)?.use { c ->
                    val i = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (c.moveToFirst() && i >= 0) c.getString(i) else null
                }
            }.getOrNull() ?: uri.lastPathSegment ?: "file"
            if (name.lowercase().endsWith(".zip")) {
                onProgress("Unpacking $name…")
                val zip = try {
                    context.contentResolver.openInputStream(uri)
                        ?.let { AudioSeal.unpackZip(it, File(unpackDirectory, index.toString())) }
                } catch (e: AudioSeal.ZipTooLarge) {
                    return e.message.orEmpty()
                } catch (e: Exception) {
                    return "$name could not be unpacked (${e.message}). Nothing was sealed."
                }
                if (zip == null) notSealed += "$name (could not be read)"
                else {
                    picked += zip.files.map { entry -> PickedFile(entry.name) { entry.file.readBytes() } }
                    notSealed += zip.notRead
                }
            } else {
                picked += PickedFile(name) { context.contentResolver.openInputStream(uri)?.use { it.readBytes() } }
            }
        }
        val total = picked.size + notSealed.size
        if (picked.isEmpty()) return "No files could be read."

        val dir = File(context.cacheDir, "audio-seal").apply { deleteRecursively(); mkdirs() }
        val share = mutableListOf<File>()
        val items = mutableListOf<AudioSeal.Item>()
        val notes = mutableListOf<String>()
        val untimed = " Not timestamped: no calendar could be reached."

        /** Adds a sealed PDF and the .ots receipt for exactly that file. False when there is no receipt. */
        fun addSealedPdf(fileName: String, pdf: ByteArray): Boolean {
            val file = SealedOutputNames.createUniqueFile(dir, fileName).apply { writeBytes(pdf) }
            share += file
            val proof = (documentSealServices.anchorDelivered(pdf) as? OpenTimestampsClient.OtsResult.Success)
                ?.proof?.takeIf { it.isNotEmpty() } ?: return false
            share += File(dir, file.nameWithoutExtension + ".ots").apply { writeBytes(proof) }
            return true
        }

        val chats = picked.filter { it.name.lowercase().endsWith(".txt") }
            .mapNotNull { chat -> runCatching { chat.read()?.toString(Charsets.UTF_8) }.getOrNull()?.let { chat.name to it } }
        val gps = _state.value.gps
        val identity = _state.value.sealIdentity
        val privateDetails = AudioSeal.PrivateDetails(
            identity = SealMetadataCodec.SealIdentity(
                n = identity.fullName.takeIf { it.isNotBlank() },
                id = identity.idNumber.takeIf { it.isNotBlank() },
                a = identity.address.takeIf { it.isNotBlank() },
                e = identity.email.takeIf { it.isNotBlank() }
            ),
            gps = gps?.let {
                "${it.latitude}, ${it.longitude}" +
                    (it.accuracy.takeIf { m -> m > 0 }?.let { m -> " (±${Math.round(m)}m)" } ?: "")
            },
            device = deviceString()
        )
        var sealedCount = 0
        var privateSaved = 0
        var privateFailed = 0
        picked.forEachIndexed { index, file ->
            val name = file.name
            onProgress("Sealing ${index + 1} of ${picked.size}: $name…")
            try {
                val lower = name.lowercase()
                val known = AudioSeal.isAudioOrVideo(name) || AudioSeal.isPhoto(name) || lower.endsWith(".txt")
                if (!known) {
                    notSealed += if (lower.endsWith(".pdf")) "$name (a PDF: seal it from Seal Document)"
                        else "$name (not a voice note, video, photo or chat export)"
                    return@forEachIndexed
                }
                val bytes = file.read()?.takeIf { it.isNotEmpty() }
                if (bytes == null) {
                    notSealed += "$name (empty or could not be read)"
                    return@forEachIndexed
                }
                val stem = SealedOutputNames.sourceStem(name.substringBeforeLast('.'))
                when {
                    AudioSeal.isAudioOrVideo(name) -> {
                        var item = AudioSeal.sealOne(
                            context, name, bytes, now.toEpochMilli(), documentSealServices.anchorDelivered, privateDetails
                        )
                        if (transcribe) {
                            val (text, note) = AudioSeal.transcribeRecording(bytes, name)
                            item = item.copy(transcript = text, transcriptNote = note)
                        }
                        val hit = chats.firstNotNullOfOrNull { AudioSeal.manifestLineFor(it.second, name) }
                        if (hit != null) item = item.copy(manifestLine = hit.line, manifestSender = hit.sender, manifestTime = hit.time)
                        val original = SealedOutputNames.createUniqueFile(dir, SealedOutputNames.recording(name))
                        original.writeBytes(bytes)
                        val base = original.nameWithoutExtension + "-" + item.sealId
                        share += original
                        share += File(dir, "$base-seal-certificate.pdf").apply { writeBytes(item.certificate) }
                        item.ots?.let { proof -> share += File(dir, "$base.ots").apply { writeBytes(proof) } }
                        runCatching {
                            SealedOutputNames.createUniqueFile(
                                websiteSealDir(), SealedOutputNames.recordingPrivateCertificate(name, item.sealId)
                            ).writeBytes(item.privateCertificate)
                        }.onSuccess { privateSaved++ }.onFailure { privateFailed++ }
                        // The recording is on disk now; a chat can hold hundreds of them.
                        items += item.copy(bytes = ByteArray(0))
                        notes += "$name was sealed unchanged as ${item.sealId}." + if (item.otsAccepted) "" else untimed
                    }
                    AudioSeal.isPhoto(name) -> {
                        val sealed = DocumentSealer.sealWithBundledWatermark(
                            context, AudioSeal.photoToPdf(name, bytes, context),
                            DocumentSealer.SealOptions(
                                timestampMs = now.toEpochMilli(), anchorToBlockchain = false, originalName = name
                            )
                        )
                        val timed = addSealedPdf("$stem-sealed.pdf", sealed.sealedPdf)
                        notes += "$name was placed on a PDF page and sealed as ${sealed.sealId}." + if (timed) "" else untimed
                    }
                    else -> {
                        val timed = addSealedPdf("$stem-chat-export-sealed.pdf", AudioSeal.chatTextPdf(context, name, bytes, now))
                        notes += "$name was placed on sealed pages and tied to matching voice notes in the report." +
                            if (timed) "" else untimed
                    }
                }
                sealedCount++
            } catch (e: Exception) {
                notSealed += "$name (${e.message ?: "sealing failed"})"
            }
        }
        if (items.isNotEmpty()) {
            onProgress("Sealing the report and the custody log…")
            val report = addSealedPdf("voice-note-evidence-report-sealed.pdf", AudioSeal.reportPdf(context, items, now))
            notes += "Voice-Note Evidence Report sealed." + if (report) "" else untimed
            val custody = addSealedPdf(
                "audio-custody-log-sealed.pdf",
                AudioSeal.custodyPdf(context, items, now, chats.joinToString(", ") { it.first }.ifBlank { null })
            )
            notes += "Audio custody log sealed." + if (custody) "" else untimed
        }
        if (privateSaved > 0) {
            notes += "Private certificates saved on this device: $privateSaved. Find them in the Vault. They hold your details and are not in the bundle."
            refreshVaultStats()
        }
        if (privateFailed > 0) notes += "Private certificates that could not be saved: $privateFailed."
        val summary = "Sealed $sealedCount of $total files." +
            if (notSealed.isEmpty()) "" else "\nNot sealed: " + notSealed.joinToString("; ") + "."
        if (share.isEmpty()) return summary
        val decision = com.verumomnis.forensic.seal.SealedExportGateway.shareBundle(
            context, items.firstOrNull()?.sealId ?: "voice-notes", share, zipPassword?.takeIf { it.length >= 8 }
        )
        val gate = when (decision) {
            is com.verumomnis.forensic.seal.SealedExportGateway.ExportDecision.Allowed -> "Bundle ready to share."
            is com.verumomnis.forensic.seal.SealedExportGateway.ExportDecision.Held -> decision.reason
            is com.verumomnis.forensic.seal.SealedExportGateway.ExportDecision.Blocked -> decision.reason
        }
        return (listOf(summary) + notes + gate).joinToString("\n")
    }

    fun shareSealedBundle(context: Context, zipPassword: String? = null): String {
        val st = _state.value
        val files = st.sealOutputs.map { it.file }
        val sealId = st.sealResult?.sealId ?: "verum-omnis-seal"
        val protectedDoc = files.any { it.name.contains("sealed-protected", ignoreCase = true) }
        if (protectedDoc && (zipPassword == null || zipPassword.length < 8)) {
            return "Enter the document password (8 or more characters) to encrypt the ZIP with AES-256."
        }
        val decision = com.verumomnis.forensic.seal.SealedExportGateway.shareBundle(
            context = context,
            sealId = sealId,
            files = files,
            zipPassword = if (protectedDoc) zipPassword else null
        )
        return when (decision) {
            is com.verumomnis.forensic.seal.SealedExportGateway.ExportDecision.Allowed -> ""
            is com.verumomnis.forensic.seal.SealedExportGateway.ExportDecision.Held -> decision.reason
            is com.verumomnis.forensic.seal.SealedExportGateway.ExportDecision.Blocked -> decision.reason
        }
    }

    fun shareOtsAsText(context: Context): String {
        val proof = _state.value.sealOutputs.map { it.file }.firstOrNull { it.extension.equals("ots", true) && it.isFile }
            ?: return "No .ots receipt is saved for this seal."
        val copy = java.io.File(context.cacheDir, proof.name + ".txt")
        copy.writeBytes(proof.readBytes())
        val decision = com.verumomnis.forensic.seal.SealedExportGateway.share(
            context = context,
            sourceFile = copy,
            chooserTitle = "Share .ots receipt as .ots.txt"
        )
        copy.delete()
        return when (decision) {
            is com.verumomnis.forensic.seal.SealedExportGateway.ExportDecision.Allowed -> ""
            is com.verumomnis.forensic.seal.SealedExportGateway.ExportDecision.Held -> decision.reason
            is com.verumomnis.forensic.seal.SealedExportGateway.ExportDecision.Blocked -> decision.reason
        }
    }

    fun shareRecipientReply(context: Context): String {
        val sealId = _state.value.sealResult?.sealId.orEmpty()
        val text = com.verumomnis.forensic.seal.DriveQrPage.recipientReply(sealId)
        val send = android.content.Intent(android.content.Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(android.content.Intent.EXTRA_TEXT, text)
            putExtra(android.content.Intent.EXTRA_SUBJECT, "Please check this sealed document on the website")
        }
        return runCatching {
            context.startActivity(android.content.Intent.createChooser(send, "Send verification reply").addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
            ""
        }.getOrElse { "No app could share this message." }
    }

    fun shareDriveQrPage(context: Context, link: String): String {
        val parsed = com.verumomnis.forensic.seal.DriveQrPage.parseDriveLink(link)
        if (!parsed.ok) return parsed.error
        val pdf = runCatching {
            com.verumomnis.forensic.seal.DriveQrPage.build(link, _state.value.sealPdfName)
        }.getOrElse { return it.message ?: "The Drive QR page could not be made." }
        val dir = java.io.File(context.cacheDir, "drive-qr").apply { mkdirs() }
        val file = java.io.File(dir, "drive-qr-page.pdf").apply { writeBytes(pdf) }
        val decision = com.verumomnis.forensic.seal.SealedExportGateway.share(
            context = context,
            sourceFile = file,
            chooserTitle = "Share Drive QR page",
            wrapIfUnsealed = true
        )
        return when (decision) {
            is com.verumomnis.forensic.seal.SealedExportGateway.ExportDecision.Allowed -> ""
            is com.verumomnis.forensic.seal.SealedExportGateway.ExportDecision.Held -> decision.reason
            is com.verumomnis.forensic.seal.SealedExportGateway.ExportDecision.Blocked -> decision.reason
        }
    }

    fun passwordAskLink(): String {
        val sealed = _state.value.sealOutputs.map { it.file }.firstOrNull { it.name.contains("sealed-protected", true) && it.isFile }
            ?: return "No password-protected sealed file is saved for this seal."
        val result = _state.value.sealResult ?: return "Seal a document first."
        val sha = com.verumomnis.forensic.seal.SealHasher.sha512Hex(sealed.readBytes())
        return com.verumomnis.forensic.seal.PasswordRequest.askLink(
            result.sealId, java.time.Instant.ofEpochMilli(result.sealedAtMs), sha
        ) ?: "The password request link could not be made for this seal."
    }

    fun createPasswordRequest(context: Context, locked: ByteArray, fileName: String, name: String, company: String, askValue: String?): String {
        return try {
            val record = com.verumomnis.forensic.seal.PasswordRequest.buildRecord(
                name = name,
                company = company,
                ask = com.verumomnis.forensic.seal.PasswordRequest.parseAsk(askValue),
                inside = com.verumomnis.forensic.seal.PasswordRequest.readLocked(locked),
                fileName = fileName,
                sha512 = com.verumomnis.forensic.seal.SealHasher.sha512Hex(locked),
                requestedAt = com.verumomnis.forensic.seal.PasswordRequest.utcSeconds(java.time.Instant.now())
            )
            val text = com.verumomnis.forensic.seal.PasswordRequest.recordText(record)
            val ots = (com.verumomnis.forensic.seal.OpenTimestampsClient.submitDeliveredFile(text.toByteArray(Charsets.UTF_8))
                as? com.verumomnis.forensic.seal.OpenTimestampsClient.OtsResult.Success)?.proof
            val pdf = com.verumomnis.forensic.seal.PasswordRequest.requestPdf(record, ots)
            val dir = java.io.File(context.cacheDir, "password-request").apply { mkdirs() }
            val file = java.io.File(dir, "password-request.pdf").apply { writeBytes(pdf) }
            val decision = com.verumomnis.forensic.seal.SealedExportGateway.share(
                context = context,
                sourceFile = file,
                chooserTitle = "Share password request",
                wrapIfUnsealed = true
            )
            when (decision) {
                is com.verumomnis.forensic.seal.SealedExportGateway.ExportDecision.Allowed -> "Password request ready. It is not a verification result."
                is com.verumomnis.forensic.seal.SealedExportGateway.ExportDecision.Held -> decision.reason
                is com.verumomnis.forensic.seal.SealedExportGateway.ExportDecision.Blocked -> decision.reason
            }
        } catch (e: Exception) {
            e.message ?: "The password request could not be made."
        }
    }

    fun shareWebsiteSealedFile(context: Context) {
        _state.value.websiteSealedFile?.let { SealedPdfExporter(context).share(it) }
    }

    /** Select a PDF for the VO-DSS-1.2 Seal Document screen. */
    fun selectPdfForSealing(bytes: ByteArray, name: String, size: Long) {
        if (_state.value.sealBusy || _state.value.sealForensicRunning || _state.value.sealPdfLoading) return
        if (!PdfBundleBuilder.hasPdfHeader(bytes)) {
            _state.update {
                it.copy(
                    sealError = "$name is not a PDF. Timestamp proofs and other sidecar files cannot be added as document pages.",
                    sealPdfLoading = false
                )
            }
            return
        }
        _state.value.sealBundleSources.forEach { it.temporaryFile.delete() }
        forensicWorkObserver?.let { forensicWorkLiveData?.removeObserver(it) }
        forensicWorkObserver = null
        forensicWorkLiveData = null
        getApplication<Application>().getSharedPreferences(
            ForensicReportWorkScheduler.PREFS, android.content.Context.MODE_PRIVATE
        ).edit().clear().apply()
        _state.update {
            it.copy(
                sealPdfBytes = bytes,
                sealPdfName = name,
                sealPdfSize = size,
                sealPdfLoading = false,
                sealBundleSources = emptyList(),
                sealResult = null,
                sealError = "",
                sealCopyNeedsConfirm = false,
                sealForensicRequested = false,
                sealForensicRunning = false,
                sealForensicError = "",
                sealNotice = "",
                sealSourceAlreadySealed = false,
        laterAnchorStatus = "",
        laterAnchorSubmittedAtUtc = "",
        laterAnchorMessage = "",
        laterAnchorReceiptFile = null,
                sealReportReference = "",
                forensicWorkStage = "",
                forensicWorkDetail = "",
                forensicWorkPercent = 0,
                forensicWorkPage = 0,
                forensicWorkTotalPages = 0,
                sealPipeline = UiState.defaultSealPipeline(),
                websiteSealStatus = "Selected $name (${formatFileSize(size)})"
            )
        }
    }

    /** Prepare several PDFs as one ordered, page-mapped evidence bundle. */
    fun selectPdfsForSealing(inputs: List<PdfBundleInput>) {
        val cacheRoot = getApplication<Application>().cacheDir.canonicalPath + File.separator
        fun deleteStagedInputs() {
            inputs.forEach { input ->
                val path = runCatching { input.file.canonicalPath }.getOrNull()
                if (path?.startsWith(cacheRoot) == true) input.file.delete()
            }
        }
        if (_state.value.sealBusy || _state.value.sealForensicRunning || _state.value.sealPdfLoading) {
            deleteStagedInputs()
            return
        }
        if (inputs.size < 2) {
            deleteStagedInputs()
            _state.update { it.copy(sealError = "Select at least two PDFs to create a bundle.") }
            return
        }
        if (inputs.any { !runCatching { it.file.canonicalPath.startsWith(cacheRoot) }.getOrDefault(false) }) {
            deleteStagedInputs()
            _state.update { it.copy(sealError = "The selected PDFs could not be staged safely. Please select them again.") }
            return
        }
        _state.update { it.copy(sealPdfLoading = true, sealError = "", sealCopyNeedsConfirm = false, sealNotice = "") }
        DocumentSealScope.scope.launch {
            val prepared = runCatching {
                withContext(Dispatchers.IO) {
                    val bundle = PdfBundleBuilder.build(inputs, getApplication<Application>().cacheDir)
                    val sourceSelections = bundle.components.mapIndexed { index, component ->
                        val sourceFile = inputs[index].file
                        val sourceBytes = sourceFile.readBytes()
                        val check = com.verumomnis.forensic.seal.PresealedDocumentCheck.classify(
                            sourceBytes, knownSealedSha512(sourceFile.length())
                        )
                        val existingSealId = check.sealId ?: runCatching {
                            vault.listDocumentLinks().firstOrNull {
                                it.sealedSha512.equals(component.sha512, ignoreCase = true)
                            }?.sealId
                        }.getOrNull()
                        SealBundleSourceSelection(
                            temporaryFile = sourceFile,
                            provenance = BundleDocumentProvenance(
                                fileName = component.fileName,
                                sha512 = component.sha512,
                                pageCount = component.pageCount,
                                firstBundlePage = component.firstBundlePage,
                                lastBundlePage = component.lastBundlePage,
                                sourceAlreadySealed = check.status ==
                                    com.verumomnis.forensic.seal.PresealedDocumentCheck.Status.VERIFIED_ORIGINAL,
                                sealId = existingSealId,
                                sealCheckBasis = check.basis,
                                earlierSealIds = check.earlierSealIds
                            )
                        )
                    }
                    val firstName = inputs.first().fileName.substringBeforeLast('.')
                        .takeIf { it.isNotBlank() } ?: "evidence"
                    Triple(bundle, sourceSelections, "${firstName}_bundle.pdf")
                }
            }
            withContext(Dispatchers.Main) {
                prepared.onSuccess { (bundle, sources, bundleName) ->
                    forensicWorkObserver?.let { forensicWorkLiveData?.removeObserver(it) }
                    forensicWorkObserver = null
                    forensicWorkLiveData = null
                    getApplication<Application>().getSharedPreferences(
                        ForensicReportWorkScheduler.PREFS, android.content.Context.MODE_PRIVATE
                    ).edit().clear().apply()
                    _state.value.sealBundleSources.forEach { it.temporaryFile.delete() }
                    _state.update {
                        it.copy(
                            sealPdfBytes = bundle.bytes,
                            sealPdfName = bundleName,
                            sealPdfSize = bundle.bytes.size.toLong(),
                            sealPdfLoading = false,
                            sealBundleSources = sources,
                            sealResult = null,
                            sealError = "",
                            sealNotice = "Selected ${sources.size} PDFs in order. They will be merged into one new bundle; findings will cite bundle page numbers.",
                            sealForensicRequested = false,
                            sealForensicRunning = false,
                            sealForensicError = "",
                            sealSourceAlreadySealed = false,
        laterAnchorStatus = "",
        laterAnchorSubmittedAtUtc = "",
        laterAnchorMessage = "",
        laterAnchorReceiptFile = null,
                            sealReportReference = "",
                            forensicWorkStage = "",
                            forensicWorkDetail = "",
                            forensicWorkPercent = 0,
                            forensicWorkPage = 0,
                            forensicWorkTotalPages = 0,
                            sealPipeline = UiState.defaultSealPipeline(),
                            websiteSealStatus = "Selected ${sources.size} PDFs as one bundle · ${bundle.pageCount} pages"
                        )
                    }
                }.onFailure { error ->
                    deleteStagedInputs()
                    _state.update {
                        it.copy(
                            sealPdfLoading = false,
                            sealError = error.message ?: "The selected PDFs could not be combined."
                        )
                    }
                }
            }
        }
    }

    fun setSealSelectionError(message: String) {
        _state.update { it.copy(sealPdfLoading = false, sealError = message) }
    }

    fun setSealType(type: String) {
        _state.update { it.copy(sealType = type) }
    }

    fun setSealMode(mode: String) {
        if (_state.value.sealBusy || _state.value.sealForensicRunning || mode !in setOf("seal-only", "forensic")) return
        _state.update { it.copy(sealMode = mode) }
    }

    fun setIdentity(identity: SealIdentityInput) {
        _state.update { it.copy(sealIdentity = identity) }
    }

    fun setIncludeIdentityInQr(enabled: Boolean) {
        _state.update { it.copy(includeIdentityInQr = enabled) }
    }

    fun setPasswordProtect(enabled: Boolean) {
        _state.update { it.copy(passwordProtect = enabled, sealPassword = "", sealPasswordConfirm = "") }
    }

    fun setPassword(password: String, confirm: String) {
        _state.update { it.copy(sealPassword = password, sealPasswordConfirm = confirm) }
    }

    fun setSealOrganisation(org: String) {
        _state.update { it.copy(sealOrganisation = org) }
    }

    fun clearSealDocument() {
        if (_state.value.sealBusy || _state.value.sealForensicRunning || _state.value.sealPdfLoading) return
        val stagedBundleFiles = _state.value.sealBundleSources.map { it.temporaryFile }
        forensicWorkObserver?.let { forensicWorkLiveData?.removeObserver(it) }
        forensicWorkObserver = null
        forensicWorkLiveData = null
        getApplication<Application>().getSharedPreferences(
            ForensicReportWorkScheduler.PREFS, android.content.Context.MODE_PRIVATE
        ).edit().clear().apply()
        _state.update {
            it.copy(
                sealPdfBytes = null,
                sealPdfName = "",
                sealPdfSize = 0L,
                sealPdfLoading = false,
                sealBundleSources = emptyList(),
                sealResult = null,
                sealError = "",
                sealCopyNeedsConfirm = false,
                sealPipeline = UiState.defaultSealPipeline(),
                sealBusy = false,
                sealMode = "seal-only",
                sealForensicRequested = false,
                sealForensicRunning = false,
                sealForensicError = "",
                sealNotice = "",
                sealSourceAlreadySealed = false,
        laterAnchorStatus = "",
        laterAnchorSubmittedAtUtc = "",
        laterAnchorMessage = "",
        laterAnchorReceiptFile = null,
                sealReportReference = "",
                forensicWorkStage = "",
                forensicWorkDetail = "",
                forensicWorkPercent = 0,
                forensicWorkPage = 0,
                forensicWorkTotalPages = 0,
                passwordProtect = false,
                sealPassword = "",
                sealPasswordConfirm = "",
                sealOrganisation = "",
                includeIdentityInQr = false,
                sealOutputs = emptyList()
            )
        }
        stagedBundleFiles.forEach { it.delete() }
    }

    private fun updatePipelineStep(name: String, status: SealPipelineStepStatus, detail: String = "") {
        _state.update { s ->
            s.copy(sealPipeline = s.sealPipeline.map { step ->
                if (step.name == name) step.copy(status = status, detail = detail) else step
            })
        }
    }

    /**
     * Seal the selected PDF using the VO-DSS-1.2 pipeline.
     * Mirrors the web sealer flow and stores the sealed PDF for sharing/download.
     */
    fun sealDocument(now: Instant = Instant.now()) = sealSelectedDocument(now, copyConfirmed = false)

    /**
     * The person has only a copy that names an earlier seal and does not match it, and
     * asked for that copy to be sealed as a new document, with today's date.
     */
    fun sealCopyAsNewDocument(now: Instant = Instant.now()) {
        if (_state.value.sealCopyNeedsConfirm) sealSelectedDocument(now, copyConfirmed = true)
    }

    private fun sealSelectedDocument(now: Instant, copyConfirmed: Boolean) {
        if (_state.value.sealBusy || _state.value.sealForensicRunning) return
        val request = _state.value
        if (request.scanning || request.reportPdfGenerating) {
            _state.update { it.copy(sealError = "Please wait for the current analysis or report PDF to finish.") }
            return
        }
        var bytes = _state.value.sealPdfBytes ?: return
        val name = _state.value.sealPdfName.ifBlank { "sealed_document.pdf" }
        val type = _state.value.sealType
        val identity = _state.value.sealIdentity
        val passwordProtect = _state.value.passwordProtect
        val password = _state.value.sealPassword.takeIf { passwordProtect && it.length >= 8 }
        val org = _state.value.sealOrganisation.takeIf { type == "commercial" && it.isNotBlank() }

        if (passwordProtect && _state.value.sealPassword != _state.value.sealPasswordConfirm) {
            _state.update { it.copy(sealError = "Passwords do not match.", sealBusy = false) }
            return
        }
        if (passwordProtect && _state.value.sealPassword.length < 8) {
            _state.update { it.copy(sealError = "Password must be at least 8 characters.", sealBusy = false) }
            return
        }

        val forensic = request.sealMode == "forensic"
        val isBundle = request.sealBundleSources.size > 1
        if (forensic) clearCase()
        _state.update {
            it.copy(
                sealBusy = true, sealError = "", sealCopyNeedsConfirm = false, sealResult = null, sealOutputs = emptyList(),
                sealForensicRequested = forensic, sealForensicRunning = forensic,
                sealForensicError = "", sealReportReference = "",
                forensicWorkStage = if (forensic) "Queued" else "",
                forensicWorkDetail = if (forensic) "The report will continue while the sealed PDF is being prepared" else "",
                forensicWorkPercent = 0,
                forensicWorkPage = 0,
                forensicWorkTotalPages = 0,
                sealPipeline = UiState.defaultSealPipeline() + if (forensic) listOf(
                    SealPipelineStep("Forensic report", "Forensic report", "Nine-Brain analysis and sealed PDF")
                ) else emptyList()
            )
        }

        var scheduledForensicWorkId: UUID? = null
        DocumentSealScope.scope.launch {
            runCatching {
                // A single verified sealed original is analysed as-is. A selected
                // multi-file bundle is a new composite and is sealed exactly once.
                if (isBundle) {
                    val kept = mutableListOf<String>()
                    val fresh = mutableListOf<SealBundleSourceSelection>()
                    for (selected in request.sealBundleSources) {
                        val sourceBytes = selected.temporaryFile.readBytes()
                        val check = com.verumomnis.forensic.seal.PresealedDocumentCheck.classify(
                            sourceBytes, knownSealedSha512(sourceBytes.size.toLong())
                        )
                        when (check.status) {
                            com.verumomnis.forensic.seal.PresealedDocumentCheck.Status.VERIFIED_ORIGINAL ->
                                kept += selected.provenance.fileName + " is sealed as " + (check.sealId ?: "an earlier seal") + ". It was left exactly as it is and was not sealed again."
                            com.verumomnis.forensic.seal.PresealedDocumentCheck.Status.CONTAINS_EARLIER_SEAL -> {
                                _state.update {
                                    it.copy(
                                        sealBusy = false,
                                        sealForensicRunning = false,
                                        sealError = selected.provenance.fileName + " names an earlier seal and no longer matches it. Nothing was sealed."
                                    )
                                }
                                return@runCatching
                            }
                            else -> fresh += selected
                        }
                    }
                    if (kept.isNotEmpty() && fresh.isEmpty()) {
                        _state.update {
                            it.copy(
                                sealBusy = false,
                                sealForensicRunning = false,
                                sealNotice = kept.joinToString(" ") + " No new document was sealed.",
                                sealError = ""
                            )
                        }
                        return@runCatching
                    }
                    if (kept.isNotEmpty() && fresh.isNotEmpty()) {
                        val freshBytes = if (fresh.size == 1) fresh[0].temporaryFile.readBytes() else {
                            com.verumomnis.forensic.pdf.PdfBundleBuilder.build(
                                fresh.map { com.verumomnis.forensic.pdf.PdfBundleInput(it.provenance.fileName, it.temporaryFile) },
                                getApplication<Application>().cacheDir
                            ).bytes
                        }
                        bytes = freshBytes
                        _state.update {
                            it.copy(
                                sealPdfBytes = freshBytes,
                                sealBundleSources = fresh,
                                sealNotice = kept.joinToString(" ") + " Only the new documents are sealed, as a bundle of their own."
                            )
                        }
                    }
                }
                val sealingBundle = _state.value.sealBundleSources.size > 1
                val sealCheck = if (isBundle && _state.value.sealBundleSources.size <= 1) null else if (!isBundle) 
                    com.verumomnis.forensic.seal.PresealedDocumentCheck.classify(
                        bytes, knownSealedSha512(bytes.size.toLong())
                    ) else null
                if (sealCheck?.status ==
                    com.verumomnis.forensic.seal.PresealedDocumentCheck.Status.VERIFIED_ORIGINAL) {
                    scheduledForensicWorkId = handleVerifiedSealedOriginal(
                        bytes, name, now, forensic, request, requireNotNull(sealCheck)
                    )
                    return@runCatching
                }
                if (sealCheck != null && sealCheck.namesSealItDoesNotMatch && !copyConfirmed) {
                    _state.update {
                        it.copy(
                            sealBusy = false,
                            sealForensicRequested = false,
                            sealForensicRunning = false,
                            forensicWorkStage = "",
                            forensicWorkDetail = "",
                            sealPipeline = UiState.defaultSealPipeline(),
                            sealCopyNeedsConfirm = true,
                            sealError = name + " " + sealCheck.copyNotice + " Nothing was sealed."
                        )
                    }
                    return@runCatching
                }
                val sourceHash = vault.preservePdfSource(bytes)
                val bundleSources = if (sealingBundle) _state.value.sealBundleSources.map { selected ->
                    val componentHash = vault.preservePdfSource(selected.temporaryFile)
                    require(componentHash.equals(selected.provenance.sha512, ignoreCase = true)) {
                        "A selected source PDF changed after it was added to the bundle. The originals were not sealed."
                    }
                    val sourcePath = vault.documentPath(
                        File(vault.evidenceRaw, "pdf_source_$componentHash.pdf")
                    )
                    selected.provenance.copy(sourcePath = sourcePath)
                } else emptyList()
                var link = newDocumentLink(name, sourceHash, now, forensic).copy(
                    bundleSources = bundleSources
                )
                if (sealingBundle) {
                    val earlierIds = bundleSources.flatMap { source ->
                        source.earlierSealIds + listOfNotNull(
                            source.sealId.takeIf { source.sourceAlreadySealed }
                        )
                    }.distinct()
                    link = link.copy(
                        earlierSealIds = earlierIds,
                        sealCheckBasis = "A new PDF bundle was assembled from ${bundleSources.size} source documents. " +
                            "Component-level seals cover only their original source PDFs, not this merged bundle."
                    )
                    _state.update {
                        it.copy(sealNotice = "The ${bundleSources.size} selected PDFs were merged and sealed as one new bundle. " +
                            "Original files are preserved separately; source seal IDs do not cover the bundle.")
                    }
                } else if (sealCheck?.status ==
                    com.verumomnis.forensic.seal.PresealedDocumentCheck.Status.CONTAINS_EARLIER_SEAL) {
                    link = link.copy(
                        earlierSealIds = requireNotNull(sealCheck).earlierSealIds,
                        sealCheckBasis = requireNotNull(sealCheck).basis
                    )
                    val ids = requireNotNull(sealCheck).earlierSealIds
                        .takeIf { it.isNotEmpty() }?.joinToString(", ")
                    _state.update {
                        it.copy(sealNotice = "This PDF contains earlier Verum Omnis seal material" +
                            (ids?.let { list -> " ($list)" } ?: "") +
                            " but is not an unaltered sealed original. It is being sealed as a new document" +
                            (if (forensic) " and the report will reference the earlier seal(s)." else "."))
                    }
                }
                vault.saveDocumentLink(link)
                if (isBundle) request.sealBundleSources.forEach { it.temporaryFile.delete() }
                if (forensic) {
                    val workId = ForensicReportWorkScheduler.enqueue(
                        context = getApplication(),
                        sourceSha512 = sourceHash,
                        sourceName = name,
                        linkId = link.id,
                        selectedVenueCode = request.selectedVenueCode,
                        gps = request.gps
                    )
                    scheduledForensicWorkId = workId
                    getApplication<Application>()
                        .getSharedPreferences(ForensicReportWorkScheduler.PREFS, android.content.Context.MODE_PRIVATE)
                        .edit()
                        .putString(ForensicReportWorkScheduler.PREF_WORK_ID, workId.toString())
                        .putString(ForensicReportWorkScheduler.PREF_LINK_ID, link.id)
                        .putString(ForensicReportWorkScheduler.PREF_SOURCE_NAME, name)
                        .apply()
                    withContext(Dispatchers.Main) { observeForensicReportWork(workId) }
                }
                updatePipelineStep("GPS + Device", SealPipelineStepStatus.PROCESSING)
                val gps = request.gps
                updatePipelineStep("GPS + Device", SealPipelineStepStatus.COMPLETE,
                    gps?.let { "%.4f, %.4f".format(it.latitude, it.longitude) } ?: "not recorded")

                updatePipelineStep("SHA-256", SealPipelineStepStatus.PROCESSING)
                val sha256 = com.verumomnis.forensic.seal.SealHasher.sha256Hex(bytes)
                updatePipelineStep("SHA-256", SealPipelineStepStatus.COMPLETE, sha256.take(16) + "…")

                updatePipelineStep("A4 Watermark", SealPipelineStepStatus.PROCESSING)
                val sealIdentity = SealMetadataCodec.SealIdentity(
                    n = identity.fullName.takeIf { it.isNotBlank() },
                    id = identity.idNumber.takeIf { it.isNotBlank() },
                    a = identity.address.takeIf { it.isNotBlank() },
                    e = identity.email.takeIf { it.isNotBlank() }
                )
                val device = deviceString()
                val includeInQr = request.includeIdentityInQr
                val result = documentSealServices.seal(
                    bytes,
                    DocumentSealer.SealOptions(
                        timestampMs = now.toEpochMilli(),
                        sealType = type,
                        org = org,
                        identity = sealIdentity,
                        gpsLat = gps?.latitude?.toString(),
                        gpsLng = gps?.longitude?.toString(),
                        gpsAccuracyM = gps?.accuracy?.takeIf { it > 0 }?.let { Math.round(it).toInt() },
                        device = device,
                        originalName = name,
                        anchorToBlockchain = false,
                        password = password,
                        assembledBundle = isBundle,
                        includeIdentityAndGpsInQr = includeInQr
                    )
                )
                updatePipelineStep("A4 Watermark", SealPipelineStepStatus.COMPLETE)
                updatePipelineStep(
                    "Clean QR Code",
                    SealPipelineStepStatus.COMPLETE,
                    if (includeInQr) "Identity and GPS included in the public QR"
                    else "Identity and GPS kept on the Private Certificate"
                )
                updatePipelineStep("Seal Footer", SealPipelineStepStatus.COMPLETE, "SHA-512, SHA-256 and seal ID on every page")

                updatePipelineStep("OpenTimestamps", SealPipelineStepStatus.PROCESSING)
                val ots = runCatching { documentSealServices.anchorDelivered(result.sealedPdf) }.getOrElse {
                    OpenTimestampsClient.OtsResult.Failure("Timestamp submission failed.", OtsStatus.FAILED)
                }
                val timestampSubmission = when (ots) {
                    is OpenTimestampsClient.OtsResult.Success ->
                        if (ots.proof.isEmpty()) OtsStatus.FAILED else ots.status
                    is OpenTimestampsClient.OtsResult.Failure -> ots.status
                }
                val timestampVerification = (ots as? OpenTimestampsClient.OtsResult.Success)?.verification
                link = link.copy(
                    timestampSubmission = timestampSubmission,
                    timestampVerification = timestampVerification
                )
                updatePipelineStep(
                    "OpenTimestamps",
                    if (timestampSubmission == OtsStatus.PENDING || timestampSubmission == OtsStatus.CONFIRMED)
                        SealPipelineStepStatus.COMPLETE else SealPipelineStepStatus.ERROR,
                    when (ots) {
                        is OpenTimestampsClient.OtsResult.Success -> when (timestampSubmission) {
                            OtsStatus.PENDING -> "anchored to the Bitcoin blockchain by its .ots receipt"
                            OtsStatus.CONFIRMED -> "delivered-file proof saved · check recorded verification"
                            else -> "no usable timestamp proof"
                        }
                        is OpenTimestampsClient.OtsResult.Failure -> ots.error
                        else -> "offline — not anchored"
                    }
                )

                updatePipelineStep("Finalize", SealPipelineStepStatus.PROCESSING)
                val stored = storeSealOutputs(
                    link = link,
                    sourceName = name,
                    result = result,
                    ots = ots,
                    identity = sealIdentity,
                    gps = gps,
                    device = device,
                    includeInQr = includeInQr,
                    passwordProtected = password != null
                )
                updatePipelineStep("Finalize", SealPipelineStepStatus.COMPLETE, "Certificate bundle saved")

                updatePipelineStep("SHA-512", SealPipelineStepStatus.PROCESSING)
                updatePipelineStep("SHA-512", SealPipelineStepStatus.COMPLETE, result.sha512.take(16) + "…")

                val otsProofBytes = (ots as? OpenTimestampsClient.OtsResult.Success)?.proof?.takeIf { it.isNotEmpty() }
                _state.update {
                    it.copy(
                        sealResult = SealResult(
                            sealedPdf = result.sealedPdf,
                            otsProof = otsProofBytes,
                            sealId = result.sealId,
                            sha256 = result.sha256,
                            sha512 = result.sha512,
                            verifyUrl = result.verifyUrl,
                            priorChain = result.priorChain,
                            pageCount = result.pageCount,
                            sealedAtMs = result.metadata.t,
                            timestampSubmission = timestampSubmission,
                            timestampVerification = timestampVerification
                        ),
                        sealOutputs = stored.outputs,
                        websiteSealedFile = stored.sealedFile,
                        websiteSealStatus = "Sealed $name → ${result.sealId} (${result.pageCount} page(s)). Saved to vault/reports/sealed."
                    )
                }
                postEngine("Website-format seal complete: ${result.sealId} · ${result.verifyUrl}")

                // Seal + Forensic Analysis mode (website parity): after the seal is
                // applied, the same document goes through durable background
                // extraction and report generation. WorkManager retains the job if
                // the screen is closed, the app is swiped away, or the device rotates.
                if (forensic && _state.value.sealForensicRunning) {
                    updatePipelineStep(
                        "Forensic report",
                        SealPipelineStepStatus.PROCESSING,
                        "Saved PDF; page extraction continues in the background"
                    )
                    postEngine("The sealed PDF is saved. Forensic page extraction and report generation will continue in the background.")
                }
                _state.update {
                    it.copy(
                        sealBusy = forensic && it.sealForensicRunning,
                        sealForensicRunning = if (forensic) it.sealForensicRunning else false,
                        reportPdfSourceName = if (forensic) name else it.reportPdfSourceName
                    )
                }
                refreshVaultStats()
            }.onFailure { e ->
                scheduledForensicWorkId?.let { WorkManager.getInstance(getApplication()).cancelWorkById(it) }
                val partial = forensic && _state.value.sealResult != null
                val message = if (partial) "Document sealed, but the forensic report did not complete. ${e.message.orEmpty()}"
                    else "Sealing could not finish. Existing vault files were kept. Please try again."
                _state.update {
                    it.copy(sealBusy = false, sealForensicRunning = false,
                        sealError = if (partial) "" else message,
                        sealForensicError = if (partial) message else "")
                }
                if (forensic) updatePipelineStep("Forensic report", SealPipelineStepStatus.ERROR, message)
                postEngine(message)
                refreshVaultStats()
            }
        }
    }

    /** Verify a pasted SHA-512 hash (format + blockchain status check). */
    fun verifyHash(hash: String) {
        val cleaned = hash.trim().lowercase().replace(Regex("\\s+"), "")
        val result = when {
            cleaned.isEmpty() -> VerifyResult(
                SealVerifier.Verdict.NO_SEAL, null, "Please enter a SHA-512 hash.", expectedHash = cleaned
            )
            !Regex("^[0-9a-f]{128}$").matches(cleaned) -> VerifyResult(
                SealVerifier.Verdict.NO_SEAL, null,
                when {
                    cleaned.length < 128 -> "Hash too short. SHA-512 must be exactly 128 hexadecimal characters (you provided ${cleaned.length})."
                    cleaned.length > 128 -> "Hash too long. SHA-512 must be exactly 128 hexadecimal characters (you provided ${cleaned.length})."
                    else -> "Invalid characters. SHA-512 must contain only hexadecimal characters (0-9, a-f)."
                },
                expectedHash = cleaned
            )
            else -> {
                // 128 hex chars proves format only; an authenticity claim is made
                // solely when the hash matches a real seal record on this device.
                val check = SealVerifier.checkHashAgainstRecords(
                    cleaned,
                    listOf(_state.value.report?.seal, _state.value.scanResult?.seal),
                    runCatching { vault.integrityManifest() }.getOrElse { emptyList() }
                )
                VerifyResult(check.verdict, null, check.message, expectedHash = cleaned)
            }
        }
        _state.update { it.copy(verifyResult = result, verifyHashInput = hash) }
    }

    /** Select a file for verification. */
    fun selectVerifyFile(bytes: ByteArray, name: String) {
        _state.update { it.copy(verifyFileBytes = bytes, verifyFileName = name, verifyResult = null) }
    }

    /** Verify an uploaded file (sealed PDF) against an optional expected hash. */
    fun verifyDocument(expectedHash: String? = null) {
        val bytes = _state.value.verifyFileBytes ?: return
        _state.update { it.copy(verifyBusy = true) }
        viewModelScope.launch(Dispatchers.IO) {
            val verification = SealVerifier.verify(bytes, expectedHash)
            _state.update {
                it.copy(
                    verifyBusy = false,
                    verifyResult = VerifyResult(
                        verdict = verification.verdict,
                        seal = verification.seal,
                        reason = verification.reason,
                        isEncrypted = verification.isEncrypted,
                        expectedHash = verification.expectedHash
                    )
                )
            }
        }
    }

    fun clearVerifyResult() {
        _state.update { it.copy(verifyResult = null, verifyHashInput = "", verifyFileBytes = null, verifyFileName = "") }
    }

    /** Store a Verum seal QR payload scanned by the camera. */
    fun setScanSealQr(payload: com.verumomnis.forensic.seal.QrScanPayload) {
        _state.update { it.copy(scanSealQrPayload = payload, scanSealResult = null, scanSealPdfBytes = null, scanSealPdfName = "") }
    }

    /** Clear the scanned QR payload without resetting the PDF selection. */
    fun clearScanSealQr() {
        _state.update { it.copy(scanSealQrPayload = null, scanSealResult = null) }
    }

    /** Select the sealed PDF that the scanned QR code belongs to. */
    fun selectScanSealPdf(bytes: ByteArray, name: String) {
        _state.update { it.copy(scanSealPdfBytes = bytes, scanSealPdfName = name, scanSealResult = null) }
    }

    /** Run the QR-aware verification against the selected PDF. */
    fun verifyScanSeal() {
        val bytes = _state.value.scanSealPdfBytes ?: return
        val payload = _state.value.scanSealQrPayload
        _state.update { it.copy(scanSealBusy = true) }
        viewModelScope.launch(Dispatchers.IO) {
            val result = SealVerifier.verifyWithQr(bytes, payload)
            _state.update { it.copy(scanSealBusy = false, scanSealResult = result) }
        }
    }

    /** Reset the entire QR seal scanner flow. */
    fun clearScanSeal() {
        _state.update {
            it.copy(
                scanSealQrPayload = null,
                scanSealPdfBytes = null,
                scanSealPdfName = "",
                scanSealResult = null,
                scanSealBusy = false
            )
        }
    }

    private fun formatFileSize(size: Long): String {
        val mb = size / (1024 * 1024)
        return if (mb > 0) "%.2f MB".format(size / (1024.0 * 1024.0)) else "%.0f KB".format(size / 1024.0)
    }

    /**
     * Start the forensic scan from files already picked and previewed on the scan home.
     * Runs the seal pipeline on a background coroutine.
     */
    fun startForensicScan(caseName: String = "Matter", now: Instant = Instant.now()) {
        confirmAndSeal(caseName, now)
    }

    /** Add pending files to the case, clear the preview, and run the seal pipeline. */
    fun confirmAndSeal(caseName: String = "Matter", now: Instant = Instant.now()) {
        val pending = _state.value.pendingFiles
        if (pending.isEmpty()) {
            _state.update {
                it.copy(
                    sealStage = SealStage.ERROR,
                    scanLog = "Scan not started: select and preview at least one evidence file first."
                )
            }
            return
        }
        // Use one authoritative scan. The old fire-and-forget WorkManager job
        // duplicated analysis and persisted only JSON/text, while the UI never
        // observed its result or exposed its report.
        _state.update {
            it.copy(
                sealStage = SealStage.SCANNING,
                pendingFiles = emptyList(),
                reportPdfFile = null,
                reportPdfGenerating = false,
                reportPdfError = "",
                scanLog = "Nine-Brain forensic analysis in progress…"
            )
        }
        viewModelScope.launch(Dispatchers.IO) {
            try {
                pending.forEach { preview ->
                    if (preview.isMedia && preview.mediaEvidence != null) {
                        addMedia(preview.mediaEvidence)
                    } else {
                        val doc = EvidenceDocument(
                            evidenceId = "DOC%03d".format(documents.size + 1),
                            fileName = preview.fileName,
                            type = when {
                                preview.mimeType.contains("pdf") -> "pdf"
                                preview.mimeType.startsWith("text") -> "document"
                                else -> "document"
                            },
                            text = preview.documentText,
                            sha512 = preview.sha512,
                            gps = _state.value.gps,
                            extractionCoverage = preview.extractionCoverage
                        )
                        addDocument(doc)
                    }
                }
                // Do not report the case as complete until the actual report PDF
                // has either been saved or surfaced as a retryable vault item.
                sealCase(now, caseName, awaitReportPdf = true)
            } catch (_: Exception) {
                _state.update {
                    it.copy(
                        scanning = false,
                        sealStage = SealStage.ERROR,
                        scanLog = "Scan incomplete. The app could not finish analysis or save the report. " +
                            "Existing vault files were left in place; try again after checking device storage."
                    )
                }
            }
        }
    }

    /** Retry creating the sealed PDF without changing evidence or existing vault files. */
    fun retryReportPdf() {
        val report = _state.value.report
        if (report == null) {
            _state.update { it.copy(reportPdfError = "No completed report is available to export.") }
            return
        }
        if (_state.value.reportPdfGenerating) return
        val sourceFileName = _state.value.reportPdfSourceName
        val linkIds = _state.value.reportDocumentLinkIds
        _state.update { it.copy(reportPdfGenerating = true, reportPdfError = "", reportPdfFile = null) }
        viewModelScope.launch(Dispatchers.IO) { createReportPdf(report, sourceFileName, linkIds) }
    }

    /** Retry a missing report PDF directly from its saved vault case. */
    fun retryReportPdf(reportReference: String) {
        if (reportReference.isBlank() || _state.value.reportPdfGenerating) return
        _state.update { it.copy(reportPdfGenerating = true, reportPdfError = "", reportPdfFile = null) }
        viewModelScope.launch(Dispatchers.IO) {
            val report = vault.listReports().firstOrNull { it.reference == reportReference }
            if (report == null) {
                _state.update {
                    it.copy(
                        reportPdfGenerating = false,
                        reportPdfError = "The saved forensic report could not be found. No vault files were changed."
                    )
                }
                return@launch
            }
            val links = vault.listDocumentLinks().filter { it.reportReference == reportReference }
            val sourceName = links.firstOrNull()?.sourceName ?: report.title
            createReportPdf(report, sourceName, links.map { it.id })
        }
    }

    private fun createReportPdf(report: ForensicReport, sourceFileName: String? = null, linkIds: List<String> = emptyList()) {
        try {
            val file = vault.retainReportPdf(reportPdfWriter(report, sourceFileName))
            vault.listDocumentLinks().filter { it.id in linkIds }.forEach {
                vault.saveDocumentLink(it.copy(reportPdfPath = vault.documentPath(file)))
            }
            _state.update {
                it.copy(reportPdfFile = file, reportPdfGenerating = false, reportPdfError = "")
            }
            if (_state.value.sealReportReference == report.reference) {
                updatePipelineStep("Forensic report", SealPipelineStepStatus.COMPLETE, "Sealed report PDF ready to save or share")
            }
        } catch (_: Exception) {
            _state.update {
                it.copy(
                    reportPdfFile = null,
                    reportPdfGenerating = false,
                    reportPdfError = "The report is ready, but its sealed PDF could not be created. " +
                        "Check available device storage and retry. Existing vault files were not replaced."
                )
            }
        } finally {
            refreshVaultStats()
        }
    }

    /** Clear only the active case; saved vault files and chat history are kept. */
    fun clearCase() {
        documents.clear()
        audios.clear()
        medias.clear()
        _state.update {
            it.copy(
                files = emptyList(),
                scanResult = null,
                report = null,
                reportPdfFile = null,
                reportPdfGenerating = false,
                reportPdfError = "",
                reportPdfSourceName = "",
                reportDocumentLinkIds = emptyList(),
                pendingFiles = emptyList(),
                sealStage = SealStage.IDLE,
                scanLog = "Awaiting evidence. Select a case file to begin a forensic scan.",
                trustScore = null,
                otsResult = null,
                otsStatus = "Evidence seal not yet anchored to Bitcoin (OpenTimestamps).",
                findingsJsonPath = "",
                guardianBlock = null,
                researchFindings = null,
                selectedVenueCode = null
            )
        }
    }

    fun setSelectedVenue(code: String?) {
        if (code != null && JurisdictionService.venueLabel(code) == null) {
            _state.update { it.copy(sealError = "That legal venue is not supported.") }
            return
        }
        _state.update { it.copy(selectedVenueCode = code, sealError = "") }
    }

    fun addDocument(doc: EvidenceDocument) {
        documents += doc
        val gpsLabel = doc.gps?.let { "%.4f, %.4f".format(it.latitude, it.longitude) } ?: "NOT RECORDED"
        _state.update {
            it.copy(
                files = it.files + FileEntry(
                    name = doc.fileName,
                    type = doc.type,
                    status = if (doc.extractionCoverage?.incomplete == true) "queued · incomplete page coverage" else "queued",
                    sha512 = doc.sha512,
                    gps = gpsLabel
                ),
                scanLog = "${doc.fileName} ingested · SHA-512 ${doc.sha512.take(12)}… · GPS $gpsLabel"
            )
        }
    }

    fun addMedia(media: MediaEvidence) {
        medias += media
        val gps = media.exifGps ?: media.deviceGps
        val label = gps?.let { "%.4f, %.4f".format(it.latitude, it.longitude) } ?: "NOT RECORDED"
        _state.update {
            it.copy(
                files = it.files + FileEntry(media.fileName, media.kind.name.lowercase(), "queued", media.sha512, label),
                scanLog = "${media.fileName} sealed · SHA-512 ${media.sha512.take(12)}… · GPS $label (${if (media.exifGps != null) "EXIF" else "device"})"
            )
        }
    }

    fun ingestText(fileName: String, type: String, content: String) {
        val doc = ForensicService.ingest(
            evidenceId = "DOC%03d".format(documents.size + 1),
            fileName = fileName,
            type = type,
            bytes = content.toByteArray(),
            gps = _state.value.gps
        )
        addDocument(doc)
    }

    fun runScan(now: Instant = Instant.now(), caseName: String = "Matter") {
        activeCaseName = caseName
        if (documents.isEmpty() && audios.isEmpty() && medias.isEmpty()) {
            _state.update { it.copy(scanLog = "No evidence to scan. Upload documents first.") }
            return
        }
        _state.update { it.copy(scanning = true, scanLog = "Nine-Brain forensic analysis in progress…") }
        val result = ForensicService.scan(
            documents, audios, medias, now,
            vault = vault,
            caseName = caseName,
            selectedVenueCode = _state.value.selectedVenueCode,
            constitution = com.verumomnis.forensic.core.AndroidConstitutionV8.load(getApplication()),
            aiRun = com.verumomnis.forensic.work.ReportAiRun(
                progress = { com.verumomnis.forensic.llm.Gemma3RuntimeProvider.runtime.progress() },
                readsOnly = com.verumomnis.forensic.llm.Gemma3RuntimeProvider.runtime.fillsForms
            )
        )
        val findingsJsonName = FindingsJsonEmitter.findingsFileName(caseName, now)
        val findingsJsonPath = java.io.File(vault.findings, findingsJsonName).absolutePath
        val guardian = result.findings.guardian
        if (guardian?.hardStopRequired == true) {
            blockForGuardian(guardian, now)
        }
        _state.update { s ->
            s.copy(
                scanning = false,
                scanResult = result,
                findingsJsonPath = findingsJsonPath,
                g3Candidates = result.g3Registry?.allRecords() ?: emptyList(),
                jurisdiction = result.findings.jurisdiction,
                files = s.files.map { file ->
                    file.copy(status = if (result.findings.extractionCoverage.any {
                        it.fileName == file.name && it.coverage.incomplete
                    }) "scanned · incomplete page coverage" else "scanned")
                },
                scanLog = buildString {
                    append("Scan complete · ${result.findings.documentsAnalyzed} documents · ")
                    append("${result.findings.contradictions.size} contradictions · ")
                    append("${result.findings.timeline.size} timeline events · ")
                    append("seal ${result.seal.shortcode}")
                    if (result.findings.extractionCoverage.any { it.coverage.incomplete }) {
                        append(" · WARNING: incomplete page coverage; see report")
                    }
                    if (guardian?.hardStopRequired == true) append(" · GUARDIAN HARD STOP")
                },
                chat = s.chat + ChatMessage(
                    author = VERUM_OMNIS,
                    text = "Analyzed ${result.findings.documentsAnalyzed} documents. " +
                        "Detected ${result.findings.contradictions.size} contradiction(s) and " +
                        "${result.findings.legalMappings.count { it.contains(" — Official source: ") }} official-source legal mapping(s); unverified source citations are listed separately for review. " +
                        "Evidence sealed: ${result.seal.sealFooter()} " +
                        result.findings.extractionCoverage.joinToString(" ") { "${it.fileName}: ${it.coverage.summary()}" },
                    fromUser = false
                )
            )
        }
    }

    fun saveConstitutionalReview(candidate: Candidate, review: ReviewResult) {
        val manifest = _state.value.scanResult?.constitutionalAiResult?.manifest ?: run {
            _state.update { it.copy(scanLog = "Run the AI extraction before saving a review.") }
            return
        }
        try {
            val file = ConstitutionalReviewStore.save(
                vault = vault,
                candidate = candidate,
                sourceDocumentSha512 = manifest.sourceDocumentSha512,
                pageTextSha512 = manifest.pageTextSha512,
                review = review,
                recordedAt = review.reviewedAt
            )
            _state.update {
                it.copy(scanLog = "Source-bound human review saved as ${file.name}. Apply saved reviews to rerun the checks.")
            }
        } catch (error: Exception) {
            _state.update {
                it.copy(scanLog = "Review was not saved: ${error.message ?: error.javaClass.simpleName}")
            }
        }
    }

    fun applyConstitutionalReviews() {
        if (documents.isEmpty() && audios.isEmpty() && medias.isEmpty()) {
            _state.update {
                it.copy(scanLog = "Reopen the original evidence before applying reviews to a restored report.")
            }
            return
        }
        _state.update {
            it.copy(
                report = null,
                reportPdfFile = null,
                reportPdfError = "",
                scanLog = "Applying persisted human reviews and rerunning constitutional AI checks…"
            )
        }
        viewModelScope.launch(Dispatchers.IO) { runScan(Instant.now(), activeCaseName) }
    }

    fun generateReport(
        caseName: String = "Matter",
        now: Instant = Instant.now(),
        judicialFindings: List<Contradiction> = emptyList()
    ) {
        // On-device Gemma 3 narration is slow — never run it on the caller
        // (UI) thread. Without a runtime the pipeline is fast and stays
        // synchronous, which callers like sealCase and unit tests rely on.
        if (com.verumomnis.forensic.llm.Gemma3RuntimeProvider.runtime.isAvailable()) {
            viewModelScope.launch(Dispatchers.IO) { generateReportSync(caseName, now, judicialFindings) }
        } else {
            generateReportSync(caseName, now, judicialFindings)
        }
    }

    private fun generateReportSync(
        caseName: String = "Matter",
        now: Instant = Instant.now(),
        judicialFindings: List<Contradiction> = emptyList(),
        awaitReportPdf: Boolean = false,
        documentLinkId: String? = null
    ) {
        val findings = _state.value.scanResult?.findings ?: run {
            runScan(now, caseName)
            _state.value.scanResult?.findings
        } ?: return
        val device = identityService.deviceIdentity()

        // Writer choice lives in NarrativeWriterSelector so it stays unit-testable
        // without a device (PR #27). The G3 runtime seam this branch adds is folded
        // in there too, rather than being re-inlined here.
        val research = _state.value.researchFindings
        val narrativeWriter = com.verumomnis.forensic.engine.NarrativeWriterSelector.select(
            // As in ForensicReportWorker: the engine tells the story, never the small model's own prose.
            reportWriterModel = null,
            hasResearch = research != null,
            gemma3RuntimeAvailable = com.verumomnis.forensic.llm.Gemma3RuntimeProvider.runtime.let { it.isAvailable() && !it.fillsForms }
        )

        val report = ReportGenerator.generate(
            findings = findings,
            caseName = caseName,
            now = now,
            deviceId = device?.deviceId ?: "",
            publicKeyFingerprint = device?.publicKeyFingerprint ?: "",
            findingsJsonPath = _state.value.findingsJsonPath,
            narrativeWriter = narrativeWriter,
            judicialFindings = judicialFindings,
            constitutionalAi = _state.value.scanResult?.constitutionalAiResult,
            constitutionalAiStatus = _state.value.scanResult?.constitutionalAiStatus ?: "NOT_RUN"
        )

        // If research exists, append the human-readable research summary to the
        // narrative appendix (never the raw model prompt — the appendix renders
        // in the report UI and exported PDF).
        val reportWithResearch = if (research != null) {
            val researchSummary = DeepResearchEngine.buildChatSummary(research)
            report.copy(
                gemmaNarrative = (report.gemmaNarrative + "\n\nEXTERNAL RESEARCH SUMMARY (advisory only):\n" + researchSummary).trim()
            )
        } else report

        val signedReport = reportWithResearch.copy(seal = signAndUpdateSeal(reportWithResearch.seal))
        vault.storeReport(signedReport)
        vault.storeSeal(
            "seal_${signedReport.seal.shortcode}.json",
            Json.encodeToString(signedReport.seal)
        )
        val links = if (documentLinkId != null) {
            listOf(vault.listDocumentLinks().single { it.id == documentLinkId })
        } else {
            documents.filter { it.type.equals("pdf", ignoreCase = true) }.map {
                newDocumentLink(it.fileName, it.sha512, now, true)
            }
        }
        links.forEach { vault.saveDocumentLink(it.copy(reportReference = signedReport.reference)) }
        val linkIds = links.map { it.id }
        _state.update {
            it.copy(
                report = signedReport,
                reportDocumentLinkIds = linkIds,
                chat = it.chat + ChatMessage(
                    author = VERUM_OMNIS,
                    text = "Generated sealed report ${signedReport.reference} with ${signedReport.contradictions.size} " +
                        "anchored contradiction(s)." + (if (research != null) " External research from ${research.sourceUrls.size} sources included." else "") +
                        " Seal: ${signedReport.seal.extendedFooter()}",
                    fromUser = false
                )
            )
        }
        _state.update { it.copy(reportPdfGenerating = true, reportPdfError = "", reportPdfFile = null) }
        val sourceFileName = _state.value.reportPdfSourceName
        if (awaitReportPdf) createReportPdf(signedReport, sourceFileName, linkIds)
        else viewModelScope.launch(Dispatchers.IO) { createReportPdf(signedReport, sourceFileName, linkIds) }
        computeTrustScore()
        anchorSealToBitcoin(auto = true)
    }

    /**
     * Pairs any OJRS judicial research against the sealed evidence before generating the
     * report, so [Report.judicialFindings]/the judicial cross-reference section is actually
     * populated. Falls back to a plain [generateReport] when there's no research yet.
     */
    fun generateReportWithResearch(caseName: String = "Matter", now: Instant = Instant.now()) {
        val findings = _state.value.scanResult?.findings
        val research = _state.value.researchFindings
        if (findings == null || research == null) {
            generateReport(caseName, now)
            return
        }
        viewModelScope.launch(Dispatchers.IO) {
            val judicialFindings = JudicialPairingService.pair(findings, research)
            generateReport(caseName = caseName, now = now, judicialFindings = judicialFindings)
        }
    }

    /** Previously generated reports (excluding the currently displayed one), most recent first. */
    fun pastReports(): List<ForensicReport> =
        vault.listReports().filter { it.reference != _state.value.report?.reference }

    fun draftAndSendEmail(
        recipient: String,
        subject: String,
        points: List<String> = emptyList(),
        now: Instant = Instant.now()
    ) {
        // Never default to a hard-coded internal address — the user chooses the recipient.
        if (recipient.isBlank() || recipient.equals(LEGACY_DEFAULT_RECIPIENT, ignoreCase = true)) {
            _state.update { it.copy(emailStatus = "Enter a recipient email address first — Verum Omnis never picks one for you.") }
            return
        }
        val draft = EmailModule.draft(recipient, subject, points, _state.value.report?.reference)
        val sealed = EmailModule.sealAndSend(draft, harassmentMonitor, now)
        val verdict = sealed.assessment.verdict
        val status = when (verdict) {
            HarassmentVerdict.ALLOW -> {
                openEmailDraft(sealed)
                "Draft ready — choose your mail app. Sealed PDF ${sealed.sealedPdfFile} attached for $recipient."
            }
            HarassmentVerdict.WARN -> {
                openEmailDraft(sealed)
                "Draft ready with WARNING (${sealed.assessment.reasons.joinToString("; ")}) — choose your mail app."
            }
            HarassmentVerdict.BLOCK -> "BLOCKED (not shared): ${sealed.assessment.reasons.joinToString("; ")}. Sealed for audit."
        }
        _state.update { it.copy(emails = it.emails + sealed, emailStatus = status) }
    }

    /**
     * Render the sealed email PDF into the vault and hand it to the user's own
     * mail app via ACTION_SEND with a FileProvider attachment. The app never
     * sends mail itself, so no "sent" claim is ever made.
     */
    private fun openEmailDraft(sealed: com.verumomnis.forensic.model.SealedEmail) {
        runCatching {
            val context = getApplication<Application>()
            val file = SealedPdfExporter(context).exportEmail(sealed)
            val staged = com.verumomnis.forensic.seal.SealedExportGateway.prepareForExport(
                context = context,
                sourceFile = file,
                wrapIfUnsealed = true
            )
            if (staged !is com.verumomnis.forensic.seal.SealedExportGateway.ExportDecision.Allowed) {
                _state.update { it.copy(emailStatus = "Draft sealed but export was blocked by the seal gate.") }
                return
            }
            val intent = Intent(Intent.ACTION_SEND).apply {
                type = "application/pdf"
                putExtra(Intent.EXTRA_EMAIL, arrayOf(sealed.draft.recipient))
                putExtra(Intent.EXTRA_SUBJECT, sealed.draft.subject)
                putExtra(Intent.EXTRA_TEXT, "Please find the Verum Omnis sealed correspondence PDF attached.")
                putExtra(Intent.EXTRA_STREAM, staged.uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            context.startActivity(
                Intent.createChooser(intent, "Draft ready — choose your mail app")
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        }.onFailure { e ->
            _state.update { it.copy(emailStatus = "Draft sealed but could not open a mail app: ${e.message}") }
        }
    }

    fun verifyCurrentSeal(): VerificationResult? {
        val result = _state.value.scanResult ?: return null
        // The seal is computed over the corpus fingerprint; re-supply the same bytes.
        val corpus = (documents.map { it.sha512 } + audios.map { it.sha512 } + medias.map { it.sha512 }).joinToString("|")
        return ForensicService.verify(corpus.toByteArray(), result.seal)
    }

    /**
     * Anchor the current report/evidence seal to Bitcoin via OpenTimestamps.
     * When [auto] is true the call is silent on missing seals (e.g. invoked from
     * generateReport before any evidence is present).
     */
    fun anchorSealToBitcoin(auto: Boolean = false) {
        val seal = _state.value.report?.seal ?: _state.value.scanResult?.seal
        if (seal == null) {
            if (!auto) _state.update { it.copy(otsStatus = "Run a scan (or generate a report) before anchoring.") }
            return
        }
        if (_state.value.anchoring) return
        _state.update { it.copy(anchoring = true, otsStatus = "Submitting SHA-256 digest to OpenTimestamps calendars…") }
        viewModelScope.launch(Dispatchers.IO) {
            val res = runCatching { blockchainService.anchor(seal.sha512) }.getOrElse {
                OtsAnchorResult(
                    status = OtsStatus.FAILED, sha512 = seal.sha512, sha256Digest = "",
                    calendarUrls = emptyList(), submittedAt = java.time.Instant.now().toString(),
                    message = it.message ?: "Anchoring failed"
                )
            }
            res.otsProofBase64?.let { vault.storeOtsProof(seal.shortcode, it) }
            updateSealAfterAnchor(res)
            val status = when (res.status) {
                OtsStatus.PENDING -> "ANCHORED by its .ots receipt · digest ${res.sha256Digest.take(12)}… accepted by ${res.calendarUrls.size} calendar(s). Proof: ${res.otsProofFile}"
                OtsStatus.OFFLINE -> "OFFLINE · ${res.message}"
                OtsStatus.CONFIRMED -> "CONFIRMED on Bitcoin."
                OtsStatus.FAILED -> "FAILED · ${res.message}"
            }
            // An offline timestamp calendar does not undo the completed local
            // scan/report. Keep the anchor outcome in otsStatus, not scan status.
            val stage = if (_state.value.report != null) SealStage.DONE else SealStage.ERROR
            _state.update { it.copy(anchoring = false, otsResult = res, otsStatus = status, sealStage = stage) }
            computeTrustScore()
        }
    }

    private fun updateSealAfterAnchor(res: OtsAnchorResult) {
        _state.value.report?.let { report ->
            if (report.seal.sha512 == res.sha512) {
                // Pending: no block height/tx/confirmations until the Bitcoin
                // attestation confirms; status + calendarUrls carry the truth.
                val updated = report.seal.copy(
                    status = res.status.name,
                    otsProofFile = res.otsProofFile,
                    calendarUrls = res.calendarUrls,
                    blockchain = com.verumomnis.forensic.model.BlockchainAnchor(network = "bitcoin")
                )
                _state.update { it.copy(report = report.copy(seal = updated)) }
            }
        }
        _state.value.scanResult?.let { scan ->
            if (scan.seal.sha512 == res.sha512) {
                val updated = scan.seal.copy(
                    status = res.status.name,
                    otsProofFile = res.otsProofFile
                )
                _state.update { it.copy(scanResult = scan.copy(seal = updated)) }
            }
        }
    }

    fun sendChat(text: String) {
        if (text.isBlank()) return
        val promptAssessment = GuardianBrain.validatePrompt(text)
        if (promptAssessment.hardStopRequired) {
            blockForGuardian(promptAssessment)
            return
        }
        _state.update { it.copy(chat = it.chat + ChatMessage("You", text, fromUser = true)) }
        if (_state.value.proposedEmailReply != null && isReplyRevisionRequest(text)) {
            reviseProposedEmailReply(text)
            return
        }
        val reply = respond(text)
        _state.update { it.copy(chat = it.chat + ChatMessage(VERUM_OMNIS, reply, fromUser = false)) }
    }

    /**
     * Deterministic, evidence-grounded reply. Ordinal confidence only; every claim
     * points back to sealed evidence (spec 8.1 / 8.4). This stands in for the
     * on-device communicator LLM.
     *
     * Now includes research keywords: 'research', 'precedent', 'case law', 'search',
     * 'company', 'statute' trigger responses about available deep research.
     */
    private fun respond(query: String): String {
        // Spec §3.7: the chat is standalone. With an empty vault there are no
        // findings to ground on, but the user can still talk to Verum Omnis —
        // it just must not pretend to have read evidence it does not have.
        val findings = _state.value.scanResult?.findings
            ?: return respondWithoutEvidence(query)
        val research = _state.value.researchFindings
        val q = query.lowercase()

        return when {
            // External legal authority citation-check queries
            "check citation" in q || "verify citation" in q || "citation check" in q -> {
                "Running external legal authority verification (only citation strings leave this device; the sealed record is unchanged)…"
            }
            "citation" in q && _state.value.citationCheckReport != null -> {
                com.verumomnis.forensic.ojrs.CitationCheckService().formatChatSummary(_state.value.citationCheckReport!!)
            }
            // Research-related queries
            "research" in q || "precedent" in q || "case law" in q || "search cases" in q -> {
                if (research == null) {
                    "No research has been conducted yet. Say 'deep research' to search judicial databases (SAFLII, CourtListener, BAILII, etc.) " +
                        "and the web for relevant court cases, statutes, and company information."
                } else {
                    buildString {
                        append("Research results (${research.researchConfidence.name} confidence):\n")
                        append("${research.judicialCases.size} judicial case(s), ${research.webResults.size} web source(s), " +
                            "${research.applicableStatutes.size} statute(s).\n")
                        research.judicialCases.take(3).forEach {
                            append("  · [${it.database.name}] ${it.citation} — ${it.court}\n")
                        }
                        append("Say 'full research' for complete details or 'generate report with research' to include in the report.")
                    }
                }
            }
            "full research" in q -> {
                research?.let { DeepResearchEngine.buildChatSummary(it) }
                    ?: "No research available. Run 'deep research' first."
            }
            "generate report with research" in q -> {
                if (research != null) {
                    generateReportWithResearch()
                    "Report generated with external research incorporated. Check the Reports tab."
                } else {
                    "No research findings to include. Run 'deep research' first, then try again."
                }
            }
            "company" in q || "corporate" in q -> {
                if (research == null) {
                    "Say 'deep research' to search for company records, corporate filings, and related cases."
                } else {
                    val companyResults = research.webResults.filter { it.category.name.contains("COMPANY") }
                    if (companyResults.isEmpty()) "No company-specific findings in research. Try 'deep research' for updated results."
                    else companyResults.take(3).joinToString("\n") { "  · ${it.title} (${it.domain})" }
                }
            }
            "statute" in q || "act" in q || "regulation" in q -> {
                if (research?.applicableStatutes.isNullOrEmpty()) {
                    "No statutes identified yet. Say 'deep research' to search applicable laws for jurisdiction ${findings.jurisdiction}."
                } else {
                    research!!.applicableStatutes.take(5).joinToString("\n") {
                        "  · ${it.citation} (${it.jurisdiction})"
                    }
                }
            }

            // Original queries
            "contradict" in q -> if (findings.contradictions.isEmpty()) {
                "No material contradictions detected in extracted text only. This is not a clean-content assurance. " +
                    findings.extractionCoverage.joinToString(" ") { "${it.fileName}: ${it.coverage.summary()}" }
            } else findings.contradictions.joinToString("\n") { c ->
                "${c.contradictionId} ${c.claimA.text} ↔ ${c.claimB.text} " +
                    "(${chatSourceRef(c.claimA.source, c.claimA.page)} / ${chatSourceRef(c.claimB.source, c.claimB.page)})." +
                    c.applicableLaw.filter { it.isNotBlank() }.takeIf { it.isNotEmpty() }
                        ?.let { " Law: ${it.joinToString(", ")}." }.orEmpty()
            }
            "timeline" in q || "chronolog" in q -> if (findings.timeline.isEmpty()) {
                "INSUFFICIENT: no dated events extracted."
            } else findings.timeline.joinToString("\n") { "${it.dateTime}: ${it.description}" }
            "law" in q || "legal" in q || "framework" in q ->
                "Legal references for review (including any unverified source citations): " + findings.legalMappings.joinToString("; ")
            "tax" in q || "financ" in q ->
                findings.financial?.companyTax?.let {
                    "Company tax (${it.jurisdiction}): taxable R%,.2f at %.0f%% = R%,.2f. Confidence: HIGH."
                        .format(it.taxableIncome, it.rate * 100, it.taxLiability)
                } ?: "INSUFFICIENT: no financial figures present in the evidence."
            "seal" in q || "verify" in q ->
                _state.value.scanResult?.seal?.let {
                    "Seal ${it.sealId}, status ${it.status}. Footer: ${it.sealFooter()}"
                } ?: "No seal available."
            "deep research" in q -> {
                deepResearch()
                "Deep research initiated…"
            }
            else -> {
                val communicator = communicatorModel
                if (communicator != null) {
                    askCommunicatorModel(communicator, query, findings)
                    "Thinking…"
                } else {
                    "Evidence set: ${findings.documentsAnalyzed} docs, jurisdiction ${findings.jurisdiction}. " +
                        "Ask about contradictions, timeline, legal framework, tax, the seal, or say 'deep research' for external case research."
                }
            }
        }
    }

    /** What is really in the vault, said when no finished report is open in the chat. */
    private fun vaultStanding(): String {
        if (_state.value.sealForensicRunning) {
            return "A forensic report is being made now. I can answer from it when it is finished."
        }
        val saved = runCatching { vault.listDocumentLinks().size }.getOrNull()
        return when (saved) {
            null -> "I could not read the list of documents in your vault just now."
            0 -> "Your vault is empty. Seal a document when you're ready and I'll analyse it."
            1 -> "Your vault holds 1 document. Scan it, or open its report, and I will answer from it."
            else -> "Your vault holds $saved documents. Scan one, or open its report, and I will answer from it."
        }
    }

    /**
     * Reply when no finished report is open in the chat (spec §3.7 — the chat
     * works standalone).
     *
     * Evidence-specific questions get an honest "nothing is sealed yet" rather
     * than a fabricated answer, which keeps the Prime Directive intact. Everything
     * else — research, the Constitution, how sealing works, general legal
     * questions — is answered normally, routed to the communicator model when one
     * is loaded.
     */
    private fun respondWithoutEvidence(query: String): String {
        val q = query.lowercase()
        val research = _state.value.researchFindings
        return when {
            "deep research" in q -> {
                deepResearch()
                "Deep research initiated…"
            }
            "research" in q || "precedent" in q || "case law" in q -> {
                research?.let { DeepResearchEngine.buildChatSummary(it) }
                    ?: "No research has been conducted yet. Say 'deep research' to search judicial " +
                    "databases (SAFLII, CourtListener, BAILII) and the web. This works without any " +
                    "sealed evidence — findings are external and clearly marked as such."
            }
            // Questions that can only be answered from sealed evidence.
            "contradict" in q || "timeline" in q || "chronolog" in q ||
                "tax" in q || "financ" in q || "seal" in q || "verify" in q ->
                vaultStanding() + " I answer from a finished report, with anchored citations. In the meantime you can ask me about the Constitution, how sealing " +
                    "and verification work, or say 'deep research' for external case research."
            // Prime Directive 16 (v6.1) reverses the old wording here. This line
            // used to promise "indicators, never determinations" — the hedging the
            // Directive now forbids. A verified finding is stated as measured fact;
            // the verdict on a person is what stays with the court.
            "constitution" in q -> "Constitution v${Constitution.VERSION} governs everything I do — " +
                "it is readable in full inside the app. I state verified findings as fact and never " +
                "soften them; what I do not do is pronounce guilt or liability on a person — that is " +
                "the court's. I never overwrite sealed evidence."
            else -> {
                val communicator = communicatorModel
                if (communicator != null) {
                    askCommunicatorModel(communicator, query, findings = null)
                    "Thinking…"
                } else {
                    vaultStanding() + " You can still talk to me. Ask about the Constitution, how sealing and verification " +
                        "work, or say 'deep research' for external case research." +
                        if (_state.value.phoneAiEnabled || _state.value.models.isEmpty()) "" else " For a free conversation, turn on the AI on this phone in Settings (about 1.3 GB)."
                }
            }
        }
    }

    /** Seed the AllFuels sample case. Public so tests and demo builds can opt in explicitly. */
    fun seedSampleCase() {
        setGps(GpsRecord(latitude = -30.7667, longitude = 30.4000, accuracy = 5.2, timestamp = "2026-07-06T14:32:00Z"))
        ingestText(
            fileName = "cct_affidavit.txt",
            type = "affidavit",
            content = "From: AllFuels\n" +
                "Sworn before the Constitutional Court (CCT237/20, para 27): operators have no compensable goodwill.\n" +
                "The MOU was not countersigned by AllFuels.\n" +
                "The affidavit has no jurat and no oath.\n" +
                "We comply with PPA requirements in all franchise matters.\n" +
                "Gary was grateful and agreed to exit gracefully.\n" +
                "The petroleum export deal fell through."
        )
        ingestText(
            fileName = "contemporaneous_record.txt",
            type = "email",
            content = "From: AllFuels\n" +
                "Date: 14 January 2026\n" +
                "AllFuels demanded R3.8M extension fee and drafted a clause forcing Gary to forfeit goodwill.\n" +
                "AllFuels collected rent under the binding MOU terms for 7 years.\n" +
                "The lease was presented as binding to Gary.\n" +
                "There was no Section 12B referral to Gary Highcock.\n" +
                "Gary was non-committal and negotiated for more time; three executives removed his only witness.\n" +
                "Kevin's Export proceeded with the deal.\n" +
                "The MOU was countersigned by AllFuels.\n" +
                "The goodwill has value."
        )
        addAudioNote()
        addPhotoNote()
    }

    private fun addPhotoNote() {
        // A seeded photographic exhibit anchored to GPS + capture time (EXIF).
        val media = ForensicService.ingestMedia(
            id = "MED001",
            fileName = "site_photo_allfuels.jpg",
            kind = com.verumomnis.forensic.model.MediaKind.IMAGE,
            bytes = "seed-photographic-evidence".toByteArray(),
            mimeType = "image/jpeg",
            capturedAt = "2026-07-06T14:32:10Z",
            deviceGps = _state.value.gps,
            exifGps = GpsRecord(-30.7669, 30.3998, accuracy = 4.0, timestamp = "2026-01-14T09:15:00Z"),
            exifTimestamp = "2026:01:14 09:15:00",
            width = 4032,
            height = 3024
        )
        addMedia(media)
    }

    private fun addAudioNote() {
        val transcript = """
            [00:12] Speaker A: I'm mentally broken. I can't take this anymore.
            [00:18] Speaker B: Calm down. It's just business.
            [00:22] Speaker A: You took everything. The site, the goodwill... my wife left.
            [00:28] Speaker B: The goodwill has no value. You know that.
            [00:33] Speaker A: You made me sign the forfeiture clause. I paid R3.8 million for the goodwill.
            [00:39] Speaker B: That was for the extension. Different thing entirely.
        """.trimIndent()
        val audio = ForensicService.ingestAudio(
            id = "AUD001",
            fileName = "voice_note_allfuels.m4a",
            bytes = transcript.toByteArray(),
            gps = _state.value.gps,
            transcript = transcript,
            creationDateMillis = 1_700_000_000_000,
            modificationDateMillis = 1_700_000_500_000, // modified after creation -> tamper signal
            sampleRates = listOf(44_100, 48_000),        // splice signal
            silenceGapsSec = listOf(0.2, 1.4)            // edit-point signal
        )
        audios += audio
        _state.update {
            it.copy(files = it.files + FileEntry(audio.fileName, "audio", "queued", audio.sha512, it.gps?.let { g -> "%.4f, %.4f".format(g.latitude, g.longitude) } ?: ""))
        }
    }

    // ── Chat "+" menu, incoming email/file advisor, sealed replies & chat archives ──

    @Volatile
    private var lastArchivedChatSignature: String = ""

    private fun buildVaultHistoryRecords(): List<com.verumomnis.forensic.chat.VaultHistoryRecord> {
        val out = mutableListOf<com.verumomnis.forensic.chat.VaultHistoryRecord>()
        val activeSeal = _state.value.scanResult?.seal?.sealId ?: ""
        documents.forEach { doc ->
            out += com.verumomnis.forensic.chat.VaultHistoryRecord(
                documentName = doc.fileName,
                sealId = activeSeal,
                sha512 = doc.sha512,
                text = doc.text
            )
        }
        runCatching { vault.listReports() }.getOrDefault(emptyList()).forEach { report ->
            val summaryText = buildString {
                appendLine(report.title)
                appendLine(report.executiveSummary)
                report.contradictions.forEach { c ->
                    appendLine(c.claimA.source + " p." + c.claimA.page + ": " + c.claimA.text)
                    appendLine(c.claimB.source + " p." + c.claimB.page + ": " + c.claimB.text)
                }
                report.timeline.forEach { t -> appendLine(t.dateTime + ": " + t.description) }
            }
            out += com.verumomnis.forensic.chat.VaultHistoryRecord(
                documentName = report.title.ifBlank { report.reference },
                sealId = report.seal.sealId,
                sha512 = report.seal.sha512,
                text = summaryText,
                knownPersons = report.extractedPersons.map { it.name }
            )
        }
        return out
    }

    private fun activeOnDeviceCompleter(): com.verumomnis.forensic.research.OnDeviceTextCompleter? {
        val activeModel = communicatorModel ?: reportWriterModel ?: return null
        return com.verumomnis.forensic.research.OnDeviceTextCompleter { prompt, maxTokens ->
            activeModel.complete(prompt, maxTokens)
        }
    }

    /**
     * Ingest any uploaded or shared file/email URI into Ask Verum Omnis.
     * Parses email headers (.eml, .msg, .pdf, .txt) or document text, reviews it against the
     * user's vault history, and presents proactive one-tap next steps. Nothing runs automatically.
     */
    fun ingestIncomingUri(context: Context, uri: Uri, sourceLabel: String = "Uploaded file") {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val resolver = context.contentResolver
                var fileName = uri.lastPathSegment?.substringAfterLast('/') ?: "incoming_file"
                resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                    if (c.moveToFirst()) {
                        val idx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                        if (idx >= 0) c.getString(idx)?.takeIf { it.isNotBlank() }?.let { fileName = it }
                    }
                }
                val mimeType = resolver.getType(uri).orEmpty().ifBlank {
                    when {
                        fileName.endsWith(".eml", true) -> "message/rfc822"
                        fileName.endsWith(".msg", true) -> "application/vnd.ms-outlook"
                        fileName.endsWith(".pdf", true) -> "application/pdf"
                        fileName.endsWith(".txt", true) -> "text/plain"
                        else -> "application/octet-stream"
                    }
                }
                val bytes = resolver.openInputStream(uri)?.use { it.readBytes() }
                    ?: throw IllegalStateException("Could not read selected file.")

                var extractedText: String? = null
                var pageCount = 1
                if (mimeType.equals("application/pdf", true) || fileName.endsWith(".pdf", true)) {
                    runCatching {
                        com.tom_roush.pdfbox.android.PDFBoxResourceLoader.init(context.applicationContext)
                        com.tom_roush.pdfbox.pdmodel.PDDocument.load(bytes).use { doc ->
                            pageCount = doc.numberOfPages.coerceAtLeast(1)
                            extractedText = com.tom_roush.pdfbox.text.PDFTextStripper().getText(doc)
                        }
                    }
                }

                val item = com.verumomnis.forensic.chat.EmailParser.parseBytes(
                    fileName = fileName,
                    mimeType = mimeType,
                    rawBytes = bytes,
                    extractedText = extractedText,
                    pageCount = pageCount,
                    sourceLabel = sourceLabel
                )
                presentIncomingReview(item)
            } catch (e: Exception) {
                postAi("Could not read the uploaded file: " + (e.message ?: "unknown error"))
            }
        }
    }

    /** Ingest pasted email text or an Android ACTION_SEND text/plain share from Gmail or another mail app. */
    fun ingestPastedOrSharedEmail(
        text: String,
        subject: String? = null,
        sender: String? = null,
        sourceLabel: String = "Pasted email"
    ) {
        if (text.isBlank()) return
        val assessment = GuardianBrain.validatePrompt(text)
        if (assessment.hardStopRequired) {
            blockForGuardian(assessment)
            return
        }
        viewModelScope.launch(Dispatchers.IO) {
            val item = com.verumomnis.forensic.chat.EmailParser.parseSharedOrPastedText(
                text = text,
                sharedSubject = subject,
                sharedSender = sender,
                sourceLabel = sourceLabel
            )
            presentIncomingReview(item)
        }
    }

    private fun presentIncomingReview(item: com.verumomnis.forensic.chat.ParsedIncomingItem) {
        val review = com.verumomnis.forensic.chat.IncomingEvidenceAdvisor.review(
            item = item,
            vaultHistory = buildVaultHistoryRecords(),
            completer = activeOnDeviceCompleter()
        )
        _state.update {
            it.copy(
                incomingReview = review,
                proposedEmailReply = null,
                sealedEmailReply = null,
                emailReplyStatusNotice = "",
                chat = it.chat + ChatMessage(
                    author = "You",
                    text = (if (item.kind == com.verumomnis.forensic.chat.IncomingItemKind.EMAIL) "Uploaded email: " else "Uploaded file: ") + item.displayTitle,
                    fromUser = true
                ) + ChatMessage(
                    author = VERUM_OMNIS,
                    text = review.proactiveGuidance,
                    fromUser = false
                )
            )
        }
    }

    /** Bring a sealed vault document into chat context so the user can ask questions about it. */
    fun attachVaultDocumentToChat(set: ScanSet) {
        val sealRef = set.sealReference?.takeIf { it.isNotBlank() }?.let { " (seal $it)" } ?: ""
        _state.update {
            it.copy(
                chat = it.chat + ChatMessage(
                    author = "You",
                    text = "Attached vault document: " + set.name + sealRef,
                    fromUser = true
                ) + ChatMessage(
                    author = VERUM_OMNIS,
                    text = "Vault record \"" + set.name + "\"" + sealRef + " is now in focus for this chat. " +
                        "Ask about contradictions, timeline, legal framework, or tap + to run deep research or check citations.",
                    fromUser = false
                )
            )
        }
    }

    /** Execute a single user-tapped next step from the IncomingEvidenceReviewCard. Nothing runs automatically. */
    fun handleIncomingAction(action: com.verumomnis.forensic.chat.SuggestedActionType) {
        val review = _state.value.incomingReview ?: return
        when (action) {
            com.verumomnis.forensic.chat.SuggestedActionType.SEAL_FILE -> sealIncomingReviewedItem(review)
            com.verumomnis.forensic.chat.SuggestedActionType.RUN_FORENSIC_ANALYSIS -> runForensicAnalysisOnIncoming(review)
            com.verumomnis.forensic.chat.SuggestedActionType.DRAFT_SEALED_REPLY -> proposeEmailReplyForIncoming(review)
            com.verumomnis.forensic.chat.SuggestedActionType.CHECK_CITATIONS -> {
                val query = review.item.bodyText.ifBlank { review.item.subject }
                checkCitations(query)
            }
        }
    }

    private fun sealIncomingReviewedItem(review: com.verumomnis.forensic.chat.IncomingEvidenceReview) {
        if (review.sealedStatus is com.verumomnis.forensic.chat.SealedItemStatus.Sealed ||
            review.sealedStatus is com.verumomnis.forensic.chat.SealedItemStatus.Sealing
        ) return

        _state.update {
            it.copy(incomingReview = review.copy(sealedStatus = com.verumomnis.forensic.chat.SealedItemStatus.Sealing, statusNotice = "Sealing into vault…"))
        }
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val sealed = com.verumomnis.forensic.chat.SealedEmailReplyBuilder.sealIncomingItem(
                    context = getApplication(),
                    vault = vault,
                    item = review.item,
                    anchorDelivered = documentSealServices.anchorDelivered
                )
                addDocument(
                    EvidenceDocument(
                        evidenceId = "INC-" + review.item.id,
                        fileName = review.item.fileName,
                        type = if (review.item.kind == com.verumomnis.forensic.chat.IncomingItemKind.EMAIL) "email" else "document",
                        text = buildString {
                            if (review.item.kind == com.verumomnis.forensic.chat.IncomingItemKind.EMAIL) {
                                appendLine(review.item.emailHeaderSummary())
                                appendLine()
                            }
                            append(review.item.bodyText)
                        }.trim(),
                        sha512 = review.item.sha512,
                        originalBytes = review.item.rawBytes,
                        sealId = sealed.sealId
                    )
                )
                _state.update {
                    it.copy(
                        incomingReview = it.incomingReview?.copy(
                            sealedStatus = sealed,
                            statusNotice = sealed.otsMessage
                        )
                    )
                }
                refreshVaultStats()
                postAi("Sealed \"" + review.item.displayTitle + "\" into your vault (" + sealed.sealId + "). " + sealed.otsMessage)
            } catch (e: Exception) {
                _state.update {
                    it.copy(
                        incomingReview = it.incomingReview?.copy(
                            sealedStatus = com.verumomnis.forensic.chat.SealedItemStatus.Unsealed,
                            statusNotice = "Sealing failed: " + (e.message ?: "unknown error")
                        )
                    )
                }
            }
        }
    }

    private fun runForensicAnalysisOnIncoming(review: com.verumomnis.forensic.chat.IncomingEvidenceReview) {
        val text = buildString {
            if (review.item.kind == com.verumomnis.forensic.chat.IncomingItemKind.EMAIL) {
                appendLine(review.item.emailHeaderSummary())
                appendLine()
            }
            append(review.item.bodyText)
        }.trim()
        val alreadyAdded = documents.any { it.sha512 == review.item.sha512 }
        if (!alreadyAdded) {
            addDocument(
                EvidenceDocument(
                    evidenceId = "INC-" + review.item.id,
                    fileName = review.item.fileName,
                    type = if (review.item.kind == com.verumomnis.forensic.chat.IncomingItemKind.EMAIL) "email" else "document",
                    text = text,
                    sha512 = review.item.sha512,
                    originalBytes = review.item.rawBytes
                )
            )
        }
        postAi("Running forensic analysis on \"" + review.item.displayTitle + "\" against your vault…")
        runScan(caseName = review.item.displayTitle.take(48))
        // Keep the review card honest about what the analysis sealed.
        val analysedSeal = _state.value.scanResult?.seal?.shortcode.orEmpty()
        val current = _state.value.incomingReview
        if (current != null && current.item.id == review.item.id &&
            current.sealedStatus !is com.verumomnis.forensic.chat.SealedItemStatus.Sealed &&
            current.sealedStatus !is com.verumomnis.forensic.chat.SealedItemStatus.Sealing
        ) {
            val sealWord = if (review.item.kind == com.verumomnis.forensic.chat.IncomingItemKind.EMAIL) "email" else "file"
            val notice = if (analysedSeal.isNotBlank()) {
                "Forensic analysis complete. The evidence set, including this " + sealWord +
                    ", was sealed by the analysis (seal " + analysedSeal + "). This " + sealWord +
                    " has not been sealed on its own; tap Seal this " + sealWord + " to seal it separately."
            } else {
                "Forensic analysis finished, but this " + sealWord + " was not sealed. Tap Seal this " + sealWord + " to seal it."
            }
            _state.update {
                it.copy(
                    incomingReview = current.copy(
                        sealedStatus = com.verumomnis.forensic.chat.SealedItemStatus.Analysed(analysedSeal),
                        statusNotice = notice
                    )
                )
            }
        }
    }

    private fun isReplyRevisionRequest(text: String): Boolean {
        val q = text.lowercase()
        return listOf(
            "revise", "revision", "change", "update", "rewrite", "edit", "shorten", "shorter",
            "longer", "firmer", "softer", "formal", "add ", "remove ", "include ", "mention ",
            "reply", "letter", "paragraph", "tone"
        ).any { q.contains(it) }
    }

    /** Step 1: Prepare an on-screen read-only proposed reply (unsealed, never exported). */
    private fun proposeEmailReplyForIncoming(review: com.verumomnis.forensic.chat.IncomingEvidenceReview) {
        if (_state.value.emailReplyBusy) return
        _state.update { it.copy(emailReplyBusy = true, emailReplyStatusNotice = "Preparing proposed reply on-device…") }
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val proposal = com.verumomnis.forensic.chat.SealedEmailReplyBuilder.proposeReply(
                    review = review,
                    senderDisplayName = "Liam Highcock",
                    completer = activeOnDeviceCompleter()
                )
                _state.update {
                    it.copy(
                        emailReplyBusy = false,
                        proposedEmailReply = proposal,
                        sealedEmailReply = null,
                        emailReplyStatusNotice = ""
                    )
                }
                postAi(
                    "Proposed reply (Version " + proposal.version + ") is shown on screen only — not sealed and not exported. " +
                        "Ask me here in chat to revise it, or tap Approve and seal when you are ready for the final sealed PDF."
                )
            } catch (e: Exception) {
                _state.update {
                    it.copy(
                        emailReplyBusy = false,
                        emailReplyStatusNotice = "Could not prepare proposed reply: " + (e.message ?: "unknown error")
                    )
                }
            }
        }
    }

    /** Step 2: Revise the on-screen proposed reply in chat, creating Version N+1 (still unsealed). */
    fun reviseProposedEmailReply(instruction: String) {
        val currentProposal = _state.value.proposedEmailReply ?: return
        val review = _state.value.incomingReview ?: return
        if (_state.value.emailReplyBusy) return
        _state.update { it.copy(emailReplyBusy = true, emailReplyStatusNotice = "Revising proposed reply…") }
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val revised = com.verumomnis.forensic.chat.SealedEmailReplyBuilder.proposeReply(
                    review = review,
                    senderDisplayName = currentProposal.senderName,
                    userInstruction = instruction,
                    previousProposal = currentProposal,
                    completer = activeOnDeviceCompleter()
                )
                _state.update {
                    it.copy(
                        emailReplyBusy = false,
                        proposedEmailReply = revised,
                        emailReplyStatusNotice = ""
                    )
                }
                postAi(
                    "Updated proposed reply to Version " + revised.version + " (on-screen only, still unsealed). " +
                        "Ask for further changes or tap Approve and seal to create the final sealed PDF."
                )
            } catch (e: Exception) {
                _state.update {
                    it.copy(
                        emailReplyBusy = false,
                        emailReplyStatusNotice = "Could not revise proposed reply: " + (e.message ?: "unknown error")
                    )
                }
            }
        }
    }

    /** Step 3: User tapped Approve and seal -> generate FINAL reply PDF with NO draft wording, auto-seal + OTS. */
    fun approveAndSealProposedReply() {
        val proposal = _state.value.proposedEmailReply ?: return
        if (_state.value.emailReplyBusy) return
        _state.update { it.copy(emailReplyBusy = true, emailReplyStatusNotice = "Generating & sealing final reply PDF…") }
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val result = com.verumomnis.forensic.chat.SealedEmailReplyBuilder.approveAndSealReply(
                    context = getApplication(),
                    vault = vault,
                    proposal = proposal,
                    anchorDelivered = documentSealServices.anchorDelivered
                )
                _state.update {
                    it.copy(
                        emailReplyBusy = false,
                        proposedEmailReply = null,
                        sealedEmailReply = result,
                        emailReplyStatusNotice = ""
                    )
                }
                refreshVaultStats()
                postAi(
                    "Final reply approved and sealed as a Verum Omnis PDF (" + result.sealId + ") referencing " +
                        result.anchoredReferenceCount + " vault anchor(s). Attach it to your own email — Verum Omnis never sends email."
                )
            } catch (e: Exception) {
                _state.update {
                    it.copy(
                        emailReplyBusy = false,
                        emailReplyStatusNotice = "Could not seal final reply PDF: " + (e.message ?: "unknown error")
                    )
                }
                postAi("Could not seal final reply PDF: " + (e.message ?: "unknown error"))
            }
        }
    }

    fun openSealedEmailReply(context: Context) {
        val res = _state.value.sealedEmailReply ?: return
        when (val d = com.verumomnis.forensic.seal.SealedExportGateway.openExternal(
            context = context,
            sourceFile = res.sealedPdfFile,
            otsStatus = res.otsStatus,
            requireOtsAccepted = true,
            wrapIfUnsealed = false
        )) {
            is com.verumomnis.forensic.seal.SealedExportGateway.ExportDecision.Held ->
                _state.update { it.copy(emailReplyStatusNotice = d.reason) }
            is com.verumomnis.forensic.seal.SealedExportGateway.ExportDecision.Blocked ->
                _state.update { it.copy(emailReplyStatusNotice = d.reason) }
            is com.verumomnis.forensic.seal.SealedExportGateway.ExportDecision.Allowed ->
                _state.update { it.copy(emailReplyStatusNotice = "") }
        }
    }

    fun shareSealedEmailReply(context: Context) {
        val res = _state.value.sealedEmailReply ?: return
        when (val d = com.verumomnis.forensic.seal.SealedExportGateway.share(
            context = context,
            sourceFile = res.sealedPdfFile,
            chooserTitle = "Attach sealed reply PDF to email",
            subject = res.subject,
            otsStatus = res.otsStatus,
            requireOtsAccepted = true,
            wrapIfUnsealed = false
        )) {
            is com.verumomnis.forensic.seal.SealedExportGateway.ExportDecision.Held ->
                _state.update { it.copy(emailReplyStatusNotice = d.reason) }
            is com.verumomnis.forensic.seal.SealedExportGateway.ExportDecision.Blocked ->
                _state.update { it.copy(emailReplyStatusNotice = d.reason) }
            is com.verumomnis.forensic.seal.SealedExportGateway.ExportDecision.Allowed ->
                _state.update { it.copy(emailReplyStatusNotice = "") }
        }
    }

    fun retryEmailReplyOts() {
        val current = _state.value.sealedEmailReply ?: return
        if (!current.sealedPdfFile.isFile) return
        _state.update { it.copy(emailReplyStatusNotice = "Retrying OpenTimestamps submission…") }
        viewModelScope.launch(Dispatchers.IO) {
            val bytes = current.sealedPdfFile.readBytes()
            when (val ots = documentSealServices.anchorDelivered(bytes)) {
                is com.verumomnis.forensic.seal.OpenTimestampsClient.OtsResult.Success -> {
                    var proofFile = current.otsProofFile
                    if (ots.proof.isNotEmpty()) {
                        vault.storeOtsProof(current.sealId, java.util.Base64.getEncoder().encodeToString(ots.proof))
                        proofFile = File(vault.seals, current.sealId + "_delivered.ots").apply { writeBytes(ots.proof) }
                    }
                    _state.update {
                        it.copy(
                            sealedEmailReply = current.copy(
                                otsStatus = ots.status,
                                otsProofFile = proofFile,
                                otsMessage = "OpenTimestamps calendar accepted digest (" + ots.calendar.ifBlank { "public calendar" } + "). Ready to share."
                            ),
                            emailReplyStatusNotice = ""
                        )
                    }
                }
                is com.verumomnis.forensic.seal.OpenTimestampsClient.OtsResult.Failure ->
                    _state.update { it.copy(emailReplyStatusNotice = "OpenTimestamps retry did not complete: " + ots.error) }
            }
        }
    }

    /**
     * Archive the current Ask Verum Omnis chat session into the vault as a sealed PDF.
     * Deduplicated automatically when called on screen exit/clear so unchanged chats aren't archived twice.
     */
    fun archiveCurrentChat(manual: Boolean = true, clearAfter: Boolean = false) {
        val msgs = _state.value.chat
        if (msgs.none { it.fromUser }) {
            if (manual) postAi("Send at least one message before archiving this chat.")
            return
        }
        val signature = msgs.size.toString() + ":" + msgs.last().text.hashCode() + ":" + msgs.last().timestampMs
        if (!manual && signature == lastArchivedChatSignature) return

        lastArchivedChatSignature = signature
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val archived = com.verumomnis.forensic.chat.ChatArchiveManager.archiveSession(
                    context = getApplication(),
                    vault = vault,
                    messages = msgs,
                    anchorDelivered = documentSealServices.anchorDelivered
                )
                refreshVaultStats()
                if (clearAfter) {
                    _state.update {
                        it.copy(
                            chat = listOf(ChatMessage(VERUM_OMNIS, "Previous chat archived to your vault (" + archived.sealId + "). Ready for a new conversation.", fromUser = false)),
                            incomingReview = null,
                            sealedEmailReply = null,
                            chatArchiveNotice = "Archived chat (" + archived.sealId + ")"
                        )
                    }
                } else if (manual) {
                    _state.update { it.copy(chatArchiveNotice = "Chat archived to vault (" + archived.sealId + ")") }
                    postAi("Chat archived into your Evidence Vault as a sealed PDF (" + archived.sealId + "). You can reopen it read-only from the Vault.")
                }
            } catch (e: Exception) {
                if (manual) postAi("Could not archive chat: " + (e.message ?: "unknown error"))
            }
        }
    }

    fun openArchivedChatPdf(context: Context, session: com.verumomnis.forensic.chat.ArchivedChatSession) {
        val file = com.verumomnis.forensic.chat.ChatArchiveManager.resolveSealedPdf(vault, session) ?: return
        com.verumomnis.forensic.seal.SealedExportGateway.openExternal(
            context = context,
            sourceFile = file,
            otsStatus = session.otsStatus,
            requireOtsAccepted = false,
            wrapIfUnsealed = false
        )
    }

    fun shareArchivedChatPdf(context: Context, session: com.verumomnis.forensic.chat.ArchivedChatSession) {
        val file = com.verumomnis.forensic.chat.ChatArchiveManager.resolveSealedPdf(vault, session) ?: return
        com.verumomnis.forensic.seal.SealedExportGateway.share(
            context = context,
            sourceFile = file,
            chooserTitle = "Share sealed chat archive",
            subject = "Verum Omnis Archived Chat (" + session.sealId + ")",
            otsStatus = session.otsStatus,
            requireOtsAccepted = false,
            wrapIfUnsealed = false
        )
    }

    /** Test/screenshot preview helper for chat plus, email review, sealed reply, and vault archive states. */
    internal fun setChatEmailUiPreview(
        incomingReview: com.verumomnis.forensic.chat.IncomingEvidenceReview? = null,
        proposedEmailReply: com.verumomnis.forensic.chat.ProposedEmailReply? = null,
        sealedEmailReply: com.verumomnis.forensic.chat.SealedEmailReplyResult? = null,
        archivedChats: List<com.verumomnis.forensic.chat.ArchivedChatSession>? = null
    ) {
        _state.update {
            it.copy(
                incomingReview = incomingReview ?: it.incomingReview,
                proposedEmailReply = proposedEmailReply ?: it.proposedEmailReply,
                sealedEmailReply = sealedEmailReply ?: it.sealedEmailReply,
                archivedChats = archivedChats ?: it.archivedChats
            )
        }
    }

}

/** Chat citation for a claim: unpaged files (text, email, audio) have no page, so never print "p0". */
internal fun chatSourceRef(source: String, page: Int): String =
    if (page > 0) "$source p$page" else source
