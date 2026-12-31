package com.verumomnis.forensic.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Person
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.verumomnis.forensic.model.ExtractedPerson
import com.verumomnis.forensic.model.ForensicReport
import com.verumomnis.forensic.model.Severity
import com.verumomnis.forensic.ui.theme.JetBrainsMono
import com.verumomnis.forensic.ui.theme.VoBorder
import com.verumomnis.forensic.ui.theme.VoHeading
import com.verumomnis.forensic.ui.theme.VoRed
import com.verumomnis.forensic.ui.theme.VoSurface
import com.verumomnis.forensic.ui.theme.VoTextMuted
import com.verumomnis.forensic.ui.theme.VoTextPrimary

@Composable
fun ActorProfileScreen(state: UiState) {
    val report = state.report

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(24.dp)
    ) {
        if (report == null) {
            VoCard(title = "ACTOR PROFILES", icon = Icons.Filled.Person) {
                Text(
                    "No report generated yet. Start a forensic scan to see person profiles.",
                    color = VoTextMuted, fontSize = 13.sp, lineHeight = 16.sp
                )
            }
            return@Column
        }

        VoCard(title = "ACTOR PROFILES", icon = Icons.Filled.Person) {
            Text(
                "Per-person evidence summary extracted from sealed evidence. Shows anchored mentions and recorded contradictions for human review — never a verdict or accusation.",
                color = VoTextMuted, fontSize = 12.sp, lineHeight = 16.sp
            )
            Spacer(Modifier.height(8.dp))
            Text(
                "Includes behavioral patterns, financial anomalies, and evidence mentions.",
                color = VoTextMuted, fontSize = 11.sp, fontWeight = FontWeight.SemiBold, fontFamily = JetBrainsMono
            )
        }

        if (report.extractedPersons.isEmpty()) {
            VoCard(title = "PERSONS", icon = Icons.Filled.Person) {
                Text("No persons extracted.", color = VoTextMuted, fontSize = 13.sp)
            }
            return@Column
        }

        VoSectionLabel("${report.extractedPersons.size} individuals · ${report.contradictions.size} contradictions")
        Spacer(Modifier.height(8.dp))

        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            report.extractedPersons.forEach { person ->
                PersonProfileCard(person, report)
            }
        }
    }
}

@Composable
private fun PersonProfileCard(person: ExtractedPerson, report: ForensicReport?) {
    val levelBadge = buildContradictionLevelBadge(person, report)
    val levelColor = buildContradictionLevelColor(person, report)
    var detailsExpanded by remember { mutableStateOf(false) }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .shadow(2.dp, RoundedCornerShape(12.dp))
            .background(VoSurface, RoundedCornerShape(12.dp))
            .border(1.dp, VoBorder, RoundedCornerShape(12.dp))
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    person.name,
                    color = VoHeading,
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 14.sp,
                    fontFamily = JetBrainsMono
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    person.role.name.replace("_", " "),
                    color = VoTextMuted, fontSize = 11.sp
                )
            }
            Row(
                modifier = Modifier
                    .background(levelColor.copy(alpha = 0.15f), RoundedCornerShape(8.dp))
                    .border(1.dp, levelColor.copy(alpha = 0.4f), RoundedCornerShape(8.dp))
                    .padding(10.dp, 6.dp),
                horizontalArrangement = Arrangement.Center
            ) {
                Text(
                    levelBadge,
                    color = levelColor, fontSize = 10.sp, fontWeight = FontWeight.Bold, letterSpacing = 0.5.sp
                )
            }
        }

        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            person.age?.let {
                ActorInfoRow("Age", it.toString())
            }
            person.idNumber?.let {
                ActorInfoRow("ID", it.take(8) + "..." )
            }
            person.address?.let {
                ActorInfoRow("Address", it)
            }
            if (person.context.isNotEmpty()) {
                ActorInfoRow("Context", person.context)
            }
        }

        if (report != null) {
            Spacer(Modifier.height(4.dp))
            val personContradictions = report.contradictions.filter {
                it.anchoredPerson?.name == person.name || it.respondent == person.name
            }
            if (personContradictions.isNotEmpty()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .background(VoRed.copy(alpha = 0.08f), RoundedCornerShape(8.dp))
                        .border(1.dp, VoRed.copy(alpha = 0.3f), RoundedCornerShape(8.dp))
                        .clickable { detailsExpanded = !detailsExpanded }
                        .padding(12.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        "${personContradictions.size} contradiction${if (personContradictions.size > 1) "s" else ""}",
                        color = VoTextPrimary, fontSize = 12.sp, fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        if (detailsExpanded) "▼ Hide details" else "▶ Details",
                        color = VoRed, fontSize = 11.sp, fontWeight = FontWeight.Bold
                    )
                }
                if (detailsExpanded) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(VoSurface, RoundedCornerShape(8.dp))
                            .border(1.dp, VoBorder, RoundedCornerShape(8.dp))
                            .padding(10.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        personContradictions.forEach { c ->
                            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text(
                                    "${c.contradictionId} · ${c.severity.name}",
                                    color = VoRed,
                                    fontSize = 10.sp,
                                    fontWeight = FontWeight.Bold,
                                    fontFamily = JetBrainsMono
                                )
                                Text(
                                    "${c.claimA.text} ↔ ${c.claimB.text}",
                                    color = VoTextPrimary,
                                    fontSize = 11.sp,
                                    lineHeight = 15.sp
                                )
                                val anchorA = if (c.claimA.page > 0) "${c.claimA.source} p.${c.claimA.page}" else c.claimA.source
                                val anchorB = if (c.claimB.page > 0) "${c.claimB.source} p.${c.claimB.page}" else c.claimB.source
                                if (anchorA.isNotBlank() || anchorB.isNotBlank()) {
                                    Text(
                                        listOf(anchorA, anchorB).filter { it.isNotBlank() }.joinToString(" / "),
                                        color = VoTextMuted,
                                        fontSize = 10.sp,
                                        fontFamily = JetBrainsMono
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ActorInfoRow(label: String, value: String) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text(label + ":", color = VoTextMuted, fontSize = 11.sp, modifier = Modifier.weight(0.35f))
        Text(value, color = VoTextPrimary, fontSize = 11.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(0.65f))
    }
}

private fun buildContradictionLevelBadge(person: ExtractedPerson, report: ForensicReport?): String {
    if (report == null) return "—"

    val contradictionsCount = report.contradictions.count {
        it.anchoredPerson?.name == person.name || it.respondent == person.name
    }

    val criticalCount = report.contradictions.count {
        (it.anchoredPerson?.name == person.name || it.respondent == person.name) &&
        it.severity == Severity.CRITICAL
    }

    return when {
        criticalCount > 0 -> "CRITICAL"
        contradictionsCount > 5 -> "HIGH"
        contradictionsCount > 2 -> "MODERATE"
        contradictionsCount > 0 -> "LOW"
        else -> "INSUFFICIENT"
    }
}

private fun buildContradictionLevelColor(person: ExtractedPerson, report: ForensicReport?): Color {
    // Site palette only (PD16): red family / gold / blue — no off-palette oranges.
    return com.verumomnis.forensic.ui.theme.severityColor(buildContradictionLevelBadge(person, report))
}
