package com.verumomnis.forensic.seal

import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import java.io.ByteArrayOutputStream
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

/**
 * Password request records compatible with the website password-request.js.
 * The request is timestamped as its own record. It does not verify a document.
 */
object PasswordRequest {
    const val PAGE = "https://verumglobal.foundation/verify.html"
    const val HEAD = "VERUM OMNIS PASSWORD REQUEST 1"
    private val SEAL_ID = Regex("^VO-[0-9A-F]{12}$")
    private val HASH = Regex("^[0-9a-f]{128}$")

    data class Ask(val sealId: String, val sealedAt: String, val prefix: String)
    data class LockedMark(val sealId: String, val sealedAt: String)

    data class Record(
        val name: String,
        val company: String,
        val sealId: String,
        val sealedAt: String,
        val sameFile: String,
        val fileName: String,
        val sha512: String,
        val requestedAt: String,
        val location: String,
        val checkDigest: String
    )

    fun utcSeconds(instant: Instant): String =
        DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss'Z'").withZone(ZoneOffset.UTC).format(instant)

    fun askLink(sealId: String, sealedAt: Instant, sha512: String): String? {
        val sha = sha512.lowercase()
        if (!SEAL_ID.matches(sealId) || !HASH.matches(sha)) return null
        val stamp = utcSeconds(sealedAt).replace("-", "").replace(":", "")
        return PAGE + "?ask=" + sealId + "." + stamp + "." + sha.take(32)
    }

    fun parseAsk(value: String?): Ask? {
        val m = Regex("^(VO-[0-9A-F]{12})\\.(\\d{4})(\\d\\d)(\\d\\d)T(\\d\\d)(\\d\\d)(\\d\\d)Z\\.([0-9a-f]{32})$")
            .matchEntire(value.orEmpty()) ?: return null
        val iso = m.groupValues[2] + "-" + m.groupValues[3] + "-" + m.groupValues[4] + "T" +
            m.groupValues[5] + ":" + m.groupValues[6] + ":" + m.groupValues[7] + "Z"
        val ok = runCatching { Instant.parse(iso) }.isSuccess
        return if (ok) Ask(m.groupValues[1], iso, m.groupValues[8]) else null
    }

    fun markLocked(bytes: ByteArray, sealId: String, sealedAt: Instant): ByteArray {
        if (!SEAL_ID.matches(sealId)) return bytes
        val text = String(bytes, Charsets.ISO_8859_1)
        val tailStart = maxOf(0, text.length - 256)
        val tail = text.substring(tailStart)
        val atInTail = tail.lastIndexOf("startxref")
        if (atInTail < 0) return bytes
        val line = "%VO-LOCKED|" + sealId + "|" + utcSeconds(sealedAt) + "\n"
        val at = tailStart + atInTail
        val out = bytes.copyOfRange(0, at) + line.toByteArray(Charsets.US_ASCII) + bytes.copyOfRange(at, bytes.size)
        return if (readLocked(out) != null) out else bytes
    }

    fun readLocked(bytes: ByteArray): LockedMark? {
        val tail = String(bytes, Charsets.ISO_8859_1).takeLast(256)
        val m = Regex("%VO-LOCKED\\|(VO-[0-9A-F]{12})\\|(\\d{4}-\\d\\d-\\d\\dT\\d\\d:\\d\\d:\\d\\dZ)\\nstartxref\\s+\\d+\\s+%%EOF\\s*$")
            .find(tail) ?: return null
        return LockedMark(m.groupValues[1], m.groupValues[2])
    }

    private fun clean(t: String?, max: Int): String {
        val s = t.orEmpty()
            .replace(Regex("[\\u0000-\\u001f\\u007f-\\u009f\\u2028\\u2029]"), " ")
            .replace(Regex("[\\u200b-\\u200f\\u202a-\\u202e\\u2060-\\u2069\\ufeff]"), "")
            .replace(Regex("\\s+"), " ")
            .trim()
        return s.take(max)
    }

    fun buildRecord(
        name: String,
        company: String,
        ask: Ask?,
        inside: LockedMark?,
        fileName: String,
        sha512: String,
        requestedAt: String,
        location: String? = null
    ): Record {
        val sha = sha512.lowercase()
        require(clean(name, 80).isNotEmpty()) { "Type your name first." }
        require(HASH.matches(sha)) { "Choose the locked file first." }
        val seal = inside?.let { it.sealId to it.sealedAt } ?: ask?.let { it.sealId to it.sealedAt }
        val same = when {
            ask == null -> "not compared"
            ask.prefix == sha.take(32) -> "yes"
            else -> "NO"
        }
        return Record(
            name = clean(name, 80),
            company = clean(company, 100).ifBlank { "not stated" },
            sealId = seal?.first ?: "not stated",
            sealedAt = seal?.second ?: "not stated",
            sameFile = same,
            fileName = clean(fileName, 160).ifBlank { "not stated" },
            sha512 = sha,
            requestedAt = requestedAt,
            location = clean(location, 80).ifBlank { "not stated" },
            checkDigest = "not stated"
        )
    }

    fun recordText(r: Record): String = buildString {
        append(HEAD).append('\n')
        append("Name typed: ").append(r.name).append('\n')
        append("Company typed: ").append(r.company).append('\n')
        append("Seal number: ").append(r.sealId).append('\n')
        append("Sealed (UTC): ").append(r.sealedAt).append('\n')
        append("Same file as the sender's page names: ").append(r.sameFile).append('\n')
        append("Locked file: ").append(r.fileName).append('\n')
        append("Locked file SHA-512: ").append(r.sha512).append('\n')
        append("Requested (UTC, this device's clock): ").append(r.requestedAt).append('\n')
        append("Location reported by the device: ").append(r.location).append('\n')
        append("Verification record SHA-256: ").append(r.checkDigest).append('\n')
    }

    fun parseRecord(text: String): Record? {
        val lines = text.split('\n')
        if (lines.size < 11 || lines[0] != HEAD) return null
        fun field(i: Int, lead: String): String? {
            val line = lines[i]
            return if (line.startsWith(lead)) line.removePrefix(lead) else null
        }
        val r = Record(
            name = field(1, "Name typed: ") ?: return null,
            company = field(2, "Company typed: ") ?: return null,
            sealId = field(3, "Seal number: ") ?: return null,
            sealedAt = field(4, "Sealed (UTC): ") ?: return null,
            sameFile = field(5, "Same file as the sender's page names: ") ?: return null,
            fileName = field(6, "Locked file: ") ?: return null,
            sha512 = field(7, "Locked file SHA-512: ") ?: return null,
            requestedAt = field(8, "Requested (UTC, this device's clock): ") ?: return null,
            location = field(9, "Location reported by the device: ") ?: return null,
            checkDigest = field(10, "Verification record SHA-256: ") ?: return null
        )
        return if (recordText(r) == text && HASH.matches(r.sha512)) r else null
    }

    fun requestPdf(record: Record, ots: ByteArray?): ByteArray {
        val text = recordText(record)
        val digest = SealHasher.sha256Hex(text.toByteArray(Charsets.UTF_8))
        PDDocument().use { doc ->
            val page = PDPage(PDRectangle.A4)
            doc.addPage(page)
            PDPageContentStream(doc, page).use { cs ->
                var y = 780f
                fun line(t: String, size: Float = 10f) {
                    cs.beginText()
                    cs.setFont(PDType1Font.HELVETICA, size)
                    cs.newLineAtOffset(42f, y)
                    cs.showText(t.replace(Regex("[^\\x20-\\x7e]"), "?").take(100))
                    cs.endText()
                    y -= 14f
                }
                line("Password request", 18f)
                text.lines().forEach { if (it.isNotBlank()) line(it) }
                line("Request SHA-256: $digest")
                line(if (ots != null) "An OpenTimestamps receipt for this request is attached inside this PDF." else "No OpenTimestamps receipt was attached. The calendars did not accept the request.")
                line("The name and company are what the person typed. Nobody checked them.")
                line("Check the document at verumglobal.foundation/verify.html. This request is not a verification result.")
            }
            doc.documentInformation.title = "Password request"
            doc.documentInformation.subject = "PASSWORD-REQUEST|$digest"
            embed(doc, "password-request.txt", text.toByteArray(Charsets.UTF_8))
            if (ots != null) embed(doc, "password-request.ots", ots)
            return ByteArrayOutputStream().also { doc.save(it) }.toByteArray()
        }
    }

    private fun embed(doc: PDDocument, name: String, bytes: ByteArray) {
        val fs = com.tom_roush.pdfbox.pdmodel.common.filespecification.PDComplexFileSpecification()
        fs.file = name
        val embedded = com.tom_roush.pdfbox.pdmodel.common.filespecification.PDEmbeddedFile(doc, bytes.inputStream())
        fs.embeddedFile = embedded
        val names = doc.documentCatalog.names ?: com.tom_roush.pdfbox.pdmodel.PDDocumentNameDictionary(doc.documentCatalog)
        val tree = names.embeddedFiles ?: com.tom_roush.pdfbox.pdmodel.PDEmbeddedFilesNameTreeNode()
        val map = (tree.names ?: emptyMap()).toMutableMap()
        map[name] = fs
        tree.names = map
        names.embeddedFiles = tree
        doc.documentCatalog.names = names
    }

    /** Sender checks a returned request record against the locked file. Reports facts only. */
    fun describeReturnedRequest(recordText: String, lockedFile: ByteArray?): String {
        val record = parseRecord(recordText) ?: return "This is not a password request record."
        val lines = mutableListOf<String>()
        lines += "Name typed: " + record.name
        lines += "Company typed: " + record.company
        lines += "Seal number: " + record.sealId
        lines += "Locked file SHA-512 in the request: " + record.sha512
        if (lockedFile != null) {
            val actual = SealHasher.sha512Hex(lockedFile)
            lines += if (actual.equals(record.sha512, true)) {
                "The locked file on this device has the same SHA-512 as the request."
            } else {
                "The locked file on this device has a different SHA-512 from the request."
            }
            readLocked(lockedFile)?.let { lines += "Locked-file mark: " + it.sealId + " sealed " + it.sealedAt }
        }
        lines += "These are facts about the request. Verification of the document stays at verumglobal.foundation/verify.html."
        return lines.joinToString("\n")
    }
}
