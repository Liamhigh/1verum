package com.verumomnis.forensic.pdf

import android.content.Context
import android.content.ClipData
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import com.verumomnis.forensic.model.OtsStatus
import com.verumomnis.forensic.seal.SealedExportGateway
import com.verumomnis.forensic.R
import com.verumomnis.forensic.model.DocumentExtractionCoverage
import com.verumomnis.forensic.model.ForensicReport
import com.verumomnis.forensic.model.SealedEmail
import com.verumomnis.forensic.vault.EvidenceVault
import java.io.File

/**
 * Produces the actual sealed PDF files the app emits (reports and emailed
 * evidence), each with the portrait watermark painted in the background, and
 * stores them in the Evidence Vault. Also builds a share intent so a sealed PDF
 * can be distributed.
 */
class SealedPdfExporter(
    private val context: Context,
    private val reportRenderer: (
        SealedPdfContent,
        Bitmap?,
        Bitmap?,
        Map<String, Bitmap>
    ) -> ByteArray = { content, mark, badge, exhibits ->
        SealedPdfGenerator.render(content, mark, badge, exhibits)
    }
) {

    private val watermark: Bitmap? by lazy {
        BitmapFactory.decodeResource(context.resources, R.drawable.watermark_portrait)
    }
    private val logo: Bitmap? by lazy {
        BitmapFactory.decodeResource(context.resources, R.drawable.vo_badge)
    }

    fun exportReport(report: ForensicReport, sourceFileName: String? = null): File {
        val reportWatermark = requireNotNull(watermark) {
            "The report watermark asset is missing or could not be decoded."
        }
        // Load preserved originals for image exhibits so they render on the exhibit pages.
        val rawDir = File(context.filesDir, "vault/evidence/raw")
        val vault = EvidenceVault(context)
        val exhibitImages = report.mediaExhibits
            .filter { it.kind == com.verumomnis.forensic.model.MediaKind.IMAGE }
            .mapNotNull { ex ->
                val f = File(rawDir, ex.fileName)
                if (!f.exists()) return@mapNotNull null
                val plaintext = File.createTempFile("pdf-exhibit-", ".tmp", context.cacheDir)
                try {
                    vault.materializeEvidence(ex.fileName, plaintext)
                    BitmapFactory.decodeFile(plaintext.path)?.let { ex.fileName to it }
                } finally {
                    plaintext.delete()
                }
            }.toMap()
        val bytes = reportRenderer(
            SealedPdfContent.fromReport(report),
            reportWatermark,
            logo,
            exhibitImages
        )
        val fileName = SealedOutputNames.forensicReport(sourceFileName, report.reference)
        var collisionNumber = 1
        while (true) {
            val candidateName = SealedOutputNames.numbered(fileName, collisionNumber)
            try {
                vault.storeSealedReport(candidateName, bytes)
                return File(vault.reportsSealed, candidateName)
            } catch (_: java.nio.file.FileAlreadyExistsException) {
                collisionNumber++
            }
        }
    }

    fun exportEmail(email: SealedEmail): File {
        val bytes = SealedPdfGenerator.render(SealedPdfContent.fromEmail(email), watermark, logo)
        val file = File(context.filesDir, "vault/reports/sealed").apply { mkdirs() }
            .resolve(email.sealedPdfFile)
        file.writeBytes(bytes)
        return file
    }

    fun share(
        file: File,
        otsStatus: OtsStatus? = null,
        requireOtsAccepted: Boolean = false,
        wrapIfUnsealed: Boolean = true
    ): SealedExportGateway.ExportDecision {
        return SealedExportGateway.share(
            context = context,
            sourceFile = file,
            chooserTitle = "Share sealed PDF",
            subject = file.nameWithoutExtension,
            otsStatus = otsStatus,
            requireOtsAccepted = requireOtsAccepted,
            wrapIfUnsealed = wrapIfUnsealed
        )
    }

    /**
     * Shares the exact report and its report-linked findings JSON as one pair.
     * Copies only their bytes into cache to provide descriptive share filenames;
     * vaulted evidence and saved reports are never renamed or rewritten.
     */
    fun shareRetryPair(
        report: ForensicReport,
        source: DocumentExtractionCoverage,
        reportPdf: File,
        findingsJson: File,
        launchChooser: (Intent) -> Unit = { chooser ->
            context.startActivity(chooser.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
    ) {
        val attemptId = source.coverage.retryAttempt?.id
            ?: throw IllegalArgumentException("The source record is not an OCR retry.")
        val belongsToRetry = report.extractionCoverage.any { saved ->
            saved.sha512.equals(source.sha512, ignoreCase = true) &&
                saved.coverage.retryAttempt?.id == attemptId
        }
        require(belongsToRetry) { "The selected report does not belong to this source PDF and retry attempt." }

        val expectedJson = runCatching { File(report.findingsJsonPath).canonicalFile }.getOrNull()
        require(expectedJson != null && expectedJson == findingsJson.canonicalFile) {
            "The selected findings JSON is not the exact file linked by this report."
        }
        val expectedJsonName = Regex("ocr_retry_${Regex.escape(attemptId)}_findings(?:_\\d+)?\\.json")
        require(expectedJsonName.matches(findingsJson.name)) {
            "The selected findings JSON does not match this retry attempt."
        }
        val expectedPdfName = SealedOutputNames.forensicReport(source.fileName, report.reference)
        val expectedPdfStem = expectedPdfName.removeSuffix(".pdf")
        val numberedPdfName = Regex("${Regex.escape(expectedPdfStem)}_\\d+\\.pdf")
        require(reportPdf.name == expectedPdfName || numberedPdfName.matches(reportPdf.name)) {
            "The selected PDF does not match this retry report."
        }
        requireReadable(reportPdf, "retry PDF")
        requireReadable(findingsJson, "matching findings JSON")

        val shareCache = RetryShareCache(context.cacheDir)
        shareCache.cleanExpired()
        val sourceStem = safeShareName(source.fileName.substringBeforeLast('.', source.fileName))
        val attemptStem = safeShareName(attemptId)
        val shareStem = "VerumOmnis_${sourceStem}_retry_$attemptStem"

        val reportDecision = SealedExportGateway.prepareForExport(
            context = context,
            sourceFile = reportPdf,
            displayName = "${shareStem}_report.pdf",
            wrapIfUnsealed = true
        )
        require(reportDecision is SealedExportGateway.ExportDecision.Allowed) {
            "Could not stage sealed retry report PDF for sharing."
        }
        // Nothing leaves the app unsealed: wrap the findings JSON into a sealed PDF.
        val findingsDecision = SealedExportGateway.prepareForExport(
            context = context,
            sourceFile = findingsJson,
            displayName = "${shareStem}_findings_sealed.pdf",
            wrapIfUnsealed = true
        )
        require(findingsDecision is SealedExportGateway.ExportDecision.Allowed) {
            "Could not wrap findings JSON into a sealed PDF for sharing."
        }

        val send = Intent(Intent.ACTION_SEND_MULTIPLE).apply {
            type = "application/pdf"
            putParcelableArrayListExtra(
                Intent.EXTRA_STREAM,
                arrayListOf<Uri>(reportDecision.uri, findingsDecision.uri)
            )
            putExtra(
                Intent.EXTRA_SUBJECT,
                "Verum Omnis sealed OCR retry · ${source.fileName} · attempt $attemptId"
            )
            putExtra(
                Intent.EXTRA_TEXT,
                "Attached are the sealed OCR retry report PDF and sealed findings PDF."
            )
            clipData = ClipData.newUri(
                context.contentResolver, "Verum Omnis sealed retry files", reportDecision.uri
            ).apply {
                addItem(ClipData.Item(findingsDecision.uri))
            }
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        launchChooser(
            Intent.createChooser(send, "Share sealed retry PDFs")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        )
    }

    private fun requireReadable(file: File, label: String) {
        require(file.isFile && file.canRead() && file.length() > 0) {
            "The $label is missing or unreadable."
        }
    }

    private fun safeShareName(value: String): String = value
        .replace(Regex("[^A-Za-z0-9._-]+"), "_")
        .trim('.', '_')
        .take(48)
        .ifBlank { "document" }
}
