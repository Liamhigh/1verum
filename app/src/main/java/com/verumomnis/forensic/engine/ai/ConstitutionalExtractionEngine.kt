package com.verumomnis.forensic.engine.ai

import com.verumomnis.forensic.crypto.Sha512
import java.math.BigInteger
import java.time.Instant
import java.time.format.DateTimeParseException
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * Hybrid Protocol v2 (seal VO-AD96C92E8278, replacing v1 VO-6AB34363A676).
 *
 * AI intelligence under Constitution v8.0 is the primary forensic instrument:
 * the AI reads and explains (paralegal); the engine confirms source presence
 * (byte-for-byte anchor relocation, quote hashes, arithmetic, temporal checks).
 * Never-delete rule (§07): entries are re-tiered or flagged with reasons, never cut.
 */
object ConstitutionalExtractionEngine {
    const val PROTOCOL_VERSION = "2"
    const val PROTOCOL_SEAL_ID = "VO-AD96C92E8278"
    const val SUPERSEDED_PROTOCOL_SEAL_ID = "VO-6AB34363A676"
    const val FINAL_LINE = "The verdict on any named person is reserved for the court."
    const val ANCHORING_NOT_PERFORMED = "Anchoring: not performed"
    const val VERIFY_LINE = "Verify at verumglobal.foundation/verify.html"
    const val D_TEST_PHRASE = "cannot both be true because"

    const val EXTRACTION_INSTRUCTION =
        "Extract every material source-anchored finding under Constitution v8.0. A finding does not require " +
            "a contradiction. Only when B negates A, state the conflict explicitly as 'These cannot both be true " +
            "because ...'. Where both passages can be true, supply reconciliationReason so the entry is held as " +
            "[I] context. Use entryType BACKGROUND_CLAUSE for background charter or contract clauses. Anchor every " +
            "claim to speaker, exact quotation and PDF page; use Not stated fields left blank rather than guessing. " +
            "Never output scores, percentages or verdicts on people."
    const val STATUS_PENDING = "ENGINE-ACCEPTED — CONSTITUTIONAL REVIEW PENDING"
    const val STATUS_VERIFIED = "CONSTITUTIONALLY VERIFIED"
    const val STATUS_MATERIAL = "LEGALLY MATERIAL"
    const val MATERIALITY_NOT_ATTESTED = "NOT ATTESTED"
    const val STATUS_ENGINE_ACCEPTED = "ENGINE-ACCEPTED"

    private const val MAX_WINDOW_CHARS = 3000
    private const val MAX_ANTITHESIS_CONTEXT_CHARS = 1500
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
        track: String = LegalTrack.CIVIL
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

        // Read every window on its own, then every unordered same-track pair of windows.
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
        val work = singleWindows.toMutableList()
        for (left in singleWindows.indices) {
            for (right in left + 1 until singleWindows.size) {
                val first = singleWindows[left].request
                val second = singleWindows[right].request
                if (first.document.track != second.document.track || first.document.track != track) continue
                work += ExtractionWork(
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
        }

        work.forEach { item ->
            val request = item.request
            val batch = runCatching { model.extract(request) }.getOrElse {
                ModelExtractionBatch(failure = "Model call failed: ${it.message ?: it.javaClass.simpleName}")
            }
            if (batch.rawResponseSha512.isNotBlank()) responseHashes += batch.rawResponseSha512
            batch.missingDocuments.filter { it.isNotBlank() }.forEach { missingDocuments += it.trim() }
            if (batch.executiveSynthesis.isNotBlank()) synthesisParts += batch.executiveSynthesis.trim()
            batch.failure?.let { failure ->
                val location = sourceLocation(request)
                warnings += "$location: $failure"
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

        val findings = mutableListOf<Finding>()
        survivors.forEach { candidate ->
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
            if (antithesis.rawResponseSha512.isNotBlank()) responseHashes += antithesis.rawResponseSha512
            val safeAntithesis = antithesis.sanitisedAttack()
            val rawReview = runCatching { reviewer.review(candidate) }.getOrNull()
            val review = rawReview?.let { validReviewRecord(it) }
            val reviewVerdict = review?.verdict ?: "INSUFFICIENT"
            val verification = synthesise(safeAntithesis, reviewVerdict)

            // §07 Never delete a finding: an entry failing antithesis or human review is
            // re-tiered or flagged with the reason stated and stays in the record.
            val contextReasons = mutableListOf<String>()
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
            }
            if (reviewVerdict == "FAIL") {
                contextReasons += "Independent review failed (flagged, retained): " + (review?.reasons?.joinToString(" ") ?: "No review reasons supplied.")
            }
            val isContext = contextReasons.isNotEmpty()
            val isVerified = verification.consensus == "ACCEPTED" && !isContext
            if (verification.consensus == "REJECTED") {
                val failedStage = if (safeAntithesis.verdict == "FAIL") "ANTITHESIS" else "INDEPENDENT_REVIEW"
                rejections += RejectionRecord(
                    candidateId = candidate.id,
                    title = candidate.title,
                    stage = failedStage,
                    reason = (safeAntithesis.reasons + review?.reasons.orEmpty())
                        .joinToString(" ").ifBlank { "A verification lane rejected the candidate; entry retained and flagged (§07)." },
                    citedPages = anchorsOf(candidate).map { it.page }
                )
            }
            val contextReason = contextReasons.joinToString(" ")
            val material = isVerified && review != null && review.legallyMaterial &&
                review.legalReferences.isNotEmpty() &&
                review.legalReferences.all(::completeLegalReference)
            val states = FindingStates(
                engineState = STATUS_ENGINE_ACCEPTED,
                constitutionalState = if (isVerified) STATUS_VERIFIED else STATUS_PENDING,
                materialityState = if (material) STATUS_MATERIAL else MATERIALITY_NOT_ATTESTED
            )
            findings += Finding(
                candidate = candidate,
                antithesis = safeAntithesis,
                review = review,
                verification = verification,
                disclosedSignal = !isVerified,
                states = states,
                contextTier = if (isContext) "I" else "D",
                contextReason = contextReason
            )
        }

        val trail = buildDecisionTrail(findings)
        val preliminaryManifest = RunManifest(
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
            findings = findings,
            rejections = rejections,
            coverageWarnings = warnings,
            constitutionVersion = constitution.version,
            track = track,
            sourceSealIds = documents.associate { it.id to it.sealId },
            decisionTrail = trail,
            decisionTrailSha512 = decisionTrailHash(trail),
            chronology = buildChronology(findings),
            protocolSealId = PROTOCOL_SEAL_ID,
            protocolVersion = PROTOCOL_VERSION,
            anchoringStatus = if (documents.all { it.hasOtsReceipt }) {
                "Anchoring: OpenTimestamps (.ots) receipt present for all sealed documents"
            } else {
                ANCHORING_NOT_PERFORMED
            },
            retainedFlagged = retainedFlagged,
            missingDocuments = missingDocuments.toList(),
            executiveSynthesis = synthesisParts.joinToString("\n\n"),
            excludedCandidateCount = excludedCount
        )
        val ledgerText = composeLedger(preliminaryManifest, documents)
        val ledgerHash = Sha512.hash(ledgerText)
        val manifestForChecks = preliminaryManifest.copy(ledgerSha512 = ledgerHash)
        val checks = releaseChecks(manifestForChecks, documents, rawCount)
        val authorized = checks.all { it.passed } && findings.isNotEmpty()
        val status = if (authorized && findings.isNotEmpty() && findings.none { it.disclosedSignal }) STATUS_VERIFIED else STATUS_PENDING
        val reasons = checks.filterNot { it.passed }.map { "${it.name}: ${it.detail}" }

        val coreReport = composeReportCore(manifestForChecks, documents, status)
        val prefixHash = Sha512.hash(coreReport)
        val gateBlock = buildString {
            appendLine("RELEASE GATE AND VERIFICATION RECORD (§10)")
            appendLine("Release gate: ${if (authorized) "OPEN (identifiable human review and release recorded)" else "CLOSED (stays closed until identifiable humans review and release the output)"}")
            appendLine("Three states never collapse: engine-accepted, constitutionally verified, legally material.")
            appendLine("Gate A confirms source presence byte-for-byte only; it never validates the substance or meaning of a contradiction.")
            checks.forEach { check ->
                appendLine("${check.name}: ${if (check.passed) "PASS" else "FAIL"} — ${check.detail}")
            }
            appendLine("REPORT PREFIX SHA-512: $prefixHash")
            appendLine("LEDGER SHA-512: $ledgerHash")
        }.trimEnd()
        val report = (coreReport.trimEnd() + "\n\n" + gateBlock + "\n\n" + FINAL_LINE)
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

    private data class ExtractionWork(val request: ExtractionRequest, val stage: String)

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
        val quoteLength = anchor.endOffset - anchor.startOffset
        val remaining = (MAX_ANTITHESIS_CONTEXT_CHARS - quoteLength).coerceAtLeast(0)
        var start = (anchor.startOffset - remaining / 2).coerceAtLeast(0)
        var end = (anchor.endOffset + remaining - remaining / 2).coerceAtMost(page.text.length)
        if (quoteLength <= MAX_ANTITHESIS_CONTEXT_CHARS) {
            if (start == 0) end = minOf(page.text.length, MAX_ANTITHESIS_CONTEXT_CHARS)
            if (end == page.text.length) start = maxOf(0, page.text.length - MAX_ANTITHESIS_CONTEXT_CHARS)
            if (start > anchor.startOffset) start = anchor.startOffset
            if (end < anchor.endOffset) end = anchor.endOffset
        } else {
            start = anchor.startOffset
            end = anchor.endOffset
        }
        return SourceWindow(doc.id, page.page, start, end, page.text.substring(start, end))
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
            review == "PASS" && attack.verdict == "PASS" -> "ACCEPTED"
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
            if (finding.states.materialityState == STATUS_MATERIAL) {
                finding.review?.legallyMaterial == true && laws.isNotEmpty() && laws.all(::completeLegalReference)
            } else {
                finding.review?.legallyMaterial != true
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
                "Raw candidates $rawCount = retained review outcomes ${manifest.findings.size} + flagged retained ${manifest.retainedFlagged.size} + explicitly logged exclusions $manifest.excludedCandidateCount."),
            ReleaseCheck("TRIPLE_VERIFICATION_COMPLETE", tripleComplete,
                if (tripleComplete) "Released items have antithesis PASS and human PASS; context items carry stated reasons."
                else "A verification lane failed or remains pending on an uncontexted item; review state is disclosed."),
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

    private fun StringBuilder.appendAnchorFields(
        label: String,
        actor: String,
        anchor: ResolvedAnchor,
        c: Candidate,
        docs: Map<String, SealedDocumentInput>,
        isEmail: Boolean
    ) {
        val doc = docs.getValue(anchor.documentId)
        val fallbackType = if (isEmail && c.documentType.isBlank()) "Email or electronic message" else "Not stated in source"
        appendLine("$label anchor fields:")
        if (isEmail) {
            appendLine("  Sender / person: $actor")
            appendLine("  Recipient: ${c.recipient.ifBlank { "Not stated in source" }}")
            appendLine("  Date: ${c.anchorDate.ifBlank { "Not stated in source" }}")
            appendLine("  Subject: ${c.subject.ifBlank { "Not stated in source" }}")
        } else {
            appendLine("  Document type: $fallbackType")
            appendLine("  Author / person: $actor")
            appendLine("  Date: ${c.anchorDate.ifBlank { "Not stated in source" }}")
            appendLine("  Clause or paragraph: ${c.clause.ifBlank { "Not stated in source" }}")
        }
        appendLine("  PDF page: ${anchor.page} (sealed page of ${doc.title}, document id ${doc.id}, seal ${doc.sealId})")
        if (anchor.pageCorrectionNote.isNotBlank()) {
            appendLine("  Page correction (§07): ${anchor.pageCorrectionNote}")
        }
    }

    private fun emailLike(c: Candidate): Boolean =
        c.entryType.uppercase().contains("EMAIL") || c.documentType.contains("email", ignoreCase = true) ||
            c.subject.isNotBlank() || c.recipient.isNotBlank()

    private fun StringBuilder.appendTamperAndLaws(finding: Finding, stepOffset: Int) {
        val c = finding.candidate
        if (c.allegedTampering != null || c.tamperStatus != "NOT_CLAIMED") {
            c.allegedTampering?.let { claim ->
                appendLine("AI integrity claim: ${claim.anomalyType} — ${claim.description}")
            }
            appendLine("Tamper status: ${c.tamperStatus} — ${c.tamperSignalNote}")
            c.structuralProof?.let { proof ->
                appendLine("Structural proof: ${proof.method} by ${proof.inspector} at ${proof.inspectedAt}; SHA-512 ${proof.proofSha512}")
            }
        }
        val laws = finding.review?.legalReferences.orEmpty()
        appendLine("Step $stepOffset — Reviewed legal references:")
        if (laws.isEmpty()) {
            appendLine("- No human-verified statutory reference is attested for this item.")
        } else {
            laws.forEach { law ->
                appendLine("- ${law.citation}, ${law.section} — ${law.jurisdiction}")
                appendLine("  Authoritative source: ${law.authoritativeUrl}")
                appendLine("  Verified by ${law.verifiedBy} at ${law.verifiedAt}")
            }
        }
    }

    private fun StringBuilder.appendDecisionTrail(finding: Finding, stepNumber: Int) {
        appendLine("Step $stepNumber — Decision trail:")
        appendLine("Thesis: ${finding.verification.thesis} (quotation presence in sealed text relocated byte-for-byte).")
        appendLine("Antithesis: ${finding.verification.antithesis} — ${finding.antithesis.reasons.joinToString(" ")}")
        appendLine("Independent review: ${finding.review?.verdict ?: "MISSING_OR_INVALID"} — ${finding.review?.reasons?.joinToString(" ").orEmpty()}")
        appendLine("Reviewer: ${finding.review?.reviewer.orEmpty().ifBlank { "Not stated — no identifiable human review recorded" }} | Reviewed at: ${finding.review?.reviewedAt.orEmpty().ifBlank { "Not stated in source" }}")
        appendLine("Synthesis: ${finding.verification.synthesis}. Documentary findings are stated as facts of the sealed record; they are not a verdict on any person.")
    }

    private fun fullFindingBlock(
        finding: Finding,
        label: String,
        number: Int,
        docs: Map<String, SealedDocumentInput>,
        includeRawProposition: Boolean
    ): String = buildString {
        val c = finding.candidate
        val docA = docs.getValue(c.sideA.documentId)
        val sideB = c.sideB
        appendLine("$label $number. ${c.title}")
        appendLine("Engine state: ${finding.states.engineState} (Gate A byte-for-byte relocation passed for shown anchors).")
        appendLine("Constitutional state: ${finding.states.constitutionalState}")
        appendLine("Materiality state: ${finding.states.materialityState}")
        appendLine("Legal track: ${c.track}.")
        if (finding.contextTier == "I") {
            appendLine("Tier hold: [I] context / flagged — ${finding.contextReason}")
        }
        if (sideB == null) {
            appendLine("Person or account anchored to this standalone finding: ${c.actorA}.")
        } else {
            appendLine("People or accounts anchored to this comparison: ${c.actorA} and ${c.actorB}.")
        }
        val isEmail = emailLike(c)
        appendLine("Step 1 — Statement A in ${docA.title}, PDF page ${c.sideA.page}, seal ${docA.sealId}:")
        appendLine("\"${c.sideA.sourceText}\"")
        appendLine("Quote SHA-512: ${c.sideA.quoteSha512}")
        appendAnchorFields("A", c.actorA, c.sideA, c, docs, isEmail)
        val nextStep: Int
        if (sideB != null) {
            val docB = docs.getValue(sideB.documentId)
            appendLine("Step 2 — Statement B in ${docB.title}, PDF page ${sideB.page}, seal ${docB.sealId}:")
            appendLine("\"${sideB.sourceText}\"")
            appendLine("Quote SHA-512: ${sideB.quoteSha512}")
            appendAnchorFields("B", c.actorB.orEmpty(), sideB, c, docs, isEmail)
            if (c.dTestPassed) {
                appendLine("Step 3 — [D] test sentence: ${dTestSentence(c.contradiction)}")
            } else {
                appendLine("Step 3 — Documented relationship (held as context unless [D] test met): ${c.contradiction}")
            }
            nextStep = 4
        } else {
            appendLine("Step 2 — Record the material finding without requiring a contradiction:")
            if (c.propositionVerified || includeRawProposition) {
                appendLine(c.contradiction)
                if (!c.propositionVerified) {
                    appendLine("(Unverified AI proposition text retained in Ledger only; unsupported line removed from verified findings — see rejection ledger.)")
                }
            } else {
                appendLine("Proposition line removed from verified findings (unsupported date, figure or page reference); see rejection ledger and context reason. The finding itself is kept.")
            }
            nextStep = 3
        }
        appendTamperAndLaws(finding, nextStep)
        appendDecisionTrail(finding, nextStep + 1)
        appendLine()
    }

    private fun contextBlock(
        finding: Finding,
        number: Int,
        docs: Map<String, SealedDocumentInput>,
        includeRawProposition: Boolean
    ): String = buildString {
        val c = finding.candidate
        appendLine("[I] context / flagged entry $number. ${c.title}")
        appendLine("Reason held (§06/§07 — never deleted): ${finding.contextReason.ifBlank { "Held as context." }}")
        appendLine("Engine state: ${finding.states.engineState}")
        appendLine("Constitutional state: ${finding.states.constitutionalState}")
        appendLine("Materiality state: ${finding.states.materialityState}")
        appendLine("Legal track: ${c.track}")
        appendAnchorFields("A", c.actorA, c.sideA, c, docs, emailLike(c))
        appendLine("Quote A (verified byte-for-byte on cited PDF page): \"${c.sideA.sourceText}\"")
        c.sideB?.let { sideB ->
            appendAnchorFields("B", c.actorB.orEmpty(), sideB, c, docs, emailLike(c))
            appendLine("Quote B (verified byte-for-byte on cited PDF page): \"${sideB.sourceText}\"")
            if (c.dTestPassed) appendLine("Pairing note: ${dTestSentence(c.contradiction)}")
        }
        if (c.propositionVerified || includeRawProposition) {
            appendLine("Statement / proposition: ${c.contradiction}")
        } else {
            appendLine("Statement / proposition: unsupported line removed from verified text and recorded in the rejection ledger (see entry above for reason).")
        }
        if (c.tamperStatus != "NOT_CLAIMED") appendLine("Tamper status: ${c.tamperStatus} — ${c.tamperSignalNote}")
        appendLine()
    }

    private fun sideBySideBlock(finding: Finding, number: Int, docs: Map<String, SealedDocumentInput>): String = buildString {
        val c = finding.candidate
        val sideB = c.sideB ?: return@buildString
        val docA = docs.getValue(c.sideA.documentId)
        val docB = docs.getValue(sideB.documentId)
        appendLine("[D] $number. ${c.title}")
        appendLine("Quote A vs Quote B — side by side (${docA.title} PDF page ${c.sideA.page} vs ${docB.title} PDF page ${sideB.page}):")
        appendLine("Quote A — ${c.actorA}, ${docA.title}, sealed PDF page ${c.sideA.page}:")
        appendLine("\"${c.sideA.sourceText}\"")
        appendLine("Quote B — ${c.actorB.orEmpty()}, ${docB.title}, sealed PDF page ${sideB.page}:")
        appendLine("\"${sideB.sourceText}\"")
        appendLine(dTestSentence(c.contradiction))
        if (c.sideA.pageCorrectionNote.isNotBlank()) appendLine("Page note A: ${c.sideA.pageCorrectionNote}")
        if (sideB.pageCorrectionNote.isNotBlank()) appendLine("Page note B: ${sideB.pageCorrectionNote}")
        appendLine("Three states (never collapsed):")
        appendLine("  Engine state: ${finding.states.engineState}")
        appendLine("  Constitutional state: ${finding.states.constitutionalState}")
        appendLine("  Materiality state: ${finding.states.materialityState}")
        appendLine("  Legal track: ${c.track}")
        appendAnchorFields("A", c.actorA, c.sideA, c, docs, emailLike(c))
        appendAnchorFields("B", c.actorB.orEmpty(), sideB, c, docs, emailLike(c))
        if (c.tamperStatus != "NOT_CLAIMED") appendLine("  Tamper status: ${c.tamperStatus} — ${c.tamperSignalNote}")
        appendLine("  Antithesis: ${finding.antithesis.verdict} — ${finding.antithesis.reasons.joinToString(" ")}")
        appendLine("  Human review: ${finding.review?.verdict ?: "NOT RECORDED"} by ${finding.review?.reviewer.orEmpty().ifBlank { "Not stated — no identifiable human review recorded" }} — ${finding.review?.reasons?.joinToString(" ").orEmpty()}")
        appendLine()
    }

    private fun StringBuilder.appendHeader(manifest: RunManifest, status: String, kind: String) {
        appendLine("VERUM OMNIS FORENSIC $kind — HYBRID PROTOCOL v2")
        appendLine("STATUS: $status")
        appendLine("Governing method: Hybrid Protocol v2 (seal ${manifest.protocolSealId}), replacing Hybrid Protocol v1 ($SUPERSEDED_PROTOCOL_SEAL_ID).")
        appendLine("Constitution: v${manifest.constitutionVersion} (sealed) — SHA-512 ${manifest.constitutionSha512}")
        appendLine("LEGAL TRACK: ${manifest.track} — civil and criminal tracks stay separate; no content is borrowed across tracks.")
        appendLine("Sealed corpus SHA-512: ${manifest.corpusSha512}")
        appendLine("Seal IDs: ${manifest.sourceSealIds.values.distinct().joinToString(", ")}")
        appendLine("On-device AI provenance ID: ${manifest.modelId}")
        appendLine(manifest.anchoringStatus)
        appendLine(VERIFY_LINE)
        appendLine("Constitutional Court record (CCT237/20 & CCT19/20): receipt acknowledged; held 75 days; dismissed on standing only; merits untouched. No court has endorsed, validated, or approved the platform, the Constitution, or the method.")
        appendLine("Seal scope: a seal records the sealed original as an exact, byte-for-byte copy of the evidence as it existed when sealed. Verum Omnis never accuses, never names anyone guilty and never gives a verdict.")
        appendLine("Three states are reported separately on every item: engine-accepted, constitutionally verified, legally material.")
        appendLine("THE AI READS AND EXPLAINS. THE ENGINE CHECKS SOURCE PRESENCE. IDENTIFIABLE HUMANS REVIEW AND RELEASE. THE COURT DECIDES.")
        appendLine()
    }

    private fun composeReportCore(
        manifest: RunManifest,
        documents: List<SealedDocumentInput>,
        status: String
    ): String {
        val docs = documents.associateBy { it.id }
        return buildString {
            appendHeader(manifest, status, "REPORT (READABLE REPORT — COMPANION TO THE SEALED LEDGER)")
            appendLine("This report explains what the sealed record shows happened: clear chronology, anchored quotes, side-by-side contradictions where the record cannot both be true, and what is missing. No verdict. Review and release status is disclosed per item and in the release gate below; it never blanks the record.")

            appendLine("EXECUTIVE SYNTHESIS — AI PARALEGAL READING (THE ENGINE ADDS NOTHING TO IT)")
            if (manifest.executiveSynthesis.isBlank()) {
                appendLine("No consolidated model synthesis paragraph was returned for this run; the four parts below set out only what is anchored in relocated sealed quotations.")
            } else {
                appendLine(manifest.executiveSynthesis)
            }
            appendLine()

            appendLine("1. THE STORY THE RECORD TELLS — CHRONOLOGY AND DOCUMENTED FACTS")
            val storyItems = manifest.findings.filter { it.candidate.entryType != "BACKGROUND_CLAUSE" }
            if (storyItems.isEmpty() && manifest.retainedFlagged.isEmpty()) {
                appendLine("No material story events were relocated in the sealed pages supplied.")
            }
            storyItems.forEach { f ->
                val c = f.candidate
                val pages = listOfNotNull(c.sideA.page, c.sideB?.page).distinct().joinToString(", ") { "PDF page $it" }
                appendLine("- ${c.actorA}${c.actorB?.let { " / $it" }.orEmpty()}: ${c.title} — $pages (${if (f.contextTier == "I") "[I] context / flagged" else if (c.sideB != null) "[D] candidate" else "documentary finding"}; ${f.states.constitutionalState}).")
            }
            appendLine("The single consolidated, deduplicated timeline follows under One chronology below.")
            appendLine()

            appendLine("ONE CHRONOLOGY — SINGLE CONSOLIDATED DEDUPLICATED TIMELINE")
            if (manifest.chronology.isEmpty()) appendLine("No explicit calendar date occurs inside the relocated sealed quotations.")
            manifest.chronology.forEach { entry ->
                appendLine("- ${entry.dateText} | ${entry.actor} | ${entry.documentId} PDF page ${entry.page} | ${entry.constitutionalState}")
                appendLine("  Quote: \"${entry.quote}\"")
            }
            appendLine()

            appendLine("2. WHAT THE DOCUMENTS ACTUALLY SAY — DIRECT QUOTES, ANCHORS AND MATERIAL FINDINGS")
            appendLine("Every anchor field not present in the source is stated as 'Not stated in source'; nothing is filled in by guesswork.")
            val materialFindings = manifest.findings.filter { it.candidate.entryType == "FINDING" && it.contextTier != "I" }
            appendLine("MATERIAL FINDINGS — LIVE OR DECISIVE SINGLE-SOURCE ITEMS (${materialFindings.size})")
            if (materialFindings.isEmpty()) appendLine("None classified separately from paired/context items in this run.")
            materialFindings.forEachIndexed { i, f -> append(fullFindingBlock(f, "[${f.candidate.classification}]", i + 1, docs, false)) }
            appendLine()
            appendLine("[I] CONTEXT AND FLAGGED ENTRIES — KEPT IN THE RECORD, NEVER CUT (${manifest.findings.count { it.contextTier == "I" } + manifest.retainedFlagged.size})")
            val contextItems = manifest.findings.filter { it.contextTier == "I" }
            var contextIndex = 0
            contextItems.forEach { f -> append(contextBlock(f, ++contextIndex, docs, false)) }
            manifest.retainedFlagged.forEach { rf ->
                appendLine("[I] retained flagged entry ${++contextIndex}. ${rf.title}")
                appendLine("Tier: [${rf.tier}] (re-tiered/flagged under §07). Actor: ${rf.actorA}${rf.actorB?.let { " / $it" }.orEmpty()}.")
                appendLine("Cited PDF page(s): ${listOfNotNull(rf.citedPageA, rf.citedPageB).distinct().joinToString(", ")} | Track: ${rf.track}")
                appendLine("Reason retained and flagged: ${rf.reason}")
                appendLine("Unsupported quotation line(s) removed and listed in the rejected or not-found register below (count ${rf.removedLines.size}).")
                appendLine("Constitutional state: $STATUS_PENDING")
                appendLine()
            }
            if (contextItems.isEmpty() && manifest.retainedFlagged.isEmpty()) appendLine("None.")
            appendLine()

            appendLine("3. WHERE THE RECORD CONTRADICTS ITSELF — SIDE-BY-SIDE [D] ENTRIES")
            val verifiedD = manifest.findings.filter {
                it.contextTier != "I" && !it.disclosedSignal && it.candidate.sideB != null && it.candidate.dTestPassed
            }
            appendLine("CONTRADICTION REGISTER — [D] ENTRIES PASSING [D] TEST, ANTITHESIS AND HUMAN REVIEW (${verifiedD.size})")
            if (verifiedD.isEmpty()) appendLine("No two-sided contradiction has yet met all [D], antithesis and human-review requirements.")
            verifiedD.forEachIndexed { i, f -> append(sideBySideBlock(f, i + 1, docs)) }
            appendLine()
            val pendingD = manifest.findings.filter {
                it.candidate.sideB != null && it.candidate.dTestPassed && it.contextTier != "I" && it.disclosedSignal
            }
            appendLine("SIDE-BY-SIDE [D]-TEST PAIRS STILL AWAITING VERIFICATION (SHOWN FOR TRANSPARENCY, NOT PROMOTED TO VERIFIED REGISTER) (${pendingD.size})")
            if (pendingD.isEmpty()) appendLine("None.")
            pendingD.forEachIndexed { i, f -> append(sideBySideBlock(f, i + 1, docs)) }
            appendLine()

            appendLine("4. WHAT THE RECORD DOES NOT SHOW — MISSING DOCUMENTS, UNANSWERED QUESTIONS, GAPS")
            appendLine("Missing documents:")
            if (manifest.missingDocuments.isEmpty()) {
                appendLine("- No specific missing document was named by the AI reading; the record shows only the sealed pages supplied and cannot speak for documents outside the bundle.")
            } else manifest.missingDocuments.forEach { appendLine("- $it") }
            appendLine("Unanswered questions and examination steps:")
            val openQuestions = manifest.findings.filter { it.disclosedSignal }
            if (openQuestions.isEmpty() && manifest.retainedFlagged.isEmpty()) {
                appendLine("- No open verification questions remain on retained items beyond matters reserved to the court.")
            }
            openQuestions.take(200).forEach { f ->
                val detail = when {
                    f.antithesis.verdict != "PASS" -> "Antithesis ${f.antithesis.verdict}: ${f.antithesis.reasons.joinToString(" ")}"
                    f.review == null -> "Independent human review by an identifiable reviewer has not been recorded."
                    else -> "Review status ${f.review.verdict}: ${f.review.reasons.joinToString(" ")}"
                }
                appendLine("- '${f.candidate.title}': $detail")
            }
            manifest.findings.filter { it.candidate.tamperStatus == "INTEGRITY_SIGNAL" }.forEach {
                appendLine("- Integrity signal to examine on the original file ('${it.candidate.title}'): ${it.candidate.tamperSignalNote}")
            }
            appendLine("Extraction limits and coverage gaps:")
            if (manifest.coverageWarnings.isEmpty()) appendLine("- No extraction gaps declared.")
            manifest.coverageWarnings.forEach { appendLine("- $it") }
            appendLine()

            appendLine("BACKGROUND CHARTER OR CONTRACT SCHEDULE — COMPACT TABLE (EVERY ITEM KEPT; NO PER-CLAUSE COURT QUESTIONS)")
            val background = manifest.findings.filter { it.candidate.entryType == "BACKGROUND_CLAUSE" }
            if (background.isEmpty()) appendLine("None classified as background charter or contract clauses in this run.")
            background.forEach { f ->
                val c = f.candidate
                val effect = if (c.propositionVerified) c.contradiction else "${c.title} (clause text anchored; unsupported proposition line removed — see ledger)"
                appendLine("| Clause: ${c.clause.ifBlank { "Not stated in source" }} | ${docs[c.sideA.documentId]?.title} PDF page ${c.sideA.page} | One-line effect: $effect |")
            }
            appendLine()

            appendLine("DUPLICATE MAP — REPEATED PAGE RANGES (ONE TABLE, NO NARRATIVE)")
            val pageHashes = mutableListOf<Triple<String, Int, String>>()
            documents.forEach { doc -> doc.pages.filter { it.text.isNotBlank() }.forEach { p -> pageHashes += Triple(doc.id, p.page, p.textSha512) } }
            val dupGroups = pageHashes.groupBy { it.third }.filterValues { it.size > 1 }
            if (dupGroups.isEmpty()) appendLine("None — no repeated non-blank page texts in the sealed bundle.")
            dupGroups.forEach { (hash, list) ->
                val ranges = list.joinToString(", ") { "${it.first} page ${it.second}" }
                appendLine("| Repeated pages: $ranges | Identical text SHA-512: $hash |")
            }
            appendLine()

            appendLine("TABLES — FINANCIAL RECONCILIATION, MISSING DOCUMENTS, REJECTED OR NOT-FOUND REGISTER")
            appendLine("9a. Financial reconciliation (currency strings relocated byte-for-byte in anchored quotes)")
            val currencyRows = mutableListOf<String>()
            manifest.findings.forEach { f ->
                anchorsOf(f.candidate).forEach { anchor ->
                    currencyPattern.findAll(anchor.sourceText).forEach { m ->
                        currencyRows += "| ${f.candidate.title} | ${m.value.trim()} | PDF page ${anchor.page} (${anchor.matchMethod}) | ${anchor.quoteSha512.take(24)}… |"
                    }
                }
            }
            if (currencyRows.isEmpty()) appendLine("No currency figures occur inside the relocated quotations.") else currencyRows.distinct().forEach { appendLine(it) }
            appendLine("9b. Missing documents register")
            if (manifest.missingDocuments.isEmpty()) appendLine("None named.") else manifest.missingDocuments.forEach { appendLine("- $it") }
            appendLine("9c. Rejected or not-found register — removed or unsupported lines with stage and reason")
            appendLine("Lines listed here were removed as verified anchors/propositions or excluded by a logged rule; they are never presented as verified findings.")
            if (manifest.rejections.isEmpty()) appendLine("None.")
            manifest.rejections.forEachIndexed { index, rejection ->
                appendLine("[${index + 1}] ${rejection.title} (${rejection.candidateId})")
                appendLine("  Stage: ${rejection.stage}")
                if (rejection.citedPages.isNotEmpty()) appendLine("  Cited page(s): ${rejection.citedPages.joinToString()}")
                appendLine("  Reason: ${rejection.reason}")
                rejection.citedQuotes.forEach { appendLine("  Removed or cited line (not verified as an anchor): \"$it\"") }
            }
            appendLine()

            val reportLeads = manifest.findings.flatMap { it.candidate.legalProposals }
                .distinctBy { "${it.citation}|${it.section}|${it.jurisdiction}|${it.authoritativeUrl}" }
            appendLine("STATUTE MAPPING — UNVERIFIED AI LEGAL LEADS (${reportLeads.size})")
            if (reportLeads.isEmpty()) appendLine("None.") else reportLeads.forEach { lead ->
                appendLine("- ${lead.citation} ${lead.section} (${lead.jurisdiction}) ${lead.authoritativeUrl}".trim() +
                    " — UNVERIFIED LEAD ONLY; human verification is required before legal reliance.")
            }
            appendLine()

            appendLine("ENGINE VERIFICATION LEDGER — ANCHOR RELOCATION RESULTS (APPENDIX TABLE)")
            manifest.findings.forEach { f ->
                val c = f.candidate
                listOf(c.sideA to "A", c.sideB to "B").forEach { (anchor, side) ->
                    if (anchor != null) {
                        val pageNote = if (anchor.pageCorrectionNote.isNotBlank()) " — ${anchor.pageCorrectionNote}" else ""
                        appendLine("| ${c.id} Side $side | cited page ${anchor.citedPage} | verified PDF page ${anchor.page} | ${anchor.matchMethod} byte-for-byte | quote SHA-512 ${anchor.quoteSha512}$pageNote |")
                    }
                }
            }
            manifest.retainedFlagged.forEach { rf ->
                appendLine("| ${rf.candidateId} Side A | cited page ${rf.citedPageA} | NOT RELOCATED | unsupported line removed; finding retained and flagged [${rf.tier}] | ${rf.reason} |")
            }
            appendLine()

            appendLine("COVERAGE LEDGER — EXCLUSIONS, IMAGE-ONLY PAGES, DISCLAIMER PAGES AND REJECTED ITEMS (STAGE AND REASON)")
            val exclusions = manifest.rejections.filter { it.stage in setOf("TRACK_SEPARATION", "DEDUPLICATION", "GATE_A") }
            appendLine("Exclusions (${exclusions.size}):")
            exclusions.forEach { appendLine("- ${it.stage} | ${it.title} | ${it.reason}") }
            appendLine("Image-only or blank pages:")
            val blankPages = documents.flatMap { doc -> doc.pages.filter { it.text.isBlank() }.map { "${doc.id} page ${it.page}" } }
            if (blankPages.isEmpty()) appendLine("- None identified among bound page texts.")
            else blankPages.forEach { appendLine("- $it | IMAGE_ONLY_OR_BLANK | No extractable text on sealed page") }
            appendLine("Extraction gaps:")
            val gaps = documents.flatMap { doc -> doc.gaps.map { (if (it.page > 0) "${doc.id} page ${it.page}" else "${doc.id} document") to it.reason } }
            if (gaps.isEmpty()) appendLine("- None declared.") else gaps.forEach { (where, why) -> appendLine("- $where | EXTRACTION_GAP | $why") }
            appendLine("Disclaimer pages:")
            val disclaimerPages = documents.flatMap { doc ->
                doc.pages.filter { it.text.contains("disclaimer", ignoreCase = true) }.map { "${doc.id} page ${it.page}" }
            }
            if (disclaimerPages.isEmpty()) appendLine("- None detected by text scan.") else disclaimerPages.forEach { appendLine("- $it | DISCLAIMER_TEXT | Disclaimer wording present on sealed page; noted for context, not treated as evidence of a claim") }
            appendLine("Rejected and flagged items by stage:")
            val stageGroups = manifest.rejections.groupBy { it.stage }
            if (stageGroups.isEmpty()) appendLine("- None.") else stageGroups.forEach { (stage, list) ->
                appendLine("- $stage | count ${list.size} | ${list.first().reason.take(240)}")
            }
            appendLine()
            appendLine("Constitution v8.0 SHA-512: ${manifest.constitutionSha512}")
            appendLine("Decision trail SHA-512: ${manifest.decisionTrailSha512}")
            appendLine("Ledger SHA-512: ${manifest.ledgerSha512}")
        }.trimEnd() + "\n"
    }

    private fun composeLedger(manifest: RunManifest, documents: List<SealedDocumentInput>): String {
        val docs = documents.associateBy { it.id }
        val allVerified = manifest.findings.isNotEmpty() && manifest.findings.none { it.disclosedSignal }
        return buildString {
            appendHeader(
                manifest,
                if (allVerified) STATUS_VERIFIED else STATUS_PENDING,
                "LEDGER (SEALED COMPLETE RECORD — KEEPS EVERY FINDING, ENTRY AND LINE)"
            )
            appendLine("Hybrid Protocol v2 §09: The Ledger is the complete record. Every finding, every entry and every line is kept here, whatever its tier. Removed unsupported lines are retained below strictly inside the rejection ledger, labelled unverified, never as evidence.")
            appendLine("Release gate note: release authorization is governed by the seven checks and persisted human review record; human review status never deletes an entry here.")
            appendLine()

            appendLine("ALL FINDINGS AND ENTRIES — FULL TEMPLATE WHATEVER TIER (${manifest.findings.size})")
            manifest.findings.forEachIndexed { i, f ->
                append(fullFindingBlock(f, "[tier ${f.contextTier} / ${f.candidate.entryType}]", i + 1, docs, includeRawProposition = true))
            }
            if (manifest.findings.isEmpty()) appendLine("None relocated to candidate anchors.")
            appendLine()

            appendLine("RETAINED FLAGGED FINDINGS — PRIMARY QUOTATION NOT RELOCATED (${manifest.retainedFlagged.size})")
            manifest.retainedFlagged.forEachIndexed { i, rf ->
                appendLine("RF-${i + 1}. ${rf.title} (${rf.candidateId})")
                appendLine("Original classification: ${rf.originalClassification} | Held tier: [${rf.tier}] | Track: ${rf.track}")
                appendLine("Actor(s): ${rf.actorA}${rf.actorB?.let { " / $it" }.orEmpty()}")
                appendLine("Cited page(s): A=${rf.citedPageA}, B=${rf.citedPageB ?: "none"}")
                appendLine("Proposition (AI text as recorded, flagged): ${rf.proposition}")
                appendLine("Reason: ${rf.reason}")
                rf.removedLines.forEach { line -> appendLine("Removed unsupported line (unverified, not an anchor): \"$line\"") }
                appendLine()
            }

            appendLine("EXECUTIVE SYNTHESIS RECORDED FROM MODEL (${if (manifest.executiveSynthesis.isBlank()) "EMPTY" else "PRESENT"})")
            appendLine(manifest.executiveSynthesis.ifBlank { "None returned." })
            appendLine()

            appendLine("MISSING DOCUMENTS (${manifest.missingDocuments.size})")
            if (manifest.missingDocuments.isEmpty()) appendLine("None named.") else manifest.missingDocuments.forEach { appendLine("- $it") }
            appendLine()

            appendLine("FULL REJECTION LEDGER — EVERY REMOVED LINE AND REASON (${manifest.rejections.size})")
            if (manifest.rejections.isEmpty()) appendLine("None.")
            manifest.rejections.forEachIndexed { index, rejection ->
                appendLine("[${index + 1}] ${rejection.title} — ${rejection.candidateId}")
                appendLine("Stage: ${rejection.stage}")
                if (rejection.citedPages.isNotEmpty()) appendLine("Cited page(s): ${rejection.citedPages.joinToString()}")
                rejection.citedQuotes.forEach { appendLine("Removed or cited line (retained here as a ledger record only): \"$it\"") }
                appendLine("Reason: ${rejection.reason}")
                appendLine()
            }

            appendLine("EXTRACTION COVERAGE AND GAPS")
            if (manifest.coverageWarnings.isEmpty()) appendLine("No extraction gaps declared.")
            manifest.coverageWarnings.forEach { appendLine("- $it") }
            appendLine()

            val leads = manifest.findings.flatMap { it.candidate.legalProposals }
                .distinctBy { "${it.citation}|${it.section}|${it.jurisdiction}|${it.authoritativeUrl}" }
            appendLine("STATUTE MAPPING — UNVERIFIED AI LEGAL LEADS (${leads.size})")
            if (leads.isEmpty()) appendLine("None.")
            leads.forEach { lead ->
                appendLine("- ${lead.citation} ${lead.section} (${lead.jurisdiction}) ${lead.authoritativeUrl}".trim() +
                    " — UNVERIFIED LEAD ONLY; human verification is required before legal reliance.")
            }
            appendLine()

            appendLine("PERSISTED DECISION TRAIL — SHA-512 ${manifest.decisionTrailSha512}")
            manifest.decisionTrail.forEach { r ->
                appendLine("- ${r.title} | key ${r.candidateKey} | track ${r.track} | gate A ${r.gateA} | tamper ${r.tamperStatus} | " +
                    "antithesis ${r.antithesisVerdict} (response SHA-512 ${r.antithesisResponseSha512}) | review ${r.reviewVerdict} by ${r.reviewReviewer} at ${r.reviewTimestamp} | " +
                    "consensus ${r.consensus} | constitutional ${r.constitutionalState} | materiality ${r.materialityState}")
            }
            appendLine()
            appendLine("MODEL RESPONSE SHA-512 LEDGER")
            manifest.modelResponseSha512.forEach { appendLine("- $it") }
            appendLine()
            appendLine("SOURCE DOCUMENT AND PAGE-TEXT HASH BINDING")
            documents.forEach { doc ->
                appendLine("- ${doc.id} (${doc.title}) | seal ${doc.sealId} | track ${doc.track} | original SHA-512 ${doc.originalSha512}")
                doc.pages.forEach { p -> appendLine("    page ${p.page}: text SHA-512 ${p.textSha512}") }
            }
            appendLine()
            appendLine("Raw candidate count: ${manifest.rawCandidateCount}; explicitly logged exclusions/merges: ${manifest.excludedCandidateCount}")
        }.trimEnd().let { "$it\n\n$FINAL_LINE" }
    }
}
