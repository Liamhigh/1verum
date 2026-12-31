package com.verumomnis.forensic

import android.Manifest
import android.app.Application
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performScrollTo
import com.github.takahirom.roborazzi.captureRoboImage
import com.verumomnis.forensic.identity.IdentityService
import com.verumomnis.forensic.identity.InMemoryIdentityKeyStore
import com.verumomnis.forensic.model.OtsStatus
import com.verumomnis.forensic.research.AnchoredFinding
import com.verumomnis.forensic.research.DeepResearchReport
import com.verumomnis.forensic.research.MethodRecord
import com.verumomnis.forensic.research.ResearchProgress
import com.verumomnis.forensic.research.ResearchStage
import com.verumomnis.forensic.research.RetrievedSource
import com.verumomnis.forensic.research.SealedDeepResearchResult
import com.verumomnis.forensic.research.SourceFetchStatus
import com.verumomnis.forensic.research.SourceKind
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
class DeepResearchUiTest {

    @get:Rule val compose = createComposeRule()

    private val app: Application get() = RuntimeEnvironment.getApplication()

    private val shotsDir: File
        get() = File((System.getenv("DEEP_RESEARCH_SHOTS_DIR")?.takeIf { it.isNotBlank() } ?: System.getProperty("deepResearchShotsDir")) ?: File(app.cacheDir, "deep-research-shots").absolutePath)
            .apply { mkdirs() }

    @Before
    fun setup() {
        shadowOf(app).grantPermissions(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.CAMERA)
    }

    private fun newVm(): VerumViewModel {
        val v = EvidenceVault(
            File(app.cacheDir, "dr-ui-vault-${System.nanoTime()}"),
            masterKeyProvider = { SecretKeySpec(ByteArray(32) { 9 }, "AES") }
        )
        return VerumViewModel(app, IdentityService(app, InMemoryIdentityKeyStore()), vault = v, seedSampleCase = false)
    }

    private fun sampleResult(otsStatus: OtsStatus, otsMsg: String): SealedDeepResearchResult {
        val src = RetrievedSource(
            sourceId = "W1",
            kind = SourceKind.EXTERNAL_WEB,
            title = "PAIA Transparency Guide",
            publisher = "example.org",
            authorOrRole = "Public Records Desk",
            url = "https://example.org/paia-guide",
            publishedDate = "2026-05-01",
            retrievedUtc = "2026-12-31T03:30:00Z",
            retrievedSast = "31 Dec 2026 05:30 SAST",
            sha512 = "b".repeat(128),
            locatorNote = "saved web extract, excerpt 1",
            fullText = "Public bodies must respond to PAIA requests within 30 days under section 25.",
            fetchStatus = SourceFetchStatus.READ_FULL
        )
        val report = DeepResearchReport(
            reportId = "DR-88421001",
            question = "What are the statutory response deadlines under PAIA in South Africa?",
            jurisdiction = "South Africa",
            generatedUtc = "2026-12-31T03:30:00Z",
            generatedSast = "31 December 2026 05:30 SAST (UTC+2)",
            summaryPoints = listOf(
                "F-01: External source W1 states that public bodies must respond within 30 days under section 25. [W1]",
                "F-02: External source W2 records Act 2 of 2000 gives effect to section 32 of the Constitution. [W2]"
            ),
            method = MethodRecord(
                subquestions = listOf("What official records address PAIA response deadlines?"),
                queries = listOf("PAIA section 25 30 days South Africa"),
                providersUsed = listOf("DuckDuckGo", "Wikipedia", "GDELT"),
                sourcesFound = 4,
                sourcesRead = 3,
                sourcesUnavailable = 1,
                modelName = "On-device LFM3 (llama.cpp)"
            ),
            findings = listOf(
                AnchoredFinding(
                    id = "F-01",
                    statement = "External source W1 states that public bodies must respond within 30 days under section 25.",
                    verbatimQuote = "Public bodies must respond to PAIA requests within 30 days under section 25.",
                    sourceId = "W1",
                    anchorLine = src.inlineAnchor()
                )
            ),
            timeline = emptyList(),
            conflicts = emptyList(),
            whatSourcesDoNotShow = listOf(
                "Not established on this record: W3 (paywalled) could not be read in full.",
                "Not established on this record: intent or legal liability of any named person or organisation."
            ),
            followUpQuestions = listOf("What municipal PAIA compliance returns were filed in 2026?"),
            externalSources = listOf(src),
            sealedVaultSources = emptyList()
        )
        val dummyPdf = File(app.cacheDir, "sample_dr_sealed.pdf").apply { writeText("%PDF-1.4") }
        return SealedDeepResearchResult(
            report = report,
            sealedPdfFile = dummyPdf,
            sealId = "VO-9B41E72C3D10",
            sha512 = "9b41e72c3d10f5a8".repeat(8),
            sealedSha512 = "c1a2b3d4e5f60718".repeat(8),
            verifyUrl = "https://verumglobal.foundation/verify.html",
            otsStatus = otsStatus,
            otsProofFile = null,
            otsMessage = otsMsg
        )
    }

    @Test
    fun rendersResearchProgressCardAndCapturesScreenshot() {
        val vm = newVm()
        vm.setDeepResearchUiPreview(
            progress = ResearchProgress(
                stage = ResearchStage.FETCHING,
                detail = "Read 3 of 6: en.wikipedia.org — hashing retrieved bytes…",
                completedSteps = 3,
                totalSteps = 7,
                sourcesFound = 6,
                sourcesRead = 3
            )
        )
        compose.setContent { VerumOmnisTheme { VerumApp(vm, initialScreen = "CHAT") } }
        compose.waitForIdle()
        compose.onNodeWithText("DEEP RESEARCH · ON-DEVICE").assertIsDisplayed()
        compose.onNodeWithText("Cancel").assertIsDisplayed()
        compose.onRoot().captureRoboImage(File(shotsDir, "01_deep_research_progress.png").absolutePath)
    }

    @Test
    fun rendersFinishedSealedReportCardAndCapturesScreenshot() {
        val vm = newVm()
        vm.setDeepResearchUiPreview(
            result = sampleResult(
                otsStatus = OtsStatus.PENDING,
                otsMsg = "OpenTimestamps calendar accepted digest (alice.btc.calendar.opentimestamps.org). Bitcoin confirmation pending."
            )
        )
        compose.setContent { VerumOmnisTheme { VerumApp(vm, initialScreen = "CHAT") } }
        compose.waitForIdle()
        compose.onNodeWithText("SEALED DEEP RESEARCH REPORT").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Share sealed").performScrollTo().assertIsDisplayed()
        compose.onRoot().captureRoboImage(File(shotsDir, "02_deep_research_sealed_report.png").absolutePath)
    }

    @Test
    fun rendersOtsHeldReportCardAndCapturesScreenshot() {
        val vm = newVm()
        vm.setDeepResearchUiPreview(
            result = sampleResult(
                otsStatus = OtsStatus.OFFLINE,
                otsMsg = "Sharing held: Offline — OpenTimestamps calendar has not accepted digest yet."
            )
        )
        compose.setContent { VerumOmnisTheme { VerumApp(vm, initialScreen = "CHAT") } }
        compose.waitForIdle()
        compose.onNodeWithText("Retry OpenTimestamps anchor to unlock sharing").performScrollTo().assertIsDisplayed()
        compose.onRoot().captureRoboImage(File(shotsDir, "03_deep_research_ots_held.png").absolutePath)
    }
}
