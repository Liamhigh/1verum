package com.verumomnis.forensic.engine.llm

import android.content.Context
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import com.verumomnis.forensic.core.SettingsRepository
import com.verumomnis.forensic.llm.Gemma3RuntimeProvider
import com.verumomnis.forensic.llm.LlamaCppGemma3Runtime
import com.verumomnis.forensic.llm.UnavailableGemma3Runtime
import com.verumomnis.forensic.work.ModelAutoDownloadWorker
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File

/** Holds the single loaded on-device model so ViewModel and workers never load two weight copies. */
object SharedModelHolder {
    @Volatile private var model: LlamaModel? = null
    @Volatile private var loadedPath: String? = null
    private val lock = Any()

    fun currentModel(): LlamaModel? = model

    fun currentRuntime(): com.verumomnis.forensic.llm.Gemma3Runtime? {
        val m = model ?: return null
        return LlamaCppGemma3Runtime.wrap(m, MODEL_PUBLIC_NAME)
    }

    fun getOrLoad(file: File, nCtx: Int = 24576, loader: (File, Int) -> LlamaModel? = { f, ctx ->
        LlamaModel.load(f, MODEL_PUBLIC_NAME, nCtx = ctx)
    }): LlamaModel? {
        synchronized(lock) {
            model?.let { existing ->
                if (loadedPath == file.absolutePath) return existing
            }
            val loaded = loader(file, nCtx) ?: return model
            val previous = model
            model = loaded
            loadedPath = file.absolutePath
            if (previous != null && previous !== loaded) {
                runCatching { previous.close() }
            }
            return loaded
        }
    }

    fun installAsRuntime(): Boolean {
        val m = model ?: return false
        Gemma3RuntimeProvider.runtime = LlamaCppGemma3Runtime.wrap(m, MODEL_PUBLIC_NAME)
        return true
    }

    /** Frees the model's memory. Waits for an answer being written to end. */
    fun unload() = synchronized(lock) {
        Gemma3RuntimeProvider.runtime = UnavailableGemma3Runtime
        val previous = model
        model = null
        loadedPath = null
        runCatching { previous?.close() }
        Unit
    }

    const val MODEL_PUBLIC_NAME = "Verum Omnis"
}

data class ModelProvisionStatus(
    val state: State = State.IDLE,
    val progress: Float = 0f,
    val detail: String = ""
) {
    /** WAITING_FOR_WIFI: nothing is wrong; the phone is on mobile data and nobody has said yes to using it. */
    enum class State { IDLE, RUNNING, WAITING_FOR_WIFI, READY, FAILED, SKIPPED }

    val isReady: Boolean get() = state == State.READY
}

data class ModelProvisionOutcome(
    val ready: Boolean,
    val status: ModelProvisionStatus,
    val downloadedNow: Boolean = false,
    /** A failed download that a later attempt can finish, such as a dropped connection. */
    val canRetry: Boolean = false
)

/**
 * SHA-256-verified on-device model provisioning, for people who chose to have the AI on their phone.
 *
 * The person turns the phone's AI on in Settings. Until then nothing is downloaded or loaded,
 * and the forensic engine makes the reports by itself.
 *
 * Policy: one shared model only (catalogue REPORT_WRITER default, never multiple weight
 * files), explicit physical-RAM minimum from the device tier, explicit non-silent failure
 * reasons, and never any download on devices without the native inference bridge.
 */
object ModelAutoProvisioner {
    const val UNIQUE_WORK_NAME = "verum_on_device_ai_auto_provision_wifi"

    /** The job of earlier versions, which ran on any connection. */
    private const val EARLIER_WORK_NAME = "verum_on_device_ai_auto_provision"
    private const val REPORT_RETRIES = 3
    private const val REPORT_RETRY_PAUSE_MS = 15_000L
    private const val REPORT_WAIT_STEP_MS = 1_000L
    internal const val REPORT_MAX_WAIT_MS = 30L * 60L * 1_000L
    private const val MODEL_CATALOGUE_NAME = "LFM3"
    private const val MIN_FREE_SPACE_MARGIN_BYTES = 256L * 1024L * 1024L

    private val mutex = Mutex()
    private val _status = MutableStateFlow(ModelProvisionStatus())
    val status: StateFlow<ModelProvisionStatus> = _status.asStateFlow()

    fun autoSpecForRam(ramGb: Int): ModelDownloadManager.ModelSpec? =
        ModelCatalog.forName(MODEL_CATALOGUE_NAME, ramGb)

    /** Testable pure orchestration — never touches Android classes or real network. */
    suspend fun runProvision(
        spec: ModelDownloadManager.ModelSpec?,
        bridgeAvailable: Boolean,
        isRuntimeAvailable: () -> Boolean,
        isSpecVerified: (ModelDownloadManager.ModelSpec) -> Boolean,
        modelFile: (ModelDownloadManager.ModelSpec) -> File,
        download: suspend (ModelDownloadManager.ModelSpec, (Float) -> Unit) -> File?,
        load: (File) -> Boolean,
        freeSpaceEnough: (Long) -> Boolean = { true },
        missingBytes: (ModelDownloadManager.ModelSpec) -> Long = { it.totalBytes },
        mayDownload: () -> Boolean = { true },
        connected: () -> Boolean = { true },
        downloadFailure: () -> ModelDownloadManager.Failure? = { null },
        emit: (ModelProvisionStatus) -> Unit = {}
    ): ModelProvisionOutcome {
        if (isRuntimeAvailable()) {
            val ready = ModelProvisionStatus(ModelProvisionStatus.State.READY, 1f, "On-device forensic AI model is loaded and ready.")
            emit(ready)
            return ModelProvisionOutcome(true, ready)
        }
        if (spec == null) {
            val skipped = ModelProvisionStatus(
                ModelProvisionStatus.State.SKIPPED, 0f,
                "Automatic AI model download is not enabled below this device's 4 GB RAM tier; deterministic nine-brain checks still run."
            )
            emit(skipped)
            return ModelProvisionOutcome(false, skipped)
        }
        if (!bridgeAvailable) {
            val failed = ModelProvisionStatus(
                ModelProvisionStatus.State.SKIPPED, 0f,
                "Native on-device inference library is unavailable on this device build; AI extraction not run."
            )
            emit(failed)
            return ModelProvisionOutcome(false, failed)
        }
        val running = ModelProvisionStatus(ModelProvisionStatus.State.RUNNING, 0f, "Preparing the on-device forensic AI model…")
        emit(running)

        var didDownload = false
        val file: File = if (isSpecVerified(spec)) {
            modelFile(spec)
        } else {
            val missing = missingBytes(spec)
            if (!freeSpaceEnough(missing)) {
                val failed = ModelProvisionStatus(
                    ModelProvisionStatus.State.FAILED, 0f,
                    "Not enough free storage to download the on-device AI model (${ModelDownloadPolicy.megabytes(missing)} needed). Free space and retry."
                )
                emit(failed)
                return ModelProvisionOutcome(false, failed)
            }
            if (!connected()) {
                val failed = ModelProvisionStatus(
                    ModelProvisionStatus.State.FAILED, 0f,
                    "The AI model could not be downloaded: the phone has no internet connection."
                )
                emit(failed)
                return ModelProvisionOutcome(false, failed, canRetry = true)
            }
            if (!mayDownload()) return waitingForWifi(spec, emit)
            emit(downloading(spec, 0f))
            var lastStep = 0
            val downloaded = download(spec) { p ->
                val part = p.coerceIn(0f, 1f)
                val step = (part * 1000).toInt()
                if (step != lastStep) {
                    lastStep = step
                    emit(downloading(spec, part))
                }
            }
            if (downloaded == null) {
                if (!mayDownload()) return waitingForWifi(spec, emit)
                val failure = downloadFailure()
                val failed = ModelProvisionStatus(
                    ModelProvisionStatus.State.FAILED, 0f,
                    "The AI model download failed. ${failure?.reason ?: "The connection dropped."}" +
                        if (failure?.canRetry != false) " It carries on from where it stopped at the next try." else ""
                )
                emit(failed)
                return ModelProvisionOutcome(false, failed, canRetry = failure?.canRetry != false)
            }
            didDownload = true
            downloaded
        }
        emit(ModelProvisionStatus(ModelProvisionStatus.State.RUNNING, 1f, "Loading the verified on-device forensic AI model…"))
        val loadedOk = runCatching { load(file) }.getOrDefault(false)
        return if (loadedOk) {
            val ready = ModelProvisionStatus(ModelProvisionStatus.State.READY, 1f, "Verum Omnis is loaded and ready.")
            emit(ready)
            ModelProvisionOutcome(true, ready, downloadedNow = didDownload)
        } else {
            val failed = ModelProvisionStatus(
                ModelProvisionStatus.State.FAILED, 0f,
                "The verified model file could not be loaded into memory on this device."
            )
            emit(failed)
            ModelProvisionOutcome(false, failed)
        }
    }

    private fun downloading(spec: ModelDownloadManager.ModelSpec, part: Float) = ModelProvisionStatus(
        ModelProvisionStatus.State.RUNNING, part,
        "Downloading the AI model: ${(part * 100).toInt()}% " +
            "(${ModelDownloadPolicy.megabytes((spec.totalBytes * part.toDouble()).toLong())} of " +
            "${ModelDownloadPolicy.megabytes(spec.totalBytes)})"
    )

    private fun waitingForWifi(
        spec: ModelDownloadManager.ModelSpec,
        emit: (ModelProvisionStatus) -> Unit
    ): ModelProvisionOutcome {
        val waiting = ModelProvisionStatus(
            ModelProvisionStatus.State.WAITING_FOR_WIFI, 0f,
            "The AI model (${ModelDownloadPolicy.megabytes(spec.totalBytes)}) has not finished downloading. " +
                "Your phone is on mobile data, so the app is waiting for Wi-Fi."
        )
        emit(waiting)
        return ModelProvisionOutcome(false, waiting)
    }

    const val TURNED_OFF = "The AI on this phone is turned off."

    fun isTurnedOn(context: Context) = SettingsRepository(context).phoneAiEnabled

    /** After the Settings switch went off: ends a download and frees the memory. The files stay. */
    suspend fun release(context: Context) {
        val app = context.applicationContext
        ModelDownloadPolicy.setMobileDataAllowed(app, false)
        // A download that is running sees the setting, ends, and lets go of the lock.
        mutex.withLock {
            if (isTurnedOn(app)) return // switched back on in the meantime
            withContext(Dispatchers.IO) { SharedModelHolder.unload() }
            _status.value = ModelProvisionStatus()
        }
    }

    private fun earlierModel(context: Context) = File(File(context.applicationContext.filesDir, "models"), ModelCatalog.EARLIER_LFM3_FILE)

    /** What the AI takes up on this phone, in bytes: the model, a part of one, and its saved instructions. */
    fun storedBytes(context: Context): Long = storedFiles(context).sumOf { it.length() }

    /** Removes the files of the AI. Only when it is turned off, so nothing is reading them. */
    suspend fun removeFiles(context: Context) = mutex.withLock {
        if (!isTurnedOn(context)) withContext(Dispatchers.IO) { storedFiles(context).forEach { it.delete() } }
    }

    private fun storedFiles(context: Context): List<File> {
        val manager = ModelDownloadManager(context.applicationContext)
        val models = listOf(ModelCatalog.LFM3, ModelCatalog.MINICPM5).flatMap { listOfNotNull(it, it.pictures) }.map { manager.modelFile(it) } + earlierModel(context)
        return (models + models.map { File(it.parentFile, "${it.name}.part") }).filter { it.isFile } +
            LlamaBridge.memoryDir.takeIf { it.isNotBlank() }?.let { File(it).listFiles()?.toList() }.orEmpty()
    }

    /** Full device provisioning; shares one loaded model with the ViewModel and report worker. */
    suspend fun ensureModel(context: Context): ModelProvisionOutcome {
        val app = context.applicationContext
        val ramGb = detectRamGb(app)
        val manager = ModelDownloadManager(app)
        val spec = autoSpecForRam(ramGb)
        fun mayDownload() = isTurnedOn(app) && ModelDownloadPolicy.mayDownload(app)
        return mutex.withLock {
            if (!isTurnedOn(app)) return@withLock withoutModel(TURNED_OFF)
            withContext(Dispatchers.IO) {
                // A version before this one left it there: it cannot see, and the new one needs its room.
                earlierModel(app).delete()
                runProvision(
                    spec = spec,
                    bridgeAvailable = LlamaBridge.isAvailable,
                    isRuntimeAvailable = { Gemma3RuntimeProvider.runtime.isAvailable() },
                    isSpecVerified = { manager.isComplete(it) },
                    modelFile = { manager.modelFile(it) },
                    download = { s, cb -> manager.downloadAll(s, { mayDownload() }, cb) },
                    load = { file ->
                        val loaded = SharedModelHolder.getOrLoad(file, nCtx = 24576)
                        loaded != null && SharedModelHolder.installAsRuntime()
                    },
                    freeSpaceEnough = { needed ->
                        val dir = File(app.filesDir, "models")
                        dir.mkdirs()
                        dir.usableSpace >= needed + MIN_FREE_SPACE_MARGIN_BYTES
                    },
                    missingBytes = { manager.missingBytes(it) },
                    mayDownload = { mayDownload() },
                    connected = { ModelDownloadPolicy.connection(app) != ModelDownloadPolicy.Connection.NONE },
                    downloadFailure = { manager.lastFailure },
                    emit = { _status.value = it }
                ).also { if (it.ready) ModelDownloadPolicy.setMobileDataAllowed(app, false) }
            }
        }
    }

    /** Worker-facing report-time ensure: also adopts side-loaded verified models before downloading. */
    suspend fun ensureForReport(context: Context): ModelProvisionOutcome {
        val app = context.applicationContext
        if (!isTurnedOn(app)) return withoutModel(TURNED_OFF)
        SharedModelHolder.installAsRuntime()
        if (Gemma3RuntimeProvider.runtime.isAvailable()) {
            return ModelProvisionOutcome(true, ModelProvisionStatus(ModelProvisionStatus.State.READY, 1f, "On-device forensic AI model is loaded."))
        }
        // Adopt an existing downloaded/side-loaded GGUF through the shared holder before any download.
        if (LlamaBridge.isAvailable) {
            LlamaCppGemma3Runtime.discover(app.filesDir)?.let { runtime ->
                Gemma3RuntimeProvider.runtime = runtime
                return ModelProvisionOutcome(true, ModelProvisionStatus(ModelProvisionStatus.State.READY, 1f, "On-device forensic AI model is loaded."))
            }
        }
        reportWithoutAi = false
        return provisionForReport(
            ensure = { ensureModel(app) },
            withoutAi = { reportWithoutAi },
            mayDownload = { ModelDownloadPolicy.mayDownload(app) },
            emit = { _status.value = it }
        )
    }

    @Volatile private var reportWithoutAi = false

    /** The person chose not to wait: the report being made goes on without the AI model. */
    fun continueReportWithoutAi() {
        reportWithoutAi = true
    }

    /**
     * Testable. A report tries a dropped download again, and on mobile data waits for Wi-Fi or
     * for the person's choice, for at most [REPORT_MAX_WAIT_MS]. It never waits for ever.
     */
    internal suspend fun provisionForReport(
        ensure: suspend () -> ModelProvisionOutcome,
        withoutAi: () -> Boolean,
        mayDownload: () -> Boolean,
        emit: (ModelProvisionStatus) -> Unit = {},
        pause: suspend (Long) -> Unit = { delay(it) }
    ): ModelProvisionOutcome {
        var retries = 0
        var waited = 0L
        while (true) {
            val outcome = ensure()
            if (outcome.ready) return outcome
            if (outcome.status.state == ModelProvisionStatus.State.WAITING_FOR_WIFI) {
                while (!mayDownload() && !withoutAi() && waited < REPORT_MAX_WAIT_MS) {
                    pause(REPORT_WAIT_STEP_MS)
                    waited += REPORT_WAIT_STEP_MS
                }
                if (withoutAi()) return withoutModel("You chose not to wait for the AI model to download.")
                if (waited >= REPORT_MAX_WAIT_MS) {
                    return withoutModel("The AI model was not downloaded: the phone stayed on mobile data for 30 minutes.")
                }
            } else if (outcome.canRetry && retries < REPORT_RETRIES && !withoutAi()) {
                retries++
                emit(
                    ModelProvisionStatus(
                        ModelProvisionStatus.State.RUNNING, 0f,
                        outcome.status.detail + " Trying again in 15 seconds ($retries of $REPORT_RETRIES)."
                    )
                )
                pause(REPORT_RETRY_PAUSE_MS)
            } else {
                return outcome
            }
        }
    }

    private fun withoutModel(reason: String) =
        ModelProvisionOutcome(false, ModelProvisionStatus(ModelProvisionStatus.State.SKIPPED, 0f, reason))

    /** The person said yes to mobile data for this download. */
    fun useMobileData(context: Context) {
        ModelDownloadPolicy.setMobileDataAllowed(context, true)
        enqueueAutoDownload(context, ExistingWorkPolicy.REPLACE)
    }

    fun enqueueAutoDownload(
        context: Context,
        policy: ExistingWorkPolicy = ExistingWorkPolicy.KEEP
    ): Boolean = runCatching {
        if (!isTurnedOn(context)) {
            WorkManager.getInstance(context.applicationContext).cancelUniqueWork(UNIQUE_WORK_NAME)
            WorkManager.getInstance(context.applicationContext).cancelUniqueWork(EARLIER_WORK_NAME)
            return@runCatching false
        }
        val network = if (ModelDownloadPolicy.mobileDataAllowed(context)) NetworkType.CONNECTED else NetworkType.UNMETERED
        val req = OneTimeWorkRequestBuilder<ModelAutoDownloadWorker>()
            .setConstraints(
                Constraints.Builder().setRequiredNetworkType(network).build()
            )
            .build()
        val workManager = WorkManager.getInstance(context.applicationContext)
        workManager.cancelUniqueWork(EARLIER_WORK_NAME)
        workManager.enqueueUniqueWork(UNIQUE_WORK_NAME, policy, req)
        true
    }.getOrDefault(false)

    fun detectRamGb(context: Context): Int = runCatching {
        val activityManager = context.getSystemService(Context.ACTIVITY_SERVICE) as android.app.ActivityManager
        val info = android.app.ActivityManager.MemoryInfo()
        activityManager.getMemoryInfo(info)
        (info.totalMem / (1024.0 * 1024.0 * 1024.0)).let { total ->
            if (total >= 3.5) kotlin.math.round(total).toInt() else kotlin.math.ceil(total).toInt()
        }.coerceAtLeast(1)
    }.getOrDefault(4)
}
