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

/**
 * Unapproved on-screen reply proposal shown read-only inside chat.
 * Never written to disk, never sealed, never copied out, and never exported.
 * Becomes a final sealed PDF ONLY when the user explicitly taps "Approve and seal".
 */
data class ProposedEmailReply(
    val replyId: String,
    val version: Int,
    val recipient: String,
    val senderName: String,
    val subject: String,
    val bodyParagraphs: List<String>,
    val vaultAnchors: List<VaultHistoryAnchor>,
    val incomingItem: ParsedIncomingItem,
    val revisionNote: String = "Initial proposal"
)

data class SealedEmailReplyResult(
    val replyId: String,
    val version: Int,
    val sealId: String,
    val recipient: String,
    val subject: String,
    val sealedAtSast: String,
    val anchoredReferenceCount: Int,
    val sealedPdfFile: File,
    val otsProofFile: File?,
    val otsStatus: OtsStatus,
    val otsMessage: String
)

/**
 * Seals incoming emails/files into the vault, proposes on-screen replies for revision in chat,
 * and — only after explicit user approval — renders and seals the final Verum Omnis reply PDF
 * with NO draft wording.
 *
 * Strict rules:
 *   - Unapproved proposals exist on-screen only (no copy-out, no share, no export, never sealed).
 *   - Final approved reply output is ONLY a sealed navy-and-gold Verum Omnis PDF with NO "draft"
 *     label or wording anywhere, exportable strictly via [SealedExportGateway].
 *   - Verum Omnis never sends email itself.
 *   - Paralegal framing (AI and Forensic Engine Standard v2.0, VO-98209308AC65): anchored to document, page, person,
 *     and email headers; no accusations, no verdicts, no intent claims; documented facts are stated as fact, and only inferences are labelled [I].
 */
object SealedEmailReplyBuilder {

    private val NAVY = floatArrayOf(0.05f, 0.11f, 0.21f)
    private val GOLD = floatArrayOf(0.82f, 0.65f, 0.28f)
    private val BODY = floatArrayOf(0.12f, 0.14f, 0.18f)
    private val MUTED = floatArrayOf(0.38f, 0.43f, 0.49f)

    private val SAST_ZONE: ZoneId = ZoneId.of("Africa/Johannesburg")
    private val SAST_FMT: DateTimeFormatter =
        DateTimeFormatter.ofPattern("d MMMM uuuu HH:mm 'SAST (UTC+2)'", Locale.ENGLISH)

    /**
     * Seal an incoming email or uploaded file into the user's vault as evidence.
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

        val (otsStatus, otsMsg, _) = submitOtsWithFile(vault, sealed.sealId, sealed.sealedPdf, anchorDelivered)
        return SealedItemStatus.Sealed(
            sealId = sealed.sealId,
            sealedPdfFile = sealedFile,
            otsStatus = otsStatus,
            otsMessage = otsMsg
        )
    }

    /**
     * Step 1 & 2: Generate an on-screen proposed reply (or revised version) for review in chat.
     * Nothing is sealed, written to disk, or exported here.
     */
    fun proposeReply(
        review: IncomingEvidenceReview,
        senderDisplayName: String = "Liam Highcock",
        userInstruction: String = "",
        previousProposal: ProposedEmailReply? = null,
        completer: OnDeviceTextCompleter? = null
    ): ProposedEmailReply {
        val item = review.item
        val replyId = previousProposal?.replyId ?: ("REPLY-" + item.id.uppercase(Locale.ENGLISH).take(8))
        val version = (previousProposal?.version ?: 0) + 1
        val replySubject = previousProposal?.subject ?: buildReplySubject(item)
        val replyRecipient = previousProposal?.recipient ?: item.sender.ifBlank { "Addressee" }
        val bodyParagraphs = composeParalegalBody(
            review = review,
            senderDisplayName = senderDisplayName,
            userInstruction = userInstruction,
            previousParagraphs = previousProposal?.bodyParagraphs.orEmpty(),
            completer = completer
        ).let { paras ->
            // A revision request is an instruction to the app, never letter text.
            if (userInstruction.isBlank()) paras else paras.mapNotNull { removeInstructionText(it, userInstruction) }
        }
        val note = if (userInstruction.isBlank()) {
            "Initial proposal"
        } else {
            "Revised per request: " + userInstruction.trim().take(120)
        }
        return ProposedEmailReply(
            replyId = replyId,
            version = version,
            recipient = replyRecipient,
            senderName = senderDisplayName,
            subject = replySubject,
            bodyParagraphs = bodyParagraphs,
            vaultAnchors = review.vaultMatches,
            incomingItem = item,
            revisionNote = note
        )
    }

    /**
     * Step 3: User tapped "Approve and seal". Renders the FINAL navy-and-gold Verum Omnis reply PDF
     * with NO draft wording, auto-seals via VO-SEAL2, verifies self-integrity, persists in
     * reports/sealed, and submits to OpenTimestamps.
     */
    fun approveAndSealReply(
        context: Context,
        vault: EvidenceVault,
        proposal: ProposedEmailReply,
        timestampMs: Long = System.currentTimeMillis(),
        anchorDelivered: (ByteArray) -> OpenTimestampsClient.OtsResult = { bytes ->
            OpenTimestampsClient.submitDeliveredFile(bytes)
        }
    ): SealedEmailReplyResult {
        runCatching { PDFBoxResourceLoader.init(context.applicationContext) }
        vault.initialize()

        val sastDate = SAST_FMT.format(Instant.ofEpochMilli(timestampMs).atZone(SAST_ZONE))
        val rawPdf = renderFinalReplyPdf(proposal = proposal, sealedAtSast = sastDate)

        val options = DocumentSealer.SealOptions(
            timestampMs = timestampMs,
            sealType = "private",
            originalName = "VerumOmnis_SealedReply_" + proposal.replyId + ".pdf",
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

        val safeId = proposal.replyId.replace(Regex("[^A-Za-z0-9._-]+"), "_")
        val fileName = "email_reply_" + safeId + "_" + sealed.sealId + "_sealed.pdf"
        val finalName = if (File(vault.reportsSealed, fileName).exists()) {
            "email_reply_" + safeId + "_" + sealed.sealId + "_" + timestampMs + "_sealed.pdf"
        } else fileName
        vault.storeSealedReport(finalName, sealed.sealedPdf)
        val sealedFile = File(vault.reportsSealed, finalName)

        val (otsStatus, otsMsg, otsFile) = submitOtsWithFile(vault, sealed.sealId, sealed.sealedPdf, anchorDelivered)
        return SealedEmailReplyResult(
            replyId = proposal.replyId,
            version = proposal.version,
            sealId = sealed.sealId,
            recipient = proposal.recipient,
            subject = proposal.subject,
            sealedAtSast = sastDate,
            anchoredReferenceCount = proposal.vaultAnchors.size,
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
            blocks = blocks
        )
    }

    /**
     * Renders the FINAL approved correspondence PDF. Contains NO "draft" banner or wording anywhere.
     */
    internal fun renderFinalReplyPdf(
        proposal: ProposedEmailReply,
        sealedAtSast: String
    ): ByteArray {
        val incoming = proposal.incomingItem
        val anchors = proposal.vaultAnchors
        val blocks = buildList<PdfBlock> {
            add(PdfBlock.Heading("1. CORRESPONDENCE DETAILS"))
            add(PdfBlock.Body("Reference: " + proposal.replyId))
            add(PdfBlock.Body("Date: " + sealedAtSast))
            add(PdfBlock.Body("To: " + proposal.recipient))
            add(PdfBlock.Body("From: " + proposal.senderName))
            add(PdfBlock.Body("Subject: " + proposal.subject))
            if (incoming.kind == IncomingItemKind.EMAIL) {
                // Only print the header fields the email actually has; never "Unknown" or "Undated".
                val headerParts = buildList {
                    if (incoming.sender.isNotBlank()) add("From: " + incoming.sender.trim())
                    if (incoming.recipient.isNotBlank()) add("To: " + incoming.recipient.trim())
                    if (incoming.date.isNotBlank()) add("Date: " + incoming.date.trim())
                    val subject = incoming.subject.ifBlank { incoming.fileName }
                    if (subject.isNotBlank()) add("Subject: " + subject.trim())
                }
                if (headerParts.isNotEmpty()) {
                    add(PdfBlock.Body("In reply to email — " + headerParts.joinToString(" | "), muted = true))
                }
            } else {
                add(PdfBlock.Body("In reply to document: " + incoming.fileName + " (SHA-512 prefix: " + incoming.sha512.take(24) + "...)", muted = true))
            }

            add(PdfBlock.Heading("2. RESPONSE"))
            for (para in proposal.bodyParagraphs) {
                // Last guard before sealing: drop any paragraph that is only the revision request.
                val safe = if (proposal.revisionNote.startsWith(REVISION_NOTE_PREFIX))
                    removeInstructionText(para, proposal.revisionNote.removePrefix(REVISION_NOTE_PREFIX)) else para
                if (safe != null) add(PdfBlock.Body(safe))
            }

            add(PdfBlock.Heading("3. ANCHORED VAULT RECORD REFERENCES"))
            if (anchors.isEmpty()) {
                add(PdfBlock.Body("No prior sealed vault documents matched this correspondence at the time of sealing.", muted = true))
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
                "This correspondence was approved by the sender and cryptographically sealed with Verum Omnis " +
                    "(AI and Forensic Engine Standard v2.0, seal VO-98209308AC65) for attachment to email. Verum Omnis never sends " +
                    "email on the sender's behalf, never accuses any person, and makes no finding of guilt or intent. " +
                    "The verdict on any named person is reserved for the court. A seal proves the truth of the record " +
                    "as it existed at the anchored timestamp."
            ))
        }

        return renderNavyGoldPdf(
            bannerTitle = "VERUM OMNIS — SEALED CORRESPONDENCE",
            bannerSubtitle = "APPROVED SEALED REPLY · CRYPTOGRAPHICALLY ANCHORED",
            blocks = blocks
        )
    }

    private fun composeParalegalBody(
        review: IncomingEvidenceReview,
        senderDisplayName: String,
        userInstruction: String,
        previousParagraphs: List<String>,
        completer: OnDeviceTextCompleter?
    ): List<String> {
        val base = if (previousParagraphs.isNotEmpty()) previousParagraphs
            else buildDeterministicReplyParagraphs(review, senderDisplayName)
        val deterministic = if (userInstruction.isBlank()) base else applyRevisionInstruction(base, userInstruction)
        if (completer == null) return deterministic

        val prompt = buildString {
            appendLine(ConstitutionalPrompt.communicatorStandard())
            appendLine("TASK: Write a formal, neutral correspondence reply letter (3-4 short paragraphs) as a paralegal.")
            appendLine("RULES: Anchor factual statements to the listed vault documents (document name, page, person). State documented facts as fact, never softened to might, possibly, appears to or suggests; label only an inference [I]. No accusations, no verdicts, no intent claims. Do NOT write the word 'draft' in the letter. State clearly that any verdict on named persons is reserved for the court.")
            if (previousParagraphs.isNotEmpty()) {
                appendLine("Previous version:")
                appendLine(previousParagraphs.joinToString("\n\n").take(1200))
            }
            if (userInstruction.isNotBlank()) {
                appendLine("User revision instruction: " + userInstruction.take(400))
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
        val echoesInstruction = userInstruction.isNotBlank() &&
            paras.any { p -> removeInstructionText(p, userInstruction) != p }
        return if (paras.size >= 2 && !echoesInstruction &&
            paras.none { IncomingEvidenceAdvisor.containsBannedLanguage(it) || it.contains("draft", ignoreCase = true) }) {
            paras
        } else {
            deterministic
        }
    }

    const val REVISION_NOTE_PREFIX = "Revised per request: "

    private fun normalizeForMatch(text: String): String =
        text.lowercase(Locale.ENGLISH).replace(Regex("[^a-z0-9]+"), " ").trim()

    /**
     * Returns [paragraph] without the user's revision request, or null if nothing else is left.
     * Used so an instruction such as "Please make it shorter" can never be printed in the letter.
     */
    internal fun removeInstructionText(paragraph: String, instruction: String): String? {
        val needle = normalizeForMatch(instruction)
        if (needle.length < 6) return paragraph
        if (!normalizeForMatch(paragraph).contains(needle)) return paragraph
        val kept = paragraph.lines().filterNot { normalizeForMatch(it).contains(needle) }
            .joinToString("\n").trim()
            .removeSuffix("Additional point noted for the record:").trim()
        if (kept.isBlank() || normalizeForMatch(kept).contains(needle)) return null
        return kept
    }

    private val NUMBER_WORDS = mapOf(
        "one" to 1, "two" to 2, "three" to 3, "four" to 4, "five" to 5, "six" to 6, "seven" to 7,
        "eight" to 8, "nine" to 9, "ten" to 10, "fourteen" to 14, "thirty" to 30
    )

    private fun requestedDays(instruction: String): Int? {
        val m = Regex(
            "(?:within|in)\\s+(\\d{1,3}|one|two|three|four|five|six|seven|eight|nine|ten|fourteen|thirty)\\s+(?:business\\s+|working\\s+|calendar\\s+)?days",
            RegexOption.IGNORE_CASE
        ).find(instruction) ?: return null
        val raw = m.groupValues[1].lowercase(Locale.ENGLISH)
        return raw.toIntOrNull() ?: NUMBER_WORDS[raw]
    }

    private fun addedContent(instruction: String): String? {
        Regex("[\"\u201C]([^\"\u201D]{3,400})[\"\u201D]").find(instruction)?.let { return it.groupValues[1].trim() }
        val m = Regex(
            "^(?:please\\s+)?(?:also\\s+)?(?:add|include|mention|state|say|note)\\s+(?:that\\s+|a\\s+line\\s+(?:that|saying)\\s+)?(.+)$",
            setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)
        ).find(instruction.trim()) ?: return null
        return m.groupValues[1].trim().trimEnd('.').takeIf { it.length >= 3 }
    }

    private fun isSignOff(p: String): Boolean =
        p.startsWith("Yours faithfully") || p.startsWith("Yours sincerely") || p.startsWith("Kind regards")

    private fun isReservation(p: String): Boolean = p.startsWith("All rights remain strictly reserved")

    /**
     * Applies a revision request to the previous letter. The request itself is never written into
     * the letter: style requests change the wording, content requests ("add that ...") add only the
     * content the user asked for, and anything else leaves the letter unchanged.
     */
    internal fun applyRevisionInstruction(previous: List<String>, instruction: String): List<String> {
        val lower = instruction.lowercase(Locale.ENGLISH)
        var paras = previous.filter { it.isNotBlank() }.toMutableList()

        fun insertBeforeClosing(text: String) {
            val idx = paras.indexOfFirst { isReservation(it) || isSignOff(it) }.let { if (it < 0) paras.size else it }
            paras.add(idx, text)
        }

        if (Regex("\\b(shorter|shorten|brief|briefer|concise|trim)\\b").containsMatchIn(lower)) {
            paras = paras.map { p ->
                when {
                    p.startsWith("Receipt is acknowledged") ->
                        p.replace(" This correspondence has been preserved in a cryptographically sealed record.", "")
                    p.startsWith("The points raised in your correspondence are noted") ->
                        "The points raised in your correspondence are noted for the record."
                    p.startsWith("The matters raised have been cross-referenced") ->
                        p.replace(" Each point referenced in this reply is anchored to the specific document and page listed in Section 3 below.", "")
                    isReservation(p) ->
                        "All rights remain strictly reserved. Any verdict concerning any named person remains reserved for the court."
                    else -> p
                }
            }.toMutableList()
        }

        requestedDays(lower)?.let { days ->
            val sentence = "Kindly respond within " + days + " day" + (if (days == 1) "" else "s") + " of the date of this letter."
            val existing = paras.indexOfFirst { Regex("within \\d+ days? of the date of this letter").containsMatchIn(it) }
            if (existing >= 0) paras[existing] = sentence else insertBeforeClosing(sentence)
        }

        if (Regex("\\b(firmer|firm|stronger|stern|stricter)\\b").containsMatchIn(lower)) {
            val firm = "All rights remain strictly reserved, and a written response is expected. Any factual assessment or verdict concerning any named person remains reserved for the appropriate forum or court."
            val i = paras.indexOfFirst { isReservation(it) }
            if (i >= 0) paras[i] = firm else insertBeforeClosing(firm)
        } else if (Regex("\\b(softer|gentler|friendlier|politer)\\b").containsMatchIn(lower)) {
            val soft = "All rights remain strictly reserved. Any factual assessment or verdict concerning any named person remains reserved for the appropriate forum or court. Thank you for your attention to this matter."
            val i = paras.indexOfFirst { isReservation(it) }
            if (i >= 0) paras[i] = soft else insertBeforeClosing(soft)
        }

        if (Regex("\\bformal\\b").containsMatchIn(lower)) {
            paras = paras.map { if (it.startsWith("Dear Sir / Madam")) "Dear Sir or Madam," else it }.toMutableList()
        }

        val contentRequest = Regex("^(?:please\\s+)?(?:also\\s+)?(?:add|include|mention|state|say|note)\\b", RegexOption.IGNORE_CASE)
            .containsMatchIn(instruction.trim())
        if (contentRequest) {
            addedContent(instruction)?.let { content ->
                val sentence = content.replaceFirstChar { it.uppercase() } + "."
                if (paras.none { it.contains(sentence) }) insertBeforeClosing(sentence)
            }
        }
        return paras
    }


    private fun buildDeterministicReplyParagraphs(
        review: IncomingEvidenceReview,
        senderDisplayName: String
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
                "which matches the following archived material: " + refs + ". " +
                "Each point referenced in this reply is anchored to the specific document and page listed in Section 3 below."
        } else {
            out += "The points raised in your correspondence are noted for the record. " +
                "Supporting documentary references may be supplemented from the sealed archive as required."
        }

        out += "All rights remain strictly reserved. Any factual assessment or verdict concerning any named person " +
            "remains reserved for the appropriate forum or court."
        out += "Yours faithfully,\n" + senderDisplayName
        return out
    }

    private fun buildReplySubject(item: ParsedIncomingItem): String {
        val base = item.subject.ifBlank { item.fileName }.trim()
        return if (base.startsWith("Re:", ignoreCase = true)) base else "Re: $base"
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
        blocks: List<PdfBlock>
    ): ByteArray {
        val margin = 44f
        val pageW = PDRectangle.A4.width
        val pageH = PDRectangle.A4.height

        return PDDocument().use { doc ->
            var page = PDPage(PDRectangle.A4)
            doc.addPage(page)
            var cs = PDPageContentStream(doc, page)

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
