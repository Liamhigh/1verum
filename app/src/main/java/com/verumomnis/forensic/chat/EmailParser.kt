package com.verumomnis.forensic.chat

import com.verumomnis.forensic.crypto.Sha512
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.Charset
import java.time.Instant
import java.util.Base64
import java.util.UUID

enum class IncomingItemKind {
    EMAIL,
    DOCUMENT
}

/**
 * Normalised representation of any file or email brought into Ask Verum Omnis
 * (via the "+" upload picker, pasted email text, or an Android ACTION_SEND share intent).
 */
data class ParsedIncomingItem(
    val id: String = UUID.randomUUID().toString().take(12),
    val fileName: String,
    val mimeType: String,
    val kind: IncomingItemKind,
    val rawBytes: ByteArray,
    val sha512: String,
    val sender: String = "",
    val recipient: String = "",
    val cc: String = "",
    val date: String = "",
    val subject: String = "",
    val bodyText: String = "",
    val attachments: List<String> = emptyList(),
    val pageCount: Int = 1,
    val sourceLabel: String = "Uploaded file",
    val receivedAtIso: String = Instant.now().toString()
) {
    val displayTitle: String
        get() = when {
            kind == IncomingItemKind.EMAIL && subject.isNotBlank() -> subject
            fileName.isNotBlank() -> fileName
            else -> "Incoming document"
        }

    fun emailHeaderSummary(): String = buildString {
        if (sender.isNotBlank()) appendLine("From: $sender")
        if (recipient.isNotBlank()) appendLine("To: $recipient")
        if (cc.isNotBlank()) appendLine("Cc: $cc")
        if (date.isNotBlank()) appendLine("Date: $date")
        if (subject.isNotBlank()) appendLine("Subject: $subject")
        if (attachments.isNotEmpty()) appendLine("Attachments: " + attachments.joinToString(", "))
    }.trim()

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is ParsedIncomingItem) return false
        return id == other.id &&
            fileName == other.fileName &&
            mimeType == other.mimeType &&
            kind == other.kind &&
            sha512 == other.sha512 &&
            sender == other.sender &&
            recipient == other.recipient &&
            cc == other.cc &&
            date == other.date &&
            subject == other.subject &&
            bodyText == other.bodyText &&
            attachments == other.attachments &&
            pageCount == other.pageCount &&
            sourceLabel == other.sourceLabel &&
            receivedAtIso == other.receivedAtIso &&
            rawBytes.contentEquals(other.rawBytes)
    }

    override fun hashCode(): Int {
        var result = id.hashCode()
        result = 31 * result + fileName.hashCode()
        result = 31 * result + sha512.hashCode()
        result = 31 * result + kind.hashCode()
        result = 31 * result + subject.hashCode()
        return result
    }
}

/**
 * Pure-Kotlin parser for uploaded or shared emails (.eml, .msg, .pdf, .txt, pasted text,
 * or Android ACTION_SEND text/rfc822) as well as general evidence documents.
 *
 * No network calls, no third-party mail dependencies.
 */
object EmailParser {

    private val OLE2_MAGIC = byteArrayOf(
        0xD0.toByte(), 0xCF.toByte(), 0x11.toByte(), 0xE0.toByte(),
        0xA1.toByte(), 0xB1.toByte(), 0x1A.toByte(), 0xE1.toByte()
    )

    private val RFC2047_REGEX = Regex("=\\?([^?]+)\\?([BbQq])\\?([^?]+)\\?=")

    fun parseBytes(
        fileName: String,
        mimeType: String,
        rawBytes: ByteArray,
        extractedText: String? = null,
        pageCount: Int = 1,
        sourceLabel: String = "Uploaded file"
    ): ParsedIncomingItem {
        val sha512 = Sha512.hash(rawBytes)
        val lowerName = fileName.lowercase()
        val lowerMime = mimeType.lowercase()

        if (lowerName.endsWith(".eml") || lowerMime == "message/rfc822") {
            return parseEml(
                rawText = rawBytes.toString(Charsets.UTF_8),
                fileName = fileName,
                mimeType = "message/rfc822",
                rawBytes = rawBytes,
                sha512 = sha512,
                sourceLabel = sourceLabel
            )
        }

        if (lowerName.endsWith(".msg") || lowerMime.contains("ms-outlook") || isOle2(rawBytes)) {
            return parseMsg(
                fileName = fileName,
                mimeType = mimeType.ifBlank { "application/vnd.ms-outlook" },
                rawBytes = rawBytes,
                sha512 = sha512,
                sourceLabel = sourceLabel
            )
        }

        val text = extractedText ?: if (isLikelyText(lowerName, lowerMime)) {
            rawBytes.toString(Charsets.UTF_8)
        } else {
            ""
        }

        if (looksLikeEmailText(text)) {
            return parseEmailLikeText(
                text = text,
                fileName = fileName,
                mimeType = mimeType,
                rawBytes = rawBytes,
                sha512 = sha512,
                pageCount = pageCount,
                sourceLabel = sourceLabel
            )
        }

        return ParsedIncomingItem(
            fileName = fileName.ifBlank { "uploaded_file" },
            mimeType = mimeType.ifBlank { "application/octet-stream" },
            kind = IncomingItemKind.DOCUMENT,
            rawBytes = rawBytes,
            sha512 = sha512,
            subject = fileName,
            bodyText = text.trim(),
            pageCount = pageCount.coerceAtLeast(1),
            sourceLabel = sourceLabel
        )
    }

    fun parseSharedOrPastedText(
        text: String,
        sharedSubject: String? = null,
        sharedSender: String? = null,
        sourceLabel: String = "Pasted email"
    ): ParsedIncomingItem {
        val raw = buildString {
            if (!sharedSender.isNullOrBlank() && !text.contains("From:", ignoreCase = true)) {
                appendLine("From: $sharedSender")
            }
            if (!sharedSubject.isNullOrBlank() && !text.contains("Subject:", ignoreCase = true)) {
                appendLine("Subject: $sharedSubject")
            }
            if (isNotEmpty()) appendLine()
            append(text)
        }
        val bytes = raw.toByteArray(Charsets.UTF_8)
        val sha512 = Sha512.hash(bytes)
        val parsed = parseEmailLikeText(
            text = raw,
            fileName = buildSafeFileName(sharedSubject ?: "shared_email", "eml"),
            mimeType = "text/plain",
            rawBytes = bytes,
            sha512 = sha512,
            pageCount = 1,
            sourceLabel = sourceLabel
        )
        return parsed.copy(
            kind = IncomingItemKind.EMAIL,
            subject = parsed.subject.ifBlank { sharedSubject.orEmpty() },
            sender = parsed.sender.ifBlank { sharedSender.orEmpty() }
        )
    }

    internal fun parseEml(
        rawText: String,
        fileName: String,
        mimeType: String,
        rawBytes: ByteArray,
        sha512: String,
        sourceLabel: String
    ): ParsedIncomingItem {
        val normalised = rawText.replace("\r\n", "\n").replace("\r", "\n")
        val splitIdx = normalised.indexOf("\n\n")
        val headerBlock = if (splitIdx >= 0) normalised.substring(0, splitIdx) else normalised
        val bodyBlock = if (splitIdx >= 0) normalised.substring(splitIdx + 2) else ""

        val headers = parseHeaders(headerBlock)
        val contentType = headers["content-type"].orEmpty()
        val transferEncoding = headers["content-transfer-encoding"].orEmpty().lowercase()

        val attachments = mutableListOf<String>()
        val extractedBody = if (contentType.contains("multipart/", ignoreCase = true)) {
            val boundary = extractParam(contentType, "boundary")
            if (boundary.isNullOrBlank()) {
                decodeBody(bodyBlock, transferEncoding)
            } else {
                extractMultipartBody(bodyBlock, boundary, attachments)
            }
        } else {
            val decoded = decodeBody(bodyBlock, transferEncoding)
            if (contentType.contains("text/html", ignoreCase = true)) stripHtml(decoded) else decoded
        }

        return ParsedIncomingItem(
            fileName = fileName.ifBlank { "email.eml" },
            mimeType = mimeType,
            kind = IncomingItemKind.EMAIL,
            rawBytes = rawBytes,
            sha512 = sha512,
            sender = decodeRfc2047(headers["from"].orEmpty()),
            recipient = decodeRfc2047(headers["to"].orEmpty()),
            cc = decodeRfc2047(headers["cc"].orEmpty()),
            date = headers["date"].orEmpty().trim(),
            subject = decodeRfc2047(headers["subject"].orEmpty()),
            bodyText = extractedBody.trim(),
            attachments = attachments.distinct(),
            pageCount = 1,
            sourceLabel = sourceLabel
        )
    }

    internal fun parseMsg(
        fileName: String,
        mimeType: String,
        rawBytes: ByteArray,
        sha512: String,
        sourceLabel: String
    ): ParsedIncomingItem {
        val props = runCatching { extractOle2MsgProperties(rawBytes) }.getOrDefault(emptyMap())
        val transportHeaders = props["007D"]?.let { parseHeaders(it.replace("\r\n", "\n")) }.orEmpty()

        val senderName = props["0C1A"].orEmpty().trim()
        val senderEmail = props["0C1F"].orEmpty().trim()
        val sender = when {
            senderName.isNotBlank() && senderEmail.isNotBlank() && !senderName.contains(senderEmail, ignoreCase = true) ->
                "$senderName <$senderEmail>"
            senderEmail.isNotBlank() -> senderEmail
            senderName.isNotBlank() -> senderName
            else -> decodeRfc2047(transportHeaders["from"].orEmpty())
        }
        val recipient = props["0E04"].orEmpty().trim()
            .ifBlank { decodeRfc2047(transportHeaders["to"].orEmpty()) }
        val cc = props["0E03"].orEmpty().trim()
            .ifBlank { decodeRfc2047(transportHeaders["cc"].orEmpty()) }
        val subject = props["0037"].orEmpty().trim()
            .ifBlank { decodeRfc2047(transportHeaders["subject"].orEmpty()) }
        val date = transportHeaders["date"].orEmpty().trim()
        val body = props["1000"].orEmpty().trim()
            .ifBlank { props["1013"]?.let(::stripHtml).orEmpty().trim() }
            .ifBlank {
                "Outlook .msg file loaded ($fileName). Standard MAPI text streams were not readable; " +
                    "export as .eml or .pdf from your mail client for full text extraction."
            }
        val attachments = props.entries
            .filter { it.key.startsWith("ATT:") }
            .map { it.value.trim() }
            .filter { it.isNotBlank() }
            .distinct()

        return ParsedIncomingItem(
            fileName = fileName.ifBlank { "message.msg" },
            mimeType = mimeType,
            kind = IncomingItemKind.EMAIL,
            rawBytes = rawBytes,
            sha512 = sha512,
            sender = sender,
            recipient = recipient,
            cc = cc,
            date = date,
            subject = subject.ifBlank { fileName },
            bodyText = body,
            attachments = attachments,
            pageCount = 1,
            sourceLabel = sourceLabel
        )
    }

    private fun parseEmailLikeText(
        text: String,
        fileName: String,
        mimeType: String,
        rawBytes: ByteArray,
        sha512: String,
        pageCount: Int,
        sourceLabel: String
    ): ParsedIncomingItem {
        val lines = text.replace("\r\n", "\n").replace("\r", "\n").lines()
        var sender = ""
        var recipient = ""
        var cc = ""
        var date = ""
        var subject = ""
        val attachments = mutableListOf<String>()
        val bodyLines = mutableListOf<String>()
        var inHeaders = true

        for (line in lines) {
            val trimmed = line.trim()
            if (inHeaders) {
                when {
                    trimmed.isEmpty() && (sender.isNotEmpty() || subject.isNotEmpty() || recipient.isNotEmpty()) -> {
                        inHeaders = false
                    }
                    trimmed.startsWith("From:", ignoreCase = true) && sender.isEmpty() ->
                        sender = trimmed.substringAfter(":").trim()
                    trimmed.startsWith("To:", ignoreCase = true) && recipient.isEmpty() ->
                        recipient = trimmed.substringAfter(":").trim()
                    trimmed.startsWith("Cc:", ignoreCase = true) && cc.isEmpty() ->
                        cc = trimmed.substringAfter(":").trim()
                    (trimmed.startsWith("Date:", ignoreCase = true) || trimmed.startsWith("Sent:", ignoreCase = true)) && date.isEmpty() ->
                        date = trimmed.substringAfter(":").trim()
                    trimmed.startsWith("Subject:", ignoreCase = true) && subject.isEmpty() ->
                        subject = trimmed.substringAfter(":").trim()
                    trimmed.startsWith("Attachments:", ignoreCase = true) -> {
                        trimmed.substringAfter(":").split(",", ";")
                            .map { it.trim() }
                            .filter { it.isNotBlank() }
                            .forEach { attachments += it }
                    }
                    else -> {
                        if (sender.isNotEmpty() || subject.isNotEmpty() || recipient.isNotEmpty()) {
                            inHeaders = false
                        }
                        bodyLines += line
                    }
                }
            } else {
                bodyLines += line
            }
        }

        val cleanBody = bodyLines.joinToString("\n").trim().ifBlank { text.trim() }
        return ParsedIncomingItem(
            fileName = fileName.ifBlank { "email.txt" },
            mimeType = mimeType,
            kind = IncomingItemKind.EMAIL,
            rawBytes = rawBytes,
            sha512 = sha512,
            sender = decodeRfc2047(sender),
            recipient = decodeRfc2047(recipient),
            cc = decodeRfc2047(cc),
            date = date,
            subject = decodeRfc2047(subject),
            bodyText = cleanBody,
            attachments = attachments.distinct(),
            pageCount = pageCount.coerceAtLeast(1),
            sourceLabel = sourceLabel
        )
    }

    private fun looksLikeEmailText(text: String): Boolean {
        if (text.isBlank()) return false
        val head = text.take(1500)
        var hits = 0
        if (Regex("(?m)^From:\\s+.+", RegexOption.IGNORE_CASE).containsMatchIn(head)) hits++
        if (Regex("(?m)^To:\\s+.+", RegexOption.IGNORE_CASE).containsMatchIn(head)) hits++
        if (Regex("(?m)^Subject:\\s+.+", RegexOption.IGNORE_CASE).containsMatchIn(head)) hits++
        if (Regex("(?m)^(Date|Sent):\\s+.+", RegexOption.IGNORE_CASE).containsMatchIn(head)) hits++
        return hits >= 2
    }

    private fun isLikelyText(lowerName: String, lowerMime: String): Boolean =
        lowerMime.startsWith("text/") ||
            lowerName.endsWith(".txt") ||
            lowerName.endsWith(".md") ||
            lowerName.endsWith(".csv") ||
            lowerName.endsWith(".json") ||
            lowerName.endsWith(".log")

    private fun parseHeaders(headerBlock: String): Map<String, String> {
        val result = linkedMapOf<String, String>()
        var currentKey: String? = null
        for (rawLine in headerBlock.lines()) {
            if (rawLine.startsWith(" ") || rawLine.startsWith("\t")) {
                if (currentKey != null) {
                    result[currentKey] = (result[currentKey].orEmpty() + " " + rawLine.trim()).trim()
                }
            } else {
                val colon = rawLine.indexOf(':')
                if (colon > 0) {
                    val key = rawLine.substring(0, colon).trim().lowercase()
                    val value = rawLine.substring(colon + 1).trim()
                    currentKey = key
                    if (key !in result) result[key] = value
                }
            }
        }
        return result
    }

    private fun extractMultipartBody(
        bodyBlock: String,
        boundary: String,
        attachments: MutableList<String>
    ): String {
        val delimiter = "--$boundary"
        val parts = bodyBlock.split(delimiter)
        var plainText: String? = null
        var htmlText: String? = null

        for (rawPart in parts) {
            val part = rawPart.trimStart('\n', '\r')
            if (part.isBlank() || part.startsWith("--")) continue
            val splitIdx = part.indexOf("\n\n")
            if (splitIdx < 0) continue
            val partHeaders = parseHeaders(part.substring(0, splitIdx))
            val partBody = part.substring(splitIdx + 2).trimEnd('\n', '\r')
            val ct = partHeaders["content-type"].orEmpty()
            val cd = partHeaders["content-disposition"].orEmpty()
            val enc = partHeaders["content-transfer-encoding"].orEmpty().lowercase()

            val fileName = extractParam(cd, "filename") ?: extractParam(ct, "name")
            if (cd.contains("attachment", ignoreCase = true) || (!fileName.isNullOrBlank() && !ct.contains("text/plain", ignoreCase = true))) {
                attachments += decodeRfc2047(fileName ?: "attachment")
                continue
            }
            if (ct.contains("multipart/", ignoreCase = true)) {
                val nestedBoundary = extractParam(ct, "boundary")
                if (!nestedBoundary.isNullOrBlank()) {
                    val nested = extractMultipartBody(partBody, nestedBoundary, attachments)
                    if (plainText.isNullOrBlank() && nested.isNotBlank()) plainText = nested
                }
                continue
            }
            val decoded = decodeBody(partBody, enc)
            when {
                ct.isBlank() || ct.contains("text/plain", ignoreCase = true) -> {
                    if (plainText.isNullOrBlank()) plainText = decoded
                }
                ct.contains("text/html", ignoreCase = true) -> {
                    if (htmlText.isNullOrBlank()) htmlText = stripHtml(decoded)
                }
            }
        }
        return plainText?.takeIf { it.isNotBlank() } ?: htmlText.orEmpty()
    }

    private fun extractParam(headerValue: String, paramName: String): String? {
        val regex = Regex("(?i)\\b" + Regex.escape(paramName) + "\\s*=\\s*(?:\"([^\"]+)\"|([^;\\s]+))")
        val m = regex.find(headerValue) ?: return null
        return (m.groupValues[1].ifBlank { m.groupValues[2] }).trim()
    }

    private fun decodeBody(body: String, encoding: String): String = when {
        encoding.contains("base64") -> runCatching {
            val cleaned = body.replace(Regex("\\s+"), "")
            String(Base64.getMimeDecoder().decode(cleaned), Charsets.UTF_8)
        }.getOrDefault(body)
        encoding.contains("quoted-printable") -> decodeQuotedPrintable(body)
        else -> body
    }

    private fun decodeQuotedPrintable(input: String): String {
        val unfolded = input.replace("=\n", "")
        val out = ArrayList<Byte>(unfolded.length)
        var i = 0
        while (i < unfolded.length) {
            val c = unfolded[i]
            if (c == '=' && i + 2 < unfolded.length) {
                val hex = unfolded.substring(i + 1, i + 3)
                val b = hex.toIntOrNull(16)
                if (b != null) {
                    out += b.toByte()
                    i += 3
                    continue
                }
            }
            for (b in c.toString().toByteArray(Charsets.UTF_8)) out += b
            i++
        }
        return String(out.toByteArray(), Charsets.UTF_8)
    }

    internal fun decodeRfc2047(value: String): String {
        if (!value.contains("=?")) return value.trim()
        return RFC2047_REGEX.replace(value) { m ->
            val charsetName = m.groupValues[1]
            val enc = m.groupValues[2].uppercase()
            val payload = m.groupValues[3]
            val charset = runCatching { Charset.forName(charsetName) }.getOrDefault(Charsets.UTF_8)
            runCatching {
                when (enc) {
                    "B" -> String(Base64.getDecoder().decode(payload), charset)
                    "Q" -> decodeQuotedPrintable(payload.replace('_', ' '))
                    else -> payload
                }
            }.getOrDefault(payload)
        }.trim()
    }

    private fun stripHtml(html: String): String = html
        .replace(Regex("(?is)<(script|style)[^>]*>.*?</\\1>"), " ")
        .replace(Regex("(?i)<br\\s*/?>|</p>|</div>|</tr>|</li>"), "\n")
        .replace(Regex("<[^>]+>"), " ")
        .replace("&nbsp;", " ")
        .replace("&amp;", "&")
        .replace("&lt;", "<")
        .replace("&gt;", ">")
        .replace("&quot;", "\"")
        .replace("&#39;", "'")
        .replace(Regex("[ \t]+"), " ")
        .replace(Regex("\n{3,}"), "\n\n")
        .trim()

    private fun isOle2(bytes: ByteArray): Boolean =
        bytes.size >= OLE2_MAGIC.size && bytes.copyOfRange(0, OLE2_MAGIC.size).contentEquals(OLE2_MAGIC)

    private fun extractOle2MsgProperties(bytes: ByteArray): Map<String, String> {
        if (!isOle2(bytes) || bytes.size < 512) return emptyMap()
        val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        val sectorShift = buf.getShort(30).toInt() and 0xFFFF
        val sectorSize = 1 shl sectorShift
        val miniSectorShift = buf.getShort(32).toInt() and 0xFFFF
        val miniSectorSize = 1 shl miniSectorShift
        val firstDirSector = buf.getInt(48)
        val miniStreamCutoff = buf.getInt(56)
        val firstMiniFatSector = buf.getInt(60)
        if (sectorSize < 512 || sectorSize > 65536) return emptyMap()

        fun sectorOffset(sector: Int): Int = (sector + 1) * sectorSize

        val fat = mutableListOf<Int>()
        for (i in 0 until 109) {
            val fatSector = buf.getInt(76 + i * 4)
            if (fatSector < 0) break
            val off = sectorOffset(fatSector)
            if (off + sectorSize > bytes.size) break
            for (j in 0 until sectorSize / 4) {
                fat += buf.getInt(off + j * 4)
            }
        }
        if (fat.isEmpty()) return emptyMap()

        fun readChain(startSector: Int, maxLen: Int): ByteArray {
            val out = java.io.ByteArrayOutputStream()
            var sec = startSector
            val visited = HashSet<Int>()
            while (sec >= 0 && sec < fat.size && visited.add(sec) && out.size() < maxLen) {
                val off = sectorOffset(sec)
                if (off < 0 || off + sectorSize > bytes.size) break
                val take = minOf(sectorSize, maxLen - out.size())
                out.write(bytes, off, take)
                sec = fat[sec]
            }
            return out.toByteArray()
        }

        val dirBytes = readChain(firstDirSector, bytes.size)
        val miniFat = mutableListOf<Int>()
        if (firstMiniFatSector >= 0) {
            val mfBytes = readChain(firstMiniFatSector, bytes.size)
            val mfBuf = ByteBuffer.wrap(mfBytes).order(ByteOrder.LITTLE_ENDIAN)
            for (i in 0 until mfBytes.size / 4) miniFat += mfBuf.getInt(i * 4)
        }

        var miniStream = ByteArray(0)
        if (dirBytes.size >= 128) {
            val dBuf = ByteBuffer.wrap(dirBytes).order(ByteOrder.LITTLE_ENDIAN)
            val rootStart = dBuf.getInt(116)
            val rootSize = dBuf.getInt(120).coerceAtMost(bytes.size)
            if (rootStart >= 0 && rootSize > 0) {
                miniStream = readChain(rootStart, rootSize)
            }
        }

        fun readMiniChain(startSector: Int, size: Int): ByteArray {
            val out = java.io.ByteArrayOutputStream()
            var sec = startSector
            val visited = HashSet<Int>()
            while (sec >= 0 && sec < miniFat.size && visited.add(sec) && out.size() < size) {
                val off = sec * miniSectorSize
                if (off < 0 || off + miniSectorSize > miniStream.size) break
                val take = minOf(miniSectorSize, size - out.size())
                out.write(miniStream, off, take)
                sec = miniFat[sec]
            }
            return out.toByteArray()
        }

        val props = linkedMapOf<String, String>()
        var attIdx = 0
        val entryCount = dirBytes.size / 128
        for (i in 0 until entryCount) {
            val base = i * 128
            val objType = dirBytes[base + 66].toInt() and 0xFF
            if (objType != 2) continue
            val nameLen = ByteBuffer.wrap(dirBytes, base + 64, 2).order(ByteOrder.LITTLE_ENDIAN).short.toInt() and 0xFFFF
            if (nameLen < 2 || nameLen > 64) continue
            val name = String(dirBytes, base, (nameLen - 2).coerceAtLeast(0), Charsets.UTF_16LE)
            if (!name.startsWith("__substg1.0_")) continue
            val code = name.removePrefix("__substg1.0_").uppercase()
            if (code.length < 8) continue
            val propTag = code.substring(0, 4)
            val propType = code.substring(4, 8)
            if (propType != "001F" && propType != "001E") continue

            val startSec = ByteBuffer.wrap(dirBytes, base + 116, 4).order(ByteOrder.LITTLE_ENDIAN).int
            val size = ByteBuffer.wrap(dirBytes, base + 120, 4).order(ByteOrder.LITTLE_ENDIAN).int
            if (size <= 0 || size > 5_000_000) continue
            val data = if (size < miniStreamCutoff && miniStream.isNotEmpty()) {
                readMiniChain(startSec, size)
            } else {
                readChain(startSec, size)
            }
            val decoded = if (propType == "001F") {
                String(data, Charsets.UTF_16LE).trimEnd('\u0000')
            } else {
                String(data, Charsets.ISO_8859_1).trimEnd('\u0000')
            }
            when (propTag) {
                "3707", "3704" -> props["ATT:" + (attIdx++)] = decoded
                else -> if (propTag !in props) props[propTag] = decoded
            }
        }
        return props
    }

    private fun buildSafeFileName(title: String, ext: String): String {
        val slug = title.lowercase()
            .replace(Regex("[^a-z0-9]+"), "_")
            .trim('_')
            .take(40)
            .ifBlank { "incoming_email" }
        return "$slug.$ext"
    }
}
