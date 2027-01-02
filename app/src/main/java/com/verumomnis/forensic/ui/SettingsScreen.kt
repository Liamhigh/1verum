package com.verumomnis.forensic.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.verumomnis.forensic.BuildConfig
import com.verumomnis.forensic.core.Constitution
import com.verumomnis.forensic.core.SettingsRepository
import com.verumomnis.forensic.engine.llm.ModelProvisionStatus
import com.verumomnis.forensic.ui.theme.JetBrainsMono
import com.verumomnis.forensic.ui.theme.VoAccentBlue
import com.verumomnis.forensic.ui.theme.VoBorder
import com.verumomnis.forensic.ui.theme.VoGold
import com.verumomnis.forensic.ui.theme.VoRedText
import com.verumomnis.forensic.ui.theme.VoSurface
import com.verumomnis.forensic.ui.theme.VoTextMuted
import com.verumomnis.forensic.ui.theme.VoTextPrimary

@Composable
fun SettingsScreen(
    state: UiState,
    viewModel: VerumViewModel,
    onNavigateConstitution: () -> Unit = {},
    onNavigateSealingGuide: () -> Unit = {}
) {
    val context = LocalContext.current
    val settings = remember { SettingsRepository(context) }
    var ojrsEnabled by remember { mutableStateOf(settings.ojrsEnabled) }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(20.dp)
    ) {
        VoSectionLabel("APPLICATION SETTINGS")
        Spacer(Modifier.height(4.dp))

        // OJRS Settings
        VoCard(title = "ONLINE JUDICIAL RETRIEVAL (OJRS)", icon = Icons.Filled.Settings) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    "Enable legal citation checks across SAFLII, LawLibrary, CourtListener, BAILII, UK National Archives and EUR-Lex. Only citation strings leave the device.",
                    color = VoTextMuted, fontSize = 12.sp, lineHeight = 17.sp
                )
                ToggleSetting("Enable OJRS", ojrsEnabled) {
                    ojrsEnabled = it
                    settings.ojrsEnabled = it
                }
                if (ojrsEnabled) {
                    Text(
                        "✓ OJRS active — online citation checks enabled",
                        color = VoAccentBlue, fontSize = 11.sp, fontWeight = FontWeight.SemiBold, fontFamily = JetBrainsMono
                    )
                }
            }
        }

        // Security & Privacy — honest status (no non-functional toggles)
        VoCard(title = "SECURITY & VAULT PRIVACY", icon = Icons.Filled.Settings) {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                SettingsStatusRow(
                    title = "Evidence retention",
                    detail = "Sealed files stay in your on-device vault until you delete them. Nothing auto-deletes."
                )
                SettingsStatusRow(
                    title = "Device lock",
                    detail = "Protected by your Android screen lock (fingerprint, face or PIN) in Android Settings."
                )
                SettingsStatusRow(
                    title = "Camera & location",
                    detail = "Controlled via Android app permissions. Used only for Seal QR scanning, media capture and optional GPS anchoring."
                )
                SettingsStatusRow(
                    title = "Export policy",
                    detail = "Nothing leaves the app unsealed. Every share passes through the sealed export gate."
                )
            }
        }

        // Model Management
        if (state.models.isNotEmpty()) {
            VoCard(title = "AI ON THIS PHONE (OPTIONAL)", icon = Icons.Filled.Settings) {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        "You do not need this. The forensic engine seals documents and makes its report without it, and " +
                            "another AI can write the full report.\n\nTurn it on if you want an AI to read your documents and " +
                            "answer in the chat without anything leaving this phone. It downloads about 1.3 GB, uses a lot of " +
                            "memory, and can take 30 minutes or more for each report.",
                        color = VoTextMuted, fontSize = 12.sp, lineHeight = 17.sp
                    )
                    if (state.sealForensicRunning) {
                        Text("You can change this when the report being made is finished.", color = VoTextPrimary, fontSize = 12.sp)
                    } else {
                        ToggleSetting("Use the AI on this phone", state.phoneAiEnabled) { viewModel.setPhoneAi(it) }
                    }
                    if (!state.phoneAiEnabled && !state.sealForensicRunning && state.phoneAiBytes > 0) {
                        SettingsActionLink(
                            label = "Remove its files (frees ${com.verumomnis.forensic.engine.llm.ModelDownloadPolicy.megabytes(state.phoneAiBytes)})",
                            onClick = { viewModel.removePhoneAiFiles() }
                        )
                    }
                    if (state.phoneAiEnabled) state.models.forEach { model ->
                        val loaded = model.name in state.modelsLoaded
                        val progress = state.modelDownloadProgress[model.name]
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .shadow(1.dp, RoundedCornerShape(8.dp))
                                .background(VoSurface, RoundedCornerShape(8.dp))
                                .border(1.dp, VoBorder, RoundedCornerShape(8.dp))
                                .padding(10.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Text(model.name, color = VoTextPrimary, fontWeight = FontWeight.SemiBold, fontSize = 12.sp)
                            Text(
                                "${model.role} · " + when {
                                    loaded -> "Loaded, running on-device"
                                    state.modelProvision.detail.isNotBlank() -> state.modelProvision.detail
                                    else -> "Not downloaded"
                                },
                                color = when {
                                    loaded -> VoGold
                                    state.modelProvision.state == ModelProvisionStatus.State.FAILED -> VoRedText
                                    else -> VoTextMuted
                                },
                                fontSize = 10.sp, fontFamily = JetBrainsMono
                            )
                            if (!loaded && progress != null && progress < 1f && state.modelProvision.state == ModelProvisionStatus.State.RUNNING) {
                                LinearProgressIndicator(
                                    progress = { progress },
                                    modifier = Modifier.fillMaxWidth(),
                                    color = VoAccentBlue,
                                    trackColor = VoBorder
                                )
                            }
                        }
                    }
                    if (state.phoneAiEnabled) Text(
                        "It downloads by itself on Wi-Fi. On mobile data the app asks first.",
                        color = VoTextMuted, fontSize = 11.sp, lineHeight = 15.sp
                    )
                    if (state.phoneAiEnabled && state.modelProvision.state == ModelProvisionStatus.State.WAITING_FOR_WIFI) {
                        SettingsActionLink(
                            label = "▶ Download now on mobile data",
                            onClick = { viewModel.useMobileDataForModel() }
                        )
                    }
                    if (state.phoneAiEnabled && state.modelsLoaded.isEmpty()) SettingsActionLink(
                        label = "▶ Try the download again now",
                        onClick = { viewModel.downloadAndLoadModels() }
                    )
                }
            }
        }

        // Constitution Viewer
        VoCard(title = "GOVERNANCE", icon = Icons.Filled.Settings) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    "Verum Omnis Constitution v8.0 (earlier versions v6.1 and v6.0 also available)",
                    color = VoTextPrimary, fontWeight = FontWeight.SemiBold, fontSize = 12.sp, fontFamily = JetBrainsMono
                )
                Text(
                    "Read the binding principles and rules governing this forensic engine.",
                    color = VoTextMuted, fontSize = 12.sp, lineHeight = 17.sp
                )
                SettingsActionLink(
                    label = "▶ View Constitution",
                    onClick = onNavigateConstitution
                )
                Text(
                    "Read how a seal, its certificates and verification work.",
                    color = VoTextMuted, fontSize = 12.sp, lineHeight = 17.sp
                )
                SettingsActionLink(
                    label = "▶ How cryptographic sealing works",
                    onClick = onNavigateSealingGuide
                )
            }
        }

        // About
        VoCard(title = "ABOUT", icon = Icons.Filled.Settings) {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                SettingsInfoRow("Version", BuildConfig.VERSION_NAME)
                SettingsInfoRow("Build", BuildConfig.BUILD_TIME.take(10))
                SettingsInfoRow("Constitution", "v${Constitution.VERSION}")
                SettingsInfoRow("Device", state.deviceTier.name)
                SettingsInfoRow("RAM", "${state.deviceRamGb} GB")
                Spacer(Modifier.height(4.dp))
                Text(
                    "Truth for All.",
                    color = VoGold, fontWeight = FontWeight.SemiBold, fontSize = 12.sp, fontFamily = JetBrainsMono
                )
            }
        }

        Spacer(Modifier.height(16.dp))
    }
}

@Composable
private fun SettingsStatusRow(title: String, detail: String) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(title, color = VoTextPrimary, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
        Text(detail, color = VoTextMuted, fontSize = 12.sp, lineHeight = 17.sp)
    }
}

@Composable
private fun SettingsActionLink(label: String, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .clip(RoundedCornerShape(8.dp))
            .clickable(onClick = onClick)
            .padding(vertical = 12.dp, horizontal = 4.dp),
        contentAlignment = Alignment.CenterStart
    ) {
        Text(
            label,
            color = VoAccentBlue,
            fontSize = 13.sp,
            fontWeight = FontWeight.SemiBold
        )
    }
}

@Composable
private fun ToggleSetting(label: String, checked: Boolean, onCheckedChange: (Boolean) -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .clip(RoundedCornerShape(8.dp))
            .clickable { onCheckedChange(!checked) }
            .padding(vertical = 6.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(label, color = VoTextPrimary, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
        Checkbox(
            checked = checked,
            onCheckedChange = onCheckedChange,
            colors = CheckboxDefaults.colors(
                checkedColor = VoGold,
                uncheckedColor = VoTextMuted
            )
        )
    }
}

@Composable
private fun SettingsInfoRow(label: String, value: String) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text(label + ":", color = VoTextMuted, fontSize = 12.sp, modifier = Modifier.weight(0.4f))
        Text(value, color = VoTextPrimary, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, fontFamily = JetBrainsMono, modifier = Modifier.weight(0.6f))
    }
}
