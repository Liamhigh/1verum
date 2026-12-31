package com.verumomnis.forensic

import android.app.Application
import com.verumomnis.forensic.chat.ChatArchiveManager
import com.verumomnis.forensic.chat.EmailParser
import com.verumomnis.forensic.chat.IncomingEvidenceAdvisor
import com.verumomnis.forensic.chat.IncomingItemKind
import com.verumomnis.forensic.chat.SealedEmailReplyBuilder
import com.verumomnis.forensic.chat.SuggestedActionType
import com.verumomnis.forensic.chat.VaultHistoryRecord
import com.verumomnis.forensic.model.OtsStatus
import com.verumomnis.forensic.research.OnDeviceTextCompleter
import com.verumomnis.forensic.seal.OpenTimestampsClient
import com.verumomnis.forensic.seal.SealedExportGateway
import com.verumomnis.forensic.ui.ChatMessage
import com.verumomnis.forensic.vault.EvidenceVault
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File
import javax.crypto.spec.SecretKeySpec

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class ChatPlusEmailArchiveTest {

    private val app: Application get() = RuntimeEnvironment.getApplication()

    private fun tempVault(): EvidenceVault = EvidenceVault(
        File(app.cacheDir, "chat-archive-test-" + System.nanoTime()),
        masterKeyProvider = { SecretKeySpec(ByteArray(32) { 7 }, "AES") }
    )

    private fun fakeOtsSuccess(): (ByteArray) -> OpenTimestampsClient.OtsResult = {
        val header = byteArrayOf(
            0x00, 0x4f, 0x70, 0x65, 0x6e, 0x54, 0x69, 0x6d, 0x65, 0x73, 0x74, 0x61, 0x6d, 0x70, 0x73,
            0x00, 0x00, 0x50, 0x72, 0x6f, 0x6f, 0x66, 0x00, 0xbf.toByte(), 0x89.toByte(), 0xe2.toByte()
        )
        OpenTimestampsClient.OtsResult.Success(
            calendar = "alice.btc.calendar.opentimestamps.org",
            proof = header,
            status = OtsStatus.PENDING
        )
    }

    @Test
    fun parsesMultipartEmlWithHeadersBodyAndAttachment() {
        val eml = listOf(
            "From: Jane Smith <jane@attorneys.co.za>",
            "To: Liam Highcock <liam@verumglobal.foundation>",
            "Date: Tue, 30 Dec 2026 09:15:00 +0200",
            "Subject: Re: Notice of Motion - Case 2026-179949",
            "MIME-Version: 1.0",
            "Content-Type: multipart/mixed; boundary=\"BOUND123\"",
            "",
            "--BOUND123",
            "Content-Type: text/plain; charset=UTF-8",
            "",
            "Dear Mr Highcock,",
            "Please confirm whether you received the amended lease annexure referenced in [2024] ZACC 12.",
            "--BOUND123",
            "Content-Type: application/pdf; name=\"Amended_Lease_Annexure.pdf\"",
            "Content-Disposition: attachment; filename=\"Amended_Lease_Annexure.pdf\"",
            "Content-Transfer-Encoding: base64",
            "",
            "JVBERi0xLjQK",
            "--BOUND123--"
        ).joinToString("\r\n")

        val parsed = EmailParser.parseBytes(
            fileName = "attorney_notice.eml",
            mimeType = "message/rfc822",
            rawBytes = eml.toByteArray(Charsets.UTF_8),
            sourceLabel = "Uploaded .eml"
        )

        assertEquals(IncomingItemKind.EMAIL, parsed.kind)
        assertTrue(parsed.sender.contains("jane@attorneys.co.za"))
        assertTrue(parsed.recipient.contains("liam@verumglobal.foundation"))
        assertEquals("Re: Notice of Motion - Case 2026-179949", parsed.subject)
        assertTrue(parsed.date.contains("30 Dec 2026"))
        assertTrue(parsed.bodyText.contains("amended lease annexure"))
        assertEquals(listOf("Amended_Lease_Annexure.pdf"), parsed.attachments)
        assertEquals(128, parsed.sha512.length)
    }

    @Test
    fun parsesNonEmailFileAsDocumentAndAdvisesProactively() {
        val docText = "Amended Lease Agreement signed by John Khumalo on 14 March 2024 regarding Margate premises."
        val parsed = EmailParser.parseBytes(
            fileName = "amended_lease.txt",
            mimeType = "text/plain",
            rawBytes = docText.toByteArray(Charsets.UTF_8),
            sourceLabel = "Uploaded file"
        )
        assertEquals(IncomingItemKind.DOCUMENT, parsed.kind)

        val vaultHistory = listOf(
            VaultHistoryRecord(
                documentName = "Original_Lease_2022.pdf",
                sealId = "VO-ABCD1234EF56",
                sha512 = "a".repeat(128),
                text = "Page 1 text",
                pageTexts = listOf(
                    "Cover page of lease bundle.",
                    "Clause 4: John Khumalo executed the Margate premises lease renewal on 14 March 2024."
                ),
                knownPersons = listOf("John Khumalo")
            )
        )

        val review = IncomingEvidenceAdvisor.review(parsed, vaultHistory)
        assertTrue(review.vaultMatches.isNotEmpty())
        val top = review.vaultMatches.first()
        assertEquals("Original_Lease_2022.pdf", top.documentName)
        assertEquals(2, top.pageNumber)
        assertEquals("John Khumalo", top.person)
        assertTrue(review.proactiveGuidance.contains("seal this file", ignoreCase = true))
        assertTrue(review.proactiveGuidance.contains("reserved for the court", ignoreCase = true))
        assertEquals(
            listOf(
                SuggestedActionType.SEAL_FILE,
                SuggestedActionType.RUN_FORENSIC_ANALYSIS,
                SuggestedActionType.DRAFT_SEALED_REPLY,
                SuggestedActionType.CHECK_CITATIONS
            ),
            review.suggestedActions.map { it.type }
        )
    }

    @Test
    fun rejectsBannedVerdictLanguageFromOnDeviceCompleter() {
        val parsed = EmailParser.parseSharedOrPastedText(
            text = "From: opposing@law.co.za\nSubject: Demand\n\nPlease respond to our demand regarding the lease.",
            sourceLabel = "Pasted email"
        )
        val hostileCompleter = OnDeviceTextCompleter { _, _ ->
            "This sender is guilty of fraud and perjury and intentionally deceived the court."
        }
        val review = IncomingEvidenceAdvisor.review(parsed, emptyList(), completer = hostileCompleter)
        assertFalse(IncomingEvidenceAdvisor.containsBannedLanguage(review.whatItSays))
        assertTrue(review.whatItSays.contains("Incoming email"))
    }

    @Test
    fun sealsIncomingEmailAndBuildsVerifiedSealedReplyPdf() {
        val vault = tempVault()
        val parsed = EmailParser.parseSharedOrPastedText(
            text = "From: Jane Smith <jane@attorneys.co.za>\nTo: Liam Highcock <liam@verumglobal.foundation>\nDate: 30 Dec 2026\nSubject: Lease Annexure Query\n\nPlease confirm whether John Khumalo signed the Margate premises lease renewal.",
            sourceLabel = "Shared from mail app"
        )
        val vaultHistory = listOf(
            VaultHistoryRecord(
                documentName = "Lease_Bundle_2024.pdf",
                sealId = "VO-112233445566",
                sha512 = "b".repeat(128),
                text = "John Khumalo signed the Margate premises lease renewal on 14 March 2024.",
                knownPersons = listOf("John Khumalo")
            )
        )
        val review = IncomingEvidenceAdvisor.review(parsed, vaultHistory)

        val sealedEvidence = SealedEmailReplyBuilder.sealIncomingItem(
            context = app,
            vault = vault,
            item = parsed,
            timestampMs = 1_767_160_000_000L,
            anchorDelivered = fakeOtsSuccess()
        )
        assertTrue(sealedEvidence.sealedPdfFile.isFile)
        assertTrue(SealedExportGateway.verifySealedPdf(sealedEvidence.sealedPdfFile.readBytes()).isSealed)
        assertEquals(OtsStatus.PENDING, sealedEvidence.otsStatus)

        // Step 1: Propose reply (on-screen only — nothing sealed or written to vault)
        val reportsBefore = vault.reportsSealed.listFiles()?.size ?: 0
        val proposalV1 = SealedEmailReplyBuilder.proposeReply(
            review = review,
            senderDisplayName = "Liam Highcock"
        )
        assertEquals(1, proposalV1.version)
        assertEquals(reportsBefore, vault.reportsSealed.listFiles()?.size ?: 0)

        // Step 2: Revise in chat -> Version 2 (still unsealed)
        val proposalV2 = SealedEmailReplyBuilder.proposeReply(
            review = review,
            senderDisplayName = "Liam Highcock",
            userInstruction = "Please also request confirmation within 7 days.",
            previousProposal = proposalV1
        )
        assertEquals(2, proposalV2.version)
        assertTrue(proposalV2.bodyParagraphs.any { it.contains("7 days") })
        assertEquals(reportsBefore, vault.reportsSealed.listFiles()?.size ?: 0)

        // Step 3: User taps Approve and seal -> final PDF with NO draft wording
        val finalRawPdf = SealedEmailReplyBuilder.renderFinalReplyPdf(proposalV2, "31 December 2026 07:20 SAST (UTC+2)")
        val extractedText = com.tom_roush.pdfbox.pdmodel.PDDocument.load(finalRawPdf).use { doc ->
            com.tom_roush.pdfbox.text.PDFTextStripper().getText(doc)
        }
        assertFalse("Final sealed reply PDF must not contain 'draft' wording", extractedText.contains("draft", ignoreCase = true))

        val reply = SealedEmailReplyBuilder.approveAndSealReply(
            context = app,
            vault = vault,
            proposal = proposalV2,
            timestampMs = 1_767_160_060_000L,
            anchorDelivered = fakeOtsSuccess()
        )
        assertEquals(2, reply.version)
        assertTrue(reply.sealedPdfFile.isFile)
        assertTrue(SealedExportGateway.verifySealedPdf(reply.sealedPdfFile.readBytes()).isSealed)
        assertEquals("Re: Lease Annexure Query", reply.subject)
        assertTrue(reply.recipient.contains("jane@attorneys.co.za"))
        assertEquals(1, reply.anchoredReferenceCount)
        assertEquals(OtsStatus.PENDING, reply.otsStatus)
    }

    @Test
    fun archivesChatSessionAsSealedPdfAndEncryptedVaultRecord() {
        val vault = tempVault()
        val messages = listOf(
            ChatMessage("Verum Omnis", "Welcome to Ask Verum Omnis.", fromUser = false, timestampMs = 1_767_160_000_000L),
            ChatMessage("You", "Please review the email from Jane Smith about the lease renewal.", fromUser = true, timestampMs = 1_767_160_010_000L),
            ChatMessage("Verum Omnis", "I found 1 matching vault record: Lease_Bundle_2024.pdf (p. 1, John Khumalo).", fromUser = false, timestampMs = 1_767_160_020_000L)
        )

        val archived = ChatArchiveManager.archiveSession(
            context = app,
            vault = vault,
            messages = messages,
            timestampMs = 1_767_160_030_000L,
            anchorDelivered = fakeOtsSuccess()
        )

        assertEquals(3, archived.messageCount)
        assertTrue(archived.sealId.startsWith("VO-"))
        val resolvedPdf = ChatArchiveManager.resolveSealedPdf(vault, archived)
        assertNotNull(resolvedPdf)
        assertTrue(SealedExportGateway.verifySealedPdf(resolvedPdf!!.readBytes()).isSealed)

        val listed = ChatArchiveManager.listArchivedSessions(vault)
        assertEquals(1, listed.size)
        assertEquals(archived.sessionId, listed.first().sessionId)
        assertEquals(3, listed.first().messages.size)
    }
}
