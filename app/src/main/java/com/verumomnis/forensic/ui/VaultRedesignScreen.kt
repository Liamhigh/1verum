package com.verumomnis.forensic.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.text
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.verumomnis.forensic.R
import com.verumomnis.forensic.ui.theme.Cormorant
import com.verumomnis.forensic.ui.theme.JetBrainsMono
import com.verumomnis.forensic.ui.theme.SourceSans
import com.verumomnis.forensic.ui.theme.VoAccentBlue
import com.verumomnis.forensic.ui.theme.VoBackground
import com.verumomnis.forensic.ui.theme.VoBlueBorder
import com.verumomnis.forensic.ui.theme.VoGold
import com.verumomnis.forensic.ui.theme.VoGreen
import com.verumomnis.forensic.ui.theme.VoHeading
import com.verumomnis.forensic.ui.theme.VoPanel
import com.verumomnis.forensic.ui.theme.VoPanelBorder
import com.verumomnis.forensic.ui.theme.VoPanelRaised
import com.verumomnis.forensic.ui.theme.VoRed
import com.verumomnis.forensic.ui.theme.VoRedText
import com.verumomnis.forensic.ui.theme.VoTextBody
import com.verumomnis.forensic.ui.theme.VoTextMuted

private enum class VaultFilter(val label: String) {
    ALL("All bundles"),
    EVIDENCE("Sealed evidence"),
    REPORTS("Reports"),
    CERTIFICATES("Certificates"),
    TIMESTAMPS("Timestamp proofs"),
    ARCHIVED_CHATS("Archived chats")
}

private fun ScanSet.matches(filter: VaultFilter): Boolean = when (filter) {
    VaultFilter.ALL -> true
    VaultFilter.EVIDENCE -> artifacts.any { it.kind == VaultArtifact.Kind.SEALED_DOCUMENT }
    VaultFilter.REPORTS -> reportReference != null ||
        artifacts.any { it.kind == VaultArtifact.Kind.REPORT || it.kind == VaultArtifact.Kind.FINDINGS }
    VaultFilter.CERTIFICATES -> artifacts.any { it.kind == VaultArtifact.Kind.SEAL_CERTIFICATE }
    VaultFilter.TIMESTAMPS -> artifacts.any { it.kind == VaultArtifact.Kind.TIMESTAMP_PROOF }
    VaultFilter.ARCHIVED_CHATS -> false
}

/**
 * Evidence Vault aligned with the verumglobal.foundation vault surface.
 *
 * The document list occupies nearly the whole viewport: compact header, one
 * horizontally scrolling filter row, compact search, full-height LazyColumn and a
 * fixed bottom action bar OUTSIDE the scroll container (no overlay FAB, no
 * multi-row chip block squeezing the list into a tiny gap).
 */
@Composable
fun VaultRedesignScreen(
    allSets: List<ScanSet>,
    onOpenArtifact: (VaultArtifact) -> Unit,
    onDeleteSet: (ScanSet) -> Unit,
    onEmptyVault: () -> Unit,
    onNewDocument: () -> Unit,
    onRetryReportPdf: (String) -> Unit = {},
    reportPdfError: String = "",
    reportPdfGenerating: Boolean = false,
    onShareArtifact: (VaultArtifact) -> Unit = onOpenArtifact,
    archivedChats: List<com.verumomnis.forensic.chat.ArchivedChatSession> = emptyList(),
    onOpenArchivedChatPdf: (com.verumomnis.forensic.chat.ArchivedChatSession) -> Unit = {},
    onShareArchivedChatPdf: (com.verumomnis.forensic.chat.ArchivedChatSession) -> Unit = {}
) {
    var filter by remember { mutableStateOf(VaultFilter.ALL) }
    var query by remember { mutableStateOf("") }
    var confirmEmpty by remember { mutableStateOf(false) }
    var expanded by remember { mutableStateOf<String?>(null) }
    var viewingArchivedChat by remember { mutableStateOf<com.verumomnis.forensic.chat.ArchivedChatSession?>(null) }
    // An archived chat is stored both as a sealed chat_archive_*.pdf and as an archived-chat entry.
    // Show it once, as the archived-chat row, instead of listing the same seal a second time.
    val sets = remember(allSets, archivedChats) {
        val archivedSealIds = archivedChats.map { it.sealId }.filter { it.isNotBlank() }.toSet()
        allSets.filterNot { set ->
            set.artifacts.isNotEmpty() && set.artifacts.all { it.fileName.startsWith("chat_archive_") } &&
                archivedSealIds.any { id -> set.artifacts.any { it.fileName.contains(id) } }
        }
    }

    val filteredChats = archivedChats.filter { chat ->
        query.isBlank() ||
            chat.title.contains(query, ignoreCase = true) ||
            chat.sealId.contains(query, ignoreCase = true)
    }
    val counts = VaultFilter.entries.associateWith { category ->
        when (category) {
            VaultFilter.ALL -> sets.size + archivedChats.size
            VaultFilter.ARCHIVED_CHATS -> archivedChats.size
            else -> sets.count { it.matches(category) }
        }
    }
    val filtered = sets.filter { it.matches(filter) && VaultLabels.matches(it, query) }
    val showChatsInList = filter == VaultFilter.ARCHIVED_CHATS || (filter == VaultFilter.ALL && filteredChats.isNotEmpty())
    // The empty-vault card already offers "Seal your first document"; don't repeat it in the bottom bar.
    val emptyVaultCardShowsSealButton = sets.isEmpty() && archivedChats.isEmpty() &&
        filtered.isEmpty() && (!showChatsInList || filteredChats.isEmpty())

    Box(modifier = Modifier.fillMaxSize().background(VoBackground)) {
        Column(modifier = Modifier.fillMaxSize()) {
            VaultHeader(count = sets.size + archivedChats.size)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 14.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                VaultFilter.entries.forEach { f ->
                    FolderChip(
                        label = f.label,
                        count = counts[f] ?: 0,
                        selected = f == filter,
                        onClick = { filter = f }
                    )
                }
            }
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 4.dp)
                    .heightIn(min = 52.dp),
                singleLine = true,
                placeholder = { Text("Search name, type or seal reference", color = VoTextMuted, fontSize = 13.sp) },
                leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null, tint = VoAccentBlue) },
                colors = OutlinedTextFieldDefaults.colors(
                    focusedTextColor = VoHeading,
                    unfocusedTextColor = VoHeading,
                    focusedBorderColor = VoGold,
                    unfocusedBorderColor = VoPanelBorder,
                    cursorColor = VoGold,
                    focusedContainerColor = VoPanel,
                    unfocusedContainerColor = VoPanel
                ),
                shape = RoundedCornerShape(12.dp)
            )
            if (reportPdfError.isNotBlank()) {
                Text(
                    reportPdfError,
                    color = VoRedText,
                    fontFamily = SourceSans,
                    fontSize = 12.sp,
                    lineHeight = 16.sp,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 2.dp)
                )
            }

            Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                if (filtered.isEmpty() && (!showChatsInList || filteredChats.isEmpty())) {
                    Box(
                        modifier = Modifier.fillMaxSize().padding(horizontal = 20.dp, vertical = 12.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(16.dp))
                                .background(VoPanel)
                                .border(1.dp, VoPanelBorder, RoundedCornerShape(16.dp))
                                .padding(horizontal = 20.dp, vertical = 22.dp),
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            Icon(Icons.Filled.Folder, contentDescription = null, tint = VoAccentBlue, modifier = Modifier.size(30.dp))
                            Spacer(Modifier.height(10.dp))
                            Text(
                                if (sets.isEmpty()) "Your vault is ready" else "Nothing in ${filter.label.lowercase()} yet",
                                color = VoHeading,
                                fontFamily = Cormorant,
                                fontSize = 23.sp,
                                textAlign = TextAlign.Center
                            )
                            Spacer(Modifier.height(6.dp))
                            Text(
                                if (sets.isEmpty()) "Seal a document to start building your protected case file."
                                else "Choose another filter, or return to all bundles.",
                                color = VoTextBody,
                                fontFamily = SourceSans,
                                fontSize = 13.sp,
                                lineHeight = 19.sp,
                                textAlign = TextAlign.Center
                            )
                            Spacer(Modifier.height(14.dp))
                            if (sets.isEmpty()) {
                                VerumPrimaryButton(
                                    label = "Seal your first document",
                                    onClick = onNewDocument,
                                    modifier = Modifier.fillMaxWidth()
                                )
                            } else {
                                TextButton(onClick = { filter = VaultFilter.ALL }) {
                                    Text("View all documents", color = VoAccentBlue, fontSize = 13.sp)
                                }
                            }
                        }
                    }
                } else {
                    LazyColumn(
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(start = 12.dp, end = 12.dp, top = 6.dp, bottom = 10.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        if (showChatsInList) {
                            items(filteredChats, key = { "chat:" + it.sessionId }) { session ->
                                ArchivedChatVaultRow(
                                    session = session,
                                    onOpenReadOnly = { viewingArchivedChat = session },
                                    onShareSealedPdf = { onShareArchivedChatPdf(session) }
                                )
                            }
                        }
                        items(filtered, key = { it.id }) { set ->
                            ScanSetRow(
                                set = set,
                                expanded = expanded == set.id,
                                onToggle = { expanded = if (expanded == set.id) null else set.id },
                                onOpenArtifact = onOpenArtifact,
                                onShareArtifact = onShareArtifact,
                                onDelete = { onDeleteSet(set) },
                                onRetryReportPdf = onRetryReportPdf,
                                reportPdfGenerating = reportPdfGenerating
                            )
                        }
                    }
                }
            }

            viewingArchivedChat?.let { session ->
                ArchivedChatViewerDialog(
                    session = session,
                    onDismiss = { viewingArchivedChat = null },
                    onOpenSealedPdf = { onOpenArchivedChatPdf(session) },
                    onShareSealedPdf = { onShareArchivedChatPdf(session) }
                )
            }

            // Fixed bottom action bar outside LazyColumn: never covers documents and never steals list height.
            if (!emptyVaultCardShowsSealButton) Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(VoBackground)
                    .border(0.dp, Color.Transparent, RoundedCornerShape(0.dp))
                    .padding(horizontal = 14.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                VerumPrimaryButton(
                    label = "Seal document",
                    onClick = onNewDocument,
                    modifier = Modifier.weight(1f)
                )
                if (sets.isNotEmpty()) {
                    Spacer(Modifier.width(8.dp))
                    OutlinedButton(
                        onClick = { confirmEmpty = true },
                        modifier = Modifier.heightIn(min = 46.dp),
                        shape = RoundedCornerShape(10.dp),
                        border = BorderStroke(1.dp, VoRed.copy(alpha = 0.65f)),
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = VoRedText),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp)
                    ) {
                        Text("Empty Vault", color = VoRedText, fontFamily = JetBrainsMono, fontSize = 12.sp)
                    }
                }
            }
        }

        if (confirmEmpty) {
            EmptyVaultDialog(
                onCancel = { confirmEmpty = false },
                onConfirm = { confirmEmpty = false; onEmptyVault() }
            )
        }
    }
}

@Composable
private fun VaultHeader(count: Int) {
    Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            // The TopBar already carries the Verum Omnis banner; no second logo here.
            Spacer(Modifier.weight(1f))
            Text("$count BUNDLES", fontFamily = JetBrainsMono, fontSize = 10.sp, letterSpacing = 1.2.sp, color = VoAccentBlue)
        }
        Spacer(Modifier.height(4.dp))
        Text("Evidence Vault", fontFamily = Cormorant, fontSize = 28.sp, fontWeight = FontWeight.Medium, color = VoHeading)
    }
}

@Composable
private fun FolderChip(label: String, count: Int, selected: Boolean, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(20.dp))
            .background(if (selected) VoGold.copy(alpha = 0.15f) else VoPanel)
            .border(1.dp, if (selected) VoGold else VoPanelBorder, RoundedCornerShape(20.dp))
            .clickable { onClick() }
            .padding(horizontal = 12.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(label, color = if (selected) VoGold else VoTextBody, fontFamily = SourceSans, fontSize = 12.sp)
        Spacer(Modifier.width(5.dp))
        Text(count.toString(), fontFamily = JetBrainsMono, color = if (selected) VoGold else VoTextMuted, fontSize = 11.sp)
    }
}

@Composable
private fun ScanSetRow(
    set: ScanSet,
    expanded: Boolean,
    onToggle: () -> Unit,
    onOpenArtifact: (VaultArtifact) -> Unit,
    onShareArtifact: (VaultArtifact) -> Unit,
    onDelete: () -> Unit,
    onRetryReportPdf: (String) -> Unit,
    reportPdfGenerating: Boolean
) {
    val primaryArtifact = set.artifacts.firstOrNull { it.kind == VaultArtifact.Kind.REPORT && it.available }
        ?: set.artifacts.firstOrNull { it.kind == VaultArtifact.Kind.SEALED_DOCUMENT && it.available }
        ?: set.artifacts.firstOrNull { it.available }
        ?: set.artifacts.firstOrNull()

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(VoPanel)
            .border(1.dp, if (expanded) VoGold.copy(alpha = 0.45f) else VoPanelBorder, RoundedCornerShape(14.dp))
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clickable { onToggle() }
                .padding(12.dp)
        ) {
            Row(verticalAlignment = Alignment.Top) {
                Box(
                    modifier = Modifier
                        .size(36.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(VoPanelRaised)
                        .border(1.dp, VoPanelBorder, RoundedCornerShape(10.dp)),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        set.initial,
                        fontFamily = Cormorant,
                        color = VoAccentBlue,
                        fontSize = 18.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                    if (set.flagged || set.folder == VaultFolder.SEALED) {
                        Box(
                            modifier = Modifier
                                .align(Alignment.TopEnd)
                                .padding(2.dp)
                                .size(8.dp)
                                .clip(RoundedCornerShape(50))
                                .background(if (set.flagged) VoRed else if (set.analysisKnown) VoGreen else VoAccentBlue)
                        )
                    }
                }
                Spacer(Modifier.width(10.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        breakableFileName(set.name),
                        // Screen readers and tests still see the exact filename, without the wrap hints.
                        modifier = Modifier.clearAndSetSemantics {
                            text = androidx.compose.ui.text.AnnotatedString(set.name)
                        },
                        color = VoHeading,
                        fontFamily = Cormorant,
                        fontSize = 19.sp,
                        fontWeight = FontWeight.Medium,
                        lineHeight = 23.sp,
                        softWrap = true
                    )
                    Text(
                        VaultLabels.typeLabel(set),
                        color = VoTextMuted,
                        fontFamily = SourceSans,
                        fontSize = 12.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Spacer(Modifier.height(6.dp))
                    MetadataChips(set)
                    Spacer(Modifier.height(6.dp))
                    Text(
                        set.statusLabel,
                        color = if (set.flagged) VoRedText else VoAccentBlue,
                        fontFamily = SourceSans,
                        fontSize = 12.sp,
                        lineHeight = 16.sp
                    )
                }
                IconButton(onClick = onDelete, modifier = Modifier.size(34.dp)) {
                    Icon(
                        Icons.Filled.DeleteOutline,
                        contentDescription = "Delete scan set",
                        tint = VoTextMuted,
                        modifier = Modifier.size(19.dp)
                    )
                }
            }
            Spacer(Modifier.height(8.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Button(
                    onClick = { if (primaryArtifact != null && primaryArtifact.available) onOpenArtifact(primaryArtifact) else onToggle() },
                    modifier = Modifier.weight(1f).heightIn(min = 42.dp),
                    shape = RoundedCornerShape(10.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = VoGold, contentColor = VoBackground),
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp)
                ) {
                    Text("Open document", fontFamily = JetBrainsMono, fontSize = 12.sp, fontWeight = FontWeight.Medium, maxLines = 1)
                }
                Spacer(Modifier.width(6.dp))
                TextButton(
                    onClick = onToggle,
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp)
                ) {
                    Text(
                        if (expanded) "Hide files" else "All files (${set.artifacts.size})",
                        color = VoAccentBlue,
                        fontFamily = JetBrainsMono,
                        fontSize = 11.sp,
                        maxLines = 1
                    )
                }
            }
        }

        if (expanded) {
            Column(modifier = Modifier.fillMaxWidth().padding(start = 14.dp, end = 14.dp, bottom = 12.dp)) {
                SelectionContainer {
                    Text("Case ID: ${set.id}", color = VoTextMuted, fontFamily = JetBrainsMono, fontSize = 10.sp, lineHeight = 15.sp)
                }
                set.sourceSha512?.let { hash ->
                    Spacer(Modifier.height(4.dp))
                    SelectionContainer {
                        Text("Full source SHA-512: $hash", color = VoTextMuted, fontFamily = JetBrainsMono, fontSize = 10.sp, lineHeight = 15.sp)
                    }
                }
                if (set.linkNotes.isNotEmpty()) Spacer(Modifier.height(6.dp))
                set.linkNotes.forEach { note ->
                    Text(note, color = VoTextMuted, fontFamily = SourceSans, fontSize = 11.sp, lineHeight = 16.sp)
                }
                Spacer(Modifier.height(6.dp))
                set.artifacts.forEach { artifact ->
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 6.dp)
                    ) {
                        Text(
                            artifact.kind.label,
                            color = VoAccentBlue,
                            fontFamily = JetBrainsMono,
                            fontSize = 9.5.sp,
                            letterSpacing = 0.3.sp
                        )
                        Text(
                            artifact.fileName,
                            color = VoTextBody,
                            fontFamily = SourceSans,
                            fontSize = 12.sp,
                            lineHeight = 17.sp,
                            softWrap = true
                        )
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(formatBytes(artifact.sizeBytes), fontFamily = JetBrainsMono, color = VoTextMuted, fontSize = 11.sp)
                            if (!artifact.available) {
                                Spacer(Modifier.width(8.dp))
                                Text("Missing or empty file", color = VoRedText, fontSize = 11.sp)
                            }
                        }
                        if (artifact.available) {
                            Row {
                                TextButton(
                                    onClick = { onOpenArtifact(artifact) },
                                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp)
                                ) { Text("Open", color = VoGold, fontSize = 13.sp) }
                                TextButton(
                                    onClick = { onShareArtifact(artifact) },
                                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp)
                                ) {
                                    Icon(Icons.Filled.Share, contentDescription = "Share", tint = VoAccentBlue, modifier = Modifier.size(15.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text("Share", color = VoAccentBlue, fontSize = 13.sp)
                                }
                            }
                        }
                    }
                }
                val reportPdfAvailable = set.artifacts.any {
                    it.kind == VaultArtifact.Kind.REPORT && it.available
                }
                if (set.reportReference != null && !reportPdfAvailable) {
                    TextButton(
                        enabled = !reportPdfGenerating,
                        onClick = { onRetryReportPdf(set.reportReference) },
                        contentPadding = PaddingValues(horizontal = 0.dp, vertical = 4.dp)
                    ) {
                        Text(
                            if (reportPdfGenerating) "Creating report PDF…" else "Create or retry report PDF",
                            color = VoAccentBlue,
                            fontSize = 12.sp
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun EmptyVaultDialog(onCancel: () -> Unit, onConfirm: () -> Unit) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.65f))
            .clickable(enabled = false) {},
        contentAlignment = Alignment.Center
    ) {
        Column(
            modifier = Modifier
                .padding(24.dp)
                .heightIn(max = 520.dp)
                .verticalScroll(rememberScrollState())
                .clip(RoundedCornerShape(16.dp))
                .background(VoPanelRaised)
                .border(1.dp, VoRed.copy(alpha = 0.4f), RoundedCornerShape(16.dp))
                .padding(20.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text("Empty the vault?", fontFamily = Cormorant, fontSize = 20.sp, color = VoHeading)
            Spacer(Modifier.height(8.dp))
            Text(
                "This removes all documents from this device. Sealed proofs already " +
                    "anchored on-chain are unaffected, and the integrity manifest is kept.",
                color = VoTextBody,
                fontFamily = SourceSans,
                fontSize = 12.sp,
                lineHeight = 18.sp,
                textAlign = TextAlign.Center
            )
            Spacer(Modifier.height(16.dp))
            Column(modifier = Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .border(1.dp, VoBlueBorder.copy(alpha = 0.6f), RoundedCornerShape(10.dp))
                        .clickable { onCancel() }
                        .padding(vertical = 10.dp),
                    contentAlignment = Alignment.Center
                ) { Text("Cancel", color = VoTextBody, fontSize = 13.sp) }
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(VoRed)
                        .clickable { onConfirm() }
                        .padding(vertical = 10.dp),
                    contentAlignment = Alignment.Center
                ) { Text("Delete All", color = Color.White, fontSize = 13.sp) }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun MetadataChips(set: ScanSet) {
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        VaultLabels.formatWhen(set.timestamp).takeIf { it.isNotBlank() }?.let { Chip(it) }
        set.sealReference?.takeIf { it.isNotBlank() }?.let { Chip(it) }
        if (set.passwordProtected) Chip("Password protected")
        set.anchorLabel?.let { Chip(it) }
    }
}

@Composable
private fun Chip(label: String) {
    Text(
        label,
        color = VoGold,
        fontFamily = JetBrainsMono,
        fontSize = 10.sp,
        modifier = Modifier
            .clip(RoundedCornerShape(20.dp))
            .background(VoGold.copy(alpha = 0.12f))
            .border(1.dp, VoGold.copy(alpha = 0.35f), RoundedCornerShape(20.dp))
            .padding(horizontal = 8.dp, vertical = 3.dp)
    )
}

private fun formatBytes(bytes: Long): String = when {
    bytes >= 1024L * 1024 * 1024 -> "%.1f GB".format(bytes / (1024.0 * 1024 * 1024))
    bytes >= 1024L * 1024 -> "%.1f MB".format(bytes / (1024.0 * 1024))
    bytes >= 1024 -> "%.0f KB".format(bytes / 1024.0)
    else -> "$bytes B"
}


@Composable
private fun ArchivedChatVaultRow(
    session: com.verumomnis.forensic.chat.ArchivedChatSession,
    onOpenReadOnly: () -> Unit,
    onShareSealedPdf: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(VoPanel)
            .border(1.dp, VoGold.copy(alpha = 0.55f), RoundedCornerShape(14.dp))
            .clickable(onClick = onOpenReadOnly)
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                "ARCHIVED CHAT · SEALED PDF",
                color = VoGold,
                fontFamily = JetBrainsMono,
                fontSize = 10.sp,
                fontWeight = FontWeight.Bold
            )
            Spacer(Modifier.height(3.dp))
            Text(
                session.title,
                color = VoHeading,
                fontFamily = Cormorant,
                fontSize = 18.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Spacer(Modifier.height(2.dp))
            Text(
                "Seal " + session.sealId + " · " + session.archivedAtSast + " · " + session.messageCount + " message(s)",
                color = VoTextMuted,
                fontFamily = SourceSans,
                fontSize = 11.sp
            )
        }
        IconButton(onClick = onShareSealedPdf) {
            Icon(Icons.Filled.Share, contentDescription = "Share sealed chat archive", tint = VoGold)
        }
    }
}

/**
 * Lets long bundle filenames wrap after "_", "-", "." or a space instead of
 * mid-word, by adding a zero-width space after each separator.
 */
internal fun breakableFileName(name: String): String = buildString {
    name.forEachIndexed { i, c ->
        append(c)
        if ((c == '_' || c == '-' || c == '.' || c == ' ') && i < name.length - 1) append('\u200B')
    }
}
