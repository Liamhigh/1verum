package com.verumomnis.forensic.seal

import java.net.URI
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * Front-cover QR text, byte-for-byte the website's format
 * (seal-document.html voCoverQrText, founder instruction 8 Dec 2026).
 *
 * The cover code is read by an ordinary phone camera, so it carries the seal
 * RECORD itself as plain text - seal ID, sealing time, page count and the full
 * SHA-512 - and the last lines point at the Verification Hub. Identity, GPS and
 * device appear ONLY when the sealer opted in, the same latch as the public QR.
 *
 * The closing line "Seals prove integrity and time of sealing only." is the
 * website's general seal wording, which Liam confirmed on 25 Dec 2026 is correct
 * for everyday seals; it is reproduced here so the code matches the website.
 */
object CoverSealRecord {
    const val HEADER = "VERUM OMNIS - SEALED BUNDLE"
    const val CLOSING = "Seals prove integrity and time of sealing only."
    const val VERIFY_BASE_URL = "https://verumglobal.foundation/verify.html"

    data class Input(
        val sealId: String,
        /** Already formatted with [formatSealedAt]; the same string the cover prints. */
        val sealedAt: String,
        val pages: Int,
        val sha512: String,
        val optIn: Boolean = false,
        /** "lat,lng" as recorded. */
        val gps: String? = null,
        val gpsAccuracyM: Int? = null,
        val device: String? = null,
        val identity: SealMetadataCodec.SealIdentity? = null,
        /** "private" | "commercial" */
        val sealType: String? = null,
        val org: String? = null,
        /** Several documents merged into one bundle before sealing. */
        val bundle: Boolean = false
    )

    /**
     * The website prints the sealing time in the sealing device's own time zone:
     * toLocaleString('en-GB', {day/month/year, hour/minute/second, hour12:false}) + " " + tz,
     * e.g. "31/12/2026 04:57:23 Africa/Johannesburg".
     */
    fun formatSealedAt(timestampMs: Long, zone: TimeZone = TimeZone.getDefault()): String {
        val fmt = SimpleDateFormat("dd/MM/yyyy HH:mm:ss", Locale.UK)
        fmt.timeZone = zone
        return fmt.format(Date(timestampMs)) + " " + zone.id
    }

    /** Website seal-type label: "commercial - Org" / "commercial" / "private (free tier)". */
    fun sealTypeLabel(sealType: String?, org: String?): String? {
        if (sealType.isNullOrEmpty()) return null
        return if (sealType == "commercial") {
            "commercial" + (if (!org.isNullOrEmpty()) " - $org" else "")
        } else {
            "private (free tier)"
        }
    }

    /** Cover verify link: verify.html?h=<first 32 of SHA-512>&s=<sealId>. */
    fun coverVerifyUrl(sha512: String, sealId: String): String =
        VERIFY_BASE_URL + "?h=" + sha512.take(32) + "&s=" + encodeURIComponent(sealId)

    /** Per-page code link: verify.html?h=<first 32>&m=<base64 {"sealId":"..."}>, as voPageCodeLink. */
    fun pageCodeLink(sha512: String, sealId: String): String {
        val json = "{\"sealId\":\"" + sealId.replace("\\", "\\\\").replace("\"", "\\\"") + "\"}"
        val b64 = java.util.Base64.getEncoder().encodeToString(json.toByteArray(Charsets.UTF_8))
        return VERIFY_BASE_URL + "?h=" + sha512.take(32) + "&m=" + encodeURIComponent(b64)
    }

    /** JavaScript encodeURIComponent: URLEncoder, then the characters it treats differently. */
    fun encodeURIComponent(s: String): String =
        URLEncoder.encode(s, "UTF-8")
            .replace("+", "%20")
            .replace("%21", "!")
            .replace("%27", "'")
            .replace("%28", "(")
            .replace("%29", ")")
            .replace("%7E", "~")

    fun build(input: Input): String {
        val out = mutableListOf<String>()
        out += HEADER
        out += "Seal: " + input.sealId.ifEmpty { "n/a" }
        out += "Sealed: " + input.sealedAt.ifEmpty { "n/a" }
        out += "Pages: " + (if (input.pages > 0) input.pages.toString() else "n/a") + " (this cover is page 1)"
        val h = input.sha512
        out += if (input.bundle) "SHA-512 (assembled bundle, before the seal):" else "SHA-512 (file as uploaded, before the seal):"
        out += h.substring(0, minOf(64, h.length))
        out += h.substring(minOf(64, h.length))
        if (input.optIn) {
            if (!input.gps.isNullOrEmpty()) {
                out += "GPS (as entered by the sealer): " + input.gps +
                    (if (input.gpsAccuracyM != null && input.gpsAccuracyM != 0) " (accuracy " + input.gpsAccuracyM + "m)" else "")
            }
            if (!input.device.isNullOrEmpty()) out += "Device (sealer-reported): " + input.device
            input.identity?.n?.takeIf { it.isNotEmpty() }?.let { out += "Sealer: " + it }
            input.identity?.id?.takeIf { it.isNotEmpty() }?.let { out += "ID number: " + it }
            input.identity?.e?.takeIf { it.isNotEmpty() }?.let { out += "Email: " + it }
        }
        sealTypeLabel(input.sealType, input.org)?.let { out += "Seal type: " + it }
        out += "Verify online: " + coverVerifyUrl(h, input.sealId)
        out += CLOSING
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
        /** Optional opt-in lines, exactly as printed in the code. */
        val detailLines: List<String>,
        val lines: List<String>
    )

    private val DETAIL_PREFIXES = listOf(
        "GPS (as entered by the sealer):",
        "Device (sealer-reported):",
        "Sealer:",
        "ID number:",
        "Email:"
    )

    /**
     * Recognise a scanned plain-text seal record from a website or Android front
     * cover. Returns null for anything else (verify links, JSON payloads, other QR codes).
     */
    fun parse(raw: String?): Parsed? {
        if (raw == null) return null
        val lines = raw.replace("\r", "").split("\n").map { it.trim() }.filter { it.isNotEmpty() }
        if (lines.isEmpty()) return null
        val head = lines[0].uppercase(Locale.US)
        if (!(head.startsWith("VERUM OMNIS") && head.contains("SEALED"))) return null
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
        val sealId = value("Seal:")
        if (sealId == null && sha == null) return null
        val printed = value("Verify online:")
        val url = when {
            printed != null && isVerumVerifyUrl(printed) -> printed
            sha != null -> coverVerifyUrl(sha, sealId ?: "")
            else -> null
        }
        val details = lines.filter { l -> DETAIL_PREFIXES.any { l.startsWith(it, ignoreCase = true) } }
        return Parsed(
            sealId = sealId,
            sealedAt = value("Sealed:"),
            pages = value("Pages:"),
            sha512Label = if (hashIdx >= 0) lines[hashIdx].removeSuffix(":") else null,
            sha512 = sha,
            sealType = value("Seal type:"),
            verifyUrl = url,
            detailLines = details,
            lines = lines
        )
    }

    /** Only https links on verumglobal.foundation are offered for verification. */
    fun isVerumVerifyUrl(raw: String): Boolean {
        val t = raw.trim()
        if (!t.lowercase(Locale.US).startsWith("https://")) return false
        val host = runCatching { URI(t).host?.lowercase(Locale.US) }.getOrNull() ?: return false
        return host == "verumglobal.foundation" || host == "www.verumglobal.foundation"
    }
}
