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
import com.verumomnis.forensic.engine.PdfOcrExtractor
import com.verumomnis.forensic.engine.ReportGenerator
import com.verumomnis.forensic.identity.IdentityService
import com.verumomnis.forensic.model.GpsRecord
import com.verumomnis.forensic.pdf.SealedPdfExporter
import com.verumomnis.forensic.vault.EvidenceVault
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.coroutines.delay
import java.io.File
import java.time.Instant

/**
 * Continues PDF extraction and report generation independently of the Activity.
 * The source remains in the encrypted evidence vault; only its fingerprint and
 * non-secret link metadata are stored in WorkManager's input database.
 */
class ForensicReportWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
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

        const val OUTPUT_REFERENCE = "report_reference"
        const val OUTPUT_PDF_PATH = "report_pdf_path"
        const val OUTPUT_SOURCE_NAME = "source_name"
        const val OUTPUT_LINK_ID = "link_id"
        const val OUTPUT_ERROR = "error"

        private const val CHANNEL_ID = "forensic_report_progress"
        private const val CHANNEL_NAME = "Forensic report progress"
    }

    private val notificationId = (id.hashCode() and 0x3fffffff).coerceAtLeast(1)
    private val notifications by lazy { NotificationManagerCompat.from(applicationContext) }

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

        val vault = EvidenceVault(applicationContext)
        val sourceFile = File(applicationContext.cacheDir, "forensic-report-$id.pdf")
        try {
            val sourceArtifact = File(vault.evidenceRaw, "pdf_source_$sha512.pdf")
            require(sourceArtifact.isFile) { "The saved original PDF could not be found in the vault." }
            publish("Waiting for seal", "Keeping the report job active while the sealed PDF is saved", 2)
            var sealedSourceAvailable = false
            for (attempt in 0 until 300) {
                if (isStopped) return failure("The report job was stopped before extraction began.")
                val link = vault.listDocumentLinks().firstOrNull { it.id == linkId }
                val sealedFile = link?.sealedPdfPath?.let { path ->
                    runCatching { vault.resolveDocumentPath(path) }.getOrNull()
                }
                if (sealedFile?.isFile == true && sealedFile.length() > 0L) {
                    sealedSourceAvailable = true
                    break
                }
                delay(2_000)
            }
            require(sealedSourceAvailable) {
                "The sealed PDF was not ready within ten minutes. The original remains in the vault."
            }
            vault.materializeEvidence(sourceArtifact.name, sourceFile)
            require(com.verumomnis.forensic.crypto.Sha512.hash(sourceFile).equals(sha512, ignoreCase = true)) {
                "The saved original PDF fingerprint did not match; analysis stopped."
            }

            publish("Extracting PDF", "Reading original pages", 5)
            val extraction = PdfOcrExtractor(applicationContext, onPageProgress = { progress ->
                val percent = if (progress.totalPages > 0) {
                    (8 + (62 * progress.page / progress.totalPages)).coerceIn(8, 70)
                } else 8
                val detail = if (progress.ocrAttempted) {
                    "OCR page ${progress.page} done (${progress.page}/${progress.totalPages})"
                } else {
                    "Page ${progress.page} read from PDF text (${progress.page}/${progress.totalPages})"
                }
                publish(
                    "Extracting PDF",
                    detail,
                    percent,
                    progress.page,
                    progress.totalPages
                )
            }).extractWithCoverage(sourceFile)
            vault.storePdfExtraction("DOC001", sourceName, sha512, extraction.coverage)
            require(extraction.text.isNotBlank()) {
                "No readable text was extracted. No report was created. ${extraction.coverage.summary()}"
            }

            publish("Analysing evidence", "Running the on-device forensic checks", 73)
            val now = Instant.now()
            val document = EvidenceDocument(
                evidenceId = "DOC001",
                fileName = sourceName,
                type = "pdf",
                text = extraction.text,
                sha512 = sha512,
                gps = gps,
                extractionCoverage = extraction.coverage
            )
            val scan = ForensicService.scan(
                documents = listOf(document),
                now = now,
                vault = vault,
                caseName = sourceName.removeSuffix(".pdf"),
                selectedVenueCode = venueCode
            )

            publish("Writing report", "Preparing the sealed forensic PDF", 86)
            val identity = IdentityService(applicationContext)
            val device = identity.deviceIdentity() ?: identity.initializeDevice()
            val findingsName = FindingsJsonEmitter.findingsFileName(sourceName.removeSuffix(".pdf"), now)
            val findingsPath = File(vault.findings, findingsName).absolutePath
            val unsigned = ReportGenerator.generate(
                findings = scan.findings,
                caseName = sourceName.removeSuffix(".pdf"),
                now = now,
                deviceId = device.deviceId,
                publicKeyFingerprint = device.publicKeyFingerprint,
                findingsJsonPath = findingsPath,
                narrativeWriter = com.verumomnis.forensic.engine.Gemma3ReportWriter
            )
            val signedReport = identity.signSeal(unsigned.seal)?.let { proof ->
                unsigned.copy(seal = unsigned.seal.copy(identityProof = proof))
            } ?: unsigned
            vault.storeReport(signedReport)
            vault.storeFinding(
                "${signedReport.reference}_${now.toEpochMilli()}_report.txt",
                signedReport.body
            )
            val pdf = SealedPdfExporter(applicationContext).exportReport(signedReport, sourceName)
            val link = vault.listDocumentLinks().singleOrNull { it.id == linkId }
                ?: error("The source document's vault record is missing.")
            vault.saveDocumentLink(
                link.copy(
                    reportReference = signedReport.reference,
                    reportPdfPath = vault.documentPath(pdf)
                )
            )

            publish("Complete", "Report saved to the Evidence Vault", 100)
            postCompletionNotification(sourceName, signedReport.reference)
            return Result.success(
                Data.Builder()
                    .putString(OUTPUT_REFERENCE, signedReport.reference)
                    .putString(OUTPUT_PDF_PATH, pdf.absolutePath)
                    .putString(OUTPUT_SOURCE_NAME, sourceName)
                    .putString(OUTPUT_LINK_ID, linkId)
                    .build()
            )
        } catch (error: Exception) {
            val message = error.message?.takeIf { it.isNotBlank() }
                ?: "The report could not be completed. The sealed source PDF remains in the vault."
            postFailureNotification(sourceName, message)
            return failure(message)
        } finally {
            sourceFile.delete()
        }
    }

    private fun publish(
        stage: String,
        detail: String,
        percent: Int,
        page: Int = 0,
        totalPages: Int = 0
    ) {
        val progress = Data.Builder()
            .putString(PROGRESS_STAGE, stage)
            .putString(PROGRESS_DETAIL, detail)
            .putInt(PROGRESS_PERCENT, percent)
            .putInt(PROGRESS_PAGE, page)
            .putInt(PROGRESS_TOTAL_PAGES, totalPages)
            .build()
        setProgressAsync(progress)
        runCatching {
            notifications.notify(notificationId, progressNotification(stage, detail, percent))
        }
    }

    private fun failure(message: String) = Result.failure(
        Data.Builder().putString(OUTPUT_ERROR, message).build()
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
