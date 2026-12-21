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
}
