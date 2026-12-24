package com.verumomnis.forensic.engine

import android.content.Context
import com.verumomnis.forensic.data.EvidenceDocument
import com.verumomnis.forensic.data.ScanFinding
import com.verumomnis.forensic.data.PerjuryFlag
import com.verumomnis.forensic.engine.ai.ConstitutionalExtractionEngine
import com.verumomnis.forensic.engine.ai.ModelAutoProvisioner
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.withContext
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Locale
import kotlin.math.abs
import kotlin.math.sqrt

/**
 * Nine-brain deterministic + AI forensic fusion pipeline.
 *
 * Brain 1: Text / Linguistic consistency
 * Brain 2: Visual / Pixel / OCR forgery screening (PdfVisualForensics)
 * Brain 3: Metadata & XMP chronology
 * Brain 4: Document structure & object graph anomalies
 * Brain 5: Cross-document contradiction & statement tension
 * Brain 6: Financial / numeric flow consistency
 * Brain 7: Entity network & relationship mapping
 * Brain 8: Seal, hash chain and provenance verification
 * Brain 9: Constitutional AI extraction and review synthesis
 *
 * Constitution boundary: brains emit indicators and source-anchored observations.
 * None of them declare guilt, dishonesty, or prove forgery. The court decides.
 */
object NineBrainEngine {

    data class BrainResult(
        val brainId: Int,
        val name: String,
        val status: String,
        val findings: List<ScanFinding>,
        val metrics: Map<String, String>,
        val durationMs: Long,
        val note: String = ""
    )

    data class NineBrainReport(
        val protocolVersion: String,
        val startedAtIso: String,
        val durationMs: Long,
        val brains: List<BrainResult>,
        val consolidatedFindings: List<ScanFinding>,
        val crossBrainContradictions: List<PerjuryFlag>,
        val visualSummary: String,
        val aiStatus: String,
        val deterministicHash: String
    )

    const val BRAIN_COUNT = 9
    const val BRAIN_2_NAME = "Visual, Pixel & OCR Forgery Screening"

    private fun isoNow(): String = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US).format(java.util.Date())

    fun brainNames(): List<String> = listOf(
        "Linguistic & Statement Consistency",
        BRAIN_2_NAME,
        "Metadata & Chronology",
        "PDF Structure & Object Graph",
        "Cross-Document Tension",
        "Numeric & Financial Flow",
        "Entity Network",
        "Seal & Provenance Chain",
        "Constitutional AI Synthesis"
    )

    suspend fun runAll(
        context: Context,
        documents: List<EvidenceDocument>,
        aiModel: com.verumomnis.forensic.engine.ai.ConstitutionalAiModel? = null,
        enableVisual: Boolean = true,
        pixelPageCap: Int = 180,
        ocrPageCap: Int = 120,
        onProgress: suspend (Int, String) -> Unit = { _, _ -> }
    ): NineBrainReport = withContext(Dispatchers.Default) {
        val startWall = System.currentTimeMillis()
        val startedIso = isoNow()
        onProgress(0, "Nine-brain fusion starting")

        val brains = supervisorScope {
            val deferred = mutableListOf<kotlinx.coroutines.Deferred<BrainResult>>()
            // Brain 1
            deferred += async { runTimed(1, brainNames()[0]) { b1Linguistic(documents) } }
            // Brain 2 — always run visual/OCR screening (B2), even when other brains are AI-bound
            deferred += async {
                runTimed(2, brainNames()[1]) {
                    if (enableVisual) {
                        b2Visual(context, documents, pixelPageCap, ocrPageCap)
                    } else {
                        BrainPayload(emptyList(), mapOf("enabled" to "false"), "Visual screening disabled by caller")
                    }
                }
            }
            deferred += async { runTimed(3, brainNames()[2]) { b3MetadataChronology(documents) } }
            deferred += async { runTimed(4, brainNames()[3]) { b4Structure(documents) } }
            deferred += async { runTimed(5, brainNames()[4]) { b5CrossDocument(documents) } }
            deferred += async { runTimed(6, brainNames()[5]) { b6NumericFlow(documents) } }
            deferred += async { runTimed(7, brainNames()[6]) { b7EntityNetwork(documents) } }
            deferred += async { runTimed(8, brainNames()[7]) { b8SealChain(documents) } }
            deferred += async {
                runTimed(9, brainNames()[8]) {
                    b9ConstitutionalAi(context, documents, aiModel, onProgress)
                }
            }
            deferred.awaitAll()
        }

        onProgress(90, "Consolidating nine-brain findings")
        val allFindings = brains.flatMap { it.findings }
        val contradictions = ForensicService.buildPerjuryFlags(documents, allFindings)
        val visualBrain = brains.firstOrNull { it.brainId == 2 }
        val visualSummary = buildString {
            append(visualBrain?.metrics?.get("summary") ?: "B2 not executed")
            visualBrain?.metrics?.get("pagesScreened")?.let { append(" | pagesScreened=$it") }
            visualBrain?.metrics?.get("pagesOcr")?.let { append(" | pagesOcr=$it") }
            visualBrain?.metrics?.get("indicatorCount")?.let { append(" | indicators=$it") }
        }
        val aiBrain = brains.firstOrNull { it.brainId == 9 }
        val aiStatus = aiBrain?.status + ": " + (aiBrain?.note ?: "")

        val digestInput = buildString {
            append(ProtocolV34.PROTOCOL_ID).append('|')
            documents.sortedBy { it.sha512 }.forEach { append(it.sha512).append(',') }
            brains.sortedBy { it.brainId }.forEach { b ->
                append('|').append(b.brainId).append(':').append(b.status).append(':').append(b.findings.size)
            }
            append("|C=").append(contradictions.size)
        }
        val digest = sha512(digestInput)

        onProgress(100, "Nine-brain fusion complete")
        NineBrainReport(
            protocolVersion = ProtocolV34.PROTOCOL_ID,
            startedAtIso = startedIso,
            durationMs = System.currentTimeMillis() - startWall,
            brains = brains.sortedBy { it.brainId },
            consolidatedFindings = allFindings.sortedWith(compareByDescending<ScanFinding> { it.severity }.thenBy { it.sourceFile }),
            crossBrainContradictions = contradictions,
            visualSummary = visualSummary,
            aiStatus = aiStatus,
            deterministicHash = digest
        )
    }

    private class BrainPayload(
        val findings: List<ScanFinding>,
        val metrics: Map<String, String> = emptyMap(),
        val note: String = ""
    )

    private suspend fun runTimed(id: Int, name: String, block: suspend () -> BrainPayload): BrainResult {
        val t0 = System.currentTimeMillis()
        return try {
            val p = block()
            BrainResult(
                brainId = id,
                name = name,
                status = if (p.findings.isEmpty()) "CLEAR" else "INDICATORS_RAISED",
                findings = p.findings,
                metrics = p.metrics,
                durationMs = System.currentTimeMillis() - t0,
                note = p.note
            )
        } catch (t: Throwable) {
            BrainResult(
                brainId = id,
                name = name,
                status = "ERROR",
                findings = emptyList(),
                metrics = mapOf("error" to (t.message ?: t.javaClass.simpleName)),
                durationMs = System.currentTimeMillis() - t0,
                note = "Brain $id failed safely; other brains continued."
            )
        }
    }

    private fun b1Linguistic(docs: List<EvidenceDocument>): BrainPayload {
        val findings = mutableListOf<ScanFinding>()
        var hedges = 0
        var absoluteClaims = 0
        val hedgeWords = listOf("perhaps", "maybe", "not sure", "vague", "approximately", "roughly", "uncertain")
        val absoluteWords = listOf("never", "always", "impossible", "categorically", "100% certain", "without a doubt")
        for (d in docs) {
            val lower = d.extractedText.lowercase()
            val h = hedgeWords.count { lower.contains(it) }
            val a = absoluteWords.count { lower.contains(it) }
            hedges += h
            absoluteClaims += a
            if (h >= 2 && a >= 1) {
                findings += ScanFinding(
                    id = "B1-${d.id.take(8)}",
                    title = "Mixed hedged and absolute language in ${d.fileName}",
                    detail = "Document uses both hedging ($h) and absolute ($a) phrasing. Indicator only — examiner review required.",
                    severity = "LOW",
                    category = "Linguistic consistency",
                    sourceFile = d.fileName,
                    evidenceQuote = d.extractedText.take(160),
                    pageNumber = 1,
                    confidence = 0.55
                )
            }
        }
        return BrainPayload(findings, mapOf("hedges" to "$hedges", "absoluteClaims" to "$absoluteClaims"))
    }

    private suspend fun b2Visual(
        context: Context,
        docs: List<EvidenceDocument>,
        pixelPageCap: Int,
        ocrPageCap: Int
    ): BrainPayload {
        val all = mutableListOf<ScanFinding>()
        var pagesScreened = 0
        var pagesOcr = 0
        val perDoc = mutableListOf<String>()
        val pdfFiles = docs.filter { it.mimeType.contains("pdf", ignoreCase = true) || it.originalFileName.endsWith(".pdf", true) }
        for (d in pdfFiles) {
            val file = ForensicService.resolveDocumentFile(context, d) ?: continue
            val report = PdfVisualForensics.analyzeDocument(
                context = context,
                file = file,
                maxPixelPages = pixelPageCap,
                maxOcrPages = ocrPageCap
            )
            pagesScreened += report.pagesPixelScreened
            pagesOcr += report.pagesOcrProcessed
            for (ind in report.indicators) {
                all += ScanFinding(
                    id = "B2-${ind.pageNumber}-${all.size}",
                    title = "Visual/OCR indicator (page ${ind.pageNumber})",
                    detail = "${ind.description} [B2 screening indicator — does not prove forgery or wrongdoing]",
                    severity = ind.severity,
                    category = "B2 Visual Forensics",
                    sourceFile = d.fileName,
                    evidenceQuote = "Page ${ind.pageNumber}: ${ind.code}",
                    pageNumber = ind.pageNumber,
                    confidence = 0.6
                )
            }
            perDoc += "${d.fileName}: px=${report.pagesPixelScreened}, ocr=${report.pagesOcrProcessed}, imgXObjects=${report.imageXObjectCount}, ind=${report.indicators.size}"
        }
        val summary = "B2 STRUCTURAL COVERAGE: docs=${pdfFiles.size}, pixelPages=$pagesScreened (cap $pixelPageCap), ocrPages=$pagesOcr (cap $ocrPageCap)"
        val metrics = mutableMapOf(
            "summary" to summary,
            "pagesScreened" to "$pagesScreened",
            "pagesOcr" to "$pagesOcr",
            "pixelCap" to "$pixelPageCap",
            "ocrCap" to "$ocrPageCap",
            "indicatorCount" to "${all.size}",
            "perDocument" to perDoc.joinToString(" | ")
        )
        return BrainPayload(all, metrics, summary)
    }

    private fun b3MetadataChronology(docs: List<EvidenceDocument>): BrainPayload {
        val findings = mutableListOf<ScanFinding>()
        var datedCount = 0
        for (d in docs) {
            val dates = ForensicService.extractChronologyDates(listOf(d))
            datedCount += dates.size
            if (d.dateCreated.isNotBlank() && d.dateSealed.isNotBlank() && d.dateSealed < d.dateCreated) {
                findings += ScanFinding(
                    id = "B3-${d.id.take(8)}",
                    title = "Seal timestamp precedes stated creation date in ${d.fileName}",
                    detail = "Created ${d.dateCreated}, sealed ${d.dateSealed}. Verify clock settings and source timezone.",
                    severity = "MEDIUM",
                    category = "Metadata chronology",
                    sourceFile = d.fileName,
                    evidenceQuote = "created=${d.dateCreated} sealed=${d.dateSealed}",
                    pageNumber = 1,
                    confidence = 0.7
                )
            }
        }
        return BrainPayload(findings, mapOf("distinctDates" to "$datedCount"))
    }

    private fun b4Structure(docs: List<EvidenceDocument>): BrainPayload {
        val findings = mutableListOf<ScanFinding>()
        var failedChecks = 0
        var totalChecks = 0
        for (d in docs) {
            totalChecks += d.integrityChecks.size
            val failed = d.integrityChecks.filter { !it.passed }
            failedChecks += failed.size
            for (fc in failed.take(4)) {
                findings += ScanFinding(
                    id = "B4-${d.id.take(8)}-${fc.name.hashCode().toUInt()}",
                    title = "Structural check flagged: ${fc.name}",
                    detail = "${fc.detail} (Structural indicator — not proof of alteration.)",
                    severity = "MEDIUM",
                    category = "Document structure",
                    sourceFile = d.fileName,
                    evidenceQuote = fc.name,
                    pageNumber = 1,
                    confidence = 0.65
                )
            }
        }
        return BrainPayload(findings, mapOf("checksRun" to "$totalChecks", "checksFlagged" to "$failedChecks"))
    }

    private fun b5CrossDocument(docs: List<EvidenceDocument>): BrainPayload {
        val findings = mutableListOf<ScanFinding>()
        var pairsCompared = 0
        for (i in docs.indices) {
            for (j in i + 1 until docs.size) {
                pairsCompared++
                val a = docs[i]
                val b = docs[j]
                if (a.sha512.isNotBlank() && a.sha512 == b.sha512) continue
                val numsA = Regex("""\b\d{4,6}\b""").findAll(a.extractedText).map { it.value }.toSet()
                val numsB = Regex("""\b\d{4,6}\b""").findAll(b.extractedText).map { it.value }.toSet()
                val sharedRefs = numsA.intersect(numsB)
                if (sharedRefs.isNotEmpty() && a.findings.isNotEmpty() && b.findings.isNotEmpty()) {
                    val fa = a.findings.first()
                    val fb = b.findings.first()
                    if (fa.evidenceQuote.isNotBlank() && fb.evidenceQuote.isNotBlank() && fa.evidenceQuote != fb.evidenceQuote) {
                        findings += ScanFinding(
                            id = "B5-${i}-${j}",
                            title = "Cross-source tension on shared reference ${sharedRefs.first()}",
                            detail = "${a.fileName} and ${b.fileName} share reference $sharedRefs.first() but carry differing statements. Examiner comparison advised.",
                            severity = "MEDIUM",
                            category = "Cross-document tension",
                            sourceFile = a.fileName,
                            evidenceQuote = fa.evidenceQuote.take(120),
                            pageNumber = fa.pageNumber,
                            confidence = 0.6
                        )
                    }
                }
            }
        }
        return BrainPayload(findings, mapOf("pairsCompared" to "$pairsCompared"))
    }

    private fun b6NumericFlow(docs: List<EvidenceDocument>): BrainPayload {
        val findings = mutableListOf<ScanFinding>()
        val amounts = mutableListOf<Double>()
        val moneyRegex = Regex("""(?:R|ZAR|\$|USD)\s?([\d,]+(?:\.\d{2})?)""")
        for (d in docs) {
            for (m in moneyRegex.findAll(d.extractedText)) {
                val v = m.groupValues[1].replace(",", "").toDoubleOrNull()
                if (v != null) amounts += v
            }
        }
        if (amounts.size >= 3) {
            val mean = amounts.average()
            val variance = amounts.map { (it - mean) * (it - mean) }.average()
            val sd = sqrt(variance)
            if (sd > mean * 2 && mean > 0) {
                findings += ScanFinding(
                    id = "B6-dispersion",
                    title = "High dispersion across monetary values",
                    detail = "Observed ${amounts.size} monetary figures with wide spread relative to mean. Indicator only; verify source currency and context.",
                    severity = "LOW",
                    category = "Numeric flow",
                    sourceFile = docs.firstOrNull()?.fileName ?: "",
                    evidenceQuote = "amounts=${amounts.take(5).joinToString()}",
                    pageNumber = 1,
                    confidence = 0.45
                )
            }
        }
        return BrainPayload(findings, mapOf("monetaryFigures" to "${amounts.size}"))
    }

    private fun b7EntityNetwork(docs: List<EvidenceDocument>): BrainPayload {
        val entityCounts = mutableMapOf<String, Int>()
        for (d in docs) {
            for (e in d.entities) {
                if (e.isNotBlank()) entityCounts[e] = (entityCounts[e] ?: 0) + 1
            }
        }
        val hubs = entityCounts.filterValues { it >= 2 }.entries.sortedByDescending { it.value }.take(10)
        val findings = mutableListOf<ScanFinding>()
        if (hubs.size >= 4) {
            findings += ScanFinding(
                id = "B7-network-hub",
                title = "Dense recurring entity cluster (${hubs.size} recurring entities)",
                detail = "Entities appearing across multiple sources: ${hubs.joinToString { "${it.key} (${it.value})" }}. Relationship context requires human review.",
                severity = "LOW",
                category = "Entity network",
                sourceFile = docs.firstOrNull()?.fileName ?: "",
                evidenceQuote = hubs.take(3).joinToString { it.key },
                pageNumber = 1,
                confidence = 0.5
            )
        }
        return BrainPayload(findings, mapOf("uniqueEntities" to "${entityCounts.size}", "recurringEntities" to "${entityCounts.count { it.value >= 2 }}"))
    }

    private fun b8SealChain(docs: List<EvidenceDocument>): BrainPayload {
        val findings = mutableListOf<ScanFinding>()
        var verified = 0
        var unverified = 0
        for (d in docs) {
            if (d.sealVerified) verified++ else unverified++
            if (d.sealId.isNotBlank() && !d.sealVerified) {
                findings += ScanFinding(
                    id = "B8-${d.id.take(8)}",
                    title = "Seal present but not re-verified in this session: ${d.sealId}",
                    detail = "Verify at https://verumglobal.foundation/verify.html. A seal proves integrity of the record bytes, never the truth of an allegation.",
                    severity = "LOW",
                    category = "Seal & provenance",
                    sourceFile = d.fileName,
                    evidenceQuote = "Seal: ${d.sealId}",
                    pageNumber = 1,
                    confidence = 0.8
                )
            }
        }
        return BrainPayload(findings, mapOf("verifiedSeals" to "$verified", "unverifiedSeals" to "$unverified"))
    }

    private suspend fun b9ConstitutionalAi(
        context: Context,
        docs: List<EvidenceDocument>,
        aiModel: com.verumomnis.forensic.engine.ai.ConstitutionalAiModel?,
        onProgress: suspend (Int, String) -> Unit
    ): BrainPayload {
        if (aiModel == null) {
            return BrainPayload(
                emptyList(),
                mapOf("ai" to "unavailable", "fallback" to "deterministic rules applied"),
                "NO_AI_MODEL_ACTIVE: constitutional AI not loaded; deterministic extraction used (no report failure)."
            )
        }
        val provisioner = ModelAutoProvisioner(context)
        val statusBefore = provisioner.status()
        if (!statusBefore.isReady) {
            return BrainPayload(
                emptyList(),
                mapOf("ai" to "model-not-ready", "detail" to statusBefore.detail),
                "Model status: ${statusBefore.detail}. Deterministic pipeline remains active."
            )
        }
        return try {
            val engine = ConstitutionalExtractionEngine(context, aiModel)
            val out = engine.extractFromDocuments(docs.take(12)) { p -> onProgress(60 + (p * 25 / 100), "AI synthesis $p%") }
            val findings = out.findings.mapIndexed { idx, f ->
                ScanFinding(
                    id = "B9-AI-$idx",
                    title = f.title,
                    detail = "${f.detail} [AI candidate finding — requires human verification against cited source page]",
                    severity = f.severity,
                    category = "Constitutional AI",
                    sourceFile = f.sourceFile,
                    evidenceQuote = f.evidenceQuote,
                    pageNumber = f.pageNumber,
                    confidence = f.confidence
                )
            }
            BrainPayload(findings, mapOf("ai" to "used", "candidates" to "${findings.size}"), "Constitutional AI extraction completed")
        } catch (t: Throwable) {
            BrainPayload(
                emptyList(),
                mapOf("ai" to "failed", "error" to (t.message ?: t.javaClass.simpleName)),
                "AI extraction failed safely; deterministic brains preserved."
            )
        }
    }

    private fun sha512(text: String): String {
        val md = MessageDigest.getInstance("SHA-512")
        return md.digest(text.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
    }

    fun fusionSummary(report: NineBrainReport): String {
        val sb = StringBuilder()
        sb.appendLine("Nine-Brain Fusion Summary (${report.protocolVersion})")
        sb.appendLine("Deterministic digest: ${report.deterministicHash}")
        sb.appendLine("Brain 2 B2 coverage: ${report.visualSummary}")
        sb.appendLine("AI status: ${report.aiStatus}")
        for (b in report.brains) {
            sb.appendLine("Brain ${b.brainId} (${b.name}): ${b.status} — ${b.findings.size} findings [${b.durationMs} ms]")
        }
        return sb.toString()
    }

    internal fun normalizeScore(raw: Double): Double {
        if (raw.isNaN() || raw.isInfinite()) return 0.0
        return when {
            raw < 0.0 -> 0.0
            raw > 1.0 -> 1.0
            else -> raw
        }
    }

    internal fun boundedAbs(value: Int): Int = if (value == Int.MIN_VALUE) Int.MAX_VALUE else abs(value)
}
