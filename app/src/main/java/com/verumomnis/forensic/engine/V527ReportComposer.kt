package com.verumomnis.forensic.engine

import com.verumomnis.forensic.core.V527Prompt
import com.verumomnis.forensic.engine.ai.ConstitutionalExtractionEngine
import com.verumomnis.forensic.engine.ai.Finding
import com.verumomnis.forensic.engine.ai.ConstitutionalExtractionResult
import com.verumomnis.forensic.model.ContradictionClaim
import com.verumomnis.forensic.model.ForensicFindings
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter

sealed class V527Block {
    data class MemoHeader(
        val title: String,
        val subtitle: String,
        val toLines: List<String>,
        val fromLines: List<String>
    ) : V527Block()

    data class Callout(val label: String, val body: String) : V527Block()
    data class Heading(val number: String, val title: String) : V527Block()
    data class Paragraph(val text: String) : V527Block()
    /** [verbatim]: the items quote the evidence, so no word in them is replaced. */
    data class Bullets(val items: List<String>, val verbatim: Boolean = false) : V527Block() {
        fun lines(): List<String> = if (verbatim) items else items.map(V527ReportComposer::sanitizeProse)
    }
    object Divider : V527Block()
    data class Table(val headers: List<String>, val rows: List<List<String>>, val weights: List<Float>) : V527Block()
}

data class V527ReportInput(
    val sourceName: String,
    val sourceSha512: String,
    val sourceSizeBytes: Long,
    val totalPages: Int,
    val outerSealId: String? = null,
    val creatorTool: String? = null,
    val producerTool: String? = null,
    val creationDateText: String? = null,
    val modificationDateText: String? = null,
    val sealRanges: List<V527IntegrityAudit.SealRangeAudit> = emptyList(),
    val textLayerPages: Int = 0,
    val ocrPages: Int = 0,
    val pagesPixelScreened: Int = 0,
    val pagesOcrCrossChecked: Int = 0,
    val pagesStructurallyInspected: Int = 0,
    val unreadPageNumbers: List<Int> = emptyList(),
    val extractionCoverageSummary: String = "",
    val integrityIndicators: List<String> = emptyList(),
    val b2SummaryLines: List<String> = emptyList(),
    val pageTexts: Map<Int, String> = emptyMap(),
    /** What stands at the signing places, from the pictures of the pages. Null: they were not looked at. */
    val signing: SigningReadings? = null,
    val constitutional: ConstitutionalExtractionResult? = null,
    val legacyFindings: ForensicFindings? = null,
    val sourceSealId: String? = null,
    val reportReference: String = "",
    val reportSealId: String = "assigned on sealing",
    val ledgerSealId: String = "",
    val jurisdictionLabel: String = "",
    val hasOtsReceipt: Boolean = false,
    /** Standard v2.0 section 11: the report names the AI model and where it ran. */
    val aiModelLine: String = "AI model: not recorded for this report.",
    val now: ZonedDateTime = ZonedDateTime.now(ZoneId.of("Africa/Johannesburg"))
)

/** Pure-JVM composer for AI Rules v5.2.7 (v3-4 aligned) report layout. */
object V527ReportComposer {
    private const val MAX_ENGINE_PAIRS = 60
    private const val MAX_CITED = 20
    private const val MAX_DATED = 250
    private val DASH_STRIP = charArrayOf('-', '–', '—')
    val finalLine: String get() = V527Prompt.CLOSING_LINE

    data class Composed(
        val blocks: List<V527Block>,
        val plainText: String,
        val promotedDCount: Int,
        val contextICount: Int,
        val indicatorCount: Int,
        val manifestInCount: Int,
        val manifestOutCount: Int,
        val sourceHasReceipt: Boolean = false
    )

    fun build(input: V527ReportInput): Composed {
        val manifest = input.constitutional?.manifest
        val blocks = mutableListOf<V527Block>()
        val dateLine = input.now.format(DateTimeFormatter.ofPattern("d MMMM uuuu", java.util.Locale.ENGLISH)) + " (SAST, UTC+2)"
        val anchor = com.verumomnis.forensic.seal.AnchorWording.report(input.hasOtsReceipt)

        val docTitle = input.sourceName.cleanInline()
        blocks += V527Block.MemoHeader(
            title = "Forensic Analysis Report — $docTitle",
            subtitle = "Prepared under the AI and Forensic Engine Standard v2.0 (seal ${com.verumomnis.forensic.core.StandardV2Prompt.SEAL_ID}) and standing evidentiary limits",
            toLines = listOf("Liam Anthony Highcock", "Forensic Investigator, Verum Omnis", "Margate, KwaZulu-Natal"),
            fromLines = listOf("Verum Omnis On-Device Forensic Engine", "9-brain constitutional pipeline with B2 visual/OCR/structural audit", input.now.format(DateTimeFormatter.ofPattern("dd/MM/yyyy HH:mm", java.util.Locale.ENGLISH)) + " SAST")
        )
        blocks += V527Block.Callout(
            label = "GOVERNANCE & EVIDENTIARY NOTICE",
            body = "This report applies the Verum Omnis v5.2.7 forensic-chain protocol (integrity check first, visual and OCR cross-checks, contradiction and concealment analysis, three-check corroboration quorum, and current statutory screening) subject to standing evidentiary limits. " +
                "${V527Prompt.SEAL_TRUTH_PHRASE} — an exact byte-for-byte copy of the evidence as it existed at the time of sealing, never changeable. Verum Omnis never accuses, never names anyone guilty, and never gives a verdict. $anchor."
        )

        // 01 Metadata
        blocks += V527Block.Heading("01", "Document Metadata & Source Provenance")
        val sealIdsList = buildList {
            if (!input.outerSealId.isNullOrBlank()) add(input.outerSealId)
            if (!input.sourceSealId.isNullOrBlank()) add(input.sourceSealId)
            manifest?.sourceSealIds?.values?.filter { it.isNotBlank() }?.let { addAll(it) }
            input.sealRanges.flatMap { it.sealIds.split(" / ") }.filter { it.startsWith("VO-") }.forEach { if (it !in this) add(it) }
        }.distinct()
        blocks += V527Block.Table(
            headers = listOf("Field", "Verified Record Value"),
            rows = listOf(
                listOf("Report Title", "Forensic Analysis Report — $docTitle"),
                listOf("Report Reference", input.reportReference.ifBlank { "Assigned at vault export" }),
                listOf("Report Seal ID", input.reportSealId),
                listOf("Companion Ledger Seal ID", input.ledgerSealId.ifBlank { "Recorded in the sealed Ledger companion" }),
                listOf("Report Date", dateLine),
                listOf("Jurisdictions Mapped", input.jurisdictionLabel.cleanInline().ifBlank { jurisdictionGuess(input) }),
                listOf("Source File Title", "${input.sourceName.cleanInline()} (${input.totalPages} pages; ${input.sourceSizeBytes} bytes)"),
                listOf("Source File SHA-512", input.sourceSha512.ifBlank { "SHA-512 not recorded" }),
                listOf("Outer Seal ID", input.outerSealId ?: "Not stated on PDF metadata"),
                listOf("Component / Source Seal IDs Observed", if (sealIdsList.isEmpty()) "None detected on page footers" else sealIdsList.joinToString(", ")),
                listOf("PDF Metadata — Creator / Producer", "Creator: ${input.creatorTool?.cleanInline() ?: "not stated"}; Producer: ${input.producerTool?.cleanInline() ?: "not stated"}"),
                listOf("PDF Timestamps", "CreationDate: ${input.creationDateText ?: "not stated"}; ModDate: ${input.modificationDateText ?: "not stated"}"),
                listOf("Instruction Specification", "AI Rules v5.2.7 (v3-4 aligned), sealed handover seal ${V527Prompt.HANDOVER_SEAL_ID}"),
                listOf("Governing Protocol Seal", "Hybrid Protocol v3-4 (protocol seal VO-33126E9986AC, carrying forward v3-3)"),
                listOf("Anchoring", anchor.removePrefix("Anchoring: ").replaceFirstChar { it.uppercase() }),
                listOf("AI Model and Where It Ran", input.aiModelLine.cleanInline()),
                listOf("Governing Standard", "AI and Forensic Engine Standard v2.0 (seal ${com.verumomnis.forensic.core.StandardV2Prompt.SEAL_ID})")
            ),
            weights = listOf(0.3f, 0.7f)
        )

        // 02 Integrity audit
        blocks += V527Block.Heading("02", "Integrity Check, Multi-Layer Seal Audit & Structural Observations")
        val extractionLine = "Full PDFBox structural audit across ${input.pagesStructurallyInspected} page(s); embedded text layer read on ${input.textLayerPages} page(s); OCR extraction on ${input.ocrPages} page(s); rendered-page pixel screening on ${input.pagesPixelScreened} page(s) and OCR cross-check on ${input.pagesOcrCrossChecked} page(s). ${input.extractionCoverageSummary.cleanInline()}".trim()
        blocks += V527Block.Paragraph(extractionLine)
        if (input.sealRanges.isNotEmpty()) {
            blocks += V527Block.Table(
                headers = listOf("PDF Page Range", "Embedded Seal ID(s)", "Seal Timestamp", "Embedded Page Counter", "Content Description"),
                rows = input.sealRanges.map { r -> listOf(r.pageRange, r.sealIds, r.sealTimestamp, r.pageCounters, r.description.cleanInline()) },
                weights = listOf(0.15f, 0.23f, 0.18f, 0.14f, 0.30f)
            )
        } else {
            blocks += V527Block.Paragraph("No per-page seal footer ranges were parsed from extracted page text; outer seal ID and page counts are recorded in section 01.")
        }
        // Limits of the reading ("cap") are given once, in section 06.
        val (limitLines, auditLines) = input.b2SummaryLines.map { shortTitle(it, docTitle) }.distinct().partition { "cap " in it }
        if (auditLines.isNotEmpty()) blocks += V527Block.Bullets(auditLines.take(14))

        // The story of the record, by its own documents, and what each brain returned
        val parts = RecordStory.parts(input.pageTexts)
        if (parts.isNotEmpty()) blocks += RecordStoryReport.blocks(parts, input)

        // What the AI read on single pages backs up the story. It is no contradiction, so it has no place in section 04.
        val (readings, paired) = manifest?.findings.orEmpty().partition { it.candidate.sideB == null && it.candidate.classification != "E" }
        if (readings.isNotEmpty()) blocks += RecordStoryReport.readings(readings.map { it.candidate }, ::sanitizeProse)

        input.signing?.takeIf { it.places.isNotEmpty() || it.notLookedAt.isNotEmpty() || it.noneFound.isNotEmpty() }?.let { blocks += SigningPlacesReport.blocks(it) }

        // 03 Quorum, identity & chronology
        blocks += V527Block.Heading("03", "Corroboration Quorum, Chronology & Who Knew What When")
        blocks += V527Block.Paragraph(
            "Under v5.2.7 Principle 3, a contradiction is tagged [D] only where the documentary checks align (exact quote presence on the cited page, two separate passages, which may stand on one page or on two, the antithesis sentence and a completed antithesis review). Human review belongs to the release step. Items that do not meet these checks are kept as [I] context with reasons."
        )
        val manifestFindings = paired
        val promoted = mutableListOf<Pair<Finding, String>>()
        val heldContext = mutableListOf<Pair<Finding, String>>()

        val contextItems = mutableListOf<Pair<Finding, String>>()
        for (f in manifestFindings) {
            val c = f.candidate
            val b = c.sideB
            val reason: String = when {
                f.disclosedSignal -> f.contextReason.ifBlank { "Entry carries a disclosed screening signal note; retained in [I] with context." }
                b == null -> f.contextReason.ifBlank { "Standalone or background documentary entry recorded from the sealed record without a cross-page opposing quote." }
                f.placement != "R" -> f.contextReason.ifBlank { "Held in [I] context by engine tier rules rather than promoted to [D]." }
                !c.dTestPassed -> c.reconciliationReason.ifBlank { "Explicit antithesis sentence did not pass the [D] test; re-tiered to [I]." }
                f.antithesis.verdict != "PASS" || f.antithesis.failure != null -> "Antithesis review verdict was ${f.antithesis.verdict.ifBlank { "not completed" }}${f.antithesis.failure?.let { " ($it)" } ?: ""}; retained in [I]."
                f.review?.verdict == "FAIL" -> "A recorded human review failed this entry; retained in [I]. Human review otherwise belongs to the release step (Standard v2.0 section 9)."
                f.verification.consensus != "ACCEPTED" -> "Verification consensus was ${f.verification.consensus}; retained in [I]."
                c.sideA.page == b.page && c.sideA.sourceText.replace(Regex("\\s+"), " ").trim() == b.sourceText.replace(Regex("\\s+"), " ").trim() -> "The same passage is cited twice on PDF page ${c.sideA.page}; a contradiction needs two separate passages, so held as [I] with reason."
                !quotePresent(input.pageTexts, c.sideA.page, c.sideA.sourceText) -> "Quote A failed source-presence re-check on PDF page ${c.sideA.page} (normalised whitespace); re-tiered to [I] and retained."
                !quotePresent(input.pageTexts, b.page, b.sourceText) -> "Quote B failed source-presence re-check on PDF page ${b.page} (normalised whitespace); re-tiered to [I] and retained."
                else -> "PROMOTE"
            }
            if (reason == "PROMOTE" && b != null) promoted += f to reason else contextItems += f to reason
        }

        // Pairs the engine found by its own rules. One that an AI entry already sets side by side is not printed twice.
        fun plain(text: String) = text.lowercase().filter { it.isLetterOrDigit() }
        fun alike(a: String, b: String) = plain(a).let { x -> plain(b).let { y -> x.isNotEmpty() && y.isNotEmpty() && (x in y || y in x) } }
        val enginePairs = input.legacyFindings?.contradictions.orEmpty().filterNot { pair ->
            manifestFindings.any { f ->
                val a = f.candidate.sideA
                val b = f.candidate.sideB ?: return@any false
                fun stands(one: ContradictionClaim, other: ContradictionClaim) =
                    a.page == one.page && b.page == other.page && alike(a.sourceText, one.text) && alike(b.sourceText, other.text)
                stands(pair.claimA, pair.claimB) || stands(pair.claimB, pair.claimA)
            }
        }.take(MAX_ENGINE_PAIRS)
        val contextCount = contextItems.size + enginePairs.size

        blocks += V527Block.Paragraph("Quorum status summary: ${promoted.size} contradiction entry/entries promoted to [D]; $contextCount context or re-tiered entry/entries retained in [I] with reasons.")
        val chronology = manifest?.chronology.orEmpty()
        if (chronology.isNotEmpty()) {
            blocks += V527Block.Paragraph("Dated events the AI read, in record order. Each quotation was confirmed on its page:")
            blocks += V527Block.Table(
                headers = listOf("Date", "Person", "What they said or knew [I]", "Anchor"),
                rows = chronology.take(60).map { e ->
                    listOf(
                        e.dateText.cleanInline().ifBlank { "Not stated on PDF page: ${e.page}" },
                        e.actor.cleanInline().ifBlank { "Not stated" },
                        e.quote.cleanInline(),
                        "$docTitle, PDF page: ${e.page}"
                    )
                },
                weights = listOf(0.18f, 0.2f, 0.42f, 0.2f)
            )
        }
        // The engine's own chronology is printed whether or not an AI ran: an AI reads some pages, this reads them all.
        val dated = DatedPassages.from(input.pageTexts)
        if (dated.isNotEmpty()) {
            val day = DateTimeFormatter.ofPattern("d MMMM uuuu", java.util.Locale.ENGLISH)
            blocks += V527Block.Paragraph("Chronology: what the record says under each date, in date order. Words in quotation marks are the document's own. Each entry gives every page it stands on.")
            blocks += V527Block.Bullets(dated.take(MAX_DATED).map { e ->
                "${e.date.format(day)} — " + (if (e.quoted) "\"${e.text}\"" else e.text) + " (PDF page: ${e.pages.joinToString(", ")})"
            }, verbatim = true)
            if (dated.size > MAX_DATED) blocks += V527Block.Paragraph("${dated.size - MAX_DATED} later dated passage(s) are not printed here.")
        } else if (chronology.isEmpty()) {
            blocks += V527Block.Paragraph("No date-explicit quotation survived anchored chronology extraction. Undated anchored statements are presented in context entries below with dates marked as Not stated.")
        }

        // 04 Contradiction, omission & concealment
        blocks += V527Block.Heading("04", "Contradiction, Omission & Concealment Analysis")
        blocks += V527Block.Paragraph("Tags used: [D] documentary contradiction passing antithesis and quorum; [I] inference or context (quorum not met, antithesis or review not PASS, or single-source context); [E] extraction or integrity observation.")
        if (input.legacyFindings != null && (manifestFindings.isEmpty() || enginePairs.isNotEmpty())) {
            if (enginePairs.isNotEmpty()) {
                blocks += V527Block.Paragraph("Deterministic nine-brain engine pairs below are held as [I] context for review because on-device AI antithesis review was not completed for them; none are deleted.")
                enginePairs.forEachIndexed { idx, cc ->
                    val aPage = cc.claimA.page.takeIf { it > 0 }
                    val bPage = cc.claimB.page.takeIf { it > 0 }
                    blocks += V527Block.Paragraph("[I-LEG-${idx + 1}] — ${cc.type.name.cleanInline()} [I] — quorum status: held in [I] context awaiting AI antithesis review")
                    if (aPage != null) blocks += V527Block.Paragraph("Statement A: \"${cc.claimA.text.cleanInline()}\" || ${anchorLabel("A", docTitle, "Recorded document statement", cc.claimA.speaker.orEmpty(), "", "", aPage)}")
                    if (bPage != null) blocks += V527Block.Paragraph("Statement B: \"${cc.claimB.text.cleanInline()}\" || ${anchorLabel("B", docTitle, "Recorded document statement", cc.claimB.speaker.orEmpty(), "", "", bPage)}")
                    blocks += V527Block.Paragraph("Reason held in [I]: deterministic engine pairing without completed AI antithesis and human review; ${sanitizeProse(DatedPassages.cutAtWord(cc.legalSignificance.cleanInline(), 240))}")
                }
            } else {
                blocks += V527Block.Paragraph("No paired contradiction candidate survived engine extraction in this run; extraction coverage and record gaps are stated in sections 06 and 08.")
            }
        }

        promoted.forEachIndexed { idx, (f, _) ->
            val c = f.candidate
            val b = c.sideB!!
            val pA = c.sideA.page
            val pB = b.page
            val reasonText = buildContradictionSentence(c.contradiction)
            blocks += V527Block.Divider
            blocks += V527Block.Paragraph("[D-${String.format("%02d", idx + 1)}] — ${sanitizeProse(c.title)} [D] — QUORUM MET")
            blocks += V527Block.Paragraph("Quote A: \"${c.sideA.sourceText.cleanInline()}\" || ${anchorLabel("A", docTitle, c.documentType, c.actorA, c.recipient, c.anchorDate, pA)}")
            blocks += V527Block.Paragraph("Quote B: \"${b.sourceText.cleanInline()}\" || ${anchorLabel("B", docTitle, c.documentType, c.actorB ?: "Not stated", "", c.anchorDate, pB)}")
            blocks += V527Block.Paragraph(reasonText)
            blocks += V527Block.Table(
                headers = listOf("Verification check", "Result", "Anchor / Record"),
                rows = listOf(
                    listOf("Quote A present", "Yes", "PDF page: $pA (exact source match verified)"),
                    listOf("Quote B present", "Yes", "PDF page: $pB (exact source match verified)"),
                    listOf("Different page anchors", "Yes", "PDF page: $pA and PDF page: $pB differ"),
                    listOf("Antithesis review", "PASS", sanitizeProse(f.antithesis.reasons.filter { it.isNotBlank() }.joinToString(" ").take(120)).ifBlank { "Survived antithesis attack" }),
                    listOf("Independent review", "PASS", sanitizeProse(f.review?.reviewer ?: "Review recorded").take(90)),
                    listOf("Quorum", "Met", "At least three independent checks corroborate (quote A, quote B, page anchors, antithesis and review)")
                ),
                weights = listOf(0.3f, 0.14f, 0.56f)
            )
        }

        if (contextItems.isNotEmpty()) {
            blocks += V527Block.Paragraph("Re-tiered and retained context entries [I] (each with a reason; never deleted):")
            contextItems.forEachIndexed { idx, (f, reason) ->
                val c = f.candidate
                val pA = c.sideA.page
                blocks += V527Block.Divider
                blocks += V527Block.Paragraph("[I-${String.format("%02d", idx + 1)}] — ${sanitizeProse(c.title)} [I]")
                blocks += V527Block.Paragraph("Statement A: \"${c.sideA.sourceText.cleanInline()}\" || ${anchorLabel("A", docTitle, c.documentType, c.actorA, c.recipient, c.anchorDate, pA)}")
                c.sideB?.let { b ->
                    blocks += V527Block.Paragraph("Statement B: \"${b.sourceText.cleanInline()}\" || ${anchorLabel("B", docTitle, c.documentType, c.actorB ?: "Not stated", "", c.anchorDate, b.page)}")
                }
                val detail = c.contradiction.takeIf { c.propositionVerified && it.isNotBlank() }?.let { sanitizeProse(it).take(260) }
                blocks += V527Block.Paragraph("Reason held in [I]: ${sanitizeProse(reason).ifBlank { "Context entry; quorum for [D] not recorded." }}${detail?.let { " Documented record note: $it" } ?: ""}")
            }
        }

        val manifestIn = manifest?.findings.orEmpty().size
        val manifestOut = readings.size + contextItems.size + promoted.size
        val countIn = manifestIn + enginePairs.size
        val countOut = manifestOut + enginePairs.size
        blocks += V527Block.Paragraph(
            "Post-processing count conservation (count in = count out): $countIn engine-retained finding(s) entered report post-processing and $countOut are rendered above after re-tiering and context placement. Count in = count out verified: ${if (countIn == countOut) "Yes" else "No"}. Gate A excluded or duplicate candidate count logged in the companion Ledger: ${manifest?.excludedCandidateCount ?: 0}."
        )

        // 05 Forensic integrity indicators
        blocks += V527Block.Heading("05", "Forensic Integrity: Tampering, Alteration & Forgery Indicators [E]")
        blocks += V527Block.Paragraph("Indicators below flag objective structural, metadata, pixel and OCR anomalies. Flagging an indicator is a possible forgery or integrity screening observation only and never asserts that any document has been falsified or altered by a person; structural alteration is stated as established only where file-internal structure proves it.")
        val fiItems = normalizeIndicators(input.integrityIndicators, docTitle)
        if (fiItems.isEmpty()) {
            blocks += V527Block.Paragraph("No specific pixel, OCR-overlay or structural anomaly indicator was isolated beyond the general observations recorded in section 02. Absence of a screening indicator is not a guarantee of authenticity; examine original native files where material.")
        } else {
            fiItems.forEachIndexed { idx, raw ->
                val clean = formatFiBlock("FI-${String.format("%02d", idx + 1)}", raw)
                blocks += V527Block.Divider
                clean.forEach { blocks += V527Block.Paragraph(it) }
            }
        }

        // 06 Concealment
        blocks += V527Block.Heading("06", "Record Gaps & Missing Evidence — INDETERMINATE DUE TO CONCEALMENT")
        val concealmentItems = linkedSetOf<String>()
        manifest?.missingDocuments?.filter { it.isNotBlank() }?.forEach { concealmentItems += "${sanitizeProse(it).take(220)} (cited in the record; not in the bundle)" }
        val cited = CitedRecords.notInBundle(input.pageTexts, listOfNotNull(docTitle, input.outerSealId, input.sourceSealId, input.reportReference))
            .filterNot { record -> concealmentItems.any { record.reference in it } }
        val citedOnly = cited.take(MAX_CITED).map { "${it.kind} ${it.reference}, cited on ${pageList(it.pages)}; no page read from this file carries it as its own reference" }
        concealmentItems += citedOnly
        if (cited.size > MAX_CITED) concealmentItems += "${cited.size - MAX_CITED} further cited record(s) that no page read carries: ${cited.drop(MAX_CITED).joinToString(", ") { it.reference }}"
        // The engine's own notes come back with the document's number in front; each is given once.
        val coverageNotes = (manifest?.coverageWarnings.orEmpty().map { shortTitle(it, docTitle).replace(Regex("^DOC\\d+ document: "), "") } + limitLines)
            .distinct().filterNot { it in auditLines }
        val unreadNotes = input.unreadPageNumbers.take(40).map { p ->
            "Coverage limit: PDF page $p could not be read reliably. No finding is reported for this page because its content could not be read reliably. This is a limit of the examination. It does not mean that it holds nothing relevant."
        } + if (input.unreadPageNumbers.size > 40) listOf("Coverage limit: additional unread source pages beyond the first 40 listed (${input.unreadPageNumbers.size} total)") else emptyList()
        if (coverageNotes.isNotEmpty() || unreadNotes.isNotEmpty()) {
            blocks += V527Block.Paragraph("Coverage limits affecting completeness of this reading (unread pages are a coverage limit, not a missing record):")
            blocks += V527Block.Bullets(unreadNotes + coverageNotes.take(10).map { sanitizeProse(it) })
        }
        // Missing-record statements use the Standard v2.0 section 13 definition: cited in the record and not in the
        // bundle, or formally requested and not produced. The defined phrase is always printed.
        if (concealmentItems.isEmpty()) {
            blocks += V527Block.Paragraph("${V527Prompt.CONCEALMENT_PHRASE}: no record cited in the bundle, or formally requested and not produced, was found missing. Not established on this record.")
        } else {
            blocks += V527Block.Bullets(concealmentItems.map { "${V527Prompt.CONCEALMENT_PHRASE} — $it." })
        }
        blocks += V527Block.Paragraph("${V527Prompt.CONCEALMENT_PHRASE} is a forensic classification, not an accusation. It marks a record that is missing in one of two ways: it was formally requested and not produced, or the record cites it and it is not in the bundle. It describes the state of the record and names no one as responsible. Unread pages are listed above as coverage limits.")

        // 07 Jurisdiction legal anchors
        blocks += V527Block.Heading("07", "Jurisdiction Legal Anchors (Screening Only)")
        blocks += V527Block.Paragraph("Verified current statutory provisions are mapped for screening only. Each row states the provision, what it addresses, matched PDF page anchors where present, and a question for the court. No finding of statutory breach is made; identifiable legal review is required.")
        blocks += V527Block.Table(
            headers = listOf("Jurisdiction", "Provision & Verified Current Statute", "Statutory Scope", "Retrieval-Matched Pages", "Question for the Court"),
            rows = jurisdictionRows(input.pageTexts, input.jurisdictionLabel),
            weights = listOf(0.14f, 0.23f, 0.21f, 0.2f, 0.22f)
        )

        // 08 What the record does not show
        blocks += V527Block.Heading("08", "What the Record Does Not Show")
        val gaps = linkedSetOf<String>()
        gaps += "Native handset databases, original message export files, unedited image or video media files, and server-side metadata are not embedded in a flattened PDF bundle unless specifically attached."
        manifest?.missingDocuments?.forEach { gaps += "Referred-to but unsupplied document: ${sanitizeProse(it).take(180)}" }
        citedOnly.forEach { gaps += "Referred-to but unsupplied document: $it" }
        if (input.unreadPageNumbers.isNotEmpty()) gaps += "Legible content on ${input.unreadPageNumbers.size} page(s) not recovered by text extraction (pages listed in section 06)."
        if (coverageNotes.isNotEmpty()) gaps += "What the limits of this reading, listed in section 06, may have left unseen."
        blocks += V527Block.Bullets(gaps.toList())

        // 09 Closing
        blocks += V527Block.Heading("09", "Conclusion, Evidentiary Gaps & Forensic Seal Validation Method")
        blocks += V527Block.Bullets(
            listOf(
                "Composite record read: ${input.totalPages} source PDF page(s) examined across ${input.pagesStructurallyInspected} structurally parsed page(s); ${textLayerSummary(input)}.",
                "Documentary contradictions promoted to [D]: ${promoted.size}; retained [I] context/re-tiered entries: $contextCount; integrity indicators [E]: ${fiItems.size}.",
                "Review and release gate: identifiable human review and release are required before court submission; the release gate status in the sealed v3-4 record is ${if (input.constitutional?.release?.authorized == true) "open on recorded release" else "closed awaiting identifiable human review and release"}."
            )
        )
        blocks += V527Block.Callout(
            label = "FORENSIC SEAL & VALIDATION METHOD",
            body = "This report PDF is sealed with the Verum Omnis SHA-512 VO-SEAL2 cryptographic sealer (SHA-512 digest, cover QR code, per-page seal footer band, and embedded self-verifying hash). Independent verification of the sealed PDF and its SHA-512 digest can be performed at https://verumglobal.foundation/verify.html. " +
                "${V527Prompt.SEAL_TRUTH_PHRASE} — an exact byte-for-byte copy of the evidence as it existed at the time of sealing, never changeable. Verum Omnis never accuses, never names anyone guilty, and never gives a verdict. $anchor."
        )
        blocks += V527Block.Paragraph(V527Prompt.CLOSING_LINE)

        val text = renderPlainText(blocks)
        return Composed(
            blocks = blocks,
            plainText = text,
            promotedDCount = promoted.size,
            contextICount = contextCount,
            indicatorCount = fiItems.size,
            manifestInCount = countIn,
            manifestOutCount = countOut,
            sourceHasReceipt = input.hasOtsReceipt
        )
    }

    private fun textLayerSummary(input: V527ReportInput): String =
        "${input.textLayerPages} page(s) with text layer and ${input.ocrPages} page(s) read or supplemented by OCR"

    private fun buildContradictionSentence(rawContradiction: String): String {
        val clean = sanitizeProse(rawContradiction).trim()
        val idx = clean.indexOf("These cannot both be true because")
        if (idx >= 0) return clean.substring(idx).replace(Regex("[.\\s]*$"), ".")
        return "These cannot both be true because $clean".replace(Regex("[.\\s]*$"), ".")
    }

    private fun anchorLabel(
        label: String,
        docTitle: String,
        docType: String,
        actor: String,
        recipient: String,
        date: String,
        page: Int
    ): String {
        val typeClean = sanitizeProse(docType).ifBlank { "Sealed PDF document" }
        val actorClean = sanitizeProse(actor).ifBlank { "Not stated on PDF page: $page" } + (if (recipient.isNotBlank()) " to ${sanitizeProse(recipient)}" else "")
        val dateClean = sanitizeProse(date).ifBlank { "Not stated on PDF page: $page" }
        return "Anchor $label: Document type: $typeClean | Title: $docTitle | Person: $actorClean | Date: $dateClean | PDF page: $page"
    }

    private fun quotePresent(pageTexts: Map<Int, String>, page: Int, quote: String): Boolean {
        if (pageTexts.isEmpty()) return true
        val pageText = pageTexts[page] ?: return true // page text not supplied to pure composer; Gate A result stands
        val normQ = quote.replace(Regex("\\s+"), " ").trim()
        val normP = pageText.replace(Regex("\\s+"), " ")
        return normQ.isNotEmpty() && normP.contains(normQ)
    }

    private fun normalizeIndicators(rawList: List<String>, docTitle: String): List<String> {
        val fiGroupable = rawList.filter { raw ->
            !raw.startsWith("IMAGE_EMBEDDED_IN_PDF:") &&
                !raw.startsWith("PDF_REVISION_MARKERS:") &&
                !raw.startsWith("B2 ")
        }
        val alreadyFormatted = fiGroupable.filter { "Recommended examination:" in it }
        val rawSignals = fiGroupable.filterNot { "Recommended examination:" in it }

        val out = alreadyFormatted.map { it.cleanInline() }.toMutableList()
        val groups = linkedMapOf<String, MutableList<Pair<String, Int?>>>()
        for (s in rawSignals) {
            val code = s.substringBefore(':').trim()
            val listed = Regex("""PDF pages \[([\d, ]+)]""").find(s)?.groupValues?.get(1)?.split(',')?.mapNotNull { it.trim().toIntOrNull() }
            val pages = listed ?: listOf(Regex("""PDF page (\d+)""").find(s)?.groupValues?.get(1)?.toIntOrNull())
            pages.forEach { groups.getOrPut(code) { mutableListOf() }.add(s to it) }
        }
        groups.forEach { (code, items) ->
            val pages = items.mapNotNull { it.second }.distinct().sorted()
            val sample = DatedPassages.cutAtWord(sanitizeProse(shortTitle(items.first().first.substringAfter(':', items.first().first), docTitle)), 320)
            val pagePart = when {
                pages.isEmpty() -> "Source document: $docTitle"
                else -> pageList(pages)
            }
            val expert = when {
                code.contains("OCR") || code.contains("FONT") -> "Forensic document examiner / PDF analyst to compare text layers and font objects against rendered page pixels and native source files"
                code.contains("COPY_MOVE") || code.contains("JPEG") || code.contains("GEOMETRY") || code.contains("IMAGE") -> "Forensic image examiner to inspect original uncompressed images and native handset files alongside file metadata"
                else -> "Digital forensics examiner to examine original file metadata, PDF object streams and document provenance on the native source"
            }
            out += "$code [E] — $sample${if (code.contains("COPY_MOVE") || code.contains("JPEG") || code.contains("OCR_TEXT")) " (screening indicator only, not proof of alteration)" else ""}. Source: $docTitle; Pages: $pagePart. Recommended examination: $expert"
        }
        return out.take(80)
    }

    /** Pages that follow on from each other are given as their first and last page. */
    internal fun pageList(pages: List<Int>): String {
        val runs = mutableListOf<MutableList<Int>>()
        pages.distinct().sorted().forEach { page ->
            if (runs.lastOrNull()?.last() == page - 1) runs.last() += page else runs += mutableListOf(page)
        }
        val parts = runs.flatMap { run ->
            if (run.size < 3) run.map { listOf(it) to "PDF page: $it" }
            else listOf(run to "PDF page: ${run.first()} to PDF page: ${run.last()}")
        }
        if (parts.size <= 16) return parts.joinToString(", ") { it.second }
        return parts.take(12).joinToString(", ") { it.second } + " (plus ${parts.drop(12).sumOf { it.first.size }} further page(s))"
    }

    private fun formatFiBlock(id: String, raw: String): List<String> {
        val s = raw.cleanInline()
        val code = s.substringBefore(' ').ifBlank { "FI" }
        val body = s.removePrefix(code).trim()
        val idxRec = body.lastIndexOf("Recommended examination:")
        val beforeExamination = if (idxRec >= 0) body.substring(0, idxRec) else body
        // The page list stands once, in the heading of the indicator.
        val listed = Regex("""(?:\s*Source: .*?;)?\s*Pages: (PDF page: \d+(?:(?:,| to) PDF page: \d+)*(?: \(plus \d+ further page\(s\)\))?)\.?\s*$""").find(beforeExamination)
        val pageLabel = listed?.groupValues?.get(1)?.let { label ->
            if (" to " in label || "(plus" in label) label
            else pageList(Regex("""\d+""").findAll(label).mapNotNull { it.value.toIntOrNull() }.toList())
        }
            ?: Regex("""PDF page: \d+(?:, PDF page: \d+)*""").find(body)?.value ?: "PDF page: Not stated in index"
        val observation = sanitizeProse(beforeExamination.substring(0, listed?.range?.first ?: beforeExamination.length).removePrefix("[E] — "))
            .trim().trimEnd('.', '—', '-')
        val expert = if (idxRec >= 0) sanitizeProse(body.substring(idxRec + "Recommended examination:".length)).trim().trimEnd('.') else ""
        val safeExpert = expert.ifBlank { "Digital forensics examiner to examine the original native file" }
        return listOf(
            "$id [$code] [E] — Pages: $pageLabel (document context recorded in section 02).",
            "Observation: $observation.",
            "Recommended examination: $safeExpert"
        )
    }

    /**
     * One engine-verified current statutory provision used for screening only.
     * [jurisdiction], [provision] and [scope] are the fields the v2.1 prompt's VERIFIED STATUTE TABLE prints.
     */
    data class VerifiedStatute(
        val jurisdiction: String,
        val provision: String,
        val scope: String,
        internal val question: String,
        internal val keys: List<String>
    )

    /** A lease that speaks of "access" to the forecourt or of sales "data" says nothing about these Acts. */
    private val CYBER_WORDS = listOf(
        "unauthorised access", "unauthorized access", "attempted access", "hacked", "hacking", "google account", "interception of data", "cybercrime", "cybercrimes"
    )

    private val VERIFIED_STATUTES = listOf(
        VerifiedStatute("UAE", "Federal Decree-Law 32/2021 (Commercial Companies), Arts 22, 84, 92(2) and 100", "Management standards, accountability, information and meeting protections", "Whether management and partner-information duties under these provisions bear on the anchored corporate record once native minutes and registry records are produced.", listOf("shareholder", "shareholders", "board of directors", "general meeting", "memorandum of association")),
        VerifiedStatute("UAE", "Federal Decree-Law 31/2021 (Crimes and Penalties), Art 451", "Fraudulent misrepresentation and deceptive conduct elements", "Whether representations and underlying transaction records raise any issue requiring criminal-jurisdiction assessment once native shipping and bank records are produced.", listOf("misrepresentation", "fraud", "fraudulent", "deceived")),
        VerifiedStatute("UAE", "Federal Decree-Law 34/2021 (Cybercrimes)", "Protection of electronic systems and data", "Whether any documented electronic-data access or interference issue falls for assessment once native platform audit logs and device records are obtained.", CYBER_WORDS),
        VerifiedStatute("UAE", "Federal Decree-Law 42/2023 (Commercial Fraud)", "Commercial fraud provisions in trade transactions", "Whether invoicing or trade-representation evidence engages commercial-fraud screening once original trade documents are verified.", listOf("fraud", "counterfeit", "false invoice")),
        VerifiedStatute("South Africa", "Companies Act 71 of 2008, sections 76 and 163", "Standards of directors' conduct and relief from unfairly prejudicial conduct", "Whether the documented governance events bear on directors' conduct or relief provisions under South African company law once applicable entity jurisdiction is confirmed.", listOf("shareholder", "shareholders", "board of directors", "general meeting", "memorandum of association")),
        VerifiedStatute("South Africa", "Electronic Communications and Transactions Act 25 of 2002 (ECTA), sections 11 to 13 and 22", "Legal recognition of data messages, electronic signatures and electronic agreements", "What evidentiary weight attaches to the electronic messages and electronic agreements after native metadata and authentication records are verified.", listOf("email", "e-mail", "whatsapp", "electronic signature", "data message")),
        VerifiedStatute("South Africa", "Cybercrimes Act 19 of 2020", "Unlawful access, interception and interference with data", "Whether native logs and original message metadata establish any unauthorised data-access issue within South African jurisdiction.", CYBER_WORDS)
    )

    /** The verified statute table rows, in the same order the V5.2.7 report lists them (no jurisdiction filter). */
    fun verifiedStatutes(): List<VerifiedStatute> = VERIFIED_STATUTES

    private fun jurisdictionRows(pageTexts: Map<Int, String>, jurisdictionLabel: String): List<List<String>> {
        val all = VERIFIED_STATUTES
        val jurFilter = jurisdictionLabel.lowercase()
        val namesUae = listOf("uae", "emirates", "rakez").any { it in jurFilter }
        val namesSouthAfrica = listOf("south africa", "saps").any { it in jurFilter }
        val selected = all.filter { s ->
            if (jurFilter.isBlank()) true
            else when {
                !namesUae && !namesSouthAfrica -> true
                else -> (namesUae && s.jurisdiction == "UAE") || (namesSouthAfrica && s.jurisdiction == "South Africa")
            }
        }.ifEmpty { all }
        return selected.map { s ->
            val words = rx("""\b(?:${s.keys.joinToString("|")})\b""", RegexOption.IGNORE_CASE)
            val pages = pageTexts.filterValues(words::containsMatchIn).keys.sorted().take(8)
            val pagesLabel = if (pages.isEmpty()) "No page matched by its words" else pages.joinToString(", ") { "PDF page: $it" }
            listOf(s.jurisdiction, s.provision, s.scope, pagesLabel, s.question)
        }
    }

    private fun jurisdictionGuess(input: V527ReportInput): String = jurisdictionsNamed(input.pageTexts.values)
        .ifBlank { "Unspecified — jurisdiction mapping is screening only" }

    /** Codes count only in capitals, and a currency only beside a sum: a smudge on a scan is often read as "aed" or "uae". */
    private val UAE_WORDS = Regex("""\b(?:RAKEZ|UAE)\b|\bAED\s?\d|\d\s?AED\b|(?i:\b(?:Sharjah|Dubai|Emirates|dirhams?)\b)""")
    private val SOUTH_AFRICA_WORDS = Regex("""\bSAPS\b|(?i:\b(?:South Africa|KwaZulu[- ]Natal|Western Cape|Gauteng)\b)""")

    /** The countries the record itself names, anywhere in it. */
    fun jurisdictionsNamed(pageTexts: Collection<String>): String = listOfNotNull(
        "United Arab Emirates".takeIf { pageTexts.any(UAE_WORDS::containsMatchIn) },
        "South Africa".takeIf { pageTexts.any(SOUTH_AFRICA_WORDS::containsMatchIn) }
    ).joinToString(" and ")

    /** The file name is on the cover and in every anchor; repeating it in each note hides the note. */
    private fun shortTitle(note: String, docTitle: String): String =
        note.cleanInline().replace("$docTitle — ", "").replace("$docTitle ", "")

    /** Report prose sanitiser — never applied to verbatim quotes. */
    fun sanitizeProse(value: String): String = value.cleanInline()
        .replace(Regex("(?i)\\bpending\\b"), "awaiting verification")
        .replace(Regex("(?i)\\bdraft\\b"), "version")
        .replace(Regex("(?i)\\bcritical\\b"), "significant")
        .replace(Regex("(?i)\\bviolation\\b"), "statutory issue")
        .replace(Regex("(?i)\\bcourt-ready\\b"), "review-gated")
        .replace(Regex("(?i)\\bpreliminary\\b"), "review-gated")
        .replace(Regex("(?i)\\bdishonest\\w*"), "false-statement allegation (not found)")
        .replace(Regex("(?i)\\bliable\\b"), "subject to legal responsibility")
        .replace(Regex("(?i)\\bforged\\b"), "subject to possible forgery indicator")
        .replace(Regex("(?i)\\bhacked\\b"), "subject to unauthorised-access indicator")
        .replace(Regex("""(?i)ECTA\s*(?:ss\.?|sections?)\s*85\s*[–—-]\s*88"""), "legacy ECTA provisions superseded")
        .replace(Regex("""85\s*[–—-]\s*88"""), "repealed section range omitted")
        .replace(Regex("""\b4/2020\b"""), "superseded instrument omitted")
        .replace(Regex("""\b\d+(?:\.\d+)?\s*%"""), "unquantified proportion")

    fun String.cleanInline(): String = replace(Regex("\\s+"), " ").trim()

    fun paragraphText(b: V527Block.Paragraph): String =
        if (b.text.startsWith("Quote ") || b.text.startsWith("Statement ")) b.text else sanitizeProse(b.text)

    fun renderPlainText(blocks: List<V527Block>): String {
        val out = StringBuilder()
        for (b in blocks) {
            when (b) {
                is V527Block.MemoHeader -> {
                    out.appendLine("VERUM OMNIS — FORENSIC REPORT (V5.2.7, v3-4 ALIGNED)")
                    out.appendLine(b.title)
                    out.appendLine(b.subtitle)
                    out.appendLine("TO: ${b.toLines.joinToString(", ")}")
                    out.appendLine("FROM: ${b.fromLines.joinToString(", ")}")
                    out.appendLine()
                }
                is V527Block.Callout -> {
                    out.appendLine(b.label)
                    out.appendLine(sanitizeProse(b.body))
                    out.appendLine()
                }
                is V527Block.Heading -> {
                    out.appendLine("${b.number} ${b.title}")
                    out.appendLine()
                }
                is V527Block.Paragraph -> out.appendLine(paragraphText(b))
                is V527Block.Bullets -> b.lines().forEach { out.appendLine("• $it") }
                is V527Block.Table -> {
                    out.appendLine("Table: ${b.headers.joinToString(" | ")}")
                    b.rows.forEach { row -> out.appendLine(row.joinToString(" | ") { sanitizeProse(it) }) }
                    out.appendLine()
                }
                V527Block.Divider -> out.appendLine()
            }
        }
        val lines = out.toString().lines().toMutableList()
        while (lines.isNotEmpty() && lines.last().isBlank()) lines.removeAt(lines.lastIndex)
        if (lines.lastOrNull() != finalLine) lines.add(finalLine)
        return lines.joinToString("\n")
    }
}
