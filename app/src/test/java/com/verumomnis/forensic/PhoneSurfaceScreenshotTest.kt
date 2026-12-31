package com.verumomnis.forensic

import android.app.Application
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import com.github.takahirom.roborazzi.captureRoboImage
import com.verumomnis.forensic.identity.IdentityService
import com.verumomnis.forensic.ui.LandingScreen
import com.verumomnis.forensic.ui.RecentActivity
import com.verumomnis.forensic.ui.ScanSet
import com.verumomnis.forensic.ui.SealDocumentScreen
import com.verumomnis.forensic.ui.VaultArtifact
import com.verumomnis.forensic.ui.VaultFolder
import com.verumomnis.forensic.ui.VaultRedesignScreen
import com.verumomnis.forensic.ui.VerumViewModel
import com.verumomnis.forensic.ui.theme.VerumOmnisTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** Phone-sized captures of the upgraded Home, Vault and Seal screens. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], qualifiers = "w411dp-h891dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PhoneSurfaceScreenshotTest {
    @get:Rule
    val compose = createComposeRule()

    private val outDir = "build/screenshots"

    @Test
    fun home() {
        compose.setContent {
            VerumOmnisTheme {
                LandingScreen(
                    sealedCount = 3,
                    verifiedCount = 2,
                    flaggedCount = 1,
                    recent = listOf(
                        RecentActivity("1", "Lease agreement", "Sealed document · 17 Dec 2026, 21:10 UTC", false)
                    ),
                    onVerify = {},
                    onSeal = {},
                    onAskVerum = {},
                    onViewAll = {},
                    onOpenRecent = {},
                    onConstitution = {},
                    onDocuments = {}
                )
            }
        }
        compose.onRoot().captureRoboImage("$outDir/phone-home.png")
    }

    @Test
    fun vault() {
        val cache = RuntimeEnvironment.getApplication().cacheDir
        fun artifact(name: String, kind: VaultArtifact.Kind): VaultArtifact {
            val f = File(cache, name).apply { writeText("synthetic vault preview bytes for $name") }
            return VaultArtifact(name, f, kind, f.length())
        }
        val sets = listOf(
            ScanSet(
                id = "linked:lease",
                name = "lease_agreement.pdf",
                folder = VaultFolder.SEALED,
                artifacts = listOf(
                    artifact("lease_agreement-sealed.pdf", VaultArtifact.Kind.SEALED_DOCUMENT),
                    artifact("lease_agreement-seal-certificate.pdf", VaultArtifact.Kind.SEAL_CERTIFICATE),
                    artifact("lease_agreement-VO-A1C825E80000.ots", VaultArtifact.Kind.TIMESTAMP_PROOF)
                ),
                timestamp = "2026-12-17T21:10:00Z",
                sealReference = "VO-A1C825E80000",
                passwordProtected = true,
                anchorLabel = "Anchored to Bitcoin",
                reportReference = "VO-REPORT-1"
            ),
            ScanSet(
                id = "linked:minutes",
                name = "board_minutes.pdf",
                folder = VaultFolder.SEALED,
                artifacts = listOf(
                    artifact("board_minutes_forensic_report.pdf", VaultArtifact.Kind.REPORT),
                    artifact("board_minutes-sealed.pdf", VaultArtifact.Kind.SEALED_DOCUMENT)
                ),
                timestamp = "2026-12-16T09:40:00Z",
                sealReference = "VO-B7E19C440011",
                anchorLabel = "Bitcoin confirmed",
                analysisKnown = true
            )
        )
        compose.setContent {
            VerumOmnisTheme {
                VaultRedesignScreen(sets, {}, {}, {}, {})
            }
        }
        compose.onRoot().captureRoboImage("$outDir/phone-vault.png")
    }

    @Test
    fun seal() {
        val app = RuntimeEnvironment.getApplication() as Application
        val vm = VerumViewModel(
            application = app,
            identityService = IdentityService(app, com.verumomnis.forensic.identity.InMemoryIdentityKeyStore())
        )
        compose.setContent {
            VerumOmnisTheme { SealDocumentScreen(vm.state.value, vm, onBack = {}) }
        }
        compose.onRoot().captureRoboImage("$outDir/phone-seal.png")
        compose.onNodeWithText("Add Sender Identity").performScrollTo().performClick()
        compose.onNodeWithText("Include identity + GPS in the public QR code").performScrollTo()
        compose.onRoot().captureRoboImage("$outDir/phone-seal-options.png")
    }
}
