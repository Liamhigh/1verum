package com.verumomnis.forensic.work

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.Data
import androidx.work.WorkerParameters
import com.verumomnis.forensic.engine.llm.ModelAutoProvisioner
import com.verumomnis.forensic.engine.llm.ModelProvisionStatus
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch

/**
 * Automatically downloads and loads the on-device AI model after installation so
 * hybrid-protocol AI extraction does not depend on a manual Settings tap.
 */
class ModelAutoDownloadWorker(
    context: Context,
    params: WorkerParameters
) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = coroutineScope {
        val app = applicationContext
        val provisionJob = launch {
            var lastSent = -1
            ModelAutoProvisioner.status.collect { st ->
                val pct = (st.progress * 100).toInt().coerceIn(0, 100)
                if (pct != lastSent || st.isReady) {
                    lastSent = pct
                    setProgressAsync(
                        Data.Builder()
                            .putInt(OUTPUT_PROGRESS, pct)
                            .putString(OUTPUT_DETAIL, st.detail)
                            .putBoolean(OUTPUT_READY, st.isReady)
                            .build()
                    )
                }
            }
        }
        try {
            val outcome = ModelAutoProvisioner.ensureModel(app)
            if (outcome.ready) {
                Result.success(Data.Builder().putBoolean(OUTPUT_READY, true).putInt(OUTPUT_PROGRESS, 100).build())
            } else when (outcome.status.state) {
                ModelProvisionStatus.State.FAILED -> {
                    if (runAttemptCount < MAX_RETRY_ATTEMPTS) {
                        delay(15_000)
                        Result.retry()
                    } else {
                        Result.failure(
                            Data.Builder().putString(OUTPUT_DETAIL, outcome.status.detail).build()
                        )
                    }
                }
                // The job's own network rule holds it until the phone is back on Wi-Fi.
                ModelProvisionStatus.State.WAITING_FOR_WIFI -> Result.retry()
                else -> Result.success(
                    Data.Builder().putBoolean(OUTPUT_READY, false)
                        .putString(OUTPUT_DETAIL, outcome.status.detail).build()
                )
            }
        } finally {
            provisionJob.cancel()
        }
    }

    companion object {
        const val OUTPUT_PROGRESS = "model_download_progress"
        const val OUTPUT_DETAIL = "model_download_detail"
        const val OUTPUT_READY = "model_download_ready"
        private const val MAX_RETRY_ATTEMPTS = 3
    }
}
