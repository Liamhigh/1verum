package com.verumomnis.forensic.work

import android.content.Context
import androidx.work.Data
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.WorkManager
import com.verumomnis.forensic.model.GpsRecord
import java.util.UUID

/** Durable scheduling for the post-seal PDF extraction and forensic report stage. */
object ForensicReportWorkScheduler {
    const val TAG = "verum_forensic_report"
    const val PREFS = "forensic_report_work"
    const val PREF_WORK_ID = "active_work_id"
    const val PREF_LINK_ID = "active_link_id"
    const val PREF_SOURCE_NAME = "active_source_name"

    fun enqueue(
        context: Context,
        sourceSha512: String,
        sourceName: String,
        linkId: String,
        selectedVenueCode: String?,
        gps: GpsRecord?,
        legalTrack: String = com.verumomnis.forensic.engine.ai.LegalTrackSelection.current
    ): UUID {
        val request = OneTimeWorkRequestBuilder<ForensicReportWorker>()
            .setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
            .setInputData(
                Data.Builder()
                    .putString(ForensicReportWorker.INPUT_SOURCE_SHA512, sourceSha512)
                    .putString(ForensicReportWorker.INPUT_SOURCE_NAME, sourceName)
                    .putString(ForensicReportWorker.INPUT_LINK_ID, linkId)
                    .putString(ForensicReportWorker.INPUT_VENUE_CODE, selectedVenueCode)
                    .putString(ForensicReportWorker.INPUT_LEGAL_TRACK, legalTrack)
                    .putDouble(ForensicReportWorker.INPUT_GPS_LATITUDE, gps?.latitude ?: Double.NaN)
                    .putDouble(ForensicReportWorker.INPUT_GPS_LONGITUDE, gps?.longitude ?: Double.NaN)
                    .putDouble(ForensicReportWorker.INPUT_GPS_ACCURACY, gps?.accuracy ?: 0.0)
                    .putDouble(ForensicReportWorker.INPUT_GPS_ALTITUDE, gps?.altitude ?: 0.0)
                    .putString(ForensicReportWorker.INPUT_GPS_TIMESTAMP, gps?.timestamp)
                    .build()
            )
            .addTag(TAG)
            .addTag("$TAG:$linkId")
            .build()

        WorkManager.getInstance(context).enqueueUniqueWork(
            "$TAG:$linkId",
            ExistingWorkPolicy.KEEP,
            request
        )
        return request.id
    }
}
