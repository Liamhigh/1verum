package com.verumomnis.forensic.engine.ai

import com.verumomnis.forensic.crypto.Sha512
import java.math.BigInteger
import java.time.Instant
import java.time.format.DateTimeParseException
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * Fifth Edition hybrid protocol: AI reads sealed text; deterministic controls check
 * every quotation; an identifiable human reviews survivors. No vocabulary filter.
 */
object ConstitutionalExtractionEngine {
    const val EXTRACTION_INSTRUCTION =
        "Extract every material source-anchored finding, including single statements, communications, " +
            "contract provisions, chronology and contradictions. A finding does not require a conflict. " +
            "Anchor every claim to its speaker or account and exact sealed page. State what the documents say; " +
            "leave verdicts on people to courts."
    const val STATUS_PENDING = "ENGINE-ACCEPTED — CONSTITUTIONAL REVIEW PENDING"
    const val STATUS_VERIFIED = "CONSTITUTIONALLY VERIFIED"
    const val STATUS_MATERIAL = "LEGALLY MATERIAL"
    const val MATERIALITY_NOT_ATTESTED = "NOT ATTESTED"
    const val STATUS_ENGINE_ACCEPTED = "ENGINE-ACCEPTED"
    private const val MAX_WINDOW_CHARS = 3000
    private const val MAX_ANTITHESIS_CONTEXT_CHARS = 1500
    private const val MAX_ANCHOR_CHARS = 1500
    private val verdicts = setOf("PASS", "FAIL", "INSUFFICIENT")
    private val sha512Pattern = Regex("[a-f0-9]{128}")
    private val figureTokenPattern = Regex("""\d{2,}""")
    private val pageRefPattern = Regex("""(?i)\b(?:page|pages|p\.?)\s*(\d+)""")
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
            doc.gaps.map { "${doc.id} page ${it.page}: ${it.reason}" }
        }.toMutableList()
        val survivors = mutableListOf<Candidate>()
        val seenPairs = mutableSetOf<String>()
        var rawCount = 0

        // Read every window on its own, then every unordered pair of distinct windows.
        // The pair pass is what lets AI see contradictions across chunk, page and file
        // boundaries instead of merely letting Gate A relocate unseen text afterwards.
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
                if (gate.rejection != null) {
                    rejections += gate.rejection
                    return@candidates
                }
                var candidate = gate.candidate!!
                candidate = gateB(candidate, docs, structuralInspector)
                val pairIdentity = anchorsOf(candidate).map(::anchorLocation)
                    .sorted().joinToString("|")
                if (!seenPairs.add(pairIdentity)) {
                    rejections += raw.rejection("DEDUPLICATION", "Duplicate canonical anchor pair.")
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
            if (verification.consensus == "REJECTED") {
                val failedStage = when {
                    safeAntithesis.verdict == "FAIL" -> "ANTITHESIS"
                    else -> "INDEPENDENT_REVIEW"
                }
                rejections += RejectionRecord(
                    candidateId = candidate.id,
                    title = candidate.title,
                    stage = failedStage,
                    reason = (safeAntithesis.reasons + review?.reasons.orEmpty())
                        .joinToString(" ").ifBlank { "A verification lane rejected the candidate." },
                    citedPages = anchorsOf(candidate).map { it.page },
                    citedQuotes = anchorsOf(candidate).map { it.sourceText }
                )
            } else {
                val verified = verification.consensus == "ACCEPTED"
                val material = review != null && review.legallyMaterial &&
                    review.legalReferences.isNotEmpty() &&
                    review.legalReferences.all(::completeLegalReference)
                val states = FindingStates(
                    engineState = STATUS_ENGINE_ACCEPTED,
                    constitutionalState = if (verified) STATUS_VERIFIED else STATUS_PENDING,
                    materialityState = if (material) STATUS_MATERIAL else MATERIALITY_NOT_ATTESTED
                )
                findings += Finding(
                    candidate = candidate,
                    antithesis = safeAntithesis,
                    review = review,
                    verification = verification,
                    disclosedSignal = !verified,
                    states = states
                )
            }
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
            chronology = buildChronology(findings)
        )
        val prefix = composeReport(preliminaryManifest, documents)
        val checks = releaseChecks(preliminaryManifest, documents, rawCount)
        val authorized = checks.all { it.passed }
        val status = if (authorized && findings.isNotEmpty() && findings.none { it.disclosedSignal }) STATUS_VERIFIED else STATUS_PENDING
        val reasons = checks.filterNot { it.passed }.map { "${it.name}: ${it.detail}" }
        val statusPrefix = prefix.replace("STATUS: $STATUS_PENDING", "STATUS: $status")
        val finalPrefix = statusPrefix + "\nRELEASE CHECKS\n" +
            checks.joinToString("\n") { "${it.name}: ${if (it.passed) "PASS" else "FAIL"} — ${it.detail}" }
        val finalPrefixHash = Sha512.hash(finalPrefix)
        val completeBody = finalPrefix + "\nREPORT PREFIX SHA-512: $finalPrefixHash\n"
        val completeHash = Sha512.hash(completeBody)
        val release = ReleaseAuthorization(
            authorized = authorized,
            checks = checks,
            reportPrefixSha512 = finalPrefixHash,
            completeReportSha512 = completeHash,
            withholdingReasons = reasons
        )
        val manifest = preliminaryManifest.copy(
            reportPrefixSha512 = finalPrefixHash,
            completeReportSha512 = completeHash
        )
        val report = if (authorized) completeBody + "COMPLETE REPORT SHA-512: $completeHash\n" else ""
        return ConstitutionalExtractionResult(
            status = status,
            manifest = manifest,
            releasedReport = report,
            release = release,
            withholdingReasons = reasons
        )
    }

    private data class ExtractionWork(val request: ExtractionRequest, val stage: String)
    private data class GateAResult(val candidate: Candidate?, val rejection: RejectionRecord?)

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
            return GateAResult(
                null,
                raw.rejection("TRACK_SEPARATION", "Candidate track ${raw.track} does not match run track $track.")
            )
        }
        if (raw.id.isBlank() || raw.title.isBlank() || raw.contradiction.isBlank()) {
            return GateAResult(null, raw.rejection("GATE_A", "Missing candidate id, title, or finding proposition."))
        }
        if (raw.classification !in setOf("D", "I", "E")) {
            return GateAResult(null, raw.rejection("GATE_A", "Classification must be D, I, or E."))
        }
        if (request.comparisonWindow != null && raw.sideB == null) {
            return GateAResult(null, raw.rejection(
                "GATE_A", "A paired comparison requires two supplied statements; a standalone finding is not permitted."
            ))
        }
        if (!identified(raw.sideA.actor) || (raw.sideB != null && !identified(raw.sideB.actor))) {
            return GateAResult(null, raw.rejection(
                "GATE_A", "Every supplied statement requires an identified speaker, author, or account."
            ))
        }
        val a = relocate(raw.sideA.anchor, docs) ?: return GateAResult(
            null, raw.rejection("GATE_A", "First quotation was missing, ambiguous, or outside the sealed page.")
        )
        val rawB = raw.sideB
        val b = if (rawB == null) null else relocate(rawB.anchor, docs) ?: return GateAResult(
            null, raw.rejection("GATE_A", "Second quotation was missing, ambiguous, or outside the sealed page.")
        )
        if (!insideSuppliedWindow(a, request) || (b != null && !insideSuppliedWindow(b, request))) {
            return GateAResult(
                null, raw.rejection("GATE_A", "A quotation falls outside the sealed window(s) supplied to the model.")
            )
        }
        if (a.sourceText.length > MAX_ANCHOR_CHARS ||
            (b != null && b.sourceText.length > MAX_ANCHOR_CHARS)
        ) {
            return GateAResult(
                null, raw.rejection("GATE_A", "A quotation exceeds the $MAX_ANCHOR_CHARS-character antithesis budget.")
            )
        }
        if (b != null && anchorLocation(a) == anchorLocation(b)) return GateAResult(
            null, raw.rejection("GATE_A", "A contradiction requires two distinct sealed source occurrences.")
        )
        unrelocatedPropositionClaim(raw, a, b)?.let { claimFailure ->
            return GateAResult(null, raw.rejection("GATE_A", claimFailure))
        }
        return GateAResult(Candidate(
            id = raw.id,
            title = raw.title,
            classification = raw.classification,
            actorA = raw.sideA.actor.trim(),
            actorB = rawB?.actor?.trim(),
            sideA = a,
            sideB = b,
            contradiction = raw.contradiction,
            allegedTampering = raw.allegedTampering,
            legalProposals = raw.legalProposals,
            track = track
        ), null)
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
                it.reasons.any(String::isNotBlank) && it.proofSha512.matches(Regex("[a-f0-9]{128}"))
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

    private fun insideSuppliedWindow(anchor: ResolvedAnchor, request: ExtractionRequest): Boolean {
        val supplied = listOfNotNull(
            request.document to request.window,
            request.comparisonDocument?.let { it to request.comparisonWindow!! }
        )
        return supplied.any { (document, window) ->
            anchor.documentId == document.id && anchor.documentId == window.documentId &&
                anchor.page == window.page && anchor.startOffset >= window.startOffset &&
                anchor.endOffset <= window.endOffset
        }
    }

    private fun relocate(anchor: Anchor, docs: Map<String, SealedDocumentInput>): ResolvedAnchor? {
        if (anchor.quote.isBlank() || anchor.page < 1) return null
        val doc = docs[anchor.documentId] ?: return null
        val page = doc.pages.firstOrNull { it.page == anchor.page } ?: return null
        // Hybrid Protocol + PD4: byte-for-byte only. No silent normalisation, no fallback.
        val exact = allOccurrences(page.text, anchor.quote).map { it to it + anchor.quote.length }
        if (exact.size != 1) return null
        val (start, end) = exact.single()
        val source = page.text.substring(start, end)
        return ResolvedAnchor(
            documentId = doc.id,
            page = page.page,
            sourceText = source,
            startOffset = start,
            endOffset = end,
            quoteSha512 = Sha512.hash(source),
            matchMethod = "EXACT"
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
        return entries.values.sortedBy { it.sortKey }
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
                gateA = "PASS",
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

    private fun composeReport(manifest: RunManifest, documents: List<SealedDocumentInput>): String = buildString {
        appendLine("VERUM OMNIS FORENSIC REPORT — HYBRID PROTOCOL CONSTITUTIONAL RECORD")
        appendLine("STATUS: $STATUS_PENDING")
        appendLine("Constitution: v${manifest.constitutionVersion} (sealed) — SHA-512 ${manifest.constitutionSha512}")
        appendLine("LEGAL TRACK: ${manifest.track} — civil and criminal tracks stay separate; no content is borrowed across tracks.")
        appendLine("Sealed corpus SHA-512: ${manifest.corpusSha512}")
        appendLine("Seal IDs: ${manifest.sourceSealIds.values.distinct().joinToString(", ")}")
        appendLine("On-device AI provenance ID: ${manifest.modelId}")
        appendLine("Seals establish integrity and sealing time; they do not establish truth or a verdict on a person.")
        appendLine("No court has endorsed, validated, or approved the platform, the Constitution, or the method.")
        appendLine("Three states are reported separately on every item: engine-accepted, constitutionally verified, legally material.")
        appendLine("Constitutionally verified: ${manifest.findings.count { !it.disclosedSignal }} | " +
            "Awaiting constitutional review: ${manifest.findings.count { it.disclosedSignal }} | " +
            "Legally material: ${manifest.findings.count { it.states.materialityState == STATUS_MATERIAL }}")
        appendLine()
        appendLine("CONSTITUTIONALLY VERIFIED — DOCUMENTED FINDINGS — PRESENCE IN SEALED BUNDLE VERIFIED (${manifest.findings.count { !it.disclosedSignal }})")
        val released = manifest.findings.filterNot { it.disclosedSignal }
        if (released.isEmpty()) appendLine("No finding has completed constitutional verification.")
        released.forEachIndexed { index, finding -> append(guidedFinding(index + 1, finding, documents.associateBy { it.id })) }
        appendLine()
        appendLine("$STATUS_PENDING — DISCLOSED SIGNALS — NOT RELEASED AS VERIFIED FINDINGS (${manifest.findings.count { it.disclosedSignal }})")
        manifest.findings.filter { it.disclosedSignal }.forEachIndexed { index, finding ->
            append(guidedFinding(index + 1, finding, documents.associateBy { it.id }))
        }
        appendLine()
        appendLine("CHRONOLOGY — DATES RELOCATED IN SEALED QUOTATIONS (${manifest.chronology.size})")
        if (manifest.chronology.isEmpty()) appendLine("No explicit calendar date occurs inside the anchored quotations.")
        manifest.chronology.forEach { entry ->
            appendLine("- ${entry.dateText} | ${entry.actor} | ${entry.documentId} sealed page ${entry.page} | ${entry.constitutionalState}")
            appendLine("  Quote: \"${entry.quote}\"")
            appendLine("  Quote SHA-512: ${entry.quoteSha512}")
        }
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
        appendLine("NOT FOUND, REJECTED, OR NOT READ (${manifest.rejections.size})")
        if (manifest.rejections.isEmpty()) appendLine("None.")
        manifest.rejections.forEachIndexed { index, rejection ->
            appendLine("[${index + 1}] ${rejection.title} — ${rejection.candidateId}")
            appendLine("Stage: ${rejection.stage}")
            if (rejection.citedPages.isNotEmpty()) appendLine("Cited page(s): ${rejection.citedPages.joinToString()}")
            rejection.citedQuotes.forEach { appendLine("Cited quote: \"$it\"") }
            appendLine("Reason: ${rejection.reason}")
            appendLine()
        }
        appendLine("EXTRACTION COVERAGE AND GAPS")
        if (manifest.coverageWarnings.isEmpty()) appendLine("No extraction gaps declared.")
        manifest.coverageWarnings.forEach { appendLine("- $it") }
        appendLine()
        appendLine("PERSISTED DECISION TRAIL — SHA-512 ${manifest.decisionTrailSha512}")
        manifest.decisionTrail.forEach { r ->
            appendLine("- ${r.title} | track ${r.track} | Gate A ${r.gateA} | tamper ${r.tamperStatus} | " +
                "antithesis ${r.antithesisVerdict} | review ${r.reviewVerdict} | consensus ${r.consensus} | " +
                "constitutional ${r.constitutionalState} | materiality ${r.materialityState}")
        }
        appendLine()
        appendLine("MODEL RESPONSE SHA-512 LEDGER")
        manifest.modelResponseSha512.forEach { appendLine("- $it") }
        appendLine()
        appendLine("The verdict on any named person is for the court.")
        appendLine("These findings are sealed under SHA-512. They cannot be changed.")
    }

    private fun guidedFinding(
        number: Int,
        finding: Finding,
        docs: Map<String, SealedDocumentInput>
    ): String = buildString {
        val c = finding.candidate
        val docA = docs.getValue(c.sideA.documentId)
        val sideB = c.sideB
        appendLine("[${c.classification}] $number. ${c.title}")
        appendLine("Engine state: ${finding.states.engineState} (Gate A byte-for-byte relocation passed).")
        appendLine("Constitutional state: ${finding.states.constitutionalState}")
        appendLine("Materiality state: ${finding.states.materialityState}")
        appendLine("Legal track: ${c.track}.")
        if (sideB == null) {
            appendLine("Person or account anchored to this standalone finding: ${c.actorA}.")
        } else {
            appendLine("People or accounts anchored to this comparison: ${c.actorA} and ${c.actorB}.")
        }
        appendLine("Step 1 — Statement A in ${docA.title}, sealed page ${c.sideA.page}, seal ${docA.sealId}:")
        appendLine("\"${c.sideA.sourceText}\"")
        appendLine("Quote SHA-512: ${c.sideA.quoteSha512}")
        if (sideB != null) {
            val docB = docs.getValue(sideB.documentId)
            appendLine("Step 2 — Statement B in ${docB.title}, sealed page ${sideB.page}, seal ${docB.sealId}:")
            appendLine("\"${sideB.sourceText}\"")
            appendLine("Quote SHA-512: ${sideB.quoteSha512}")
            appendLine("Step 3 — Documented conflict: ${c.contradiction}")
        } else {
            appendLine("Step 2 — Record the material finding without requiring a contradiction: ${c.contradiction}")
        }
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
        appendLine("Step ${if (sideB == null) 3 else 4} — Reviewed legal references:")
        if (laws.isEmpty()) {
            appendLine("- No human-verified statutory reference is attested for this item.")
        } else {
            laws.forEach { law ->
                appendLine("- ${law.citation}, ${law.section} — ${law.jurisdiction}")
                appendLine("  Authoritative source: ${law.authoritativeUrl}")
                appendLine("  Verified by ${law.verifiedBy} at ${law.verifiedAt}")
            }
        }
        appendLine("Step ${if (sideB == null) 4 else 5} — Decision trail:")
        appendLine("Thesis: ${finding.verification.thesis} (every anchor relocated byte-for-byte in sealed text).")
        appendLine("Antithesis: ${finding.verification.antithesis} — ${finding.antithesis.reasons.joinToString(" ")}")
        appendLine("Independent review: ${finding.review?.verdict ?: "MISSING_OR_INVALID"} — ${finding.review?.reasons?.joinToString(" ").orEmpty()}")
        appendLine("Reviewer: ${finding.review?.reviewer.orEmpty()} | Reviewed at: ${finding.review?.reviewedAt.orEmpty()}")
        appendLine("Synthesis: ${finding.verification.synthesis}. Findings are stated as fact within the sealed documentary record. The verdict on any named person is for the court.")
        appendLine()
    }

    private fun releaseChecks(
        manifest: RunManifest,
        documents: List<SealedDocumentInput>,
        rawCount: Int
    ): List<ReleaseCheck> {
        val docs = documents.associateBy { it.id }
        val verifiedFindings = manifest.findings.filterNot { it.disclosedSignal }
        val anchorResults = verifiedFindings.flatMap { finding ->
            anchorsOf(finding.candidate).map { anchor ->
                anchor to relocate(Anchor(anchor.documentId, anchor.page, anchor.sourceText), docs)
            }
        }
        val sealedMembership = anchorResults.all { (expected, relocated) ->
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
            }
        val candidateRejections = manifest.rejections.count {
            it.stage !in setOf("MODEL_EXTRACTION", "MODEL_COMPARISON")
        }
        val zeroDrops = rawCount == manifest.rawCandidateCount &&
            rawCount == manifest.findings.size + candidateRejections
        val tripleComplete = manifest.findings.all { finding ->
            val v = finding.verification
            val attack = finding.antithesis
            val baseValid = v.thesis == "PASS" && v.antithesis in verdicts && v.independentReview in verdicts &&
                v.antithesisReasons.any(String::isNotBlank) && attack.failure == null &&
                attack.rawResponseSha512.matches(sha512Pattern) &&
                attack.rawResponseSha512 in manifest.modelResponseSha512 &&
                v.consensus == synthesise(attack, finding.review?.verdict ?: "INSUFFICIENT").consensus &&
                finding.states.constitutionalState == (if (finding.disclosedSignal) STATUS_PENDING else STATUS_VERIFIED) &&
                finding.states.engineState == STATUS_ENGINE_ACCEPTED
            if (!baseValid) false
            else if (finding.disclosedSignal) v.consensus in setOf("PENDING", "DISCLOSED_SIGNAL")
            else v.consensus == "ACCEPTED" && v.antithesis == "PASS" && v.independentReview == "PASS"
        }
        val corpusMatches = manifest.corpusSha512 == corpusHash(documents) && documents.all {
            Sha512.hash(it.originalBytes) == it.originalSha512 &&
                it.pages.all { page -> Sha512.hash(page.text) == page.textSha512 }
        }
        val reviewsComplete = manifest.findings.all { finding ->
            val review = finding.review ?: return@all false
            review.reviewer.isNotBlank() && strictIso(review.reviewedAt) &&
                review.verdict in verdicts && review.reasons.any(String::isNotBlank) &&
                (finding.disclosedSignal || review.verdict == "PASS")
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
                finding.review?.legallyMaterial != true || laws.isEmpty() || !laws.all(::completeLegalReference)
            }
        }
        return listOf(
            ReleaseCheck("ALL_FINDINGS_IN_SEALED_BUNDLE", sealedMembership,
                if (sealedMembership) "Every constitutionally verified anchor relocated byte-for-byte." else "A verified anchor failed byte-for-byte relocation."),
            ReleaseCheck("NO_DOCUMENTS_OUTSIDE_THE_SEAL", noOutsideDocuments,
                if (noOutsideDocuments) "Only hash-bound sealed documents, page texts and the selected legal track were used." else "An outside source, altered hash, seal mismatch, or cross-track item was detected."),
            ReleaseCheck("ZERO_SILENT_DROPS", zeroDrops,
                "Raw candidates $rawCount; review outcomes ${manifest.findings.size}; candidate rejections $candidateRejections."),
            ReleaseCheck("TRIPLE_VERIFICATION_COMPLETE", tripleComplete,
                if (tripleComplete) "Verified items have thesis, antithesis and human PASS; pending items stay pending." else "A verification lane is incomplete or a pending item was promoted."),
            ReleaseCheck("CORPUS_MATCHES_SEAL", corpusMatches,
                if (corpusMatches) "Original-file and page-text hashes match the run manifest." else "Corpus or page hash mismatch."),
            ReleaseCheck("REVIEW_RECORD_AND_DECISION_TRAIL", reviewsComplete,
                if (reviewsComplete) "The review record and decision trail are complete and hash-consistent." else "Missing review record or inconsistent decision trail."),
            ReleaseCheck("VERIFIED_LEGAL_REFERENCES", lawsComplete,
                if (lawsComplete) "Every item attested as LEGALLY MATERIAL has complete human-verified legal references." else "Legal materiality was attested without complete verified legal references.")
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

    /** Exact minor-unit arithmetic: >1,000 major units AND >1% of the average. */
    fun financialDifferenceExceedsThreshold(leftMinor: BigInteger, rightMinor: BigInteger): Boolean {
        require(leftMinor >= BigInteger.ZERO && rightMinor >= BigInteger.ZERO) { "Amounts cannot be negative." }
        val difference = leftMinor.subtract(rightMinor).abs()
        val sum = leftMinor.add(rightMinor)
        return difference > BigInteger.valueOf(100_000) &&
            difference.multiply(BigInteger.valueOf(200)) > sum
    }
}
