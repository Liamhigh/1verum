package com.verumomnis.forensic.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.PhotoCamera
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.io.File
import com.verumomnis.forensic.engine.contradiction.FindingsJsonEmitter
import com.verumomnis.forensic.ui.theme.Cormorant
import com.verumomnis.forensic.ui.theme.JetBrainsMono
import com.verumomnis.forensic.ui.theme.VoAccentBlue
import com.verumomnis.forensic.ui.theme.VoBlueBorder
import com.verumomnis.forensic.ui.theme.VoBorder
import com.verumomnis.forensic.ui.theme.VoGold
import com.verumomnis.forensic.ui.theme.VoHeading
import com.verumomnis.forensic.ui.theme.VoNavy2
import com.verumomnis.forensic.ui.theme.VoPanelInput
import com.verumomnis.forensic.ui.theme.VoRed
import com.verumomnis.forensic.ui.theme.VoSurfaceAlt
import com.verumomnis.forensic.ui.theme.VoTextMuted
import com.verumomnis.forensic.ui.theme.VoTextPrimary
import com.verumomnis.forensic.ui.theme.JetBrainsMono
import com.verumomnis.forensic.ui.theme.SourceSans
import com.verumomnis.forensic.ui.theme.severityColor

@Composable
private fun TrustCard(state: UiState) {
    VoCard(title = "TRUST & IDENTITY", icon = Icons.Filled.Person) {
        InfoRow("Device fingerprint", state.identityFingerprint.ifEmpty { "—" })
        InfoRow("Identity", state.identityStatus)
        state.trustScore?.let { score ->
            Spacer(Modifier.height(4.dp))
            // PD16: ordinal confidence only — never a numeric score or percentage.
            Text(
                "Trust: ${score.confidence} · ${score.factors.size} factor(s)",
                color = VoAccentBlue, fontSize = 12.sp, fontWeight = FontWeight.SemiBold
            )
            score.factors.forEach { factor ->
                Text(
                    "${factor.type.name}: ${factor.confidence}",
                    color = VoTextMuted,
                    fontSize = 10.sp
                )
            }
        } ?: Text("Trust score computed after sealing.", color = VoTextMuted, fontSize = 12.sp)
    }
}

/**
 * Human sign-off surface for the GHRP two-tier rule: lists every candidate
 * Gemma 3 raised during vault review, with promote (candidate becomes a local
 * engine rule, detected deterministically on the next scan) and reject
 * (reason sealed with the record — never deleted).
 */
@Composable
private fun G3CandidateCard(state: UiState, viewModel: VerumViewModel) {
    var rejectTarget by remember { mutableStateOf<String?>(null) }
    var rejectReason by remember { mutableStateOf("") }

    VoCard(title = "G3 CANDIDATES — PENDING VERIFICATION", icon = Icons.Filled.Description) {
        Text(
            "Contradictions raised by Gemma 3 during vault review that the engine did not emit. " +
                "They are anchored and hashed but are never engine-verified until promoted here " +
                "(human sign-off) or re-detected by the engine. Promotion adds the proposition pair " +
                "to the engine as a local rule, applied on the next scan.",
            color = VoTextMuted,
            fontSize = 10.sp
        )
        Spacer(Modifier.height(6.dp))
        state.g3Candidates.forEach { c ->
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 4.dp)
                    .background(VoSurfaceAlt, RoundedCornerShape(12.dp))
                    .border(1.dp, VoBorder, RoundedCornerShape(12.dp))
                    .padding(12.dp)
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(c.contradictionId, color = VoAccentBlue, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                    Text(
                        c.severity.toString().replace('_', ' '),
                        color = severityColor(c.severity.toString()),
                        fontSize = 12.sp, fontWeight = FontWeight.Bold, letterSpacing = 0.5.sp
                    )
                    Text(c.type.toString(), color = VoTextMuted, fontSize = 12.sp)
                }
                Spacer(Modifier.height(4.dp))
                Text("A (${c.propositionAActor}): \"${c.propositionAText}\"", color = VoTextPrimary, fontSize = 12.sp)
                Text("B (${c.propositionBActor}): \"${c.propositionBText}\"", color = VoTextPrimary, fontSize = 12.sp)
                Text(c.conflictDescription, color = VoTextMuted, fontSize = 11.sp)
                Text(
                    "Source: ${c.sourceDocument} p${c.sourcePage} · SHA-512 ${c.sha512Anchor.take(12)}…",
                    color = VoTextMuted, fontSize = 10.sp
                )
                Spacer(Modifier.height(6.dp))
                if (c.verificationStatus == FindingsJsonEmitter.STATUS_G3_CANDIDATE) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        VerumPrimaryButton(
                            label = "Promote",
                            onClick = { viewModel.promoteG3Candidate(c.contradictionId) },
                            modifier = Modifier.weight(1f)
                        )
                        VerumSecondaryButton(
                            label = "Reject",
                            onClick = {
                                rejectTarget = c.contradictionId
                                rejectReason = ""
                            },
                            modifier = Modifier.weight(1f)
                        )
                    }
                } else {
                    val statusColor =
                        if (c.verificationStatus == FindingsJsonEmitter.STATUS_CANDIDATE_PROMOTED) VoGold else VoRed
                    Text(c.verificationStatus, color = statusColor, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                    c.rejectionReason?.let {
                        Text("Reason: $it", color = VoTextMuted, fontSize = 10.sp)
                    }
                }
            }
        }
    }

    rejectTarget?.let { target ->
        AlertDialog(
            onDismissRequest = { rejectTarget = null },
            containerColor = VoNavy2,
            titleContentColor = VoHeading,
            textContentColor = VoTextPrimary,
            shape = RoundedCornerShape(16.dp),
            title = {
                Text(
                    "Reject $target",
                    fontFamily = Cormorant,
                    fontWeight = FontWeight.Medium,
                    fontSize = 22.sp,
                    color = VoHeading
                )
            },
            text = {
                Column {
                    Text(
                        "A rejection reason is required — it is sealed with the record and never deleted.",
                        fontSize = 12.sp,
                        color = VoTextMuted
                    )
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(
                        value = rejectReason,
                        onValueChange = { rejectReason = it },
                        label = { Text("Reason", color = VoAccentBlue) },
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = VoAccentBlue,
                            unfocusedBorderColor = VoBlueBorder,
                            focusedTextColor = VoHeading,
                            unfocusedTextColor = VoHeading,
                            cursorColor = VoAccentBlue,
                            focusedContainerColor = VoPanelInput,
                            unfocusedContainerColor = VoPanelInput
                        ),
                        shape = RoundedCornerShape(10.dp)
                    )
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        viewModel.rejectG3Candidate(target, rejectReason.trim())
                        rejectTarget = null
                    },
                    enabled = rejectReason.isNotBlank()
                ) { Text("REJECT CANDIDATE", fontFamily = JetBrainsMono, fontSize = 12.sp, letterSpacing = 1.sp, color = if (rejectReason.isNotBlank()) VoGold else VoTextMuted) }
            },
            dismissButton = {
                TextButton(onClick = { rejectTarget = null }) {
                    Text("CANCEL", fontFamily = JetBrainsMono, fontSize = 12.sp, letterSpacing = 1.sp, color = VoAccentBlue)
                }
            }
        )
    }
}

@Composable
fun ReportScreen(
    state: UiState,
    viewModel: VerumViewModel,
    onSharePdf: (File) -> String? = { null },
    onNewScan: () -> Unit = {}
) {
    var shareError by remember(state.report?.reference) { mutableStateOf("") }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        // §3.6 section heading: mono kicker over a serif title with gold rule.
        Column {
            VoKicker("Nine-Brain Engine — Sealed Output")
            Spacer(Modifier.height(6.dp))
            VoSerifHeading("Forensic Report", fontSize = 32)
            Spacer(Modifier.height(10.dp))
            VoGoldRule()
        }

        if (state.report == null && state.scanResult != null) {
            VerumPrimaryButton(
                label = "Generate Sealed Report",
                onClick = { viewModel.generateReport() },
                enabled = true,
                modifier = Modifier.fillMaxWidth()
            )
        }
        if (state.report != null || state.scanResult != null) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                state.report?.let {
                    when {
                        state.reportPdfFile != null -> VerumSecondaryButton(
                            label = "Share Sealed PDF",
                            onClick = { shareError = onSharePdf(state.reportPdfFile) ?: "" },
                            modifier = Modifier.fillMaxWidth()
                        )
                        state.reportPdfGenerating -> {
                            Text("Creating watermarked PDF…", color = VoTextMuted, fontSize = 12.sp)
                        }
                        else -> VerumSecondaryButton(
                            label = "Retry PDF export",
                            onClick = viewModel::retryReportPdf,
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                }
                VerumSecondaryButton(
                    label = "New Scan",
                    onClick = onNewScan,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        }
        if (state.reportPdfFile != null) {
            Text(
                "Saved in the vault: ${state.reportPdfFile.name}",
                color = VoTextMuted,
                fontSize = 11.sp
            )
        }
        if (state.reportPdfError.isNotBlank()) {
            Text(state.reportPdfError, color = VoRed, fontSize = 12.sp, lineHeight = 18.sp)
        }
        if (shareError.isNotBlank()) {
            Text(shareError, color = VoRed, fontSize = 12.sp, lineHeight = 18.sp)
        }

        // Candidates surface as soon as a scan has run — they must never wait
        // on (or be buried inside) the sealed report.
        if (state.g3Candidates.isNotEmpty()) {
            G3CandidateCard(state, viewModel)
        }
        ConstitutionalReviewCard(state, viewModel)

        val report = state.report
        if (report == null) {
            VoCard(title = "FORENSIC REPORT", icon = Icons.Filled.Description) {
                Text(
                    "No report yet. Choose Seal document with forensic report to create a sealed report.",
                    color = VoTextMuted, fontSize = 13.sp
                )
                Spacer(Modifier.height(12.dp))
                VerumPrimaryButton(label = "Start New Scan", onClick = onNewScan)
            }
            PdfPageReviewCard(state, viewModel)
            return@Column
        }

        // The async report generator can replace its reference after the preview.
        // Keep the expanded state across that update.
        val showAllContradictions = rememberSaveable { mutableStateOf(false) }
        val visibleContradictions = if (showAllContradictions.value) {
            report.contradictions
        } else {
            report.contradictions.take(3)
        }

        VoCard(title = report.reference, icon = Icons.Filled.Description) {
            InfoRow("Report reference", report.reference)
            InfoRow("Report SHA-512", report.seal.sha512)
            Text(report.title, color = VoTextPrimary, fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
            Text(report.classification, color = VoRed, fontSize = 11.sp, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(6.dp))
            InfoRow("Jurisdiction", report.jurisdiction)
            report.jurisdictionSource?.let { source ->
                InfoRow(
                    "Governing venue",
                    "${source.venueLabel.ifBlank { source.jurisdiction }} (${source.jurisdiction})"
                )
                InfoRow(
                    "Venue basis",
                    when (source.selectionBasis) {
                        "INVESTIGATOR_SELECTED" -> "Investigator-selected; GPS is context only"
                        "GPS_SUGGESTION" -> "GPS suggestion; confirm independently"
                        "GPS_FALLBACK" -> "GPS could not determine venue"
                        "NO_GPS_FALLBACK" -> "No GPS venue available"
                        else -> "Basis not recorded; confirm independently"
                    }
                )
            }
            InfoRow("Contradictions", report.contradictions.size.toString())
            InfoRow("Seal status", report.seal.status)
            Spacer(Modifier.height(6.dp))
            SelectionContainer {
                Text(report.seal.extendedFooter(), color = VoAccentBlue, fontFamily = JetBrainsMono, fontSize = 10.sp)
            }
            Spacer(Modifier.height(8.dp))
            Text(
                report.executiveSummary,
                color = VoTextMuted,
                fontSize = 13.sp,
                lineHeight = 20.sp
            )
        }

        PdfPageReviewCard(state, viewModel)

        VoCard(title = "SEALED REPORT BODY", icon = Icons.Filled.Description) {
            Text(
                "This text is the report body covered by the displayed SHA-512 seal. Automated screening " +
                    "results are indicators for human review, not proven facts or legal findings.",
                color = VoTextMuted,
                fontSize = 11.sp,
                lineHeight = 17.sp
            )
            Spacer(Modifier.height(8.dp))
            // Quotes and report text leave the app only via the sealed PDF.
                Text(
                    report.body,
                    color = VoTextPrimary,
                    fontFamily = SourceSans,
                    fontSize = 10.sp,
                    lineHeight = 15.sp
                )
        }

        VoCard(
            title = "CONTRADICTION MATRIX · ${report.contradictions.size}",
            icon = Icons.Filled.Person
        ) {
            if (report.contradictions.isEmpty()) {
                Text("No contradictions detected in extracted text only. This is not a clean-content assurance.",
                    color = VoTextMuted, fontSize = 13.sp)
            }
            if (report.contradictions.size > 3) {
                TextButton(
                    onClick = { showAllContradictions.value = !showAllContradictions.value },
                    contentPadding = androidx.compose.foundation.layout.PaddingValues(0.dp)
                ) {
                    Text(
                        if (showAllContradictions.value) "Show fewer findings"
                        else "Show all ${report.contradictions.size} findings",
                        color = VoAccentBlue,
                        fontSize = 12.sp
                    )
                }
            }
            visibleContradictions.forEach { c ->
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 4.dp)
                        .background(VoSurfaceAlt, RoundedCornerShape(12.dp))
                        .border(1.dp, VoBorder, RoundedCornerShape(12.dp))
                        .padding(12.dp)
                ) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(c.contradictionId, color = VoAccentBlue, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                        // Severity as TEXT in the site's accent palette (PD16 — no scores).
                        Text(
                            c.severity.name.replace('_', ' '),
                            color = severityColor(c.severity),
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold,
                            letterSpacing = 0.5.sp
                        )
                    }
                    Text("Person: ${c.respondent} · ${c.personLinkStatus}", color = VoTextPrimary, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                    Spacer(Modifier.height(4.dp))
                    Text("Evidence A: \"${c.claimA.text}\"", color = VoTextPrimary, fontSize = 13.sp, lineHeight = 19.sp)
                    Text("   ${c.claimA.source} · ${if (c.claimA.page > 0) "p${c.claimA.page}" else "page unknown"} · ${if (c.claimA.line > 0) "ln${c.claimA.line}" else "line unknown"}", color = VoTextMuted, fontSize = 11.sp)
                    Text("Evidence B: \"${c.claimB.text}\"", color = VoTextPrimary, fontSize = 13.sp, lineHeight = 19.sp)
                    Text("   ${c.claimB.source} · ${if (c.claimB.page > 0) "p${c.claimB.page}" else "page unknown"} · ${if (c.claimB.line > 0) "ln${c.claimB.line}" else "line unknown"}", color = VoTextMuted, fontSize = 11.sp)
                    Spacer(Modifier.height(4.dp))
                    if (c.legalReferences.isEmpty()) {
                        Text("Legal review required: no verified statute mapping for ${c.jurisdiction}.", color = VoTextMuted, fontSize = 12.sp)
                    } else {
                        c.legalReferences.forEach { legal ->
                            Text("Legal hypothesis: ${legal.citation} (${legal.jurisdiction})", color = VoTextPrimary, fontSize = 12.sp)
                            Text("Official source: ${legal.authoritativeUrl}", color = VoTextMuted, fontSize = 11.sp)
                            if (legal.requiresHumanReview) {
                                Text(
                                    "Human review required: ${legal.reviewNote.ifBlank { "Confirm scope and applicability." }}",
                                    color = VoTextMuted,
                                    fontSize = 11.sp
                                )
                            }
                        }
                    }
                    Text("Automated interpretation, not a legal finding: ${c.legalSignificance}", color = VoTextMuted, fontSize = 12.sp, lineHeight = 18.sp)
                }
            }
        }

        if (report.gemmaNarrative.isNotBlank()) {
            VoCard(title = "NARRATIVE ANALYSIS (GEMMA 3)", icon = Icons.Filled.Description) {
                Text(
                    "Unsealed appendix — narrative written by the on-device report writer from the sealed findings JSON. " +
                        "The sealed report body above remains the sole evidentiary record.",
                    color = VoTextMuted,
                    fontSize = 10.sp
                )
                Spacer(Modifier.height(6.dp))
                Text(report.gemmaNarrative, color = VoTextPrimary, fontSize = 12.sp)
            }
        }

        state.scanResult?.findings?.audio?.let { a ->
            VoCard(title = "AUDIO FORENSICS (B8)", icon = Icons.Filled.GraphicEq) {
                InfoRow("Files", a.filesAnalyzed.toString())
                InfoRow("Speakers", a.speakerCount.toString())
                InfoRow("Transcript", if (a.transcriptionAvailable) "available" else "INSUFFICIENT")
                a.tamperSignals.forEach {
                    Text("[${it.severity}] ${it.type}", color = VoRed, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                }
                a.voiceStress.forEach {
                    Text("Voice stress (${it.speaker}) @${it.timestamp}: ${it.description}", color = VoTextMuted, fontSize = 10.sp)
                }
                if (a.fullTranscript.isNotBlank()) {
                    Spacer(Modifier.height(6.dp))
                    Text(a.fullTranscript, color = VoTextPrimary, fontFamily = SourceSans, fontSize = 9.sp)
                }
            }
        }

        val exhibits = state.scanResult?.findings?.mediaExhibits.orEmpty()
        if (exhibits.isNotEmpty()) {
            VoCard(title = "EVIDENCE EXHIBITS (PHOTO / VIDEO)", icon = Icons.Filled.PhotoCamera) {
                exhibits.forEach { ex ->
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 4.dp)
                            .background(VoSurfaceAlt, RoundedCornerShape(12.dp))
                            .border(1.dp, VoBorder, RoundedCornerShape(12.dp))
                            .padding(12.dp)
                    ) {
                        Text("${ex.exhibitId} · ${ex.kind} · ${ex.fileName}", color = VoAccentBlue, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                        SelectionContainer {
                            Text("SHA-512 ${ex.sha512}", color = VoTextMuted, fontFamily = JetBrainsMono, fontSize = 9.sp)
                        }
                        val g = ex.gps
                        Text(
                            "GPS " + (g?.let { "%.5f, %.5f (${ex.gpsSource})".format(it.latitude, it.longitude) } ?: "NOT RECORDED"),
                            color = VoTextPrimary, fontSize = 11.sp
                        )
                        Text("Captured ${ex.capturedAt}" + (ex.exifTimestamp?.let { " · EXIF $it" } ?: ""), color = VoTextMuted, fontSize = 10.sp)
                        Text("Jurisdiction ${ex.jurisdiction}", color = VoTextMuted, fontSize = 10.sp)
                    }
                }
            }
        }

        VoCard(title = "EXTERNAL LEGAL AUTHORITY CHECK (WEB)", icon = Icons.Filled.Description) {
            Text(
                "External open legal databases only — NOT part of the sealed record. Only legal citation strings leave this device; sealed document text never leaves the phone.",
                color = VoTextMuted,
                fontSize = 11.sp
            )
            val checkReport = state.citationCheckReport
            val checks = checkReport?.results ?: report.citationChecks
            if (checkReport != null) {
                Spacer(Modifier.height(6.dp))
                Text(
                    "Starting jurisdiction: ${checkReport.startingJurisdiction} (${checkReport.startingJurisdictionSource})",
                    color = VoTextPrimary,
                    fontSize = 11.sp
                )
                Text(
                    "Engaged jurisdictions: ${checkReport.engagedJurisdictions.joinToString(", ")} · Checked ${checkReport.checkedAtUtc}",
                    color = VoTextMuted,
                    fontSize = 10.sp
                )
            }
            if (checks.isNotEmpty()) {
                Spacer(Modifier.height(6.dp))
                checks.forEach { item ->
                    val badgeColor = when (item.status) {
                        com.verumomnis.forensic.model.CitationCheckStatus.VERIFIED -> VoAccentBlue
                        com.verumomnis.forensic.model.CitationCheckStatus.MISMATCH -> VoGold
                        com.verumomnis.forensic.model.CitationCheckStatus.NOT_FOUND -> VoTextMuted
                    }
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 4.dp)
                            .background(VoSurfaceAlt, RoundedCornerShape(12.dp))
                            .border(1.dp, VoBorder, RoundedCornerShape(12.dp))
                            .padding(10.dp)
                    ) {
                        Text(
                            "[${item.status.name}] ${item.citation} (${item.jurisdiction})",
                            color = badgeColor,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold
                        )
                        if (item.officialTitle.isNotBlank()) {
                            Text(item.officialTitle, color = VoTextPrimary, fontSize = 11.sp)
                        }
                        if (item.officialCourt.isNotBlank()) {
                            Text("Court / Body: ${item.officialCourt}", color = VoTextMuted, fontSize = 11.sp)
                        }
                        if (item.pinpointRequested.isNotBlank()) {
                            val pp = if (item.pinpointFound.isNotBlank()) "${item.pinpointRequested} — ${item.pinpointFound}" else item.pinpointRequested
                            Text("Pinpoint: $pp", color = VoTextMuted, fontSize = 10.sp)
                        }
                        if (item.note.isNotBlank()) {
                            Text(item.note, color = VoTextPrimary, fontSize = 11.sp)
                        }
                        if (item.sourceUrl.isNotBlank()) {
                            SelectionContainer {
                                Text(
                                    "External source (${item.sourceDatabase}, ${item.checkedAtUtc}): ${item.sourceUrl}",
                                    color = VoTextMuted,
                                    fontFamily = JetBrainsMono,
                                    fontSize = 9.sp
                                )
                            }
                        }
                    }
                }
            }
            Spacer(Modifier.height(8.dp))
            VerumPrimaryButton(
                label = if (state.checkingCitations) "Checking Legal Citations…" else "Check Legal Citations Online",
                onClick = { viewModel.checkCitations() },
                enabled = !state.checkingCitations,
                modifier = Modifier.fillMaxWidth()
            )
        }

        TrustCard(state)

        VoCard(title = "BITCOIN ANCHOR (OpenTimestamps)", icon = Icons.Filled.Link) {
            Text(state.otsStatus, color = VoTextMuted, fontSize = 12.sp)
            state.otsResult?.let { ots ->
                Spacer(Modifier.height(4.dp))
                Text("SHA-256 digest: ${ots.sha256Digest}", color = VoTextPrimary, fontFamily = JetBrainsMono, fontSize = 9.sp)
                Text("Calendars: ${ots.calendarUrls.joinToString(", ").ifEmpty { "—" }}", color = VoTextMuted, fontSize = 10.sp)
                Text("Proof: ${ots.otsProofFile}", color = VoTextMuted, fontSize = 10.sp)
            }
            Spacer(Modifier.height(8.dp))
            VerumPrimaryButton(
                label = if (state.anchoring) "Anchoring…" else "Anchor Seal to Bitcoin",
                onClick = { viewModel.anchorSealToBitcoin() },
                enabled = !state.anchoring,
                modifier = Modifier.fillMaxWidth()
            )
        }
    }
}
