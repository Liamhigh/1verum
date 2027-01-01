package com.verumomnis.forensic.engine.ai

import com.verumomnis.forensic.crypto.Sha512
import java.math.BigInteger
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeParseException
import java.time.format.DateTimeFormatter
import java.time.LocalDate
import java.util.Locale

/**
 * Hybrid Protocol v3-4 (seal VO-33126E9986AC), carrying forward v3-3 and superseding
 * v3-2 (VO-725B972CDB5B), with lineage v2 (VO-AD96C92E8278) and v1 (VO-6AB34363A676).
 *
 * AI intelligence under Constitution v8.0 is the primary forensic instrument:
 * the AI reads and explains (paralegal); the engine confirms source presence
 * (byte-for-byte anchor relocation, quote hashes, arithmetic, temporal checks).
 * Never-delete rule: entries are re-tiered or flagged with reasons, never cut.
 */
object ConstitutionalExtractionEngine {
    const val PROTOCOL_VERSION = "3-4"
    const val PROTOCOL_SEAL_ID = "VO-33126E9986AC"
    const val CARRIED_FORWARD_PROTOCOL_SEAL_ID = "VO-33126E9986AC"
    const val SUPERSEDED_V32_SEAL_ID = "VO-725B972CDB5B"
    const val SUPERSEDED_V2_SEAL_ID = "VO-AD96C92E8278"
    const val SUPERSEDED_PROTOCOL_SEAL_ID = "VO-6AB34363A676"
    const val FINAL_LINE = "The verdict on any named person is reserved for the court."
    const val STATUS_LINE = "DOCUMENTED FINDINGS — PRESENCE IN SEALED BUNDLE VERIFIED. The verdict on any named person is reserved for the court."
    const val STATUS_BANNER = STATUS_LINE
    const val ANCHORING_NOT_PERFORMED = com.verumomnis.forensic.seal.AnchorWording.REPORT_NOT_PERFORMED
    const val VERIFY_LINE = "Verify at verumglobal.foundation/verify.html"
    const val D_TEST_PHRASE = "cannot both be true because"
    const val LOWER_REGISTER_RULE = "[I] — inference or context. A reading that goes beyond the quoted words, or a pairing whose quotes can both be true, share a page, lack the antithesis sentence, or have a quote line not verified. Kept in the lower register."

    const val EXTRACTION_INSTRUCTION =
        "Extract every material source-anchored finding under Constitution v8.0. A finding does not require " +
            "a contradiction. Only when B negates A, state the conflict explicitly as 'These cannot both be true " +
            "because ...'. Where both passages can be true, supply reconciliationReason so the entry is held as " +
            "[I] context. Use entryType BACKGROUND_CLAUSE for background charter or contract clauses. Anchor every " +
            "claim to speaker, exact quotation and PDF page; leave Not stated fields blank rather than guessing. " +
            "Never output severity ratings, scores, percentages or verdicts on people."

    const val STATUS_GATE_CLOSED = "RELEASE GATE CLOSED — HUMAN RELEASE NOT RECORDED"
    const val STATUS_PENDING = "ENGINE-ACCEPTED — CONSTITUTIONAL REVIEW PENDING"
    const val STATUS_PENDING_REPORT_LABEL = "ENGINE-ACCEPTED — CONSTITUTIONAL REVIEW NOT RECORDED"
    const val STATUS_VERIFIED = "CONSTITUTIONALLY VERIFIED"
    const val STATUS_MATERIAL = "LEGALLY MATERIAL"
    const val MATERIALITY_NOT_ATTESTED = "NOT ATTESTED"
    const val STATUS_ENGINE_ACCEPTED = "ENGINE-ACCEPTED"

    private const val MAX_WINDOW_CHARS = 3000
    private const val MAX_ANTITHESIS_CONTEXT_CHARS = 1500
    private val SAST: ZoneId = ZoneId.of("Africa/Johannesburg")
    private val verdicts = setOf("PASS", "FAIL", "INSUFFICIENT")
    private val sha512Pattern = Regex("[a-f0-9]{128}")
    private val figureTokenPattern = Regex("""\d{2,}""")
    private val pageRefPattern = Regex("""(?i)\b(?:page|pages|p\.?)\s*(\d+)""")
    private val currencyPattern = Regex("""R\s?\d[\d\s]{0,15}(?:[.,]\d{1,2})?\b""")
    private val dateTokenPattern = Regex(
        """\b(?:\d{4}-\d{2}-\d{2}|\d{1,2}/\d{1,2}/\d{4}|\d{1,2}\s+(?:January|February|March|April|May|June|July|August|September|October|November|December)\s+\d{4})\b"""
    )

    fun runExtraction(
        constitution: ConstitutionSnapshot,
        documents: List<SealedDocumentInput>,
        model: ConstitutionalAiModel,
        reviewer: HumanReviewer,
        structuralInspector: StructuralInspector = NoStructuralInspector(),
        track: String = LegalTrack.CIVIL,
        preparedAt: Instant = Instant.now(),
        sealedAt: Instant = Instant.now(),
        maxPairedComparisons: Int = Int.MAX_VALUE,
        maxSingleExtractions: Int = Int.MAX_VALUE,
        aiRun: AiRunControl = UnlimitedAiRun
    ): ConstitutionalExtractionResult {
        require(LegalTrack.isValid(track)) { "Invalid legal track: $track" }
        require(documents.all { it.track == track }) { "All sealed documents must belong to the $track track." }
        require(documents.isNotEmpty()) { "No sealed documents supplied." }
        require(Sha512.hash(constitution.text) == constitution.sha512) {
            "Constitution text does not match its pinned SHA-512."
        }
        val docs = documents.associateBy { it.id }
        require(docs.size == documents.size) { "Duplicate sealed document id." }
        documents.forEach { doc ->
            require(doc.originalBytes.isNotEmpty()) { "${doc.id}: original bytes unavailable." }
            require(Sha512.hash(doc.originalBytes) == doc.originalSha512) {
                "${doc.id}: original bytes no longer match the sealed SHA-512."
            }
            require(doc.pages.isNotEmpty()) { "${doc.id}: no bound page text." }
            require(doc.pages.map { it.page } == (1..doc.pages.size).toList()) {
                "${doc.id}: page map is not a complete one-based sequence."
            }
            doc.pages.forEach { page ->
                require(Sha512.hash(page.text) == page.textSha512) {
                    "${doc.id} page ${page.page}: page text hash mismatch."
                }
            }
        }

        val responseHashes = mutableListOf<String>()
        val rejections = mutableListOf<RejectionRecord>()
        val warnings = documents.flatMap { doc ->
            doc.gaps.map { gap ->
                "${doc.id} ${if (gap.page > 0) "page ${gap.page}" else "document"}: ${gap.reason}"
            }
        }.toMutableList()
        val missingDocuments = linkedSetOf<String>()
        val synthesisParts = linkedSetOf<String>()
        val retainedFlagged = mutableListOf<RetainedFlaggedFinding>()
        val survivors = mutableListOf<Candidate>()
        val seenPairs = mutableSetOf<String>()
        var rawCount = 0
        var excludedCount = 0

        val singleWindows = mutableListOf<ExtractionWork>()
        documents.forEach { doc ->
            doc.pages.forEach { page ->
                windowsFor(doc, page).forEach { window ->
                    singleWindows += ExtractionWork(
                        ExtractionRequest(constitution, EXTRACTION_INSTRUCTION, doc, window),
                        "MODEL_EXTRACTION"
                    )
                }
            }
        }
        val noModel = model.modelId == NO_MODEL_ID
        val singleBudget = maxSingleExtractions.coerceAtLeast(0)
        // With limited time the pages with the most dates and figures are read first, and a
        // page without text is not sent: there is nothing on it to read.
        val selectedSingles = if (aiRun.limited || singleWindows.size > singleBudget) {
            singleWindows.filter { !aiRun.limited || it.request.window.text.isNotBlank() }
                .map { item ->
                    val text = item.request.window.text
                    val dates = dateTokenPattern.findAll(text).count()
                    val figures = figureTokenPattern.findAll(text).count()
                    item to dates * 40 + minOf(figures, 20) * 4 + text.count { ch -> ch.isLetterOrDigit() }.coerceAtMost(600) / 10
                }
                .sortedWith(compareByDescending<Pair<ExtractionWork, Int>> { it.second }
                    .thenBy { it.first.request.document.id }.thenBy { it.first.request.window.page }
                    .thenBy { it.first.request.window.startOffset })
                .take(singleBudget).map { it.first }
        } else singleWindows
        if (singleWindows.size > singleBudget && !aiRun.limited && !noModel) {
            warnings += "On-device AI window budget: $singleBudget of ${singleWindows.size} " +
                "page windows were analysed by the AI model in this pass (highest-density pages first); all pages were still read " +
                "by PDF text/OCR extraction and checked by the nine brains, and this budget line discloses the AI window coverage."
        }
        // Whatever order they are read in, the results are used in page order.
        val inSelection = selectedSingles.toSet()
        val selectedInPageOrder = singleWindows.filter { it in inSelection }
        askModel(if (aiRun.limited) selectedSingles else selectedInPageOrder, AiStage.READING, model, aiRun)
        val orderedSingles = selectedInPageOrder.filter { it.batch != null }
        val allPairs = mutableListOf<Pair<ExtractionWork, ExtractionWork>>()
        // Not even listed for a model that compares nothing: for a long file the list alone is very large.
        if (model.judges) for (left in orderedSingles.indices) {
            for (right in left + 1 until orderedSingles.size) {
                val first = orderedSingles[left].request
                val second = orderedSingles[right].request
                if (first.document.track != second.document.track || first.document.track != track) continue
                allPairs += orderedSingles[left] to orderedSingles[right]
            }
        }
        val orderedPairs = allPairs.sortedWith(compareBy(
            { pair -> if (pair.first.request.document.id != pair.second.request.document.id) 0 else 1 },
            { pair -> kotlin.math.abs(pair.first.request.window.page - pair.second.request.window.page) },
            { pair -> pair.first.request.window.page },
            { pair -> pair.second.request.window.page }
        ))
        val pairBudget = maxPairedComparisons.coerceAtLeast(0)
        val chosenPairs = if (!model.judges) {
            if (orderedSingles.size > 1) warnings += "The on-device AI read each page on its own. Pages were compared with each other " +
                "by the engine's own checks (the nine brains), not by the AI."
            emptyList()
        } else if (orderedPairs.size > pairBudget) {
            if (!noModel) warnings += "Paired comparison budget reached: $pairBudget of ${orderedPairs.size} eligible same-track " +
                "window pairs were compared on device in this pass; uncompared pairs are disclosed here rather than dropped silently."
            orderedPairs.take(pairBudget)
        } else orderedPairs
        val pairWork = chosenPairs.map { (a, b) ->
            val first = a.request
            val second = b.request
            ExtractionWork(
                ExtractionRequest(
                    constitution = constitution,
                    instruction = EXTRACTION_INSTRUCTION,
                    document = first.document,
                    window = first.window,
                    comparisonDocument = second.document,
                    comparisonWindow = second.window
                ),
                "MODEL_COMPARISON"
            )
        }
        askModel(pairWork, AiStage.COMPARING, model, aiRun)
        // Also tells the run how many pages were read, so it is worked out in every case.
        val coverage = aiCoverageNotes(documents, singleWindows, pairWork, singleBudget, aiRun)
        (if (noModel) listOf(noAiNote(documents)) else coverage)
            // First, so no shortened list of limits can leave it out.
            .forEachIndexed { index, note -> warnings.add(index, note) }

        (orderedSingles + pairWork).forEach { item ->
            val request = item.request
            val batch = item.batch ?: return@forEach
            if (batch.rawResponseSha512.isNotBlank()) responseHashes += batch.rawResponseSha512
            batch.missingDocuments.filter { it.isNotBlank() }.forEach { missingDocuments += it.trim() }
            if (batch.executiveSynthesis.isNotBlank()) synthesisParts += batch.executiveSynthesis.trim()
            if (batch.cutShort) warnings += "${sourceLocation(request)}: the AI's answer reached its length limit. " +
                "The ${batch.candidates.size} complete entries were kept; it may have had more to list."
            batch.failure?.let { failure ->
                val location = sourceLocation(request)
                if (!noModel || !failure.endsWith("NO_AI_MODEL")) warnings += "$location: $failure"
                rejections += RejectionRecord(
                    candidateId = "UNREAD-${location.replace(' ', '-')}",
                    title = if (item.stage == "MODEL_COMPARISON") {
                        "Cross-window comparison not read"
                    } else {
                        "Extraction window not read"
                    },
                    stage = item.stage,
                    reason = failure,
                    citedPages = listOfNotNull(request.window.page, request.comparisonWindow?.page).distinct()
                )
            }
            batch.candidates.forEach candidates@{ raw ->
                rawCount++
                val gate = gateA(raw, docs, request, track)
                if (gate.excluded) {
                    rejections += gate.rejection!!
                    excludedCount++
                    return@candidates
                }
                rejections += gate.extraRejections
                gate.retainedFlagged?.let { flagged ->
                    retainedFlagged += flagged
                    return@candidates
                }
                var candidate = gate.candidate!!
                candidate = gateB(candidate, docs, structuralInspector)
                val pairIdentity = anchorsOf(candidate).map(::anchorLocation)
                    .sorted().joinToString("|") + "|${candidate.entryType}"
                if (!seenPairs.add(pairIdentity)) {
                    rejections += raw.rejection(
                        "DEDUPLICATION",
                        "Duplicate canonical anchor pair; merged into a single entry (never silently dropped)."
                    ).copy(citedQuotes = emptyList())
                    excludedCount++
                    return@candidates
                }
                survivors += candidate
            }
        }

        // Contradictions are checked first: one the AI has not checked is held in the [I] register.
        val attacks = arrayOfNulls<AntithesisResult>(survivors.size)
        (if (model.judges) survivors.indices.sortedBy { if (survivors[it].sideB != null) 0 else 1 } else emptyList()).forEachIndexed { done, index ->
            val candidate = survivors[index]
            if (!aiRun.mayStart(AiStage.CHECKING)) return@forEachIndexed
            aiRun.starting(AiStage.CHECKING, done, survivors.size, candidate.sideA.page)
            val docA = docs.getValue(candidate.sideA.documentId)
            val pageA = docA.pages.first { it.page == candidate.sideA.page }
            val sideB = candidate.sideB
            val docB = sideB?.let { docs.getValue(it.documentId) }
            val pageB = sideB?.let { anchor -> docB!!.pages.first { it.page == anchor.page } }
            val request = ExtractionRequest(
                constitution = constitution,
                instruction = EXTRACTION_INSTRUCTION,
                document = docA,
                window = contextWindow(docA, pageA, candidate.sideA),
                comparisonDocument = docB,
                comparisonWindow = if (sideB != null && docB != null && pageB != null) {
                    contextWindow(docB, pageB, sideB)
                } else null
            )
            val antithesis = runCatching { model.attack(candidate, request) }.getOrElse {
                AntithesisResult(
                    verdict = "INSUFFICIENT",
                    reasons = listOf("Antithesis call failed: ${it.message ?: it.javaClass.simpleName}"),
                    failure = "MODEL_CALL_FAILED"
                )
            }
            if (!(antithesis.failure != null && aiRun.ended())) attacks[index] = antithesis
        }

        val findings = mutableListOf<Finding>()
        survivors.forEachIndexed { index, candidate ->
            val sideB = candidate.sideB
            val antithesis = attacks[index] ?: AntithesisResult(
                verdict = "INSUFFICIENT",
                reasons = listOf(
                    if (model.judges) "The AI did not get to check this entry against its source. ${aiRun.endReason()}"
                    else "The quotation was matched with the sealed page, character for character. Its label is the on-device AI's: " +
                        "that AI is not asked to check itself."
                ),
                failure = "ANTITHESIS_NOT_RUN"
            )
            if (antithesis.rawResponseSha512.isNotBlank()) responseHashes += antithesis.rawResponseSha512
            val safeAntithesis = antithesis.sanitisedAttack()
            val rawReview = runCatching { reviewer.review(candidate) }.getOrNull()
            val review = rawReview?.let { validReviewRecord(it) }
            val reviewVerdict = review?.verdict ?: "INSUFFICIENT"
            val verification = synthesise(safeAntithesis, reviewVerdict)

            val contextReasons = mutableListOf<String>()
            if (sideB != null && candidate.sideB != null &&
                sideB.documentId == candidate.sideA.documentId && sideB.page == candidate.sideA.page &&
                normPassage(sideB.sourceText) == normPassage(candidate.sideA.sourceText)
            ) {
                contextReasons += "Same passage cited twice on PDF page ${sideB.page}: a contradiction needs two separate " +
                    "passages, so this entry is held in the [I] register."
            }
            if (candidate.sideB != null && !candidate.dTestPassed) {
                contextReasons += candidate.reconciliationReason.ifBlank {
                    "Held as [I] context: the entry does not state explicitly 'These cannot both be true " +
                        "because ...', or the two passages can both be true (different occasions, documents or subjects, or added context)."
                }
            }
            if (candidate.sideBRemovedReason.isNotBlank()) contextReasons += candidate.sideBRemovedReason
            if (!candidate.propositionVerified) {
                contextReasons += "Unsupported date, figure or page-reference line removed from verified text and listed in the rejection ledger."
            }
            if (safeAntithesis.verdict == "FAIL") {
                contextReasons += "Antithesis failed (flagged, retained): " + safeAntithesis.reasons.joinToString(" ")
            } else if (safeAntithesis.verdict != "PASS" && sideB != null) {
                contextReasons += "Antithesis did not complete PASS; pairing held in the lower register until attack review completes."
            }
            if (reviewVerdict == "FAIL") {
                contextReasons += "Independent review failed (flagged, retained): " + (review?.reasons?.joinToString(" ") ?: "No review reasons supplied.")
            }
            // Standard v2.0 section 9: human review and release happen at the release step, not at pairing.
            // A missing human review therefore does not hold a pairing back; a recorded human FAIL still does.
            val isContext = contextReasons.isNotEmpty()
            val contextTier = if (isContext) "I" else "D"
            val isVerified = verification.consensus == "ACCEPTED" && !isContext
            if (verification.consensus == "REJECTED") {
                val failedStage = if (safeAntithesis.verdict == "FAIL") "ANTITHESIS" else "INDEPENDENT_REVIEW"
                rejections += RejectionRecord(
                    candidateId = candidate.id,
                    title = candidate.title,
                    stage = failedStage,
                    reason = (safeAntithesis.reasons + review?.reasons.orEmpty())
                        .joinToString(" ").ifBlank { "A verification lane rejected the candidate; entry retained and flagged." },
                    citedPages = anchorsOf(candidate).map { it.page }
                )
            }
            val states = FindingStates(
                engineState = STATUS_ENGINE_ACCEPTED,
                constitutionalState = if (isVerified && review?.verdict == "PASS") STATUS_VERIFIED else STATUS_PENDING,
                materialityState = if (isVerified && review != null && review.legallyMaterial && review.legalReferences.all(::completeLegalReference)) STATUS_MATERIAL else MATERIALITY_NOT_ATTESTED
            )
            findings += Finding(
                candidate = candidate,
                antithesis = safeAntithesis,
                review = review,
                verification = verification,
                disclosedSignal = !isVerified,
                states = states,
                contextTier = contextTier,
                contextReason = contextReasons.joinToString(" ").ifBlank {
                    if (isContext) "Held as [I] context with stated reason." else ""
                }
            )
        }

        val indexed = assignPlacements(findings, documents)
        val trail = buildDecisionTrail(indexed)
        val preparedDate = DateTimeFormatter.ofPattern("d MMM uuuu", Locale.ENGLISH).withZone(SAST).format(preparedAt)
        val sealedStamp = DateTimeFormatter.ofPattern("d MMM uuuu HH:mm:ss 'SAST'", Locale.ENGLISH).withZone(SAST).format(sealedAt)
        val dateLine = "Prepared: $preparedDate. Sealed: $sealedStamp"
        val pagesExamined = documents.sumOf { it.pages.size }
        val baseManifest = RunManifest(
            constitutionSha512 = constitution.sha512,
            corpusSha512 = corpusHash(documents),
            modelId = model.modelId,
            extractionInstruction = EXTRACTION_INSTRUCTION,
            sourceDocumentSha512 = documents.associate { it.id to it.originalSha512 },
            pageTextSha512 = documents.flatMap { doc ->
                doc.pages.map { "${doc.id}:${it.page}" to it.textSha512 }
            }.toMap(),
            modelResponseSha512 = responseHashes.toList(),
            rawCandidateCount = rawCount,
            findings = indexed,
            rejections = rejections,
            coverageWarnings = warnings,
            constitutionVersion = constitution.version,
            track = track,
            sourceSealIds = documents.associate { it.id to it.sealId },
            decisionTrail = trail,
            decisionTrailSha512 = decisionTrailHash(trail),
            chronology = buildChronology(indexed),
            protocolSealId = PROTOCOL_SEAL_ID,
            protocolVersion = PROTOCOL_VERSION,
            anchoringStatus = if (documents.all { it.hasOtsReceipt }) {
                com.verumomnis.forensic.seal.AnchorWording.REPORT_ANCHORED
            } else {
                ANCHORING_NOT_PERFORMED
            },
            retainedFlagged = retainedFlagged,
            missingDocuments = missingDocuments.toList(),
            executiveSynthesis = synthesisParts.joinToString("\n\n"),
            excludedCandidateCount = excludedCount,
            preparedAtIso = preparedAt.toString(),
            sealedAtIso = sealedAt.toString(),
            dateLine = dateLine,
            pagesExamined = pagesExamined,
            reconciliationStatement = reconciliationText(indexed, retainedFlagged, excludedCount)
        )
        val contentDigest = Sha512.hash(
            composeReportCore(baseManifest.copy(reportSealId = "", ledgerSealId = ""), documents) +
                "\n===LEDGER===\n" + composeLedger(baseManifest, documents)
        )
        val forbiddenSeals = (documents.map { it.sealId } + baseManifest.sourceSealIds.values).toMutableSet()
        fun mintSeal(prefix: String): String {
            var salt = 0
            while (true) {
                val candidateId = "VO-" + Sha512.hash("$prefix|$PROTOCOL_SEAL_ID|$contentDigest|$sealedAt|$salt|${constitution.sha512}")
                    .take(12).uppercase(Locale.ROOT)
                if (candidateId !in forbiddenSeals) {
                    forbiddenSeals += candidateId
                    return candidateId
                }
                salt++
            }
        }
        val reportSealId = mintSeal("REPORT")
        val ledgerSealId = mintSeal("LEDGER")
        val manifestWithSeals = baseManifest.copy(reportSealId = reportSealId, ledgerSealId = ledgerSealId)
        val ledgerText = composeLedger(manifestWithSeals, documents)
        val ledgerHash = Sha512.hash(ledgerText)
        val manifestForChecks = manifestWithSeals.copy(ledgerSha512 = ledgerHash)
        val checks = releaseChecks(manifestForChecks, documents, rawCount)
        val authorized = checks.all { it.passed } && findings.isNotEmpty()
        val status = if (authorized && findings.none { it.disclosedSignal }) STATUS_VERIFIED else STATUS_PENDING
        val reasons = checks.filterNot { it.passed }.map { "${it.name}: ${it.detail}" }

        val coreReport = composeReportCore(manifestForChecks, documents, checks, authorized, reasons)
        val prefixHash = Sha512.hash(coreReport)
        val report = buildString {
            append(coreReport.trimEnd())
            append("\n\nRELEASE AUTHORIZATION DIGESTS\n")
            appendLine("REPORT PREFIX SHA-512: $prefixHash")
            appendLine("LEDGER SHA-512: $ledgerHash")
            append("\n\n$FINAL_LINE")
        }
        val completeHash = Sha512.hash(report)
        val release = ReleaseAuthorization(
            authorized = authorized,
            checks = checks,
            reportPrefixSha512 = prefixHash,
            completeReportSha512 = completeHash,
            withholdingReasons = reasons
        )
        val manifest = manifestForChecks.copy(
            reportPrefixSha512 = prefixHash,
            completeReportSha512 = completeHash
        )
        return ConstitutionalExtractionResult(
            status = status,
            manifest = manifest,
            releasedReport = report,
            release = release,
            withholdingReasons = reasons,
            ledgerReport = ledgerText
        )
    }

    private class ExtractionWork(val request: ExtractionRequest, val stage: String) {
        /** What the model answered; null while it has not been asked. */
        var batch: ModelExtractionBatch? = null
    }

    private fun askModel(items: List<ExtractionWork>, stage: AiStage, model: ConstitutionalAiModel, aiRun: AiRunControl) {
        items.forEachIndexed { done, item ->
            if (!aiRun.mayStart(stage)) return
            aiRun.starting(stage, done, items.size, item.request.window.page)
            val batch = runCatching { model.extract(item.request) }.getOrElse {
                ModelExtractionBatch(failure = "Model call failed: ${it.message ?: it.javaClass.simpleName}")
            }
            // A call that was cut off says nothing about the page: it counts as not read.
            if (batch.failure != null && aiRun.ended()) return
            item.batch = batch
        }
    }

    /**
     * Names the pages the AI read and the pages it did not, whenever some were never put to it.
     * A page whose answer could not be used has a line of its own already.
     */
    private fun aiCoverageNotes(
        documents: List<SealedDocumentInput>,
        windows: List<ExtractionWork>,
        pairs: List<ExtractionWork>,
        budget: Int,
        aiRun: AiRunControl
    ): List<String> {
        val byPage = windows.filter { it.request.window.text.isNotBlank() }
            .groupBy { it.request.document.id to it.request.window.page }
        fun read(item: ExtractionWork) = item.batch?.let { it.failure == null } == true
        val (full, notFull) = byPage.keys.partition { page -> byPage.getValue(page).all(::read) }
        aiRun.pagesRead(full.size, byPage.size)
        fun list(pages: List<Pair<String, Int>>) = pages.groupBy({ it.first }, { it.second }).entries.joinToString("; ") { (id, numbers) ->
            (if (documents.size > 1) "$id " else "") + pageRanges(numbers)
        }.ifBlank { "none" }
        val notes = mutableListOf<String>()
        val withText = byPage.values.sumOf { it.size }
        val asked = byPage.values.sumOf { page -> page.count { it.batch != null } }
        if (asked < withText) {
            val (partly, notRead) = notFull.partition { page -> byPage.getValue(page).any(::read) }
            val why = if (asked < minOf(budget, withText)) aiRun.endReason()
                else "At most $budget page sections are sent to the AI for one report."
            notes += "AI page coverage: the on-device AI read ${full.size} of the ${byPage.size} pages that hold text, taking those with " +
                "the most dates and figures first. Read by the AI: ${list(full)}. " +
                (if (partly.isNotEmpty()) "Read in part: ${list(partly)}. " else "") +
                "Not read by the AI: ${list(notRead)}. $why " +
                "All pages were still read by PDF text and OCR extraction and checked by the nine brains."
        }
        val compared = pairs.count { it.batch != null }
        if (compared < pairs.size) {
            notes += "AI page comparison: $compared of the ${pairs.size} page comparisons chosen were made. ${aiRun.endReason()}"
        }
        return notes
    }

    /** Stands in for a model when none is on the phone or it is turned off. */
    const val NO_MODEL_ID = "UNAVAILABLE_ON_DEVICE_MODEL"

    private fun noAiNote(documents: List<SealedDocumentInput>): String {
        val withText = documents.sumOf { doc -> doc.pages.count { it.text.isNotBlank() } }
        return "No AI read this record for this report. The forensic engine read the text of the $withText page(s) that hold text " +
            "and ran its own checks on them."
    }

    internal fun pageRanges(numbers: List<Int>): String {
        val ranges = mutableListOf<IntRange>()
        numbers.sorted().forEach { n ->
            if (ranges.isNotEmpty() && ranges.last().last == n - 1) ranges[ranges.size - 1] = ranges.last().first..n
            else ranges += n..n
        }
        return ranges.joinToString(", ") { if (it.first == it.last) "${it.first}" else "${it.first}-${it.last}" }
    }

    private data class GateAResult(
        val candidate: Candidate? = null,
        val rejection: RejectionRecord? = null,
        val retainedFlagged: RetainedFlaggedFinding? = null,
        val extraRejections: List<RejectionRecord> = emptyList(),
        val excluded: Boolean = false
    )

    private fun sourceLocation(request: ExtractionRequest): String {
        val first = "${request.document.id} page ${request.window.page} " +
            "offsets ${request.window.startOffset}-${request.window.endOffset}"
        val second = request.comparisonWindow ?: return first
        return "$first + ${request.comparisonDocument!!.id} page ${second.page} " +
            "offsets ${second.startOffset}-${second.endOffset}"
    }

    private fun contextWindow(
        doc: SealedDocumentInput,
        page: SealedPageText,
        anchor: ResolvedAnchor
    ): SourceWindow {
        val text = page.text
        val found = if (anchor.sourceText.isNotEmpty()) text.indexOf(anchor.sourceText) else -1
        val rawStart = if (found >= 0) found else anchor.startOffset.coerceIn(0, text.length)
        val rawEnd = if (found >= 0) found + anchor.sourceText.length
            else anchor.endOffset.coerceIn(rawStart, text.length)
        val quoteLength = (rawEnd - rawStart).coerceAtLeast(0)
        val budget = MAX_ANTITHESIS_CONTEXT_CHARS
        var start: Int
        var end: Int
        if (quoteLength >= budget) {
            start = rawStart.coerceIn(0, text.length)
            end = (start + budget).coerceAtMost(text.length)
        } else {
            val remaining = (budget - quoteLength).coerceAtLeast(0)
            start = (rawStart - remaining / 2).coerceAtLeast(0)
            end = (rawEnd + remaining - remaining / 2).coerceAtMost(text.length)
            if (end - start < minOf(budget, text.length)) {
                if (start == 0) end = minOf(text.length, budget)
                else start = maxOf(0, end - budget)
            }
            start = start.coerceIn(0, rawStart)
            end = end.coerceIn(rawEnd, text.length)
            if (end - start > budget) end = (start + budget).coerceAtMost(text.length)
        }
        return SourceWindow(doc.id, page.page, start, end, text.substring(start, end))
    }

    private fun gateA(
        raw: RawCandidate,
        docs: Map<String, SealedDocumentInput>,
        request: ExtractionRequest,
        track: String
    ): GateAResult {
        if (raw.track != null && raw.track != track) {
            // §10 track discipline: never borrow one track's content into another document.
            return GateAResult(
                rejection = RejectionRecord(
                    candidateId = raw.id.ifBlank { "MISSING_ID" },
                    title = raw.title.ifBlank { "Cross-track candidate" },
                    stage = "TRACK_SEPARATION",
                    reason = "Candidate track ${raw.track} excluded from $track track output; cross-track quotations are not borrowed (§10).",
                    citedPages = emptyList(),
                    citedQuotes = emptyList()
                ),
                excluded = true
            )
        }
        if (raw.id.isBlank() || raw.title.isBlank() || raw.contradiction.isBlank()) {
            return GateAResult(
                rejection = raw.rejection("GATE_A", "Missing candidate id, title, or finding proposition."),
                excluded = true
            )
        }
        if (raw.classification !in setOf("D", "I", "E")) {
            return GateAResult(
                rejection = raw.rejection("GATE_A", "Classification must be D, I, or E."),
                excluded = true
            )
        }
        if (request.comparisonWindow != null && raw.sideB == null) {
            return GateAResult(
                rejection = raw.rejection(
                    "GATE_A", "A paired comparison requires two supplied statements; a standalone finding is not permitted in a comparison pass."
                ),
                excluded = true
            )
        }
        if (!identified(raw.sideA.actor) || (raw.sideB != null && !identified(raw.sideB.actor))) {
            return GateAResult(
                rejection = raw.rejection(
                    "GATE_A", "Every supplied statement requires an identified speaker, author, or account."
                ),
                excluded = true
            )
        }

        val extraRejections = mutableListOf<RejectionRecord>()
        val a = relocate(raw.sideA.anchor, docs)
        if (a == null) {
            // §07: finding kept and flagged; only the unsupported line is removed and logged.
            val reason = "First quotation (Side A) was missing, ambiguous, or not found in the named sealed document; " +
                "unsupported quotation line removed and finding retained as flagged context (§07)."
            extraRejections += RejectionRecord(
                candidateId = raw.id,
                title = raw.title,
                stage = "GATE_A_UNSUPPORTED_LINE",
                reason = reason,
                citedPages = listOfNotNull(raw.sideA.anchor.page, raw.sideB?.anchor?.page).distinct(),
                citedQuotes = listOfNotNull(raw.sideA.anchor.quote.takeIf { it.isNotBlank() }, raw.sideB?.anchor?.quote?.takeIf { it.isNotBlank() })
            )
            return GateAResult(
                retainedFlagged = RetainedFlaggedFinding(
                    candidateId = raw.id,
                    title = raw.title,
                    originalClassification = raw.classification,
                    tier = "I",
                    proposition = raw.contradiction,
                    actorA = raw.sideA.actor.trim(),
                    actorB = raw.sideB?.actor?.trim(),
                    citedPageA = raw.sideA.anchor.page,
                    citedPageB = raw.sideB?.anchor?.page,
                    track = track,
                    reason = reason,
                    removedLines = listOf(raw.sideA.anchor.quote).filter { it.isNotBlank() } +
                        listOfNotNull(raw.sideB?.anchor?.quote?.takeIf(String::isNotBlank))
                ),
                extraRejections = extraRejections
            )
        }

        val rawB = raw.sideB
        var b = rawB?.let { relocate(it.anchor, docs) }
        var sideBRemovedReason = ""
        if (rawB != null && b == null) {
            sideBRemovedReason = "Second quotation (Side B) could not be uniquely relocated in the sealed document; " +
                "unsupported Side B line removed and listed in rejection ledger; finding kept and re-tiered as [I] context (§07)."
            extraRejections += RejectionRecord(
                candidateId = raw.id,
                title = raw.title,
                stage = "GATE_A_UNSUPPORTED_LINE",
                reason = sideBRemovedReason,
                citedPages = listOf(rawB.anchor.page),
                citedQuotes = listOf(rawB.anchor.quote)
            )
            b = null
        } else if (b != null && anchorLocation(a) == anchorLocation(b)) {
            sideBRemovedReason = "Side B resolved to the identical sealed occurrence as Side A; " +
                "repeated line removed as a two-sided pair and listed in rejection ledger; finding kept with Side A (§07)."
            extraRejections += RejectionRecord(
                candidateId = raw.id,
                title = raw.title,
                stage = "GATE_A_UNSUPPORTED_LINE",
                reason = sideBRemovedReason,
                citedPages = listOf(rawB?.anchor?.page ?: a.page),
                citedQuotes = listOf(rawB?.anchor?.quote.orEmpty())
            )
            b = null
        }

        val claimFailure = unrelocatedPropositionClaim(raw, a, b)
        val propositionVerified = claimFailure == null
        if (claimFailure != null) {
            extraRejections += RejectionRecord(
                candidateId = raw.id,
                title = raw.title,
                stage = "GATE_A_UNSUPPORTED_LINE",
                reason = "$claimFailure — unsupported proposition line removed from verified text and listed here; finding kept (§07).",
                citedPages = listOfNotNull(a.page, b?.page).distinct(),
                citedQuotes = listOf(raw.contradiction)
            )
        }

        val entryType = when (raw.entryType.trim().uppercase()) {
            "BACKGROUND_CLAUSE" -> "BACKGROUND_CLAUSE"
            "CONTRADICTION" -> "CONTRADICTION"
            "FINDING" -> "FINDING"
            else -> if (b != null || rawB != null) "CONTRADICTION" else "FINDING"
        }
        val dTestPassed = b != null && raw.contradiction.contains(D_TEST_PHRASE, ignoreCase = true)

        return GateAResult(
            candidate = Candidate(
                id = raw.id,
                title = raw.title,
                classification = raw.classification,
                actorA = raw.sideA.actor.trim(),
                actorB = if (b != null) rawB?.actor?.trim() else null,
                sideA = a,
                sideB = b,
                contradiction = raw.contradiction,
                allegedTampering = raw.allegedTampering,
                legalProposals = raw.legalProposals,
                track = track,
                entryType = entryType,
                dTestPassed = dTestPassed,
                reconciliationReason = raw.reconciliationReason.trim(),
                propositionVerified = propositionVerified,
                sideBRemovedReason = sideBRemovedReason,
                documentType = raw.documentType.trim(),
                recipient = raw.recipient.trim(),
                subject = raw.subject.trim(),
                clause = raw.clause.trim(),
                anchorDate = raw.anchorDate.trim()
            ),
            extraRejections = extraRejections
        )
    }

    private fun gateB(
        candidate: Candidate,
        documents: Map<String, SealedDocumentInput>,
        inspector: StructuralInspector
    ): Candidate {
        val claim = candidate.allegedTampering ?: return candidate
        val doc = documents.getValue(candidate.sideA.documentId)
        val proof = runCatching {
            inspector.inspect(SealedDocumentInspection(doc.id, doc.originalSha512, doc.originalBytes), claim)
        }.getOrNull()
        val validProof = proof?.takeIf {
            it.inspector.isNotBlank() && strictIso(it.inspectedAt) && it.method.isNotBlank() &&
                it.reasons.any(String::isNotBlank) && it.proofSha512.matches(sha512Pattern)
        }
        return candidate.copy(
            tamperStatus = if (validProof != null) "TAMPER_ESTABLISHED" else "INTEGRITY_SIGNAL",
            structuralProof = validProof,
            tamperSignalNote = if (validProof != null) {
                "Alteration is established by the file's own structure; this establishes file alteration, not who caused it."
            } else {
                "Integrity signal only — tampering is not established. Examine the original document directly: " +
                    "metadata, internal file structure, and visual appearance."
            }
        )
    }

    private fun anchorLocation(anchor: ResolvedAnchor): String =
        "${anchor.documentId}:${anchor.page}:${anchor.startOffset}-${anchor.endOffset}:${anchor.quoteSha512}"

    /**
     * Byte-for-byte relocation against the sealed document (§03 step 3a, §07).
     * Cited page first; if absent on the cited page, search every sealed page of the
     * named document and relocate only when the quote occurs exactly once in the document.
     */
    private fun relocate(anchor: Anchor, docs: Map<String, SealedDocumentInput>): ResolvedAnchor? {
        if (anchor.quote.isBlank() || anchor.page < 1) return null
        val doc = docs[anchor.documentId] ?: return null
        val cited = doc.pages.firstOrNull { it.page == anchor.page }
        if (cited != null) {
            val exactOnCited = allOccurrences(cited.text, anchor.quote)
            if (exactOnCited.size == 1) {
                val start = exactOnCited.single()
                return ResolvedAnchor(
                    documentId = doc.id,
                    page = cited.page,
                    sourceText = cited.text.substring(start, start + anchor.quote.length),
                    startOffset = start,
                    endOffset = start + anchor.quote.length,
                    quoteSha512 = Sha512.hash(anchor.quote),
                    matchMethod = "EXACT",
                    citedPage = anchor.page,
                    pageCorrectionNote = ""
                )
            }
            if (exactOnCited.size > 1) return null // ambiguous on cited page; never guess
        }
        val across = mutableListOf<Triple<SealedPageText, Int, Int>>()
        doc.pages.forEach { page ->
            allOccurrences(page.text, anchor.quote).forEach { start ->
                across += Triple(page, start, start + anchor.quote.length)
            }
        }
        if (across.size != 1) return null
        val (foundPage, start, end) = across.single()
        val correction = if (foundPage.page != anchor.page) {
            "Quotation not on cited PDF page ${anchor.page}; relocated byte-for-byte on sealed PDF page ${foundPage.page}; correct page noted (§07)."
        } else {
            ""
        }
        return ResolvedAnchor(
            documentId = doc.id,
            page = foundPage.page,
            sourceText = foundPage.text.substring(start, end),
            startOffset = start,
            endOffset = end,
            quoteSha512 = Sha512.hash(foundPage.text.substring(start, end)),
            matchMethod = if (foundPage.page == anchor.page) "EXACT" else "EXACT_OTHER_PAGE",
            citedPage = anchor.page,
            pageCorrectionNote = correction
        )
    }

    private fun allOccurrences(text: String, quote: String): List<Int> {
        if (quote.isEmpty()) return emptyList()
        val result = mutableListOf<Int>()
        var from = 0
        while (from <= text.length - quote.length) {
            val index = text.indexOf(quote, from)
            if (index < 0) break
            result += index
            from = index + 1
        }
        return result
    }

    private fun unrelocatedPropositionClaim(
        raw: RawCandidate,
        a: ResolvedAnchor,
        b: ResolvedAnchor?
    ): String? {
        val proposition = "${raw.title} ${raw.contradiction}"
        val quoteText = listOfNotNull(a.sourceText, b?.sourceText).joinToString("\n")
        val quoteFigures = figureTokens(quoteText).toSet()
        val missing = figureTokens(proposition).filter { it !in quoteFigures }.distinct()
        if (missing.isNotEmpty()) {
            return "Gate A could not relocate date/figure value(s) from the proposition in the anchored quotes: " +
                missing.joinToString(", ")
        }
        val allowedPages = setOfNotNull(a.page, b?.page)
        val badPages = pageRefPattern.findAll(proposition)
            .mapNotNull { it.groupValues[1].toIntOrNull() }
            .filterNot { it in allowedPages }.distinct().toList()
        if (badPages.isNotEmpty()) {
            return "Gate A could not relocate cited page reference(s) to the anchored sealed pages: " +
                badPages.joinToString(", ")
        }
        return null
    }

    private fun figureTokens(text: String): List<String> =
        figureTokenPattern.findAll(text).map { it.value.trimStart('0').ifEmpty { "0" } }.toList()

    private fun buildChronology(findings: List<Finding>): List<ChronologyEntry> {
        val entries = linkedMapOf<String, ChronologyEntry>()
        findings.forEach { finding ->
            val c = finding.candidate
            listOfNotNull(c.sideA, c.sideB).forEachIndexed { idx, anchor ->
                dateTokenPattern.findAll(anchor.sourceText).forEach { match ->
                    val rawDate = match.value
                    val actor = if (idx == 0) c.actorA else (c.actorB ?: c.actorA)
                    val key = "${anchor.quoteSha512}|$rawDate"
                    entries.putIfAbsent(key, ChronologyEntry(
                        dateText = rawDate,
                        sortKey = sortKeyForDate(rawDate),
                        actor = actor,
                        documentId = anchor.documentId,
                        page = anchor.page,
                        quote = anchor.sourceText,
                        quoteSha512 = anchor.quoteSha512,
                        constitutionalState = finding.states.constitutionalState
                    ))
                }
            }
        }
        return entries.values.sortedWith(compareBy({ it.sortKey }, { it.dateText }, { it.page }))
    }

    private fun sortKeyForDate(value: String): String = runCatching {
        when {
            value.matches(Regex("""\d{4}-\d{2}-\d{2}""")) -> LocalDate.parse(value).toString()
            "/" in value -> {
                val parts = value.split("/")
                LocalDate.of(parts[2].toInt(), parts[1].toInt(), parts[0].toInt()).toString()
            }
            else -> LocalDate.parse(value, DateTimeFormatter.ofPattern("d MMMM uuuu", Locale.ENGLISH)).toString()
        }
    }.getOrDefault(value)

    private fun buildDecisionTrail(findings: List<Finding>): List<DecisionTrailRecord> =
        findings.map { f ->
            DecisionTrailRecord(
                candidateKey = ConstitutionalReviewStore.candidateKey(f.candidate),
                title = f.candidate.title,
                track = f.candidate.track,
                gateA = if (f.candidate.propositionVerified) "PASS_ANCHORS" else "FLAGGED_LINE_REMOVED",
                tamperStatus = f.candidate.tamperStatus,
                antithesisVerdict = f.antithesis.verdict,
                antithesisResponseSha512 = f.antithesis.rawResponseSha512,
                reviewVerdict = f.review?.verdict ?: "INSUFFICIENT",
                reviewReviewer = f.review?.reviewer.orEmpty(),
                reviewTimestamp = f.review?.reviewedAt.orEmpty(),
                consensus = f.verification.consensus,
                constitutionalState = f.states.constitutionalState,
                materialityState = f.states.materialityState
            )
        }

    private fun decisionTrailHash(trail: List<DecisionTrailRecord>): String =
        Sha512.hash(trail.joinToString("\n") { r ->
            listOf(r.candidateKey, r.title, r.track, r.gateA, r.tamperStatus,
                r.antithesisVerdict, r.antithesisResponseSha512, r.reviewVerdict,
                r.reviewReviewer, r.reviewTimestamp, r.consensus, r.constitutionalState,
                r.materialityState).joinToString("|")
        })

    private fun windowsFor(doc: SealedDocumentInput, page: SealedPageText): List<SourceWindow> {
        if (page.text.isEmpty()) return listOf(SourceWindow(doc.id, page.page, 0, 0, ""))
        val windows = mutableListOf<SourceWindow>()
        var start = 0
        while (start < page.text.length) {
            val end = minOf(start + MAX_WINDOW_CHARS, page.text.length)
            windows += SourceWindow(doc.id, page.page, start, end, page.text.substring(start, end))
            start = end
        }
        return windows
    }

    private fun AntithesisResult.sanitisedAttack(): AntithesisResult {
        val failureReason = when {
            failure != null -> failure
            verdict !in verdicts || reasons.none(String::isNotBlank) -> "INVALID_ANTITHESIS"
            !rawResponseSha512.matches(sha512Pattern) -> "MISSING_ANTITHESIS_RESPONSE_HASH"
            else -> null
        }
        if (failureReason != null) {
            return copy(
                verdict = "INSUFFICIENT",
                reasons = reasons.filter(String::isNotBlank).ifEmpty {
                    listOf("Antithesis output was unavailable, malformed, or lacked reasons.")
                },
                failure = failureReason
            )
        }
        return this
    }

    private fun validReviewRecord(review: ReviewResult): IndependentReviewRecord? {
        if (review.reviewer.isBlank() || !strictIso(review.reviewedAt)) return null
        if (review.verdict !in verdicts || review.reasons.none(String::isNotBlank)) return null
        return IndependentReviewRecord(
            verdict = review.verdict,
            reasons = review.reasons.filter(String::isNotBlank),
            reviewer = review.reviewer.trim(),
            reviewedAt = review.reviewedAt,
            legalReferences = review.legalReferences,
            legallyMaterial = review.legallyMaterial && review.verdict == "PASS"
        )
    }

    private fun synthesise(attack: AntithesisResult, review: String): TripleVerificationRecord {
        val lanes = listOf("PASS", attack.verdict, review)
        val antithesisCompleted = attack.failure == null && attack.rawResponseSha512.matches(sha512Pattern)
        val consensus = when {
            lanes.any { it == "FAIL" } -> "REJECTED"
            !antithesisCompleted -> "DISCLOSED_SIGNAL"
            // Standard v2.0 section 9: human review belongs to release. A pairing is accepted on a completed,
            // passing antithesis unless a recorded human review failed it.
            review != "FAIL" && attack.verdict == "PASS" -> "ACCEPTED"
            else -> "PENDING"
        }
        return TripleVerificationRecord(
            thesis = "PASS",
            antithesis = attack.verdict,
            independentReview = review,
            synthesis = consensus,
            consensus = consensus,
            antithesisReasons = attack.reasons
        )
    }

    private fun completeLegalReference(law: VerifiedLegalReference): Boolean =
        law.citation.isNotBlank() && law.section.isNotBlank() && law.jurisdiction.isNotBlank() &&
            law.authoritativeUrl.startsWith("https://") && law.verifiedBy.isNotBlank() &&
            strictIso(law.verifiedAt)

    private fun releaseChecks(
        manifest: RunManifest,
        documents: List<SealedDocumentInput>,
        rawCount: Int
    ): List<ReleaseCheck> {
        val docs = documents.associateBy { it.id }
        val anchorResults = manifest.findings.flatMap { finding ->
            anchorsOf(finding.candidate).map { anchor ->
                anchor to relocate(Anchor(anchor.documentId, anchor.page, anchor.sourceText), docs)
            }
        }
        val sealedMembership = manifest.retainedFlagged.isEmpty() &&
            manifest.findings.none { !it.candidate.propositionVerified || it.candidate.sideBRemovedReason.isNotBlank() } &&
            anchorResults.all { (expected, relocated) ->
                relocated != null && anchorLocation(expected) == anchorLocation(relocated) &&
                    expected.quoteSha512 == relocated.quoteSha512
            }
        val noOutsideDocuments = manifest.sourceDocumentSha512.all { (id, hash) ->
            docs[id]?.originalSha512 == hash && Sha512.hash(docs.getValue(id).originalBytes) == hash
        } && documents.all { it.track == manifest.track } &&
            manifest.sourceSealIds.all { (id, sealId) -> docs[id]?.sealId == sealId } &&
            manifest.findings.all { finding ->
                finding.candidate.track == manifest.track &&
                anchorsOf(finding.candidate).all { anchor ->
                    manifest.pageTextSha512["${anchor.documentId}:${anchor.page}"] ==
                        docs[anchor.documentId]?.pages?.firstOrNull { it.page == anchor.page }?.textSha512
                }
            } && manifest.retainedFlagged.all { it.track == manifest.track }
        val zeroDrops = rawCount == manifest.rawCandidateCount &&
            rawCount == manifest.findings.size + manifest.retainedFlagged.size + manifest.excludedCandidateCount
        val tripleComplete = manifest.findings.all { finding ->
            val v = finding.verification
            val attack = finding.antithesis
            val baseValid = v.thesis == "PASS" && v.antithesis in verdicts && v.independentReview in verdicts &&
                v.antithesisReasons.any(String::isNotBlank) &&
                (attack.failure == null && attack.rawResponseSha512.matches(sha512Pattern) &&
                    attack.rawResponseSha512 in manifest.modelResponseSha512 || finding.contextTier == "I") &&
                v.consensus == synthesise(attack, finding.review?.verdict ?: "INSUFFICIENT").consensus &&
                finding.states.constitutionalState == (if (finding.contextTier != "I" && !finding.disclosedSignal) STATUS_VERIFIED else STATUS_PENDING) &&
                finding.states.engineState == STATUS_ENGINE_ACCEPTED
            if (!baseValid) false
            else if (finding.contextTier == "I") finding.contextReason.isNotBlank() && finding.antithesis.verdict == "PASS"
            else !finding.disclosedSignal && v.consensus == "ACCEPTED" && v.antithesis == "PASS" && v.independentReview == "PASS"
        }
        val corpusMatches = manifest.corpusSha512 == corpusHash(documents) && documents.all {
            Sha512.hash(it.originalBytes) == it.originalSha512 &&
                it.pages.all { page -> Sha512.hash(page.text) == page.textSha512 }
        }
        val reviewsComplete = manifest.findings.all { finding ->
            val review = finding.review ?: return@all false
            review.reviewer.isNotBlank() && strictIso(review.reviewedAt) &&
                review.reasons.any(String::isNotBlank) &&
                review.verdict == "PASS"
        } && manifest.decisionTrail.size == manifest.findings.size &&
            manifest.decisionTrailSha512 == decisionTrailHash(manifest.decisionTrail) &&
            manifest.decisionTrail.zip(manifest.findings).all { (record, finding) ->
                record.candidateKey == ConstitutionalReviewStore.candidateKey(finding.candidate) &&
                    record.consensus == finding.verification.consensus &&
                    record.constitutionalState == finding.states.constitutionalState &&
                    record.materialityState == finding.states.materialityState
            }
        val lawsComplete = manifest.findings.all { finding ->
            val laws = finding.review?.legalReferences.orEmpty()
            if (finding.states.materialityState == STATUS_MATERIAL || finding.review?.legallyMaterial == true) {
                finding.review?.legallyMaterial == true && laws.isNotEmpty() && laws.all(::completeLegalReference)
            } else {
                true
            }
        }
        return listOf(
            ReleaseCheck("ALL_FINDINGS_IN_SEALED_BUNDLE", sealedMembership,
                if (sealedMembership) "Every released anchor relocated byte-for-byte; no unsupported lines remain unflagged."
                else "Flagged/unsupported or removed-side lines are present in the record (kept and disclosed; release stays closed until resolved)."),
            ReleaseCheck("NO_DOCUMENTS_OUTSIDE_THE_SEAL", noOutsideDocuments,
                if (noOutsideDocuments) "Only hash-bound sealed documents, page texts and the selected legal track were used."
                else "An outside source, altered hash, seal mismatch, or cross-track item was detected."),
            ReleaseCheck("ZERO_SILENT_DROPS", zeroDrops,
                "Raw candidates $rawCount = retained review outcomes ${manifest.findings.size} + flagged retained ${manifest.retainedFlagged.size} + explicitly logged exclusions ${manifest.excludedCandidateCount}; count in = count out."),
            ReleaseCheck("TRIPLE_VERIFICATION_COMPLETE", tripleComplete,
                if (tripleComplete) "Released items have antithesis PASS and human PASS; context items carry stated reasons."
                else "A verification lane failed or is not yet complete on an uncontexted item; review state is disclosed."),
            ReleaseCheck("CORPUS_MATCHES_SEAL", corpusMatches,
                if (corpusMatches) "Original-file and page-text hashes match the run manifest." else "Corpus or page hash mismatch."),
            ReleaseCheck("REVIEW_RECORD_AND_DECISION_TRAIL", reviewsComplete,
                if (reviewsComplete) "Identifiable human review records and the decision trail are complete and hash-consistent."
                else "Identifiable human review/release record missing or inconsistent; release gate stays CLOSED."),
            ReleaseCheck("VERIFIED_LEGAL_REFERENCES", lawsComplete,
                if (lawsComplete) "Every item attested as LEGALLY MATERIAL has complete human-verified legal references."
                else "Legal materiality was attested without complete verified legal references.")
        )
    }

    private fun anchorsOf(candidate: Candidate): List<ResolvedAnchor> =
        listOfNotNull(candidate.sideA, candidate.sideB)

    private fun corpusHash(documents: List<SealedDocumentInput>): String =
        Sha512.hash(documents.map { it.id }.sorted().joinToString("|") { id ->
            "$id:${documents.first { it.id == id }.originalSha512}"
        })

    private fun identified(actor: String): Boolean =
        actor.isNotBlank() && actor.trim().lowercase() !in setOf("unknown", "unnamed", "n/a", "insufficient")

    private fun strictIso(value: String): Boolean = try {
        value == Instant.parse(value).toString()
    } catch (_: DateTimeParseException) {
        false
    }

    private fun RawCandidate.rejection(stage: String, reason: String) = RejectionRecord(
        candidateId = id.ifBlank { "MISSING_ID" },
        title = title.ifBlank { "Untitled candidate" },
        stage = stage,
        reason = reason,
        citedPages = listOfNotNull(sideA.anchor.page, sideB?.anchor?.page),
        citedQuotes = listOfNotNull(sideA.anchor.quote, sideB?.anchor?.quote)
    )

    /** Exact minor-unit arithmetic: >1,000 major units AND >1 part in a hundred of the average. */
    fun financialDifferenceExceedsThreshold(leftMinor: BigInteger, rightMinor: BigInteger): Boolean {
        require(leftMinor >= BigInteger.ZERO && rightMinor >= BigInteger.ZERO) { "Amounts cannot be negative." }
        val difference = leftMinor.subtract(rightMinor).abs()
        val sum = leftMinor.add(rightMinor)
        return difference > BigInteger.valueOf(100_000) &&
            difference.multiply(BigInteger.valueOf(200)) > sum
    }

    private fun dTestSentence(conflict: String): String {
        val idx = conflict.indexOf(D_TEST_PHRASE, ignoreCase = true)
        if (idx < 0) return conflict
        val after = conflict.substring(idx + D_TEST_PHRASE.length)
        return "These cannot both be true because$after"
    }

    private fun assignPlacements(findings: List<Finding>, documents: List<SealedDocumentInput>): List<Finding> {
        var fCount = 0
        var rCount = 0
        var iCount = 0
        var bgCount = 0
        return findings.map { f ->
            val c = f.candidate
            // Standard v2.0 section 21: two separate passages of one page may count (founder ruling, 31 December 2026).
            val pairCrossPage = c.sideB != null &&
                (c.sideB.documentId != c.sideA.documentId || c.sideB.page != c.sideA.page ||
                    normPassage(c.sideB.sourceText) != normPassage(c.sideA.sourceText))
            val why = whyMaterial(f, documents)
            when {
                c.entryType == "BACKGROUND_CLAUSE" -> f.copy(
                    publicId = "BG-${(++bgCount).toString().padStart(2, '0')}",
                    placement = "BACKGROUND",
                    whyMaterial = why
                )
                c.sideB == null -> f.copy(
                    publicId = "F-${(++fCount).toString().padStart(2, '0')}",
                    placement = "F",
                    whyMaterial = why
                )
                pairCrossPage && f.contextTier != "I" && c.dTestPassed && !f.disclosedSignal &&
                    f.verification.consensus == "ACCEPTED" -> f.copy(
                    publicId = "R-${(++rCount).toString().padStart(2, '0')}",
                    placement = "R",
                    whyMaterial = why
                )
                else -> f.copy(
                    publicId = "I-${(++iCount).toString().padStart(2, '0')}",
                    placement = "I",
                    contextTier = "I",
                    contextReason = f.contextReason.ifBlank {
                        "Held in the lower register because cross-page antithesis and human verification are not complete."
                    },
                    whyMaterial = why
                )
            }
        }
    }

    /** Report/Ledger text never uses protocol-forbidden status vocabulary; internal state constants stay exact. */
    private fun reportStateLabel(value: String): String =
        if (value == STATUS_PENDING) STATUS_PENDING_REPORT_LABEL else reportText(value)

    private fun reportText(value: String): String = cleanInline(value)
        .replace(Regex("(?i)\\bpending\\b"), "not yet recorded")
        .replace(Regex("(?i)\\bdraft\\b"), "version")
        .replace(Regex("(?i)\\bcritical\\b"), "significant")

    private fun displayConsensus(value: String): String = when (value) {
        "ACCEPTED" -> "ACCEPTED"
        "REJECTED" -> "REJECTED"
        else -> "NOT COMPLETE"
    }

    private fun cleanInline(value: String): String = value.replace('\n', ' ').replace('\r', ' ')
        .replace(Regex("\\s+"), " ").trim()

    private fun winTitle(value: String): String = cleanInline(value).replace("'", "’")

    private fun reconciliationText(findings: List<Finding>, retained: List<RetainedFlaggedFinding>, excluded: Int): String =
        "Count reconciliation: ${findings.size} anchored review findings " +
            "(${findings.count { it.placement == "R" }} in Part 3 [D] contradiction register, " +
            "${findings.count { it.placement == "F" }} standalone F entries, " +
            "${findings.count { it.placement == "I" }} in the [I] lower register, " +
            "${findings.count { it.placement == "BACKGROUND" }} background clauses) + $retained.size flagged retained entries " +
            "+ $excluded explicitly logged exclusions. Count in equals count out; zero silent drops."

    private fun whyMaterial(f: Finding, documents: List<SealedDocumentInput>): String {
        val c = f.candidate
        val docs = documents.associateBy { it.id }
        val pageA = docs[c.sideA.documentId]?.pages?.firstOrNull { it.page == c.sideA.page }
        val sender = pageA?.let { emailHeader(it.text, "From")?.substringBefore('<')?.trim()?.trim('"', ' ') }
            ?.takeIf { it.isNotBlank() } ?: c.actorA.ifBlank { "not stated in document" }
        val dateText = dateTokenPattern.find(c.sideA.sourceText)?.value ?: "date not stated in document"
        val rawSnippet = c.sideA.sourceText.replace('\n', ' ').replace(Regex("\\s+"), " ").replace('"', '\'').trim()
        val snippet = if (rawSnippet.length <= 64) rawSnippet else {
            val cut = rawSnippet.take(64)
            val lastSpace = cut.lastIndexOf(' ')
            (if (lastSpace > 24) cut.take(lastSpace) else cut).trimEnd() + "..."
        }
        val refs = buildList {
            add("PDF p. ${c.sideA.page}")
            if (c.sideB != null && (c.sideB.page != c.sideA.page || c.sideB.documentId != c.sideA.documentId)) {
                add("PDF p. ${c.sideB.page}")
            }
        }.joinToString(", ")
        val subjectPart = if (c.subject.isNotBlank()) " on ${cleanInline(c.subject)}" else ""
        return "Sender/account: $sender; Date: $dateText$subjectPart; Record wording: \"$snippet\"; " +
            "Cross-references: $refs; Presence in the sealed record is verified byte-for-byte."
    }

    private fun emailHeader(text: String, name: String): String? =
        text.lines().firstOrNull { it.trim().startsWith("$name:", ignoreCase = true) }
            ?.substringAfter(':')?.trim()?.takeIf { it.isNotBlank() }

    private fun Finding.fInstrumentalNote(): String =
        "Record the material finding without requiring a contradiction (standalone finding anchored in the sealed bundle)."

    private fun StringBuilder.appendAnchorBlock(
        sideLabel: String,
        anchor: ResolvedAnchor,
        actor: String,
        docTitle: String,
        includeBarePage: Boolean = true
    ) {
        appendLine("$sideLabel speaker or account: ${cleanInline(actor).ifBlank { "Not stated in source" }}")
        appendLine("$sideLabel source document: $docTitle")
        appendLine("'${winTitle(docTitle)}' (PDF p. ${anchor.page})")
        appendLine("$sideLabel quotation: \"${cleanInline(anchor.sourceText)}\"")
        if (anchor.pageCorrectionNote.isNotBlank()) {
            appendLine("Page verification note: ${cleanInline(anchor.pageCorrectionNote)}")
        }
        appendLine("$sideLabel location: PDF p. ${anchor.page}")
        if (includeBarePage) {
            appendLine("PDF page: ${anchor.page}")
        }
    }

    private fun StringBuilder.appendCommonMetadata(f: Finding) {
        val c = f.candidate
        appendLine("Document type: ${c.documentType.ifBlank { "Not stated in source" }}")
        appendLine("Clause or paragraph: ${c.clause.ifBlank { "Not stated in source" }}")
        if (c.recipient.isNotBlank()) appendLine("Recipient: ${cleanInline(c.recipient)}")
        if (c.subject.isNotBlank()) appendLine("Subject: ${cleanInline(c.subject)}")
        if (c.anchorDate.isNotBlank()) appendLine("Anchor date: ${cleanInline(c.anchorDate)}")
        appendLine("Engine state: ${f.states.engineState}")
        appendLine("Constitutional state: ${reportStateLabel(f.states.constitutionalState)}")
        appendLine("Materiality state: ${f.states.materialityState}")
        if (c.tamperStatus != "NOT_CLAIMED") {
            appendLine("Integrity / structural status: ${c.tamperStatus}")
            appendLine(c.tamperSignalNote.ifBlank { "Examine the original document directly." })
        }
        c.legalProposals.forEach { lead ->
            val cite = listOf(lead.citation, lead.section).filter { it.isNotBlank() }.joinToString(", ")
            appendLine("UNVERIFIED LEAD ONLY (AI proposed, not human-verified): $cite ${lead.jurisdiction}".trimEnd())
        }
        f.review?.reasons.orEmpty().filter { it.isNotBlank() }.forEach { r -> appendLine("Reviewer note: ${reportText(r)}") }
        f.review?.legalReferences.orEmpty().forEach { law ->
            appendLine("Human-verified legal reference: ${law.citation}, ${law.section} (${law.jurisdiction}) — ${law.authoritativeUrl}")
        }
    }

    private fun composeReportCore(
        manifest: RunManifest,
        documents: List<SealedDocumentInput>,
        checks: List<ReleaseCheck>? = null,
        authorized: Boolean? = null,
        reasons: List<String>? = null
    ): String {
        val docById = documents.associateBy { it.id }
        val rItems = manifest.findings.filter { it.placement == "R" }
        val fItems = manifest.findings.filter { it.placement == "F" }
        val iItems = manifest.findings.filter { it.placement == "I" }
        val bgItems = manifest.findings.filter { it.placement == "BACKGROUND" }
        val effectiveChecks = checks ?: releaseChecks(manifest, documents, manifest.rawCandidateCount)
        val effectiveAuthorized = authorized ?: (effectiveChecks.all { it.passed } && manifest.findings.isNotEmpty())
        val effectiveReasons = reasons ?: effectiveChecks.filterNot { it.passed }.map { "${it.name}: ${it.detail}" }

        return buildString {
            appendLine(STATUS_LINE)
            appendLine("VERUM OMNIS — THE REPORT")
            appendLine("Hybrid Protocol v${manifest.protocolVersion} (seal ${manifest.protocolSealId}) — carries forward v3-3; supersedes v3-2 (${SUPERSEDED_V32_SEAL_ID}); lineage v2 (${SUPERSEDED_V2_SEAL_ID}) and v1 (${SUPERSEDED_PROTOCOL_SEAL_ID}).")
            appendLine("Constitution v8.0 FINAL governs the platform; Constitution SHA-512: ${manifest.constitutionSha512}")
            appendLine("LEGAL TRACK: ${manifest.track}")
            appendLine("Report seal ID: ${manifest.reportSealId.ifBlank { "assigned on sealing" }} | Companion Ledger seal ID: ${manifest.ledgerSealId.ifBlank { "assigned on sealing" }}")
            appendLine(manifest.dateLine)
            appendLine("${manifest.anchoringStatus} | Verify at verumglobal.foundation/verify.html")

            appendLine()
            appendLine("1. SOURCE AND STATUS")
            appendLine("This report documents what the sealed bundle contains. It never accuses, never names anyone guilty and never gives a verdict.")
            appendLine("Pages examined: ${manifest.pagesExamined} across ${documents.size} sealed source document(s).")
            documents.forEach { doc ->
                appendLine("Sealed source: ${winTitle(doc.title)} | Document ID: ${doc.id} | Source seal ID: ${doc.sealId}")
                appendLine("Source SHA-512: ${doc.originalSha512} | Pages bound: ${doc.pages.size}")
            }
            appendLine("Release status: ${if (effectiveAuthorized) "RELEASE GATE OPEN — identifiable human release recorded" else STATUS_GATE_CLOSED}")
            appendLine("Engine model identifier: ${manifest.modelId}")
            if (manifest.coverageWarnings.isNotEmpty()) {
                appendLine("Extraction and coverage limits disclosed:")
                manifest.coverageWarnings.take(40).forEach { appendLine("Limit: ${cleanInline(it)}") }
            }

            appendLine()
            appendLine("2. READING CONVENTION")
            appendLine("[D] — documented contradiction. Cross-page or cross-document quotations verified byte-for-byte in the sealed bundle that state a conflict passing the antithesis sentence test and independent verification.")
            appendLine(LOWER_REGISTER_RULE)
            appendLine("[E] — extraction, OCR, visual or file-integrity observation. Directs examination of the original document; never states forgery or alteration as proven fact without structural proof.")
            appendLine("Standalone document titles appear on their own line as 'Title' (PDF p. N). Bare canonical page-anchor lines carry the PDF page number alone.")
            appendLine("Three states are never collapsed: engine-accepted, constitutionally verified, and legally material.")

            appendLine()
            appendLine("3. OPENING SYNTHESIS")
            if (manifest.executiveSynthesis.isNotBlank()) {
                appendLine(cleanInline(manifest.executiveSynthesis))
            } else {
                appendLine("The AI reading supplied no narrative synthesis; the anchored findings below state the documentary record directly.")
            }
            appendLine(manifest.reconciliationStatement)

            appendLine()
            appendLine("4. PART 1 — WHAT HAPPENED")
            if (manifest.chronology.isNotEmpty()) {
                manifest.chronology.forEach { e ->
                    appendLine("${cleanInline(e.dateText)} — [Person: ${cleanInline(e.actor)}] \"${cleanInline(e.quote)}\" (PDF p. ${e.page}, ${winTitle(docById[e.documentId]?.title ?: e.documentId)})")
                }
            } else {
                appendLine("No date-explicit quotation was anchored for a chronology line. Undated anchored findings are set out in Part 2.")
                fItems.take(8).forEach { f ->
                    appendLine("Undated record — [Person: ${cleanInline(f.candidate.actorA)}] \"${cleanInline(f.candidate.sideA.sourceText)}\" (PDF p. ${f.candidate.sideA.page})")
                }
            }

            appendLine()
            appendLine("5. PART 2 — WHAT THE DOCUMENTS SAY")
            if (fItems.isEmpty()) {
                appendLine("No standalone F entry was extracted; paired entries and background clauses are shown below or in their stated schedules.")
            }
            fItems.forEach { f ->
                val c = f.candidate
                appendLine("${f.publicId} — ${winTitle(c.title)}")
                appendAnchorBlock("Side A", c.sideA, c.actorA, docById[c.sideA.documentId]?.title ?: c.sideA.documentId)
                if (c.propositionVerified) {
                    appendLine("Documented proposition: ${reportText(c.contradiction)}")
                } else {
                    appendLine("Documented proposition line removed at source-anchor verification (unsupported figure or page reference); see Schedule 4.")
                }
                appendLine("Note: ${f.fInstrumentalNote()}")
                appendLine("Why material: ${cleanInline(f.whyMaterial)}")
                appendCommonMetadata(f)
                appendLine("Record reference: ${f.publicId} (documented fact of the sealed record; not a verdict on any person).")
                appendLine()
            }
            appendLine("BACKGROUND CLAUSE SCHEDULE")
            if (bgItems.isEmpty()) appendLine("No background charter or contract clauses were flagged as BACKGROUND_CLAUSE.") else {
                bgItems.forEach { f ->
                    val c = f.candidate
                    appendLine("${f.publicId} — clause ${c.clause.ifBlank { "Not stated in source" }}: \"${cleanInline(c.sideA.sourceText)}\" (PDF p. ${c.sideA.page})")
                    appendLine("Proposition: ${reportText(c.contradiction)}")
                }
            }

            appendLine()
            appendLine("6. PART 3 — WHERE THE RECORD CONTRADICTS ITSELF")
            appendLine("CONTRADICTION REGISTER")
            if (rItems.isEmpty()) {
                appendLine("No pairing met all [D] contradiction conditions (cross-page or cross-document, verified antithesis and conflict sentence). Qualifying and non-qualifying pairings are kept below under [I].")
            }
            rItems.forEach { f ->
                val c = f.candidate
                appendLine("${f.publicId} [D] — ${winTitle(c.title)}")
                appendAnchorBlock("Quote A", c.sideA, c.actorA, docById[c.sideA.documentId]?.title ?: c.sideA.documentId)
                appendLine("Quote B")
                appendAnchorBlock("Quote B", c.sideB!!, c.actorB ?: c.actorA, docById[c.sideB!!.documentId]?.title ?: c.sideB!!.documentId)
                appendLine("Conflict stated by the record: ${cleanInline(dTestSentence(c.contradiction))}")
                appendLine("Why material: ${cleanInline(f.whyMaterial)}")
                appendLine("Verification table: antithesis=${f.antithesis.verdict} | independent review=${f.review?.verdict ?: "INSUFFICIENT"} | synthesis=${displayConsensus(f.verification.consensus)}")
                appendCommonMetadata(f)
                appendLine("Documented fact of the sealed record (documented conflict in the quoted words); never a verdict on any person. Legal track: ${c.track}.")
                appendLine()
            }
            appendLine("LOWER REGISTER [I] — INFERENCE, CONTEXT AND HELD PAIRINGS")
            appendLine(LOWER_REGISTER_RULE)
            if (iItems.isEmpty()) appendLine("No pairings are held in the lower register.") else {
                iItems.forEach { f ->
                    val c = f.candidate
                    appendLine("${f.publicId} [I] context — ${winTitle(c.title)}")
                    appendAnchorBlock("Passage A", c.sideA, c.actorA, docById[c.sideA.documentId]?.title ?: c.sideA.documentId)
                    if (c.sideB != null) {
                        appendAnchorBlock("Passage B", c.sideB, c.actorB ?: c.actorA, docById[c.sideB.documentId]?.title ?: c.sideB.documentId)
                    }
                    if (c.propositionVerified) appendLine("Reading: ${reportText(c.contradiction)}")
                    appendLine("Reason held in the lower register: ${cleanInline(f.contextReason)}")
                    f.antithesis.reasons.filter { it.isNotBlank() }.take(2).forEach { r ->
                        appendLine("Antithesis note: ${cleanInline(r)}")
                    }
                    appendLine("Why material: ${cleanInline(f.whyMaterial)}")
                }
            }

            appendLine()
            appendLine("7. PART 4 — WHAT THE RECORD DOES NOT SHOW")
            appendLine("Missing documents (referred to or expected but not in the sealed bundle):")
            if (manifest.missingDocuments.isEmpty()) appendLine("No missing documents were identified in the AI reading.") else {
                manifest.missingDocuments.forEach { appendLine("Missing document: ${cleanInline(it)}") }
            }
            appendLine("Unanswered questions and extraction limits:")
            if (manifest.coverageWarnings.isEmpty() && documents.none { it.gaps.isNotEmpty() }) {
                appendLine("No page-level extraction gaps were recorded; questions about unrecorded facts remain reserved for evidence not in this bundle.")
            } else {
                manifest.coverageWarnings.forEach { appendLine("Extraction limit: ${cleanInline(it)}") }
            }
            val eObs = manifest.findings.filter { it.candidate.classification == "E" || it.candidate.tamperStatus == "INTEGRITY_SIGNAL" }
            appendLine("[E] observations:")
            if (eObs.isEmpty()) appendLine("No separate [E] extraction or integrity observations beyond the coverage limits stated above.") else {
                eObs.forEach { f ->
                    appendLine("[E] ${f.publicId} — ${winTitle(f.candidate.title)}: ${f.candidate.tamperSignalNote.ifBlank { reportText(f.candidate.contradiction) }}")
                }
            }
            appendLine("Retained flagged entries and removed lines (never cut):")
            if (manifest.retainedFlagged.isEmpty()) appendLine("No findings required retained-flagged treatment.") else {
                manifest.retainedFlagged.forEach { rf ->
                    appendLine("[I] retained flagged entry — ${winTitle(rf.title)} (cited page ${rf.citedPageA})")
                    appendLine("Reason: ${reportText(rf.reason)}")
                    rf.removedLines.forEach { line ->
                        appendLine("Removed or cited line (not verified as an anchor): ${cleanInline(line)}")
                    }
                    appendLine("Finding proposition kept and flagged: ${cleanInline(rf.proposition)}")
                }
            }
            val removedLines = manifest.rejections.filter { it.stage == "GATE_A_UNSUPPORTED_LINE" }
            removedLines.forEach { rej ->
                rej.citedQuotes.forEach { q ->
                    appendLine("Removed or cited line (not verified as an anchor): ${cleanInline(q)} — ${reportText(rej.reason)}")
                }
            }

            appendLine()
            appendLine(FINAL_LINE)
            appendLine()
            appendLine("8. SCHEDULES AND APPENDICES")
            appendLine("SCHEDULE 1 — SOURCE SEAL AND DOCUMENT REGISTER")
            documents.forEach { doc ->
                appendLine("${doc.id} | '${winTitle(doc.title)}' | seal ${doc.sealId} | SHA-512 ${doc.originalSha512} | ${doc.pages.size} pages | track ${doc.track}")
            }
            appendLine("SCHEDULE 2 — CHRONOLOGY AND ACTOR ANCHOR INDEX")
            manifest.chronology.forEach { e ->
                appendLine("Index: ${e.sortKey} | [Person: ${cleanInline(e.actor)}] | ${winTitle(docById[e.documentId]?.title ?: e.documentId)} PDF p. ${e.page} | ${e.quoteSha512.take(16)}")
            }
            if (manifest.chronology.isEmpty()) appendLine("Index: undated findings indexed in Part 2.")
            appendLine("SCHEDULE 3 — DUPLICATE MAP AND PAGE OCCURRENCE REGISTER")
            val pagesByHash = linkedMapOf<String, MutableList<String>>()
            documents.forEach { doc -> doc.pages.forEach { p -> pagesByHash.getOrPut(p.textSha512) { mutableListOf() }.add("${doc.id} page ${p.page}") } }
            val dupGroups = pagesByHash.values.filter { it.size > 1 }
            if (dupGroups.isEmpty()) appendLine("No duplicate page-text groups were found within the sealed bundle.") else {
                dupGroups.forEach { group -> appendLine("Duplicate page group: ${group.joinToString(" and ")}") }
            }
            appendLine("SCHEDULE 4 — MISSING DOCUMENTS, REJECTED AND NOT-FOUND REGISTER")
            appendLine("Raw candidates: ${manifest.rawCandidateCount} | Excluded with logged reason: ${manifest.excludedCandidateCount} | Rejection log entries: ${manifest.rejections.size}")
            manifest.rejections.forEach { rej ->
                appendLine("Rejection [${cleanInline(rej.stage)}] ${reportText(rej.title)}: ${reportText(rej.reason)} (cited pages ${rej.citedPages.joinToString(", ").ifBlank { "none" }})")
                rej.citedQuotes.take(2).forEach { q ->
                    appendLine("Cited line in rejection log: ${cleanInline(q)}")
                }
            }
            appendLine("SCHEDULE 5 — FINANCIAL AND TABLE RECONCILIATION")
            val amounts = manifest.findings.flatMap { f ->
                listOfNotNull(f.candidate.sideA.sourceText, f.candidate.sideB?.sourceText)
            }.flatMap { txt -> currencyPattern.findAll(txt).map { it.value }.toList() }.distinct()
            if (amounts.isEmpty()) appendLine("No currency amounts were anchored in the verified quotations.") else {
                amounts.forEach { amount -> appendLine("Anchored currency figure: $amount (arithmetic verification only; commercial meaning requires human review)") }
            }
            appendLine(manifest.reconciliationStatement)

            appendLine()
            appendLine("9. RELEASE METADATA AND VERIFICATION RECORD")
            appendLine("Release gate: ${if (effectiveAuthorized) "OPEN (identifiable human review and release recorded)" else STATUS_GATE_CLOSED}")
            appendLine("Three states never collapse: engine-accepted, constitutionally verified, legally material.")
            manifest.findings.forEach { f ->
                appendLine("Finding ${f.publicId}: engine=${f.states.engineState} | constitutional=${reportStateLabel(f.states.constitutionalState)} | materiality=${f.states.materialityState}")
            }
            effectiveChecks.forEach { check ->
                appendLine("${check.name}: ${if (check.passed) "PASS" else "FAIL"} — ${reportText(check.detail)}")
            }
            effectiveReasons.forEach { r -> appendLine("Withholding reason: ${reportText(r)}") }
            appendLine(manifest.anchoringStatus)
            appendLine("Verify at verumglobal.foundation/verify.html")
        }
    }

    private fun composeLedger(manifest: RunManifest, documents: List<SealedDocumentInput>): String {
        val docById = documents.associateBy { it.id }
        return buildString {
            appendLine(STATUS_LINE)
            appendLine("VERUM OMNIS — THE LEDGER (COMPLETE SEALED RECORD)")
            appendLine("Hybrid Protocol v${manifest.protocolVersion} (seal ${manifest.protocolSealId}); companion Ledger seal ID: ${manifest.ledgerSealId.ifBlank { "assigned on sealing" }}")
            appendLine("Constitution v${manifest.constitutionVersion} SHA-512: ${manifest.constitutionSha512}")
            appendLine("LEGAL TRACK: ${manifest.track} | Report seal ID: ${manifest.reportSealId.ifBlank { "assigned on sealing" }}")
            appendLine(manifest.dateLine)
            appendLine("Manifest decision trail SHA-512: ${manifest.decisionTrailSha512} | Corpus SHA-512: ${manifest.corpusSha512}")
            appendLine("Every extracted finding, context entry, background clause, retained flagged item and rejection is kept below; none is cut.")

            manifest.findings.forEachIndexed { idx, f ->
                val c = f.candidate
                appendLine()
                appendLine("LEDGER ENTRY ${f.publicId} — ${winTitle(c.title)} (placement ${f.placement}, register tier [${f.contextTier}])")
                appendLine("Step 1 — Source anchor relocation and candidate record")
                appendLine("Candidate id: ${c.id} | Classification: ${c.classification} | Entry type: ${c.entryType} | Track: ${c.track}")
                appendAnchorBlock("Side A", c.sideA, c.actorA, docById[c.sideA.documentId]?.title ?: c.sideA.documentId)
                c.sideB?.let { b ->
                    appendAnchorBlock("Side B", b, c.actorB ?: c.actorA, docById[b.documentId]?.title ?: b.documentId)
                }
                appendCommonMetadata(f)
                appendLine("Side B removed reason: ${c.sideBRemovedReason.ifBlank { "None" }}")
                appendLine("Why material: ${cleanInline(f.whyMaterial)}")
                appendLine("Step 2 — Proposition and conflict wording")
                appendLine("Full proposition / conflict text: ${reportText(c.contradiction)}")
                if (c.reconciliationReason.isNotBlank()) appendLine("Reconciliation reason supplied: ${reportText(c.reconciliationReason)}")
                appendLine("Step 3 — Antithesis attack")
                appendLine("Antithesis verdict: ${f.antithesis.verdict} | failure=${f.antithesis.failure ?: "none"} | response SHA-512=${f.antithesis.rawResponseSha512}")
                f.antithesis.reasons.forEach { appendLine("Antithesis reason: ${cleanInline(it)}") }
                appendLine("Step 4 — Independent human review")
                val rv = f.review
                appendLine("Review verdict: ${rv?.verdict ?: "INSUFFICIENT"} | reviewer=${rv?.reviewer?.ifBlank { "not recorded" } ?: "not recorded"} | reviewedAt=${rv?.reviewedAt ?: "not recorded"}")
                rv?.reasons.orEmpty().forEach { appendLine("Review reason: ${cleanInline(it)}") }
                appendLine("Step 5 — Decision trail")
                appendLine("Engine=${f.states.engineState} | Constitutional=${reportStateLabel(f.states.constitutionalState)} | Materiality=${f.states.materialityState} | Synthesis=${displayConsensus(f.verification.consensus)} | Context reason=${reportText(f.contextReason)}")
            }

            appendLine()
            appendLine("LEDGER RETAINED FLAGGED AND REJECTION REGISTER (COMPLETE)")
            manifest.retainedFlagged.forEach { rf ->
                appendLine("Retained flagged: ${winTitle(rf.title)} | tier [${rf.tier}] | pages ${rf.citedPageA}/${rf.citedPageB ?: 0} | ${reportText(rf.reason)}")
                rf.removedLines.forEach { appendLine("Removed line retained verbatim: $it") }
                appendLine("Proposition retained verbatim: ${rf.proposition}")
            }
            manifest.rejections.forEach { rej ->
                appendLine("Ledger rejection [${cleanInline(rej.stage)}] ${winTitle(rej.title)}: ${reportText(rej.reason)}")
                rej.citedQuotes.forEach { appendLine("Rejected or removed cited quote retained verbatim: $it") }
            }
            appendLine("Model response SHA-512 register:")
            manifest.modelResponseSha512.forEachIndexed { i, h -> appendLine("Model response SHA-512 #$i: $h") }
            appendLine(manifest.reconciliationStatement)
            append(FINAL_LINE)
        }
    }

    /** Whitespace-folded passage text, used to tell two separate passages on one page apart from one passage cited twice. */
    private fun normPassage(s: String): String = s.replace(Regex("\\s+"), " ").trim()
}
