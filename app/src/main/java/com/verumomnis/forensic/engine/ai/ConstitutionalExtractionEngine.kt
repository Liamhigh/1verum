package com.verumomnis.forensic.engine.ai

import com.verumomnis.forensic.crypto.Sha512
import java.math.BigInteger
import java.time.Instant
import java.time.format.DateTimeParseException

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
    private const val MAX_WINDOW_CHARS = 3000
    private const val MAX_ANTITHESIS_CONTEXT_CHARS = 1500
    private const val MAX_ANCHOR_CHARS = 1500
    private val verdicts = setOf("PASS", "FAIL", "INSUFFICIENT")
    private val sha512Pattern = Regex("[a-f0-9]{128}")

    fun runExtraction(
        constitution: ConstitutionSnapshot,
        documents: List<SealedDocumentInput>,
        model: ConstitutionalAiModel,
        reviewer: HumanReviewer,
        structuralInspector: StructuralInspector = NoStructuralInspector()
    ): ConstitutionalExtractionResult {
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
                val gate = gateA(raw, docs, request)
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
                findings += Finding(
                    candidate = candidate,
                    antithesis = safeAntithesis,
                    review = review,
                    verification = verification,
                    disclosedSignal = verification.consensus == "DISCLOSED_SIGNAL"
                )
            }
        }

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
            coverageWarnings = warnings
        )
        val prefix = composeReport(preliminaryManifest, documents)
        val checks = releaseChecks(preliminaryManifest, documents, rawCount)
        val authorized = checks.all { it.passed }
        val status = if (authorized && findings.any { !it.disclosedSignal }) STATUS_VERIFIED else STATUS_PENDING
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
        request: ExtractionRequest
    ): GateAResult {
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
            legalProposals = raw.legalProposals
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
            structuralProof = validProof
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
        val exact = allOccurrences(page.text, anchor.quote).map { it to it + anchor.quote.length }
        // Exact source text has priority. Normalisation is only a fallback, never a
        // second competing occurrence of a match already found exactly.
        val matches = if (exact.isNotEmpty()) exact else normalizedOccurrences(page.text, anchor.quote)
        if (matches.size != 1) return null
        val (start, end) = matches.single()
        val source = page.text.substring(start, end)
        return ResolvedAnchor(
            documentId = doc.id,
            page = page.page,
            sourceText = source,
            startOffset = start,
            endOffset = end,
            quoteSha512 = Sha512.hash(source),
            matchMethod = if (exact.isNotEmpty()) "EXACT" else "NORMALIZED_OFFSET_MAP"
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

    private fun normalizedOccurrences(text: String, quote: String): List<Pair<Int, Int>> {
        val normalizedText = normalizeWithMap(text)
        val normalizedQuote = normalizeWithMap(quote).text
        if (normalizedQuote.isBlank()) return emptyList()
        return allOccurrences(normalizedText.text, normalizedQuote).map { start ->
            val end = start + normalizedQuote.length
            val sourceStart = normalizedText.sourceOffsets[start]
            val sourceEnd = normalizedText.sourceOffsets[end - 1] + 1
            sourceStart to sourceEnd
        }.distinct()
    }

    private data class NormalizedText(val text: String, val sourceOffsets: List<Int>)

    private fun normalizeWithMap(source: String): NormalizedText {
        val output = StringBuilder()
        val offsets = mutableListOf<Int>()
        source.forEachIndexed { index, original ->
            val ch = when (original) {
                '\u2018', '\u2019' -> '\''
                '\u201c', '\u201d' -> '"'
                '\u2013', '\u2014' -> '-'
                else -> original
            }
            if (ch.isWhitespace()) {
                if (output.isNotEmpty() && output.last() != ' ') {
                    output.append(' ')
                    offsets += index
                }
            } else {
                output.append(ch.lowercaseChar())
                offsets += index
            }
        }
        while (output.isNotEmpty() && output.last() == ' ') {
            output.deleteCharAt(output.lastIndex)
            offsets.removeAt(offsets.lastIndex)
        }
        return NormalizedText(output.toString(), offsets)
    }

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
            legalReferences = review.legalReferences
        )
    }

    private fun synthesise(attack: AntithesisResult, review: String): TripleVerificationRecord {
        val lanes = listOf("PASS", attack.verdict, review)
        val pass = lanes.count { it == "PASS" }
        val insufficient = lanes.count { it == "INSUFFICIENT" }
        val antithesisCompleted = attack.failure == null && attack.rawResponseSha512.matches(sha512Pattern)
        val consensus = when {
            lanes.any { it == "FAIL" } -> "REJECTED"
            pass == 3 && antithesisCompleted -> "ACCEPTED"
            pass == 2 && insufficient == 1 && antithesisCompleted -> "ACCEPTED"
            else -> "DISCLOSED_SIGNAL"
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

    private fun composeReport(manifest: RunManifest, documents: List<SealedDocumentInput>): String = buildString {
        val docs = documents.associateBy { it.id }
        appendLine("VERUM OMNIS — CONSTITUTIONAL DOCUMENTARY REPORT")
        appendLine("STATUS: ENGINE-ACCEPTED — CONSTITUTIONAL REVIEW PENDING")
        appendLine("Constitution SHA-512: ${manifest.constitutionSha512}")
        appendLine("Sealed corpus SHA-512: ${manifest.corpusSha512}")
        appendLine("Model: ${manifest.modelId}")
        appendLine("Seals establish integrity and sealing time; they do not establish truth or a verdict on a person.")
        appendLine("No vocabulary filter is applied. Source quotations, model attack reasons, and reviewer reasons remain part of the decision trail.")
        appendLine()
        appendLine("DOCUMENTED FINDINGS — PRESENCE IN SEALED BUNDLE VERIFIED (${manifest.findings.count { !it.disclosedSignal }})")
        val released = manifest.findings.filterNot { it.disclosedSignal }
        if (released.isEmpty()) appendLine("No finding survived the complete review protocol.")
        released.forEachIndexed { index, finding -> append(guidedFinding(index + 1, finding, docs)) }
        appendLine()
        appendLine("DISCLOSED SIGNALS — NOT RELEASED AS DOCUMENTARY FINDINGS (${manifest.findings.count { it.disclosedSignal }})")
        manifest.findings.filter { it.disclosedSignal }.forEachIndexed { index, finding ->
            append(guidedFinding(index + 1, finding, docs))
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
        appendLine("MODEL RESPONSE SHA-512 LEDGER")
        manifest.modelResponseSha512.forEach { appendLine("- $it") }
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
        if (sideB == null) {
            appendLine("Person or account anchored to this standalone finding: ${c.actorA}.")
        } else {
            appendLine("People or accounts anchored to this comparison: ${c.actorA} and ${c.actorB}.")
        }
        appendLine("Step 1 — Read ${c.actorA}'s statement in ${docA.title}, sealed page ${c.sideA.page}, seal ${docA.sealId}:")
        appendLine("\"${c.sideA.sourceText}\"")
        appendLine("Quote SHA-512: ${c.sideA.quoteSha512}")
        if (sideB != null) {
            val docB = docs.getValue(sideB.documentId)
            appendLine("Step 2 — Read ${c.actorB}'s statement in ${docB.title}, sealed page ${sideB.page}, seal ${docB.sealId}:")
            appendLine("\"${sideB.sourceText}\"")
            appendLine("Quote SHA-512: ${sideB.quoteSha512}")
            appendLine("Step 3 — Compare the propositions: ${c.contradiction}")
        } else {
            appendLine("Step 2 — Record the material finding without requiring a contradiction: ${c.contradiction}")
        }
        if (c.tamperStatus != "NOT_CLAIMED") appendLine("Structural status: ${c.tamperStatus}")
        appendLine("Step ${if (sideB == null) 3 else 4} — Apply the reviewed local legal reference(s):")
        finding.review?.legalReferences.orEmpty().forEach { law ->
            appendLine("- ${law.citation}, ${law.section} — ${law.jurisdiction}")
            appendLine("  Authoritative source: ${law.authoritativeUrl}")
            appendLine("  Verified by ${law.verifiedBy} at ${law.verifiedAt}")
        }
        if (finding.review?.legalReferences.isNullOrEmpty()) {
            appendLine("- No complete verified legal reference was supplied; release must fail.")
        }
        appendLine("Step ${if (sideB == null) 4 else 5} — Decision trail:")
        appendLine("Thesis: ${finding.verification.thesis} (every supplied anchor relocated in sealed text).")
        appendLine("Antithesis: ${finding.verification.antithesis} — ${finding.antithesis.reasons.joinToString(" ")}")
        appendLine("Independent review: ${finding.review?.verdict ?: "INVALID_OR_MISSING"} — ${finding.review?.reasons?.joinToString(" ").orEmpty()}")
        appendLine("Reviewer: ${finding.review?.reviewer.orEmpty()} | Reviewed at: ${finding.review?.reviewedAt.orEmpty()}")
        appendLine("Synthesis: ${finding.verification.synthesis}. This walks the reader through the evidence; the court decides any verdict on a person.")
        appendLine()
    }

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
        val sealedMembership = manifest.findings.all { finding ->
            anchorsOf(finding.candidate).map { it.documentId }.toSet().all { docId ->
                docs[docId]?.originalSha512 == manifest.sourceDocumentSha512[docId]
            }
        } && anchorResults.all { (expected, relocated) ->
            relocated != null && anchorLocation(expected) == anchorLocation(relocated)
        }
        val noOutsideDocuments = manifest.sourceDocumentSha512.all { (id, hash) ->
            docs[id]?.originalSha512 == hash && Sha512.hash(docs.getValue(id).originalBytes) == hash
        } && manifest.findings.all { finding ->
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
            v.thesis == "PASS" && v.antithesis in verdicts && v.independentReview in verdicts &&
                v.antithesisReasons.any(String::isNotBlank) && attack.failure == null &&
                attack.rawResponseSha512.matches(sha512Pattern) &&
                attack.rawResponseSha512 in manifest.modelResponseSha512 &&
                v.consensus == synthesise(attack, finding.review?.verdict ?: "INSUFFICIENT").consensus
        }
        val corpusMatches = manifest.corpusSha512 == corpusHash(documents) && documents.all {
            Sha512.hash(it.originalBytes) == it.originalSha512 &&
                it.pages.all { page -> Sha512.hash(page.text) == page.textSha512 }
        }
        val reviewsComplete = manifest.findings.all { finding ->
            val review = finding.review ?: return@all false
            review.reviewer.isNotBlank() && strictIso(review.reviewedAt) &&
                review.verdict in verdicts && review.reasons.any(String::isNotBlank)
        }
        val lawsComplete = manifest.findings.all { finding ->
            val laws = finding.review?.legalReferences.orEmpty()
            laws.isNotEmpty() && laws.all { law ->
                law.citation.isNotBlank() && law.section.isNotBlank() && law.jurisdiction.isNotBlank() &&
                    law.authoritativeUrl.startsWith("https://") && law.verifiedBy.isNotBlank() &&
                    strictIso(law.verifiedAt)
            }
        }
        return listOf(
            ReleaseCheck("ALL_FINDINGS_IN_SEALED_BUNDLE", sealedMembership,
                if (sealedMembership) "Every released anchor relocated uniquely." else "An anchor or source hash failed relocation."),
            ReleaseCheck("NO_DOCUMENTS_OUTSIDE_THE_SEAL", noOutsideDocuments,
                if (noOutsideDocuments) "Only hash-bound sealed documents and pages were used." else "An outside or altered source was detected."),
            ReleaseCheck("ZERO_SILENT_DROPS", zeroDrops,
                "Raw candidates $rawCount; findings ${manifest.findings.size}; candidate rejections $candidateRejections."),
            ReleaseCheck("TRIPLE_VERIFICATION_COMPLETE", tripleComplete,
                if (tripleComplete) "Thesis, antithesis, independent review, and computed synthesis are complete." else "A verification lane or reason is incomplete."),
            ReleaseCheck("CORPUS_MATCHES_SEAL", corpusMatches,
                if (corpusMatches) "Original-file and page-text hashes match the run manifest." else "Corpus or page hash mismatch."),
            ReleaseCheck("REVIEW_RECORD_AND_DECISION_TRAIL", reviewsComplete,
                if (reviewsComplete) "Every finding and signal has an identifiable reviewer, strict timestamp, verdict, and reasons." else "Missing or invalid human review record."),
            ReleaseCheck("VERIFIED_LEGAL_REFERENCES", lawsComplete,
                if (lawsComplete) "Every finding has a complete, human-verified local legal reference." else "Missing legal citation, section, jurisdiction, authoritative source, reviewer, or timestamp.")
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
