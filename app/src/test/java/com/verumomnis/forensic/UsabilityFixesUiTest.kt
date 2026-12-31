package com.verumomnis.forensic

import android.Manifest
import android.app.Application
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import com.github.takahirom.roborazzi.captureRoboImage
import com.verumomnis.forensic.identity.IdentityService
import com.verumomnis.forensic.identity.InMemoryIdentityKeyStore
import com.verumomnis.forensic.model.Contradiction
import com.verumomnis.forensic.model.ContradictionClaim
import com.verumomnis.forensic.model.ExtractedPerson
import com.verumomnis.forensic.model.Severity
import com.verumomnis.forensic.ui.ActorProfileScreen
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
class UsabilityFixesUiTest {
    @get:Rule val compose = createComposeRule()
    private val shotDir = File("/workspace/app-usability/screenshots")

    @Before fun setup() {
        val app = RuntimeEnvironment.getApplication() as Application
        shadowOf(app).grantPermissions(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.CAMERA)
    }

    private fun vault(app: Application) = EvidenceVault(
        File(app.cacheDir, "usability-fix-vault-${System.nanoTime()}"),
        masterKeyProvider = { SecretKeySpec(ByteArray(32) { 23 }, "AES") }
    )

    private fun vm(populated: Boolean = false): VerumViewModel {
        val app = RuntimeEnvironment.getApplication() as Application
        return VerumViewModel(
            app,
            IdentityService(app, InMemoryIdentityKeyStore()),
            vault = vault(app),
            seedSampleCase = populated
        ).apply {
            if (populated) {
                runScan()
                generateReport()
            }
        }
    }

    @Test
    fun settingsShowsHonestPrivacyStatusInsteadOfDeadToggles() {
        val v = vm(false)
        compose.setContent { VerumOmnisTheme { VerumApp(v, initialScreen = "SETTINGS") } }
        compose.waitForIdle()

        compose.onNodeWithText("Enable OJRS").assertIsDisplayed()
        compose.onNodeWithText("SECURITY & VAULT PRIVACY").assertIsDisplayed()
        compose.onNodeWithText("Nothing auto-deletes", substring = true).assertIsDisplayed()
        compose.onAllNodesWithText("Biometric Authentication").assertCountEquals(0)
        compose.onAllNodesWithText("auto-deletes after", substring = true).assertCountEquals(0)

        if (shotDir.exists()) {
            compose.onRoot().captureRoboImage("${shotDir.absolutePath}/after-settings.png")
        }
    }

    @Test
    fun landingExposesScanQrAndSettings() {
        val v = vm(false)
        compose.setContent { VerumOmnisTheme { VerumApp(v, initialScreen = "LANDING") } }
        compose.waitForIdle()

        compose.onNodeWithText("SCAN SEAL QR").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("SETTINGS").performScrollTo().assertIsDisplayed()

        if (shotDir.exists()) {
            compose.onRoot().captureRoboImage("${shotDir.absolutePath}/after-landing.png")
        }

        compose.onNodeWithText("SETTINGS").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("APPLICATION SETTINGS").assertIsDisplayed()
    }

    @Test
    fun actorProfilesUsesNeutralWordingAndDetailsExpandsContradictions() {
        val v = vm(true)
        val report = requireNotNull(v.state.value.report)
        val person = ExtractedPerson(name = "Witness Alpha")
        val contradiction = Contradiction(
            contradictionId = "C-901",
            brainSource = "DocumentForensicsBrain",
            respondent = "Witness Alpha",
            anchoredPerson = person,
            claimA = ContradictionClaim(
                text = "Signed on 5 March 2026",
                source = "affidavit.pdf",
                evidenceId = "ev-1",
                page = 2,
                sha512 = "a".repeat(128)
            ),
            claimB = ContradictionClaim(
                text = "Never signed the document",
                source = "email.pdf",
                evidenceId = "ev-2",
                page = 1,
                sha512 = "b".repeat(128)
            ),
            severity = Severity.CRITICAL,
            legalSignificance = "Conflicting signature statements for human review",
            timestamp = "2026-12-31T05:00:00Z"
        )
        val populated = report.copy(
            extractedPersons = listOf(person),
            contradictions = listOf(contradiction)
        )
        compose.setContent {
            VerumOmnisTheme {
                ActorProfileScreen(v.state.value.copy(report = populated))
            }
        }
        compose.waitForIdle()

        compose.onAllNodesWithText("dishonesty", substring = true, ignoreCase = true).assertCountEquals(0)
        compose.onNodeWithText("never a verdict or accusation", substring = true).assertIsDisplayed()
        compose.onNodeWithText("▶ Details").assertIsDisplayed().performClick()
        compose.waitForIdle()

        compose.onNodeWithText("▼ Hide details").assertIsDisplayed()
        compose.onNodeWithText("Signed on 5 March 2026 ↔ Never signed the document").assertIsDisplayed()

        if (shotDir.exists()) {
            compose.onRoot().captureRoboImage("${shotDir.absolutePath}/after-actor-profiles.png")
        }
    }

    @Test
    fun emptyReportScreenHasSingleStartCtaAndSkipsDestructiveDialog() {
        val v = vm(false)
        compose.setContent { VerumOmnisTheme { VerumApp(v, initialScreen = "REPORT") } }
        compose.waitForIdle()

        compose.onAllNodesWithText("Generate Sealed Report", ignoreCase = true).assertCountEquals(0)
        compose.onAllNodesWithText("New Scan", ignoreCase = true).assertCountEquals(0)
        compose.onNodeWithText("Start New Scan", ignoreCase = true).assertIsDisplayed()

        if (shotDir.exists()) {
            compose.onRoot().captureRoboImage("${shotDir.absolutePath}/after-report-empty.png")
        }

        compose.onNodeWithText("Start New Scan", ignoreCase = true).performClick()
        compose.waitForIdle()
        // Should go straight to Seal Document without destructive clear-case dialog
        compose.onAllNodesWithText("Start a new scan?").assertCountEquals(0)
        compose.onNodeWithText("Seal a document").assertIsDisplayed()
    }

    @Test
    fun populatedReportShowsReportSummaryAboveTemporarySharingCopies() {
        val v = vm(true)
        compose.setContent { VerumOmnisTheme { VerumApp(v, initialScreen = "REPORT") } }
        compose.waitForIdle()

        compose.onNodeWithText("Report reference").assertIsDisplayed()

        if (shotDir.exists()) {
            compose.onRoot().captureRoboImage("${shotDir.absolutePath}/after-report-populated.png")
        }
    }

    @Test
    fun vaultTopBarOffersSettingsInsteadOfRedundantVaultIcon() {
        val v = vm(false)
        compose.setContent { VerumOmnisTheme { VerumApp(v, initialScreen = "VAULT") } }
        compose.waitForIdle()

        compose.onNodeWithContentDescription("Settings").assertIsDisplayed().performClick()
        compose.waitForIdle()
        compose.onNodeWithText("APPLICATION SETTINGS").assertIsDisplayed()
    }
}
