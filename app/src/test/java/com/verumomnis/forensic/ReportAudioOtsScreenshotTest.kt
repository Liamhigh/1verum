package com.verumomnis.forensic

import android.Manifest
import android.app.Application
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onRoot
import com.github.takahirom.roborazzi.captureRoboImage
import com.verumomnis.forensic.identity.IdentityService
import com.verumomnis.forensic.ui.VerumApp
import com.verumomnis.forensic.ui.VerumViewModel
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

/** Tall render of the Report tab so the B8 audio + Bitcoin-anchor cards are visible. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], qualifiers = "w411dp-h4200dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ReportAudioOtsScreenshotTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Before
    fun grantLocation() {
        shadowOf(RuntimeEnvironment.getApplication() as Application)
            .grantPermissions(Manifest.permission.ACCESS_FINE_LOCATION)
    }

    @Test
    fun reportWithAudioAndAnchor() {
        val app = RuntimeEnvironment.getApplication() as Application
        val vm = VerumViewModel(
            application = app,
            identityService = IdentityService(app, com.verumomnis.forensic.identity.InMemoryIdentityKeyStore()),
            vault = com.verumomnis.forensic.vault.EvidenceVault(
                java.io.File(app.cacheDir, "report-audio-ots-vault-${System.nanoTime()}"),
                masterKeyProvider = { javax.crypto.spec.SecretKeySpec(ByteArray(32) { 11 }, "AES") }
            ),
            seedSampleCase = true
        ).apply {
            runScan()
            generateReport()
        }
        composeRule.setContent { VerumOmnisTheme { VerumApp(vm, initialScreen = "REPORT") } }
        composeRule.onRoot().captureRoboImage("${System.getProperty("java.io.tmpdir")}/verum-build-1verum/app/screenshots/09_report_audio_ots.png")
    }
}
