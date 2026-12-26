package com.verumomnis.forensic.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Description
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.verumomnis.forensic.engine.ai.Candidate
import com.verumomnis.forensic.engine.ai.ConstitutionalExtractionEngine
import com.verumomnis.forensic.engine.ai.ConstitutionalReviewStore
import com.verumomnis.forensic.engine.ai.Finding
import com.verumomnis.forensic.engine.ai.ReviewResult
import com.verumomnis.forensic.engine.ai.VerifiedLegalReference
import com.verumomnis.forensic.ui.theme.VoAccentBlue
import com.verumomnis.forensic.ui.theme.VoBorder
import com.verumomnis.forensic.ui.theme.VoGold
import com.verumomnis.forensic.ui.theme.VoRed
import com.verumomnis.forensic.ui.theme.VoSurfaceAlt
import com.verumomnis.forensic.ui.theme.VoTextMuted
import com.verumomnis.forensic.ui.theme.VoTextPrimary
import java.time.Instant

@Composable
fun ConstitutionalReviewCard(state: UiState, viewModel: VerumViewModel) {
    val result = state.scanResult?.constitutionalAiResult ?: return
    if (result.manifest.findings.isEmpty()) return

    VoCard(title = "HYBRID PROTOCOL v2 — HUMAN REVIEW AND RELEASE", icon = Icons.Filled.Description) {
        Text(
            "Hybrid Protocol v3-4 (VO-33126E9986AC) produces The Report and The Ledger; both stay readable " +
                "regardless of review state, and no entry is deleted (re-tiered to [I] context or flagged with reasons). " +
                "The release gate stays CLOSED until identifiable humans review and release the output. " +
                "Step 4: the investigator of record reviews the paralegal AI's anchored " +
                "candidates and takes responsibility for the review. CONSTITUTIONALLY VERIFIED requires both " +
                "antithesis PASS and human review PASS (never INSUFFICIENT). LEGALLY MATERIAL additionally " +
                "requires explicit human materiality attestation and complete verified legal references.",
            color = VoTextMuted,
            fontSize = 11.sp,
            lineHeight = 17.sp
        )
        Text("Run status: ${result.status}", color = VoAccentBlue, fontSize = 11.sp)
        result.withholdingReasons.forEach { reason ->
            Text(reason, color = VoRed, fontSize = 10.sp, lineHeight = 15.sp)
        }
        result.manifest.findings.forEachIndexed { index, finding ->
            HumanReviewForm(
                number = index + 1,
                finding = finding,
                onSave = { review -> viewModel.saveConstitutionalReview(finding.candidate, review) }
            )
        }
        VerumPrimaryButton(
            label = "Apply saved reviews & rerun AI checks",
            onClick = viewModel::applyConstitutionalReviews,
            modifier = Modifier.fillMaxWidth()
        )
    }
}

@Composable
private fun HumanReviewForm(
    number: Int,
    finding: Finding,
    onSave: (ReviewResult) -> Unit
) {
    val candidate: Candidate = finding.candidate
    val key = ConstitutionalReviewStore.candidateKey(candidate)
    val existing = finding.review
    var verdict by remember(key) { mutableStateOf(existing?.verdict ?: "") }
    var reviewer by remember(key) { mutableStateOf(existing?.reviewer ?: "") }
    var reasons by remember(key) { mutableStateOf(existing?.reasons?.joinToString("\n") ?: "") }
    var legallyMaterial by remember(key) { mutableStateOf(existing?.legallyMaterial ?: false) }
    var citation by remember(key) { mutableStateOf(existing?.legalReferences?.firstOrNull()?.citation ?: "") }
    var section by remember(key) { mutableStateOf(existing?.legalReferences?.firstOrNull()?.section ?: "") }
    var jurisdiction by remember(key) { mutableStateOf(existing?.legalReferences?.firstOrNull()?.jurisdiction ?: "") }
    var authoritativeUrl by remember(key) { mutableStateOf(existing?.legalReferences?.firstOrNull()?.authoritativeUrl ?: "") }
    var verifiedBy by remember(key) { mutableStateOf(existing?.legalReferences?.firstOrNull()?.verifiedBy ?: "") }
    val lawComplete = citation.isNotBlank() && section.isNotBlank() && jurisdiction.isNotBlank() &&
        authoritativeUrl.trim().startsWith("https://") && verifiedBy.isNotBlank()
    val complete = verdict in setOf("PASS", "FAIL", "INSUFFICIENT") && reviewer.isNotBlank() && reasons.isNotBlank() &&
        (!legallyMaterial || lawComplete)

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 6.dp)
            .background(VoSurfaceAlt, RoundedCornerShape(12.dp))
            .border(1.dp, VoBorder, RoundedCornerShape(12.dp))
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(7.dp)
    ) {
        Text("[${candidate.classification}] $number. ${candidate.title} (${candidate.track})", color = VoTextPrimary,
            fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
        Text("Engine state: ${finding.states.engineState}", color = VoTextPrimary, fontSize = 11.sp)
        Text("Constitutional state: ${finding.states.constitutionalState}", color = VoGold, fontSize = 11.sp)
        if (finding.contextTier == "I") {
            Text("[I] context — held with reason, never cut: ${finding.contextReason}", color = VoTextMuted, fontSize = 10.sp, lineHeight = 15.sp)
        }
        Text("Materiality state: ${finding.states.materialityState}", color = VoTextPrimary, fontSize = 11.sp)
        Text("A — ${candidate.actorA}, ${candidate.sideA.documentId} page ${candidate.sideA.page}:\n\"${candidate.sideA.sourceText}\"",
            color = VoTextPrimary, fontSize = 11.sp, lineHeight = 17.sp)
        candidate.sideB?.let { sideB ->
            Text("B — ${candidate.actorB}, ${sideB.documentId} page ${sideB.page}:\n\"${sideB.sourceText}\"",
                color = VoTextPrimary, fontSize = 11.sp, lineHeight = 17.sp)
        }
        if (candidate.tamperStatus != "NOT_CLAIMED") {
            Text("Tamper status: ${candidate.tamperStatus} — ${candidate.tamperSignalNote}",
                color = VoAccentBlue, fontSize = 10.sp, lineHeight = 15.sp)
        }
        Text("Antithesis: ${finding.antithesis.verdict} — ${finding.antithesis.reasons.joinToString(" ")}",
            color = VoTextMuted, fontSize = 10.sp, lineHeight = 15.sp)
        Text("Review verdict — required (INSUFFICIENT never promotes to verified)", color = VoTextMuted, fontSize = 10.sp)
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf("PASS", "FAIL", "INSUFFICIENT").forEach { option ->
                TextButton(
                    onClick = { verdict = option },
                    modifier = Modifier.heightIn(min = 44.dp)
                ) {
                    Text(option, color = if (verdict == option) VoGold else VoAccentBlue,
                        fontSize = 10.sp, fontWeight = if (verdict == option) FontWeight.Bold else FontWeight.Normal)
                }
            }
        }
        ReviewField(reviewer, { reviewer = it }, "Reviewer identity (investigator of record)")
        ReviewField(reasons, { reasons = it }, "Context and decision reasons")
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 44.dp)
                .clickable { legallyMaterial = !legallyMaterial }
                .padding(vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(if (legallyMaterial) "[X]" else "[  ]", color = VoGold, fontWeight = FontWeight.Bold)
            Text("Attest LEGALLY MATERIAL (requires complete verified legal references below)",
                color = VoTextPrimary, fontSize = 11.sp)
        }
        ReviewField(citation, { citation = it }, "Verified Act / citation")
        ReviewField(section, { section = it }, "Exact section")
        ReviewField(jurisdiction, { jurisdiction = it }, "Jurisdiction")
        ReviewField(authoritativeUrl, { authoritativeUrl = it }, "Authoritative HTTPS source")
        ReviewField(verifiedBy, { verifiedBy = it }, "Legal reference verified by")
        VerumSecondaryButton(
            label = "Save source-bound review",
            onClick = {
                val timestamp = Instant.now().toString()
                onSave(ReviewResult(
                    verdict = verdict,
                    reasons = listOf(reasons.trim()),
                    reviewer = reviewer.trim(),
                    reviewedAt = timestamp,
                    legalReferences = if (lawComplete) listOf(VerifiedLegalReference(
                        citation = citation.trim(),
                        section = section.trim(),
                        jurisdiction = jurisdiction.trim(),
                        authoritativeUrl = authoritativeUrl.trim(),
                        verifiedBy = verifiedBy.trim(),
                        verifiedAt = timestamp
                    )) else emptyList(),
                    legallyMaterial = legallyMaterial && verdict == "PASS"
                ))
            },
            enabled = complete,
            modifier = Modifier.fillMaxWidth()
        )
        if (!complete) {
            Text("Reviewer identity, reasons and verdict are required. Legal fields are mandatory only when LEGALLY MATERIAL is attested.",
                color = VoTextMuted, fontSize = 9.sp, lineHeight = 14.sp)
        }
    }
}

@Composable
private fun ReviewField(value: String, onChange: (String) -> Unit, label: String) {
    OutlinedTextField(
        value = value,
        onValueChange = onChange,
        label = { Text(label) },
        modifier = Modifier.fillMaxWidth(),
        singleLine = false
    )
}
