package com.verumomnis.forensic.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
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
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Archive
import androidx.compose.material.icons.filled.AttachFile
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Email
import androidx.compose.material.icons.filled.FactCheck
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Gavel
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.OpenInNew
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.UploadFile
import androidx.compose.material.icons.filled.VerifiedUser
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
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
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.verumomnis.forensic.chat.ArchivedChatSession
import com.verumomnis.forensic.chat.IncomingEvidenceReview
import com.verumomnis.forensic.chat.IncomingItemKind
import com.verumomnis.forensic.chat.ProposedEmailReply
import com.verumomnis.forensic.chat.SealedEmailReplyResult
import com.verumomnis.forensic.chat.SealedItemStatus
import com.verumomnis.forensic.chat.SuggestedActionType
import com.verumomnis.forensic.model.OtsStatus
import com.verumomnis.forensic.ui.theme.Cormorant
import com.verumomnis.forensic.ui.theme.JetBrainsMono
import com.verumomnis.forensic.ui.theme.SourceSans
import com.verumomnis.forensic.ui.theme.VoAccentBlue
import com.verumomnis.forensic.ui.theme.VoBackground
import com.verumomnis.forensic.ui.theme.VoBlueBorder
import com.verumomnis.forensic.ui.theme.VoBorder
import com.verumomnis.forensic.ui.theme.VoGold
import com.verumomnis.forensic.ui.theme.VoGreen
import com.verumomnis.forensic.ui.theme.VoHeading
import com.verumomnis.forensic.ui.theme.VoPanel
import com.verumomnis.forensic.ui.theme.VoPanelBorder
import com.verumomnis.forensic.ui.theme.VoSurface
import com.verumomnis.forensic.ui.theme.VoTextBody
import com.verumomnis.forensic.ui.theme.VoTextMuted
import com.verumomnis.forensic.ui.theme.VoTextPrimary

/**
 * Bottom sheet opened by the "+" button beside the Ask Verum Omnis message box.
 * Native navy-and-gold theme; exposes Deep research, Upload file or email,
 * Paste email text, Check citations, Attach a vault document, and Archive chat.
 */
@Composable
fun ChatPlusBottomSheetContent(
    hasMessagesToArchive: Boolean,
    hasVaultDocuments: Boolean,
    onDeepResearch: () -> Unit,
    onUploadFileOrEmail: () -> Unit,
    onPasteEmail: () -> Unit,
    onCheckCitations: () -> Unit,
    onAttachVaultDoc: () -> Unit,
    onArchiveChat: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(VoBackground)
            .padding(horizontal = 20.dp, vertical = 10.dp)
            .verticalScroll(rememberScrollState())
    ) {
        Text(
            "ASK VERUM OMNIS",
            color = VoGold,
            fontSize = 11.sp,
            fontWeight = FontWeight.Bold,
            letterSpacing = 1.6.sp
        )
        Spacer(Modifier.height(4.dp))
        Text(
            "Add evidence or start an action",
            color = VoHeading,
            fontFamily = Cormorant,
            fontSize = 22.sp,
            fontWeight = FontWeight.SemiBold
        )
        Spacer(Modifier.height(12.dp))

        ChatPlusActionRow(
            icon = Icons.Filled.Search,
            title = "Deep research",
            subtitle = "Search free sources, synthesise on-device & auto-seal PDF",
            accent = VoGold,
            onClick = onDeepResearch
        )
        ChatPlusActionRow(
            icon = Icons.Filled.UploadFile,
            title = "Upload file or email",
            subtitle = "Pick .eml, .msg, .pdf, .txt or any file for AI review against your vault",
            accent = VoGold,
            onClick = onUploadFileOrEmail
        )
        ChatPlusActionRow(
            icon = Icons.Filled.ContentPaste,
            title = "Paste email text",
            subtitle = "Paste an attorney email for vault review & sealed PDF reply",
            accent = VoAccentBlue,
            onClick = onPasteEmail
        )
        ChatPlusActionRow(
            icon = Icons.Filled.FactCheck,
            title = "Check citations",
            subtitle = "Verify legal cases & statutes against free official databases",
            accent = VoAccentBlue,
            onClick = onCheckCitations
        )
        ChatPlusActionRow(
            icon = Icons.Filled.AttachFile,
            title = "Attach a vault document",
            subtitle = if (hasVaultDocuments) "Bring a sealed vault document into this chat" else "No sealed vault documents yet",
            accent = VoAccentBlue,
            enabled = hasVaultDocuments,
            onClick = onAttachVaultDoc
        )
        HorizontalDivider(color = VoPanelBorder, modifier = Modifier.padding(vertical = 6.dp))
        ChatPlusActionRow(
            icon = Icons.Filled.Archive,
            title = "Archive chat",
            subtitle = if (hasMessagesToArchive) "Seal this timestamped conversation as a PDF in your vault" else "Send a message first to archive this chat",
            accent = VoGold,
            enabled = hasMessagesToArchive,
            onClick = onArchiveChat
        )
        Spacer(Modifier.height(14.dp))
    }
}

@Composable
private fun ChatPlusActionRow(
    icon: ImageVector,
    title: String,
    subtitle: String,
    accent: Color,
    enabled: Boolean = true,
    onClick: () -> Unit
) {
    val alpha = if (enabled) 1f else 0.45f
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(VoPanel.copy(alpha = alpha))
            .border(1.dp, VoPanelBorder, RoundedCornerShape(12.dp))
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            icon,
            contentDescription = title,
            tint = accent.copy(alpha = alpha),
            modifier = Modifier.size(22.dp)
        )
        Spacer(Modifier.width(14.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                title,
                color = VoTextPrimary.copy(alpha = alpha),
                fontFamily = SourceSans,
                fontSize = 15.sp,
                fontWeight = FontWeight.SemiBold
            )
            Spacer(Modifier.height(2.dp))
            Text(
                subtitle,
                color = VoTextMuted.copy(alpha = alpha),
                fontFamily = SourceSans,
                fontSize = 12.sp,
                lineHeight = 16.sp
            )
        }
    }
}

/**
 * Dialog allowing the user to paste an email (or forwarded text) directly into chat.
 */
@Composable
fun PasteEmailDialog(
    onDismiss: () -> Unit,
    onSubmit: (sender: String, subject: String, body: String) -> Unit
) {
    var sender by remember { mutableStateOf("") }
    var subject by remember { mutableStateOf("") }
    var body by remember { mutableStateOf("") }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = VoSurface,
        title = {
            Text("Paste email for AI review", color = VoHeading, fontFamily = Cormorant, fontSize = 22.sp, fontWeight = FontWeight.SemiBold)
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    "Verum Omnis will check this email against your sealed vault history and suggest next steps. Nothing runs automatically.",
                    color = VoTextMuted,
                    fontSize = 12.sp
                )
                OutlinedTextField(
                    value = sender,
                    onValueChange = { sender = it },
                    label = { Text("From (optional)", color = VoTextMuted, fontSize = 12.sp) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = VoGold,
                        unfocusedBorderColor = VoBorder,
                        focusedTextColor = VoTextPrimary,
                        unfocusedTextColor = VoTextPrimary
                    )
                )
                OutlinedTextField(
                    value = subject,
                    onValueChange = { subject = it },
                    label = { Text("Subject (optional)", color = VoTextMuted, fontSize = 12.sp) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = VoGold,
                        unfocusedBorderColor = VoBorder,
                        focusedTextColor = VoTextPrimary,
                        unfocusedTextColor = VoTextPrimary
                    )
                )
                OutlinedTextField(
                    value = body,
                    onValueChange = { body = it },
                    label = { Text("Email text or full headers + body", color = VoTextMuted, fontSize = 12.sp) },
                    minLines = 4,
                    maxLines = 8,
                    modifier = Modifier.fillMaxWidth(),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = VoGold,
                        unfocusedBorderColor = VoBorder,
                        focusedTextColor = VoTextPrimary,
                        unfocusedTextColor = VoTextPrimary
                    )
                )
            }
        },
        confirmButton = {
            Button(
                enabled = body.isNotBlank(),
                onClick = { onSubmit(sender.trim(), subject.trim(), body.trim()) },
                colors = ButtonDefaults.buttonColors(containerColor = VoGold, contentColor = VoBackground)
            ) {
                Text("Review email", fontWeight = FontWeight.SemiBold)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel", color = VoTextMuted)
            }
        }
    )
}

/**
 * Sheet listing sealed vault bundles so the user can attach one to the chat context.
 */
@Composable
fun AttachVaultDocumentSheetContent(
    sets: List<ScanSet>,
    onPick: (ScanSet) -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(VoBackground)
            .padding(horizontal = 20.dp, vertical = 12.dp)
    ) {
        Text("VAULT DOCUMENTS", color = VoGold, fontSize = 11.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.5.sp)
        Spacer(Modifier.height(4.dp))
        Text("Attach a sealed document to chat", color = VoHeading, fontFamily = Cormorant, fontSize = 21.sp)
        Spacer(Modifier.height(10.dp))
        if (sets.isEmpty()) {
            Text("No sealed documents in your vault yet.", color = VoTextMuted, fontSize = 13.sp)
        } else {
            LazyColumn(
                modifier = Modifier.heightIn(max = 340.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                items(sets, key = { it.id }) { set ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .background(VoPanel)
                            .border(1.dp, VoPanelBorder, RoundedCornerShape(10.dp))
                            .clickable { onPick(set) }
                            .padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(Icons.Filled.Folder, contentDescription = null, tint = VoGold, modifier = Modifier.size(20.dp))
                        Spacer(Modifier.width(10.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(set.name, color = VoTextPrimary, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(
                                (set.sealReference?.let { "Seal $it · " } ?: "") + set.statusLabel,
                                color = VoTextMuted,
                                fontSize = 11.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            }
        }
        Spacer(Modifier.height(14.dp))
    }
}

/**
 * Proactive AI review card shown in chat when the user uploads or shares an email or any file.
 * Displays what the item says, anchored vault history matches (document, page, person, email headers),
 * proactive guidance, and one-tap next-step actions. Nothing runs automatically.
 */
@Composable
fun IncomingEvidenceReviewCard(
    review: IncomingEvidenceReview,
    replyBusy: Boolean = false,
    onActionTap: (SuggestedActionType) -> Unit
) {
    val item = review.item
    val isEmail = item.kind == IncomingItemKind.EMAIL
    val sealed = review.sealedStatus as? SealedItemStatus.Sealed

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(VoPanel, RoundedCornerShape(14.dp))
            .border(1.dp, VoGold.copy(alpha = 0.7f), RoundedCornerShape(14.dp))
            .padding(14.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    if (isEmail) Icons.Filled.Email else Icons.Filled.Description,
                    contentDescription = null,
                    tint = VoGold,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(Modifier.width(6.dp))
                Text(
                    if (isEmail) "INCOMING EMAIL REVIEW" else "INCOMING FILE REVIEW",
                    color = VoGold,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 1.2.sp
                )
            }
            val badgeText = when (val st = review.sealedStatus) {
                is SealedItemStatus.Sealed -> "SEALED · " + st.sealId
                is SealedItemStatus.Sealing -> "SEALING…"
                is SealedItemStatus.Analysed ->
                    if (st.sealId.isNotBlank()) "ANALYSED · EVIDENCE SET SEALED · " + st.sealId else "ANALYSED · NOT SEALED ON ITS OWN"
                is SealedItemStatus.Unsealed -> "NOT YET SEALED"
            }
            val badgeColor = if (sealed != null) VoGreen else VoGold
            Text(
                badgeText,
                color = badgeColor,
                fontFamily = JetBrainsMono,
                fontSize = 10.sp,
                fontWeight = FontWeight.SemiBold
            )
        }

        Spacer(Modifier.height(6.dp))
        Text(
            item.displayTitle,
            color = VoHeading,
            fontFamily = Cormorant,
            fontSize = 19.sp,
            fontWeight = FontWeight.SemiBold
        )

        if (isEmail) {
            Spacer(Modifier.height(4.dp))
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(VoSurface, RoundedCornerShape(8.dp))
                    .border(1.dp, VoBorder, RoundedCornerShape(8.dp))
                    .padding(8.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                if (item.sender.isNotBlank()) Text("From: " + item.sender, color = VoTextBody, fontSize = 11.sp)
                if (item.recipient.isNotBlank()) Text("To: " + item.recipient, color = VoTextBody, fontSize = 11.sp)
                if (item.date.isNotBlank()) Text("Date: " + item.date, color = VoTextMuted, fontSize = 11.sp)
                if (item.attachments.isNotEmpty()) {
                    Text("Attachments: " + item.attachments.joinToString(", "), color = VoAccentBlue, fontSize = 11.sp)
                }
            }
        } else {
            Text(
                item.fileName + " · " + item.pageCount + " page(s) · " + item.sourceLabel,
                color = VoTextMuted,
                fontSize = 11.sp
            )
        }

        Spacer(Modifier.height(10.dp))
        Text("WHAT THIS SAYS", color = VoAccentBlue, fontSize = 10.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.sp)
        Spacer(Modifier.height(3.dp))
        Text(review.whatItSays, color = VoTextBody, fontSize = 12.sp, lineHeight = 17.sp)

        Spacer(Modifier.height(10.dp))
        Text("RELATED VAULT HISTORY", color = VoAccentBlue, fontSize = 10.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.sp)
        Spacer(Modifier.height(4.dp))
        if (review.vaultMatches.isEmpty()) {
            Text(
                "No existing vault records matched this item yet.",
                color = VoTextMuted,
                fontSize = 12.sp
            )
        } else {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                review.vaultMatches.take(3).forEach { anchor ->
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(VoSurface, RoundedCornerShape(8.dp))
                            .border(1.dp, VoBorder, RoundedCornerShape(8.dp))
                            .padding(8.dp)
                    ) {
                        Text(
                            anchor.documentName + " · p. " + anchor.pageNumber + " · " + anchor.person,
                            color = VoGold,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                        if (anchor.sealId.isNotBlank()) {
                            Text("Seal " + anchor.sealId, color = VoTextMuted, fontFamily = JetBrainsMono, fontSize = 10.sp)
                        }
                        if (!anchor.emailMeta.isNullOrBlank()) {
                            Text(anchor.emailMeta, color = VoTextMuted, fontSize = 10.sp)
                        }
                        Text(anchor.relevanceNote, color = VoTextBody, fontSize = 11.sp, lineHeight = 15.sp)
                    }
                }
            }
        }

        Spacer(Modifier.height(10.dp))
        Text("SUGGESTED NEXT STEPS", color = VoGold, fontSize = 10.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.sp)
        Spacer(Modifier.height(3.dp))
        Text(review.proactiveGuidance, color = VoTextBody, fontSize = 12.sp, lineHeight = 17.sp)

        if (review.statusNotice.isNotBlank()) {
            Spacer(Modifier.height(6.dp))
            Text(review.statusNotice, color = VoGold, fontSize = 11.sp)
        }

        Spacer(Modifier.height(10.dp))
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            review.suggestedActions.forEach { action ->
                val isSealAction = action.type == SuggestedActionType.SEAL_FILE
                val alreadySealed = isSealAction && sealed != null
                val busy = (isSealAction && review.sealedStatus is SealedItemStatus.Sealing) ||
                    (action.type == SuggestedActionType.DRAFT_SEALED_REPLY && replyBusy)

                val btnModifier = Modifier.fillMaxWidth()
                if (action.recommended && !alreadySealed) {
                    Button(
                        enabled = !busy,
                        onClick = { onActionTap(action.type) },
                        modifier = btnModifier,
                        shape = RoundedCornerShape(10.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = VoGold, contentColor = VoBackground),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp)
                    ) {
                        if (busy) {
                            CircularProgressIndicator(color = VoBackground, modifier = Modifier.size(14.dp), strokeWidth = 2.dp)
                            Spacer(Modifier.width(8.dp))
                        }
                        Text(action.label, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                    }
                } else {
                    OutlinedButton(
                        enabled = !alreadySealed && !busy,
                        onClick = { onActionTap(action.type) },
                        modifier = btnModifier,
                        shape = RoundedCornerShape(10.dp),
                        border = BorderStroke(1.dp, if (alreadySealed) VoGreen else VoBlueBorder),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp)
                    ) {
                        if (alreadySealed) {
                            Icon(Icons.Filled.CheckCircle, contentDescription = null, tint = VoGreen, modifier = Modifier.size(15.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Sealed in vault (" + sealed!!.sealId + ")", color = VoGreen, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                        } else {
                            if (busy) {
                                CircularProgressIndicator(color = VoAccentBlue, modifier = Modifier.size(14.dp), strokeWidth = 2.dp)
                                Spacer(Modifier.width(8.dp))
                            }
                            Text(action.label, color = VoTextPrimary, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                        }
                    }
                }
            }
        }
    }
}

/**
 * Read-only on-screen proposed reply card shown in chat before approval.
 * Strictly on-screen only: NO copy-out, NO share, NO export, and NOT sealed.
 * The user can ask Verum Omnis in chat to revise it (creating a new version),
 * or tap "Approve and seal" to generate and seal the final PDF with no draft label.
 */
@Composable
fun ProposedEmailReplyCard(
    proposal: ProposedEmailReply,
    sealingBusy: Boolean = false,
    statusNotice: String = "",
    onApproveAndSeal: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(VoPanel, RoundedCornerShape(14.dp))
            .border(1.dp, VoAccentBlue, RoundedCornerShape(14.dp))
            .padding(14.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Filled.Email, contentDescription = null, tint = VoAccentBlue, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text(
                    "PROPOSED REPLY · VERSION " + proposal.version,
                    color = VoAccentBlue,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 1.2.sp
                )
            }
            Text(
                "ON-SCREEN ONLY",
                color = VoGold,
                fontFamily = JetBrainsMono,
                fontSize = 10.sp,
                fontWeight = FontWeight.SemiBold
            )
        }
        Spacer(Modifier.height(6.dp))
        Text(
            proposal.subject,
            color = VoHeading,
            fontFamily = Cormorant,
            fontSize = 19.sp,
            fontWeight = FontWeight.SemiBold
        )
        Spacer(Modifier.height(2.dp))
        Text("To: " + proposal.recipient, color = VoTextBody, fontSize = 12.sp)
        Text(
            proposal.revisionNote + " · " + proposal.vaultAnchors.size + " vault anchor(s)",
            color = VoTextMuted,
            fontSize = 11.sp
        )

        Spacer(Modifier.height(8.dp))
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .background(VoSurface, RoundedCornerShape(10.dp))
                .border(1.dp, VoBorder, RoundedCornerShape(10.dp))
                .padding(10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            proposal.bodyParagraphs.forEach { para ->
                Text(para, color = VoTextBody, fontSize = 12.sp, lineHeight = 17.sp)
            }
        }

        Spacer(Modifier.height(8.dp))
        Text(
            "Not sealed or exported. Copy-out and sharing are disabled. Ask Verum Omnis in chat to revise this reply, or tap Approve and seal to generate the final sealed PDF.",
            color = VoTextMuted,
            fontSize = 11.sp,
            lineHeight = 15.sp
        )

        if (statusNotice.isNotBlank()) {
            Spacer(Modifier.height(6.dp))
            Text(statusNotice, color = VoGold, fontSize = 11.sp)
        }

        Spacer(Modifier.height(10.dp))
        Button(
            enabled = !sealingBusy,
            onClick = onApproveAndSeal,
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(10.dp),
            colors = ButtonDefaults.buttonColors(containerColor = VoGold, contentColor = VoBackground)
        ) {
            if (sealingBusy) {
                CircularProgressIndicator(color = VoBackground, modifier = Modifier.size(15.dp), strokeWidth = 2.dp)
                Spacer(Modifier.width(8.dp))
            } else {
                Icon(Icons.Filled.VerifiedUser, contentDescription = null, tint = VoBackground, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
            }
            Text("Approve and seal", fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
        }
    }
}

/**
 * Result card for an approved, final sealed Verum Omnis PDF email reply.
 * Contains NO draft wording. Strictly no copy-out of reply text and no plain-text share;
 * all export flows via SealedExportGateway.
 */
@Composable
fun SealedEmailReplyCard(
    result: SealedEmailReplyResult,
    statusNotice: String,
    onOpenSealedPdf: () -> Unit,
    onShareSealedPdf: () -> Unit,
    onRetryOts: () -> Unit
) {
    val otsAccepted = result.otsStatus == OtsStatus.PENDING || result.otsStatus == OtsStatus.CONFIRMED

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(VoPanel, RoundedCornerShape(14.dp))
            .border(1.5.dp, VoGold, RoundedCornerShape(14.dp))
            .padding(14.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Filled.VerifiedUser, contentDescription = null, tint = VoGold, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(6.dp))
            Text(
                "SEALED EMAIL REPLY · FINAL PDF",
                color = VoGold,
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = 1.2.sp
            )
        }
        Spacer(Modifier.height(6.dp))
        Text(
            result.subject,
            color = VoHeading,
            fontFamily = Cormorant,
            fontSize = 19.sp,
            fontWeight = FontWeight.SemiBold
        )
        Spacer(Modifier.height(4.dp))
        Text("To: " + result.recipient, color = VoTextBody, fontSize = 12.sp)
        Text(
            "Seal " + result.sealId + " · " + result.sealedAtSast + " · " + result.anchoredReferenceCount + " vault anchor(s)",
            color = VoTextMuted,
            fontFamily = JetBrainsMono,
            fontSize = 10.sp
        )

        Spacer(Modifier.height(8.dp))
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .background(VoSurface, RoundedCornerShape(8.dp))
                .border(1.dp, VoGold.copy(alpha = 0.5f), RoundedCornerShape(8.dp))
                .padding(8.dp)
        ) {
            Text(
                "Approved and sealed for attachment to your own email. Verum Omnis never sends email. Plain-text copy-out is disabled so nothing leaves unsealed.",
                color = VoTextBody,
                fontSize = 11.sp,
                lineHeight = 15.sp
            )
        }

        Spacer(Modifier.height(8.dp))
        Text(
            result.otsMessage,
            color = if (otsAccepted) VoGreen else VoGold,
            fontSize = 11.sp,
            lineHeight = 15.sp
        )
        if (statusNotice.isNotBlank()) {
            Spacer(Modifier.height(4.dp))
            Text(statusNotice, color = VoGold, fontSize = 11.sp)
        }

        Spacer(Modifier.height(10.dp))
        if (otsAccepted) {
            Column(modifier = Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(
                    onClick = onOpenSealedPdf,
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(10.dp),
                    border = BorderStroke(1.dp, VoBlueBorder)
                ) {
                    Icon(Icons.Filled.OpenInNew, contentDescription = null, tint = VoAccentBlue, modifier = Modifier.size(15.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Open sealed PDF", color = VoTextPrimary, fontSize = 12.sp)
                }
                Button(
                    onClick = onShareSealedPdf,
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(10.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = VoGold, contentColor = VoBackground)
                ) {
                    Icon(Icons.Filled.Share, contentDescription = null, tint = VoBackground, modifier = Modifier.size(15.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Share sealed PDF", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                }
            }
        } else {
            Button(
                onClick = onRetryOts,
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(10.dp),
                colors = ButtonDefaults.buttonColors(containerColor = VoGold, contentColor = VoBackground)
            ) {
                Icon(Icons.Filled.Refresh, contentDescription = null, tint = VoBackground, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
                Text("Retry OpenTimestamps anchor to unlock sharing", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
            }
        }
    }
}

/**
 * Read-only viewer dialog for an archived chat session stored in the Evidence Vault.
 * Displays timestamped messages without text selection/copy-out; sharing goes only via SealedExportGateway.
 */
@Composable
fun ArchivedChatViewerDialog(
    session: ArchivedChatSession,
    onDismiss: () -> Unit,
    onOpenSealedPdf: () -> Unit,
    onShareSealedPdf: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = VoSurface,
        title = {
            Column {
                Text("ARCHIVED CHAT · READ-ONLY", color = VoGold, fontSize = 10.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.4.sp)
                Spacer(Modifier.height(2.dp))
                Text(session.title, color = VoHeading, fontFamily = Cormorant, fontSize = 20.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(
                    "Seal " + session.sealId + " · " + session.archivedAtSast + " · " + session.messageCount + " message(s)",
                    color = VoTextMuted,
                    fontFamily = JetBrainsMono,
                    fontSize = 10.sp
                )
            }
        },
        text = {
            LazyColumn(
                modifier = Modifier.fillMaxWidth().heightIn(max = 360.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                items(session.messages) { msg ->
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(if (msg.fromUser) VoPanel else VoBackground, RoundedCornerShape(10.dp))
                            .border(1.dp, VoPanelBorder, RoundedCornerShape(10.dp))
                            .padding(10.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                if (msg.fromUser) "You" else msg.author,
                                color = if (msg.fromUser) VoGold else VoAccentBlue,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                            Text(msg.timestampSast, color = VoTextMuted, fontSize = 10.sp)
                        }
                        Spacer(Modifier.height(3.dp))
                        Text(msg.text, color = VoTextBody, fontSize = 12.sp, lineHeight = 17.sp)
                    }
                }
            }
        },
        confirmButton = {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                TextButton(onClick = onOpenSealedPdf) {
                    Text("Open PDF", color = VoAccentBlue, fontSize = 12.sp)
                }
                Button(
                    onClick = onShareSealedPdf,
                    colors = ButtonDefaults.buttonColors(containerColor = VoGold, contentColor = VoBackground)
                ) {
                    Text("Share sealed", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                }
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Close", color = VoTextMuted)
            }
        }
    )
}
