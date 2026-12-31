package com.verumomnis.forensic.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Search
import androidx.compose.ui.platform.LocalContext
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.verumomnis.forensic.R
import com.verumomnis.forensic.ui.theme.VoAccentBlue
import com.verumomnis.forensic.ui.theme.VoBackground
import com.verumomnis.forensic.ui.theme.VoBlueBorder
import com.verumomnis.forensic.ui.theme.VoBorder
import com.verumomnis.forensic.ui.theme.VoGold
import com.verumomnis.forensic.ui.theme.VoHeading
import com.verumomnis.forensic.ui.theme.VoPanel
import com.verumomnis.forensic.ui.theme.VoPanelBorder
import com.verumomnis.forensic.ui.theme.VoSurface
import com.verumomnis.forensic.ui.theme.VoTextBody
import com.verumomnis.forensic.ui.theme.VoTextMuted
import com.verumomnis.forensic.ui.theme.VoTextPrimary

/** Suggested first questions — each maps to a real engine query. */
private val SuggestedPrompts = listOf(
    "What contradictions were found?",
    "Show me the timeline",
    "Which laws apply?"
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ChatScreen(state: UiState, viewModel: VerumViewModel, onPlus: () -> Unit = {}) {
    var input by remember { mutableStateOf("") }
    var showDeepResearchDialog by remember { mutableStateOf(false) }
    var showPlusSheet by remember { mutableStateOf(false) }
    var showPasteEmailDialog by remember { mutableStateOf(false) }
    var showAttachVaultSheet by remember { mutableStateOf(false) }
    val context = LocalContext.current
    val fileOrEmailPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let { viewModel.ingestIncomingUri(context, it, sourceLabel = "Uploaded file or email") }
    }
    DisposableEffect(Unit) {
        onDispose { viewModel.archiveCurrentChat(manual = false) }
    }
    val listState = rememberLazyListState()
    val thinking = state.researching || state.scanning || state.checkingCitations
    // "Empty" means the user has not said anything yet — only the welcome
    // bubble (and engine notices) are present.
    val showSuggestions = state.chat.none { it.fromUser }

    LaunchedEffect(state.chat.size, thinking, state.deepResearchProgress, state.sealedDeepResearchResult, state.incomingReview, state.proposedEmailReply, state.sealedEmailReply) {
        val total = listState.layoutInfo.totalItemsCount
        if (total > 0) listState.animateScrollToItem(total - 1)
        else if (state.chat.isNotEmpty()) listState.animateScrollToItem(state.chat.size - 1)
    }

    Column(modifier = Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
        LazyColumn(
            state = listState,
            modifier = Modifier.weight(1f).fillMaxWidth(),
            contentPadding = PaddingValues(top = 12.dp, bottom = 8.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            items(state.chat) { msg -> ChatBubble(msg) }

            if (showSuggestions) {
                item {
                    SuggestedPromptsCard(
                        prompts = SuggestedPrompts,
                        onPick = { viewModel.sendChat(it) }
                    )
                }
            }
            state.deepResearchProgress?.let { prog ->
                item {
                    DeepResearchProgressCard(
                        progress = prog,
                        onCancel = { viewModel.cancelDeepResearch() }
                    )
                }
            }
            state.sealedDeepResearchResult?.let { res ->
                item {
                    DeepResearchResultCard(
                        result = res,
                        statusNotice = state.deepResearchStatusNotice,
                        onOpenSealedPdf = { viewModel.openSealedDeepResearch(context) },
                        onShareSealedPdf = { viewModel.shareSealedDeepResearch(context) },
                        onRetryOts = { viewModel.retryDeepResearchOts() }
                    )
                }
            }
            state.incomingReview?.let { review ->
                item {
                    IncomingEvidenceReviewCard(
                        review = review,
                        replyBusy = state.emailReplyBusy,
                        onActionTap = { action -> viewModel.handleIncomingAction(action) }
                    )
                }
            }
            state.proposedEmailReply?.let { proposal ->
                item {
                    ProposedEmailReplyCard(
                        proposal = proposal,
                        sealingBusy = state.emailReplyBusy,
                        statusNotice = state.emailReplyStatusNotice,
                        onApproveAndSeal = { viewModel.approveAndSealProposedReply() }
                    )
                }
            }
            state.sealedEmailReply?.let { reply ->
                item {
                    SealedEmailReplyCard(
                        result = reply,
                        statusNotice = state.emailReplyStatusNotice,
                        onOpenSealedPdf = { viewModel.openSealedEmailReply(context) },
                        onShareSealedPdf = { viewModel.shareSealedEmailReply(context) },
                        onRetryOts = { viewModel.retryEmailReplyOts() }
                    )
                }
            }
            if (thinking && state.deepResearchProgress == null) {
                item { ThinkingBubble() }
            }
        }

        // Quick-launch chip for journalists & investigators to run a sealed deep research report.
        if (state.deepResearchProgress == null) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(bottom = 6.dp),
                horizontalArrangement = Arrangement.End
            ) {
                OutlinedButton(
                    onClick = { showDeepResearchDialog = true },
                    shape = RoundedCornerShape(20.dp),
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp)
                ) {
                    Icon(Icons.Filled.Search, contentDescription = null, tint = VoGold, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Deep research (sealed report)", color = VoGold, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                }
            }
        }

        // A finished seal is already announced in the chat; don't leave a permanent "Seal complete" bar.
        if (state.sealStage != SealStage.IDLE && state.sealStage != SealStage.DONE) {
            SealProgressCard(state.sealStage)
        }
        if (state.pendingFiles.isNotEmpty()) {
            PendingPreviewCard(
                previews = state.pendingFiles,
                onConfirm = { viewModel.confirmAndSeal() },
                onCancel = { viewModel.clearPendingFiles() }
            )
        }

        Spacer(Modifier.height(8.dp))
        Row(
            modifier = Modifier.fillMaxWidth().padding(bottom = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(
                onClick = { showPlusSheet = true },
                modifier = Modifier.size(46.dp).clip(CircleShape).background(VoGold)
            ) { Icon(Icons.Filled.Add, contentDescription = "Add to chat", tint = VoBackground) }
            Spacer(Modifier.width(8.dp))
            OutlinedTextField(
                value = input,
                onValueChange = { input = it },
                modifier = Modifier.weight(1f),
                placeholder = { Text("Message Verum Omnis…", color = VoTextMuted, fontSize = 14.sp) },
                textStyle = LocalTextStyle.current.copy(color = VoTextPrimary, fontSize = 14.sp),
                shape = RoundedCornerShape(24.dp),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = VoAccentBlue,
                    unfocusedBorderColor = VoBlueBorder,
                    focusedContainerColor = VoSurface,
                    unfocusedContainerColor = VoSurface,
                    cursorColor = VoAccentBlue
                ),
                maxLines = 4
            )
            Spacer(Modifier.width(8.dp))
            IconButton(
                enabled = input.isNotBlank(),
                onClick = {
                    val text = input
                    if (text.isNotBlank()) {
                        if (Regex("draft.*email", RegexOption.IGNORE_CASE).containsMatchIn(text)) {
                            viewModel.sendChat(text); viewModel.draftAndSendEmail("admin@verumglobal.foundation", "Sealed forensic report")
                        } else if (Regex("check citations?|verify citations?|citation check", RegexOption.IGNORE_CASE).containsMatchIn(text)) {
                            viewModel.sendChat(text); viewModel.checkCitations(text)
                        } else if (Regex("^deep research[:\\s]+(.+)", RegexOption.IGNORE_CASE).containsMatchIn(text.trim())) {
                            val q = text.trim().replaceFirst(Regex("^deep research[:\\s]+", RegexOption.IGNORE_CASE), "").trim()
                            viewModel.startSealedDeepResearch(q)
                        } else if (text.trim().equals("deep research", ignoreCase = true)) {
                            showDeepResearchDialog = true
                        } else {
                            viewModel.sendChat(text)
                        }
                    }
                    input = ""
                }
            ) {
                Icon(
                    Icons.AutoMirrored.Filled.Send,
                    contentDescription = "Send",
                    tint = if (input.isNotBlank()) VoGold else VoTextMuted.copy(alpha = 0.5f)
                )
            }
        }
    }

    if (showPlusSheet) {
        ModalBottomSheet(
            onDismissRequest = { showPlusSheet = false },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            containerColor = VoBackground
        ) {
            ChatPlusBottomSheetContent(
                hasMessagesToArchive = state.chat.any { it.fromUser },
                hasVaultDocuments = state.scanSets.isNotEmpty(),
                onDeepResearch = {
                    showPlusSheet = false
                    showDeepResearchDialog = true
                },
                onUploadFileOrEmail = {
                    showPlusSheet = false
                    fileOrEmailPicker.launch(arrayOf("*/*"))
                },
                onPasteEmail = {
                    showPlusSheet = false
                    showPasteEmailDialog = true
                },
                onCheckCitations = {
                    showPlusSheet = false
                    viewModel.checkCitations(input.trim().takeIf { it.isNotBlank() })
                },
                onAttachVaultDoc = {
                    showPlusSheet = false
                    showAttachVaultSheet = true
                },
                onArchiveChat = {
                    showPlusSheet = false
                    viewModel.archiveCurrentChat(manual = true)
                }
            )
        }
    }

    if (showPasteEmailDialog) {
        PasteEmailDialog(
            onDismiss = { showPasteEmailDialog = false },
            onSubmit = { sender, subject, body ->
                showPasteEmailDialog = false
                viewModel.ingestPastedOrSharedEmail(
                    text = body,
                    subject = subject.takeIf { it.isNotBlank() },
                    sender = sender.takeIf { it.isNotBlank() },
                    sourceLabel = "Pasted email"
                )
            }
        )
    }

    if (showAttachVaultSheet) {
        ModalBottomSheet(
            onDismissRequest = { showAttachVaultSheet = false },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            containerColor = VoBackground
        ) {
            AttachVaultDocumentSheetContent(
                sets = state.scanSets,
                onPick = { picked ->
                    showAttachVaultSheet = false
                    viewModel.attachVaultDocumentToChat(picked)
                }
            )
        }
    }

    if (showDeepResearchDialog) {
        DeepResearchPromptDialog(
            initialQuestion = input.trim(),
            defaultJurisdiction = state.jurisdiction.ifBlank { "Global" },
            hasVaultDocuments = state.files.isNotEmpty(),
            onDismiss = { showDeepResearchDialog = false },
            onStart = { q, jur, includeVault ->
                showDeepResearchDialog = false
                input = ""
                viewModel.startSealedDeepResearch(q, jur, includeVault)
            }
        )
    }
}

@Composable
private fun SealProgressCard(stage: SealStage) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(bottom = 8.dp)
            .background(VoSurface, RoundedCornerShape(12.dp))
            .padding(12.dp)
    ) {
        Text(stage.label, color = VoTextPrimary, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
        Spacer(Modifier.height(8.dp))
        LinearProgressIndicator(
            progress = { stage.progress },
            modifier = Modifier.fillMaxWidth(),
            color = VoAccentBlue,
            trackColor = VoBackground
        )
    }
}

@Composable
private fun PendingPreviewCard(
    previews: List<PendingFilePreview>,
    onConfirm: () -> Unit,
    onCancel: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(bottom = 8.dp)
            .background(VoSurface, RoundedCornerShape(12.dp))
            .padding(12.dp)
    ) {
        Text(
            "READY TO SEAL",
            color = VoAccentBlue, fontSize = 11.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.5.sp
        )
        Spacer(Modifier.height(8.dp))
        previews.forEach { preview ->
            Text(preview.fileName, color = VoTextPrimary, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
            Text(
                "%.1f MB".format(preview.sizeBytes / (1024f * 1024f)),
                color = VoTextMuted, fontSize = 11.sp
            )
            if (preview.displayText.isNotBlank()) {
                Text(
                    preview.displayText,
                    color = VoTextMuted, fontSize = 11.sp,
                    maxLines = 2, overflow = TextOverflow.Ellipsis
                )
            }
            Spacer(Modifier.height(4.dp))
            HashDetailsExpander(label = "SHA-512", hash = preview.sha512)
            Spacer(Modifier.height(8.dp))
        }
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            OutlinedButton(onClick = onCancel) { Text("Cancel", color = VoTextMuted) }
            Spacer(Modifier.width(8.dp))
            Button(onClick = onConfirm, colors = ButtonDefaults.buttonColors(containerColor = VoGold)) {
                Text("Seal", color = VoBackground)
            }
        }
    }
}

/**
 * One chat row, matching the mock-up: the user speaks on the right in a blue
 * bubble; Verum Omnis answers on the left behind the blue-circle badge.
 *
 * The avatar is the identity — there is no author label, because every non-user
 * message is [VERUM_OMNIS] and the underlying model is never disclosed (spec §1).
 * Corner radii are the mock-up's asymmetric bubbles: the corner nearest the
 * speaker is squared off (3.dp).
 */
@Composable
private fun ChatBubble(msg: ChatMessage) {
    if (msg.fromUser) {
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            Box(
                modifier = Modifier
                    .widthIn(max = 300.dp)
                    .background(
                        VoAccentBlue.copy(alpha = 0.18f),
                        RoundedCornerShape(14.dp, 14.dp, 3.dp, 14.dp)
                    )
                    .border(
                        1.dp,
                        VoBlueBorder.copy(alpha = 0.6f),
                        RoundedCornerShape(14.dp, 14.dp, 3.dp, 14.dp)
                    )
                    .padding(horizontal = 14.dp, vertical = 10.dp)
            ) {
                Text(msg.text, color = VoHeading, fontSize = 13.sp)
            }
        }
    } else {
        var expanded by remember(msg.text) { mutableStateOf(false) }
        val canCollapse = msg.text.length > 360
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.Start,
            verticalAlignment = Alignment.Top
        ) {
            Image(
                painter = painterResource(R.drawable.vo_badge),
                contentDescription = VERUM_OMNIS,
                modifier = Modifier.size(26.dp).clip(CircleShape)
            )
            Spacer(Modifier.width(10.dp))
            Column(
                modifier = Modifier
                    .widthIn(max = 300.dp)
                    .background(VoPanel, RoundedCornerShape(3.dp, 14.dp, 14.dp, 14.dp))
                    .border(
                        1.dp,
                        VoPanelBorder,
                        RoundedCornerShape(3.dp, 14.dp, 14.dp, 14.dp)
                    )
                    .padding(horizontal = 14.dp, vertical = 12.dp)
            ) {
                Text(
                    msg.text,
                    color = VoTextBody,
                    fontSize = 13.sp,
                    lineHeight = 20.sp,
                    maxLines = if (canCollapse && !expanded) 8 else Int.MAX_VALUE,
                    overflow = TextOverflow.Ellipsis
                )
                if (canCollapse) {
                    TextButton(
                        onClick = { expanded = !expanded },
                        contentPadding = PaddingValues(horizontal = 0.dp, vertical = 2.dp)
                    ) {
                        Text(
                            if (expanded) "Show less" else "Read full message",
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
private fun SuggestedPromptsCard(prompts: List<String>, onPick: (String) -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(VoSurface, RoundedCornerShape(12.dp))
            .border(1.dp, VoBorder, RoundedCornerShape(12.dp))
            .padding(12.dp)
    ) {
        Text(
            "TRY ASKING",
            color = VoAccentBlue,
            fontSize = 11.sp,
            fontWeight = FontWeight.Bold,
            letterSpacing = 1.5.sp
        )
        Spacer(Modifier.height(8.dp))
        prompts.forEach { prompt ->
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 4.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .border(1.dp, VoBorder, RoundedCornerShape(10.dp))
                    .clickable { onPick(prompt) }
                    .padding(horizontal = 12.dp, vertical = 10.dp)
            ) {
                Text(prompt, color = VoTextPrimary, fontSize = 13.sp)
            }
        }
    }
}

@Composable
private fun ThinkingBubble() {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(
            modifier = Modifier
                .background(VoSurface, RoundedCornerShape(16.dp))
                .border(1.dp, VoBorder, RoundedCornerShape(16.dp))
                .padding(12.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator(color = VoAccentBlue, modifier = Modifier.size(14.dp), strokeWidth = 2.dp)
                Spacer(Modifier.width(8.dp))
                Text("Verum Omnis is thinking…", color = VoTextMuted, fontSize = 13.sp)
            }
        }
    }
}
