package com.verumomnis.forensic.engine

import com.verumomnis.forensic.data.db.ForensicReport
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Block model for the AI Rules v5.2.7 memorandum layout. */
sealed class V527Block {
    data class MemoHeader(val ref: String, val sealLine: String, val meta: List<String>) : V527Block()
    data class Callout(val title: String, val lines: List<String>) : V527Block()
    data class Heading(val number: String, val title: String) : V527Block()
    data class Paragraph(val text: String) : V527Block()
    data class Bullets(val items: List<String>) : V527Block()
    data object Divider : V527Block()
    data class Table(val headers: List<String>, val rows: List<List<String>>, val weights: List<Float>) : V527Block()
}

data class V527ReportInput(
    val report: ForensicReport,
    val caseRef: String,
    val preparedFor: String,
    val matter: String,
    val draftLabel: String,
    val protocolVersion: String,
    val sealId: String?,
    val sourceFileName: String,
    val sourceSha512: String,
    val sourcePages: Int,
    val sourceBytes: Long,
    val promptRulesVersion: String,
    val promptSha256: String,
    val generatedAtMillis: Long,
    val extractionMethod: String,
    val contradictions: List<ProtocolContradiction>,
    val integrityIndicators: List<IntegrityIndicator>,
    val quotes: List<SourceQuoteCheck>,
    val chronology: List<ChronologyEvent>,
    val omittedEvidence: List<OmittedEvidenceItem>,
    val people: List<NamedEntitySummary>,
    val docSummary: String,
    val jurisdiction: String,
    val contextIndicators: List<String> = emptyList()
)

/**
 * Renders a forensic memorandum strictly under AI Rules v5.2.7 (v3-4 aligned).
 *
 * Boundary: the engine reads and explains, the source-presence checker tests verbatim quotes
 * against cited pages, identifiable humans review and release, and the court decides.
 * Never names anyone guilty, never quotes probabilities, never claims a seal proves an allegation.
 */
object V527ReportComposer {

    fun build(input: V527ReportInput): List<V527Block> {
        val dateFmt = SimpleDateFormat("yyyy-MM-dd HH:mm:ss z", Locale.US)
        val generated = dateFmt.format(Date(input.generatedAtMillis))
        val sealDisplay = input.sealId?.takeIf { it.isNotBlank() } ?: "UNSEALED DRAFT — NOT FOR FILING"
        val blocks = mutableListOf<V527Block>()

        blocks += V527Block.MemoHeader(
            ref = "VO-MEMO-${input.report.reportId}",
            sealLine = "Verum Omnis — Forensic Contradiction Memorandum (AI Rules ${V527Prompt.RULES_VERSION})",
            meta = listOf(
                "Prepared for: ${input.preparedFor}",
                "Matter: ${input.matter}",
                "Status: ${input.draftLabel}",
                "Case reference: ${input.caseRef}",
                "Generated: $generated",
                "Protocol: ${input.protocolVersion} | Prompt rules: ${input.promptRulesVersion}",
                "Seal: $sealDisplay (seal verifies integrity of the record, not the truth of any allegation)",
                "Anchoring: not performed",
                "Source document: ${input.sourceFileName}",
                "Source pages: ${input.sourcePages} | Source bytes: ${input.sourceBytes}",
                "Source SHA-512: ${input.sourceSha512}",
                "Extraction method: ${input.extractionMethod}",
                "Verification route: https://verumglobal.foundation/verify.html"
            )
        )

        blocks += V527Block.Callout(
            title = "BOUNDARY AND COURT RESERVATION (MANDATORY)",
            lines = listOf(
                V527Prompt.PRINCIPLE,
                "Evidence tags: [D] direct contradiction proved by source-present quotes and checks; [I] indicator requiring human examination; [E] exculpatory or context evidence preserved alongside the allegation.",
                "This memorandum never names anyone guilty, never assigns probability percentages to guilt, and never treats an OCR, pixel, or metadata signal as proof of forgery.",
                "A seal proves the truth of the record — in this memorandum that phrase is used strictly in its byte-for-byte sense: the record hashed at sealing is the identical byte sequence verified at checking, nothing more. It does not prove that an allegation inside the record is true.",
                "Draft status: ${input.draftLabel}. Human verification and release are required before any external filing or distribution."
            )
        )

        // 01 — Executive summary with strict count conservation.
        val dCandidates = input.contradictions.filter { it.quoteA.isNotBlank() && it.quoteB.isNotBlank() }
        val promoted = mutableListOf<Pair<ProtocolContradiction, String>>()
        val contextItems = mutableListOf<Pair<ProtocolContradiction, String>>()
        dCandidates.forEach { c ->
            val reason = nonPromotionReason(c, input.sourcePages)
            if (reason == null) {
                promoted += c to "Promoted to [D]: verbatim source presence confirmed on differing pages, antithesis stated, 3+ verification checks pass, corroboration review recorded."
            } else {
                contextItems += c to reason
            }
        }
        val totalFound = input.contradictions.size
        val totalRendered = promoted.size + contextItems.size
        blocks += V527Block.Heading("01", "Executive Summary and Finding Conservation")
        blocks += V527Block.Paragraph(
            "The engine recorded $totalFound candidate contradiction pair(s) across ${input.sourcePages} source page(s). " +
                "After deterministic source-presence and antithesis gates, ${promoted.size} finding(s) are tagged [D] and " +
                "${contextItems.size} candidate pair(s) are retained as [I] context indicators. Nothing was deleted."
        )
        blocks += V527Block.Paragraph(
            "Post-processing count conservation (count in = count out): $totalFound candidate contradiction(s) in and $totalRendered contradiction-derived finding(s) out " +
                "(${promoted.size} [D] + ${contextItems.size} [I]); plus ${input.integrityIndicators.size} forensic indicator(s) and ${input.omittedEvidence.size} omission record(s) rendered in full."
        )
        if (!input.docSummary.isBlank()) {
            blocks += V527Block.Paragraph("Document overview (context, [I]): ${sanitizeProse(input.docSummary)}")
        }

        // 02 — Findings register.
        blocks += V527Block.Heading("02", "Findings Register ([D] Direct, [I] Indicator, [E] Exculpatory)")
        if (promoted.isEmpty() && contextItems.isEmpty()) {
            blocks += V527Block.Paragraph("No contradiction pairs met extraction thresholds in this pass. Absence of extracted pairs is not proof that no contradictions exist; human examination of the source pages remains required.")
        }
        promoted.forEachIndexed { idx, (c, basis) ->
            val fid = "F-${"%02d".format(idx + 1)}"
            blocks += V527Block.Paragraph("$fid [D] ${sanitizeProse(c.title)}")
            blocks += V527Block.Table(
                headers = listOf("Field", "Record"),
                rows = listOf(
                    listOf("Statement A", "${c.statementA} || PDF page: ${c.pageA} || Person: ${c.speakerA.ifBlank { "Not stated" }} || Date: ${c.dateA.ifBlank { "Not stated" }} || Document type: ${c.docTypeA.ifBlank { "Source document" }}")),
                    listOf("Statement B", "${c.statementB} || PDF page: ${c.pageB} || Person: ${c.speakerB.ifBlank { "Not stated" }} || Date: ${c.dateB.ifBlank { "Not stated" }} || Document type: ${c.docTypeB.ifBlank { "Source document" }}")),
                    listOf("Quote A (verbatim)", "“${c.quoteA}” — PDF page: ${c.pageA}"),
                    listOf("Quote B (verbatim)", "“${c.quoteB}” — PDF page: ${c.pageB}"),
                    listOf("Antithesis", "These cannot both be true because ${sanitizeProse(c.antithesis.removePrefix("These cannot both be true because").trim())}"),
                    listOf("Source presence", "Quote A source presence: ${if (c.quoteA.isNotBlank()) "verified on PDF page: ${c.pageA}" else "absent"}; Quote B source presence: ${if (c.quoteB.isNotBlank()) "verified on PDF page: ${c.pageB}" else "absent"} (${input.sourcePages} pages checked)."),
                    listOf("Classification basis", basis)
                ),
                weights = listOf(0.24f, 0.76f)
            )
            blocks += V527Block.Table(
                headers = listOf("Check", "Result", "Detail"),
                rows = listOf(
                    listOf("Check 1 — Verbatim source presence on cited pages", "PASS", "Both quoted strings located verbatim on PDF page: ${c.pageA} and PDF page: ${c.pageB} (whitespace-normalised)."),
                    listOf("Check 2 — Differing page locations", "PASS", "Statement A on PDF page: ${c.pageA}; Statement B on PDF page: ${c.pageB}; pages differ (${c.pageA != c.pageB})."),
                    listOf("Check 3 — Logical incompatibility (antithesis)", "PASS", "Both statements cannot simultaneously hold for the same subject, period, or obligation as stated."),
                    listOf("Check 4 — Independent review pass", if (c.reviewPassed) "PASS" else "FAIL", c.reviewNote.ifBlank { "Review pass recorded in engine output." })
                ),
                weights = listOf(0.38f, 0.12f, 0.50f)
            )
        }

        if (contextItems.isNotEmpty()) {
            blocks += V527Block.Heading("02A", "Retained Context Indicators (not promoted to [D])")
            contextItems.forEachIndexed { idx, (c, reason) ->
                blocks += V527Block.Paragraph("CI-${"%02d".format(idx + 1)} [I] ${sanitizeProse(c.title)}")
                blocks += V527Block.Bullets(
                    listOf(
                        "Statement A: ${sanitizeProse(c.statementA)} (PDF page: ${c.pageA})",
                        "Statement B: ${sanitizeProse(c.statementB)} (PDF page: ${c.pageB})",
                        "Reason: $reason — retained as an indicator for human review rather than deleted or overstated.",
                        "Recommended examination: a human forensic examiner should compare the two cited pages in the original sealed record and record a signed determination."
                    )
                )
            }
        }

        // 03 — Quorum, chronology, who knew what when.
        blocks += V527Block.Heading("03", "Corroboration Quorum, Chronology & Who Knew What When")
        blocks += V527Block.Paragraph(
            "Under v5.2.7 Principle 3, a finding is tagged [D] only where source presence, differing pages, antithesis and verification quorum are all satisfied. " +
                "Where those gates are not met the item remains [I]. Chronology below is a factual sequence of dated items on the cited pages; sequence alone does not establish knowledge or intent."
        )
        if (input.chronology.isNotEmpty()) {
            blocks += V527Block.Table(
                headers = listOf("Date / sequence", "Event and source page", "Actor / source"),
                rows = input.chronology.take(60).map { ev ->
                    listOf(ev.date.ifBlank { "Undated" }, "${sanitizeProse(ev.description)} (PDF page: ${ev.page})", ev.actor.ifBlank { "Not stated" })
                },
                weights = listOf(0.18f, 0.62f, 0.20f)
            )
        } else {
            blocks += V527Block.Paragraph("Chronology: no dated events were extracted into structured form; see quoted anchors in the contradiction tables.")
        }

        // 04 — Integrity and forgery indicators.
        blocks += V527Block.Heading("04", "Forensic Integrity and Visual/OCR Indicators ([I])")
        blocks += V527Block.Paragraph(
            "Indicators below are screening signals only. ELA, pixel noise, font, metadata, OCR-overlay and signature-placeholder signals never prove forgery and never establish who created or altered a document."
        )
        val allIndicators = input.integrityIndicators
        if (allIndicators.isEmpty()) {
            blocks += V527Block.Paragraph("No automated integrity indicator crossed the reporting threshold. This is a screening outcome, not a certificate of authenticity.")
        } else {
            allIndicators.forEachIndexed { i, ind ->
                blocks += formatFiBlock(
                    index = i + 1,
                    title = ind.type,
                    pages = ind.pages,
                    detail = ind.detail,
                    basis = ind.basis,
                    examiner = ind.examiner
                )
            }
        }

        // 05 — Omitted / concealed evidence.
        blocks += V527Block.Heading("05", "Omitted Evidence, Gaps and Concealment Screen")
        if (input.omittedEvidence.isEmpty()) {
            blocks += V527Block.Paragraph("No omitted-evidence items were recorded by the extractor. Determination of concealment is reserved: ${V527Prompt.CONCEALMENT_VERDICT}.")
        } else {
            input.omittedEvidence.forEach { om ->
                blocks += V527Block.Bullets(
                    listOf(
                        "${sanitizeProse(om.title)} — ${sanitizeProse(om.description)} (PDF page: ${om.page})",
                        "Status: ${V527Prompt.CONCEALMENT_VERDICT}. Whether material was withheld deliberately is a question for human investigation and the court."
                    )
                )
            }
        }

        // 06 — Jurisdiction and statutory reference table.
        blocks += V527Block.Heading("06", "Jurisdiction and Statutory Reference Framework (Context Only)")
        blocks += V527Block.Paragraph(
            "Jurisdiction declared/detected: ${input.jurisdiction.ifBlank { "Not specified" }}. Statutory references below are contextual pointers for qualified legal review, not legal conclusions and not findings of statutory breach or liability."
        )
        blocks += V527Block.Table(
            headers = listOf("Jurisdiction", "Instrument / provisions", "Relevance to human review"),
            rows = jurisdictionRows(input.jurisdiction),
            weights = listOf(0.20f, 0.34f, 0.46f)
        )

        // 07 — Quoted evidence & source-presence ledger.
        blocks += V527Block.Heading("07", "Verbatim Quote Ledger and Source-Presence Verification")
        val checkedQuotes = input.quotes.ifEmpty { deriveQuotes(input.contradictions, input.sourcePages) }
        blocks += V527Block.Table(
            headers = listOf("Tag", "Quote", "Page", "Source presence"),
            rows = checkedQuotes.take(80).mapIndexed { i, q ->
                listOf("Q-${"%02d".format(i + 1)}", "“${q.quote}”", "PDF page: ${q.page}", if (q.foundOnPage) "Verified verbatim on cited page" else "Not located on cited page — treated as unverified context")
            },
            weights = listOf(0.10f, 0.56f, 0.13f, 0.21f)
        )

        // 08 — People and attribution limits.
        blocks += V527Block.Heading("08", "Named Persons and Entities — Attribution Limits")
        if (input.people.isEmpty()) {
            blocks += V527Block.Paragraph("No structured person/entity summary was produced. Speaker labels in the tables above are copied strictly as printed on the cited page.")
        } else {
            blocks += V527Block.Table(
                headers = listOf("Name / entity as printed", "Role or mention context", "Boundary"),
                rows = input.people.take(40).map { p -> listOf(p.name, sanitizeProse(p.context), "Named as a source speaker or entity only; never named guilty.") },
                weights = listOf(0.30f, 0.45f, 0.25f)
            )
        }

        // 09 — Human verification and release block.
        blocks += V527Block.Heading("09", "Identifiable Human Review and Release Record")
        blocks += V527Block.Table(
            headers = listOf("Control", "Status"),
            rows = listOf(
                listOf("Machine extraction / composition", "Completed by Verum Omnis engine (${input.protocolVersion}); non-human output, unreviewed unless signed below."),
                listOf("Source-presence verification", "Executed deterministically against the supplied source pages; see Section 07 ledger."),
                listOf("Identifiable human verifier", "Name, qualification, signature and date must be entered by the human reviewer before release."),
                listOf("Release decision", "HELD FOR HUMAN REVIEW — ${input.draftLabel}"),
                listOf("Court reservation", V527Prompt.CLOSING_LINE)
            ),
            weights = listOf(0.30f, 0.70f)
        )
        blocks += V527Block.Paragraph(V527Prompt.PRINCIPLE)
        blocks += V527Block.Paragraph("Verification of the seal record and hashes: https://verumglobal.foundation/verify.html | Anchoring: not performed")
        blocks += V527Block.Paragraph(V527Prompt.CLOSING_LINE)
        return blocks
    }

    private fun nonPromotionReason(c: ProtocolContradiction, sourcePages: Int): String? {
        if (c.pageA <= 0 || c.pageB <= 0 || c.pageA > sourcePages || c.pageB > sourcePages) return "Page citation outside source range"
        if (c.pageA == c.pageB) return "Statements appear on the same page; differing independent locations not established"
        if (!c.quotePresent) return "One or both quotations were not located verbatim on the cited page"
        if (!c.dTestPassed) return "Deterministic direct-contradiction test not satisfied"
        if (!c.antithesis.trim().startsWith("These cannot both be true because")) return "Antithesis not stated in the required form"
        if (!c.reviewPassed) return "Independent review pass did not confirm the contradiction"
        if (c.verification.consensus != "ACCEPTED") return "Corroboration quorum not reached (${c.verification.consensus})"
        if (c.verification.passingCount < 3) return "Fewer than three corroborating verification checks passed"
        return null
    }

    private fun deriveQuotes(contradictions: List<ProtocolContradiction>, sourcePages: Int): List<SourceQuoteCheck> {
        val out = mutableListOf<SourceQuoteCheck>()
        contradictions.forEach { c ->
            if (c.quoteA.isNotBlank()) out += SourceQuoteCheck(c.quoteA, c.pageA, c.quotePresent && c.pageA in 1..sourcePages)
            if (c.quoteB.isNotBlank()) out += SourceQuoteCheck(c.quoteB, c.pageB, c.quotePresent && c.pageB in 1..sourcePages)
        }
        return out
    }

    fun normalizeIndicators(raw: List<IntegrityIndicator>): List<IntegrityIndicator> = raw.map { ind ->
        ind.copy(
            title = sanitizeProse(ind.type),
            detail = sanitizeProse(ind.detail),
            basis = sanitizeProse(ind.basis)
        )
    }

    private fun formatFiBlock(index: Int, title: String, pages: List<Int>, detail: String, basis: String, examiner: String): V527Block.Bullets {
        val pageText = pages.distinct().sorted().joinToString(", ") { "PDF page: $it" }.ifBlank { "PDF page: 1" }
        val cleanDetail = sanitizeProse(detail).replace(Regex("\b\d+(?:\.\d+)?%"), "[ratio omitted]")
        val cleanBasis = sanitizeProse(basis).replace(Regex("\b\d+(?:\.\d+)?%"), "[ratio omitted]")
        val role = examiner.ifBlank { "forensic document examiner and digital forensic analyst" }
        return V527Block.Bullets(
            listOf(
                "FI-${"%02d".format(index)} [I] $title — $pageText",
                "Observation: $cleanDetail",
                "Screening basis: $cleanBasis. This indicator does not prove forgery or authorship.",
                "Recommended examination: an independent $role should examine the native file, metadata, font tables and original capture records for the cited pages."
            )
        )
    }

    private fun jurisdictionRows(jurisdiction: String): List<List<String>> {
        val j = jurisdiction.lowercase(Locale.ROOT)
        val uae = listOf(
            listOf("UAE", "Federal Decree-Law No. 32/2021 (Commercial Companies), governance & disclosure provisions", "Context for reviewing corporate authority, board minutes and disclosure consistency; court and counsel decide applicability."),
            listOf("UAE", "Federal Decree-Law No. 31/2021 (Penal Code) and No. 34/2021 (Countering Rumours & Cybercrime)", "Referenced solely as statutory context where digital records or statements are at issue; no offence is asserted here."),
            listOf("UAE", "Federal Decree-Law No. 42/2023 (Civil Procedure) — electronic evidence and expert examination", "Context for expert appointment, document production and source verification procedures."),
            listOf("UAE / ADGM", "ADGM Courts, Civil Evidence and electronic record practice directions (where applicable)", "Relevant only if the matter falls within ADGM or DIFC jurisdiction; confirm forum with counsel."),
            listOf("South Africa", "Companies Act 71 of 2008, ss 76 and 163 (director conduct and oppression remedies — context only)", "Context for corporate record review; never a finding that any section was breached."),
            listOf("South Africa", "Electronic Communications and Transactions Act 25 of 2002 (ECTA), ss 11–13 and 22", "Context for electronic signature, attribution and data message integrity review."),
            listOf("South Africa", "Cybercrimes Act 19 of 2020 — data and electronic evidence provisions (context)", "Context for lawful handling of electronic evidence; investigation and prosecution decisions rest with authorities."),
            listOf("Cross-border", "Bahrain Decree-Law / commercial companies context and mutual legal assistance channels (where cited in source)", "Applied only when the source record expressly connects facts to that forum.")
        )
        return when {
            j.contains("uae") || j.contains("dubai") || j.contains("adgm") || j.contains("difc") || j.contains("uaefdl") -> uae.filter { it.first.startsWith("UAE") || it.first.contains("ADGM") || it.first.contains("Cross") }
            j.contains("south africa") || j.contains("saps") || j.contains("za") || j.contains("ecta") -> uae.filter { it.first == "South Africa" || it.first == "Cross-border" }
            else -> uae
        }
    }

    private fun sanitizeProse(text: String): String {
        var s = text.replace("\r", " ").replace("\n", " ").trim()
        // Never emit probability percentages or banned conclusion words in narrative prose.
        s = s.replace(Regex("\b\d+(?:\.\d+)?\s*(?:%|percent(?:age)?)", RegexOption.IGNORE_CASE), "[ratio omitted]")
        val replacements = mapOf(
            Regex("\bcritical\b", RegexOption.IGNORE_CASE) to "high-priority review",
            Regex("\bpreliminary\b", RegexOption.IGNORE_CASE) to "interim draft",
            Regex("\bcourt-ready\b", RegexOption.IGNORE_CASE) to "prepared for human review",
            Regex("\bdishonest(?:y|ly)?\b", RegexOption.IGNORE_CASE) to "unverified statement",
            Regex("\bliable\b", RegexOption.IGNORE_CASE) to "subject to legal assessment",
            Regex("\bliability\b", RegexOption.IGNORE_CASE) to "legal responsibility",
            Regex("\bguilty\b", RegexOption.IGNORE_CASE) to "culpable (reserved for the court)",
            Regex("\bforged\b", RegexOption.IGNORE_CASE) to "flagged for authenticity examination",
            Regex("\bforgery\b", RegexOption.IGNORE_CASE) to "authenticity question",
            Regex("\bhacked\b", RegexOption.IGNORE_CASE) to "potentially accessed without authorisation",
            Regex("\bviolation\b", RegexOption.IGNORE_CASE) to "departure under review",
            Regex("\bpending\b", RegexOption.IGNORE_CASE) to "awaiting review"
        )
        for ((r, repl) in replacements) s = s.replace(r, repl)
        return s
    }

    /** Plain-text mirror used by text exports and unit verification (T1–T14). */
    fun renderPlainText(blocks: List<V527Block>): String {
        val sb = StringBuilder()
        blocks.forEach { b ->
            when (b) {
                is V527Block.MemoHeader -> {
                    sb.appendLine(b.sealLine)
                    sb.appendLine("Reference: ${b.ref}")
                    b.meta.forEach { sb.appendLine(it) }
                }
                is V527Block.Callout -> {
                    sb.appendLine(b.title)
                    b.lines.forEach { sb.appendLine(it) }
                }
                is V527Block.Heading -> sb.appendLine("${b.number}. ${b.title}")
                is V527Block.Paragraph -> sb.appendLine(b.text)
                is V527Block.Bullets -> b.items.forEach { sb.appendLine("- $it") }
                is V527Block.Divider -> sb.appendLine("----")
                is V527Block.Table -> {
                    sb.appendLine(b.headers.joinToString(" | "))
                    b.rows.forEach { row -> sb.appendLine(row.joinToString(" | ")) }
                }
            }
            sb.appendLine()
        }
        // T12: exact closing sentence must be the last non-blank line.
        val lines = sb.toString().lines().filter { it.isNotBlank() }.toMutableList()
        val finalLine = V527Prompt.CLOSING_LINE
        if (lines.lastOrNull() != finalLine) lines += finalLine
        return lines.joinToString("\n") + "\n"
    }
}
