package com.verumomnis.forensic.research

import android.content.Context
import com.verumomnis.forensic.seal.OpenTimestampsClient
import com.verumomnis.forensic.vault.EvidenceVault
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.coroutines.coroutineContext

/**
 * End-to-end on-device Deep Research Pipeline:
 *   1. Plan neutral queries from the user's question
 *   2. Search free public sources (DuckDuckGo, Wikipedia, GDELT, CourtListener)
 *   3. Fetch, clean, and SHA-512 hash each retrieved page
 *   4. Synthesise anchored findings strictly on-device (LFM3 / MiniCPM5 or deterministic fallback)
 *   5. Validate anchors, quotes, and Standard v2.0 neutrality rules
 *   6. Render and automatically seal PDF (VO-SEAL2, SHA-512, watermark, QR)
 *   7. Submit delivered sealed PDF digest to OpenTimestamps
 *
 * Nothing leaves the app unsealed: no unsealed draft is ever written to a shareable path.
 */
class DeepResearchPipeline(
    private val webClient: FreeWebResearchClient = FreeWebResearchClient(),
    private val completer: OnDeviceTextCompleter? = null,
    private val modelName: String = "On-device deterministic anchored extractor (LFM3/MiniCPM5 ready)",
    private val anchorDelivered: (ByteArray) -> OpenTimestampsClient.OtsResult = { bytes ->
        OpenTimestampsClient.submitDeliveredFile(bytes)
    },
    private val nowProvider: () -> Instant = { Instant.now() }
) {
    private val sastZone = ZoneId.of("Africa/Johannesburg")
    private val sastFmt = DateTimeFormatter.ofPattern("d MMM uuuu HH:mm 'SAST'", Locale.ENGLISH)

    suspend fun run(
        context: Context,
        vault: EvidenceVault,
        request: ResearchRequest,
        onProgress: (ResearchProgress) -> Unit = {}
    ): SealedDeepResearchResult = withContext(Dispatchers.IO) {
        require(request.question.isNotBlank()) { "Enter a research question first." }

        // Stage 1: Planning
        coroutineContext.ensureActive()
        onProgress(ResearchProgress(ResearchStage.PLANNING, "Planning neutral search queries…", 1, 7))
        val plan = DeepResearchSynthesizer.plan(request.question, request.jurisdiction, completer)

        // Stage 2: Searching free public sources
        coroutineContext.ensureActive()
        onProgress(ResearchProgress(ResearchStage.SEARCHING, "Searching DuckDuckGo, Wikipedia, GDELT & legal databases…", 2, 7))
        val allHits = mutableListOf<SearchHit>()
        val providersUsed = mutableSetOf<String>()

        // User-supplied HTTPS URLs go first (capped at 5).
        request.userUrls.take(5).filter { FreeWebResearchClient.isSafePublicHttpsUrl(it) }.forEach { url ->
            allHits += SearchHit(provider = "User URL", title = FreeWebResearchClient.hostOf(url), url = url, snippet = "")
            providersUsed += "User URL"
        }

        for (query in plan.queries.take(4)) {
            coroutineContext.ensureActive()
            val (hits, providers) = webClient.searchAllFreeSources(query, maxPerProvider = 3)
            allHits += hits
            providersUsed += providers
        }
        val dedupedHits = allHits.distinctBy { it.url }.take(8)

        // Stage 3: Fetching and hashing sources
        coroutineContext.ensureActive()
        onProgress(ResearchProgress(ResearchStage.FETCHING, "Reading ${dedupedHits.size} source(s)…", 3, 7, sourcesFound = dedupedHits.size))
        val externalSources = mutableListOf<RetrievedSource>()
        dedupedHits.forEachIndexed { idx, hit ->
            coroutineContext.ensureActive()
            val src = webClient.fetchSource("W${idx + 1}", hit)
            externalSources += src
            onProgress(
                ResearchProgress(
                    stage = ResearchStage.FETCHING,
                    detail = "Read ${idx + 1} of ${dedupedHits.size}: ${src.publisher}",
                    completedSteps = 3,
                    totalSteps = 7,
                    sourcesFound = dedupedHits.size,
                    sourcesRead = externalSources.count { it.fetchStatus == SourceFetchStatus.READ_FULL }
                )
            )
        }

        // Optional: include user-supplied sealed vault documents (strictly on-device).
        val now = nowProvider()
        val utc = DateTimeFormatter.ISO_INSTANT.format(now)
        val sast = sastFmt.format(now.atZone(sastZone))
        val sealedSources = if (request.includeSealedVaultDocs) {
            request.vaultDocuments.mapIndexed { idx, doc ->
                RetrievedSource(
                    sourceId = "S${idx + 1}",
                    kind = SourceKind.SEALED_VAULT_DOC,
                    title = doc.fileName,
                    publisher = "User Evidence Vault",
                    authorOrRole = "Sealed document supplied by user",
                    url = "vault://${doc.fileName}",
                    publishedDate = "sealed record",
                    retrievedUtc = utc,
                    retrievedSast = sast,
                    sha512 = doc.sha512,
                    locatorNote = "pages 1-${doc.pageCount.coerceAtLeast(1)}",
                    fullText = doc.extractedText.take(12_000),
                    fetchStatus = if (doc.extractedText.isNotBlank()) SourceFetchStatus.READ_FULL else SourceFetchStatus.FAILED,
                    sealId = doc.sealId
                )
            }
        } else emptyList()

        // Stage 4 & 5: On-device synthesis and Standard v2.0 validation
        coroutineContext.ensureActive()
        onProgress(
            ResearchProgress(
                ResearchStage.SYNTHESISING,
                "Synthesising anchored findings on-device…",
                4, 7,
                sourcesFound = dedupedHits.size,
                sourcesRead = externalSources.count { it.fetchStatus == SourceFetchStatus.READ_FULL } + sealedSources.size
            )
        )
        val reportId = "DR-${request.timestampMs.toString().takeLast(8)}"
        val report = DeepResearchSynthesizer.synthesise(
            reportId = reportId,
            plan = plan,
            externalSources = externalSources,
            sealedVaultSources = sealedSources,
            providersUsed = providersUsed.toList(),
            sourcesFoundCount = dedupedHits.size,
            modelName = modelName,
            completer = completer,
            now = now
        )

        coroutineContext.ensureActive()
        onProgress(ResearchProgress(ResearchStage.VALIDATING, "Verified ${report.findings.size} anchored finding(s)", 5, 7, dedupedHits.size, report.method.sourcesRead))

        // Stage 6 & 7: Automatic PDF rendering, VO-SEAL2 sealing, and OpenTimestamps submission
        coroutineContext.ensureActive()
        onProgress(ResearchProgress(ResearchStage.SEALING, "Rendering and sealing report PDF (VO-SEAL2)…", 6, 7, dedupedHits.size, report.method.sourcesRead))
        val sealedResult = DeepResearchPdfBuilder.buildAndSeal(
            context = context,
            vault = vault,
            report = report,
            timestampMs = request.timestampMs,
            anchorDelivered = {
                onProgress(ResearchProgress(ResearchStage.ANCHORING, "Submitting sealed digest to OpenTimestamps…", 7, 7, dedupedHits.size, report.method.sourcesRead))
                anchorDelivered(it)
            }
        )

        onProgress(ResearchProgress(ResearchStage.COMPLETE, "Sealed report ${sealedResult.sealId} saved to vault", 7, 7, dedupedHits.size, report.method.sourcesRead))
        sealedResult
    }
}
