package com.verumomnis.forensic

import android.Manifest
import android.app.Application
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performScrollTo
import com.github.takahirom.roborazzi.captureRoboImage
import com.verumomnis.forensic.chat.ArchivedChatMessage
import com.verumomnis.forensic.chat.ArchivedChatSession
import com.verumomnis.forensic.chat.EmailParser
import com.verumomnis.forensic.chat.IncomingEvidenceAdvisor
import com.verumomnis.forensic.chat.SealedEmailReplyBuilder
import com.verumomnis.forensic.chat.SealedEmailReplyResult
import com.verumomnis.forensic.chat.VaultHistoryRecord
import com.verumomnis.forensic.identity.IdentityService
import com.verumomnis.forensic.identity.InMemoryIdentityKeyStore
import com.verumomnis.forensic.model.OtsStatus
import com.verumomnis.forensic.ui.ChatPlusBottomSheetContent
import com.verumomnis.forensic.ui.VaultRedesignScreen
import com.verumomnis.forensic.ui.VerumApp
import com.verumomnis.forensic.ui.VerumViewModel
import com.verumomnis.forensic.ui.theme.VerumOmnisTheme
import com.verumomnis.forensic.vault.EvidenceVault
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import javax.crypto.spec.SecretKeySpec

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], qualifiers = "w411dp-h891dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ChatPlusEmailArchiveUiTest {

    @get:Rule val compose = createComposeRule()

    private val app: Application get() = RuntimeEnvironment.getApplication()

    private val shotsDir: File
        get() = File(
            (System.getenv("CHAT_EMAIL_SHOTS_DIR")?.takeIf { it.isNotBlank() }
                ?: System.getProperty("chatEmailShotsDir"))
                ?: File(app.cacheDir, "chat-email-shots").absolutePath
        ).apply { mkdirs() }

    @Before
    fun setup() {
        shadowOf(app).grantPermissions(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.CAMERA)
    }

    private fun newVm(): VerumViewModel {
        val v = EvidenceVault(
            File(app.cacheDir, "chat-ui-vault-" + System.nanoTime()),
            masterKeyProvider = { SecretKeySpec(ByteArray(32) { 5 }, "AES") }
        )
        return VerumViewModel(app, IdentityService(app, InMemoryIdentityKeyStore()), vault = v, seedSampleCase = false)
    }

    @Test
    fun capturesChatPlusBottomSheet() {
        compose.setContent {
            VerumOmnisTheme {
                ChatPlusBottomSheetContent(
                    hasMessagesToArchive = true,
                    hasVaultDocuments = true,
                    onDeepResearch = {},
                    onUploadFileOrEmail = {},
                    onPasteEmail = {},
                    onCheckCitations = {},
                    onAttachVaultDoc = {},
                    onArchiveChat = {}
                )
            }
        }
        compose.waitForIdle()
        compose.onNodeWithText("Deep research").assertIsDisplayed()
        compose.onNodeWithText("Upload file or email").assertIsDisplayed()
        compose.onNodeWithText("Check citations").assertIsDisplayed()
        compose.onNodeWithText("Attach a vault document").assertIsDisplayed()
        compose.onNodeWithText("Archive chat").assertIsDisplayed()
        compose.onRoot().captureRoboImage(File(shotsDir, "01_chat_plus_sheet.png").absolutePath)
    }

    @Test
    fun capturesEmailReviewCardWithOneTapActions() {
        val vm = newVm()
        val parsed = EmailParser.parseSharedOrPastedText(
            text = "From: Jane Smith <jane@attorneys.co.za>\nTo: Liam Highcock <liam@verumglobal.foundation>\nDate: 30 Dec 2026\nSubject: Re: Amended Lease Annexure\n\nPlease confirm whether John Khumalo signed the Margate premises lease renewal referenced in [2024] ZACC 12.",
            sourceLabel = "Uploaded .eml"
        )
        val review = IncomingEvidenceAdvisor.review(
            item = parsed,
            vaultHistory = listOf(
                VaultHistoryRecord(
                    documentName = "Lease_Bundle_2024.pdf",
                    sealId = "VO-8F41C209A1B2",
                    sha512 = "a".repeat(128),
                    text = "Clause 4: John Khumalo signed the Margate premises lease renewal on 14 March 2024.",
                    knownPersons = listOf("John Khumalo")
                )
            )
        )
        vm.setChatEmailUiPreview(incomingReview = review)

        compose.setContent { VerumOmnisTheme { VerumApp(vm, initialScreen = "CHAT") } }
        compose.waitForIdle()
        compose.onNodeWithText("INCOMING EMAIL REVIEW").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Seal this email").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Draft a sealed reply").performScrollTo().assertIsDisplayed()
        compose.onRoot().captureRoboImage(File(shotsDir, "02_email_review_card.png").absolutePath)
    }

    @Test
    fun capturesProposedReplyCardOnScreenOnly() {
        val vm = newVm()
        val parsed = EmailParser.parseSharedOrPastedText(
            text = "From: Jane Smith <jane@attorneys.co.za>\nTo: Liam Highcock <liam@verumglobal.foundation>\nDate: 30 Dec 2026\nSubject: Re: Amended Lease Annexure\n\nPlease confirm whether John Khumalo signed the Margate premises lease renewal.",
            sourceLabel = "Uploaded .eml"
        )
        val review = IncomingEvidenceAdvisor.review(
            item = parsed,
            vaultHistory = listOf(
                VaultHistoryRecord(
                    documentName = "Lease_Bundle_2024.pdf",
                    sealId = "VO-8F41C209A1B2",
                    sha512 = "a".repeat(128),
                    text = "Clause 4: John Khumalo signed the Margate premises lease renewal on 14 March 2024.",
                    knownPersons = listOf("John Khumalo")
                )
            )
        )
        val proposal = SealedEmailReplyBuilder.proposeReply(
            review = review,
            senderDisplayName = "Liam Highcock",
            userInstruction = "Request confirmation within 7 days."
        )
        vm.setChatEmailUiPreview(proposedEmailReply = proposal)

        compose.setContent { VerumOmnisTheme { VerumApp(vm, initialScreen = "CHAT") } }
        compose.waitForIdle()
        compose.onNodeWithText("PROPOSED REPLY · VERSION 1").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Approve and seal").performScrollTo().assertIsDisplayed()
        compose.onRoot().captureRoboImage(File(shotsDir, "03_proposed_reply_card.png").absolutePath)
    }

    @Test
    fun capturesSealedEmailReplyCard() {
        val vm = newVm()
        val reply = SealedEmailReplyResult(
            replyId = "REPLY-90A1B2C3",
            version = 2,
            sealId = "VO-7E319B04C5D6",
            recipient = "Jane Smith <jane@attorneys.co.za>",
            subject = "Re: Amended Lease Annexure",
            sealedAtSast = "31 December 2026 07:20 SAST (UTC+2)",
            anchoredReferenceCount = 2,
            sealedPdfFile = File(app.cacheDir, "reply_preview.pdf").apply { writeText("preview") },
            otsProofFile = null,
            otsStatus = OtsStatus.PENDING,
            otsMessage = "OpenTimestamps calendar accepted digest (alice.btc.calendar.opentimestamps.org). Ready to share."
        )
        vm.setChatEmailUiPreview(sealedEmailReply = reply)

        compose.setContent { VerumOmnisTheme { VerumApp(vm, initialScreen = "CHAT") } }
        compose.waitForIdle()
        compose.onNodeWithText("SEALED EMAIL REPLY · FINAL PDF").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Share sealed PDF").performScrollTo().assertIsDisplayed()
        compose.onRoot().captureRoboImage(File(shotsDir, "04_sealed_reply_card.png").absolutePath)
    }

    @Test
    fun capturesVaultArchivedChatsList() {
        val archived = listOf(
            ArchivedChatSession(
                sessionId = "CHAT-19B4A201",
                title = "Review attorney email on Margate lease annexure",
                createdAtIso = "2026-12-31T04:50:00Z",
                archivedAtIso = "2026-12-31T05:05:00Z",
                archivedAtSast = "31 Dec 2026 07:05 SAST",
                messageCount = 6,
                messages = listOf(
                    ArchivedChatMessage("You", "Please review the email from Jane Smith.", true, "2026-12-31T04:50:00Z", "31 Dec 2026 06:50 SAST"),
                    ArchivedChatMessage("Verum Omnis", "Anchored to Lease_Bundle_2024.pdf (p. 1, John Khumalo).", false, "2026-12-31T04:51:00Z", "31 Dec 2026 06:51 SAST")
                ),
                sealId = "VO-5A91D022E7F1",
                sealedPdfPath = "reports/sealed/chat_archive_CHAT-19B4A201_VO-5A91D022E7F1_sealed.pdf",
                otsStatus = OtsStatus.PENDING,
                otsMessage = "OpenTimestamps calendar accepted digest."
            ),
            ArchivedChatSession(
                sessionId = "CHAT-19B49100",
                title = "Check citations for High Court heads of argument",
                createdAtIso = "2026-12-30T14:10:00Z",
                archivedAtIso = "2026-12-30T14:25:00Z",
                archivedAtSast = "30 Dec 2026 16:25 SAST",
                messageCount = 4,
                messages = emptyList(),
                sealId = "VO-3C82A104B9D0",
                sealedPdfPath = "reports/sealed/chat_archive_CHAT-19B49100_VO-3C82A104B9D0_sealed.pdf",
                otsStatus = OtsStatus.CONFIRMED,
                otsMessage = "Confirmed on Bitcoin block."
            )
        )

        compose.setContent {
            VerumOmnisTheme {
                VaultRedesignScreen(
                    sets = emptyList(),
                    onOpenArtifact = {},
                    onDeleteSet = {},
                    onEmptyVault = {},
                    onNewDocument = {},
                    archivedChats = archived
                )
            }
        }
        compose.waitForIdle()
        compose.onAllNodesWithText("ARCHIVED CHAT · SEALED PDF")[0].assertIsDisplayed()
        compose.onNodeWithText("Review attorney email on Margate lease annexure").assertIsDisplayed()
        compose.onRoot().captureRoboImage(File(shotsDir, "05_vault_archived_chats.png").absolutePath)
    }
}
