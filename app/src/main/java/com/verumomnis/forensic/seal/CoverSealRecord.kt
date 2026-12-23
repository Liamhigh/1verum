package com.verumomnis.forensic.seal

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * Plain-text seal record carried by the QR codes on Android-sealed PDFs, in the
 * same form as the website front-cover QR (seal-document.html voCoverQrText):
 * a phone camera shows the seal ID, sealing time, page count, full SHA-512,
 * seal type and the verification link as text, with no network round-trip.
 * The verification link stays inside the text so the online check is one tap.
 */
object CoverSealRecord {
    const val HEADER = "VERUM OMNIS - SEALED BUNDLE"

    data class Input(
        val sealId: String,
        val timestampMs: Long,
        val pages: Int,
        val hasCover: Boolean,
        val sha512: String,
        val sealType: String? = null,
        val org: String? = null,
        val verifyUrl: String,
        val gps: String? = null,
        val gpsAccuracyM: Int? = null,
        val device: String? = null,
        val identity: SealMetadataCodec.SealIdentity? = null
    )

    /** Same UTC form the Android page footer prints. */
    fun formatSealedAt(timestampMs: Long): String {
        val fmt = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US)
        fmt.timeZone = TimeZone.getTimeZone("UTC")
        return fmt.format(Date(timestampMs)) + " UTC"
    }

    fun build(input: Input): String {
        val out = mutableListOf<String>()
        out += HEADER
        out += "Seal: " + input.sealId.ifBlank { "n/a" }
        out += "Sealed: " + formatSealedAt(input.timestampMs)
        out += "Pages: " + (if (input.pages > 0) input.pages.toString() else "n/a") +
            (if (input.hasCover) " (this cover is page 1)" else "")
        val h = input.sha512.lowercase()
        out += "SHA-512 (file as uploaded, before the seal):"
        out += h.substring(0, minOf(64, h.length))
        if (h.length > 64) out += h.substring(64)
        input.gps?.let { out += "GPS (as entered by the sealer): " + it + (input.gpsAccuracyM?.let { a -> " (accuracy " + a + "m)" } ?: "") }
        input.device?.let { out += "Device (sealer-reported): " + it }
        input.identity?.n?.let { out += "Sealer: " + it }
        input.identity?.id?.let { out += "ID number: " + it }
        input.identity?.e?.let { out += "Email: " + it }
        input.sealType?.let { t ->
            out += "Seal type: " + if (t == "commercial" && !input.org.isNullOrBlank()) "commercial (" + input.org + ")" else t
        }
        out += "Verify online: " + input.verifyUrl
        return out.joinToString("\n")
    }

    data class Parsed(
        val sealId: String?,
        val sealedAt: String?,
        val pages: String?,
        val sha512Label: String?,
        val sha512: String?,
        val sealType: String?,
        val verifyUrl: String?,
        val lines: List<String>
    )

    /** Recognise a scanned plain-text seal record. Returns null for anything else. */
    fun parse(raw: String?): Parsed? {
        if (raw == null) return null
        val lines = raw.replace("\r", "").split("\n").map { it.trim() }.filter { it.isNotEmpty() }
        if (lines.isEmpty() || !lines[0].uppercase(Locale.US).startsWith("VERUM OMNIS")) return null
        fun value(prefix: String) = lines.firstOrNull { it.startsWith(prefix, ignoreCase = true) }
            ?.substring(prefix.length)?.trim()?.takeIf { it.isNotEmpty() }
        val hashIdx = lines.indexOfFirst { it.startsWith("SHA-512", ignoreCase = true) && it.endsWith(":") }
        var sha: String? = null
        if (hashIdx >= 0) {
            val sb = StringBuilder()
            for (i in hashIdx + 1 until lines.size) {
                val l = lines[i].replace(" ", "")
                if (l.isNotEmpty() && l.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }) sb.append(l) else break
            }
            if (sb.length == 128) sha = sb.toString().lowercase()
        }
        val url = value("Verify online:")?.takeIf {
            val host = runCatching { java.net.URI(it).host?.lowercase(Locale.US) }.getOrNull()
            host == "verumglobal.foundation" || host == "www.verumglobal.foundation"
        }
        return Parsed(
            sealId = value("Seal:"),
            sealedAt = value("Sealed:"),
            pages = value("Pages:"),
            sha512Label = if (hashIdx >= 0) lines[hashIdx].removeSuffix(":") else null,
            sha512 = sha,
            sealType = value("Seal type:"),
            verifyUrl = url,
            lines = lines
        )
    }
}
