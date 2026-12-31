package com.verumomnis.forensic.research

import android.content.Context
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import com.verumomnis.forensic.model.OtsStatus
import com.verumomnis.forensic.seal.DocumentSealer
import com.verumomnis.forensic.seal.OpenTimestampsClient
import com.verumomnis.forensic.seal.SealedExportGateway
import com.verumomnis.forensic.vault.EvidenceVault
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.Base64

/**
 * Renders a [DeepResearchReport] into a branded navy-and-gold A4 PDF and
 * automatically seals it via [DocumentSealer] (SHA-512, watermark, QR, VO-SEAL2)
 * before submitting the delivered sealed bytes to OpenTimestamps.
 */
object DeepResearchPdfBuilder {

    private val NAVY = floatArrayOf(0.05f, 0.11f, 0.21f)
    private val GOLD = floatArrayOf(0.82f, 0.65f, 0.28f)
    private val BODY = floatArrayOf(0.12f, 0.14f, 0.18f)
    private val MUTED = floatArrayOf(0.38f, 0.43f, 0.49f)

    /** Render the unsealed report layout in memory (never written to disk unsealed). */
    fun renderReportPdf(report: DeepResearchReport): ByteArray {
        val sections = buildSectionLines(report)
        val margin = 44f
        val pageW = PDRectangle.A4.width
        val pageH = PDRectangle.A4.height

        return PDDocument().use { doc ->
            var page = PDPage(PDRectangle.A4)
            doc.addPage(page)
            var cs = PDPageContentStream(doc, page)
            var y = drawHeaderBand(cs, pageW, pageH, report)

            fun ensureSpace(needed: Float) {
                if (y - needed < margin) {
                    cs.close()
                    page = PDPage(PDRectangle.A4)
                    doc.addPage(page)
                    cs = PDPageContentStream(doc, page)
                    y = pageH - margin
                }
            }

            for (block in sections) {
                when (block) {
                    is LineBlock.Heading -> {
                        ensureSpace(26f)
                        y -= 8f
                        cs.setNonStrokingColor(GOLD[0], GOLD[1], GOLD[2])
                        cs.addRect(margin, y - 3f, pageW - margin * 2, 1.2f)
                        cs.fill()
                        cs.beginText()
                        cs.setNonStrokingColor(NAVY[0], NAVY[1], NAVY[2])
                        cs.setFont(PDType1Font.HELVETICA_BOLD, 11f)
                        cs.newLineAtOffset(margin, y + 2f)
                        cs.showText(sanitize(block.text).take(86))
                        cs.endText()
                        y -= 16f
                    }
                    is LineBlock.Body -> {
                        val wrapped = wrap(block.text, 88)
                        for (line in wrapped) {
                            ensureSpace(13f)
                            cs.beginText()
                            val col = if (block.muted) MUTED else BODY
                            cs.setNonStrokingColor(col[0], col[1], col[2])
                            cs.setFont(if (block.bold) PDType1Font.HELVETICA_BOLD else PDType1Font.HELVETICA, 9.2f)
                            cs.newLineAtOffset(margin + block.indent, y)
                            cs.showText(line)
                            cs.endText()
                            y -= 12.5f
                        }
                        y -= 3f
                    }
                }
            }
            cs.close()
            ByteArrayOutputStream().use { out ->
                doc.save(out)
                out.toByteArray()
            }
        }
    }

    /** Render, seal via [DocumentSealer], verify, persist to vault, and submit to OpenTimestamps. */
    fun buildAndSeal(
        context: Context,
        vault: EvidenceVault,
        report: DeepResearchReport,
        timestampMs: Long,
        anchorDelivered: (ByteArray) -> OpenTimestampsClient.OtsResult = { bytes ->
            OpenTimestampsClient.submitDeliveredFile(bytes)
        }
    ): SealedDeepResearchResult {
        runCatching { PDFBoxResourceLoader.init(context.applicationContext) }
        val rawPdf = renderReportPdf(report)
        val options = DocumentSealer.SealOptions(
            timestampMs = timestampMs,
            sealType = "private",
            originalName = "VerumOmnis_DeepResearch_${report.reportId}.pdf",
            anchorToBlockchain = false
        )
        val sealed = runCatching {
            DocumentSealer.sealWithBundledWatermark(context, rawPdf, options)
        }.getOrElse {
            DocumentSealer.seal(rawPdf, options, watermarkPng = null)
        }
        check(sealed.pageErrors == 0) {
            "Deep research report sealing failed: ${sealed.pageErrors} page(s) could not be embedded."
        }
        val check = SealedExportGateway.verifySealedPdf(sealed.sealedPdf)
        check(check.isSealed) {
            "Deep research report failed VO-SEAL2 self-integrity verification: $check"
        }

        vault.initialize()
        val safeId = report.reportId.replace(Regex("[^A-Za-z0-9._-]+"), "_")
        val fileName = "deep_research_${safeId}_${sealed.sealId}_sealed.pdf"
        val sealedPdfFile = File(vault.reportsSealed, fileName)
        if (sealedPdfFile.exists()) {
            val unique = "deep_research_${safeId}_${sealed.sealId}_${timestampMs}_sealed.pdf"
            vault.storeSealedReport(unique, sealed.sealedPdf)
            return finishWithOts(vault, File(vault.reportsSealed, unique), report, sealed, anchorDelivered)
        }
        vault.storeSealedReport(fileName, sealed.sealedPdf)
        return finishWithOts(vault, sealedPdfFile, report, sealed, anchorDelivered)
    }

    private fun finishWithOts(
        vault: EvidenceVault,
        sealedPdfFile: File,
        report: DeepResearchReport,
        sealed: DocumentSealer.SealedDocument,
        anchorDelivered: (ByteArray) -> OpenTimestampsClient.OtsResult
    ): SealedDeepResearchResult {
        val otsResult = runCatching { anchorDelivered(sealed.sealedPdf) }.getOrElse {
            OpenTimestampsClient.OtsResult.Failure(it.message ?: "OpenTimestamps submission failed", OtsStatus.FAILED)
        }
        var otsFile: File? = null
        val (status, message) = when (otsResult) {
            is OpenTimestampsClient.OtsResult.Success -> {
                if (otsResult.proof.isNotEmpty()) {
                    val b64 = Base64.getEncoder().encodeToString(otsResult.proof)
                    vault.storeOtsProof(sealed.sealId, b64)
                    val binFile = File(vault.seals, "${sealed.sealId}_delivered.ots")
                    binFile.writeBytes(otsResult.proof)
                    otsFile = binFile
                    otsResult.status to "OpenTimestamps calendar accepted digest (${otsResult.calendar.ifBlank { "public calendar" }}). Anchored to the Bitcoin blockchain by its .ots receipt; confirmation normally follows within a couple of hours."
                } else {
                    OtsStatus.FAILED to "OpenTimestamps calendar returned an empty proof; sharing held."
                }
            }
            is OpenTimestampsClient.OtsResult.Failure -> {
                otsResult.status to "Sharing held: ${otsResult.error}"
            }
        }

        return SealedDeepResearchResult(
            report = report,
            sealedPdfFile = sealedPdfFile,
            sealId = sealed.sealId,
            sha512 = sealed.sha512,
            sealedSha512 = sealed.sealedSha512,
            verifyUrl = sealed.verifyUrl,
            otsStatus = status,
            otsProofFile = otsFile,
            otsMessage = message
        )
    }

    private fun drawHeaderBand(cs: PDPageContentStream, pageW: Float, pageH: Float, report: DeepResearchReport): Float {
        val bandH = 82f
        cs.setNonStrokingColor(NAVY[0], NAVY[1], NAVY[2])
        cs.addRect(0f, pageH - bandH, pageW, bandH)
        cs.fill()
        cs.setNonStrokingColor(GOLD[0], GOLD[1], GOLD[2])
        cs.addRect(0f, pageH - bandH, pageW, 2.5f)
        cs.fill()

        cs.beginText()
        cs.setNonStrokingColor(GOLD[0], GOLD[1], GOLD[2])
        cs.setFont(PDType1Font.HELVETICA_BOLD, 9f)
        cs.newLineAtOffset(44f, pageH - 26f)
        cs.showText("VERUM OMNIS  |  SEALED DEEP RESEARCH REPORT (PARALEGAL / INVESTIGATIVE)")
        cs.endText()

        cs.beginText()
        cs.setNonStrokingColor(1f, 1f, 1f)
        cs.setFont(PDType1Font.HELVETICA_BOLD, 13.5f)
        cs.newLineAtOffset(44f, pageH - 46f)
        cs.showText(sanitize(report.question).take(66))
        cs.endText()

        cs.beginText()
        cs.setNonStrokingColor(0.80f, 0.85f, 0.90f)
        cs.setFont(PDType1Font.HELVETICA, 8.5f)
        cs.newLineAtOffset(44f, pageH - 64f)
        cs.showText(sanitize("Report ID: ${report.reportId}  |  Jurisdiction: ${report.jurisdiction}  |  ${report.generatedSast}"))
        cs.endText()

        return pageH - bandH - 22f
    }

    private sealed class LineBlock {
        data class Heading(val text: String) : LineBlock()
        data class Body(val text: String, val bold: Boolean = false, val muted: Boolean = false, val indent: Float = 0f) : LineBlock()
    }

    private fun buildSectionLines(r: DeepResearchReport): List<LineBlock> = buildList {
        add(LineBlock.Heading("1. RESEARCH QUESTION & SCOPE"))
        add(LineBlock.Body("Question: ${r.question}", bold = true))
        add(LineBlock.Body("Jurisdiction: ${r.jurisdiction} | Generated: ${r.generatedSast} (${r.generatedUtc})", muted = true))

        add(LineBlock.Heading("2. EXECUTIVE SUMMARY (ANCHORED)"))
        r.summaryPoints.forEach { add(LineBlock.Body("* $it")) }

        add(LineBlock.Heading("3. METHOD & SOURCES CONSULTED"))
        add(LineBlock.Body("Model: ${r.method.modelName} | Standard: ${r.method.promptSpec}"))
        add(LineBlock.Body("Providers: ${r.method.providersUsed.joinToString(", ")} | Found: ${r.method.sourcesFound} | Read: ${r.method.sourcesRead} | Unavailable: ${r.method.sourcesUnavailable}"))
        add(LineBlock.Body("Queries executed: ${r.method.queries.joinToString(" ; ")}", muted = true))

        add(LineBlock.Heading("4. ANCHORED FINDINGS"))
        if (r.findings.isEmpty()) {
            add(LineBlock.Body("Not established on this record."))
        } else {
            r.findings.forEach { f ->
                add(LineBlock.Body("${f.id} — ${f.statement}", bold = true))
                add(LineBlock.Body("Verbatim quote: \"${f.verbatimQuote}\"", indent = 10f))
                add(LineBlock.Body("Anchor: ${f.anchorLine}", muted = true, indent = 10f))
            }
        }

        add(LineBlock.Heading("5. DATED TIMELINE"))
        if (r.timeline.isEmpty()) {
            add(LineBlock.Body("Not established on this record: no dated events were extracted from the retrieved sources."))
        } else {
            r.timeline.forEach { t ->
                add(LineBlock.Body("${t.date}: ${t.event}"))
                add(LineBlock.Body("Anchor: ${t.anchorLine}", muted = true, indent = 10f))
            }
        }

        add(LineBlock.Heading("6. WHERE SOURCES DIFFER"))
        if (r.conflicts.isEmpty()) {
            add(LineBlock.Body("No direct conflict was identified across the retrieved excerpts."))
        } else {
            r.conflicts.forEach { c ->
                add(LineBlock.Body("Topic (${c.topic}): [${c.sourceA}] states \"${c.statementA}\" vs [${c.sourceB}] states \"${c.statementB}\"."))
            }
        }

        add(LineBlock.Heading("7. WHAT THE SOURCES DO NOT SHOW"))
        r.whatSourcesDoNotShow.forEach { add(LineBlock.Body("* $it")) }

        add(LineBlock.Heading("8. QUESTIONS FOR FOLLOW-UP"))
        r.followUpQuestions.forEachIndexed { i, q -> add(LineBlock.Body("${i + 1}. $q")) }

        add(LineBlock.Heading("9. SOURCE REGISTER"))
        add(LineBlock.Body("External Web Sources (advisory, labelled external — never alter sealed evidence):", bold = true))
        if (r.externalSources.isEmpty()) {
            add(LineBlock.Body("None retrieved."))
        } else {
            r.externalSources.forEach { s ->
                add(LineBlock.Body("${s.sourceId} [${s.fetchStatus}] ${s.title} — ${s.publisher} (${s.publishedDate})"))
                add(LineBlock.Body("URL: ${s.url} | Retrieved: ${s.retrievedSast} (${s.retrievedUtc}) | SHA-512: ${s.sha512.take(16)}...", muted = true, indent = 10f))
            }
        }
        if (r.sealedVaultSources.isNotEmpty()) {
            add(LineBlock.Body("User-Supplied Sealed Vault Documents (processed on-device only):", bold = true))
            r.sealedVaultSources.forEach { s ->
                add(LineBlock.Body("${s.sourceId} ${s.title} | Seal: ${s.sealId ?: "recorded"} | SHA-512: ${s.sha512.take(16)}..."))
            }
        }

        add(LineBlock.Heading("10. NEUTRALITY & ALIBI LOCK"))
        add(LineBlock.Body(r.neutralityLine))
        add(LineBlock.Body(r.alibiLockLine, muted = true))
    }

    private fun wrap(text: String, maxChars: Int): List<String> {
        val clean = sanitize(text)
        if (clean.length <= maxChars) return listOf(clean)
        val out = mutableListOf<String>()
        var rem = clean
        while (rem.length > maxChars) {
            val splitAt = rem.lastIndexOf(' ', maxChars).takeIf { it > maxChars / 3 } ?: maxChars
            out += rem.substring(0, splitAt).trim()
            rem = rem.substring(splitAt).trim()
        }
        if (rem.isNotEmpty()) out += rem
        return out
    }

    private fun sanitize(s: String): String = buildString(s.length) {
        for (ch in s) {
            when {
                ch.code in 32..126 -> append(ch)
                ch == '\u2014' || ch == '\u2013' -> append('-')
                ch == '\u2018' || ch == '\u2019' -> append('\'')
                ch == '\u201C' || ch == '\u201D' -> append('"')
                ch == '\u00B7' || ch == '\u2022' -> append('*')
                ch == '\u2026' -> append("...")
                else -> append(' ')
            }
        }
    }
}
