package com.verumomnis.forensic.engine

import com.verumomnis.forensic.core.Constitution
import com.verumomnis.forensic.crypto.EvidenceSealer
import com.verumomnis.forensic.model.BehavioralFinding
import com.verumomnis.forensic.model.Contradiction
import com.verumomnis.forensic.model.ExtractedPerson
import com.verumomnis.forensic.model.ForensicFindings
import com.verumomnis.forensic.model.ForensicReport
import com.verumomnis.forensic.model.OffenceRow
import com.verumomnis.forensic.model.Severity
import java.time.Instant

/**
 * Forensic Report Generation (Part IX). Produces a reviewable report in which
 * EVERY contradiction is anchored to:
 *   - a person (respondent),
 *   - a page number (evidence anchor), and
 *   - an applicable local law / statute.
 * The rendered body is then cryptographically sealed (SHA-512 + Constitution).
 */
object ReportGenerator {

    fun generate(
        findings: ForensicFindings,
        caseName: String,
        now: Instant,
        deviceId: String = "",
        publicKeyFingerprint: String = "",
        findingsJsonPath: String = "",
        narrativeWriter: ReportWriter = DeterministicReportWriter,
        judicialFindings: List<Contradiction> = emptyList(),
        /** Source-file and seal provenance lines; rendered into the sealed body. */
        sourceProvenance: List<String> = emptyList(),
        constitutionalAi: com.verumomnis.forensic.engine.ai.ConstitutionalExtractionResult? = null,
        constitutionalAiStatus: String = "NOT_RUN"
    ): ForensicReport {
        val retryIds = findings.extractionCoverage.mapNotNull { it.coverage.retryAttempt?.id }
        val reference = "VO-${caseName.uppercase().take(6).replace(" ", "")}-${now.toString().take(10).replace("-", "")}-FOR" +
            retryIds.firstOrNull()?.let { "-OCR-$it" }.orEmpty()
        val title = if (retryIds.isNotEmpty()) "NEW PDF-only OCR Retry Report — $caseName"
            else "Forensic Analysis Report — $caseName"
        val classification = "CONFIDENTIAL — LAW ENFORCEMENT SENSITIVE"

        // Doctrine: only council-ACCEPTED contradictions may be sealed as findings.
        val acceptedContradictions = findings.contradictions.filter { it.councilStatus == "ACCEPTED" }
        val offenceMatrix = acceptedContradictions.map { it.toOffenceRow() }
        val executiveSummary = buildExecutiveSummary(findings)
        // The declaration must reflect what actually ran. A deterministic writer
        // means no language model touched this report, whatever is installed.
        // It is written first: a model that gave nothing leaves the deterministic text.
        val gemmaNarrative = narrativeWriter.writeNarrative(findings, caseName, findingsJsonPath)
        val aiNarrativeUsed = narrativeWriter !is DeterministicReportWriter &&
            gemmaNarrative != DeterministicReportWriter.writeNarrative(findings, caseName, findingsJsonPath)
        val body = renderBody(
            reference, title, classification, findings, acceptedContradictions, offenceMatrix, now,
            deviceId, publicKeyFingerprint, aiNarrativeUsed, sourceProvenance,
            constitutionalAi, constitutionalAiStatus
        )
        val judicialCrossReferenceSection = renderJudicialCrossReferenceSection(judicialFindings)

        val seal = EvidenceSealer.seal(
            bytes = body.toByteArray(Charsets.UTF_8),
            documentType = "forensic_report",
            documentReference = reference,
            nowInstant = now
        )

        return ForensicReport(
            reference = reference,
            title = title,
            classification = classification,
            createdAt = now.toString(),
            jurisdiction = findings.jurisdiction,
            executiveSummary = executiveSummary,
            contradictions = findings.contradictions,
            timeline = findings.timeline,
            legalFramework = findings.legalMappings,
            offenceMatrix = offenceMatrix,
            financial = findings.financial,
            mediaExhibits = findings.mediaExhibits,
            findingsJsonPath = findingsJsonPath,
            extractionCoverage = findings.extractionCoverage,
            jurisdictionSource = findings.jurisdictionSource,
            seal = seal,
            body = body,
            gemmaNarrative = gemmaNarrative,
            judicialFindings = judicialFindings,
            judicialCrossReferenceSection = judicialCrossReferenceSection,
            sourceProvenance = sourceProvenance,
            contractEvidence = findings.contractEvidence,
            constitutionalAi = constitutionalAi,
            constitutionalAiStatus = constitutionalAiStatus
        )
    }

    /**
     * Renders the judicial-pairing findings as a distinct, clearly-labelled advisory
     * block. Deliberately kept out of [renderBody] / the sealed hash: these findings
     * depend on a live network fetch of external court records, so the same sealed
     * evidence could otherwise produce a different-looking "sealed" body run to run.
     */
    private fun renderJudicialCrossReferenceSection(judicialFindings: List<Contradiction>): String {
        if (judicialFindings.isEmpty()) return ""
        return buildString {
            appendLine()
            appendLine("JUDICIAL CROSS-REFERENCE FINDINGS (ADVISORY — EXTERNAL SOURCES)")
            appendLine("=".repeat(72))
            appendLine("The following findings pair sworn statements or court records retrieved live")
            appendLine("from public judicial databases against this case's sealed evidence. They are")
            appendLine("ENGINE-VERIFIED (the same deterministic B1 detectors, given external input) but")
            appendLine("externally sourced and NOT part of the cryptographic seal above.")
            appendLine()
            judicialFindings.forEach { c ->
                appendLine("${c.contradictionId} ${c.category} / ${c.type} — Respondent: ${c.respondent}")
                appendLine("   Claim A: \"${c.claimA.text}\"")
                appendLine("            (${c.claimA.source})")
                appendLine("   Claim B: \"${c.claimB.text}\"")
                appendLine("            (${c.claimB.source})")
                appendLine("   Legal significance: ${c.legalSignificance}")
                appendLine("   Applicable law: ${c.legalReferences.joinToString("; ")}")
                appendLine("   Confidence: ${c.confidence}")
                appendLine()
            }
        }
    }

    private fun Contradiction.toOffenceRow(): OffenceRow = OffenceRow(
        offence = legalSignificance,
        person = respondent,
        applicableLaw = if (legalReferences.isEmpty()) {
            listOf("No verified mapping; human review required for $jurisdiction")
        } else {
            legalReferences.map { "${it.citation} — Official source: ${it.authoritativeUrl}" }
        },
        evidenceAnchor = "${formatClaimLocation(claimA.source, claimA.page, claimA.line)} / ${formatClaimLocation(claimB.source, claimB.page, claimB.line)}",
        confidence = confidence
    )

    private fun buildExecutiveSummary(findings: ForensicFindings): String = buildString {
        findings.extractionCoverage.forEach {
            append("${it.fileName}: ${it.coverage.summary()} ")
        }
        append("This report presents the screening results of the Verum Omnis Nine-Brain forensic engine ")
        append("over ${findings.documentsAnalyzed} evidence item(s) within jurisdiction ${findings.jurisdiction}. ")
        val accepted = findings.contradictions.count { it.councilStatus == "ACCEPTED" }
        append("${findings.contradictions.size} distinct text-pair candidate(s) were retained after artifact and duplicate checks; ")
        append("$accepted met the engine's corroboration rules and ${findings.contradictions.size - accepted} remain unconfirmed. ")
        append("These counts are not a count of proven contradictions or offences. ")
        append("A named person is shown only when an explicit source attribution supports that link; unknown links and page locations are labelled. ")
        findings.financial?.companyTax?.let {
            append("Estimated company tax exposure: R%,.2f. ".format(it.taxLiability))
        }
        if (findings.extractedPersons.isNotEmpty()) {
            append("${findings.extractedPersons.size} person(s) were extracted from the evidence. ")
        }
        append("Indicators that passed the engine's council review are listed as engine results; this is not a ")
        append("factual or legal determination. Automated screening indicators require independent human review. ")
        append("Unconfirmed indicators are listed separately for transparency. ")
        append("Sealed under Constitution v${Constitution.VERSION}.")
    }

    private fun renderBody(
        reference: String,
        title: String,
        classification: String,
        findings: ForensicFindings,
        acceptedContradictions: List<Contradiction>,
        offenceMatrix: List<OffenceRow>,
        now: Instant,
        deviceId: String,
        publicKeyFingerprint: String,
        /** True only when a real on-device model produced the narrative appendix. */
        aiNarrativeUsed: Boolean,
        sourceProvenance: List<String> = emptyList(),
        constitutionalAi: com.verumomnis.forensic.engine.ai.ConstitutionalExtractionResult? = null,
        constitutionalAiStatus: String = "NOT_RUN"
    ): String = buildString {
        appendLine("VERUM OMNIS — ${Constitution.TAGLINE}")
        appendLine(title)
        appendLine("Document Reference: $reference")
        appendLine("Classification: $classification")
        appendLine("Date: $now")
        appendLine("Jurisdiction: ${findings.jurisdiction}")
        findings.jurisdictionSource?.let { source ->
            val venue = source.venueLabel.ifBlank { source.jurisdiction }
            appendLine("Governing venue: $venue (${source.jurisdiction})")
            appendLine(
                "Venue basis: " + when (source.selectionBasis) {
                    "INVESTIGATOR_SELECTED" -> "Investigator-selected; GPS is supporting context and did not select or override this venue."
                    "GPS_SUGGESTION" -> "GPS suggestion only; confirm the governing legal venue independently."
                    "GPS_FALLBACK" -> "GPS could not determine a supported venue; confirm the legal venue independently."
                    "NO_GPS_FALLBACK" -> "No GPS venue available; legal venue was not determined."
                    else -> "Venue-selection basis was not recorded; confirm the governing legal venue independently."
                }
            )
        }
        if (constitutionalAi != null) {
            appendLine("Governing Constitution: v${constitutionalAi.manifest.constitutionVersion} (sealed) — SHA-512 ${constitutionalAi.manifest.constitutionSha512}")
            appendLine("Legal track: ${constitutionalAi.manifest.track} (civil and criminal tracks are never mixed)")
        } else {
            appendLine("Constitution: v${Constitution.VERSION} | Nine-Brain: ${Constitution.NINE_BRAIN_VERSION}")
        }
        appendLine("=".repeat(72))
        appendLine()
        if (sourceProvenance.isNotEmpty()) {
            appendLine("SOURCE DOCUMENT AND SEAL PROVENANCE")
            sourceProvenance.forEach { appendLine("- $it") }
            appendLine()
        }
        appendLine("HYBRID PROTOCOL v3-4 (SEAL ${constitutionalAi?.manifest?.protocolSealId ?: com.verumomnis.forensic.engine.ai.ConstitutionalExtractionEngine.PROTOCOL_SEAL_ID}) — PRIMARY CONSTITUTIONAL FINDINGS (AI AS PARALEGAL; ENGINE AS VERIFIER)")
        if (constitutionalAi != null) {
            appendLine("Governing method: Hybrid Protocol v3-4 (seal ${constitutionalAi.manifest.protocolSealId}, carrying forward v3-3), superseding v3-2 (VO-725B972CDB5B), with v2 (VO-AD96C92E8278) and v1 (VO-6AB34363A676) lineage. Constitution v8.0 FINAL governs the platform.")
            appendLine("Track: ${constitutionalAi.manifest.track} | Run status: $constitutionalAiStatus")
            appendLine(constitutionalAi.manifest.anchoringStatus)
            appendLine("Verify at verumglobal.foundation/verify.html")
            appendLine("Release gate: ${if (constitutionalAi.release.authorized) "OPEN (human review and release recorded)" else "CLOSED (until identifiable humans review and release the output)"}")
            appendLine("Three states are never collapsed: engine-accepted, constitutionally verified, legally material.")
            appendLine("Engine-accepted items: ${constitutionalAi.manifest.findings.size} | Constitutionally verified: ${constitutionalAi.manifest.findings.count { it.states.constitutionalState == com.verumomnis.forensic.engine.ai.ConstitutionalExtractionEngine.STATUS_VERIFIED }} | Legally material: ${constitutionalAi.manifest.findings.count { it.states.materialityState == com.verumomnis.forensic.engine.ai.ConstitutionalExtractionEngine.STATUS_MATERIAL }}")
            if (constitutionalAi.releasedReport.isNotBlank()) {
                // The readable Report (§09); its internal status line carries the run state.
                appendLine(constitutionalAi.releasedReport.removeSuffix(com.verumomnis.forensic.engine.ai.ConstitutionalExtractionEngine.FINAL_LINE).trimEnd())
            } else {
                appendLine("Release withheld until sealed-bundle membership, antithesis, human review records and the persisted decision trail all verify.")
                constitutionalAi.withholdingReasons.forEach { appendLine("   - $it") }
            }
            if (constitutionalAi.ledgerReport.isNotBlank()) {
                appendLine("Companion complete record (The Ledger) SHA-512: ${com.verumomnis.forensic.crypto.Sha512.hash(constitutionalAi.ledgerReport)}")
            }
        } else {
            appendLine("Hybrid Protocol AI extraction status: $constitutionalAiStatus. No AI finding is released in this report.")
        }
        appendLine()
        appendLine("1. DETERMINISTIC ENGINE DOUBLE-CHECK SUMMARY (VERIFICATION LAYER — BOUNDED HEURISTICS)")
        appendLine("The deterministic engine is the verification layer in the Hybrid Protocol: anchor relocation, quote-hash, arithmetic and temporal checks. Its screening indicators below are double-check signals, not independent protocol findings.")
        appendLine("Human review takes responsibility for constitutionally verified findings. No court endorsed, validated, or approved the platform, the Constitution, or the method.")
        appendLine(buildExecutiveSummary(findings))
        appendLine("Document quotations and source anchors are evidence; categories, conflict descriptions, severity and legal significance are automated interpretations.")
        appendLine("This report does not determine guilt, intent, liability, or the truth of an allegation.")
        appendLine()
        if (findings.extractionCoverage.isNotEmpty()) {
            appendLine("PDF PAGE EXTRACTION PROVENANCE — original PDF page numbers")
            findings.extractionCoverage.forEach { doc ->
                appendLine("${doc.evidenceId} · ${doc.fileName} · SHA-512 ${doc.sha512}")
                appendLine(doc.coverage.summary())
                doc.coverage.pages.forEach { page ->
                    appendLine("   Page ${page.page}: ${page.status} (${page.reason}); text-layer chars ${page.textLayerChars}; extracted chars ${page.extractedChars}; OCR attempted ${page.ocrAttempted}; text-layer failed ${page.textLayerFailed}")
                }
            }
            appendLine()
        }
        appendLine("2. EXTRACTED PERSONS")
        if (findings.extractedPersons.isEmpty()) {
            appendLine("   No structured person records extracted.")
        } else {
            findings.extractedPersons.forEach { p ->
                appendLine("   - ${p.name}" + (p.age?.let { " · age $it" } ?: "") + " · ${p.role}" +
                    (p.idNumber?.let { " · ID $it" } ?: "") + (p.address?.let { " · $it" } ?: ""))
            }
        }
        appendLine()
        findings.jurisdictionSource?.let { js ->
            appendLine("2a. JURISDICTION SOURCE")
            appendLine("   Governing venue: ${js.venueLabel.ifBlank { js.jurisdiction }} (${js.jurisdiction})")
            appendLine(
                "   Basis: " + when (js.selectionBasis) {
                    "INVESTIGATOR_SELECTED" -> "Investigator-selected; GPS is supporting context and did not override this venue."
                    "GPS_SUGGESTION" -> "GPS suggestion only; independently confirm governing law and venue."
                    "GPS_FALLBACK" -> "GPS could not determine a supported venue; independently confirm governing law and venue."
                    "NO_GPS_FALLBACK" -> "No GPS venue available; legal venue not determined."
                    else -> "Venue-selection basis was not recorded; independently confirm governing law and venue."
                }
            )
            js.gps?.let { g ->
                appendLine("   Coordinates: %.6f, %.6f".format(g.latitude, g.longitude))
            }
            appendLine("   GPS identifies an approximate location only; it does not determine governing law or venue.")
            appendLine("   Statutes applied:")
            if (js.statutes.isEmpty()) appendLine("      - No jurisdiction-validated statutes are attached to this source.")
            else js.statutes.forEach { appendLine("      - $it") }
            appendLine()
        }
        appendLine("2b. AUTOMATED CASE ASSOCIATION — NOT A GUILT OR CREDIBILITY ASSESSMENT")
        val actorProfiles = buildActorProfiles(findings)
        if (actorProfiles.isEmpty()) {
            appendLine("   No actor profiles available.")
        } else {
            actorProfiles.forEach { (person, score, flags) ->
                appendLine("   - $person · Flags: ${flags.joinToString(", ").ifEmpty { "none recorded" }}")
            }
        }
        appendLine()
        if (findings.contractEvidence.isNotEmpty()) {
            appendLine("2c. SOURCE CONTRACT CLAUSES — REVIEW OBSERVATIONS, NOT CONTRADICTIONS")
            appendLine("   These quotations do not establish payment, signature validity, ownership of goodwill or wrongdoing.")
            appendLine("   A source passage may discuss or quote an instrument; authenticate the original clause and read its conditions and adjoining pages.")
            findings.contractEvidence.forEach { observation ->
                val source = observation.source
                appendLine("   ${observation.label} · ${formatClaimLocation(source.source, source.page, source.line)}")
                appendLine("   Quote: ${source.text}")
                appendLine("   SHA-512: ${source.sha512}")
                appendLine("   Review limit: ${observation.limitation}")
            }
            appendLine()
        }
        appendLine("3. CONTRADICTION INDICATORS (person link · source page · legal review) — council-ACCEPTED only")
        if (acceptedContradictions.isEmpty()) {
            appendLine("   No council-confirmed contradictions detected in extracted text only. This is not assurance about unread material.")
        } else {
            acceptedContradictions.forEach { c ->
                appendLine("   ${c.contradictionId} ${c.category} / ${c.type} — Respondent: ${c.respondent}")
                appendLine("      Person link: ${c.personLinkStatus}")
                appendLine("      Claim A evidence: \"${c.claimA.text}\"")
                appendLine("               (${formatClaimLocation(c.claimA.source, c.claimA.page, c.claimA.line)}, SHA-512 ${c.claimA.sha512.take(12)}…)")
                appendLine("      Claim B evidence: \"${c.claimB.text}\"")
                appendLine("               (${formatClaimLocation(c.claimB.source, c.claimB.page, c.claimB.line)}, SHA-512 ${c.claimB.sha512.take(12)}…)")
                appendLine("      Automated interpretation — conflict: ${c.description}")
                appendLine("      Automated interpretation — legal significance: ${c.legalSignificance}")
                if (c.legalReferences.isEmpty()) {
                    appendLine("      Applicable law: no verified mapping for ${c.jurisdiction}; human legal review required.")
                } else {
                    c.legalReferences.forEach { legal ->
                        appendLine("      Legal hypothesis: ${legal.citation} (${legal.jurisdiction})")
                        appendLine("         Authoritative source: ${legal.authoritativeUrl}")
                        if (legal.requiresHumanReview) {
                            appendLine("         Human review required: ${legal.reviewNote.ifBlank { "Confirm the statute's scope and application to this case." }}")
                        }
                    }
                }
                appendLine("      Council: ACCEPTED (${c.confirmingBrains.joinToString(", ").ifEmpty { "B1 only" }}) — screening corroboration label, not a confidence score")
                appendLine()
            }
        }
        appendLine("3a. 7-CATEGORY CONTRADICTION TABLE (council-ACCEPTED only)")
        val categoryTable = buildCategoryTable(acceptedContradictions)
        if (categoryTable.isEmpty()) {
            appendLine("   No contradictions to summarise.")
        } else {
            categoryTable.forEach { (category, count, _, persons) ->
                appendLine("   ${category.name.replace("_", " ")}: $count recorded · Persons: ${persons.joinToString(", ")}")
            }
        }
        appendLine()
        val notConfirmed = findings.contradictions.filter { it.councilStatus != "ACCEPTED" }
        if (notConfirmed.isNotEmpty()) {
            appendLine("3b. NOT CONFIRMED — EXCLUDED FROM FINDINGS")
            appendLine("   The following indicator(s) did NOT reach council concurrence (B1 plus two corroborating brains).")
            appendLine("   They are recorded for transparency only and are NOT findings of this report.")
            notConfirmed.forEach { c ->
                appendLine("   ${c.contradictionId} — Unconfirmed source comparison — Person attribution: ${c.respondent}")
                appendLine("      Proposed screening category (not an offence finding): ${c.category} / ${c.type}")
                appendLine("      Unvalidated engine screening candidate · Council status: ${c.councilStatus}")
                appendLine("      Person link: ${c.personLinkStatus} · Jurisdiction: ${c.jurisdiction}")
                appendLine("      Claim A evidence: \"${c.claimA.text}\" (${formatClaimLocation(c.claimA.source, c.claimA.page, c.claimA.line)})")
                appendLine("      Claim B evidence: \"${c.claimB.text}\" (${formatClaimLocation(c.claimB.source, c.claimB.page, c.claimB.line)})")
                if (c.legalReferences.isEmpty()) {
                    appendLine("      Legal review: no verified mapping for this jurisdiction.")
                } else {
                    c.legalReferences.forEach { legal ->
                        appendLine("      Legal hypothesis: ${legal.citation} (${legal.jurisdiction}) — ${legal.authoritativeUrl}")
                        if (legal.requiresHumanReview) {
                            appendLine("         Human review required: ${legal.reviewNote.ifBlank { "Confirm the statute's scope and application to this case." }}")
                        }
                    }
                }
            }
            appendLine()
        }
        appendLine("4. CHRONOLOGY")
        if (findings.timeline.isEmpty()) appendLine("   No dated events extracted.")
        else findings.timeline.forEach { appendLine("   ${it.dateTime} — ${it.description} (${it.evidenceId})") }
        appendLine()
        appendLine("5. LEGAL FRAMEWORK")
        findings.legalMappings.forEach { appendLine("   - $it") }
        appendLine()
        appendLine("6. POTENTIAL LEGAL HYPOTHESES — SCREENING INDICATORS, NOT LEGAL FINDINGS")
        offenceMatrix.forEach {
            appendLine("   - ${it.person}: automated interpretation — ${it.offence}")
            appendLine("     Legal hypothesis / review: ${it.applicableLaw.joinToString("; ")} | Evidence: ${it.evidenceAnchor}")
        }
        appendLine()
        findings.financial?.let { fin ->
            appendLine("7. FINANCIAL ANALYSIS")
            fin.companyTax?.let { appendLine("   Company tax (${it.jurisdiction}): taxable R%,.2f -> estimated R%,.2f (tax percentage omitted per Hybrid Protocol v2 §10)".format(it.taxableIncome, it.taxLiability)) }
            fin.flaggedAnomalies.forEach { appendLine("   Anomaly: $it") }
            fin.reviewObservations.forEach { appendLine("   Review observation (not an adverse finding): $it") }
            appendLine()
        }
        findings.behavioral?.let { b ->
            appendLine("8. BEHAVIOURAL ANALYSIS (B4)")
            (b.gaslighting + b.manipulation + b.stress).forEach {
                appendLine("   Behavioural screening indicator ${it.type}: \"${it.trigger}\" — ${it.evidenceId}")
            }
            appendLine("   Behavioural signals above are keyword/category matches only; no behavioural score is stated (Hybrid Protocol v2 §10).")
            appendLine()
        }
        findings.audio?.let { a ->
            appendLine("8b. AUDIO FORENSICS (B8)")
            appendLine("   Files: ${a.filesAnalyzed} · Speakers: ${a.speakerCount} · Utterances: ${a.segments.size} · Transcript: ${if (a.transcriptionAvailable) "available" else "INSUFFICIENT"}")
            a.tamperSignals.forEach { appendLine("   Audio screening indicator ${it.type}: ${it.description}") }
            a.voiceStress.forEach { appendLine("   Voice stress (${it.speaker}) @${it.timestamp}: ${it.description}") }
            if (a.fullTranscript.isNotBlank()) {
                appendLine("   Transcript:")
                a.fullTranscript.lines().take(12).forEach { appendLine("     $it") }
            }
            appendLine()
        }
        appendLine("9. DOCUMENT & COMMUNICATIONS FORENSICS (B2/B3)")
        if (findings.documentForensics.isEmpty() && findings.communications.isEmpty()) {
            appendLine("   No B2 document or B3 communications integrity signals were recorded in the available input; this is not assurance that unread pages are authentic.")
        } else {
            findings.documentForensics.forEach { appendLine("   $it") }
            findings.communications.forEach { appendLine("   $it") }
        }
        findings.documentForensicsSummary.forEach { appendLine("   $it") }
        appendLine("   B2 visual, OCR and structural screening indicators direct examination of the original document; they never by themselves establish forgery.")
        appendLine()
        findings.guardian?.let { g ->
            appendLine("9a. B9 GUARDIAN ASSESSMENT")
            appendLine("   Safety screening indicators are keyword matches only; they do not establish intent, wrongdoing, or a legal finding.")
            if (g.hardStopRequired) {
                appendLine("   *** ARTICLE X HARD STOP ACTIVE ***")
            }
            if (g.violations.isEmpty()) {
                appendLine("   No constitutional violations detected.")
            } else {
                g.violations.forEach { v ->
                    appendLine("   ${v.type}: ${v.description}" + (v.evidenceId.takeIf { it.isNotBlank() }?.let { " ($it)" } ?: ""))
                }
            }
            if (g.notes.isNotEmpty()) {
                appendLine("   Cross-brain notes:")
                g.notes.forEach { appendLine("     - $it") }
            }
            appendLine()
        }
        appendLine("10. NINE-BRAIN RESULTS")
        findings.brainVerdicts.forEach { (brain, verdict) -> appendLine("   $brain: $verdict") }
        if (findings.rndValidation.isNotEmpty()) {
            appendLine("   R&D (B9) notes:")
            findings.rndValidation.forEach { appendLine("     - $it") }
        }
        appendLine()
        if (findings.mediaExhibits.isNotEmpty()) {
            appendLine("11. EVIDENCE EXHIBITS — PHOTOGRAPHIC / VIDEO (ANNEXURE)")
            findings.mediaExhibits.forEach { ex ->
                appendLine("   ${ex.exhibitId} [${ex.kind}] ${ex.fileName} (${ex.mimeType})")
                appendLine("      SHA-512: ${ex.sha512.take(32)}…")
                val g = ex.gps
                appendLine("      GPS: " + (g?.let { "%.6f, %.6f (source: ${ex.gpsSource})".format(it.latitude, it.longitude) } ?: "NOT RECORDED"))
                appendLine("      Captured (upload): ${ex.capturedAt}" + (ex.exifTimestamp?.let { " · EXIF: $it" } ?: ""))
                appendLine("      Jurisdiction: ${ex.jurisdiction}")
                appendLine()
            }
        }
        appendLine("12. DETERMINISTIC DOUBLE-CHECK AND HYBRID PROTOCOL CROSS-REFERENCE")
        appendLine("   Primary protocol findings and their three independent states appear at the start of this report body.")
        if (constitutionalAi != null) {
            appendLine("   Persisted run manifest and decision trail SHA-512: ${constitutionalAi.manifest.completeReportSha512} / ${constitutionalAi.manifest.decisionTrailSha512}")
            constitutionalAi.manifest.coverageWarnings.forEach { appendLine("   Coverage warning: $it") }
        }
        appendLine()
        if (deviceId.isNotBlank() || publicKeyFingerprint.isNotBlank()) {
            appendLine()
            appendLine("14. OPERATOR / DEVICE IDENTITY")
            if (deviceId.isNotBlank()) appendLine("   Device ID: ${deviceId.take(16)}…")
            if (publicKeyFingerprint.isNotBlank()) appendLine("   Public key fingerprint: ${publicKeyFingerprint.take(24)}…")
            appendLine("   Cryptographic identity proof is bound to the seal record covering this report.")
        }

        appendLine("13. DECLARATION")
        appendLine("   Deterministic Nine-Brain screening outputs are not proven facts, legal findings, or legal advice. Human review of the cited source material is required. Documentary facts verified in the constitutional record above are anchored to relocated sealed quotes, not screening labels.")
        appendLine("   Human-fed sealed inputs; AI as paralegal under the Constitution; the engine as verifier; findings as fact; verdicts to the court. Constitutionally verified findings above carry byte-for-byte relocated quotations, an antithesis record and a human review record. Integrity signals that lack structural proof are not stated as tampering. No court endorsed, validated, or approved the platform, the Constitution, or the method.")
        // States what actually ran, never what was hoped for. This previously read
        // "Triple-verified (Gemma 3 · communicator · Nine-Brain)" on every report,
        // including reports produced with no model loaded at all — the AI verdicts
        // in BrainCouncil are derived from the nine-brain confirmation count, not
        // from any language model. A sealed forensic document asserting a
        // verification that did not occur is the single easiest thing for opposing
        // counsel to attack, and it would taint the findings that are sound.
        if (aiNarrativeUsed) {
            appendLine("   Deterministic Nine-Brain analysis, with an on-device AI narrative appendix.")
            appendLine("   The narrative is advisory and unsealed; the findings above are the sealed record.")
        } else {
            appendLine("   Deterministic Nine-Brain analysis. AI narrative not performed on this device.")
            appendLine("   No language-model verification is claimed for these findings.")
        }
        appendLine("   These findings are sealed under SHA-512. They cannot be changed.")
        appendLine(com.verumomnis.forensic.engine.ai.ConstitutionalExtractionEngine.FINAL_LINE)
    }

    private data class CategoryRow(
        val category: com.verumomnis.forensic.model.ContradictionCategory,
        val count: Int,
        val maxSeverity: Severity,
        val persons: Set<String>
    )

    private fun buildCategoryTable(contradictions: List<Contradiction>): List<CategoryRow> =
        contradictions
            .groupBy { it.category }
            .map { (category, list) ->
                CategoryRow(
                    category = category,
                    count = list.size,
                    maxSeverity = list.maxByOrNull { severityScore(it.severity) }?.severity ?: Severity.LOW,
                    persons = list.map { it.respondent }.filter { it.isNotBlank() }.toSortedSet()
                )
            }
            .sortedByDescending { it.count }

    private data class ActorProfile(
        val person: String,
        val score: Double,
        val flags: List<String>
    )

    private fun buildActorProfiles(findings: ForensicFindings): List<ActorProfile> {
        val persons = findings.extractedPersons.map { it.name } +
            findings.contradictions.map { it.respondent }
        val uniquePersons = persons.filter { it.isNotBlank() }.toSortedSet()
        val behavioralByPerson = mutableMapOf<String, MutableList<BehavioralFinding>>()
        findings.behavioral?.let { b ->
            (b.gaslighting + b.stress + b.manipulation).forEach { f ->
                behavioralByPerson.getOrPut(f.evidenceId) { mutableListOf() } += f
            }
        }
        return uniquePersons.map { name ->
            val contradictionScore = findings.contradictions
                .filter { it.respondent.equals(name, ignoreCase = true) }
                .sumOf { severityScore(it.severity).toDouble() }
            val behavioralScore = findings.contradictions
                .filter { it.respondent.equals(name, ignoreCase = true) }
                .flatMap { c -> behavioralByPerson[c.claimA.evidenceId].orEmpty() + behavioralByPerson[c.claimB.evidenceId].orEmpty() }
                .distinct()
                .size * 0.5
            val score = minOf(10.0, contradictionScore + behavioralScore)
            val flags = buildList {
                if (findings.contradictions.any { it.respondent.equals(name, ignoreCase = true) }) add("Statement conflict recorded for review")
                if (findings.contradictions.any { it.respondent.equals(name, ignoreCase = true) && it.category.name.contains("COERCION") }) add("Coercion")
                if (findings.contradictions.any { it.respondent.equals(name, ignoreCase = true) && it.category.name.contains("PERJURY") }) add("Perjury indicator")
            }
            ActorProfile(name, score, flags)
        }.sortedByDescending { it.score }
    }

    private fun severityScore(severity: Severity): Int = when (severity) {
        Severity.CRITICAL -> 5
        Severity.VERY_HIGH -> 4
        Severity.HIGH -> 3
        Severity.MODERATE -> 2
        Severity.LOW -> 1
    }

    private fun formatClaimLocation(source: String, page: Int, line: Int): String = buildString {
        append(source)
        append(if (page > 0) ", page $page" else ", page unknown")
        if (line > 0) append(", line $line")
    }
}
