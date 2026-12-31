package com.verumomnis.forensic

import android.Manifest
import android.app.Application
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import com.github.takahirom.roborazzi.captureRoboImage
import com.verumomnis.forensic.identity.IdentityService
import com.verumomnis.forensic.identity.InMemoryIdentityKeyStore
import com.verumomnis.forensic.ui.VerumApp
import com.verumomnis.forensic.ui.VerumViewModel
import com.verumomnis.forensic.ui.SealDocumentScreen
import com.verumomnis.forensic.ui.UiState
import com.verumomnis.forensic.ui.SealPipelineStep
import com.verumomnis.forensic.ui.SealPipelineStepStatus
import com.verumomnis.forensic.ui.theme.VerumOmnisTheme
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], qualifiers = "w411dp-h1000dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SimpleSealingScreenshotTest {
    @get:Rule val compose = createComposeRule()
    @Before fun grantLocation() {
        shadowOf(RuntimeEnvironment.getApplication())
            .grantPermissions(Manifest.permission.ACCESS_FINE_LOCATION)
    }
    private fun showHome() {
        val app = RuntimeEnvironment.getApplication()
        val vm = VerumViewModel(app, IdentityService(app, InMemoryIdentityKeyStore()))
        compose.setContent { VerumOmnisTheme { VerumApp(vm, initialScreen = "LANDING") } }
    }
    @Test fun homeHasOnlyTwoPrimaryDocumentActions() {
        showHome()
        compose.onNodeWithText("SEAL DOCUMENT").assertExists()
        compose.onNodeWithText("CHECK DOCUMENT").assertExists()
        compose.onRoot().captureRoboImage("${System.getProperty("java.io.tmpdir")}/verum-build-1verum/app/screenshots/simple-home.png")
    }
    @Test fun sealGoesDirectlyToTwoModesWithoutTheScanDashboard() {
        showHome()
        compose.onNodeWithText("SEAL DOCUMENT").performClick()
        compose.onNodeWithText("Protect your PDF", substring = true).assertExists()
        compose.onNodeWithText("Seal document with forensic report").assertExists()
        compose.onNodeWithText("New Forensic Scan").assertDoesNotExist()
        compose.onRoot().captureRoboImage("${System.getProperty("java.io.tmpdir")}/verum-build-1verum/app/screenshots/simple-seal.png")
    }
    @Test fun forensicModeChangesTheActionAndOptionalFieldsStayHidden() {
        showHome()
        compose.onNodeWithText("SEAL DOCUMENT").performClick()
        compose.onNodeWithText("Seal document with forensic report").performClick()
        compose.onNodeWithText("Seal with forensic report", ignoreCase = true).performScrollTo().assertExists()
        compose.onNodeWithText("+ Optional details").assertExists()
        compose.onNodeWithText("Organisation Name").assertDoesNotExist()
        compose.onRoot().captureRoboImage("${System.getProperty("java.io.tmpdir")}/verum-build-1verum/app/screenshots/simple-forensic-mode.png")
    }

    @Test fun activeForensicReportShowsOriginalPageProgressAndBackgroundGuidance() {
        val app = RuntimeEnvironment.getApplication()
        val vm = VerumViewModel(app, IdentityService(app, InMemoryIdentityKeyStore()))
        val state = UiState(
            sealBusy = true,
            sealForensicRequested = true,
            sealForensicRunning = true,
            sealPdfName = "original-evidence.pdf",
            forensicWorkDetail = "OCR page 76 done (76/244)",
            forensicWorkPage = 76,
            forensicWorkTotalPages = 244,
            forensicWorkPercent = 36,
            sealPipeline = listOf(SealPipelineStep(
                "Forensic report", "Forensic report",
                "OCR page 76 done (76/244)", SealPipelineStepStatus.PROCESSING
            ))
        )
        compose.setContent {
            VerumOmnisTheme { SealDocumentScreen(state, vm, onBack = {}) }
        }
        compose.onNodeWithText("Page 76 of 244").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Force-stopping the app", substring = true).assertExists()
        compose.onRoot().captureRoboImage("${System.getProperty("java.io.tmpdir")}/verum-build-1verum/app/screenshots/forensic-page-progress.png")
    }

    private fun reportCard(state: UiState, name: String, onMobileData: () -> Unit = {}, onWithoutAi: () -> Unit = {},
                           onFinishNow: () -> Unit = {}, onStop: () -> Unit = {}) {
        compose.setContent {
            VerumOmnisTheme {
                androidx.compose.foundation.layout.Column {
                    com.verumomnis.forensic.ui.ForensicScanStatus(state, {}, {}, {}, onMobileData, onWithoutAi, onFinishNow, onStop)
                }
            }
        }
        compose.onRoot().captureRoboImage("${System.getProperty("java.io.tmpdir")}/verum-build-1verum/app/screenshots/$name.png")
    }

    private fun onTheModelStep(model: com.verumomnis.forensic.engine.llm.ModelProvisionStatus) = UiState(
        sealForensicRunning = true,
        forensicWorkStage = com.verumomnis.forensic.work.ForensicReportWorker.STAGE_AI_MODEL,
        forensicWorkDetail = "Checking that the AI model is on this phone",
        forensicWorkPercent = 72,
        modelProvision = model
    )

    @Test fun reportCardShowsHowMuchOfTheAiModelHasArrived() {
        val text = "Downloading the AI model: 43% (451 MB of 1,050 MB)"
        reportCard(onTheModelStep(com.verumomnis.forensic.engine.llm.ModelProvisionStatus(
            com.verumomnis.forensic.engine.llm.ModelProvisionStatus.State.RUNNING, 0.43f, text)), "model-downloading")
        compose.onNodeWithText(text).assertExists()
        compose.onNodeWithText("Use mobile data", ignoreCase = true).assertDoesNotExist()
    }

    @Test fun reportCardAsksBeforeUsingMobileData() {
        var mobileData = 0
        var withoutAi = 0
        reportCard(onTheModelStep(com.verumomnis.forensic.engine.llm.ModelProvisionStatus(
            com.verumomnis.forensic.engine.llm.ModelProvisionStatus.State.WAITING_FOR_WIFI, 0f,
            "The AI model (1,050 MB) has not finished downloading. Your phone is on mobile data, so the app is waiting for Wi-Fi.")),
            "model-waiting", { mobileData++ }, { withoutAi++ })
        compose.onNodeWithText("Use mobile data", ignoreCase = true).performClick()
        compose.onNodeWithText("Make the report without the AI").performClick()
        org.junit.Assert.assertEquals(1, mobileData)
        org.junit.Assert.assertEquals(1, withoutAi)
    }

    @Test fun reportCardShowsWhereTheAiIsAndCanFinishOrStop() {
        var finish = 0
        var stop = 0
        val state = UiState(
            sealForensicRunning = true, forensicWorkStage = "Analysing evidence", forensicWorkPercent = 75,
            forensicWorkDetail = "AI reading page 118 · 4 of 64 · at most 26 min left", forensicAiWorking = true
        )
        reportCard(state, "ai-reading", onFinishNow = { finish++ }, onStop = { stop++ })
        compose.onNodeWithText(state.forensicWorkDetail).assertExists()
        compose.onNodeWithText("Finish now with what the AI has read", ignoreCase = true).performClick()
        compose.onNodeWithText("Stop the report").performClick()
        org.junit.Assert.assertEquals(1, finish)
        org.junit.Assert.assertEquals(1, stop)
    }

    @Test fun finishNowIsOfferedOnlyWhileTheAiIsAtWork() {
        reportCard(UiState(sealForensicRunning = true, forensicWorkStage = "Extracting PDF",
            forensicWorkDetail = "Page 3 read", forensicWorkPercent = 20), "no-ai-yet")
        compose.onNodeWithText("Finish now with what the AI has read", ignoreCase = true).assertDoesNotExist()
        compose.onNodeWithText("Stop the report").assertExists()
    }
}
