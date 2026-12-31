package com.verumomnis.forensic

import com.verumomnis.forensic.crypto.Sha512
import com.verumomnis.forensic.engine.ai.*
import com.verumomnis.forensic.llm.Gemma3Runtime
import org.junit.Assert.*
import org.junit.Test
import java.math.BigInteger
import java.time.Instant

class ConstitutionalExtractionEngineTest {
    private val now = "2026-12-21T00:00:00Z"
    private val quoteA = "Alice: Payment was made in full."
    private val quoteB = "Bob: No payment was made."
    private val source = "$quoteA\n$quoteB"
    private val constitutionText = "Test Constitution: evidence before narrative."
    private val constitution = ConstitutionSnapshot("test", constitutionText, Sha512.hash(constitutionText))

    private fun document(text: String = source): SealedDocumentInput {
        val bytes = text.toByteArray(Charsets.UTF_8)
        return SealedDocumentInput(
            id = "DOC1", title = "sealed.txt", sealId = "TEST-SEAL",
            originalSha512 = Sha512.hash(bytes),
            pages = listOf(SealedPageText(1, text, Sha512.hash(text))),
            originalBytes = bytes
        )
    }

    private fun multiPageDocument(id: String, pages: List<String>): SealedDocumentInput {
        val bytes = pages.joinToString("\n---PAGE---\n").toByteArray(Charsets.UTF_8)
        return SealedDocumentInput(
            id = id, title = "$id.txt", sealId = "SEAL-$id",
            originalSha512 = Sha512.hash(bytes),
            pages = pages.mapIndexed { index, text ->
                SealedPageText(index + 1, text, Sha512.hash(text))
            },
            originalBytes = bytes
        )
    }

    private fun candidate(
        id: String = "C1",
        textA: String = quoteA,
        textB: String = quoteB,
        actorA: String = "Alice",
        actorB: String = "Bob",
        tampering: AllegedTampering? = null
    ) = RawCandidate(
        id = id, title = "Payment contradiction", classification = "D",
        sideA = RawSide(actorA, Anchor("DOC1", 1, textA)),
        sideB = RawSide(actorB, Anchor("DOC1", if (textB == quoteB) 2 else 1, textB)),
        contradiction = "These cannot both be true because Alice states payment was made and Bob states no payment was made.",
        allegedTampering = tampering
    )

    private fun standaloneCandidate(
        id: String = "S1",
        text: String = "[12/12/2026, 10:15:30] Liam: I will pay R50,000 tomorrow.",
        actor: String = "Liam"
    ) = RawCandidate(
        id = id,
        title = "Payment commitment in WhatsApp message",
        classification = "D",
        sideA = RawSide(actor, Anchor("DOC1", 1, text)),
        sideB = null,
        contradiction = "The account identified as Liam made a dated commitment to pay R50,000."
    )

    private class FakeModel(
        private val raw: List<RawCandidate>,
        private val attack: AntithesisResult = AntithesisResult("PASS", listOf("No reconciliation found."), "a".repeat(128)),
        private val comparisonRaw: List<RawCandidate> = emptyList()
    ) : ConstitutionalAiModel {
        override val modelId = "test-model"
        val requests = mutableListOf<ExtractionRequest>()
        val attackRequests = mutableListOf<ExtractionRequest>()
        override fun extract(request: ExtractionRequest): ModelExtractionBatch {
            requests += request
            val candidates = if (request.comparisonWindow == null) raw else comparisonRaw
            return ModelExtractionBatch(candidates, "e".repeat(128))
        }
        override fun attack(candidate: Candidate, request: ExtractionRequest): AntithesisResult {
            attackRequests += request
            return attack
        }
    }

    private val law = VerifiedLegalReference(
        citation = "Test Act 1 of 2026",
        section = "section 2",
        jurisdiction = "ZA",
        authoritativeUrl = "https://example.gov.za/test-act",
        verifiedBy = "Reviewer",
        verifiedAt = now
    )

    private fun review(
        verdict: String = "PASS",
        reasons: List<String> = listOf("Both quotations and the attribution checked against the source."),
        laws: List<VerifiedLegalReference> = listOf(law),
        material: Boolean = laws.isNotEmpty()
    ) = ReviewResult(verdict, reasons, "Reviewer", now, laws, legallyMaterial = material)

    private class FakeReviewer(private val result: ReviewResult) : HumanReviewer {
        override fun review(candidate: Candidate): ReviewResult = result
    }

    private fun run(
        raw: List<RawCandidate> = listOf(candidate()),
        document: SealedDocumentInput = multiPageDocument("DOC1", listOf(quoteA, quoteB)),
        attack: AntithesisResult = AntithesisResult("PASS", listOf("No reconciliation found."), "a".repeat(128)),
        review: ReviewResult = this.review(),
        inspector: StructuralInspector = NoStructuralInspector()
    ) = ConstitutionalExtractionEngine.runExtraction(
        constitution, listOf(document), FakeModel(raw, attack), FakeReviewer(review), inspector
    )

    @Test
    fun acceptedFinding_hasGuidedNarrativeSeparateHashesAndSevenChecks() {
        val twoPage = multiPageDocument("DOC1", listOf(quoteA, quoteB))
        val crossPage = candidate().copy(sideB = RawSide("Bob", Anchor("DOC1", 2, quoteB)))
        val result = run(raw = listOf(crossPage), document = twoPage)
        assertTrue(result.release.authorized)
        assertEquals(ConstitutionalExtractionEngine.STATUS_VERIFIED, result.status)
        assertEquals(7, result.release.checks.size)
        assertFalse(result.release.checks.any { it.name == "BREATHALYZER_LANGUAGE" })
        assertNotEquals(result.release.reportPrefixSha512, result.release.completeReportSha512)
        assertEquals(4, result.manifest.modelResponseSha512.size)
        with(result.releasedReport) {
            assertContains(this, "CONTRADICTION REGISTER")
            assertContains(this, "R-01 [D] — Payment contradiction")
            assertContains(this, "Alice")
            assertContains(this, "Bob")
            assertTrue(lines().any { it.trim() == "PDF page: 1" })
            assertContains(this, "These cannot both be true because")
            assertEquals(com.verumomnis.forensic.engine.ai.ConstitutionalExtractionEngine.FINAL_LINE, trim().lines().last())
        }
        assertTrue(result.ledgerReport.contains("Test Act 1 of 2026, section 2"))
        assertTrue(result.ledgerReport.contains("Step 5 — Decision trail"))
        assertEquals(Sha512.hash(result.releasedReport), result.release.completeReportSha512)
        assertEquals(Sha512.hash(result.ledgerReport), result.manifest.ledgerSha512)
    }

    @Test
    fun samePagePairing_ofTwoSeparatePassages_mayBeAContradictionPerStandardV2() {
        // Standard v2.0 section 21: two separate passages of one page may count (founder ruling, 31 December 2026).
        val samePageCandidate = candidate().copy(sideB = RawSide("Bob", Anchor("DOC1", 1, quoteB)))
        val r = run(raw = listOf(samePageCandidate), document = document())
        assertEquals(1, r.manifest.findings.size)
        val f = r.manifest.findings.single()
        assertEquals("D", f.contextTier)
        assertEquals("R", f.placement)
        assertContains(r.releasedReport, "R-01 [D]")
        assertEquals(ConstitutionalExtractionEngine.FINAL_LINE, r.releasedReport.lines().last())
        assertEquals(ConstitutionalExtractionEngine.STATUS_LINE, r.releasedReport.lines().first())
    }

    @Test
    fun standaloneStatement_isAcceptedWithoutContradictionAndUsesOneContext() {
        val raw = standaloneCandidate()
        val model = FakeModel(listOf(raw))
        val result = ConstitutionalExtractionEngine.runExtraction(
            constitution,
            listOf(document(raw.sideA.anchor.quote)),
            model,
            FakeReviewer(review())
        )

        assertTrue(result.release.authorized)
        val finding = result.manifest.findings.single().candidate
        assertNull(finding.sideB)
        assertNull(finding.actorB)
        assertEquals("Liam", finding.actorA)
        assertEquals(1, model.attackRequests.size)
        assertNull(model.attackRequests.single().comparisonWindow)
        with(result.releasedReport) {
            assertContains(this, "standalone finding")
            assertContains(this, "Payment commitment in WhatsApp message")
            assertContains(this, raw.sideA.anchor.quote)
            assertContains(this, "Record the material finding without requiring a contradiction")
            assertFalse(this.contains("Compare the propositions"))
        }
    }

    @Test
    fun standaloneStatement_onOtherPageOfSealedBundle_isKeptWithCorrectPageNoted() {
        val text = standaloneCandidate().sideA.anchor.quote
        val doc = multiPageDocument("DOC1", listOf("unrelated first page", text))
        val raw = standaloneCandidate()
        val model = FakeModel(listOf(raw))
        val result = ConstitutionalExtractionEngine.runExtraction(
            constitution, listOf(doc), model, FakeReviewer(review())
        )

        assertEquals(1, result.manifest.findings.size)
        val anchor = result.manifest.findings.single().candidate.sideA
        assertEquals(2, anchor.page)
        assertEquals(1, anchor.citedPage)
        assertEquals("EXACT_OTHER_PAGE", anchor.matchMethod)
        assertContains(anchor.pageCorrectionNote, "PDF page 2")
        assertTrue(model.attackRequests.isNotEmpty())
    }

    @Test
    fun standaloneStatement_stillRequiresIdentifiedAccount() {
        val raw = standaloneCandidate(actor = "unknown")
        val result = run(raw = listOf(raw), document = document(raw.sideA.anchor.quote))

        assertTrue(result.manifest.findings.isEmpty())
        assertContains(result.manifest.rejections.single().reason, "identified speaker, author, or account")
    }

    @Test
    fun comparisonPass_cannotDowngradeStandaloneCandidateByOmittingSideB() {
        val raw = standaloneCandidate()
        val doc = multiPageDocument("DOC1", listOf(raw.sideA.anchor.quote, "A second sealed page"))
        val model = FakeModel(emptyList(), comparisonRaw = listOf(raw))
        val result = ConstitutionalExtractionEngine.runExtraction(
            constitution, listOf(doc), model, FakeReviewer(review())
        )

        assertTrue(result.manifest.findings.isEmpty())
        val rejection = result.manifest.rejections.single()
        assertEquals("GATE_A", rejection.stage)
        assertContains(rejection.reason, "paired comparison requires two supplied statements")
        assertTrue(model.attackRequests.isEmpty())
    }

    @Test
    fun crossPageContradiction_isReadByComparisonPass() {
        val doc = multiPageDocument("DOC1", listOf(quoteA, quoteB))
        val raw = candidate().copy(sideB = RawSide("Bob", Anchor("DOC1", 2, quoteB)))
        val model = FakeModel(emptyList(), comparisonRaw = listOf(raw))
        val result = ConstitutionalExtractionEngine.runExtraction(
            constitution, listOf(doc), model, FakeReviewer(review())
        )
        assertTrue(result.release.authorized)
        assertEquals(2, result.manifest.findings.single().candidate.sideB!!.page)
        assertEquals(3, model.requests.size) // two single-page reads plus their comparison
        assertEquals(1, model.requests.count { it.comparisonWindow != null })
    }

    @Test
    fun crossDocumentContradiction_andAntithesisReceiveBothSealedContexts() {
        val first = multiPageDocument("DOC1", listOf("left-only-context\n$quoteA"))
        val second = multiPageDocument("DOC2", listOf("right-only-context\n$quoteB"))
        val raw = candidate().copy(sideB = RawSide("Bob", Anchor("DOC2", 1, quoteB)))
        val model = FakeModel(emptyList(), comparisonRaw = listOf(raw))
        val result = ConstitutionalExtractionEngine.runExtraction(
            constitution, listOf(first, second), model, FakeReviewer(review())
        )
        assertTrue(result.release.authorized)
        assertEquals("DOC2", result.manifest.findings.single().candidate.sideB!!.documentId)
        val attack = model.attackRequests.single()
        assertContains(attack.window.text, "left-only-context")
        assertContains(attack.comparisonWindow!!.text, "right-only-context")
        assertEquals("DOC2", attack.comparisonDocument!!.id)
    }

    @Test
    fun failedAntithesis_neverBecomesAcceptedOrAuthorized() {
        val result = run(
            attack = AntithesisResult(
                "PASS", listOf("Transport claimed success"), "a".repeat(128), "MODEL_CALL_FAILED"
            )
        )
        assertFalse(result.release.authorized)
        assertTrue(result.manifest.findings.single().disclosedSignal)
        assertEquals("DISCLOSED_SIGNAL", result.manifest.findings.single().verification.consensus)
        assertTrue(result.withholdingReasons.any { it.startsWith("TRIPLE_VERIFICATION_COMPLETE") })
    }

    @Test
    fun sameResolvedOccurrenceOnBothSides_dropsRepeatedPairLineKeepsFinding() {
        val result = run(raw = listOf(candidate(textB = quoteA, actorB = "Alice")))
        assertEquals(1, result.manifest.findings.size)
        val finding = result.manifest.findings.single()
        assertNull(finding.candidate.sideB)
        assertEquals("I", finding.contextTier)
        assertContains(finding.contextReason, "identical sealed occurrence")
        assertTrue(result.manifest.rejections.any { it.stage == "GATE_A_UNSUPPORTED_LINE" && it.reason.contains("identical sealed occurrence") })
        assertFalse(result.release.authorized)
    }

    @Test
    fun identicalWordingAtDifferentPages_isNotDeduplicated() {
        val doc = multiPageDocument("DOC1", listOf(source, source))
        val pageTwo = candidate(id = "C2").copy(
            sideA = RawSide("Alice", Anchor("DOC1", 2, quoteA)),
            sideB = RawSide("Bob", Anchor("DOC1", 2, quoteB))
        )
        val model = FakeModel(listOf(candidate(), pageTwo))
        val result = ConstitutionalExtractionEngine.runExtraction(
            constitution, listOf(doc), model, FakeReviewer(review())
        )
        assertEquals(setOf(1, 2), result.manifest.findings.map { it.candidate.sideA.page }.toSet())
        assertEquals(2, result.manifest.findings.size)
        assertEquals(2, result.manifest.rejections.count { it.stage == "DEDUPLICATION" })
        assertTrue(result.release.checks.first { it.name == "ZERO_SILENT_DROPS" }.passed)
    }

    @Test
    fun quoteOnCitedSealedPage_isVerifiedAgainstSealedSourceAndDeduplicated() {
        val doc = multiPageDocument("DOC1", listOf(quoteA, quoteB))
        val raw = candidate().copy(sideB = RawSide("Bob", Anchor("DOC1", 2, quoteB)))
        val model = FakeModel(listOf(raw))
        val result = ConstitutionalExtractionEngine.runExtraction(
            constitution, listOf(doc), model, FakeReviewer(review())
        )
        assertEquals(1, result.manifest.findings.size)
        assertEquals(2, result.manifest.findings.single().candidate.sideB!!.page)
        assertTrue(result.manifest.rejections.all { it.stage == "DEDUPLICATION" })
        assertTrue(result.manifest.rejections.all { it.reason.isNotBlank() })
    }

    @Test
    fun overLimitAnchor_isRetainedWithBoundedContext() {
        val longQuote = "Alice: " + "x".repeat(1501)
        val raw = candidate(textA = longQuote)
        val model = FakeModel(listOf(raw))
        val result = ConstitutionalExtractionEngine.runExtraction(
            constitution, listOf(document("$longQuote\n$quoteB")), model, FakeReviewer(review())
        )
        assertEquals(1, result.manifest.findings.size)
        assertEquals(longQuote, result.manifest.findings.single().candidate.sideA.sourceText)
        assertTrue(model.attackRequests.isNotEmpty())
        assertTrue(model.attackRequests.all { it.comparisonWindow!!.text.length <= 1500 })
    }

    @Test
    fun antithesisPromptSources_stayWithinBoundedAuthenticatedContexts() {
        val longQuote = "Alice: " + "x".repeat(1400)
        val padding = "surrounding context ".repeat(20)
        val text = "$padding$longQuote\n$quoteB$padding"
        val raw = candidate(textA = longQuote).copy(sideB = RawSide("Bob", Anchor("DOC1", 2, quoteB)))
        val model = FakeModel(listOf(raw))
        val result = ConstitutionalExtractionEngine.runExtraction(
            constitution, listOf(multiPageDocument("DOC1", listOf("$padding$longQuote", "${quoteB}$padding"))), model, FakeReviewer(review())
        )
        assertTrue(result.release.authorized)
        val attack = model.attackRequests.single()
        assertTrue(attack.window.text.length <= 1500)
        assertTrue(attack.comparisonWindow!!.text.length <= 1500)
        assertContains(attack.window.text, longQuote)
        assertContains(attack.comparisonWindow!!.text, quoteB)
    }

    @Test
    fun exactMatchWinsBeforeNormalizedFallback() {
        val alteredA = "Alice: Payment was made in full."
        val repeatedNormalized = "Alice: payment   was made in full."
        val text = "$alteredA\n$repeatedNormalized\n$quoteB"
        val result = run(document = document(text))
        assertEquals(1, result.manifest.findings.size)
        assertEquals("EXACT", result.manifest.findings.single().candidate.sideA.matchMethod)
    }

    @Test
    fun nonByteExactQuote_lineRemovedFindingRetainedFlaggedAndLogged() {
        val curly = "Alice: “Payment was   made in full.”"
        val normalized = "payment was made in full."
        val text = "$curly\n$quoteB"
        val raw = candidate(textA = normalized)
        val result = run(raw = listOf(raw), document = document(text))
        assertTrue(result.manifest.findings.isEmpty())
        assertEquals(1, result.manifest.retainedFlagged.size)
        val rej = result.manifest.rejections.single { it.stage == "GATE_A_UNSUPPORTED_LINE" }
        assertEquals(listOf(normalized, quoteB), rej.citedQuotes)
        assertTrue(result.ledgerReport.contains(normalized))
        assertFalse(result.release.authorized)
    }

    @Test
    fun repeatedExactQuote_isHeldAmbiguousInRetainedFlaggedNeverDeleted() {
        val text = "$quoteA\n$quoteA\n$quoteB"
        val result = run(document = document(text))
        assertTrue(result.manifest.findings.isEmpty())
        assertEquals(1, result.manifest.retainedFlagged.size)
        val rej = result.manifest.rejections.single { it.stage == "GATE_A_UNSUPPORTED_LINE" }
        assertEquals(2, rej.citedQuotes.size)
        assertTrue(result.ledgerReport.contains(quoteA))
    }

    @Test
    fun blankReviewerReasons_closesReleaseGateButKeepsReportAndFindingReadable() {
        val result = run(review = review(reasons = listOf(" ")))
        assertFalse(result.release.authorized)
        assertTrue(result.releasedReport.isNotBlank())
        assertTrue(result.ledgerReport.isNotBlank())
        assertEquals(1, result.manifest.findings.size)
        assertTrue(result.releasedReport.contains(ConstitutionalExtractionEngine.STATUS_PENDING_REPORT_LABEL))
        assertFalse(result.releasedReport.contains("pending", ignoreCase = true))
        assertTrue(result.withholdingReasons.any { it.startsWith("REVIEW_RECORD_AND_DECISION_TRAIL") })
        assertFalse(result.release.checks.any { it.name == "BREATHALYZER_LANGUAGE" })
    }

    @Test
    fun directWordsAreNotVocabularyPoliced() {
        val result = run(review = review(reasons = listOf("The words fraud and crime in this reason are retained for court review.")))
        assertTrue(result.release.authorized)
        assertContains(result.releasedReport, "fraud and crime")
    }

    @Test
    fun missingVerifiedLaw_whenMaterialityAttested_withholdsRelease() {
        val result = run(review = review(laws = emptyList(), material = true))
        assertFalse(result.release.authorized)
        assertTrue(result.withholdingReasons.any { it.startsWith("VERIFIED_LEGAL_REFERENCES") })
    }

    @Test
    fun verifiedFindingWithoutStatute_remainsConstitutionallyVerifiedButNotMaterial() {
        val result = run(review = review(laws = emptyList(), material = false))
        assertTrue(result.release.authorized)
        val finding = result.manifest.findings.single()
        assertEquals(ConstitutionalExtractionEngine.STATUS_VERIFIED, finding.states.constitutionalState)
        assertEquals(ConstitutionalExtractionEngine.MATERIALITY_NOT_ATTESTED, finding.states.materialityState)
        assertEquals("ENGINE-ACCEPTED", finding.states.engineState)
    }

    @Test
    fun anyFailFlagsAndRetainsCandidateWithReason_neverDeletes() {
        val result = run(review = review(verdict = "FAIL", reasons = listOf("The surrounding paragraph reconciles the statements.")))
        assertEquals(1, result.manifest.findings.size)
        val finding = result.manifest.findings.single()
        assertEquals("I", finding.contextTier)
        assertFalse(result.release.authorized)
        val failure = result.manifest.rejections.single { it.stage == "INDEPENDENT_REVIEW" }
        assertContains(failure.reason, "reconciles")
        assertContains(result.ledgerReport, "reconciles")
        assertTrue(result.releasedReport.contains("never cut", ignoreCase = true))
    }

    @Test
    fun antithesisInsufficient_staysEngineAcceptedPendingNeverVerified() {
        val result = run(
            attack = AntithesisResult("INSUFFICIENT", listOf("Context outside the window is unavailable."), "a".repeat(128))
        )
        val finding = result.manifest.findings.single()
        assertEquals("PENDING", finding.verification.consensus)
        assertTrue(finding.disclosedSignal)
        assertEquals(ConstitutionalExtractionEngine.STATUS_PENDING, finding.states.constitutionalState)
        assertEquals(ConstitutionalExtractionEngine.STATUS_PENDING, result.status)
    }

    @Test
    fun humanReviewInsufficient_neverPromotesToConstitutionallyVerified() {
        // Standard v2.0 section 9: human review belongs to release, not pairing. A missing review does not hold
        // the pairing back, but the finding is never labelled constitutionally verified without that review.
        val result = run(review = review(verdict = "INSUFFICIENT"))
        val finding = result.manifest.findings.single()
        assertEquals("ACCEPTED", finding.verification.consensus)
        assertFalse(result.release.authorized)
        assertEquals(ConstitutionalExtractionEngine.STATUS_PENDING, finding.states.constitutionalState)
        assertEquals(ConstitutionalExtractionEngine.STATUS_PENDING, result.status)
    }

    @Test
    fun twoInsufficientLanes_stayPendingAndCloseReleaseGateWithoutBlockingReadableReport() {
        val result = run(
            attack = AntithesisResult("INSUFFICIENT", listOf("Attack inconclusive."), "a".repeat(128)),
            review = review(verdict = "INSUFFICIENT")
        )
        assertFalse(result.release.authorized)
        assertTrue(result.manifest.findings.single().disclosedSignal)
        assertEquals(ConstitutionalExtractionEngine.STATUS_PENDING, result.status)
        assertContains(result.releasedReport, ConstitutionalExtractionEngine.STATUS_PENDING_REPORT_LABEL)
        assertFalse(result.releasedReport.contains("pending", ignoreCase = true))
        assertEquals(ConstitutionalExtractionEngine.FINAL_LINE, result.releasedReport.trim().lines().last())
    }

    @Test
    fun missingSpeaker_isRejected() {
        val result = run(raw = listOf(candidate(actorA = "unknown")), document = document())
        assertTrue(result.manifest.findings.isEmpty())
        assertContains(result.manifest.rejections.single().reason, "identified speaker")
    }

    @Test
    fun alteredOriginalBytes_stopBeforeModelCall() {
        val doc = document()
        val altered = doc.copy(originalBytes = byteArrayOf(1, 2, 3))
        val error = assertThrows(IllegalArgumentException::class.java) { run(document = altered) }
        assertContains(error.message!!, "original bytes")
    }

    @Test
    fun alteredPageHash_stopsExtraction() {
        val doc = document()
        val altered = doc.copy(pages = listOf(doc.pages.single().copy(textSha512 = "0".repeat(128))))
        val error = assertThrows(IllegalArgumentException::class.java) { run(document = altered) }
        assertContains(error.message!!, "page text hash mismatch")
    }

    @Test
    fun aiTamperClaim_isOnlySignalWithoutIndependentInspector() {
        val raw = candidate(tampering = AllegedTampering("metadata", "Metadata changed"))
        val result = run(raw = listOf(raw))
        assertEquals("INTEGRITY_SIGNAL", result.manifest.findings.single().candidate.tamperStatus)
        assertNull(result.manifest.findings.single().candidate.structuralProof)
    }

    @Test
    fun independentStructuralInspector_canEstablishTamper() {
        val proof = StructuralProof("Inspector", now, "Original-byte structure inspection", listOf("Independent proof"), "b".repeat(128))
        val inspector = object : StructuralInspector {
            override fun inspect(document: SealedDocumentInspection, claim: AllegedTampering): StructuralProof = proof
        }
        val raw = candidate(tampering = AllegedTampering("metadata", "Metadata changed"))
        val result = run(raw = listOf(raw), inspector = inspector)
        assertEquals("TAMPER_ESTABLISHED", result.manifest.findings.single().candidate.tamperStatus)
        assertEquals(proof, result.manifest.findings.single().candidate.structuralProof)
    }

    @Test
    fun financialThreshold_usesExactMinorUnitArithmeticAndBothConditions() {
        assertFalse(ConstitutionalExtractionEngine.financialDifferenceExceedsThreshold(BigInteger.valueOf(100_000), BigInteger.ZERO))
        assertTrue(ConstitutionalExtractionEngine.financialDifferenceExceedsThreshold(BigInteger.valueOf(100_001), BigInteger.ZERO))
        assertFalse(ConstitutionalExtractionEngine.financialDifferenceExceedsThreshold(
            BigInteger.valueOf(1_000_000_000), BigInteger.valueOf(999_899_999)
        ))
        val huge = BigInteger("999999999999999999999999999999")
        assertTrue(ConstitutionalExtractionEngine.financialDifferenceExceedsThreshold(huge, BigInteger.ZERO))
    }

    @Test
    fun strictJsonAdapter_readsConstitutionBeforeSourceAndRejectsProse() {
        val prompts = mutableListOf<String>()
        val runtime = object : Gemma3Runtime {
            override val modelName = "adapter-test"
            override fun isAvailable() = true
            override fun generate(prompt: String, maxTokens: Int): String {
                prompts += prompt
                return "prose before JSON"
            }
        }
        val adapter = GemmaConstitutionalAiModel(runtime)
        val doc = document()
        val request = ExtractionRequest(
            constitution, ConstitutionalExtractionEngine.EXTRACTION_INSTRUCTION, doc,
            SourceWindow(doc.id, 1, 0, doc.pages[0].text.length, doc.pages[0].text)
        )
        val batch = adapter.extract(request)
        assertTrue(batch.candidates.isEmpty())
        assertContains(batch.failure!!, "STRICT_JSON_REJECTION")
        assertEquals(Sha512.hash("prose before JSON"), batch.rawResponseSha512)
        assertTrue(prompts.single().indexOf(constitutionText) < prompts.single().indexOf("BEGIN SEALED SOURCE"))
    }

    @Test
    fun strictJsonAdapter_rejectsAiSuppliedStructuralProof() {
        val response = """{"candidates":[{"id":"C1","title":"x","classification":"D","sideA":{"actor":"Alice","anchor":{"documentId":"DOC1","page":1,"quote":"$quoteA"}},"sideB":{"actor":"Bob","anchor":{"documentId":"DOC1","page":1,"quote":"$quoteB"}},"contradiction":"x","allegedTampering":{"anomalyType":"x","description":"x","structuralProof":{"proof":"self"}},"legalProposals":[]}]}"""
        val runtime = object : Gemma3Runtime {
            override val modelName = "adapter-test"
            override fun isAvailable() = true
            override fun generate(prompt: String, maxTokens: Int) = response
        }
        val adapter = GemmaConstitutionalAiModel(runtime)
        val doc = document()
        val batch = adapter.extract(ExtractionRequest(
            constitution, ConstitutionalExtractionEngine.EXTRACTION_INSTRUCTION, doc,
            SourceWindow(doc.id, 1, 0, doc.pages[0].text.length, doc.pages[0].text)
        ))
        assertTrue(batch.candidates.isEmpty())
        assertContains(batch.failure!!, "STRICT_JSON_REJECTION")
    }

    @Test
    fun strictJsonAdapter_acceptsStandaloneFindingWithoutSideB() {
        val quote = standaloneCandidate().sideA.anchor.quote
        val response = """{"candidates":[{"id":"S1","title":"Payment commitment","classification":"D","sideA":{"actor":"Liam","anchor":{"documentId":"DOC1","page":1,"quote":"$quote"}},"contradiction":"A dated payment commitment was made.","allegedTampering":null,"legalProposals":[]}]}"""
        val runtime = object : Gemma3Runtime {
            override val modelName = "adapter-test"
            override fun isAvailable() = true
            override fun generate(prompt: String, maxTokens: Int) = response
        }
        val adapter = GemmaConstitutionalAiModel(runtime)
        val doc = document(quote)
        val batch = adapter.extract(ExtractionRequest(
            constitution, ConstitutionalExtractionEngine.EXTRACTION_INSTRUCTION, doc,
            SourceWindow(doc.id, 1, 0, doc.pages[0].text.length, doc.pages[0].text)
        ))

        assertNull(batch.failure)
        assertEquals(1, batch.candidates.size)
        assertNull(batch.candidates.single().sideB)
        assertEquals("A dated payment commitment was made.", batch.candidates.single().contradiction)
    }

    @Test
    fun standaloneAntithesisAdapter_printsExactlyOneAuthenticatedSourceContext() {
        val prompts = mutableListOf<String>()
        val runtime = object : Gemma3Runtime {
            override val modelName = "adapter-test"
            override fun isAvailable() = true
            override fun generate(prompt: String, maxTokens: Int): String {
                prompts += prompt
                return """{"verdict":"PASS","reasons":["The single message context was checked"]}"""
            }
        }
        val adapter = GemmaConstitutionalAiModel(runtime)
        val raw = standaloneCandidate()
        val candidate = run(raw = listOf(raw), document = document(raw.sideA.anchor.quote))
            .manifest.findings.single().candidate
        val doc = document(raw.sideA.anchor.quote)
        val result = adapter.attack(candidate, ExtractionRequest(
            constitution = constitution,
            instruction = ConstitutionalExtractionEngine.EXTRACTION_INSTRUCTION,
            document = doc,
            window = SourceWindow("DOC1", 1, 0, doc.pages[0].text.length, doc.pages[0].text)
        ))

        assertNull(result.failure)
        val prompt = prompts.single()
        assertContains(prompt, "Attack this standalone source finding")
        assertContains(prompt, "BEGIN SEALED SOURCE A")
        assertFalse(prompt.contains("BEGIN SEALED SOURCE B"))
        assertContains(prompt, raw.sideA.anchor.quote)
    }

    @Test
    fun strictAntithesisAdapter_printsBothAuthenticatedSourceContexts() {
        val prompts = mutableListOf<String>()
        val runtime = object : Gemma3Runtime {
            override val modelName = "adapter-test"
            override fun isAvailable() = true
            override fun generate(prompt: String, maxTokens: Int): String {
                prompts += prompt
                return """{"verdict":"PASS","reasons":["Both contexts checked"]}"""
            }
        }
        val adapter = GemmaConstitutionalAiModel(runtime)
        val first = multiPageDocument("DOC1", listOf("left surrounding context\n$quoteA"))
        val second = multiPageDocument("DOC2", listOf("right surrounding context\n$quoteB"))
        val candidate = run().manifest.findings.single().candidate
        adapter.attack(candidate, ExtractionRequest(
            constitution = constitution,
            instruction = ConstitutionalExtractionEngine.EXTRACTION_INSTRUCTION,
            document = first,
            window = SourceWindow("DOC1", 1, 0, first.pages[0].text.length, first.pages[0].text),
            comparisonDocument = second,
            comparisonWindow = SourceWindow("DOC2", 1, 0, second.pages[0].text.length, second.pages[0].text)
        ))
        val prompt = prompts.single()
        assertContains(prompt, "BEGIN SEALED SOURCE A")
        assertContains(prompt, "BEGIN SEALED SOURCE B")
        assertContains(prompt, "left surrounding context")
        assertContains(prompt, "right surrounding context")
        assertContains(prompt, second.originalSha512)
    }

    private fun assertContains(actual: String, expected: String) {
        assertTrue("Expected to find <$expected> in <$actual>", actual.contains(expected))
    }
}
