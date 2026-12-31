package com.verumomnis.forensic

import android.app.Application
import com.verumomnis.forensic.model.OtsStatus
import com.verumomnis.forensic.research.DeepResearchPdfBuilder
import com.verumomnis.forensic.research.DeepResearchPipeline
import com.verumomnis.forensic.research.DeepResearchSynthesizer
import com.verumomnis.forensic.research.FreeWebResearchClient
import com.verumomnis.forensic.research.ResearchHttpClient
import com.verumomnis.forensic.research.ResearchHttpResponse
import com.verumomnis.forensic.research.ResearchRequest
import com.verumomnis.forensic.research.ResearchStage
import com.verumomnis.forensic.research.SourceFetchStatus
import com.verumomnis.forensic.research.VaultDocumentInput
import com.verumomnis.forensic.seal.OpenTimestampsClient
import com.verumomnis.forensic.seal.SealedExportGateway
import com.verumomnis.forensic.vault.EvidenceVault
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File
import java.time.Instant
import javax.crypto.spec.SecretKeySpec

/**
 * Offline JVM test running the full deep research pipeline against recorded fixtures
 * (DuckDuckGo HTML, Wikipedia JSON, GDELT JSON, and fetched HTML pages — zero live network).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class DeepResearchPipelineTest {

    private val app: Application get() = RuntimeEnvironment.getApplication()

    private val fakeOtsBytes = byteArrayOf(
        0x00, 0x4f, 0x70, 0x65, 0x6e, 0x54, 0x69, 0x6d, 0x65, 0x73, 0x74, 0x61, 0x6d, 0x70, 0x73,
        0x00, 0x00, 0x50, 0x72, 0x6f, 0x6f, 0x66, 0x00, 0x01, 0x02, 0x03
    )

    private fun testVault(): EvidenceVault = EvidenceVault(
        File(app.cacheDir, "dr-vault-${System.nanoTime()}"),
        masterKeyProvider = { SecretKeySpec(ByteArray(32) { 7 }, "AES") }
    )

    private fun recordedHttpClient(): ResearchHttpClient = ResearchHttpClient { url ->
        when {
            url.startsWith("https://html.duckduckgo.com/html/") -> ResearchHttpResponse(
                200,
                """<div class="result"><a class="result__a" href="https://example.org/paia-guide">PAIA Transparency Guide</a><a class="result__snippet">South Africa enacted the Promotion of Access to Information Act in 2000.</a></div>""",
                "text/html", url
            )
            url.startsWith("https://en.wikipedia.org/w/api.php") -> ResearchHttpResponse(
                200,
                """{"query":{"search":[{"title":"Promotion of Access to Information Act, 2000","snippet":"Act 2 of 2000 gives effect to section 32 of the Constitution.","timestamp":"2026-06-15T10:00:00Z"}]}}""",
                "application/json", url
            )
            url.startsWith("https://api.gdeltproject.org/api/v2/doc/doc") -> ResearchHttpResponse(
                200,
                """{"articles":[{"url":"https://news.example.org/paia-audit","title":"Information Regulator publishes 2026 PAIA compliance audit","domain":"news.example.org","seendate":"20261112T080000Z"}]}""",
                "application/json", url
            )
            url.startsWith("https://www.courtlistener.com/") -> ResearchHttpResponse(200, """{"results":[]}""", "application/json", url)
            url == "https://example.org/paia-guide" -> ResearchHttpResponse(
                200,
                """<html><head><title>PAIA Transparency Guide</title><meta name="author" content="Public Records Desk"><meta name="date" content="2026-05-01"></head><body><p>On 2000-02-03 Parliament assented to the Promotion of Access to Information Act 2 of 2000 in South Africa. Public bodies must respond to PAIA requests within 30 days under section 25.</p></body></html>""",
                "text/html", url
            )
            url.startsWith("https://en.wikipedia.org/wiki/") -> ResearchHttpResponse(
                200,
                """<html><head><title>Promotion of Access to Information Act, 2000</title></head><body><p>The Promotion of Access to Information Act, 2000 gives effect to the constitutional right of access to any information held by the state.</p></body></html>""",
                "text/html", url
            )
            url == "https://news.example.org/paia-audit" -> ResearchHttpResponse(403, "Forbidden", "text/html", url)
            else -> ResearchHttpResponse(404, "", "text/plain", url)
        }
    }

    @Test
    fun runsFullRecordedPipelineAutoSealsAndAnchorsReport() = runTest {
        val fixedNow = Instant.parse("2026-12-31T04:00:00Z")
        val stages = mutableListOf<ResearchStage>()
        val pipeline = DeepResearchPipeline(
            webClient = FreeWebResearchClient(recordedHttpClient()) { fixedNow },
            completer = { prompt, _ ->
                if (prompt.contains("neutral research planner")) {
                    "Promotion of Access to Information Act 2 of 2000 South Africa\nPAIA section 25 response deadline 30 days"
                } else {
                    "External source states that Parliament assented to Act 2 of 2000 on 2000-02-03."
                }
            },
            modelName = "Test On-Device LFM3",
            anchorDelivered = {
                OpenTimestampsClient.OtsResult.Success(
                    calendar = "https://alice.btc.calendar.opentimestamps.org",
                    proof = fakeOtsBytes,
                    status = OtsStatus.PENDING
                )
            },
            nowProvider = { fixedNow }
        )

        val vault = testVault()
        val result = pipeline.run(
            context = app,
            vault = vault,
            request = ResearchRequest(
                question = "What are the statutory response deadlines under PAIA in South Africa?",
                jurisdiction = "South Africa",
                includeSealedVaultDocs = true,
                vaultDocuments = listOf(
                    VaultDocumentInput(
                        fileName = "paia_request_letter.pdf",
                        sealId = "VO-TEST12345678",
                        sha512 = "a".repeat(128),
                        pageCount = 2,
                        extractedText = "On 2026-10-01 the requester submitted a formal PAIA request to the municipal office."
                    )
                ),
                timestampMs = fixedNow.toEpochMilli()
            ),
            onProgress = { stages += it.stage }
        )

        // Pipeline traversed all stages and produced a sealed PDF in the vault.
        assertTrue(stages.contains(ResearchStage.PLANNING))
        assertTrue(stages.contains(ResearchStage.SEARCHING))
        assertTrue(stages.contains(ResearchStage.FETCHING))
        assertTrue(stages.contains(ResearchStage.SYNTHESISING))
        assertTrue(stages.contains(ResearchStage.SEALING))
        assertTrue(stages.contains(ResearchStage.COMPLETE))

        // Sealed PDF verifies cleanly through SealedExportGateway (VO-SEAL2).
        assertTrue(result.sealedPdfFile.isFile)
        val pdfCheck = SealedExportGateway.verifySealedPdf(result.sealedPdfFile.readBytes())
        assertTrue("Expected VO-SEAL2 sealed PDF, got $pdfCheck", pdfCheck is SealedExportGateway.PdfSealCheck.SealedV2)
        assertTrue(result.canShareNow)
        assertEquals(OtsStatus.PENDING, result.otsStatus)
        assertTrue(result.otsProofFile?.isFile == true)

        // Anchoring, external labelling, paywalled source disclosure, and neutrality.
        assertTrue(result.report.findings.isNotEmpty())
        assertTrue(result.report.findings.all { it.anchorLine.isNotBlank() && it.verbatimQuote.isNotBlank() })
        assertTrue(result.report.findings.none { DeepResearchSynthesizer.containsBannedLanguage(it.statement) })
        assertTrue(result.report.externalSources.any { it.fetchStatus == SourceFetchStatus.PAYWALLED })
        assertTrue(result.report.whatSourcesDoNotShow.any { it.contains("could not be read in full") })
        assertTrue(result.report.sealedVaultSources.size == 1)
        assertTrue(result.report.timeline.any { it.date == "2000-02-03" })
    }

    @Test
    fun holdsSharingWhenOpenTimestampsCalendarIsOffline() = runTest {
        val fixedNow = Instant.parse("2026-12-31T04:05:00Z")
        val pipeline = DeepResearchPipeline(
            webClient = FreeWebResearchClient(recordedHttpClient()) { fixedNow },
            anchorDelivered = {
                OpenTimestampsClient.OtsResult.Failure("Offline — calendar unreachable", OtsStatus.OFFLINE)
            },
            nowProvider = { fixedNow }
        )

        val result = pipeline.run(
            context = app,
            vault = testVault(),
            request = ResearchRequest(question = "PAIA response deadlines", jurisdiction = "South Africa", timestampMs = fixedNow.toEpochMilli())
        )

        assertEquals(OtsStatus.OFFLINE, result.otsStatus)
        assertFalse(result.canShareNow)
        val decision = SealedExportGateway.prepareForExport(
            context = app,
            sourceFile = result.sealedPdfFile,
            otsStatus = result.otsStatus,
            requireOtsAccepted = true
        )
        assertTrue(decision is SealedExportGateway.ExportDecision.Held)
    }

    @Test
    fun blocksPrivateAndNonHttpsUrlsAndRejectsBannedVerdictLanguage() {
        assertFalse(FreeWebResearchClient.isSafePublicHttpsUrl("http://example.org/test"))
        assertFalse(FreeWebResearchClient.isSafePublicHttpsUrl("https://localhost/admin"))
        assertFalse(FreeWebResearchClient.isSafePublicHttpsUrl("https://127.0.0.1/secret"))
        assertFalse(FreeWebResearchClient.isSafePublicHttpsUrl("https://192.168.1.1/router"))
        assertTrue(FreeWebResearchClient.isSafePublicHttpsUrl("https://en.wikipedia.org/wiki/PAIA"))

        assertTrue(DeepResearchSynthesizer.containsBannedLanguage("The director is guilty of perjury."))
        assertTrue(DeepResearchSynthesizer.containsBannedLanguage("Confidence: 92%"))
        assertFalse(DeepResearchSynthesizer.containsBannedLanguage("External source W1 states that section 25 sets a 30-day period."))
    }

    @Test
    fun pdfBuilderRendersMultiSectionReportPdf() {
        val plan = DeepResearchSynthesizer.plan("PAIA 30 day deadline", "South Africa")
        val report = DeepResearchSynthesizer.synthesise(
            reportId = "DR-UNIT01",
            plan = plan,
            externalSources = emptyList(),
            sealedVaultSources = emptyList(),
            providersUsed = listOf("DuckDuckGo"),
            sourcesFoundCount = 0,
            modelName = "Test"
        )
        val pdf = DeepResearchPdfBuilder.renderReportPdf(report)
        assertTrue(pdf.size > 1000)
        assertEquals("%PDF-", String(pdf.copyOfRange(0, 5), Charsets.US_ASCII))
    }
}
