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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Cancel
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Verified
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.verumomnis.forensic.research.ResearchProgress
import com.verumomnis.forensic.research.SealedDeepResearchResult
import com.verumomnis.forensic.ui.theme.JetBrainsMono
import com.verumomnis.forensic.ui.theme.VoAccentBlue
import com.verumomnis.forensic.ui.theme.VoBackground
import com.verumomnis.forensic.ui.theme.VoBlueBorder
import com.verumomnis.forensic.ui.theme.VoBorder
import com.verumomnis.forensic.ui.theme.VoGold
import com.verumomnis.forensic.ui.theme.VoGreen
import com.verumomnis.forensic.ui.theme.VoHeading
import com.verumomnis.forensic.ui.theme.VoPanel
import com.verumomnis.forensic.ui.theme.VoPanelBorder
import com.verumomnis.forensic.ui.theme.VoTextBody
import com.verumomnis.forensic.ui.theme.VoTextMuted
import com.verumomnis.forensic.ui.theme.VoTextPrimary

@Composable
fun DeepResearchPromptDialog(
    initialQuestion: String,
    defaultJurisdiction: String,
    hasVaultDocuments: Boolean,
    onDismiss: () -> Unit,
    onStart: (question: String, jurisdiction: String, includeVaultDocs: Boolean) -> Unit
) {
    var question by remember { mutableStateOf(initialQuestion) }
    var jurisdiction by remember { mutableStateOf(defaultJurisdiction.ifBlank { "Global" }) }
    var includeVault by remember { mutableStateOf(false) }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = VoPanel,
        title = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Filled.Search, contentDescription = null, tint = VoGold, modifier = Modifier.size(20.dp))
                Spacer(Modifier.width(8.dp))
                Text("Deep Research Report", color = VoHeading, fontWeight = FontWeight.Bold, fontSize = 17.sp)
            }
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    "Searches free public sources (DuckDuckGo, Wikipedia, GDELT, legal databases) and synthesises an anchored paralegal report on your device. Automatically sealed (VO-SEAL2) and anchored via OpenTimestamps before sharing.",
                    color = VoTextMuted, fontSize = 12.sp, lineHeight = 17.sp
                )
                OutlinedTextField(
                    value = question,
                    onValueChange = { question = it },
                    label = { Text("Research question") },
                    placeholder = { Text("e.g. Statutory response deadlines under PAIA") },
                    modifier = Modifier.fillMaxWidth(),
                    minLines = 2,
                    maxLines = 4
                )
                OutlinedTextField(
                    value = jurisdiction,
                    onValueChange = { jurisdiction = it },
                    label = { Text("Jurisdiction") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                if (hasVaultDocuments) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(checked = includeVault, onCheckedChange = { includeVault = it })
                        Text(
                            "Include my sealed vault documents (processed on-device only)",
                            color = VoTextPrimary, fontSize = 12.sp, lineHeight = 16.sp
                        )
                    }
                }
            }
        },
        confirmButton = {
            Button(
                enabled = question.isNotBlank(),
                onClick = { onStart(question.trim(), jurisdiction.trim().ifBlank { "Global" }, includeVault) },
                colors = ButtonDefaults.buttonColors(containerColor = VoGold, contentColor = VoBackground)
            ) { Text("Run & Seal", fontWeight = FontWeight.Bold) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel", color = VoTextMuted) }
        }
    )
}

@Composable
fun DeepResearchProgressCard(
    progress: ResearchProgress,
    onCancel: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 6.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(VoPanel)
            .border(1.dp, VoBlueBorder, RoundedCornerShape(14.dp))
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Filled.Search, contentDescription = null, tint = VoGold, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text("DEEP RESEARCH · ON-DEVICE", color = VoGold, fontFamily = JetBrainsMono, fontSize = 10.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.2.sp)
            }
            Text("${progress.completedSteps}/${progress.totalSteps}", color = VoAccentBlue, fontFamily = JetBrainsMono, fontSize = 11.sp)
        }

        Text(progress.stage.label, color = VoHeading, fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
        Text(progress.detail, color = VoTextBody, fontSize = 12.sp, lineHeight = 17.sp)

        LinearProgressIndicator(
            progress = { progress.fraction },
            modifier = Modifier.fillMaxWidth().height(6.dp).clip(RoundedCornerShape(3.dp)),
            color = VoGold,
            trackColor = VoBorder
        )

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                "Sources found: ${progress.sourcesFound} · Read: ${progress.sourcesRead}",
                color = VoTextMuted, fontFamily = JetBrainsMono, fontSize = 10.sp
            )
            OutlinedButton(
                onClick = onCancel,
                shape = RoundedCornerShape(8.dp)
            ) {
                Icon(Icons.Filled.Cancel, contentDescription = null, tint = VoTextMuted, modifier = Modifier.size(15.dp))
                Spacer(Modifier.width(4.dp))
                Text("Cancel", color = VoTextPrimary, fontSize = 12.sp)
            }
        }
    }
}

/**
 * Read-only card for a completed sealed deep research report.
 * No SelectionContainer is used on report text: quotes leave the app only via the sealed PDF.
 */
@Composable
fun DeepResearchResultCard(
    result: SealedDeepResearchResult,
    statusNotice: String = "",
    onOpenSealedPdf: () -> Unit,
    onShareSealedPdf: () -> Unit,
    onRetryOts: () -> Unit
) {
    val r = result.report
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 6.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(VoPanel)
            .border(1.dp, if (result.canShareNow) VoGold else VoPanelBorder, RoundedCornerShape(14.dp))
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Filled.Verified, contentDescription = null, tint = VoGold, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Text("SEALED DEEP RESEARCH REPORT", color = VoGold, fontFamily = JetBrainsMono, fontSize = 10.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.2.sp)
        }

        Text(r.question, color = VoHeading, fontWeight = FontWeight.Bold, fontSize = 14.sp, lineHeight = 19.sp)
        Text(
            "Seal: ${result.sealId} · SHA-512: ${result.sha512.take(16)}… · ${r.generatedSast}",
            color = VoAccentBlue, fontFamily = JetBrainsMono, fontSize = 10.sp
        )
        Text(
            "Anchored findings: ${r.findings.size} · External web sources: ${r.externalSources.size} · Sealed vault docs: ${r.sealedVaultSources.size}",
            color = VoTextMuted, fontSize = 11.sp
        )

        // OpenTimestamps gate status banner
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(8.dp))
                .background(if (result.canShareNow) VoGreen.copy(alpha = 0.14f) else VoGold.copy(alpha = 0.14f))
                .padding(horizontal = 10.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                Icons.Filled.Lock,
                contentDescription = null,
                tint = if (result.canShareNow) VoGreen else VoGold,
                modifier = Modifier.size(15.dp)
            )
            Spacer(Modifier.width(8.dp))
            Text(
                result.otsMessage,
                color = if (result.canShareNow) VoGreen else VoGold,
                fontSize = 11.sp,
                lineHeight = 15.sp
            )
        }

        if (r.summaryPoints.isNotEmpty()) {
            Text("ANCHORED SUMMARY (READ-ONLY)", color = VoAccentBlue, fontFamily = JetBrainsMono, fontSize = 10.sp, letterSpacing = 1.sp)
            r.summaryPoints.take(3).forEach { pt ->
                Text("· $pt", color = VoTextBody, fontSize = 12.sp, lineHeight = 17.sp)
            }
        }

        if (r.whatSourcesDoNotShow.isNotEmpty()) {
            Text("WHAT THE SOURCES DO NOT SHOW", color = VoTextMuted, fontFamily = JetBrainsMono, fontSize = 10.sp, letterSpacing = 1.sp)
            r.whatSourcesDoNotShow.take(2).forEach { gap ->
                Text("· $gap", color = VoTextMuted, fontSize = 11.sp, lineHeight = 16.sp)
            }
        }

        if (statusNotice.isNotBlank()) {
            Text(statusNotice, color = VoGold, fontSize = 11.sp)
        }

        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(
                enabled = result.canShareNow,
                onClick = onOpenSealedPdf,
                modifier = Modifier.weight(1f),
                colors = ButtonDefaults.buttonColors(containerColor = VoGold, contentColor = VoBackground),
                shape = RoundedCornerShape(10.dp)
            ) {
                Icon(Icons.Filled.Description, contentDescription = null, modifier = Modifier.size(15.dp))
                Spacer(Modifier.width(5.dp))
                Text("Open PDF", fontSize = 12.sp, fontWeight = FontWeight.Bold)
            }
            OutlinedButton(
                enabled = result.canShareNow,
                onClick = onShareSealedPdf,
                modifier = Modifier.weight(1f),
                shape = RoundedCornerShape(10.dp)
            ) {
                Icon(Icons.Filled.Share, contentDescription = null, tint = if (result.canShareNow) VoAccentBlue else VoTextMuted, modifier = Modifier.size(15.dp))
                Spacer(Modifier.width(5.dp))
                Text("Share sealed", color = if (result.canShareNow) VoTextPrimary else VoTextMuted, fontSize = 12.sp)
            }
        }

        if (!result.canShareNow) {
            OutlinedButton(
                onClick = onRetryOts,
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(10.dp)
            ) {
                Icon(Icons.Filled.Refresh, contentDescription = null, tint = VoGold, modifier = Modifier.size(15.dp))
                Spacer(Modifier.width(6.dp))
                Text("Retry OpenTimestamps anchor to unlock sharing", color = VoGold, fontSize = 12.sp)
            }
        }

        Text(
            "Nothing leaves the app unsealed. Quotes and citations are exported only inside this VO-SEAL2 sealed PDF.",
            color = VoTextMuted, fontSize = 10.sp, lineHeight = 14.sp
        )
    }
}
