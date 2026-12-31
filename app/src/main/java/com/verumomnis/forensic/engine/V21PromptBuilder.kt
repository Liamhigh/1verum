package com.verumomnis.forensic.engine

import com.verumomnis.forensic.core.ConstitutionalPrompt
import com.verumomnis.forensic.core.StandardV2Prompt
import com.verumomnis.forensic.core.V21ReportPrompt
import com.verumomnis.forensic.engine.ai.ConstitutionalExtractionResult
import com.verumomnis.forensic.model.ForensicFindings

/**
 * Shared input for the v2.1 report-writing prompt and its deterministic post-processor.
 *
 * [pageTexts] must contain only real extracted page text (PDF text layer or OCR result keyed
 * by one-based PDF page). It is never synthesised from model or candidate quotes, because
 * source-presence verification relies on it being independent of the model's output.
 */
data class V21MatterEvidence(
    val caseName: String,
    val sourceName: String,
    val sourceSha512: String,
    val totalPages: Int,
    val sourceSealId: String? = null,
    val outerSealId: String? = null,
    val jurisdictionLabel: String = "",
    val pageTexts: Map<Int, String> = emptyMap(),
    val sealRanges: List<V527IntegrityAudit.SealRangeAudit> = emptyList(),
    val creatorTool: String? = null,
    val producerTool: String? = null,
    val creationDateText: String? = null,
    val modificationDateText: String? = null,
    val textLayerPages: Int = 0,
    val ocrPages: Int = 0,
    val pagesPixelScreened: Int = 0,
    val pagesOcrCrossChecked: Int = 0,
    val unreadPageNumbers: List<Int> = emptyList(),
    val extractionCoverageSummary: String = "",
    val b2SummaryLines: List<String> = emptyList(),
    val integrityIndicators: List<String> = emptyList(),
    val constitutional: ConstitutionalExtractionResult? = null,
    val legacyFindings: ForensicFindings? = null,
    val hasOtsReceipt: Boolean = false,
    val requestedNotProduced: List<String> = emptyList(),
    val recordPairs: String = "",
    val recordSource: String = "",
    val registrarQueries: String = "none in the record",
    val modelNamePublic: String = V21ReportPrompt.MODEL_PUBLIC_NAME
) {
    fun normWs(s: String): String = s.replace(Regex("\\s+"), " ").trim()

    /** Embedded seal ID covering [page] from parsed footer ranges or the page text itself. */
    fun embeddedSealOnPage(page: Int): String? {
        val rangeSeal = sealRanges.firstOrNull { page >= it.startPage && page <= it.endPage }
            ?.sealIds?.split(" / ")?.firstOrNull { it.startsWith("VO-") }
        if (rangeSeal != null) return rangeSeal
        val txt = pageTexts[page] ?: return null
        return Regex("""Seal:\s*(VO-[A-Za-z0-9]+)""").find(txt)?.groupValues?.get(1)
            ?: Regex("""Seal ID[:\s]+(VO-[A-Za-z0-9]+)""").find(txt)?.groupValues?.get(1)
    }

    fun effectiveSealOnPage(page: Int): String =
        embeddedSealOnPage(page) ?: sourceSealId?.takeIf { it.isNotBlank() }
            ?: outerSealId?.takeIf { it.isNotBlank() } ?: "Not stated on PDF page: $page"

    fun configBlock(): String {
        val sealLines = linkedSetOf<String>()
        if (!sourceSealId.isNullOrBlank()) {
            val rangeText = sealRanges.takeIf { it.isNotEmpty() }?.let { rs ->
                "${rs.minOf { it.startPage }} to ${rs.maxOf { it.endPage }} (${rs.size} seal range(s)); source seal covers stated page bands"
            } ?: "$totalPages page(s) in supplied file"
            sealLines += "$sourceSealId : source file SHA-512 $sourceSha512 : $rangeText : sealed time as stated on page footers"
        }
        sealRanges.forEach { r ->
            val ts = r.sealTimestamp.ifBlank { "as stated on footer" }
            sealLines += "${r.sealIds} : bundle file SHA-512 $sourceSha512 : pages ${r.pageRange} : sealed time $ts"
        }
        if (!outerSealId.isNullOrBlank() && sealLines.none { it.startsWith(outerSealId) }) {
            sealLines += "$outerSealId : source file SHA-512 $sourceSha512 : $totalPages page(s) : outer seal timestamp not separately stated"
        }
        val sealIdsStr = if (sealLines.isEmpty()) {
            "No embedded VO- seal ID parsed on page footers; source file SHA-512 $sourceSha512 : $totalPages page(s) : seal time not stated"
        } else sealLines.joinToString("; ")

        val pairsStr = recordPairs.ifBlank {
            val innerCount = sealRanges.map { it.sealIds }.distinct().size
            if (innerCount > 1) {
                "${sealRanges.map { it.sealIds }.distinct().joinToString(" and ")} — distinct inner seal ranges inside $sourceName compared as component records"
            } else {
                "$sourceName (single supplied record; no second independent record bundle supplied)"
            }
        }
        val sourceStr = recordSource.ifBlank {
            "Vault-held PDF analysed as read; file SHA-512 verified by engine against stored original bytes before analysis; $extractionCoverageSummary".trim().trimEnd(';')
        }
        val jurStr = jurisdictionLabel.ifBlank { "Jurisdiction not established on this record" } +
            " — verified screening provisions listed in VERIFIED STATUTE TABLE below"
        val reqStr = if (requestedNotProduced.isEmpty()) {
            "none established on this record as formally requested and not produced"
        } else requestedNotProduced.joinToString("; ")

        return buildString {
            appendLine("MATTER: $caseName")
            appendLine("SEAL_IDS: $sealIdsStr")
            appendLine("RECORD_PAIRS: $pairsStr")
            appendLine("RECORD_SOURCE: $sourceStr")
            appendLine("PARTY_NAMES: each party is called by the name the record itself uses; role as stated on the page")
            appendLine("JURISDICTIONS: $jurStr")
            appendLine("REGISTRAR_QUERIES: ${registrarQueries.ifBlank { "none in the record" }}")
            appendLine("REQUESTED_NOT_PRODUCED: $reqStr")
            appendLine("VERIFICATION_SUPPLIED: no (.ots receipt bytes and block explorer/node output are not supplied to the model; $ANCHOR_LABEL)")
            appendLine("EXAMINER_REFERRALS: handwriting, signature authenticity, authorship, intent and legal characterisation -> referred to examiner/tribunal")
            appendLine("OUTPUT: full report")
        }.trimEnd()
    }

    companion object {
        private val ANCHOR_LABEL get() = V21ReportPrompt.ANCHOR_NOT_VERIFIED

        fun fromLegacyFindings(
            findings: ForensicFindings,
            caseName: String,
            pageTexts: Map<Int, String> = emptyMap()
        ): V21MatterEvidence {
            val total = pageTexts.keys.maxOrNull()
                ?: findings.extractionCoverage.sumOf { it.coverage.totalPages ?: 0 }.takeIf { it > 0 }
                ?: findings.contradictions.flatMap { listOf(it.claimA.page, it.claimB.page) }.maxOrNull()
                ?: 0
            val firstFile = findings.extractionCoverage.firstOrNull()?.fileName ?: "$caseName.pdf"
            val unread = findings.extractionCoverage.flatMap { dc ->
                dc.coverage.pages.filter { it.status == com.verumomnis.forensic.model.PageReadStatus.UNREAD || it.status == com.verumomnis.forensic.model.PageReadStatus.FAILED }.map { it.page }
            }
            return V21MatterEvidence(
                caseName = caseName,
                sourceName = firstFile,
                sourceSha512 = findings.extractionCoverage.firstOrNull()?.sha512.orEmpty(),
                totalPages = total,
                jurisdictionLabel = findings.jurisdiction,
                pageTexts = pageTexts,
                unreadPageNumbers = unread.distinct().sorted(),
                extractionCoverageSummary = findings.extractionCoverage.joinToString("; ") { "${it.fileName}: ${it.coverage.summary()}" },
                b2SummaryLines = findings.documentForensicsSummary,
                legacyFindings = findings
            )
        }
    }
}

/**
 * Builds the report-writing task prompt under AI and Forensic Engine Standard v2.0 (seal VO-98209308AC65):
 * the section 12 system instruction, Part Two sections 12-20 verbatim as read-only context, the filled
 * matter block (section 19), then the anchored bundle. Replaces the retired v2.1 assembly; the v2.1 text in
 * [V21ReportPrompt] and its asset are kept only as a historical record.
 */
object V21PromptBuilder {
    const val DEFAULT_MAX_EVIDENCE_CHARS = 28_000

    fun buildPrompt(evidence: V21MatterEvidence, maxEvidenceChars: Int = DEFAULT_MAX_EVIDENCE_CHARS): String = buildString {
        appendLine("10-WORD SYSTEM DIRECTIVE (Constitution v8.0 Directive 14): ${ConstitutionalPrompt.coreDirective()}")
        appendLine()
        appendLine("SYSTEM INSTRUCTION (Standard v2.0 section 12): ${StandardV2Prompt.SYSTEM_INSTRUCTION}")
        appendLine()
        append(StandardV2Prompt.reportContext())
        appendLine("- Template bracket examples in section 19 above are format examples only. Use only the filled values in the matter block below and citations present on record pages or in the verified statute list.")
        appendLine()
        appendLine("=== FILLED MATTER BLOCK (Standard v2.0 section 19) ===")
        appendLine(evidence.configBlock())
        appendLine()
        appendLine("=== VERIFIED STATUTE TABLE (engine-verified current provisions for screening; application left to tribunal) ===")
        V527ReportComposer.verifiedStatutes().forEach { s ->
            appendLine("- ${s.jurisdiction} | ${s.provision} | ${s.scope}")
        }
        appendLine()
        appendLine("=== ANCHORED BUNDLE AND SOURCE EXCERPTS (bounded model input; engine read all pages for coverage) ===")
        append(buildEvidencePack(evidence, maxEvidenceChars))
    }

    private fun buildEvidencePack(e: V21MatterEvidence, budgetChars: Int): String {
        val out = StringBuilder()
        val docTitle = e.sourceName
        out.appendLine("SOURCE METADATA:")
        out.appendLine("- File title: $docTitle; file SHA-512 (engine-verified against original bytes): ${e.sourceSha512.ifBlank { "not recorded" }}; PDF pages: ${e.totalPages}")
        out.appendLine("- Outer seal ID: ${e.outerSealId ?: "not stated"}; source seal ID: ${e.sourceSealId ?: "not stated"}")
        out.appendLine("- Creator: ${e.creatorTool ?: "not stated"}; Producer: ${e.producerTool ?: "not stated"}; CreationDate: ${e.creationDateText ?: "not stated"}; ModDate: ${e.modificationDateText ?: "not stated"}")
        if (e.sealRanges.isNotEmpty()) {
            e.sealRanges.take(40).forEach { r ->
                out.appendLine("- Seal footer band pages ${r.pageRange}: ${r.sealIds}; timestamp ${r.sealTimestamp.ifBlank { "not stated" }}")
            }
        }
        out.appendLine("- Coverage: text-layer pages ${e.textLayerPages}; OCR pages ${e.ocrPages}; pixel-screened pages ${e.pagesPixelScreened}; OCR cross-checked pages ${e.pagesOcrCrossChecked}; unread pages ${if (e.unreadPageNumbers.isEmpty()) "none" else e.unreadPageNumbers.take(60).joinToString(", ")}. ${e.extractionCoverageSummary}")

        val anchorPages = sortedSetOf<Int>()
        val manifestFindings = e.constitutional?.manifest?.findings.orEmpty()
        if (manifestFindings.isNotEmpty()) {
            out.appendLine()
            out.appendLine("ENGINE CANDIDATE PAIRS (independent engine extraction with antithesis/review status; never deleted):")
            manifestFindings.take(60).forEach { f ->
                val c = f.candidate
                val pA = c.sideA.page
                anchorPages += pA
                val personA = c.actorA.ifBlank { "Not stated" }
                out.appendLine("PAIR ${c.id} | title: ${c.title} | engine placement: ${f.placement.ifBlank { f.contextTier }} | antithesis verdict: ${f.antithesis.verdict} | review: ${f.review?.verdict ?: "not recorded"}")
                out.appendLine("Quote A on PDF page: $pA (Person: $personA; Seal ID: ${e.effectiveSealOnPage(pA)}): \"${c.sideA.sourceText.cleanWs()}\"")
                if (c.sideB != null) {
                    anchorPages += c.sideB.page
                    out.appendLine("Quote B on PDF page: ${c.sideB.page} (Person: ${c.actorB ?: "Not stated"}; Seal ID: ${e.effectiveSealOnPage(c.sideB.page)}): \"${c.sideB.sourceText.cleanWs()}\"")
                }
                if (c.anchorDate.isNotBlank()) out.appendLine("Date on anchor: ${c.anchorDate}")
            }
        } else {
            val legacyC = e.legacyFindings?.contradictions.orEmpty()
            if (legacyC.isNotEmpty()) {
                out.appendLine()
                out.appendLine("DETERMINISTIC NINE-BRAIN PAIRS (held for engine verification; quote pages stated):")
                legacyC.take(40).forEachIndexed { idx, c ->
                    if (c.claimA.page > 0) anchorPages += c.claimA.page
                    if (c.claimB.page > 0) anchorPages += c.claimB.page
                    out.appendLine("PAIR LEG-${idx + 1} | respondent: ${c.respondent.ifBlank { "Not stated" }}")
                    out.appendLine("Quote A on PDF page: ${c.claimA.page} (Person: ${c.respondent.ifBlank { "Not stated" }}): \"${c.claimA.text.cleanWs()}\"")
                    out.appendLine("Quote B on PDF page: ${c.claimB.page} (Person: ${c.respondent.ifBlank { "Not stated" }}): \"${c.claimB.text.cleanWs()}\"")
                    if (c.applicableLaw.isNotEmpty()) out.appendLine("Law noted by engine: ${c.applicableLaw.joinToString("; ").withoutRetired()}")
                }
            }
        }

        val manifestChrono = e.constitutional?.manifest?.chronology.orEmpty()
        if (manifestChrono.isNotEmpty()) {
            out.appendLine()
            out.appendLine("CHRONOLOGY ANCHORS (date as on page, person, PDF page, verbatim quote):")
            manifestChrono.take(40).forEach { ch ->
                anchorPages += ch.page
                out.appendLine("- ${ch.dateText} | ${ch.actor} | PDF page: ${ch.page} | \"${ch.quote.cleanWs()}\"")
            }
        } else if (e.legacyFindings != null && e.legacyFindings.timeline.isNotEmpty()) {
            out.appendLine()
            out.appendLine("TIMELINE ANCHORS:")
            e.legacyFindings.timeline.take(40).forEach { t ->
                if (t.page > 0) anchorPages += t.page
                out.appendLine("- ${t.dateTime} | PDF page: ${t.page} | ${t.description.cleanWs()}")
            }
        }

        val missing = (e.constitutional?.manifest?.missingDocuments.orEmpty() + e.legacyFindings?.documentForensics.orEmpty().filter { "not found" in it.lowercase() }).distinct()
        out.appendLine()
        out.appendLine("RECORD GAPS AND COVERAGE WARNINGS:")
        e.constitutional?.manifest?.missingDocuments?.take(30)?.forEach { out.appendLine("- Referenced but not supplied: $it") }
        e.constitutional?.manifest?.coverageWarnings?.take(20)?.forEach { out.appendLine("- Coverage note: $it") }
        if (e.unreadPageNumbers.isNotEmpty()) out.appendLine("- Unread or failed PDF pages: ${e.unreadPageNumbers.joinToString(", ")}")
        e.b2SummaryLines.take(14).forEach { out.appendLine("- B2 audit note: $it") }
        e.integrityIndicators.take(40).forEach { out.appendLine("- Integrity screening signal: $it") }
        if (missing.isEmpty() && e.unreadPageNumbers.isEmpty()) out.appendLine("- No missing-document list emitted by extraction; record silence still applies where a specific fact is absent.")

        e.legacyFindings?.let { lf ->
            if (lf.extractedPersons.isNotEmpty()) {
                out.appendLine()
                out.appendLine("PERSONS EXTRACTED BY ENGINE:")
                lf.extractedPersons.take(15).forEach { p -> out.appendLine("- ${p.name} (${p.role.name.lowercase()})}") }
            }
            if (lf.legalMappings.isNotEmpty()) {
                out.appendLine("LEGAL MAPPINGS PROPOSED BY ENGINE (screening only; verify citation before citing):")
                lf.legalMappings.take(20).forEach { out.appendLine("- ${it.withoutRetired()}") }
            }
            val b1to8 = lf.brainVerdicts.filterKeys { k -> Regex("""B[1-8]\b""").containsMatchIn(k) && !k.startsWith("B9") }
            if (b1to8.isNotEmpty()) {
                out.appendLine("ENGINE BRAIN SUMMARY B1-B8:")
                b1to8.entries.take(12).forEach { (k, v) -> out.appendLine("- $k: $v") }
            }
        }

        out.appendLine()
        out.appendLine("VERBATIM PAGE EXCERPTS (exact substrings of extracted PDF page text; whitespace folded in quotes is permitted):")
        val orderedPages = (anchorPages.toList() + e.pageTexts.keys.sorted()).distinct()
        var used = 0
        val hardCap = budgetChars.coerceAtLeast(4_000)
        var includedPages = 0
        var omittedPageCount = 0
        for (p in orderedPages) {
            val raw = e.pageTexts[p] ?: continue
            val remaining = hardCap - used
            if (remaining < 800) {
                omittedPageCount++
                continue
            }
            val cleanRaw = raw.cleanWs()
            val sliceLen = minOf(cleanRaw.length, minOf(2_400, remaining - 90))
            val excerpt = cleanRaw.take(sliceLen)
            val header = "--- PDF page: $p (Seal ID: ${e.effectiveSealOnPage(p)}) ---\n"
            val body = if (excerpt.length < cleanRaw.length) "$excerpt [excerpt window of page $p; full page read by engine]" else excerpt
            if (used + header.length + body.length > hardCap) {
                omittedPageCount++
                continue
            }
            out.appendLine(header)
            out.appendLine(body)
            used += header.length + body.length
            includedPages++
        }
        if (e.pageTexts.isEmpty()) {
            out.appendLine("No separate full-page text map was supplied to the prompt builder; engine candidate quotes and page numbers above come from anchored extraction records.")
        }
        if (omittedPageCount > 0) {
            out.appendLine("[MODEL INPUT BOUND: $includedPages page excerpt(s) included in model prompt within $hardCap-character evidence budget; $omittedPageCount further page excerpt(s) omitted from prompt text only — all pages were still read by extraction and the nine-brain engine and are reported in coverage.]")
        }
        return out.toString()
    }

    internal fun String.cleanWs(): String = replace(Regex("\\s+"), " ").trim()
    internal fun String.withoutRetired(): String =
        replace(Regex("""85\s*[–—-]\s*88"""), "repealed range omitted")
            .replace(Regex("""\b4/2020\b"""), "superseded instrument omitted")
            .replace(Regex("""\b(?:CRITICAL|HIGH|MODERATE)\b"""), "screened")
}
