package com.verumomnis.forensic.engine.llm

import android.content.Context
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import com.verumomnis.forensic.llm.Gemma3RuntimeProvider
import com.verumomnis.forensic.llm.LlamaCppGemma3Runtime
import com.verumomnis.forensic.work.ModelAutoDownloadWorker
import kotlinx.coroutines.Dispatchers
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

    const val MODEL_PUBLIC_NAME = "Verum Omnis"
}

data class ModelProvisionStatus(
    val state: State = State.IDLE,
    val progress: Float = 0f,
    val detail: String = ""
) {
    enum class State { IDLE, RUNNING, READY, FAILED, SKIPPED }

    val isReady: Boolean get() = state == State.READY
}

data class ModelProvisionOutcome(
    val ready: Boolean,
    val status: ModelProvisionStatus,
    val downloadedNow: Boolean = false
)

/**
 * Automatic, SHA-256-verified on-device model provisioning.
 *
 * Policy: one shared model only (catalogue REPORT_WRITER default, never multiple weight
 * files), explicit physical-RAM minimum from the device tier, explicit non-silent failure
 * reasons, and never any download on devices without the native inference bridge.
 */
object ModelAutoProvisioner {
    const val UNIQUE_WORK_NAME = "verum_on_device_ai_auto_provision"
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
            if (!freeSpaceEnough(spec.sizeBytes)) {
                val failed = ModelProvisionStatus(
                    ModelProvisionStatus.State.FAILED, 0f,
                    "Not enough free storage to download the on-device AI model (about ${spec.sizeBytes / (1024L * 1024L)} MB needed). Free space and retry."
                )
                emit(failed)
                return ModelProvisionOutcome(false, failed)
            }
            emit(ModelProvisionStatus(ModelProvisionStatus.State.RUNNING, 0f, "Downloading the on-device forensic AI model (verified before use)…"))
            val downloaded = download(spec) { p ->
                val pct = p.coerceIn(0f, 1f)
                emit(ModelProvisionStatus(ModelProvisionStatus.State.RUNNING, pct, "Downloading the on-device forensic AI model…"))
            }
            if (downloaded == null) {
                val failed = ModelProvisionStatus(
                    ModelProvisionStatus.State.FAILED, 0f,
                    "On-device AI model download failed or was interrupted. It will resume automatically when connected."
                )
                emit(failed)
                return ModelProvisionOutcome(false, failed)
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

    /** Full device provisioning; shares one loaded model with the ViewModel and report worker. */
    suspend fun ensureModel(context: Context): ModelProvisionOutcome {
        val app = context.applicationContext
        val ramGb = detectRamGb(app)
        val manager = ModelDownloadManager(app)
        val spec = autoSpecForRam(ramGb)
        return mutex.withLock {
            withContext(Dispatchers.IO) {
                runProvision(
                    spec = spec,
                    bridgeAvailable = LlamaBridge.isAvailable,
                    isRuntimeAvailable = { Gemma3RuntimeProvider.runtime.isAvailable() },
                    isSpecVerified = { manager.isVerified(it) },
                    modelFile = { manager.modelFile(it) },
                    download = { s, cb -> manager.download(s, cb) },
                    load = { file ->
                        val loaded = SharedModelHolder.getOrLoad(file, nCtx = 24576)
                        loaded != null && SharedModelHolder.installAsRuntime()
                    },
                    freeSpaceEnough = { needed ->
                        val dir = File(app.filesDir, "models")
                        dir.mkdirs()
                        dir.usableSpace >= needed + MIN_FREE_SPACE_MARGIN_BYTES
                    },
                    emit = { _status.value = it }
                )
            }
        }
    }

    /** Worker-facing report-time ensure: also adopts side-loaded verified models before downloading. */
    suspend fun ensureForReport(context: Context): ModelProvisionOutcome {
        val app = context.applicationContext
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
        return ensureModel(app)
    }

    fun enqueueAutoDownload(context: Context): Boolean = runCatching {
        val req = OneTimeWorkRequestBuilder<ModelAutoDownloadWorker>()
            .setConstraints(
                Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()
            )
            .build()
        WorkManager.getInstance(context.applicationContext).enqueueUniqueWork(
            UNIQUE_WORK_NAME, ExistingWorkPolicy.KEEP, req
        )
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
