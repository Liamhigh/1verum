package com.verumomnis.forensic

import android.app.Application
import android.content.res.Configuration
import android.graphics.Bitmap
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.unit.Density
import com.github.takahirom.roborazzi.captureRoboImage
import com.github.takahirom.roborazzi.captureScreenRoboImage
import com.verumomnis.forensic.identity.IdentityService
import com.verumomnis.forensic.identity.InMemoryIdentityKeyStore
import com.verumomnis.forensic.model.DocumentExtractionCoverage
import com.verumomnis.forensic.model.PageExtraction
import com.verumomnis.forensic.model.PageReadStatus
import com.verumomnis.forensic.model.PdfExtractionCoverage
import com.verumomnis.forensic.ui.PdfPageReviewDialog
import com.verumomnis.forensic.ui.PdfPageComparisonDialog
import com.verumomnis.forensic.ui.LandingScreen
import com.verumomnis.forensic.ui.RecentActivity
import com.verumomnis.forensic.ui.ReportScreen
import com.verumomnis.forensic.ui.SealDocumentScreen
import com.verumomnis.forensic.ui.ScanSet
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

/** Narrow-phone UI checks at common accessibility font scales. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], qualifiers = "w320dp-h900dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class FontScaleAccessibilityUiTest {
    @get:Rule
    val compose = createComposeRule()

    private fun renderAtScale(scale: Float, content: @androidx.compose.runtime.Composable () -> Unit) {
        compose.setContent {
            val base = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(base.density, scale)) {
                VerumOmnisTheme { content() }
            }
        }
    }

    private fun testVault() = com.verumomnis.forensic.vault.EvidenceVault(
        File((RuntimeEnvironment.getApplication() as Application).cacheDir, "font-scale-vault-${System.nanoTime()}"),
        masterKeyProvider = { javax.crypto.spec.SecretKeySpec(ByteArray(32) { 11 }, "AES") }
    )

    private fun viewModel() = VerumViewModel(
        RuntimeEnvironment.getApplication() as Application,
        IdentityService(
            RuntimeEnvironment.getApplication() as Application,
            InMemoryIdentityKeyStore()
        ),
        vault = testVault()
    )

    @Suppress("DEPRECATION")
    private fun setSystemFontScale(scale: Float) {
        val app = RuntimeEnvironment.getApplication() as Application
        val configuration = Configuration(app.resources.configuration).apply { fontScale = scale }
        app.resources.updateConfiguration(configuration, app.resources.displayMetrics)
    }

    @Test
    fun landingActionsAndStatsWrapWithoutIgnoringTextScale() {
        renderAtScale(2f) {
            LandingScreen(
                sealedCount = 12,
                verifiedCount = 8,
                flaggedCount = 3,
                recent = listOf(
                    RecentActivity(
                        "case-id-123",
                        "Long evidence report filename that should wrap instead of disappearing",
                        "Sealed · linked report available"
                    )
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
        compose.onNodeWithText("How cryptographic sealing works").fetchSemanticsNode()
        compose.onNodeWithText("CHECK DOCUMENT", ignoreCase = true).fetchSemanticsNode()
        compose.onNodeWithText("SEAL DOCUMENT", ignoreCase = true).fetchSemanticsNode()
        compose.onNodeWithText("VERIFIED").fetchSemanticsNode()
        compose.onRoot().captureRoboImage("${System.getProperty("java.io.tmpdir")}/verum-build-1verum/app/screenshots/font-scale-landing-200.png")
    }

    @Test
    fun reportAndEvidenceMetadataRemainReadableAtLargeText() {
        val vm = VerumViewModel(
            RuntimeEnvironment.getApplication() as Application,
            IdentityService(
                RuntimeEnvironment.getApplication() as Application,
                InMemoryIdentityKeyStore()
            ),
            vault = testVault(),
            seedSampleCase = true
        ).apply {
            runScan()
            generateReport()
        }
        compose.waitUntil(30_000) { vm.state.value.report != null }
        renderAtScale(2f) {
            ReportScreen(vm.state.value.copy(reportPdfGenerating = false), vm)
        }
        compose.onNodeWithText("Forensic Report").fetchSemanticsNode()
        compose.onNodeWithText("New Scan", ignoreCase = true).fetchSemanticsNode()
        compose.onNodeWithText("Report SHA-512").fetchSemanticsNode()
        compose.onNodeWithText(requireNotNull(vm.state.value.report).seal.sha512).performScrollTo()
        compose.onRoot().captureRoboImage("${System.getProperty("java.io.tmpdir")}/verum-build-1verum/app/screenshots/font-scale-report-200.png")
    }

    @Test
    fun vaultWrapsLongNamesAndExposesTheCompleteSelectableHash() {
        val hash = "abcdef0123456789".repeat(8)
        val set = ScanSet(
            id = "case-identifier-long-enough-to-wrap",
            name = "Long forensic case filename that must remain readable at large text",
            folder = VaultFolder.SEALED,
            artifacts = listOf(
                VaultArtifact(
                    fileName = "very-long-sealed-report-filename-that-must-wrap.pdf",
                    file = File(RuntimeEnvironment.getApplication().cacheDir, "not-created.pdf"),
                    kind = VaultArtifact.Kind.REPORT,
                    sizeBytes = 2048
                )
            ),
            sourceSha512 = hash
        )
        renderAtScale(1.3f) {
            VaultRedesignScreen(listOf(set), {}, {}, {}, {})
        }
        compose.onNodeWithText(set.name).performClick()
        compose.onNodeWithText("Case ID: ${set.id}").fetchSemanticsNode()
        compose.onNodeWithText("Full source SHA-512: $hash").performScrollTo()
        compose.onRoot().captureRoboImage("${System.getProperty("java.io.tmpdir")}/verum-build-1verum/app/screenshots/font-scale-vault-130.png")
        compose.onNodeWithTag(com.verumomnis.forensic.ui.VAULT_LIST_TAG).performScrollToNode(hasText("Empty Vault"))
        compose.onNodeWithText("Empty Vault").performClick()
        compose.onNodeWithText("Empty the vault?").fetchSemanticsNode()
        compose.onNodeWithText("Delete All").fetchSemanticsNode()
        compose.onNodeWithText("Cancel").fetchSemanticsNode()
        compose.onRoot().captureRoboImage("${System.getProperty("java.io.tmpdir")}/verum-build-1verum/app/screenshots/font-scale-vault-confirm-130.png")
    }

    @Test
    fun sealFormActionsWrapAtMaximumAccessibilityText() {
        val vm = viewModel()
        renderAtScale(2f) {
            SealDocumentScreen(vm.state.value, vm, onBack = {})
        }
        compose.onNodeWithText("Choose a PDF", substring = true).fetchSemanticsNode()
        compose.onNodeWithText("Seal a document", ignoreCase = true).fetchSemanticsNode()
        compose.onNodeWithText(
            "GPS and device details are captured when available. You can seal without running analysis.",
            substring = true
        ).performScrollTo()
        compose.onRoot().captureRoboImage("${System.getProperty("java.io.tmpdir")}/verum-build-1verum/app/screenshots/font-scale-seal-200.png")
        val matchingActions = compose.onAllNodesWithText("Seal document", ignoreCase = true)
        matchingActions[matchingActions.fetchSemanticsNodes().lastIndex].performScrollTo()
        compose.onRoot().performTouchInput { swipeUp(startY = 800f, endY = 740f) }
        compose.onRoot().captureRoboImage("${System.getProperty("java.io.tmpdir")}/verum-build-1verum/app/screenshots/font-scale-seal-action-200.png")
    }

    @OptIn(com.github.takahirom.roborazzi.ExperimentalRoborazziApi::class)
    @Test
    fun retryPageDialogKeepsActionsReachableAtLargeText() {
        val record = DocumentExtractionCoverage(
            evidenceId = "ACCESSIBILITY",
            fileName = "long-original-evidence-document-name.pdf",
            sha512 = "1234567890abcdef".repeat(8),
            coverage = PdfExtractionCoverage(
                totalPages = 2,
                pages = listOf(
                    PageExtraction(
                        1, PageReadStatus.TEXT_LAYER, "embedded_text",
                        extractedChars = 38, extractedText = "Saved text from the original first page."
                    ),
                    PageExtraction(2, PageReadStatus.SKIPPED, "ocr_page_limit")
                )
            )
        )
        setSystemFontScale(2f)
        compose.setContent {
            VerumOmnisTheme {
                PdfPageReviewDialog(record, busy = false, onDismiss = {}, onRetry = {})
            }
        }
        compose.onNodeWithText("Review PDF pages").fetchSemanticsNode()
        compose.onNodeWithText("Start fresh OCR retry").fetchSemanticsNode()
        compose.onNodeWithText("Source SHA-512: ${record.sha512}").fetchSemanticsNode()
        captureScreenRoboImage("${System.getProperty("java.io.tmpdir")}/verum-build-1verum/app/screenshots/font-scale-retry-dialog-200.png")
    }

    @OptIn(com.github.takahirom.roborazzi.ExperimentalRoborazziApi::class)
    @Test
    fun pageComparisonDialogStacksOriginalAndSavedTextOnNarrowPhones() {
        val record = DocumentExtractionCoverage(
            evidenceId = "COMPARISON",
            fileName = "comparison-source.pdf",
            sha512 = "fedcba9876543210".repeat(8),
            coverage = PdfExtractionCoverage(
                totalPages = 1,
                pages = listOf(
                    PageExtraction(
                        1, PageReadStatus.TEXT_LAYER, "embedded_text",
                        extractedChars = 43, extractedText = "Selectable saved evidence text for original page one."
                    )
                )
            )
        )
        val page = requireNotNull(record.coverage.pages.firstOrNull())
        val preview = Bitmap.createBitmap(80, 100, Bitmap.Config.ARGB_8888)
        preview.eraseColor(android.graphics.Color.WHITE)
        setSystemFontScale(1.3f)
        compose.setContent {
            VerumOmnisTheme {
                PdfPageComparisonDialog(record, page, { _, _ -> preview }, onDismiss = {})
            }
        }
        compose.onNodeWithText("ORIGINAL · PAGE 1").fetchSemanticsNode()
        compose.onNodeWithText("SAVED TEXT · PAGE 1").fetchSemanticsNode()
        compose.onNodeWithText("Back to pages").fetchSemanticsNode()
        captureScreenRoboImage("${System.getProperty("java.io.tmpdir")}/verum-build-1verum/app/screenshots/font-scale-page-comparison-130.png")
    }
}
