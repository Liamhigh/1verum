package com.verumomnis.forensic.chat

import android.content.Context
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.verumomnis.forensic.model.OtsStatus
import com.verumomnis.forensic.seal.DocumentSealer
import com.verumomnis.forensic.seal.OpenTimestampsClient
import com.verumomnis.forensic.seal.SealedExportGateway
import com.verumomnis.forensic.ui.ChatMessage
import com.verumomnis.forensic.vault.EvidenceVault
import java.io.File
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Base64
import java.util.Locale
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@Serializable
data class ArchivedChatMessage(
    val author: String,
    val text: String,
    val fromUser: Boolean,
    val timestampIso: String,
    val timestampSast: String
)

@Serializable
data class ArchivedChatSession(
    val sessionId: String,
    val title: String,
    val createdAtIso: String,
    val archivedAtIso: String,
    val archivedAtSast: String,
    val messageCount: Int,
    val messages: List<ArchivedChatMessage>,
    val sealId: String,
    val sealedPdfPath: String,
    val otsStatus: OtsStatus,
    val otsMessage: String
)

/**
 * Archives Ask Verum Omnis chat sessions into the Evidence Vault as sealed VO-SEAL2 PDFs
 * plus AES-256-GCM encrypted read-only session records under vault/chat_sessions/.
 */
object ChatArchiveManager {

    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val SAST_ZONE: ZoneId = ZoneId.of("Africa/Johannesburg")
    private val SAST_FMT: DateTimeFormatter =
        DateTimeFormatter.ofPattern("d MMM uuuu HH:mm 'SAST'", Locale.ENGLISH)

    fun archiveSession(
        context: Context,
        vault: EvidenceVault,
        messages: List<ChatMessage>,
        sessionTitle: String? = null,
        timestampMs: Long = System.currentTimeMillis(),
        anchorDelivered: (ByteArray) -> OpenTimestampsClient.OtsResult = { bytes ->
            OpenTimestampsClient.submitDeliveredFile(bytes)
        }
    ): ArchivedChatSession {
        require(messages.isNotEmpty()) { "Cannot archive an empty chat session." }
        runCatching { PDFBoxResourceLoader.init(context.applicationContext) }
        vault.initialize()

        val archivedAt = Instant.ofEpochMilli(timestampMs)
        val archivedSast = SAST_FMT.format(archivedAt.atZone(SAST_ZONE))
        val firstTs = Instant.ofEpochMilli(messages.first().timestampMs)
        val sessionId = "CHAT-" + timestampMs.toString(16).uppercase(Locale.ENGLISH)

        val derivedTitle = sessionTitle?.takeIf { it.isNotBlank() }
            ?: messages.firstOrNull { it.fromUser }?.text?.trim()?.take(64)
            ?: "Ask Verum Omnis chat ($archivedSast)"

        val archivedMessages = messages.map { msg ->
            val inst = Instant.ofEpochMilli(msg.timestampMs)
            ArchivedChatMessage(
                author = msg.author,
                text = msg.text,
                fromUser = msg.fromUser,
                timestampIso = inst.toString(),
                timestampSast = SAST_FMT.format(inst.atZone(SAST_ZONE))
            )
        }

        val rawPdf = renderChatTranscriptPdf(sessionId, derivedTitle, archivedSast, archivedMessages)
        val options = DocumentSealer.SealOptions(
            timestampMs = timestampMs,
            sealType = "private",
            originalName = "VerumOmnis_ChatArchive_" + sessionId + ".pdf",
            anchorToBlockchain = false
        )
        val sealed = runCatching {
            DocumentSealer.sealWithBundledWatermark(context, rawPdf, options)
        }.getOrElse {
            DocumentSealer.seal(rawPdf, options, watermarkPng = null)
        }
        check(sealed.pageErrors == 0) {
            "Chat archive PDF sealing failed: " + sealed.pageErrors + " page(s) could not be embedded."
        }
        val verify = SealedExportGateway.verifySealedPdf(sealed.sealedPdf)
        check(verify.isSealed) {
            "Chat archive failed VO-SEAL2 verification: $verify"
        }

        val fileName = "chat_archive_" + sessionId + "_" + sealed.sealId + "_sealed.pdf"
        vault.storeSealedReport(fileName, sealed.sealedPdf)
        val sealedFile = File(vault.reportsSealed, fileName)
        val relPath = vault.documentPath(sealedFile)

        val (otsStatus, otsMsg) = when (val ots = runCatching { anchorDelivered(sealed.sealedPdf) }.getOrElse {
            OpenTimestampsClient.OtsResult.Failure(it.message ?: "OTS error", OtsStatus.FAILED)
        }) {
            is OpenTimestampsClient.OtsResult.Success -> {
                if (ots.proof.isNotEmpty()) {
                    vault.storeOtsProof(sealed.sealId, Base64.getEncoder().encodeToString(ots.proof))
                    File(vault.seals, sealed.sealId + "_delivered.ots").writeBytes(ots.proof)
                }
                ots.status to ("OpenTimestamps calendar accepted digest (" + ots.calendar.ifBlank { "public calendar" } + ").")
            }
            is OpenTimestampsClient.OtsResult.Failure ->
                ots.status to ("Sharing held: OpenTimestamps calendar did not accept digest yet (" + ots.error + ").")
        }

        val session = ArchivedChatSession(
            sessionId = sessionId,
            title = derivedTitle,
            createdAtIso = firstTs.toString(),
            archivedAtIso = archivedAt.toString(),
            archivedAtSast = archivedSast,
            messageCount = archivedMessages.size,
            messages = archivedMessages,
            sealId = sealed.sealId,
            sealedPdfPath = relPath,
            otsStatus = otsStatus,
            otsMessage = otsMsg
        )

        val encoded = json.encodeToString(ArchivedChatSession.serializer(), session)
        vault.storeChatSession("archive_" + sessionId + ".json", encoded, vault.defaultMasterKey())
        return session
    }

    /** List all archived chat sessions from the vault (decrypted read-only), newest first. */
    fun listArchivedSessions(vault: EvidenceVault): List<ArchivedChatSession> {
        val dir = vault.chatSessions
        if (!dir.isDirectory) return emptyList()
        val key = runCatching { vault.defaultMasterKey() }.getOrNull() ?: return emptyList()
        return dir.listFiles { f -> f.isFile && f.name.startsWith("archive_") && f.name.endsWith(".enc") }
            .orEmpty()
            .mapNotNull { file ->
                runCatching {
                    val raw = vault.readChatSession(file.name, key)
                    json.decodeFromString(ArchivedChatSession.serializer(), raw)
                }.getOrNull()
            }
            .sortedByDescending { it.archivedAtIso }
    }

    fun resolveSealedPdf(vault: EvidenceVault, session: ArchivedChatSession): File? =
        runCatching { vault.resolveDocumentPath(session.sealedPdfPath) }
            .getOrNull()
            ?.takeIf { it.isFile && it.length() > 0 }

    internal fun renderChatTranscriptPdf(
        sessionId: String,
        title: String,
        archivedAtSast: String,
        messages: List<ArchivedChatMessage>
    ): ByteArray {
        val blocks = buildList<SealedEmailReplyBuilder.PdfBlock> {
            add(SealedEmailReplyBuilder.PdfBlock.Heading("1. ARCHIVED CHAT SESSION METADATA"))
            add(SealedEmailReplyBuilder.PdfBlock.Body("Session ID: " + sessionId))
            add(SealedEmailReplyBuilder.PdfBlock.Body("Title: " + title))
            add(SealedEmailReplyBuilder.PdfBlock.Body("Archived: " + archivedAtSast))
            add(SealedEmailReplyBuilder.PdfBlock.Body("Messages: " + messages.size))

            add(SealedEmailReplyBuilder.PdfBlock.Heading("2. TIMESTAMPED TRANSCRIPT"))
            for (msg in messages) {
                val role = if (msg.fromUser) "USER" else msg.author.uppercase(Locale.ENGLISH)
                add(SealedEmailReplyBuilder.PdfBlock.Body("[" + msg.timestampSast + "] " + role, bold = true))
                add(SealedEmailReplyBuilder.PdfBlock.Body(msg.text, indent = 8f))
            }

            add(SealedEmailReplyBuilder.PdfBlock.Heading("3. INTEGRITY NOTICE"))
            add(SealedEmailReplyBuilder.PdfBlock.Body(
                "This chat transcript was archived and cryptographically sealed inside the Verum Omnis Evidence Vault. " +
                    "A seal proves the truth of the record as it existed at the anchored timestamp. " +
                    "Export or sharing is permitted only as this sealed PDF via the Verum Omnis export gateway."
            ))
        }
        return SealedEmailReplyBuilder.renderNavyGoldPdf(
            bannerTitle = "VERUM OMNIS — ARCHIVED CHAT TRANSCRIPT",
            bannerSubtitle = "READ-ONLY SEALED VAULT RECORD",
            draftBanner = null,
            blocks = blocks
        )
    }
}
