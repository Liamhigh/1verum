package com.verumomnis.forensic

import android.Manifest
import android.app.Application
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.printToString
import com.github.takahirom.roborazzi.captureRoboImage
import com.verumomnis.forensic.identity.IdentityService
import com.verumomnis.forensic.identity.InMemoryIdentityKeyStore
import com.verumomnis.forensic.ui.VerumApp
import com.verumomnis.forensic.ui.VerumViewModel
import com.verumomnis.forensic.ui.theme.VerumOmnisTheme
import org.junit.Assert.assertFalse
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
 * The sealing explainer is a long phone page. These checks walk the required
 * sections, open it from the seal screen and the home screen, and record
 * Roborazzi frames of the layout with the bundled figures.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], qualifiers = "w411dp-h900dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class CryptographicSealingScreenTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val outDir = "build/screenshots"

    @Before
    fun grantLocation() {
        val app = RuntimeEnvironment.getApplication() as Application
        shadowOf(app).grantPermissions(Manifest.permission.ACCESS_FINE_LOCATION)
    }

    private fun viewModel(): VerumViewModel {
        val app = RuntimeEnvironment.getApplication() as Application
        return VerumViewModel(app, IdentityService(app, InMemoryIdentityKeyStore()))
    }

    private fun show(screen: String) {
        val vm = viewModel()
        composeRule.setContent {
            VerumOmnisTheme { VerumApp(vm, initialScreen = screen) }
        }
    }

    private fun scrollTo(text: String) {
        composeRule.onAllNodesWithText(text, substring = true)[0].performScrollTo()
    }

    @Test
    fun guideCoversEveryRequiredPoint() {
        show("SEALING_GUIDE")

        composeRule.onNodeWithText("Cryptographic Sealing").assertIsDisplayed()
        composeRule.onNodeWithText("SEALING GUIDE").assertIsDisplayed()
        composeRule.onRoot().captureRoboImage("$outDir/sealing_guide_01_hero.png")

        scrollTo("SHA-512 & SHA-256 fingerprints")
        scrollTo("Visual watermarking")
        scrollTo("Front-cover QR code")
        scrollTo("GPS coordinates & chain of custody")
        scrollTo("Independent Bitcoin blockchain anchoring")
        composeRule.onNodeWithContentDescription("Front-cover QR code on a sealed PDF").performScrollTo()
        composeRule.onRoot().captureRoboImage("$outDir/sealing_guide_02_qr_cover.png")
        composeRule.onNodeWithContentDescription("Instant QR scan output").performScrollTo()
        composeRule.onRoot().captureRoboImage("$outDir/sealing_guide_03_qr_scan.png")

        scrollTo("your name, your address, and your ID number")
        scrollTo("ID number")
        composeRule.onRoot().captureRoboImage("$outDir/sealing_guide_04_personal_details.png")

        scrollTo("OpenTimestamps")
        composeRule.onNodeWithContentDescription(
            "OpenTimestamps verification showing a Bitcoin block attestation"
        ).performScrollTo()
        composeRule.onRoot().captureRoboImage("$outDir/sealing_guide_05_bitcoin.png")

        scrollTo("The complete certificate & file bundle")
        composeRule.onNodeWithContentDescription("Preview of a sealed document cover").performScrollTo()
        composeRule.onRoot().captureRoboImage("$outDir/sealing_guide_06_sealed_document.png")
        composeRule.onNodeWithContentDescription("Preview of a seal certificate").performScrollTo()
        composeRule.onNodeWithContentDescription("Preview of a blockchain anchor certificate").performScrollTo()
        scrollTo("Sealed Document")
        scrollTo("-sealed.pdf")
        scrollTo("Seal Certificate")
        scrollTo("-seal-certificate.pdf")
        scrollTo("Blockchain Anchor Certificate")
        scrollTo("-anchor-certificate.pdf")
        scrollTo("OpenTimestamps proof")
        scrollTo(".ots")
        scrollTo("Private Certificate")
        scrollTo("do-not-share")
        scrollTo("KEEP FOR YOUR OWN RECORDS ONLY")
        scrollTo("Anchored Verification Certificate")
        scrollTo("Issued by the verify page")

        scrollTo("Password-protected sealed files")
        scrollTo("Whether a request counts as proof of service is for the court.")
        scrollTo("separate message")
        scrollTo("timestamped record")
        composeRule.onRoot().captureRoboImage("$outDir/sealing_guide_07_password.png")

        scrollTo("How to verify")
        scrollTo("Scan the QR code")
        scrollTo("verumglobal.foundation/verify.html")
        scrollTo("opentimestamps.org")
        scrollTo("sha512sum")
        scrollTo("ots verify")
        scrollTo("Verum Omnis never accuses or issues verdicts")
        composeRule.onRoot().captureRoboImage("$outDir/sealing_guide_08_verify.png")

        scrollTo("Sharing and serving sealed documents")
        scrollTo("Large files")
        scrollTo("Sealed voice notes as evidence")
        scrollTo("reading aid made by a machine")
        scrollTo("Privacy")
        scrollTo("A seal proves the truth of the record")
        scrollTo("The court decides")

        val tree = composeRule.onRoot(useUnmergedTree = true).printToString(maxDepth = 80)
        listOf(
            "does not prove truth",
            "does not verify truth",
            "doesn't prove truth",
            "doesn't verify truth",
            "CompCom",
            "All Fuels",
            "Larry Seethal",
            "High Court"
        ).forEach { forbidden ->
            assertFalse("Explainer must not say \"$forbidden\"", tree.contains(forbidden, ignoreCase = true))
        }
    }

    @Test
    fun sealScreenOpensTheGuide() {
        show("SEAL_DOCUMENT")
        composeRule.onNodeWithText("HOW SEALING WORKS").performScrollTo().performClick()
        composeRule.onNodeWithText("Cryptographic Sealing").assertIsDisplayed()
        composeRule.onRoot().captureRoboImage("$outDir/sealing_guide_09_from_seal.png")
        composeRule.onNodeWithContentDescription("Back").performClick()
        composeRule.onNodeWithText("Seal a document").assertIsDisplayed()
    }

    @Test
    fun homeScreenOpensTheGuide() {
        show("LANDING")
        composeRule.onNodeWithText("How cryptographic sealing works").performClick()
        composeRule.onNodeWithText(
            "your name, your address, and your ID number",
            substring = true
        ).performScrollTo().assertIsDisplayed()
        composeRule.onRoot().captureRoboImage("$outDir/sealing_guide_10_from_home.png")
    }

    @Test
    fun actionSheetOpensTheGuide() {
        val vm = viewModel()
        composeRule.setContent {
            VerumOmnisTheme { VerumApp(vm, initialScreen = "CHAT", initialMenuOpen = true) }
        }
        composeRule.onNodeWithText("How sealing works").performClick()
        composeRule.onNodeWithText("Cryptographic Sealing").assertIsDisplayed()
    }
}
