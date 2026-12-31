package com.verumomnis.forensic.seal

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import com.tom_roush.pdfbox.pdmodel.graphics.image.JPEGFactory
import com.tom_roush.pdfbox.pdmodel.graphics.image.LosslessFactory
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.time.Instant
import java.util.Base64
import java.util.concurrent.TimeUnit
import java.util.zip.ZipInputStream

/**
 * Seals audio and video as unchanged files, matching the website voice-note batch.
 * The original bytes are the evidence. Each file gets its own certificate and .ots
 * receipt over SHA-256 of those exact bytes.
 */
object AudioSeal {
    data class Item(
        val name: String,
        val bytes: ByteArray,
        val sha512: String,
        val sha256: String,
        val sealId: String,
        val certificate: ByteArray,
        val privateCertificate: ByteArray,
        val ots: ByteArray?,
        val otsAccepted: Boolean,
        val transcript: String? = null,
        val transcriptNote: String? = null,
        val manifestLine: String? = null,
        val manifestSender: String? = null,
        val manifestTime: String? = null
    )

    fun sealOne(context: Context, name: String, bytes: ByteArray, sealedAtMs: Long, anchor: Boolean = true): Item {
        val sha512 = SealHasher.sha512Hex(bytes)
        val sha256 = SealHasher.sha256Hex(bytes)
        val sealId = "VO-" + sha512.take(12).uppercase()
        val ots = if (anchor) OpenTimestampsClient.submitDeliveredFile(bytes) else null
        val proof = (ots as? OpenTimestampsClient.OtsResult.Success)?.proof?.takeIf { it.isNotEmpty() }
        val cert = audioCertificate(name, sealId, sha512, sha256, sealedAtMs, proof != null, privateRecord = false)
        val priv = audioCertificate(name, sealId, sha512, sha256, sealedAtMs, proof != null, privateRecord = true)
        return Item(name, bytes, sha512, sha256, sealId, cert, priv, proof, proof != null)
    }


    private fun audioCertificate(
        name: String,
        sealId: String,
        sha512: String,
        sha256: String,
        sealedAtMs: Long,
        otsAccepted: Boolean,
        privateRecord: Boolean
    ): ByteArray {
        PDDocument().use { doc ->
            val page = PDPage(PDRectangle.A4)
            doc.addPage(page)
            PDPageContentStream(doc, page).use { cs ->
                cs.setNonStrokingColor(0.016f, 0.051f, 0.106f)
                cs.addRect(0f, 0f, page.mediaBox.width, page.mediaBox.height)
                cs.fill()
                var y = 780f
                fun line(text: String, size: Float, bold: Boolean, r: Float, g: Float, b: Float) {
                    cs.beginText()
                    cs.setFont(if (bold) PDType1Font.HELVETICA_BOLD else PDType1Font.HELVETICA, size)
                    cs.setNonStrokingColor(r, g, b)
                    cs.newLineAtOffset(42f, y)
                    cs.showText(text.map { if (it.code in 32..126) it else '?' }.joinToString("").take(96))
                    cs.endText()
                    y -= size + 6f
                }
                line(if (privateRecord) "PERSONAL RECORD  ·  DO NOT SHARE" else "VERUM OMNIS  ·  SHAREABLE RECORD", 8f, false, 0.831f, 0.659f, 0.263f)
                y -= 8f
                line(if (privateRecord) "Private Certificate" else "Seal Certificate", 22f, true, 0.973f, 0.976f, 0.980f)
                y -= 10f
                fun row(label: String, value: String) {
                    line(label.uppercase(), 8f, false, 0.290f, 0.494f, 0.780f)
                    wrapWords(value, 78).forEach { line(it, 10f, false, 0.835f, 0.847f, 0.867f) }
                    y -= 8f
                }
                row("Recording", name)
                row("Seal ID", sealId)
                row("Sealed", java.time.Instant.ofEpochMilli(sealedAtMs).toString())
                row("SHA-512 of the unchanged file", sha512)
                row("SHA-256 of the unchanged file", sha256)
                row("OpenTimestamps", if (otsAccepted) "Calendar accepted the digest of the exact file." else "Not timestamped: no calendar could be reached.")
                row("Verify", SealMetadataCodec.VERIFY_BASE_URL)
                row("Scope", "The audio bytes are the evidence and were not modified. Verum Omnis never accuses or issues verdicts.")
                line("Check this seal at verumglobal.foundation/verify.html.", 8f, false, 0.831f, 0.659f, 0.263f)
            }
            doc.documentInformation.title = if (privateRecord) "Private Certificate" else "Seal Certificate"
            doc.documentInformation.subject = (if (privateRecord) "PRIVATE-CERT|" else "SEAL-CERT|") + sha512 + "|" + sealId
            return ByteArrayOutputStream().also { doc.save(it) }.toByteArray()
        }
    }

    fun reportPdf(context: Context, items: List<Item>, generatedAt: Instant): ByteArray {
        val raw = reportBody(items, generatedAt)
        return DocumentSealer.sealWithBundledWatermark(
            context,
            raw,
            DocumentSealer.SealOptions(
                timestampMs = generatedAt.toEpochMilli(),
                anchorToBlockchain = false,
                originalName = "voice-note-evidence-report.pdf"
            )
        ).sealedPdf
    }

    private fun reportBody(items: List<Item>, generatedAt: Instant): ByteArray {
        PDDocument().use { doc ->
            var page = PDPage(PDRectangle.A4)
            doc.addPage(page)
            var cs = PDPageContentStream(doc, page)
            var y = 780f
            fun line(text: String, size: Float = 10f, bold: Boolean = false) {
                if (y < 56f) {
                    cs.close()
                    page = PDPage(PDRectangle.A4)
                    doc.addPage(page)
                    cs = PDPageContentStream(doc, page)
                    y = 780f
                }
                cs.beginText()
                cs.setFont(if (bold) PDType1Font.HELVETICA_BOLD else PDType1Font.HELVETICA, size)
                cs.newLineAtOffset(42f, y)
                cs.showText(text.replace(Regex("[^\\x20-\\x7e]"), "?").take(105))
                cs.endText()
                y -= size + 5f
            }
            line("Voice-Note Evidence Report", 20f, true)
            line("Generated " + generatedAt.toString())
            line("The audio bytes are the evidence and were not modified.")
            line("A machine transcript is a reading aid, not evidence. Check quoted words against the sealed audio.")
            line("Verum Omnis never accuses or issues verdicts.")
            y -= 8f
            items.forEachIndexed { index, item ->
                line((index + 1).toString() + ". " + item.name, 12f, true)
                line("Seal ID: " + item.sealId)
                line("SHA-512: " + item.sha512.take(64))
                line(item.sha512.drop(64))
                line("SHA-256 of the exact file: " + item.sha256)
                line(if (item.otsAccepted) "OpenTimestamps: calendar accepted the digest." else "OpenTimestamps: not timestamped.")
                if (!item.manifestLine.isNullOrBlank()) {
                    line("Chat export line:")
                    wrapWords(item.manifestLine, 100).forEach { line(it, 9f) }
                    if (!item.manifestSender.isNullOrBlank()) {
                        val whenText = if (item.manifestTime.isNullOrBlank()) "" else " at " + item.manifestTime
                        line("As recorded in the chat export: sent by " + item.manifestSender + whenText + ".", 9f)
                    }
                }
                if (!item.transcript.isNullOrBlank()) {
                    line("Machine transcript:")
                    item.transcript.split('\n').forEach { part -> wrapWords(part, 100).forEach { line(it, 9f) } }
                } else if (!item.transcriptNote.isNullOrBlank()) {
                    wrapWords(item.transcriptNote, 100).forEach { line(it) }
                }
                y -= 6f
            }
            cs.close()
            return ByteArrayOutputStream().also { doc.save(it) }.toByteArray()
        }
    }

    private val http = OkHttpClient.Builder().connectTimeout(30, TimeUnit.SECONDS).readTimeout(90, TimeUnit.SECONDS).build()

    /** Website Cloudflare transcription. Audio leaves the device only when the caller asks. */
    fun transcribe(bytes: ByteArray, name: String): Pair<String?, String> {
        if (bytes.size > 6 * 1024 * 1024) {
            return null to "not transcribed — it is over 6 MB. The sealed audio is unaffected."
        }
        val body = JSONObject()
            .put("audio", Base64.getEncoder().encodeToString(bytes))
            .put("name", name)
            .toString()
        val request = Request.Builder()
            .url("https://verumglobal.foundation/api/v1/ai/transcribe")
            .post(body.toRequestBody("application/json".toMediaType()))
            .build()
        return try {
            http.newCall(request).execute().use { response ->
                val raw = response.body?.string().orEmpty()
                val json = runCatching { JSONObject(raw) }.getOrNull()
                if (response.isSuccessful && json?.optBoolean("machineGenerated") == true && json.optString("text").isNotBlank()) {
                    json.optString("text") to "Machine transcript - a reading aid, not evidence."
                } else if (response.code == 429) {
                    null to "transcription unavailable (hourly limit reached). The sealed audio is unaffected."
                } else {
                    null to "transcription unavailable (" + (json?.optString("error") ?: ("HTTP " + response.code)) + "). The sealed audio is unaffected."
                }
            }
        } catch (e: Exception) {
            null to "transcription failed (" + (e.message ?: "network error") + "). The sealed audio is unaffected."
        }
    }

    fun photoToPdf(name: String, bytes: ByteArray): ByteArray {
        val png = bytes.size > 8 && bytes[0] == 0x89.toByte() && bytes[1] == 0x50.toByte()
        val jpg = bytes.size > 3 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xD8.toByte()
        require(png || jpg) { "Only PNG and JPEG pictures can be sealed." }
        val sha = SealHasher.sha512Hex(bytes)
        val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: error("The picture could not be read.")
        PDDocument().use { doc ->
            val image = if (jpg) JPEGFactory.createFromByteArray(doc, bytes) else LosslessFactory.createFromImage(doc, bitmap)
            val margin = 18f
            val caption = 30f
            val pageW = 595.28f
            val maxW = pageW - 2 * margin
            val maxH = 841.89f - 2 * margin - caption
            val scale = minOf(maxW / bitmap.width, maxH / bitmap.height)
            val dw = bitmap.width * scale
            val dh = bitmap.height * scale
            val pageH = dh + 2 * margin + caption
            val page = PDPage(PDRectangle(pageW, pageH))
            doc.addPage(page)
            PDPageContentStream(doc, page).use { cs ->
                cs.drawImage(image, (pageW - dw) / 2f, margin + caption, dw, dh)
                cs.beginText()
                cs.setFont(PDType1Font.HELVETICA, 7f)
                cs.newLineAtOffset(margin, margin + 13f)
                cs.showText(("Photo: " + name + " (" + bytes.size + " bytes)").replace(Regex("[^\\x20-\\x7e]"), "?").take(90))
                cs.endText()
                cs.beginText()
                cs.setFont(PDType1Font.COURIER, 5.6f)
                cs.newLineAtOffset(margin, margin + 3f)
                cs.showText("Original file SHA-512: $sha")
                cs.endText()
            }
            doc.documentInformation.title = "Photo " + name
            doc.documentInformation.subject = "Original file SHA-512 $sha"
            bitmap.recycle()
            return ByteArrayOutputStream().also { doc.save(it) }.toByteArray()
        }
    }

    data class Unpacked(val name: String, val bytes: ByteArray)

    fun unpackZip(bytes: ByteArray): List<Unpacked> {
        val out = mutableListOf<Unpacked>()
        ZipInputStream(ByteArrayInputStream(bytes)).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                if (entry.isDirectory) continue
                val name = entry.name.substringAfterLast('/').substringAfterLast('\\')
                if (name.isBlank() || name.startsWith(".")) continue
                val data = zip.readBytes()
                if (data.isNotEmpty()) out += Unpacked(name, data)
                if (out.size >= 40) break
            }
        }
        return out
    }

    fun isAudioOrVideo(name: String): Boolean {
        val n = name.lowercase()
        return listOf(".opus", ".ogg", ".oga", ".m4a", ".aac", ".mp3", ".wav", ".amr", ".3gp", ".mp4", ".mov", ".m4v", ".webm", ".mkv", ".avi").any { n.endsWith(it) }
    }

    fun isPhoto(name: String): Boolean {
        val n = name.lowercase()
        return n.endsWith(".png") || n.endsWith(".jpg") || n.endsWith(".jpeg")
    }

    data class ManifestHit(val line: String, val sender: String?, val time: String?)

    fun manifestLineFor(manifestText: String?, audioFileName: String): ManifestHit? {
        if (manifestText.isNullOrBlank() || audioFileName.isBlank()) return null
        val stem = audioFileName.substringBeforeLast('.')
        for (line in manifestText.split(Regex("\\r?\\n"))) {
            if (line.contains(audioFileName) || (stem.length >= 8 && line.contains(stem))) {
                val parsed = parseWaLine(line)
                return ManifestHit(line.trim(), parsed?.second, parsed?.first)
            }
        }
        return null
    }

    private fun parseWaLine(line: String): Pair<String, String>? {
        val t = line.trim()
        val bracket = Regex("^\\[([^\\]]+)\\]\\s+([^:]+):\\s*(.*)$").find(t)
        val dash = Regex("^(.+?)\\s[-–]\\s([^:]+):\\s*(.*)$").find(t)
        val m = bracket ?: dash ?: return null
        val sender = m.groupValues[2].trim()
        if (sender.isEmpty() || sender.length > 60 || sender.contains("attached", true) || sender.contains("omitted", true)) return null
        return m.groupValues[1].trim() to sender
    }

    fun wrapWords(text: String, maxChars: Int): List<String> {
        val words = text.split(Regex("\\s+")).filter { it.isNotEmpty() }
        val lines = mutableListOf<String>()
        var cur = ""
        for (word in words) {
            val cand = if (cur.isEmpty()) word else "$cur $word"
            if (cand.length > maxChars && cur.isNotEmpty()) {
                lines += cur
                cur = word
            } else cur = cand
        }
        if (cur.isNotEmpty()) lines += cur
        return lines.ifEmpty { listOf("") }
    }

    fun custodyPdf(context: Context, items: List<Item>, sealedAt: Instant, manifestName: String?): ByteArray {
        val body = PDDocument().use { doc ->
            val page = PDPage(PDRectangle.A4)
            doc.addPage(page)
            PDPageContentStream(doc, page).use { cs ->
                var y = 780f
                fun line(text: String, size: Float = 10f, bold: Boolean = false) {
                    cs.beginText()
                    cs.setFont(if (bold) PDType1Font.HELVETICA_BOLD else PDType1Font.HELVETICA, size)
                    cs.newLineAtOffset(42f, y)
                    cs.showText(text.map { if (it.code in 32..126) it else '?' }.joinToString("").take(100))
                    cs.endText()
                    y -= size + 5f
                }
                line("Audio custody log", 20f, true)
                line("Sealed " + sealedAt.toString())
                line("Each recording is listed with the hash of the unchanged file.")
                line("Verum Omnis never accuses or issues verdicts.")
                y -= 8f
                if (!manifestName.isNullOrBlank()) line("Chat export: " + manifestName)
                items.forEachIndexed { i, item ->
                    line((i + 1).toString() + ". " + item.name, 12f, true)
                    line("VO-CUSTODY|" + item.sha512 + "|sealed|" + sealedAt.toString() + "|" + item.sealId + "|GENESIS", 8f)
                    line("Seal ID: " + item.sealId)
                    y -= 4f
                }
            }
            ByteArrayOutputStream().also { doc.save(it) }.toByteArray()
        }
        return DocumentSealer.sealWithBundledWatermark(
            context, body,
            DocumentSealer.SealOptions(
                timestampMs = sealedAt.toEpochMilli(),
                anchorToBlockchain = false,
                originalName = "audio-custody-log.pdf"
            )
        ).sealedPdf
    }

    fun chatTextPdf(context: Context, name: String, text: String, sealedAt: Instant): ByteArray {
        val body = PDDocument().use { doc ->
            var page = PDPage(PDRectangle.A4)
            doc.addPage(page)
            var cs = PDPageContentStream(doc, page)
            var y = 780f
            fun line(t: String) {
                if (y < 56f) {
                    cs.close()
                    page = PDPage(PDRectangle.A4)
                    doc.addPage(page)
                    cs = PDPageContentStream(doc, page)
                    y = 780f
                }
                cs.beginText()
                cs.setFont(PDType1Font.HELVETICA, 9f)
                cs.newLineAtOffset(42f, y)
                cs.showText(t.map { if (it.code in 32..126) it else '?' }.joinToString("").take(105))
                cs.endText()
                y -= 13f
            }
            line("Chat export: " + name)
            line("Placed on sealed pages so it can travel with the voice-note bundle.")
            text.split(Regex("\\r?\\n")).forEach { raw ->
                wrapWords(raw.ifBlank { " " }, 100).forEach { line(it) }
            }
            cs.close()
            ByteArrayOutputStream().also { doc.save(it) }.toByteArray()
        }
        return DocumentSealer.sealWithBundledWatermark(
            context, body,
            DocumentSealer.SealOptions(timestampMs = sealedAt.toEpochMilli(), anchorToBlockchain = false, originalName = name)
        ).sealedPdf
    }

    private const val TC_RATE = 16000
    private const val TC_MAX_SECONDS = 1800
    private const val TC_CALLS = 20
    private const val TC_LIMIT = 6 * 1024 * 1024

    fun isVideo(name: String): Boolean {
        val n = name.lowercase()
        return listOf(".mp4", ".mov", ".m4v", ".webm", ".mkv", ".avi", ".3gp").any { n.endsWith(it) }
    }

    /** Transcribe after sealing. Long recordings are decoded and cut into timed pieces. */
    fun transcribeRecording(bytes: ByteArray, name: String): Pair<String?, String> {
        if (isVideo(name)) {
            return null to "not transcribed — video recordings are sealed as-is; transcription covers voice notes only"
        }
        val decoded = decodeMono16k(bytes)
        val duration = decoded?.let { it.size.toDouble() / TC_RATE }
        val big = bytes.size > TC_LIMIT
        if (big && decoded == null) {
            return null to "not transcribed — it is over 6 MB and this device could not open it to cut it into pieces. The sealed audio is unaffected."
        }
        if (duration != null && duration > TC_MAX_SECONDS) {
            return null to "not transcribed — it is over 30 minutes long. The sealed audio is unaffected."
        }
        val needsPieces = decoded != null && (big || (duration != null && duration > 65 && duration <= TC_MAX_SECONDS))
        if (!needsPieces) return transcribe(bytes, name)
        val pcm = decoded ?: return transcribe(bytes, name)
        var pieceSeconds = 60
        val dur = duration ?: 0.0
        for (len in listOf(60, 120, 170)) {
            val calls = Math.ceil(dur / (len - 10)).toInt().coerceAtLeast(1)
            if (calls <= TC_CALLS) { pieceSeconds = len; break }
            pieceSeconds = len
        }
        val cuts = cutsAtQuiet(pcm, pieceSeconds)
        val parts = mutableListOf<String>()
        var any = false
        var lastNote = "transcription unavailable. The sealed audio is unaffected."
        for (cut in cuts) {
            val wav = wavBytes(pcm, cut.first, cut.second)
            var got = transcribe(wav, name)
            if (got.first == null && got.second.contains("unavailable") && !got.second.contains("hourly")) {
                got = transcribe(wav, name)
            }
            val from = cut.first.toDouble() / TC_RATE
            val to = cut.second.toDouble() / TC_RATE
            if (!got.first.isNullOrBlank()) {
                any = true
                parts += clock(from) + " to " + clock(to) + ": " + got.first
            } else {
                lastNote = got.second
                parts += clock(from) + " to " + clock(to) + ": " + got.second
                if (got.second.contains("hourly")) break
            }
        }
        return if (any) parts.joinToString("\n") to "Machine transcript - a reading aid, not evidence."
        else null to lastNote
    }

    private fun clock(seconds: Double): String {
        val s = seconds.toInt().coerceAtLeast(0)
        val h = s / 3600
        val m = (s / 60) % 60
        val x = s % 60
        val mm = if (h > 0 && m < 10) "0$m" else "$m"
        val xx = if (x < 10) "0$x" else "$x"
        return if (h > 0) "$h:$mm:$xx" else "$mm:$xx"
    }

    private fun cutsAtQuiet(pcm: ShortArray, seconds: Int): List<Pair<Int, Int>> {
        val cuts = mutableListOf<Pair<Int, Int>>()
        var from = 0
        val len = seconds * TC_RATE
        val win = TC_RATE / 3
        val hop = TC_RATE / 10
        while (pcm.size - from > len + 15 * TC_RATE) {
            var best = Long.MAX_VALUE
            var at = from + len
            var i = from + len - 10 * TC_RATE
            while (i + win <= from + len) {
                var e = 0L
                var k = i
                while (k < i + win) {
                    val v = pcm[k].toLong()
                    e += v * v
                    k += 4
                }
                if (e < best) {
                    best = e
                    at = i + win / 2
                }
                i += hop
            }
            cuts += from to at
            from = at
        }
        cuts += from to pcm.size
        return cuts
    }

    private fun wavBytes(pcm: ShortArray, from: Int, to: Int): ByteArray {
        val n = (to - from).coerceAtLeast(0)
        val out = ByteArray(44 + n * 2)
        fun tag(o: Int, t: String) { for (i in 0 until 4) out[o + i] = t[i].code.toByte() }
        fun u32(o: Int, v: Int) {
            out[o] = (v and 0xff).toByte()
            out[o + 1] = ((v shr 8) and 0xff).toByte()
            out[o + 2] = ((v shr 16) and 0xff).toByte()
            out[o + 3] = ((v shr 24) and 0xff).toByte()
        }
        fun u16(o: Int, v: Int) {
            out[o] = (v and 0xff).toByte()
            out[o + 1] = ((v shr 8) and 0xff).toByte()
        }
        tag(0, "RIFF"); u32(4, 36 + n * 2); tag(8, "WAVE"); tag(12, "fmt ")
        u32(16, 16); u16(20, 1); u16(22, 1)
        u32(24, TC_RATE); u32(28, TC_RATE * 2); u16(32, 2); u16(34, 16)
        tag(36, "data"); u32(40, n * 2)
        for (i in 0 until n) {
            val s = pcm[from + i].toInt()
            out[44 + i * 2] = (s and 0xff).toByte()
            out[45 + i * 2] = ((s shr 8) and 0xff).toByte()
        }
        return out
    }

    private fun decodeMono16k(bytes: ByteArray): ShortArray? {
        val extractor = android.media.MediaExtractor()
        var codec: android.media.MediaCodec? = null
        return try {
            extractor.setDataSource(object : android.media.MediaDataSource() {
                override fun readAt(position: Long, buffer: ByteArray, offset: Int, size: Int): Int {
                    if (position < 0 || position >= bytes.size) return -1
                    val n = minOf(size, bytes.size - position.toInt())
                    System.arraycopy(bytes, position.toInt(), buffer, offset, n)
                    return n
                }
                override fun getSize(): Long = bytes.size.toLong()
                override fun close() {}
            })
            var track = -1
            var format: android.media.MediaFormat? = null
            for (i in 0 until extractor.trackCount) {
                val f = extractor.getTrackFormat(i)
                val mime = f.getString(android.media.MediaFormat.KEY_MIME).orEmpty()
                if (mime.startsWith("audio/")) { track = i; format = f; break }
            }
            if (track < 0 || format == null) return null
            extractor.selectTrack(track)
            val mime = format.getString(android.media.MediaFormat.KEY_MIME) ?: return null
            val decoder = android.media.MediaCodec.createDecoderByType(mime)
            codec = decoder
            decoder.configure(format, null, null, 0)
            decoder.start()
            val pcm = ArrayList<Short>(TC_RATE * 30)
            val info = android.media.MediaCodec.BufferInfo()
            var inputDone = false
            var outputDone = false
            var sampleRate = format.getInteger(android.media.MediaFormat.KEY_SAMPLE_RATE)
            var channels = format.getInteger(android.media.MediaFormat.KEY_CHANNEL_COUNT).coerceAtLeast(1)
            var loops = 0
            while (!outputDone && loops < 200000) {
                loops++
                if (!inputDone) {
                    val inIndex = decoder.dequeueInputBuffer(10_000)
                    if (inIndex >= 0) {
                        val buf = decoder.getInputBuffer(inIndex)!!
                        val sample = extractor.readSampleData(buf, 0)
                        if (sample < 0) {
                            decoder.queueInputBuffer(inIndex, 0, 0, 0, android.media.MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        } else {
                            decoder.queueInputBuffer(inIndex, 0, sample, extractor.sampleTime, 0)
                            extractor.advance()
                        }
                    }
                }
                val outIndex = decoder.dequeueOutputBuffer(info, 10_000)
                if (outIndex == android.media.MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    val of = decoder.outputFormat
                    if (of.containsKey(android.media.MediaFormat.KEY_SAMPLE_RATE)) sampleRate = of.getInteger(android.media.MediaFormat.KEY_SAMPLE_RATE)
                    if (of.containsKey(android.media.MediaFormat.KEY_CHANNEL_COUNT)) channels = of.getInteger(android.media.MediaFormat.KEY_CHANNEL_COUNT).coerceAtLeast(1)
                } else if (outIndex >= 0) {
                    val buf = decoder.getOutputBuffer(outIndex)
                    if (buf != null && info.size > 0) {
                        buf.position(info.offset)
                        buf.limit(info.offset + info.size)
                        val shorts = buf.order(java.nio.ByteOrder.LITTLE_ENDIAN).asShortBuffer()
                        val tmp = ShortArray(shorts.remaining())
                        shorts.get(tmp)
                        var i = 0
                        while (i + channels <= tmp.size) {
                            var sum = 0
                            for (c in 0 until channels) sum += tmp[i + c].toInt()
                            pcm.add((sum / channels).toShort())
                            i += channels
                        }
                    }
                    decoder.releaseOutputBuffer(outIndex, false)
                    if (info.flags and android.media.MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) outputDone = true
                }
            }
            if (pcm.isEmpty() || sampleRate <= 0) return null
            resample(pcm, sampleRate)
        } catch (_: Exception) {
            null
        } finally {
            runCatching { codec?.stop() }
            runCatching { codec?.release() }
            runCatching { extractor.release() }
        }
    }

    private fun resample(input: List<Short>, sampleRate: Int): ShortArray {
        if (sampleRate == TC_RATE) return input.toShortArray()
        val outLen = ((input.size.toLong() * TC_RATE) / sampleRate).toInt().coerceAtLeast(1)
        val out = ShortArray(outLen)
        for (i in 0 until outLen) {
            val src = i.toDouble() * sampleRate / TC_RATE
            val i0 = src.toInt().coerceIn(0, input.size - 1)
            val i1 = (i0 + 1).coerceAtMost(input.size - 1)
            val frac = src - i0
            val v = input[i0] * (1 - frac) + input[i1] * frac
            out[i] = v.toInt().coerceIn(-32768, 32767).toShort()
        }
        return out
    }

}
