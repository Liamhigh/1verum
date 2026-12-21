package com.verumomnis.forensic.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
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
import com.verumomnis.forensic.engine.ai.ConstitutionalReviewStore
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
    val candidates = result.manifest.findings.map { it.candidate }
    if (candidates.isEmpty()) return

    VoCard(title = "FIFTH EDITION HUMAN REVIEW", icon = Icons.Filled.Description) {
        Text(
            "The AI report stays withheld until every surviving finding has an identifiable human " +
                "review and a complete verified legal reference. Read every supplied sealed context before attesting.",
            color = VoTextMuted,
            fontSize = 11.sp,
            lineHeight = 17.sp
        )
        Text("Status: ${result.status}", color = VoAccentBlue, fontSize = 11.sp)
        result.withholdingReasons.forEach { reason ->
            Text(reason, color = VoRed, fontSize = 10.sp, lineHeight = 15.sp)
        }
        candidates.forEachIndexed { index, candidate ->
            HumanReviewForm(
                number = index + 1,
                candidate = candidate,
                onSave = { review -> viewModel.saveConstitutionalReview(candidate, review) }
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
    candidate: Candidate,
    onSave: (ReviewResult) -> Unit
) {
    val key = ConstitutionalReviewStore.candidateKey(candidate)
    var verdict by remember(key) { mutableStateOf("") }
    var reviewer by remember(key) { mutableStateOf("") }
    var reasons by remember(key) { mutableStateOf("") }
    var citation by remember(key) { mutableStateOf("") }
    var section by remember(key) { mutableStateOf("") }
    var jurisdiction by remember(key) { mutableStateOf("") }
    var authoritativeUrl by remember(key) { mutableStateOf("") }
    var verifiedBy by remember(key) { mutableStateOf("") }
    val complete = verdict.isNotBlank() && reviewer.isNotBlank() && reasons.isNotBlank() &&
        citation.isNotBlank() && section.isNotBlank() && jurisdiction.isNotBlank() &&
        authoritativeUrl.trim().startsWith("https://") && verifiedBy.isNotBlank()

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 6.dp)
            .background(VoSurfaceAlt, RoundedCornerShape(12.dp))
            .border(1.dp, VoBorder, RoundedCornerShape(12.dp))
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(7.dp)
    ) {
        Text("[${candidate.classification}] $number. ${candidate.title}", color = VoTextPrimary,
            fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
        Text("A — ${candidate.actorA}, ${candidate.sideA.documentId} page ${candidate.sideA.page}:\n\"${candidate.sideA.sourceText}\"",
            color = VoTextPrimary, fontSize = 11.sp, lineHeight = 17.sp)
        candidate.sideB?.let { sideB ->
            Text("B — ${candidate.actorB}, ${sideB.documentId} page ${sideB.page}:\n\"${sideB.sourceText}\"",
                color = VoTextPrimary, fontSize = 11.sp, lineHeight = 17.sp)
        }
        Text("Review verdict — required", color = VoTextMuted, fontSize = 10.sp)
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf("PASS", "FAIL", "INSUFFICIENT").forEach { option ->
                TextButton(onClick = { verdict = option }) {
                    Text(option, color = if (verdict == option) VoGold else VoAccentBlue,
                        fontSize = 10.sp, fontWeight = if (verdict == option) FontWeight.Bold else FontWeight.Normal)
                }
            }
        }
        ReviewField(reviewer, { reviewer = it }, "Reviewer identity")
        ReviewField(reasons, { reasons = it }, "Context and decision reasons")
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
                    legalReferences = listOf(VerifiedLegalReference(
                        citation = citation.trim(),
                        section = section.trim(),
                        jurisdiction = jurisdiction.trim(),
                        authoritativeUrl = authoritativeUrl.trim(),
                        verifiedBy = verifiedBy.trim(),
                        verifiedAt = timestamp
                    ))
                ))
            },
            enabled = complete,
            modifier = Modifier.fillMaxWidth()
        )
        if (!complete) {
            Text("All review and legal-attestation fields are required. No field is completed by AI.",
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
