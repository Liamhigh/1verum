package com.verumomnis.forensic

import android.Manifest
import android.app.Application
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import com.github.takahirom.roborazzi.captureRoboImage
import com.github.takahirom.roborazzi.captureScreenRoboImage
import com.verumomnis.forensic.identity.IdentityService
import com.verumomnis.forensic.ui.VerumApp
import com.verumomnis.forensic.ui.VerumViewModel
import com.verumomnis.forensic.ui.theme.VerumOmnisTheme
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

/**
 * Renders the real Compose UI to PNG on the JVM (no emulator/KVM) using Roborazzi,
 * which draws the view directly and therefore avoids the forceRedraw stall of the
 * stock captureToImage(). Doubles as a smoke test that every screen composes with
 * populated scan / report / email state.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], qualifiers = "w411dp-h1100dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class UiScreenshotTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val outDir = "${System.getProperty("java.io.tmpdir")}/verum-build-1verum/app/screenshots"

    @Before
    fun grantLocation() {
        java.io.File(outDir).mkdirs()
        val app = RuntimeEnvironment.getApplication() as Application
        shadowOf(app).grantPermissions(Manifest.permission.ACCESS_FINE_LOCATION)
    }

    private fun testVault(app: Application) = com.verumomnis.forensic.vault.EvidenceVault(
        java.io.File(app.cacheDir, "ui-screenshot-vault-${System.nanoTime()}"),
        masterKeyProvider = { javax.crypto.spec.SecretKeySpec(ByteArray(32) { 11 }, "AES") }
    )

    private fun emptyViewModel(): VerumViewModel {
        val app = RuntimeEnvironment.getApplication() as Application
        return VerumViewModel(
            application = app,
            identityService = IdentityService(app, com.verumomnis.forensic.identity.InMemoryIdentityKeyStore()),
            vault = testVault(app)
        )
    }

    private fun populatedViewModel(): VerumViewModel {
        val app = RuntimeEnvironment.getApplication() as Application
        return VerumViewModel(
            application = app,
            identityService = IdentityService(app, com.verumomnis.forensic.identity.InMemoryIdentityKeyStore()),
            vault = testVault(app),
            seedSampleCase = true
        ).apply {
            runScan()
            generateReport()
            draftAndSendEmail("investigator@saps.gov.za", "Sealed forensic report")
        }
    }

    private fun renderScreen(screen: String, name: String) {
        val vm = populatedViewModel()
        composeRule.setContent {
            VerumOmnisTheme { VerumApp(vm, initialScreen = screen) }
        }
        composeRule.onRoot().captureRoboImage("$outDir/$name")
    }

    @Test fun story() = renderScreen("STORY", "00_story.png")

    @Test
    fun scanHome() {
        val vm = emptyViewModel()
        composeRule.setContent {
            VerumOmnisTheme { VerumApp(vm, initialScreen = "SCAN_HOME") }
        }
        composeRule.onRoot().captureRoboImage("$outDir/01_scan_home.png")
    }

    @Test fun chat() = renderScreen("CHAT", "03_chat.png")
    @Test fun report() = renderScreen("REPORT", "02_report.png")
    @Test fun email() = renderScreen("EMAIL", "04_email.png")
    @Test fun vault() = renderScreen("VAULT", "05_vault.png")
    @Test fun tax() = renderScreen("TAX", "11_tax.png")

    @Test
    fun longChatMessageCanExpandAndCollapse() {
        val vm = populatedViewModel()
        composeRule.setContent {
            VerumOmnisTheme { VerumApp(vm, initialScreen = "CHAT") }
        }

        composeRule.onNodeWithText("Read full message").performClick()
        val showLess = composeRule.onNodeWithText("Show less")
        showLess.fetchSemanticsNode()
        showLess.performClick()
        composeRule.onNodeWithText("Read full message").fetchSemanticsNode()
    }

    @Test
    fun reportFindingsCanExpandBeyondThePreview() {
        val vm = populatedViewModel()
        val baseReport = requireNotNull(vm.state.value.report)
        val template = baseReport.contradictions.first()
        val expansionReport = baseReport.copy(
            contradictions = (1..4).map { index ->
                template.copy(contradictionId = "UI-EXPANSION-$index")
            }
        )
        composeRule.setContent {
            VerumOmnisTheme {
                com.verumomnis.forensic.ui.ReportScreen(
                    vm.state.value.copy(report = expansionReport),
                    vm
                )
            }
        }

        val findingCount = expansionReport.contradictions.size
        assertTrue("UI fixture must exceed the three-finding preview", findingCount > 3)
        composeRule.onNodeWithText("Show all $findingCount findings").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Show fewer findings").fetchSemanticsNode()
    }

    @OptIn(com.github.takahirom.roborazzi.ExperimentalRoborazziApi::class)
    @Test
    fun plusActionsMenu() {
        val vm = populatedViewModel()
        composeRule.setContent {
            VerumOmnisTheme { VerumApp(vm, initialScreen = "CHAT", initialMenuOpen = true) }
        }
        composeRule.waitForIdle()
        captureScreenRoboImage("$outDir/12_plus_actions.png")
    }

    @Test
    fun emailAntiHarassmentEscalation() {
        val vm = populatedViewModel()
        // Repeated sends to the same recipient escalate ALLOW → WARN → BLOCK.
        repeat(6) { vm.draftAndSendEmail("investigator@saps.gov.za", "Sealed forensic report") }
        composeRule.setContent {
            VerumOmnisTheme { VerumApp(vm, initialScreen = "EMAIL") }
        }
        composeRule.onRoot().captureRoboImage("$outDir/06_email_anti_harassment.png")
    }
}
