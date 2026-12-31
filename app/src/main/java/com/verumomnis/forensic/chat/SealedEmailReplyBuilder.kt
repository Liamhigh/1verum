package com.verumomnis.forensic.chat

import android.content.Context
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import com.verumomnis.forensic.core.ConstitutionalPrompt
import com.verumomnis.forensic.model.OtsStatus
import com.verumomnis.forensic.research.OnDeviceTextCompleter
import com.verumomnis.forensic.seal.DocumentSealer
import com.verumomnis.forensic.seal.OpenTimestampsClient
import com.verumomnis.forensic.seal.SealedExportGateway
import com.verumomnis.forensic.vault.EvidenceVault
import java.io.ByteArrayOutputStream
import java.io.File
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Base64
import java.util.Locale

data class SealedEmailReplyResult(
    val replyId: String,
    val sealId: String,
    val recipient: String,
    val subject: String,
    val draftedAtSast: String,
    val anchoredReferenceCount: Int,
    val sealedPdfFile: File,
    val otsProofFile: File?,
    val otsStatus: OtsStatus,
    val otsMessage: String
)

/**
 * Seals incoming emails/files into the vault and drafts sealed Verum Omnis PDF reply letters.
 *
 * Strict rules:
 *   - Reply output is ONLY a sealed navy-and-gold Verum Omnis PDF (never plain-text export or copy-out).
 *   - Clearly marked as a draft prepared for the user to review and send themselves.
 *   - Verum Omnis never sends email itself.
 *   - Paralegal framing (Engine Prompt v2.1, VO-465462861DE4): anchored to document, page, person,
 *     and email headers; no accusations, no verdicts, no intent claims; uses "consistent with" wording.
 */
object SealedEmailReplyBuilder {

    private val NAVY = floatArrayOf(0.05f, 0.11f, 0.21f)
    private val GOLD = floatArrayOf(0.82f, 0.65f, 0.28f)
    private val BODY = floatArrayOf(0.12f, 0.14f, 0.18f)
    private val MUTED = floatArrayOf(0.38f, 0.43f, 0.49f)
    private val DRAFT_BG = floatArrayOf(0.97f, 0.94f, 0.86f)

    private val SAST_ZONE: ZoneId = ZoneId.of("Africa/Johannesburg")
    private val SAST_FMT: DateTimeFormatter =
        DateTimeFormatter.ofPattern("d MMMM uuuu HH:mm 'SAST (UTC+2)'", Locale.ENGLISH)

    /**
     * Seal an incoming email or uploaded file into the user's vault as evidence.
     * Raw bytes are preserved encrypted in evidence/raw; a VO-SEAL2 sealed PDF is stored in reports/sealed
     * and submitted to OpenTimestamps.
     */
    fun sealIncomingItem(
        context: Context,
        vault: EvidenceVault,
        item: ParsedIncomingItem,
        timestampMs: Long = System.currentTimeMillis(),
        anchorDelivered: (ByteArray) -> OpenTimestampsClient.OtsResult = { bytes ->
            OpenTimestampsClient.submitDeliveredFile(bytes)
        }
    ): SealedItemStatus.Sealed {
        runCatching { PDFBoxResourceLoader.init(context.applicationContext) }
        vault.initialize()

        // Preserve raw original bytes in AES-256-GCM encrypted vault storage.
        val safeBase = item.fileName.replace(Regex("[^A-Za-z0-9._-]+"), "_").take(48).ifBlank { "incoming" }
        vault.storeEvidence(safeBase, item.rawBytes)

        val isPdf = item.rawBytes.size >= 5 &&
            item.rawBytes.copyOfRange(0, 5).contentEquals("%PDF-".toByteArray(Charsets.US_ASCII))
        val pdfToSeal = if (isPdf) item.rawBytes else renderIncomingEvidencePdf(item, timestampMs)

        val options = DocumentSealer.SealOptions(
            timestampMs = timestampMs,
            sealType = "private",
            originalName = item.fileName.ifBlank { "incoming_evidence.pdf" },
            anchorToBlockchain = false
        )
        val sealed = runCatching {
            DocumentSealer.sealWithBundledWatermark(context, pdfToSeal, options)
        }.getOrElse {
            DocumentSealer.seal(pdfToSeal, options, watermarkPng = null)
        }
        check(sealed.pageErrors == 0) {
            "Evidence sealing failed: " + sealed.pageErrors + " page(s) could not be embedded."
        }
        val check = SealedExportGateway.verifySealedPdf(sealed.sealedPdf)
        check(check.isSealed) {
            "Sealed incoming evidence failed VO-SEAL2 verification: $check"
        }

        val prefix = if (item.kind == IncomingItemKind.EMAIL) "email_evidence" else "file_evidence"
        val stem = safeBase.substringBeforeLast('.')
        val fileName = prefix + "_" + stem + "_" + sealed.sealId + "_sealed.pdf"
        val finalName = if (File(vault.reportsSealed, fileName).exists()) {
            prefix + "_" + stem + "_" + sealed.sealId + "_" + timestampMs + "_sealed.pdf"
        } else fileName
        vault.storeSealedReport(finalName, sealed.sealedPdf)
        val sealedFile = File(vault.reportsSealed, finalName)

        val (otsStatus, otsMsg) = submitOts(vault, sealed.sealId, sealed.sealedPdf, anchorDelivered)
        return SealedItemStatus.Sealed(
            sealId = sealed.sealId,
            sealedPdfFile = sealedFile,
            otsStatus = otsStatus,
            otsMessage = otsMsg
        )
    }

    /**
     * Draft a paralegal reply to an incoming email/document and seal it as a navy-and-gold
     * Verum Omnis PDF ready to attach. Never returns raw reply text for copy-out.
     */
    fun buildAndSealReply(
        context: Context,
        vault: EvidenceVault,
        review: IncomingEvidenceReview,
        senderDisplayName: String = "User",
        userInstruction: String = "",
        completer: OnDeviceTextCompleter? = null,
        timestampMs: Long = System.currentTimeMillis(),
        anchorDelivered: (ByteArray) -> OpenTimestampsClient.OtsResult = { bytes ->
            OpenTimestampsClient.submitDeliveredFile(bytes)
        }
    ): SealedEmailReplyResult {
        runCatching { PDFBoxResourceLoader.init(context.applicationContext) }
        vault.initialize()

        val now = Instant.ofEpochMilli(timestampMs)
        val sastDate = SAST_FMT.format(now.atZone(SAST_ZONE))
        val item = review.item
        val replySubject = buildReplySubject(item)
        val replyRecipient = item.sender.ifBlank { "Addressee to be confirmed by user" }
        val replyId = "REPLY-" + item.id.uppercase(Locale.ENGLISH).take(8)

        val bodyParagraphs = draftParalegalBody(review, userInstruction, completer)
        val rawPdf = renderReplyLetterPdf(
            replyId = replyId,
            recipient = replyRecipient,
            senderName = senderDisplayName,
            subject = replySubject,
            draftedAtSast = sastDate,
            incoming = item,
            anchors = review.vaultMatches,
            bodyParagraphs = bodyParagraphs
        )

        val options = DocumentSealer.SealOptions(
            timestampMs = timestampMs,
            sealType = "private",
            originalName = "VerumOmnis_SealedReply_" + replyId + ".pdf",
            anchorToBlockchain = false
        )
        val sealed = runCatching {
            DocumentSealer.sealWithBundledWatermark(context, rawPdf, options)
        }.getOrElse {
            DocumentSealer.seal(rawPdf, options, watermarkPng = null)
        }
        check(sealed.pageErrors == 0) {
            "Reply PDF sealing failed: " + sealed.pageErrors + " page(s) could not be embedded."
        }
        val check = SealedExportGateway.verifySealedPdf(sealed.sealedPdf)
        check(check.isSealed) {
            "Sealed email reply failed VO-SEAL2 verification: $check"
        }

        val safeId = replyId.replace(Regex("[^A-Za-z0-9._-]+"), "_")
        val fileName = "email_reply_" + safeId + "_" + sealed.sealId + "_sealed.pdf"
        val finalName = if (File(vault.reportsSealed, fileName).exists()) {
            "email_reply_" + safeId + "_" + sealed.sealId + "_" + timestampMs + "_sealed.pdf"
        } else fileName
        vault.storeSealedReport(finalName, sealed.sealedPdf)
        val sealedFile = File(vault.reportsSealed, finalName)

        val (otsStatus, otsMsg, otsFile) = submitOtsWithFile(vault, sealed.sealId, sealed.sealedPdf, anchorDelivered)
        return SealedEmailReplyResult(
            replyId = replyId,
            sealId = sealed.sealId,
            recipient = replyRecipient,
            subject = replySubject,
            draftedAtSast = sastDate,
            anchoredReferenceCount = review.vaultMatches.size,
            sealedPdfFile = sealedFile,
            otsProofFile = otsFile,
            otsStatus = otsStatus,
            otsMessage = otsMsg
        )
    }

    internal fun renderIncomingEvidencePdf(item: ParsedIncomingItem, timestampMs: Long): ByteArray {
        val sastDate = SAST_FMT.format(Instant.ofEpochMilli(timestampMs).atZone(SAST_ZONE))
        val blocks = buildList<PdfBlock> {
            add(PdfBlock.Heading("1. RECEIVED EVIDENCE METADATA"))
            add(PdfBlock.Body("Source: " + item.sourceLabel + " (" + item.fileName + ")"))
            add(PdfBlock.Body("Ingested: " + sastDate))
            add(PdfBlock.Body("Raw SHA-512: " + item.sha512))
            if (item.kind == IncomingItemKind.EMAIL) {
                if (item.sender.isNotBlank()) add(PdfBlock.Body("From: " + item.sender))
                if (item.recipient.isNotBlank()) add(PdfBlock.Body("To: " + item.recipient))
                if (item.cc.isNotBlank()) add(PdfBlock.Body("Cc: " + item.cc))
                if (item.date.isNotBlank()) add(PdfBlock.Body("Date: " + item.date))
                if (item.subject.isNotBlank()) add(PdfBlock.Body("Subject: " + item.subject))
                if (item.attachments.isNotEmpty()) {
                    add(PdfBlock.Body("Attachments listed: " + item.attachments.joinToString(", ")))
                }
            }
            add(PdfBlock.Heading("2. PRESERVED CONTENT AS RECEIVED"))
            val bodyLines = item.bodyText.ifBlank { "[Binary or non-text file preserved in encrypted vault storage.]" }
                .replace("\r\n", "\n")
                .lines()
            for (line in bodyLines.take(400)) {
                add(PdfBlock.Body(line.ifBlank { " " }))
            }
        }
        return renderNavyGoldPdf(
            bannerTitle = "VERUM OMNIS — SEALED INCOMING EVIDENCE",
            bannerSubtitle = if (item.kind == IncomingItemKind.EMAIL) "RECEIVED EMAIL RECORD" else "RECEIVED DOCUMENT RECORD",
            draftBanner = null,
            blocks = blocks
        )
    }

    internal fun renderReplyLetterPdf(
        replyId: String,
        recipient: String,
        senderName: String,
        subject: String,
        draftedAtSast: String,
        incoming: ParsedIncomingItem,
        anchors: List<VaultHistoryAnchor>,
        bodyParagraphs: List<String>
    ): ByteArray {
        val blocks = buildList<PdfBlock> {
            add(PdfBlock.Heading("1. CORRESPONDENCE DETAILS"))
            add(PdfBlock.Body("Reference: " + replyId))
            add(PdfBlock.Body("Date: " + draftedAtSast))
            add(PdfBlock.Body("To: " + recipient))
            add(PdfBlock.Body("From (Drafted for review by): " + senderName))
            add(PdfBlock.Body("Subject: " + subject))
            if (incoming.kind == IncomingItemKind.EMAIL) {
                add(PdfBlock.Body(
                    "In reply to email — From: " + incoming.sender.ifBlank { "Unknown" } +
                        " | To: " + incoming.recipient.ifBlank { "Unknown" } +
                        " | Date: " + incoming.date.ifBlank { "Undated" } +
                        " | Subject: " + incoming.subject.ifBlank { incoming.fileName },
                    muted = true
                ))
            } else {
                add(PdfBlock.Body("In reply to document: " + incoming.fileName + " (SHA-512 prefix: " + incoming.sha512.take(24) + "...)", muted = true))
            }

            add(PdfBlock.Heading("2. DRAFT RESPONSE"))
            for (para in bodyParagraphs) {
                add(PdfBlock.Body(para))
            }

            add(PdfBlock.Heading("3. ANCHORED VAULT RECORD REFERENCES"))
            if (anchors.isEmpty()) {
                add(PdfBlock.Body("No prior sealed vault documents matched this correspondence at the time of drafting.", muted = true))
            } else {
                anchors.forEachIndexed { idx, a ->
                    add(PdfBlock.Body(
                        "[" + (idx + 1) + "] " + a.documentName + " (p. " + a.pageNumber + ", person: " + a.person +
                            (if (a.sealId.isNotBlank()) ", seal " + a.sealId else "") + ")",
                        bold = true
                    ))
                    if (!a.emailMeta.isNullOrBlank()) {
                        add(PdfBlock.Body("    Email record: " + a.emailMeta, muted = true, indent = 8f))
                    }
                    add(PdfBlock.Body("    " + a.relevanceNote, indent = 8f))
                    add(PdfBlock.Body("    Excerpt: \"" + a.excerpt + "\"", muted = true, indent = 8f))
                }
            }

            add(PdfBlock.Heading("4. GOVERNANCE & SEALING NOTICE"))
            add(PdfBlock.Body(
                "This document is a DRAFT prepared by Verum Omnis on-device paralegal assistance (Engine Prompt v2.1, " +
                    "seal VO-465462861DE4) for the user's own review and transmission. Verum Omnis never sends email on " +
                    "the user's behalf, never accuses any person, and makes no finding of guilt or intent. The verdict on " +
                    "any named person is reserved for the court. A seal proves the truth of the record as it existed at the " +
                    "anchored timestamp."
            ))
        }

        return renderNavyGoldPdf(
            bannerTitle = "VERUM OMNIS — SEALED REPLY LETTER",
            bannerSubtitle = "DRAFT FOR USER REVIEW · ATTACH TO YOUR EMAIL",
            draftBanner = "DRAFT PREPARED FOR USER REVIEW — VERUM OMNIS NEVER SENDS EMAIL. REVIEW BEFORE ATTACHING.",
            blocks = blocks
        )
    }

    private fun draftParalegalBody(
        review: IncomingEvidenceReview,
        userInstruction: String,
        completer: OnDeviceTextCompleter?
    ): List<String> {
        val deterministic = buildDeterministicReplyParagraphs(review, userInstruction)
        if (completer == null) return deterministic

        val prompt = buildString {
            appendLine(ConstitutionalPrompt.communicatorStandard().take(900))
            appendLine("TASK: Draft a formal, neutral correspondence reply letter (3-4 short paragraphs) as a paralegal.")
            appendLine("RULES: Anchor factual statements to the listed vault documents (document name, page, person). Use 'consistent with' wording. No accusations, no verdicts, no intent claims. State clearly that any verdict on named persons is reserved for the court.")
            if (userInstruction.isNotBlank()) {
                appendLine("User instruction: " + userInstruction.take(300))
            }
            appendLine("Incoming item summary: " + review.whatItSays)
            if (review.vaultMatches.isNotEmpty()) {
                appendLine("Vault anchors:")
                review.vaultMatches.forEach { a ->
                    appendLine("- " + a.documentName + " p." + a.pageNumber + " (person: " + a.person + "): " + a.excerpt)
                }
            }
        }
        val llm = runCatching { completer.complete(prompt, 320).trim() }.getOrDefault("")
        val paras = llm.split(Regex("\\n\\s*\\n")).map { it.trim() }.filter { it.length >= 25 }
        return if (paras.size >= 2 && paras.none { IncomingEvidenceAdvisor.containsBannedLanguage(it) }) {
            paras
        } else {
            deterministic
        }
    }

    private fun buildDeterministicReplyParagraphs(
        review: IncomingEvidenceReview,
        userInstruction: String
    ): List<String> {
        val item = review.item
        val out = mutableListOf<String>()
        out += "Dear Sir / Madam,"
        out += buildString {
            append("Receipt is acknowledged of ")
            if (item.kind == IncomingItemKind.EMAIL) {
                append("your email")
                if (item.date.isNotBlank()) append(" dated " + item.date)
                if (item.subject.isNotBlank()) append(" regarding \"" + item.subject + "\"")
                if (item.sender.isNotBlank()) append(" (from " + item.sender + ")")
            } else {
                append("the document \"" + item.fileName + "\"")
            }
            append(". This correspondence has been preserved in a cryptographically sealed record.")
        }

        if (review.vaultMatches.isNotEmpty()) {
            val refs = review.vaultMatches.take(3).joinToString("; ") { a ->
                a.documentName + " (p. " + a.pageNumber + ", person: " + a.person +
                    (if (a.sealId.isNotBlank()) ", seal " + a.sealId else "") + ")"
            }
            out += "The matters raised have been cross-referenced against the sealed documentary record, " +
                "which is consistent with the following archived material: " + refs + ". " +
                "Each point referenced in this reply is anchored to the specific document and page listed in Section 3 below."
        } else {
            out += "The points raised in your correspondence are noted for the record. " +
                "Supporting documentary references may be supplemented from the sealed archive as required."
        }

        if (userInstruction.isNotBlank()) {
            out += "Specific note for addressee: " + userInstruction.trim()
        }

        out += "All rights remain strictly reserved. Any factual assessment or verdict concerning any named person " +
            "remains reserved for the appropriate forum or court."
        out += "Yours faithfully,\n[User Signature — Review before sending]"
        return out
    }

    private fun buildReplySubject(item: ParsedIncomingItem): String {
        val base = item.subject.ifBlank { item.fileName }.trim()
        return if (base.startsWith("Re:", ignoreCase = true)) base else "Re: $base"
    }

    private fun submitOts(
        vault: EvidenceVault,
        sealId: String,
        sealedBytes: ByteArray,
        anchorDelivered: (ByteArray) -> OpenTimestampsClient.OtsResult
    ): Pair<OtsStatus, String> {
        val (status, msg, _) = submitOtsWithFile(vault, sealId, sealedBytes, anchorDelivered)
        return status to msg
    }

    private fun submitOtsWithFile(
        vault: EvidenceVault,
        sealId: String,
        sealedBytes: ByteArray,
        anchorDelivered: (ByteArray) -> OpenTimestampsClient.OtsResult
    ): Triple<OtsStatus, String, File?> {
        return when (val ots = runCatching { anchorDelivered(sealedBytes) }.getOrElse {
            OpenTimestampsClient.OtsResult.Failure(it.message ?: "OTS error", OtsStatus.FAILED)
        }) {
            is OpenTimestampsClient.OtsResult.Success -> {
                var otsFile: File? = null
                if (ots.proof.isNotEmpty()) {
                    vault.storeOtsProof(sealId, Base64.getEncoder().encodeToString(ots.proof))
                    otsFile = File(vault.seals, sealId + "_delivered.ots").apply { writeBytes(ots.proof) }
                }
                val cal = ots.calendar.ifBlank { "public calendar" }
                Triple(
                    ots.status,
                    "OpenTimestamps calendar accepted digest ($cal). Ready to share.",
                    otsFile
                )
            }
            is OpenTimestampsClient.OtsResult.Failure -> Triple(
                ots.status,
                "Sharing held: OpenTimestamps calendar did not accept digest yet (" + ots.error + "). Retry anchoring before sharing.",
                null
            )
        }
    }

    internal sealed class PdfBlock {
        data class Heading(val text: String) : PdfBlock()
        data class Body(val text: String, val bold: Boolean = false, val muted: Boolean = false, val indent: Float = 0f) : PdfBlock()
    }

    internal fun renderNavyGoldPdf(
        bannerTitle: String,
        bannerSubtitle: String,
        draftBanner: String?,
        blocks: List<PdfBlock>
    ): ByteArray {
        val margin = 44f
        val pageW = PDRectangle.A4.width
        val pageH = PDRectangle.A4.height

        return PDDocument().use { doc ->
            var page = PDPage(PDRectangle.A4)
            doc.addPage(page)
            var cs = PDPageContentStream(doc, page)

            // Navy header band + gold rule
            val bandH = 68f
            cs.setNonStrokingColor(NAVY[0], NAVY[1], NAVY[2])
            cs.addRect(0f, pageH - bandH, pageW, bandH)
            cs.fill()
            cs.setNonStrokingColor(GOLD[0], GOLD[1], GOLD[2])
            cs.addRect(0f, pageH - bandH - 3f, pageW, 3f)
            cs.fill()

            cs.beginText()
            cs.setNonStrokingColor(1f, 1f, 1f)
            cs.setFont(PDType1Font.TIMES_BOLD, 15f)
            cs.newLineAtOffset(margin, pageH - 32f)
            cs.showText(sanitize(bannerTitle).take(68))
            cs.endText()

            cs.beginText()
            cs.setNonStrokingColor(GOLD[0], GOLD[1], GOLD[2])
            cs.setFont(PDType1Font.HELVETICA_BOLD, 8.5f)
            cs.newLineAtOffset(margin, pageH - 50f)
            cs.showText(sanitize(bannerSubtitle).take(86))
            cs.endText()

            var y = pageH - bandH - 22f

            if (!draftBanner.isNullOrBlank()) {
                cs.setNonStrokingColor(DRAFT_BG[0], DRAFT_BG[1], DRAFT_BG[2])
                cs.addRect(margin, y - 16f, pageW - margin * 2, 22f)
                cs.fill()
                cs.setNonStrokingColor(GOLD[0], GOLD[1], GOLD[2])
                cs.addRect(margin, y - 16f, 3f, 22f)
                cs.fill()
                cs.beginText()
                cs.setNonStrokingColor(NAVY[0], NAVY[1], NAVY[2])
                cs.setFont(PDType1Font.HELVETICA_BOLD, 8.3f)
                cs.newLineAtOffset(margin + 8f, y - 8f)
                cs.showText(sanitize(draftBanner).take(92))
                cs.endText()
                y -= 30f
            }

            fun ensureSpace(needed: Float) {
                if (y - needed < margin) {
                    cs.close()
                    page = PDPage(PDRectangle.A4)
                    doc.addPage(page)
                    cs = PDPageContentStream(doc, page)
                    y = pageH - margin
                }
            }

            for (block in blocks) {
                when (block) {
                    is PdfBlock.Heading -> {
                        ensureSpace(26f)
                        y -= 8f
                        cs.setNonStrokingColor(GOLD[0], GOLD[1], GOLD[2])
                        cs.addRect(margin, y - 3f, pageW - margin * 2, 1.2f)
                        cs.fill()
                        cs.beginText()
                        cs.setNonStrokingColor(NAVY[0], NAVY[1], NAVY[2])
                        cs.setFont(PDType1Font.TIMES_BOLD, 11.5f)
                        cs.newLineAtOffset(margin, y + 2f)
                        cs.showText(sanitize(block.text).take(86))
                        cs.endText()
                        y -= 16f
                    }
                    is PdfBlock.Body -> {
                        for (rawPara in block.text.split("\n")) {
                            val wrapped = wrap(rawPara, 86)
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

    private fun wrap(text: String, maxChars: Int): List<String> {
        val clean = sanitize(text)
        if (clean.length <= maxChars) return listOf(clean)
        val lines = mutableListOf<String>()
        var remaining = clean
        while (remaining.length > maxChars) {
            val cut = remaining.lastIndexOf(' ', maxChars).takeIf { it > 16 } ?: maxChars
            lines += remaining.substring(0, cut).trimEnd()
            remaining = remaining.substring(cut).trimStart()
        }
        if (remaining.isNotEmpty()) lines += remaining
        return lines
    }

    private fun sanitize(input: String): String =
        input.replace(Regex("[\\r\\t]+"), " ")
            .map { ch -> if (ch.code in 32..126) ch else ' ' }
            .joinToString("")
}
