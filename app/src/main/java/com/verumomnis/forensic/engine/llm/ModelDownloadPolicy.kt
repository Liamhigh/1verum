package com.verumomnis.forensic.engine.llm

import android.content.Context
import android.net.ConnectivityManager
import java.util.Locale

/**
 * Decides whether the on-device AI model (about 1.3 GB) may be downloaded now.
 *
 * It downloads by itself on Wi-Fi. On a connection the phone counts as mobile data
 * it waits until the person says yes, and that yes ends when the model is in place.
 */
object ModelDownloadPolicy {
    enum class Connection { NONE, WIFI, MOBILE_DATA }

    private const val PREFS = "model_download"
    private const val KEY_MOBILE_DATA = "mobile_data_allowed"

    /** When the phone will not say what the connection is, treat it as one that costs money. */
    fun connection(context: Context): Connection = runCatching {
        val manager = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        when {
            manager.activeNetwork == null -> Connection.NONE
            manager.isActiveNetworkMetered -> Connection.MOBILE_DATA
            else -> Connection.WIFI
        }
    }.getOrDefault(Connection.MOBILE_DATA)

    fun mobileDataAllowed(context: Context): Boolean = prefs(context).getBoolean(KEY_MOBILE_DATA, false)

    fun setMobileDataAllowed(context: Context, allowed: Boolean) {
        prefs(context).edit().putBoolean(KEY_MOBILE_DATA, allowed).apply()
    }

    fun mayDownload(context: Context): Boolean =
        connection(context) != Connection.MOBILE_DATA || mobileDataAllowed(context)

    fun megabytes(bytes: Long): String = String.format(Locale.US, "%,d MB", (bytes + 500_000L) / 1_000_000L)

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}
