package com.verumomnis.forensic.seal

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.content.FileProvider
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import com.verumomnis.forensic.model.OtsStatus
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.Base64

/**
 * Single app-wide export gate enforcing "nothing leaves the app unsealed".
 *
 * Every share, external open, email attachment, or retry bundle export must pass
 * through this gateway:
 *   1. Verifies the file is a genuine sealed PDF (VO-SEAL2 self-integrity or legacy seal)
 *      or a valid OpenTimestamps (.ots) receipt.
 *   2. Optionally wraps unsealed content (e.g., findings JSON, raw evidence) into a new
 *      VO-SEAL2 sealed PDF via [DocumentSealer] before staging.
 *   3. When [requireOtsAccepted] is true, holds sharing until an OpenTimestamps calendar
 *      has accepted the digest ([OtsStatus.PENDING] or [OtsStatus.CONFIRMED]).
 *   4. Stages approved files exclusively inside [SHARE_DIR_NAME] (cache/share-sealed/),
 *      the only export directory exposed by res/xml/file_paths.xml.
 */
object SealedExportGateway {

    const val SHARE_DIR_NAME = "share-sealed"
    private const val MAX_CACHE_AGE_MS = 24L * 60L * 60L * 1000L

    // OpenTimestamps binary header: 0x00 "OpenTimestamps" 0x00 0x00 "Proof" 0x00
    private val OTS_HEADER_PREFIX = byteArrayOf(
        0x00, 0x4f, 0x70, 0x65, 0x6e, 0x54, 0x69, 0x6d, 0x65, 0x73, 0x74, 0x61, 0x6d, 0x70, 0x73
    )

    private val PDF_MAGIC = "%PDF-".toByteArray(Charsets.US_ASCII)

    sealed class PdfSealCheck {
        data class SealedV2(val sealId: String) : PdfSealCheck()
        data class SealedLegacy(val sealId: String) : PdfSealCheck()
        data class Tampered(val reason: String) : PdfSealCheck()
        data class Unsealed(val reason: String) : PdfSealCheck()

        val isSealed: Boolean get() = this is SealedV2 || this is SealedLegacy
    }

    sealed class ExportDecision {
        data class Allowed(
            val stagedFile: File,
            val uri: Uri,
            val mimeType: String,
            val wrappedIntoSealedPdf: Boolean = false
        ) : ExportDecision()

        data class Held(
            val reason: String,
            val otsStatus: OtsStatus?
        ) : ExportDecision()

        data class Blocked(
            val reason: String
        ) : ExportDecision()
    }

    fun shareDirectory(context: Context): File =
        File(context.cacheDir, SHARE_DIR_NAME).apply { mkdirs() }

    /** Remove staged export copies older than 24 hours. */
    fun cleanExpired(context: Context, nowMs: Long = System.currentTimeMillis()): Int {
        val dir = File(context.cacheDir, SHARE_DIR_NAME)
        if (!dir.isDirectory) return 0
        var removed = 0
        dir.listFiles()?.forEach { file ->
            if (file.isFile && nowMs - file.lastModified() > MAX_CACHE_AGE_MS) {
                if (file.delete()) removed++
            }
        }
        return removed
    }

    /**
     * Check whether OpenTimestamps acceptance permits sharing.
     * Returns null when sharing is permitted, or a clear user-facing hold reason.
     */
    fun checkOtsGate(otsStatus: OtsStatus?, requireOtsAccepted: Boolean): String? {
        if (!requireOtsAccepted) return null
        return when (otsStatus) {
            OtsStatus.PENDING, OtsStatus.CONFIRMED -> null
            OtsStatus.OFFLINE ->
                "Sharing held: device was offline and the OpenTimestamps calendar has not yet accepted this report's digest. Retry anchoring when online."
            OtsStatus.FAILED ->
                "Sharing held: OpenTimestamps calendar submission failed. Retry anchoring before sharing."
            null ->
                "Sharing held: waiting for OpenTimestamps calendar to accept this report's digest."
        }
    }

    /** Verify that [pdfBytes] is a genuine, untampered Verum Omnis sealed PDF. */
    fun verifySealedPdf(pdfBytes: ByteArray): PdfSealCheck {
        if (pdfBytes.size < PDF_MAGIC.size || !pdfBytes.copyOfRange(0, PDF_MAGIC.size).contentEquals(PDF_MAGIC)) {
            return PdfSealCheck.Unsealed("File is not a PDF.")
        }
        val parsed = SealVerifier.parseSeal(pdfBytes)
        if (parsed != null) {
            if (parsed.scheme == "v2") {
                val integrity = SealV2IntegrityChecker.check(pdfBytes, parsed.sha512)
                return if (integrity.feasible && integrity.match) {
                    PdfSealCheck.SealedV2(parsed.sealId)
                } else {
                    PdfSealCheck.Tampered("VO-SEAL2 self-integrity check failed; the sealed PDF bytes do not match the embedded hash.")
                }
            }
            return PdfSealCheck.SealedLegacy(parsed.sealId)
        }
        // Fallback for legacy Android PdfDocument-rendered sealed reports (SealedPdfGenerator).
        val footer = SealVerifier.scanFooterSeal(pdfBytes)
        if (footer != null) {
            return PdfSealCheck.SealedLegacy(footer.sealId)
        }
        val ascii = String(pdfBytes, Charsets.ISO_8859_1)
        if (ascii.contains("VERUM OMNIS") && (ascii.contains("VO-") || ascii.contains("SHA-512"))) {
            return PdfSealCheck.SealedLegacy("VO-LEGACY")
        }
        return PdfSealCheck.Unsealed("No Verum Omnis seal metadata or footer was found in this PDF.")
    }

    /** True when [file] is a valid binary or base64-encoded OpenTimestamps (.ots) receipt. */
    fun isValidOtsProof(file: File): Boolean {
        if (!file.isFile || !file.canRead() || file.length() == 0L) return false
        val otsName = file.extension.equals("ots", ignoreCase = true) || file.name.endsWith(".ots.txt", ignoreCase = true)
        if (!otsName) return false
        val bytes = runCatching { file.readBytes() }.getOrNull() ?: return false
        if (hasOtsHeader(bytes)) return true
        val decoded = runCatching {
            Base64.getDecoder().decode(String(bytes, Charsets.US_ASCII).trim())
        }.getOrNull()
        return decoded != null && hasOtsHeader(decoded)
    }

    private fun hasOtsHeader(bytes: ByteArray): Boolean {
        if (bytes.size < OTS_HEADER_PREFIX.size) return false
        for (i in OTS_HEADER_PREFIX.indices) {
            if (bytes[i] != OTS_HEADER_PREFIX[i]) return false
        }
        return true
    }

    /**
     * Validate and stage [sourceFile] inside cache/share-sealed/ for export.
     *
     * Never exports raw unsealed files. When [wrapIfUnsealed] is true, an unsealed
     * file is first wrapped into a VO-SEAL2 sealed PDF via [DocumentSealer] and only
     * the sealed PDF is staged.
     */
    fun prepareForExport(
        context: Context,
        sourceFile: File,
        displayName: String? = null,
        otsStatus: OtsStatus? = null,
        requireOtsAccepted: Boolean = false,
        wrapIfUnsealed: Boolean = false,
        timestampMs: Long = System.currentTimeMillis()
    ): ExportDecision {
        val holdReason = checkOtsGate(otsStatus, requireOtsAccepted)
        if (holdReason != null) {
            return ExportDecision.Held(holdReason, otsStatus)
        }
        if (!sourceFile.isFile || !sourceFile.canRead() || sourceFile.length() <= 0L) {
            return ExportDecision.Blocked("The file is missing or unreadable.")
        }

        cleanExpired(context, timestampMs)
        val dir = shareDirectory(context)

        // 1. Valid OpenTimestamps (.ots) receipt paired with a sealed document.
        val otsTextCopy = sourceFile.name.endsWith(".ots.txt", ignoreCase = true)
        if (sourceFile.extension.equals("ots", ignoreCase = true) || otsTextCopy) {
            if (!isValidOtsProof(sourceFile)) {
                return ExportDecision.Blocked("The .ots file is not a valid OpenTimestamps proof.")
            }
            val stagedName = if (otsTextCopy) {
                safeFileName((displayName ?: sourceFile.name).removeSuffix(".txt"), "ots") + ".txt"
            } else safeFileName(displayName ?: sourceFile.name, "ots")
            val staged = stageBytes(dir, stagedName, sourceFile.readBytes())
            val uri = FileProvider.getUriForFile(context, context.packageName + ".fileprovider", staged)
            return ExportDecision.Allowed(staged, uri, if (otsTextCopy) "text/plain" else "application/vnd.opentimestamps.ots", wrappedIntoSealedPdf = false)
        }

        // 2. Existing PDF: verify seal integrity.
        val bytes = sourceFile.readBytes()
        if (sourceFile.extension.equals("pdf", ignoreCase = true)) {
            when (val check = verifySealedPdf(bytes)) {
                is PdfSealCheck.SealedV2, is PdfSealCheck.SealedLegacy -> {
                    val staged = stageBytes(dir, safeFileName(displayName ?: sourceFile.name, "pdf"), bytes)
                    val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", staged)
                    return ExportDecision.Allowed(staged, uri, "application/pdf", wrappedIntoSealedPdf = false)
                }
                is PdfSealCheck.Tampered -> {
                    return ExportDecision.Blocked(check.reason)
                }
                is PdfSealCheck.Unsealed -> {
                    if (!wrapIfUnsealed) {
                        return ExportDecision.Blocked("Nothing leaves the app unsealed: ${check.reason}")
                    }
                    val sealedPdf = sealExistingPdf(context, bytes, sourceFile.name, timestampMs)
                        ?: return ExportDecision.Blocked("Could not seal this PDF before export.")
                    val baseStem = (displayName ?: sourceFile.nameWithoutExtension).removeSuffix(".pdf")
                    val staged = stageBytes(dir, safeFileName("${baseStem}_sealed.pdf", "pdf"), sealedPdf)
                    val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", staged)
                    return ExportDecision.Allowed(staged, uri, "application/pdf", wrappedIntoSealedPdf = true)
                }
            }
        }

        // 3. Any other file (findings JSON, raw text, logs, etc.): never export raw.
        if (!wrapIfUnsealed) {
            return ExportDecision.Blocked("Nothing leaves the app unsealed. Only sealed PDFs and .ots timestamp proofs may be exported.")
        }

        val sealedPdf = wrapFileAsSealedPdf(context, sourceFile, timestampMs)
            ?: return ExportDecision.Blocked("Could not wrap '${sourceFile.name}' into a sealed PDF.")
        val baseStem = (displayName ?: sourceFile.nameWithoutExtension)
            .removeSuffix(".pdf")
            .removeSuffix(".json")
            .removeSuffix(".txt")
        val staged = stageBytes(dir, safeFileName("${baseStem}_sealed.pdf", "pdf"), sealedPdf)
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", staged)
        return ExportDecision.Allowed(staged, uri, "application/pdf", wrappedIntoSealedPdf = true)
    }

    /**
     * Render a text/JSON/binary artifact into a PDF and seal it with [DocumentSealer]
     * (VO-SEAL2, SHA-512, watermark, QR).
     */
    fun wrapFileAsSealedPdf(
        context: Context,
        sourceFile: File,
        timestampMs: Long = System.currentTimeMillis()
    ): ByteArray? {
        if (!sourceFile.isFile || !sourceFile.canRead() || sourceFile.length() <= 0L) return null
        val bytes = sourceFile.readBytes()
        if (bytes.size >= PDF_MAGIC.size && bytes.copyOfRange(0, PDF_MAGIC.size).contentEquals(PDF_MAGIC)) {
            return sealExistingPdf(context, bytes, sourceFile.name, timestampMs)
        }
        val sha512 = SealHasher.sha512Hex(bytes)
        val textExtensions = setOf("json", "txt", "md", "log", "csv", "xml")
        val body = if (sourceFile.extension.lowercase() in textExtensions) {
            val rawText = String(bytes, Charsets.UTF_8)
            buildString {
                appendLine("VERUM OMNIS — SEALED ARTIFACT WRAPPER")
                appendLine("Original filename: ${sourceFile.name}")
                appendLine("Original size: ${bytes.size} bytes")
                appendLine("Original SHA-512: $sha512")
                appendLine("=".repeat(68))
                appendLine()
                append(rawText)
            }
        } else {
            buildString {
                appendLine("VERUM OMNIS — SEALED EVIDENCE MANIFEST")
                appendLine("Original filename: ${sourceFile.name}")
                appendLine("Original size: ${bytes.size} bytes")
                appendLine("Original SHA-512: $sha512")
                appendLine()
                appendLine("This binary vault artifact was wrapped into a sealed Verum Omnis PDF record")
                appendLine("so that no unsealed file leaves the application.")
            }
        }
        return wrapTextAsSealedPdf(context, sourceFile.name, body, timestampMs)
    }

    /** Render plain text into an A4 PDF and seal it via [DocumentSealer]. */
    fun wrapTextAsSealedPdf(
        context: Context,
        title: String,
        bodyText: String,
        timestampMs: Long = System.currentTimeMillis()
    ): ByteArray? = runCatching {
        runCatching { PDFBoxResourceLoader.init(context.applicationContext) }
        val rawPdf = renderPlainTextPdf(title, bodyText)
        sealExistingPdf(context, rawPdf, title, timestampMs)
    }.getOrNull()

    private fun sealExistingPdf(
        context: Context,
        pdfBytes: ByteArray,
        originalName: String,
        timestampMs: Long
    ): ByteArray? = runCatching {
        runCatching { PDFBoxResourceLoader.init(context.applicationContext) }
        val options = DocumentSealer.SealOptions(
            timestampMs = timestampMs,
            sealType = "private",
            originalName = originalName,
            anchorToBlockchain = false
        )
        val sealed = runCatching {
            DocumentSealer.sealWithBundledWatermark(context, pdfBytes, options)
        }.getOrElse {
            DocumentSealer.seal(pdfBytes, options, watermarkPng = null)
        }
        if (sealed.pageErrors > 0) return null
        val check = verifySealedPdf(sealed.sealedPdf)
        if (!check.isSealed) return null
        sealed.sealedPdf
    }.getOrNull()

    private fun renderPlainTextPdf(title: String, text: String): ByteArray {
        val margin = 44f
        val fontSize = 9.5f
        val leading = 13f
        val maxCharsPerLine = 92
        val wrappedLines = mutableListOf<String>()
        text.replace("\r\n", "\n").replace("\r", "\n").split("\n").forEach { rawLine ->
            val clean = sanitizePdfAscii(rawLine)
            if (clean.length <= maxCharsPerLine) {
                wrappedLines += clean
            } else {
                var idx = 0
                while (idx < clean.length) {
                    val end = (idx + maxCharsPerLine).coerceAtMost(clean.length)
                    wrappedLines += clean.substring(idx, end)
                    idx = end
                }
            }
        }
        if (wrappedLines.isEmpty()) wrappedLines += "(empty)"

        return PDDocument().use { doc ->
            val pageW = PDRectangle.A4.width
            val pageH = PDRectangle.A4.height
            val linesPerPage = ((pageH - margin * 2 - 24f) / leading).toInt().coerceAtLeast(1)
            var offset = 0
            while (offset < wrappedLines.size) {
                val page = PDPage(PDRectangle.A4)
                doc.addPage(page)
                val slice = wrappedLines.subList(offset, (offset + linesPerPage).coerceAtMost(wrappedLines.size))
                PDPageContentStream(doc, page).use { cs ->
                    cs.beginText()
                    cs.setFont(PDType1Font.COURIER_BOLD, 10f)
                    cs.newLineAtOffset(margin, pageH - margin)
                    cs.showText(sanitizePdfAscii(title).take(84))
                    cs.endText()

                    cs.beginText()
                    cs.setFont(PDType1Font.COURIER, fontSize)
                    cs.setLeading(leading)
                    cs.newLineAtOffset(margin, pageH - margin - 20f)
                    slice.forEach { line ->
                        cs.showText(line)
                        cs.newLine()
                    }
                    cs.endText()
                }
                offset += linesPerPage
            }
            ByteArrayOutputStream().use { out ->
                doc.save(out)
                out.toByteArray()
            }
        }
    }

    private fun sanitizePdfAscii(s: String): String = buildString(s.length) {
        for (ch in s) {
            when {
                ch == '\t' -> append("    ")
                ch.code in 32..126 -> append(ch)
                ch == '\u2014' || ch == '\u2013' -> append('-')
                ch == '\u2018' || ch == '\u2019' -> append('\'')
                ch == '\u201C' || ch == '\u201D' -> append('"')
                ch == '\u00B7' || ch == '\u2022' -> append('*')
                ch == '\u2026' -> append("...")
                else -> append('?')
            }
        }
    }

    /** Share a single verified sealed file through Android's chooser. */
    fun share(
        context: Context,
        sourceFile: File,
        chooserTitle: String = "Share sealed file",
        subject: String? = null,
        otsStatus: OtsStatus? = null,
        requireOtsAccepted: Boolean = false,
        wrapIfUnsealed: Boolean = false,
        launchChooser: (Intent) -> Unit = { chooser ->
            context.startActivity(chooser.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
    ): ExportDecision {
        val decision = prepareForExport(
            context = context,
            sourceFile = sourceFile,
            otsStatus = otsStatus,
            requireOtsAccepted = requireOtsAccepted,
            wrapIfUnsealed = wrapIfUnsealed
        )
        if (decision is ExportDecision.Allowed) {
            val intent = Intent(Intent.ACTION_SEND).apply {
                type = decision.mimeType
                putExtra(Intent.EXTRA_STREAM, decision.uri)
                putExtra(Intent.EXTRA_SUBJECT, subject ?: decision.stagedFile.nameWithoutExtension)
                clipData = ClipData.newUri(context.contentResolver, "Verum Omnis sealed export", decision.uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            launchChooser(
                Intent.createChooser(intent, chooserTitle)
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            )
        }
        return decision
    }

    /** Open a verified sealed file in an external viewer (falling back to share). */
    fun openExternal(
        context: Context,
        sourceFile: File,
        otsStatus: OtsStatus? = null,
        requireOtsAccepted: Boolean = false,
        wrapIfUnsealed: Boolean = false
    ): ExportDecision {
        val decision = prepareForExport(
            context = context,
            sourceFile = sourceFile,
            otsStatus = otsStatus,
            requireOtsAccepted = requireOtsAccepted,
            wrapIfUnsealed = wrapIfUnsealed
        )
        if (decision is ExportDecision.Allowed) {
            val view = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(decision.uri, decision.mimeType)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            if (view.resolveActivity(context.packageManager) != null) {
                context.startActivity(Intent.createChooser(view, "Open sealed file").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            } else {
                share(
                    context = context,
                    sourceFile = decision.stagedFile,
                    chooserTitle = "Share sealed file",
                    otsStatus = otsStatus,
                    requireOtsAccepted = false,
                    wrapIfUnsealed = false
                )
            }
        }
        return decision
    }

    private fun stageBytes(dir: File, fileName: String, bytes: ByteArray): File {
        dir.mkdirs()
        val target = File(dir, fileName)
        target.writeBytes(bytes)
        return target
    }


    /** An unchanged recording may leave only beside a certificate that names its SHA-512. */
    private fun audioCoveredByCertificate(file: File, files: List<File>): Boolean {
        if (!AudioSeal.isAudioOrVideo(file.name)) return false
        val sha = SealHasher.sha512Hex(file.readBytes())
        return files.any { other ->
            other.isFile && other.extension.equals("pdf", true) && runCatching {
                PDDocument.load(other).use { doc ->
                    val subject = doc.documentInformation.subject.orEmpty()
                    val text = com.tom_roush.pdfbox.text.PDFTextStripper().getText(doc).filterNot { it.isWhitespace() }
                    subject.contains(sha, ignoreCase = true) || text.contains(sha, ignoreCase = true)
                }
            }.getOrDefault(false)
        }
    }

    private fun safeFileName(raw: String, ext: String): String {
        val clean = raw.replace(Regex("[^A-Za-z0-9._-]+"), "_").trim('.', '_').take(80)
            .ifBlank { "sealed_export" }
        return if (clean.endsWith(".$ext", ignoreCase = true)) clean else "$clean.$ext"
    }

    fun prepareBundleForExport(
        context: Context,
        sealId: String,
        files: List<File>,
        zipPassword: String? = null
    ): ExportDecision {
        if (files.isEmpty()) return ExportDecision.Blocked("There are no sealed files to put in a bundle.")
        val accepted = mutableListOf<Pair<String, File>>()
        var sawSealedPdf = false
        for (file in files) {
            if (!file.isFile || file.length() <= 0L) continue
            if (SealedShareBundle.isPrivateCertificate(file.name)) continue
            val ext = file.extension.lowercase()
            if (ext == "ots") {
                if (!isValidOtsProof(file)) return ExportDecision.Blocked("The .ots file is not a valid OpenTimestamps proof.")
                accepted += file.name to file
                continue
            }
            if (ext != "pdf") {
                if (audioCoveredByCertificate(file, files)) {
                    accepted += file.name to file
                    sawSealedPdf = true
                    continue
                }
                return ExportDecision.Blocked("Nothing leaves the app unsealed: " + file.name + " is not a sealed PDF or an .ots receipt.")
            }
            val bytes = file.readBytes()
            when (val check = verifySealedPdf(bytes)) {
                is PdfSealCheck.SealedV2, is PdfSealCheck.SealedLegacy -> {
                    sawSealedPdf = true
                    accepted += file.name to file
                }
                is PdfSealCheck.Tampered -> return ExportDecision.Blocked(check.reason)
                is PdfSealCheck.Unsealed -> {
                    if (isBundleCertificate(bytes) || isPasswordProtectedSealedPdf(file, bytes)) {
                        if (isPasswordProtectedSealedPdf(file, bytes)) sawSealedPdf = true
                        accepted += file.name to file
                    } else {
                        return ExportDecision.Blocked("Nothing leaves the app unsealed: " + file.name + " is not a sealed PDF.")
                    }
                }
            }
        }
        if (!sawSealedPdf) return ExportDecision.Blocked("The bundle needs the sealed document.")
        val entries = SealedShareBundle.collect(sealId, accepted, !zipPassword.isNullOrEmpty())
        if (entries.none { it.name.endsWith(".pdf", true) }) {
            return ExportDecision.Blocked("The bundle needs the sealed document.")
        }
        if (!zipPassword.isNullOrEmpty()) {
            val protectedPdf = files.firstOrNull { it.name.contains("sealed-protected", ignoreCase = true) }
            if (protectedPdf != null) {
                val opens = runCatching {
                    PDDocument.load(protectedPdf, zipPassword).use { true }
                }.getOrDefault(false)
                if (!opens) {
                    return ExportDecision.Blocked("That password does not open the sealed PDF, so the ZIP was not encrypted.")
                }
            }
        }
        val zip = SealedShareBundle.build(entries, zipPassword?.takeIf { it.isNotEmpty() })
        cleanExpired(context)
        val dir = shareDirectory(context)
        val staged = stageBytes(dir, safeFileName(SealedShareBundle.bundleName(sealId), "zip"), zip)
        val uri = FileProvider.getUriForFile(context, context.packageName + ".fileprovider", staged)
        return ExportDecision.Allowed(staged, uri, "application/zip")
    }

    fun shareBundle(
        context: Context,
        sealId: String,
        files: List<File>,
        zipPassword: String? = null,
        chooserTitle: String = "Share sealed bundle",
        launchChooser: (Intent) -> Unit = { chooser ->
            context.startActivity(chooser.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
    ): ExportDecision {
        val decision = prepareBundleForExport(context, sealId, files, zipPassword)
        if (decision is ExportDecision.Allowed) {
            val intent = Intent(Intent.ACTION_SEND).apply {
                type = "application/zip"
                putExtra(Intent.EXTRA_STREAM, decision.uri)
                putExtra(Intent.EXTRA_SUBJECT, decision.stagedFile.nameWithoutExtension)
                putExtra(
                    Intent.EXTRA_TEXT,
                    "Sealed bundle. Verify the document at https://verumglobal.foundation/verify.html. The private certificate is not included."
                )
                clipData = ClipData.newUri(context.contentResolver, "Verum Omnis sealed bundle", decision.uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            launchChooser(
                Intent.createChooser(intent, chooserTitle).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            )
        }
        return decision
    }

    private fun isBundleCertificate(bytes: ByteArray): Boolean {
        val subject = runCatching {
            PDDocument.load(bytes).use { it.documentInformation?.subject.orEmpty() }
        }.getOrDefault("")
        if (subject.startsWith("PRIVATE-CERT|")) return false
        return subject.startsWith("SEAL-CERT|") || subject.startsWith("ANCHOR-CERT|") ||
            subject.startsWith("ANCHOR-CERT-CONFIRMED|")
    }

    private fun isPasswordProtectedSealedPdf(file: File, bytes: ByteArray): Boolean {
        if (!file.name.contains("sealed-protected", ignoreCase = true)) return false
        return SealVerifier.isEncrypted(bytes)
    }

}
