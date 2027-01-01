package com.verumomnis.forensic

import android.Manifest
import android.app.Application
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import com.github.takahirom.roborazzi.captureRoboImage
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.verumomnis.forensic.chat.EmailParser
import com.verumomnis.forensic.chat.IncomingEvidenceAdvisor
import com.verumomnis.forensic.identity.IdentityService
import com.verumomnis.forensic.identity.InMemoryIdentityKeyStore
import com.verumomnis.forensic.ui.VerumApp
import com.verumomnis.forensic.ui.VerumViewModel
import com.verumomnis.forensic.ui.breakableFileName
import com.verumomnis.forensic.ui.chatSourceRef
import com.verumomnis.forensic.ui.theme.VerumOmnisTheme
import com.verumomnis.forensic.vault.EvidenceVault
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.ByteArrayOutputStream
import java.io.File
import javax.crypto.spec.SecretKeySpec

/** Regression tests for usability round 2. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], qualifiers = "w411dp-h891dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class UsabilityRound2RegressionTest {
    @get:Rule val compose = createComposeRule()
    private val app: Application get() = RuntimeEnvironment.getApplication()

    @Before fun setup() {
        shadowOf(app).grantPermissions(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.CAMERA)
    }

    private fun vm(populated: Boolean = false): VerumViewModel {
        val vault = EvidenceVault(
            File(app.cacheDir, "r2-reg-vault-" + System.nanoTime()),
            masterKeyProvider = { SecretKeySpec(ByteArray(32) { 23 }, "AES") }
        )
        return VerumViewModel(app, IdentityService(app, InMemoryIdentityKeyStore()), vault = vault, seedSampleCase = populated).apply {
            if (populated) { runScan(); generateReport() }
        }
    }

    private fun pdf(): ByteArray = ByteArrayOutputStream().also { out ->
        PDDocument().use { d -> d.addPage(PDPage()); d.save(out) }
    }.toByteArray()

    @Test fun chatSourceRefOmitsPageForUnpagedFiles() {
        assertEquals("cct_affidavit.txt", chatSourceRef("cct_affidavit.txt", 0))
        assertEquals("affidavit.pdf p3", chatSourceRef("affidavit.pdf", 3))
    }

    @Test fun chatContradictionReplyHasNoP0AndNoEmptyLaw() {
        val v = vm(true)
        compose.setContent { VerumOmnisTheme { VerumApp(v, initialScreen = "CHAT") } }
        v.sendChat("What contradictions were found in my case?")
        compose.waitForIdle()
        compose.onAllNodesWithText(" p0", substring = true).assertCountEquals(0)
        compose.onAllNodesWithText("Law: .", substring = true).assertCountEquals(0)
        compose.onAllNodesWithText("contradiction(s)", substring = true).fetchSemanticsNodes().isNotEmpty().let { assertTrue(it) }
    }

    @Test fun longFilenamesGetBreakOpportunitiesAfterSeparators() {
        val zwsp = '\u200B'
        val out = breakableFileName("findings_Matter_2026-12-31T05-04-47")
        assertTrue(out.contains("_" + zwsp))
        assertTrue(out.contains("-" + zwsp))
        assertEquals("findings_Matter_2026-12-31T05-04-47", out.replace(zwsp.toString(), ""))
        assertFalse(breakableFileName("trailing_").endsWith(zwsp))
    }

    @Test fun emptyVaultShowsSingleSealButtonAndNoSecondLogo() {
        val v = vm(false)
        compose.setContent { VerumOmnisTheme { VerumApp(v, initialScreen = "VAULT") } }
        compose.waitForIdle()
        compose.onNodeWithText("Seal your first document", ignoreCase = true).assertIsDisplayed()
        // The pinned bottom "SEAL DOCUMENT" button is gone on an empty vault.
        compose.onAllNodesWithText("Seal document", ignoreCase = true).assertCountEquals(0)
        // Only the TopBar banner remains.
        compose.onAllNodesWithContentDescription("VERUM OMNIS").assertCountEquals(1)
    }

    @Test fun sealScreenHasNoDuplicateBannerAndShowsPasswordMismatchBesideFields() {
        val v = vm(false)
        compose.setContent { VerumOmnisTheme { VerumApp(v, initialScreen = "SEAL_DOCUMENT") } }
        compose.waitForIdle()
        compose.onAllNodesWithContentDescription("VERUM OMNIS").assertCountEquals(1)
        compose.onNodeWithText("Choose PDF document(s)").assertIsDisplayed()

        v.selectPdfForSealing(pdf(), "lease_annexure.pdf", 1200)
        v.setPasswordProtect(true)
        v.setPassword("correct-horse-1", "correct-horse-2")
        compose.waitForIdle()
        val btn = compose.onAllNodes(hasText("SEAL DOCUMENT") and hasClickAction())
        btn[btn.fetchSemanticsNodes().size - 1].performScrollTo().performClick()
        compose.waitForIdle()
        assertEquals("Passwords do not match.", v.state.value.sealError)
        compose.onNodeWithText("Passwords do not match.").performScrollTo().assertIsDisplayed()
        compose.onAllNodesWithText("Passwords do not match.").assertCountEquals(1)
    }

    @Test fun replyActionIsLabelledProposeAReplyWithoutDraftWording() {
        val parsed = EmailParser.parseSharedOrPastedText(
            text = "From: Jane Smith <jane@attorneys.co.za>\nSubject: Re: Lease\n\nPlease confirm the lease renewal.",
            sourceLabel = "Pasted email"
        )
        val review = IncomingEvidenceAdvisor.review(item = parsed, vaultHistory = emptyList())
        assertTrue(review.suggestedActions.any { it.label == "Propose a reply" })
        assertFalse(review.suggestedActions.any { it.label.contains("draft", ignoreCase = true) })
        assertFalse(review.proactiveGuidance.contains("draft", ignoreCase = true))
    }

    @Test fun chatHasNoDeepResearchButtonOfItsOwn() {
        val v = vm(false)
        compose.setContent { VerumOmnisTheme { VerumApp(v, initialScreen = "CHAT") } }
        compose.waitForIdle()
        compose.onAllNodesWithText("Deep research (sealed report)", ignoreCase = true).assertCountEquals(0)
    }

    @Test fun chatLooksInTheVaultBeforeCallingItEmpty() {
        val store = com.verumomnis.forensic.vault.EvidenceVault(java.io.File(app.filesDir, "chat-vault-${System.nanoTime()}"),
            masterKeyProvider = { javax.crypto.spec.SecretKeySpec(ByteArray(32) { 7 }, "AES") })
        val chat = VerumViewModel(app, IdentityService(app, InMemoryIdentityKeyStore()), vault = store, seedSampleCase = false)
        fun reply(): String {
            chat.sendChat("happy new year")
            compose.waitUntil(20_000) { chat.state.value.chat.last().let { !it.fromUser && it.text != "Thinking…" } }
            return chat.state.value.chat.last().text
        }
        assertTrue(reply().startsWith("Your vault is empty."))
        store.saveDocumentLink(com.verumomnis.forensic.model.LinkedDocumentRecord(
            id = "one", sourceName = "One.pdf", sourceSha512 = "a".repeat(128), createdAt = "2026-12-31T10:00:00Z",
            sourcePath = "evidence/raw/one.pdf", forensicRequested = false))
        assertTrue(reply(), reply().startsWith("Your vault holds 1 document."))
    }

    @Test fun sealingAsksForNoCivilOrCriminalChoice() {
        val v = vm(false)
        v.setSealMode("forensic")
        compose.setContent { VerumOmnisTheme { VerumApp(v, initialScreen = "SEAL_DOCUMENT") } }
        compose.waitForIdle()
        compose.onAllNodesWithText("Criminal track", substring = true, ignoreCase = true).assertCountEquals(0)
        compose.onAllNodesWithText("Civil track", substring = true, ignoreCase = true).assertCountEquals(0)
        compose.onAllNodesWithText("Sealing Mode", substring = true, ignoreCase = true).assertCountEquals(1)
    }

    @Test fun thePhonesAiIsOffUntilThePersonTurnsItOn() {
        androidx.work.testing.WorkManagerTestInitHelper.initializeTestWorkManager(app)
        // A phone with enough memory to be offered the AI.
        shadowOf(app.getSystemService(android.content.Context.ACTIVITY_SERVICE) as android.app.ActivityManager)
            .setMemoryInfo(android.app.ActivityManager.MemoryInfo().apply { totalMem = 6L * 1024 * 1024 * 1024 })
        val downloads = {
            androidx.work.WorkManager.getInstance(app)
                .getWorkInfosForUniqueWork(com.verumomnis.forensic.engine.llm.ModelAutoProvisioner.UNIQUE_WORK_NAME).get()
                .count { !it.state.isFinished }
        }
        val v = vm(false)
        compose.setContent { VerumOmnisTheme { VerumApp(v, initialScreen = "SETTINGS") } }
        compose.waitForIdle()
        assertFalse(v.state.value.phoneAiEnabled)
        assertEquals("nothing is downloaded by itself", 0, downloads())
        compose.onAllNodesWithText("Try the download again", substring = true).assertCountEquals(0)
        compose.onNodeWithText("Use the AI on this phone").performScrollTo()
        compose.onRoot().captureRoboImage("${System.getProperty("java.io.tmpdir")}/verum-build-1verum/app/screenshots/phone-ai-setting.png")

        compose.onNodeWithText("Use the AI on this phone").performScrollTo().performClick()
        compose.waitForIdle()
        assertTrue(v.state.value.phoneAiEnabled)
        assertEquals(1, downloads())
        assertTrue("the choice is kept", com.verumomnis.forensic.core.SettingsRepository(app).phoneAiEnabled)

        compose.onNodeWithText("Use the AI on this phone").performScrollTo().performClick()
        compose.waitUntil(10_000) { downloads() == 0 }
        assertFalse(com.verumomnis.forensic.core.SettingsRepository(app).phoneAiEnabled)
    }

    @Test fun theFilesOfTheAiCanBeRemovedOnlyWhenItIsOff() = kotlinx.coroutines.runBlocking {
        val provisioner = com.verumomnis.forensic.engine.llm.ModelAutoProvisioner
        val settings = com.verumomnis.forensic.core.SettingsRepository(app)
        val models = File(app.filesDir, "models").apply { mkdirs() }
        val part = File(models, "lfm3.gguf.part").apply { writeBytes(ByteArray(1_000)) }
        val other = File(models, "mine.gguf").apply { writeBytes(ByteArray(10)) }
        assertEquals(1_000L, provisioner.storedBytes(app))
        settings.phoneAiEnabled = true
        provisioner.removeFiles(app)
        assertTrue(part.exists())
        settings.phoneAiEnabled = false
        provisioner.removeFiles(app)
        assertFalse(part.exists())
        assertTrue("a file the app did not download is left alone", other.exists())
        val outcome = provisioner.ensureForReport(app)
        assertFalse(outcome.ready)
        assertEquals(provisioner.TURNED_OFF, outcome.status.detail)
    }

    @Test fun aReportMadeWithoutThePhonesAiSaysSoAndOffersAnotherAi() {
        val note = com.verumomnis.forensic.work.ForensicReportWorker.NOTE_AI_OFF
        val file = File(app.cacheDir, "Lease-sealed.pdf").apply { writeBytes(pdf()) }
        val made = vm(true).state.value
        val state = made.copy(sealReportReference = made.report!!.reference, reportPdfFile = file, reportPdfGenerating = false,
            reportPdfError = "", sealForensicRunning = false, sealAiNote = note)
        compose.setContent {
            VerumOmnisTheme {
                androidx.compose.foundation.layout.Column {
                    com.verumomnis.forensic.ui.ForensicScanStatus(state, {}, {}, {}, {}, {}, {}, {})
                    com.verumomnis.forensic.ui.OtherAiCard(file, "Lease.pdf", "VO-ABC123")
                }
            }
        }
        compose.onNodeWithText(note).assertIsDisplayed()
        compose.onNodeWithText("View Forensic Report", ignoreCase = true).assertIsDisplayed()
        compose.onNodeWithText("Get the report from another AI").assertIsDisplayed()
        compose.onRoot().captureRoboImage("${System.getProperty("java.io.tmpdir")}/verum-build-1verum/app/screenshots/report-ai-off.png")
    }
}
