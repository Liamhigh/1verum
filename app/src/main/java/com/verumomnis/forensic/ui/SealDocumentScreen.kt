package com.verumomnis.forensic.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.*
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import com.verumomnis.forensic.ui.theme.VoBorderDim
import com.verumomnis.forensic.ui.theme.VoGoldBorder
import com.verumomnis.forensic.ui.theme.VoGoldWashStrong
import com.verumomnis.forensic.ui.theme.VoGreenBright
import com.verumomnis.forensic.ui.theme.VoNavy1
import com.verumomnis.forensic.ui.theme.VoNavy2
import com.verumomnis.forensic.ui.theme.VoRedText
import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.Fingerprint
import androidx.compose.material.icons.filled.LocationOn
import androidx.compose.material.icons.filled.RadioButtonUnchecked
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.AttachFile
import androidx.compose.material.icons.filled.Business
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.FileUpload
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.QrCode2
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.TextButton
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.withFrameNanos
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.verumomnis.forensic.core.Constitution
import com.verumomnis.forensic.engine.JurisdictionService
import com.verumomnis.forensic.engine.llm.ModelProvisionStatus
import com.verumomnis.forensic.work.ForensicReportWorker
import com.verumomnis.forensic.R
import com.verumomnis.forensic.pdf.QrCodeGenerator
import com.verumomnis.forensic.seal.SealMetadataCodec
import com.verumomnis.forensic.ui.theme.Cormorant
import com.verumomnis.forensic.ui.theme.JetBrainsMono
import com.verumomnis.forensic.ui.theme.SourceSans
import com.verumomnis.forensic.ui.theme.VoAccentBlue
import com.verumomnis.forensic.ui.theme.VoBackground
import com.verumomnis.forensic.ui.theme.VoBlueBorder
import com.verumomnis.forensic.ui.theme.VoBorder
import com.verumomnis.forensic.ui.theme.VoGold
import com.verumomnis.forensic.ui.theme.VoGoldDark
import com.verumomnis.forensic.ui.theme.VoGoldSoft
import com.verumomnis.forensic.ui.theme.VoHeading
import com.verumomnis.forensic.ui.theme.VoGreen
import com.verumomnis.forensic.ui.theme.VoRed
import com.verumomnis.forensic.ui.theme.VoSurfaceAlt
import com.verumomnis.forensic.ui.theme.VoTextMuted
import com.verumomnis.forensic.ui.theme.VoTextPrimary
import com.verumomnis.forensic.ui.theme.VoTextSecondary
import com.verumomnis.forensic.pdf.PdfBundleInput
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class, androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
fun SealDocumentScreen(
    state: UiState,
    viewModel: VerumViewModel,
    onBack: () -> Unit,
    onNavigateReport: () -> Unit = {},
    onNavigateDocuments: () -> Unit = {},
    onOpenSealingGuide: () -> Unit = {}
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val scrollState = rememberScrollState()
    var showOptionalDetails by rememberSaveable { mutableStateOf(false) }
    var copyingPdfSelection by remember { mutableStateOf(false) }
    val sealErrorBringIntoView = remember { BringIntoViewRequester() }
    LaunchedEffect(state.sealError) {
        if (state.sealError.isNotEmpty()) {
            // Let the error text compose first, then scroll it into view.
            withFrameNanos { }
            runCatching { sealErrorBringIntoView.bringIntoView() }
        }
    }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNotEmpty()) {
            copyingPdfSelection = true
            scope.launch(Dispatchers.IO) {
                val staged = mutableListOf<PdfBundleInput>()
                try {
                    uris.forEach { uri ->
                        val name = viewModel.uriFileName(uri, context).ifBlank { "document.pdf" }
                        val file = File(context.cacheDir, "seal-pick-${java.util.UUID.randomUUID()}.pdf")
                        staged += PdfBundleInput(name, file)
                        val copied = context.contentResolver.openInputStream(uri)?.use { stream ->
                            file.outputStream().use { output -> stream.copyTo(output) }
                            true
                        } ?: false
                        check(copied && file.isFile && file.length() > 0L) {
                            "Could not read $name from the selected location."
                        }
                    }
                    val singleBytes = staged.singleOrNull()?.file?.readBytes()
                    withContext(Dispatchers.Main) {
                        if (staged.size == 1) {
                            val file = staged.single().file
                            viewModel.selectPdfForSealing(
                                requireNotNull(singleBytes), staged.single().fileName, file.length()
                            )
                            file.delete()
                        } else {
                            viewModel.selectPdfsForSealing(staged)
                        }
                        copyingPdfSelection = false
                    }
                } catch (error: Exception) {
                    staged.forEach { it.file.delete() }
                    withContext(Dispatchers.Main) {
                        copyingPdfSelection = false
                        viewModel.setSealSelectionError(
                            error.message ?: "The selected PDFs could not be read."
                        )
                    }
                }
            }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(scrollState)
            .padding(horizontal = 20.dp, vertical = 16.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterHorizontally),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                NavLink("Seal Document", selected = true, onClick = {})
                NavLink("Verify on Website", selected = false, onClick = { openWebsiteVerify(context) })
                NavLink("How sealing works", selected = false, onClick = onOpenSealingGuide)
            }
            Spacer(Modifier.height(8.dp))
            HeaderSection()
            Spacer(Modifier.height(20.dp))
            if (!state.sealBusy && !state.sealForensicRunning && !copyingPdfSelection &&
                !state.sealPdfLoading && state.sealResult == null) {
            SealingModeSelector(selected = state.sealMode, onSelect = viewModel::setSealMode)
            if (state.sealMode == "forensic") {
                var selectedTrack by remember { mutableStateOf(com.verumomnis.forensic.engine.ai.LegalTrackSelection.current) }
                Spacer(Modifier.height(14.dp))
                Label("Legal track — kept separate in every document")
                ModeCard(
                    icon = Icons.Filled.Shield,
                    title = "Civil track",
                    body = "Civil extraction and civil contradictions only. Criminal-track content is never borrowed into this document.",
                    active = selectedTrack == "CIVIL",
                    onClick = { selectedTrack = "CIVIL"; com.verumomnis.forensic.engine.ai.LegalTrackSelection.set("CIVIL") }
                )
                Spacer(Modifier.height(8.dp))
                ModeCard(
                    icon = Icons.Filled.Shield,
                    title = "Criminal track",
                    body = "Criminal extraction and criminal contradictions only. Findings are stated as fact once verified; verdicts belong to the court.",
                    active = selectedTrack == "CRIMINAL",
                    onClick = { selectedTrack = "CRIMINAL"; com.verumomnis.forensic.engine.ai.LegalTrackSelection.set("CRIMINAL") }
                )
                Spacer(Modifier.height(14.dp))
                CaseVenueSelector(
                    selectedVenueCode = state.selectedVenueCode,
                    gpsSuggestion = JurisdictionService.resolve(state.gps),
                    onSelect = viewModel::setSelectedVenue
                )
            }
            Spacer(Modifier.height(20.dp))
            UploadZone(
                hasFile = state.sealPdfBytes != null,
                onClick = { picker.launch(arrayOf("application/pdf")) }
            )
            if (state.sealPdfBytes != null) {
                Spacer(Modifier.height(12.dp))
                FileInfoCard(name = state.sealPdfName, size = formatFileSize(state.sealPdfSize), onClear = { viewModel.clearSealDocument() })
                if (state.sealBundleSources.isNotEmpty()) {
                    Spacer(Modifier.height(12.dp))
                    Column(
                        modifier = Modifier.fillMaxWidth()
                            .background(VoSurfaceAlt.copy(alpha = 0.08f), RoundedCornerShape(10.dp))
                            .border(1.dp, VoBorder.copy(alpha = 0.5f), RoundedCornerShape(10.dp))
                            .padding(14.dp)
                    ) {
                        Text(
                            "BUNDLE ORDER · ${state.sealBundleSources.size} SOURCE PDFs",
                            color = VoGold,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                        state.sealBundleSources.forEach { source ->
                            Spacer(Modifier.height(8.dp))
                            Text(
                                "Pages ${source.provenance.firstBundlePage}–${source.provenance.lastBundlePage} · ${source.provenance.fileName}",
                                color = VoTextPrimary,
                                fontSize = 12.sp,
                                lineHeight = 17.sp
                            )
                        }
                        Spacer(Modifier.height(8.dp))
                        Text(
                            "Original PDFs stay unchanged in the Vault. The merged bundle is a new document; any earlier seals or signatures cover only their originals. Report page numbers refer to this bundle.",
                            color = VoTextMuted,
                            fontSize = 12.sp,
                            lineHeight = 17.sp
                        )
                    }
                }
            }
            if (copyingPdfSelection || state.sealPdfLoading) {
                Spacer(Modifier.height(12.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(18.dp),
                        color = VoAccentBlue,
                        strokeWidth = 2.dp
                    )
                    Spacer(Modifier.width(10.dp))
                    Text("Preparing the PDF bundle…", color = VoTextMuted, fontSize = 13.sp)
                }
            }
            Spacer(Modifier.height(20.dp))
            Text(
                "GPS and device details are captured when available. You can seal without running analysis. Identity and GPS stay on your Private Certificate unless you include them in the public QR code.",
                color = VoTextMuted, fontSize = 14.sp, lineHeight = 20.sp
            )
            Spacer(Modifier.height(16.dp))
            IdentitySection(
                identity = state.sealIdentity,
                includeInQr = state.includeIdentityInQr,
                onIdentityChange = viewModel::setIdentity,
                onIncludeInQr = viewModel::setIncludeIdentityInQr
            )
            Spacer(Modifier.height(12.dp))
            PasswordSection(
                enabled = state.passwordProtect,
                onToggle = viewModel::setPasswordProtect,
                password = state.sealPassword,
                confirm = state.sealPasswordConfirm,
                onPasswordChange = { p, c -> viewModel.setPassword(p, c) },
                error = if (state.passwordProtect && state.sealError.contains("password", ignoreCase = true)) state.sealError else "",
                errorBringIntoView = sealErrorBringIntoView
            )
            Spacer(Modifier.height(8.dp))
            TextButton(
                onClick = { showOptionalDetails = !showOptionalDetails },
                modifier = Modifier.heightIn(min = 48.dp)
            ) {
                Text(if (showOptionalDetails) "Hide optional details" else "+ Optional details",
                    color = VoAccentBlue, fontSize = 14.sp)
            }
            if (showOptionalDetails) {
            Text("Commercial use", color = VoTextMuted, fontSize = 13.sp)
            Spacer(Modifier.height(12.dp))
            SealTypeSelector(selected = state.sealType, onSelect = viewModel::setSealType)
            if (state.sealType == "commercial") {
                Spacer(Modifier.height(16.dp))
                Label("Organisation Name")
                VoTextField(value = state.sealOrganisation, onValueChange = viewModel::setSealOrganisation, placeholder = "e.g., Standard Bank, FNB, Legal Firm…")
            }
            }
            Spacer(Modifier.height(24.dp))
            val notificationPermission = rememberLauncherForActivityResult(
                ActivityResultContracts.RequestPermission()
            ) {
                // Notifications are optional; the durable report job runs either way.
                viewModel.sealDocument()
            }
            SealButton(
                label = if (state.sealMode == "forensic") "Seal with forensic report" else "Seal document",
                enabled = state.sealPdfBytes != null && !state.sealBusy &&
                    !copyingPdfSelection && !state.sealPdfLoading,
                busy = state.sealBusy,
                onClick = {
                    if (state.sealMode == "forensic" &&
                        Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                        context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
                    ) {
                        notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
                    } else {
                        viewModel.sealDocument()
                    }
                }
            )
            Spacer(Modifier.height(20.dp))
            // Batch 5 audio, video, photo and chat-export sealing, also offered here where users seal.
            // Same panel and same sealing code (sealPickedFiles) as the Verify screen.
            AudioSealPanel(viewModel)
            }
            if (state.sealBusy) {
                Text(state.sealPdfName, color = VoTextPrimary, fontSize = 14.sp)
                Spacer(Modifier.height(8.dp))
                Text(when {
                    state.sealSourceAlreadySealed -> "Verified sealed original — preparing forensic report…"
                    state.sealForensicRequested -> "Sealing document and preparing forensic report…"
                    else -> "Sealing document…"
                }, color = VoTextMuted, fontSize = 13.sp)
            }
            if (state.sealNotice.isNotEmpty()) {
                Spacer(Modifier.height(12.dp))
                Text(state.sealNotice, color = VoAccentBlue, fontSize = 13.sp, lineHeight = 19.sp,
                    textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth())
            }
            if (state.sealError.isNotEmpty()) {
                Spacer(Modifier.height(12.dp))
                val shownInline = state.passwordProtect && state.sealError.contains("password", ignoreCase = true) &&
                    !state.sealBusy && !state.sealForensicRunning && !copyingPdfSelection &&
                    !state.sealPdfLoading && state.sealResult == null
                if (!shownInline) {
                    Text(
                        state.sealError, color = VoRed, fontSize = 13.sp, textAlign = TextAlign.Center,
                        modifier = Modifier.fillMaxWidth().bringIntoViewRequester(sealErrorBringIntoView)
                    )
                }
            }
            if (state.sealCopyNeedsConfirm && !state.sealBusy) {
                Spacer(Modifier.height(12.dp))
                Text(
                    "If you have the original sealed file, choose that one instead. If this copy is all you have, you can " +
                        "seal it as a new document with today's date. It will not carry the date of the seal it names.",
                    color = VoTextMuted, fontSize = 13.sp, lineHeight = 19.sp,
                    textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth()
                )
                Spacer(Modifier.height(8.dp))
                OutlinedButton(onClick = { viewModel.sealCopyAsNewDocument() }, modifier = Modifier.fillMaxWidth()) {
                    Text("Seal this copy as a new document")
                }
            }
            if (state.sealPipeline.any { it.status != SealPipelineStepStatus.PENDING } || state.sealBusy) {
                Spacer(Modifier.height(24.dp))
                PipelineSection(state.sealPipeline, showForensicStep = !state.sealForensicRequested)
            }
            if (state.sealForensicRequested) {
                ForensicScanStatus(state = state, onOpenReport = onNavigateReport,
                    onShareReport = { state.reportPdfFile?.let { com.verumomnis.forensic.pdf.SealedPdfExporter(context).share(it) } },
                    onRetryReport = viewModel::retryReportPdf,
                    onUseMobileData = viewModel::useMobileDataForModel,
                    onContinueWithoutAi = viewModel::continueReportWithoutAi,
                    onFinishNow = viewModel::finishReportNow,
                    onStopReport = viewModel::stopReport)
            }
            PdfPageReviewCard(state, viewModel)
            state.sealResult?.let { result ->
                Spacer(Modifier.height(24.dp))
                ResultsCard(
                    result = result,
                    documentName = state.sealPdfName,
                    outputs = state.sealOutputs,
                    viewModel = viewModel,
                    context = context,
                    onVerifyClick = { openWebsiteVerify(context) }
                )
            }
            if (state.sealSourceAlreadySealed && !state.sealBusy && state.sealPdfBytes != null) {
                Spacer(Modifier.height(16.dp))
                if (state.laterAnchorStatus != "SUBMITTED") {
                    OutlinedButton(
                        onClick = { viewModel.anchorSealedOriginalLater() },
                        enabled = !state.laterAnchorBusy,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(if (state.laterAnchorBusy) "Submitting digest to OpenTimestamps…" else "Anchor this sealed file to Bitcoin now", color = VoAccentBlue)
                    }
                }
                if (state.laterAnchorMessage.isNotEmpty()) {
                    Spacer(Modifier.height(8.dp))
                    Text(state.laterAnchorMessage, color = VoAccentBlue, fontSize = 13.sp, lineHeight = 19.sp,
                        modifier = Modifier.fillMaxWidth())
                }
                if (state.laterAnchorReceiptFile?.isFile == true) {
                    Spacer(Modifier.height(8.dp))
                    OutlinedButton(
                        onClick = { viewModel.shareLaterAnchorReceipt(context) },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("Save / share anchor receipt (.ots)", color = VoAccentBlue)
                    }
                }
            }
            if (state.sealResult == null && state.websiteSealedFile?.isFile == true) {
                Spacer(Modifier.height(16.dp))
                OutlinedButton(
                    onClick = { viewModel.shareWebsiteSealedFile(context) },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("Save / share sealed source PDF", color = VoAccentBlue)
                }
            }
            val finishedRun = state.sealResult != null ||
                state.sealPipeline.any { it.status != SealPipelineStepStatus.PENDING }
            if (!state.sealBusy && !state.sealForensicRunning && finishedRun) {
                TextButton(onClick = { viewModel.clearSealDocument() }) {
                    Text(if (state.sealResult != null) "Seal another document" else "Start another document",
                        color = VoAccentBlue)
                }
            }
            Spacer(Modifier.height(32.dp))
            Footer()
    }
}

@Composable
private fun NavLink(label: String, selected: Boolean, onClick: () -> Unit) {
    Text(
        text = label.uppercase(),
        fontFamily = JetBrainsMono,
        fontSize = 11.sp,
        letterSpacing = 1.sp,
        color = if (selected) VoGold else VoAccentBlue,
        modifier = Modifier.clickable(onClick = onClick)
    )
}

@Composable
private fun HeaderSection() {
    Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.fillMaxWidth()) {
        // The TopBar already shows the Verum Omnis banner; a second large banner here
        // pushed the file picker and Seal button below the fold on phones.
        // Eyebrow kicker (§2.1): mono, uppercase, ls 0.15em, gold.
        VoKicker("Document content stays on your device", center = true)
        Spacer(Modifier.height(12.dp))
        // Page h1 (§2.2): serif light, tight tracking, off-white.
        VoSerifHeading("Seal a document", fontSize = 34, center = true)
        Spacer(Modifier.height(8.dp))
        Text(
            "Choose a PDF and seal it, with or without an on-device forensic report.",
            fontFamily = SourceSans,
            fontSize = 15.sp,
            color = VoTextMuted,
            lineHeight = 22.sp,
            textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth(0.95f)
        )
    }
}

/**
 * Upload zone mirroring the website: dashed blue border that turns gold once
 * a file is selected, 16dp radius, faint blue-tinted background.
 */
@Composable
private fun UploadZone(hasFile: Boolean, onClick: () -> Unit) {
    val borderColor = if (hasFile) VoGold else VoBlueBorder
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 180.dp)
            .drawBehind {
                drawRoundRect(
                    color = borderColor,
                    style = Stroke(
                        width = 2.dp.toPx(),
                        pathEffect = PathEffect.dashPathEffect(floatArrayOf(12.dp.toPx() / 2, 8.dp.toPx() / 2))
                    ),
                    cornerRadius = CornerRadius(16.dp.toPx())
                )
            }
            .clip(RoundedCornerShape(16.dp))
            .background(VoSurfaceAlt.copy(alpha = 0.08f))
            .clickable(onClick = onClick),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Icon(Icons.Filled.FileUpload, contentDescription = null, tint = if (hasFile) VoGold else VoAccentBlue, modifier = Modifier.size(48.dp))
        Spacer(Modifier.height(12.dp))
        Text(
            if (hasFile) "Replace selected PDF(s)" else "Choose PDF document(s)",
            fontFamily = Cormorant,
            fontSize = 22.sp,
            color = VoHeading,
            textAlign = TextAlign.Center
        )
        Spacer(Modifier.height(6.dp))
        Text(
            "Select one or more PDFs. Multiple files are merged in selection order into one sealed bundle; the report uses bundle page numbers.",
            fontSize = 13.sp,
            color = VoAccentBlue,
            lineHeight = 18.sp,
            textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth(0.85f)
        )
    }
}

/**
 * LE banner (§3.9): 135° blue→gold wash gradient, 2dp solid blue border,
 * 12dp radius, mono green uppercase title.
 */
@Composable
private fun LawEnforcementBanner() {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(
                Brush.linearGradient(
                    listOf(VoAccentBlue.copy(alpha = 0.15f), VoAccentBlue.copy(alpha = 0.04f))
                ),
                RoundedCornerShape(12.dp)
            )
            .border(2.dp, VoAccentBlue, RoundedCornerShape(12.dp))
            .padding(horizontal = 24.dp, vertical = 18.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text(
            "FREE FOR LAW ENFORCEMENT & PRIVATE CITIZENS",
            color = VoGreen,
            fontFamily = JetBrainsMono,
            fontSize = 13.sp,
            fontWeight = FontWeight.Bold,
            letterSpacing = 1.8.sp,
            textAlign = TextAlign.Center
        )
        Spacer(Modifier.height(6.dp))
        Text(
            "Secure document sealing with forensic verification — powered by the Verum Omnis cryptographic platform. Commercial sealing requires licensing.",
            color = VoTextMuted,
            fontSize = 12.sp,
            lineHeight = 18.sp,
            textAlign = TextAlign.Center
        )
    }
}

/**
 * Sealing mode selector mirroring the website's mode cards:
 * "Seal Only — Tamper Protection" (default) vs "Seal + Forensic Analysis".
 */
@Composable
private fun SealingModeSelector(selected: String, onSelect: (String) -> Unit) {
    Column(modifier = Modifier.fillMaxWidth()) {
        Label("Sealing Mode")
        ModeCard(
            icon = Icons.Filled.Shield,
            title = "Seal document",
            body = "Protect your PDF with a watermark, QR code and cryptographic seal. Record available GPS and device details. No content analysis. Only the document hash is sent for blockchain timestamping.",
            active = selected == "seal-only",
            onClick = { onSelect("seal-only") }
        )
        Spacer(Modifier.height(10.dp))
        ModeCard(
            icon = Icons.Filled.Search,
            title = "Seal document with forensic report",
            body = "Everything above, plus Hybrid Protocol analysis: AI as paralegal under Constitution v8.0 reads the sealed input, the deterministic engine verifies quotations and file structure, and human review completes findings. Content stays on your device.",
            active = selected == "forensic",
            onClick = { onSelect("forensic") }
        )
    }
}

@Composable
private fun ModeCard(icon: androidx.compose.ui.graphics.vector.ImageVector, title: String, body: String, active: Boolean, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(if (active) VoGold.copy(alpha = 0.08f) else VoSurfaceAlt.copy(alpha = 0.08f))
            .border(1.dp, if (active) VoGold else VoBlueBorder, RoundedCornerShape(12.dp))
            .clickable(onClick = onClick)
            .padding(16.dp)
    ) {
        Icon(icon, contentDescription = null, tint = if (active) VoGold else VoAccentBlue, modifier = Modifier.size(20.dp))
        Spacer(Modifier.width(12.dp))
        Column {
            Text(
                title,
                color = if (active) VoGold else VoTextPrimary,
                fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold
            )
            Spacer(Modifier.height(6.dp))
            Text(body, color = if (active) VoTextPrimary else VoTextMuted, fontSize = 12.sp, lineHeight = 18.sp)
        }
    }
}

/**
 * Live status of the Nine-Brain forensic scan that runs after sealing in
 * "Seal + Forensic Analysis" mode, with a link to the sealed report.
 */
@Composable
internal fun ForensicScanStatus(state: UiState, onOpenReport: () -> Unit,
                              onShareReport: () -> Unit, onRetryReport: () -> Unit,
                              onUseMobileData: () -> Unit = {}, onContinueWithoutAi: () -> Unit = {},
                              onFinishNow: () -> Unit = {}, onStopReport: () -> Unit = {}) {
    val linkedReport = state.sealReportReference.isNotBlank() && state.report?.reference == state.sealReportReference
    val scanning = state.sealForensicRunning || (linkedReport && state.reportPdfGenerating)
    val done = linkedReport && !scanning && state.reportPdfFile?.isFile == true && state.reportPdfError.isBlank()
    val error = if (linkedReport) state.reportPdfError else state.sealForensicError
    if (!scanning && !done && error.isBlank()) return
    val forensicProgress = if (state.forensicWorkPercent > 0) state.forensicWorkPercent / 100f
        else state.sealStage.progress
    Spacer(Modifier.height(24.dp))
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(
                Brush.verticalGradient(listOf(VoNavy2.copy(alpha = 0.85f), VoNavy1)),
                RoundedCornerShape(16.dp)
            )
            .border(
                1.dp,
                when {
                    scanning -> VoGoldBorder
                    done -> VoGreen.copy(alpha = 0.35f)
                    else -> VoBorder
                },
                RoundedCornerShape(16.dp)
            )
            .padding(16.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
            ForensicScanEmblem(
                scanning = scanning,
                done = done,
                failed = error.isNotBlank() && !scanning,
                progress = forensicProgress
            )
            Spacer(Modifier.width(14.dp))
            Text(
                "Forensic report",
                fontFamily = Cormorant,
                fontWeight = FontWeight.Medium,
                fontSize = 22.sp,
                color = VoHeading,
                modifier = Modifier.weight(1f)
            )
            if (!scanning && (done || error.isNotBlank())) {
                Icon(
                    imageVector = if (done) Icons.Filled.CheckCircle
                        else Icons.Filled.ErrorOutline,
                    contentDescription = null,
                    tint = if (done) VoGreen else VoRed,
                    modifier = Modifier.size(22.dp)
                )
            }
        }
        Spacer(Modifier.height(14.dp))
        val model = state.modelProvision
        val onAiModel = scanning && state.forensicWorkStage == ForensicReportWorker.STAGE_AI_MODEL
        val waitingForWifi = onAiModel && model.state == ModelProvisionStatus.State.WAITING_FOR_WIFI
        val downloadingModel = onAiModel && model.state == ModelProvisionStatus.State.RUNNING
        if (scanning) {
            Text(
                if (waitingForWifi || downloadingModel) model.detail
                else state.forensicWorkDetail.ifBlank {
                    if (state.reportPdfGenerating) "Preparing extraction and report…" else "Sealing the document before background analysis starts…"
                },
                color = VoTextPrimary, fontSize = 13.sp)
            if (state.forensicWorkPage > 0 && state.forensicWorkTotalPages > 0) {
                Spacer(Modifier.height(6.dp))
                Text(
                    "Page ${state.forensicWorkPage} of ${state.forensicWorkTotalPages}",
                    color = VoAccentBlue,
                    fontSize = 12.sp
                )
            }
            Spacer(Modifier.height(10.dp))
            // While the model downloads the bar is the download's own, so it moves.
            if (!waitingForWifi) {
                SealingProgressBar(progress = if (downloadingModel) model.progress else forensicProgress, active = true)
                Spacer(Modifier.height(8.dp))
            }
            if (waitingForWifi) {
                Text(
                    "Turn on Wi-Fi and it carries on by itself, or choose:",
                    color = VoTextPrimary, fontSize = 13.sp
                )
                Spacer(Modifier.height(8.dp))
                VerumPrimaryButton(
                    label = "Use mobile data",
                    onClick = onUseMobileData,
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(Modifier.height(8.dp))
                OutlinedButton(onClick = onContinueWithoutAi, modifier = Modifier.fillMaxWidth()) {
                    Text("Make the report without the AI", color = VoAccentBlue)
                }
                Spacer(Modifier.height(8.dp))
            }
            if (state.forensicAiWorking) {
                VerumPrimaryButton(
                    label = "Finish now with what the AI has read",
                    onClick = onFinishNow,
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(Modifier.height(8.dp))
            }
            if (state.sealForensicRunning) {
                OutlinedButton(onClick = onStopReport, modifier = Modifier.fillMaxWidth()) {
                    Text("Stop the report", color = VoAccentBlue)
                }
                Spacer(Modifier.height(8.dp))
            }
            Text(
                "Once the sealed PDF is ready, extraction and report generation continue if you leave this screen or rotate your phone. Force-stopping the app can stop background work.",
                color = VoTextMuted,
                fontSize = 11.sp,
                lineHeight = 16.sp
            )
        }
        if (error.isNotBlank() && !scanning) {
            Text(error, color = VoRed, fontSize = 13.sp)
            if (linkedReport) TextButton(onClick = onRetryReport) { Text("Retry report PDF", color = VoAccentBlue) }
        }
        if (done) {
            if (state.sealAiNote.isNotBlank()) {
                Text(
                    state.sealAiNote,
                    color = VoRedText, fontSize = 13.sp, lineHeight = 19.sp
                )
                Spacer(Modifier.height(10.dp))
            }
            Text(
                "Scan complete. Findings are forensic indicators for human review — not determinations of fraud.",
                color = VoTextMuted,
                fontSize = 12.sp,
                lineHeight = 18.sp
            )
            Spacer(Modifier.height(12.dp))
            VerumPrimaryButton(
                label = "View Forensic Report",
                onClick = onOpenReport,
                modifier = Modifier.fillMaxWidth()
            )
            Spacer(Modifier.height(8.dp))
            OutlinedButton(onClick = onShareReport, modifier = Modifier.fillMaxWidth()) {
                Text("Save / share forensic PDF", color = VoAccentBlue)
            }
        }
    }
}

/**
 * The website is the central verification hub (Constitution §7) — verify
 * actions open the canonical URL embedded in every seal QR.
 */
private fun openWebsiteVerify(context: Context) {
    runCatching {
        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(SealMetadataCodec.VERIFY_BASE_URL)))
    }
}

@Composable
private fun FileInfoCard(name: String, size: String, onClear: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(VoSurfaceAlt.copy(alpha = 0.12f), RoundedCornerShape(10.dp))
            .border(1.dp, VoBorder.copy(alpha = 0.5f), RoundedCornerShape(10.dp))
            .padding(16.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Filled.AttachFile, contentDescription = null, tint = VoAccentBlue, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(8.dp))
                Text(name, color = VoTextPrimary, fontSize = 14.sp, modifier = Modifier.weight(1f))
            }
            Text(size, color = VoAccentBlue, fontSize = 13.sp, modifier = Modifier.padding(start = 24.dp))
        }
        IconButton(onClick = onClear) {
            Icon(Icons.Filled.Close, contentDescription = "Clear", tint = VoAccentBlue)
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SealTypeSelector(selected: String, onSelect: (String) -> Unit) {
    FlowRow(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterHorizontally),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        SealTypeChip(icon = Icons.Filled.Home, label = "Private (Free)", active = selected == "private", onClick = { onSelect("private") })
        SealTypeChip(icon = Icons.Filled.Business, label = "Commercial", active = selected == "commercial", onClick = { onSelect("commercial") })
    }
}

/** Seal-type chip (§3.9 pill): mono uppercase, gold when active. */
@Composable
private fun SealTypeChip(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, active: Boolean, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .border(1.dp, if (active) VoGold.copy(alpha = 0.4f) else VoBorder, RoundedCornerShape(999.dp))
            .background(if (active) VoGold.copy(alpha = 0.10f) else Color.Transparent, RoundedCornerShape(999.dp))
            .clip(RoundedCornerShape(999.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 20.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(icon, contentDescription = null, tint = if (active) VoGold else VoAccentBlue, modifier = Modifier.size(16.dp))
        Spacer(Modifier.width(8.dp))
        Text(
            label.uppercase(),
            fontFamily = JetBrainsMono,
            fontSize = 12.sp,
            letterSpacing = 1.2.sp,
            color = if (active) VoGold else VoAccentBlue,
            fontWeight = if (active) FontWeight.Bold else FontWeight.Normal
        )
    }
}

@Composable
private fun IdentitySection(
    identity: SealIdentityInput,
    includeInQr: Boolean,
    onIdentityChange: (SealIdentityInput) -> Unit,
    onIncludeInQr: (Boolean) -> Unit
) {
    var expanded by remember { mutableStateOf(false) }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(VoSurfaceAlt.copy(alpha = 0.08f))
            .border(1.dp, VoBorder, RoundedCornerShape(14.dp))
            .padding(horizontal = 14.dp, vertical = 6.dp)
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .clickable { expanded = !expanded }
        ) {
            Icon(Icons.Filled.Add, contentDescription = null, tint = VoAccentBlue, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Text(
                "Add Sender Identity",
                fontSize = 15.sp,
                color = VoTextPrimary,
                modifier = Modifier.weight(1f)
            )
        }
        Text(
            "Optional name, physical address and ID or passport number. Used for your records and affidavit pre-fill.",
            fontSize = 13.sp,
            color = VoTextMuted,
            lineHeight = 18.sp,
            modifier = Modifier.padding(bottom = 8.dp)
        )
        if (expanded) {
            Spacer(Modifier.height(12.dp))
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(VoSurfaceAlt.copy(alpha = 0.08f), RoundedCornerShape(12.dp))
                    .border(1.dp, VoBorder.copy(alpha = 0.5f), RoundedCornerShape(12.dp))
                    .padding(16.dp)
            ) {
                Label("Full Name")
                VoTextField(
                    value = identity.fullName,
                    onValueChange = { onIdentityChange(identity.copy(fullName = it)) },
                    placeholder = "e.g., John van der Merwe"
                )
                Spacer(Modifier.height(10.dp))
                Label("ID / Passport Number")
                VoTextField(
                    value = identity.idNumber,
                    onValueChange = { onIdentityChange(identity.copy(idNumber = it)) },
                    placeholder = "e.g., 760101 1234 087"
                )
                Spacer(Modifier.height(10.dp))
                Label("Physical Address")
                VoTextField(
                    value = identity.address,
                    onValueChange = { onIdentityChange(identity.copy(address = it)) },
                    placeholder = "e.g., 12 Main Street, Sandton, Johannesburg"
                )
                Spacer(Modifier.height(10.dp))
                Label("Contact Email")
                VoTextField(
                    value = identity.email,
                    onValueChange = { onIdentityChange(identity.copy(email = it)) },
                    placeholder = "e.g., john@email.com",
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email, imeAction = ImeAction.Done)
                )
                Spacer(Modifier.height(12.dp))
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                ) {
                    Checkbox(
                        checked = includeInQr,
                        onCheckedChange = onIncludeInQr,
                        colors = CheckboxDefaults.colors(checkedColor = VoGold, checkmarkColor = VoBackground, uncheckedColor = VoBorder)
                    )
                    Text(
                        "Include identity + GPS in the public QR code",
                        fontSize = 14.sp,
                        color = VoTextPrimary,
                        modifier = Modifier.weight(1f)
                    )
                }
                Text(
                    if (includeInQr) {
                        "Anyone holding the document can read the name, address, ID and GPS from the QR code."
                    } else {
                        "Off by default. Those details stay only in the Private Certificate."
                    },
                    fontSize = 13.sp,
                    color = VoTextMuted,
                    lineHeight = 18.sp
                )
            }
        }
    }
}

@Composable
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
private fun PasswordSection(
    enabled: Boolean,
    onToggle: (Boolean) -> Unit,
    password: String,
    confirm: String,
    onPasswordChange: (String, String) -> Unit,
    error: String = "",
    errorBringIntoView: BringIntoViewRequester = remember { BringIntoViewRequester() }
) {
    var expanded by remember { mutableStateOf(false) }
    Column {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable { onToggle(!enabled); expanded = !enabled }
        ) {
            Checkbox(
                checked = enabled,
                onCheckedChange = { onToggle(it); expanded = !enabled },
                colors = CheckboxDefaults.colors(checkedColor = VoGold, checkmarkColor = VoBackground, uncheckedColor = VoBorder)
            )
            Spacer(Modifier.width(6.dp))
            Icon(Icons.Filled.Lock, contentDescription = null, tint = VoAccentBlue, modifier = Modifier.size(16.dp))
            Spacer(Modifier.width(6.dp))
            Text("Password protect this document", fontSize = 15.sp, color = VoTextPrimary)
        }
        if (enabled) {
            Spacer(Modifier.height(12.dp))
            Column {
                Text(
                    "The recipient must contact you to request this password before they can open the document. You will know they received it and opened it. This is your delivery receipt.",
                    fontSize = 12.sp,
                    color = VoTextSecondary,
                    lineHeight = 18.sp
                )
                Spacer(Modifier.height(10.dp))
                Label("Document Password")
                VoTextField(
                    value = password,
                    onValueChange = { onPasswordChange(it, confirm) },
                    placeholder = "Min 8 characters",
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password)
                )
                Spacer(Modifier.height(10.dp))
                Label("Confirm Password")
                VoTextField(
                    value = confirm,
                    onValueChange = { onPasswordChange(password, it) },
                    placeholder = "Re-enter password",
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password)
                )
                if (error.isNotBlank()) {
                    Spacer(Modifier.height(8.dp))
                    Text(
                        error,
                        color = VoRed,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.fillMaxWidth().bringIntoViewRequester(errorBringIntoView)
                    )
                }
            }
        }
    }
}

@Composable
private fun Label(text: String) {
    Text(
        text.uppercase(),
        fontFamily = JetBrainsMono,
        fontSize = 10.sp,
        letterSpacing = 0.8.sp,
        color = VoAccentBlue,
        modifier = Modifier.padding(bottom = 6.dp)
    )
}

@Composable
private fun VoTextField(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String = "",
    visualTransformation: androidx.compose.ui.text.input.VisualTransformation = androidx.compose.ui.text.input.VisualTransformation.None,
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default
) {
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        placeholder = { Text(placeholder, color = VoAccentBlue.copy(alpha = 0.5f)) },
        singleLine = true,
        visualTransformation = visualTransformation,
        keyboardOptions = keyboardOptions,
        colors = OutlinedTextFieldDefaults.colors(
            focusedBorderColor = VoAccentBlue,
            unfocusedBorderColor = VoBorder,
            focusedTextColor = VoTextPrimary,
            unfocusedTextColor = VoTextPrimary,
            focusedContainerColor = VoSurfaceAlt.copy(alpha = 0.15f),
            unfocusedContainerColor = VoSurfaceAlt.copy(alpha = 0.15f)
        ),
        shape = RoundedCornerShape(10.dp),
        modifier = Modifier.fillMaxWidth()
    )
}

/**
 * Seal CTA (§3.4): `linear-gradient(135deg, #D4A843, #b8942a)` fill, navy
 * mono uppercase text (never white), 12dp radius, 0.4 opacity when disabled.
 */
@Composable
private fun SealButton(label: String, enabled: Boolean, busy: Boolean, onClick: () -> Unit) {
    Button(
        onClick = onClick,
        enabled = enabled,
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 54.dp)
            .alpha(if (enabled) 1f else 0.4f),
        shape = RoundedCornerShape(12.dp),
        colors = ButtonDefaults.buttonColors(containerColor = Color.Transparent, disabledContainerColor = Color.Transparent),
        contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 12.dp, vertical = 0.dp)
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 54.dp)
                .background(Brush.linearGradient(listOf(VoGold, VoGoldDark))),
            contentAlignment = Alignment.Center
        ) {
            if (busy) {
                CircularProgressIndicator(color = VoBackground, modifier = Modifier.size(24.dp), strokeWidth = 2.dp)
            } else {
                Text(
                    label.uppercase(),
                    color = VoBackground,
                    fontFamily = JetBrainsMono,
                    fontWeight = FontWeight.Bold,
                    fontSize = 14.sp,
                    letterSpacing = 1.2.sp,
                    textAlign = TextAlign.Center
                )
            }
        }
    }
}

@Composable
private fun PipelineSection(pipeline: List<SealPipelineStep>, showForensicStep: Boolean = true) {
    val steps = pipeline.filter { showForensicStep || it.name != "Forensic report" }
    val completed = steps.count { it.status == SealPipelineStepStatus.COMPLETE }
    val progress = if (steps.isEmpty()) 0f else completed.toFloat() / steps.size
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(
                Brush.verticalGradient(listOf(VoNavy1, VoSurfaceAlt.copy(alpha = 0.10f), VoNavy1)),
                RoundedCornerShape(16.dp)
            )
            .border(1.dp, VoGoldBorder, RoundedCornerShape(16.dp))
            .padding(16.dp)
    ) {
        Text("Sealing Pipeline", fontFamily = Cormorant, fontWeight = FontWeight.Medium, fontSize = 22.sp, color = VoHeading)
        Spacer(Modifier.height(12.dp))
        SealingProgressBar(
            progress = progress,
            active = steps.any { it.status == SealPipelineStepStatus.PROCESSING },
            failed = steps.any { it.status == SealPipelineStepStatus.ERROR }
        )
        Spacer(Modifier.height(16.dp))
        steps.forEachIndexed { index, step ->
            PipelineStepRow(
                step = step,
                isFirst = index == 0,
                isLast = index == steps.lastIndex,
                previousComplete = index > 0 && steps[index - 1].status == SealPipelineStepStatus.COMPLETE
            )
        }
    }
}

@Composable
private fun PipelineStepRow(
    step: SealPipelineStep,
    isFirst: Boolean,
    isLast: Boolean,
    previousComplete: Boolean
) {
    val accent by animateColorAsState(
        targetValue = when (step.status) {
            SealPipelineStepStatus.PENDING -> VoBorderDim
            SealPipelineStepStatus.PROCESSING -> VoGold
            SealPipelineStepStatus.COMPLETE -> VoGreen
            SealPipelineStepStatus.ERROR -> VoRed
        },
        animationSpec = tween(350),
        label = "pipelineStepColor"
    )
    val active = step.status == SealPipelineStepStatus.PROCESSING
    val complete = step.status == SealPipelineStepStatus.COMPLETE
    val rowBackground by animateColorAsState(
        targetValue = when (step.status) {
            SealPipelineStepStatus.PROCESSING -> VoGoldWashStrong
            SealPipelineStepStatus.ERROR -> VoRed.copy(alpha = 0.08f)
            else -> Color.Transparent
        },
        animationSpec = tween(350),
        label = "pipelineStepBackground"
    )
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(IntrinsicSize.Min),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier
                .width(30.dp)
                .fillMaxHeight(),
            contentAlignment = Alignment.Center
        ) {
            Canvas(Modifier.matchParentSize()) {
                val x = size.width / 2f
                val middle = size.height / 2f
                val doneLine = VoGreen.copy(alpha = 0.55f)
                if (!isFirst) {
                    drawLine(
                        color = if (previousComplete) doneLine else VoBlueBorder,
                        start = Offset(x, 0f), end = Offset(x, middle),
                        strokeWidth = 1.5.dp.toPx()
                    )
                }
                if (!isLast) {
                    drawLine(
                        color = if (complete) doneLine else VoBlueBorder,
                        start = Offset(x, middle), end = Offset(x, size.height),
                        strokeWidth = 1.5.dp.toPx()
                    )
                }
            }
            Box(
                modifier = Modifier
                    .size(28.dp)
                    .background(VoNavy1, CircleShape),
                contentAlignment = Alignment.Center
            ) {
                if (active) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(26.dp),
                        color = VoGold,
                        strokeWidth = 2.5.dp,
                        strokeCap = StrokeCap.Round
                    )
                    Icon(
                        Icons.Filled.AutoAwesome,
                        contentDescription = null,
                        tint = VoGold,
                        modifier = Modifier.size(12.dp)
                    )
                } else {
                    Box(
                        modifier = Modifier
                            .size(26.dp)
                            .background(
                                if (step.status == SealPipelineStepStatus.PENDING) VoNavy1 else accent.copy(alpha = 0.14f),
                                CircleShape
                            )
                            .border(1.5.dp, accent, CircleShape),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = when (step.status) {
                                SealPipelineStepStatus.COMPLETE -> Icons.Filled.Check
                                SealPipelineStepStatus.ERROR -> Icons.Filled.Close
                                else -> pipelineStepIcon(step.name)
                            },
                            contentDescription = null,
                            tint = if (step.status == SealPipelineStepStatus.PENDING) VoAccentBlue.copy(alpha = 0.7f) else accent,
                            modifier = Modifier.size(if (step.status == SealPipelineStepStatus.PENDING) 13.dp else 16.dp)
                        )
                    }
                }
            }
        }
        Spacer(Modifier.width(10.dp))
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(vertical = 2.dp)
                .background(rowBackground, RoundedCornerShape(8.dp))
                .padding(horizontal = 10.dp, vertical = 7.dp)
        ) {
            Text(
                step.name,
                color = when {
                    active -> VoGoldSoft
                    step.status == SealPipelineStepStatus.ERROR -> VoRedText
                    step.status == SealPipelineStepStatus.PENDING -> VoTextPrimary.copy(alpha = 0.75f)
                    else -> VoTextPrimary
                },
                fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold
            )
            Text(step.detail, color = if (step.status == SealPipelineStepStatus.PENDING) VoTextMuted else VoAccentBlue,
                fontSize = 12.sp, lineHeight = 16.sp)
        }
    }
}

private fun pipelineStepIcon(name: String): androidx.compose.ui.graphics.vector.ImageVector = when (name) {
    "GPS + Device" -> Icons.Filled.LocationOn
    "SHA-256", "SHA-512" -> Icons.Filled.Fingerprint
    "OpenTimestamps" -> Icons.Filled.Schedule
    "A4 Watermark" -> Icons.Filled.Description
    "Clean QR Code" -> Icons.Filled.QrCode2
    "Seal Footer", "Finalize" -> Icons.Filled.Shield
    "Forensic report" -> Icons.Filled.Search
    else -> Icons.Filled.RadioButtonUnchecked
}

/** Rounded, smoothly animated determinate progress in the navy and gold palette. */
@Composable
private fun SealingProgressBar(progress: Float, active: Boolean, failed: Boolean = false) {
    val target = progress.coerceIn(0f, 1f)
    val animated by animateFloatAsState(
        targetValue = target,
        animationSpec = tween(durationMillis = 650, easing = FastOutSlowInEasing),
        label = "sealingProgress"
    )
    val shimmer = if (active) {
        val transition = rememberInfiniteTransition(label = "progressShimmer")
        val position by transition.animateFloat(
            initialValue = -0.3f,
            targetValue = 1.3f,
            animationSpec = infiniteRepeatable(animation = tween(1600, easing = LinearEasing)),
            label = "progressShimmerPosition"
        )
        position
    } else null
    Canvas(
        modifier = Modifier
            .fillMaxWidth()
            .height(8.dp)
            .clip(RoundedCornerShape(50))
            .semantics { progressBarRangeInfo = ProgressBarRangeInfo(target, 0f..1f) }
    ) {
        drawRect(VoBlueBorder.copy(alpha = 0.65f))
        val width = size.width * animated.coerceIn(0f, 1f)
        if (width > 0f) {
            drawRoundRect(
                brush = Brush.horizontalGradient(
                    colors = when {
                        failed -> listOf(VoRed, VoRedText)
                        target >= 1f -> listOf(VoGreen, VoGreenBright)
                        else -> listOf(VoGoldDark, VoGold, VoGoldSoft)
                    },
                    startX = 0f,
                    endX = size.width
                ),
                size = androidx.compose.ui.geometry.Size(width, size.height),
                cornerRadius = CornerRadius(size.height / 2f, size.height / 2f)
            )
            shimmer?.let {
                val center = width * it
                val band = (size.width * 0.22f).coerceAtLeast(1f)
                drawRoundRect(
                    brush = Brush.horizontalGradient(
                        colors = listOf(Color.Transparent, VoHeading.copy(alpha = 0.45f), Color.Transparent),
                        startX = center - band,
                        endX = center + band
                    ),
                    size = androidx.compose.ui.geometry.Size(width, size.height),
                    cornerRadius = CornerRadius(size.height / 2f, size.height / 2f)
                )
            }
        }
    }
}

/** The Verum globe inside a ring showing the forensic scan's current state. */
@Composable
private fun ForensicScanEmblem(scanning: Boolean, done: Boolean, failed: Boolean, progress: Float) {
    val accent = when {
        scanning -> VoGold
        done -> VoGreen
        failed -> VoRed
        else -> VoAccentBlue
    }
    val animated by animateFloatAsState(
        targetValue = if (done) 1f else progress.coerceIn(0f, 1f),
        animationSpec = tween(650, easing = FastOutSlowInEasing),
        label = "forensicEmblemProgress"
    )
    val angle = if (scanning) {
        val transition = rememberInfiniteTransition(label = "forensicEmblem")
        val rotation by transition.animateFloat(
            initialValue = 0f,
            targetValue = 360f,
            animationSpec = infiniteRepeatable(animation = tween(2200, easing = LinearEasing)),
            label = "forensicEmblemRotation"
        )
        rotation
    } else 0f
    Box(modifier = Modifier.size(56.dp), contentAlignment = Alignment.Center) {
        Canvas(Modifier.fillMaxSize()) {
            drawCircle(Brush.radialGradient(listOf(accent.copy(alpha = 0.18f), Color.Transparent)))
            val stroke = 2.dp.toPx()
            val inset = 4.dp.toPx()
            val arcSize = androidx.compose.ui.geometry.Size(size.width - inset * 2, size.height - inset * 2)
            drawCircle(VoBlueBorder, radius = (size.minDimension - inset * 2) / 2f, style = Stroke(stroke))
            if (animated > 0f) {
                drawArc(
                    color = accent,
                    startAngle = -90f,
                    sweepAngle = 360f * animated,
                    useCenter = false,
                    topLeft = Offset(inset, inset),
                    size = arcSize,
                    style = Stroke(stroke, cap = StrokeCap.Round)
                )
            }
            if (scanning) {
                drawArc(
                    color = VoGoldSoft,
                    startAngle = angle - 90f,
                    sweepAngle = 52f,
                    useCenter = false,
                    topLeft = Offset(inset, inset),
                    size = arcSize,
                    style = Stroke(stroke + 1.dp.toPx(), cap = StrokeCap.Round)
                )
            }
        }
        Image(
            painter = painterResource(R.drawable.vo_badge),
            contentDescription = null,
            modifier = Modifier.size(36.dp).clip(CircleShape)
        )
    }
}

@Composable
private fun ResultsCard(
    result: SealResult,
    documentName: String,
    outputs: List<SavedSealOutput>,
    viewModel: VerumViewModel,
    context: Context,
    onVerifyClick: () -> Unit
) {
    var showDetails by remember(result.sealId) { mutableStateOf(false) }
    // Sealed-at display timestamp — the actual sealing time carried by the
    // seal metadata (SealMetadata.t), never the time this card composes.
    val sealedAt = remember(result.sealedAtMs) {
        java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss 'UTC'", java.util.Locale.US)
            .apply { timeZone = java.util.TimeZone.getTimeZone("UTC") }
            .format(java.util.Date(result.sealedAtMs))
    }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(VoSurfaceAlt.copy(alpha = 0.12f), RoundedCornerShape(16.dp))
            .border(1.dp, VoBorder, RoundedCornerShape(16.dp))
            .padding(20.dp)
    ) {
        VoKicker("Seal Applied")
        Spacer(Modifier.height(6.dp))
        Text("Document Sealed", fontFamily = Cormorant, fontWeight = FontWeight.Medium, fontSize = 24.sp, color = VoHeading)
        Spacer(Modifier.height(14.dp))
        Text(documentName, color = VoTextPrimary, fontSize = 14.sp)
        Spacer(Modifier.height(12.dp))
        Text(
            "Verum Omnis never accuses or issues verdicts. Check this seal at verumglobal.foundation/verify.html.",
            color = VoTextMuted, fontSize = 13.sp, lineHeight = 18.sp
        )
        Spacer(Modifier.height(12.dp))
        if (outputs.isEmpty()) {
            DownloadButton(label = "Save / share sealed PDF", primary = true,
                modifier = Modifier.fillMaxWidth(),
                onClick = { viewModel.shareWebsiteSealedFile(context) })
        } else {
            var bundleMessage by remember { mutableStateOf("") }
            var askZipPassword by remember { mutableStateOf(false) }
            var zipPassword by remember { mutableStateOf("") }
            val protectedDoc = outputs.any { it.file.name.contains("sealed-protected", ignoreCase = true) }
            DownloadButton(
                label = "Share sealed bundle (ZIP)",
                primary = true,
                modifier = Modifier.fillMaxWidth(),
                onClick = {
                    if (protectedDoc) {
                        askZipPassword = true
                    } else {
                        bundleMessage = viewModel.shareSealedBundle(context)
                    }
                }
            )
            if (askZipPassword) {
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = zipPassword,
                    onValueChange = { zipPassword = it },
                    label = { Text("Password for the AES-256 ZIP") },
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(Modifier.height(8.dp))
                DownloadButton(
                    label = "Share encrypted bundle (ZIP)",
                    primary = true,
                    modifier = Modifier.fillMaxWidth(),
                    onClick = {
                        bundleMessage = viewModel.shareSealedBundle(context, zipPassword)
                        if (bundleMessage.isEmpty()) { askZipPassword = false; zipPassword = "" }
                    }
                )
            }
            if (bundleMessage.isNotEmpty()) {
                Spacer(Modifier.height(8.dp))
                Text(bundleMessage, color = VoAccentBlue, fontSize = 13.sp, lineHeight = 19.sp)
            }
            outputs.forEachIndexed { index, output ->
                Spacer(Modifier.height(8.dp))
                if (output.label == "Private certificate" || output.file.name.contains("PRIVATE-do-not-share", ignoreCase = true)) {
                    Text(
                        "Private certificate stays on this device and is not included in the share bundle.",
                        color = VoTextMuted, fontSize = 13.sp, lineHeight = 19.sp
                    )
                } else {
                    DownloadButton(
                        label = "Share " + output.label,
                        primary = false,
                        modifier = Modifier.fillMaxWidth(),
                        onClick = { com.verumomnis.forensic.pdf.SealedPdfExporter(context).share(output.file) }
                    )
                }
            }
            Spacer(Modifier.height(8.dp))
            DownloadButton(
                label = "Share .ots receipt as .ots.txt",
                primary = false,
                modifier = Modifier.fillMaxWidth(),
                onClick = { bundleMessage = viewModel.shareOtsAsText(context) }
            )
            Spacer(Modifier.height(8.dp))
            DownloadButton(
                label = "Send a reply asking the recipient to check on the website",
                primary = false,
                modifier = Modifier.fillMaxWidth(),
                onClick = { bundleMessage = viewModel.shareRecipientReply(context) }
            )
            Spacer(Modifier.height(8.dp))
            var driveLink by remember { mutableStateOf("") }
            OutlinedTextField(
                value = driveLink,
                onValueChange = { driveLink = it },
                label = { Text("Google Drive link") },
                modifier = Modifier.fillMaxWidth()
            )
            Spacer(Modifier.height(8.dp))
            DownloadButton(
                label = "Share Drive QR page",
                primary = false,
                modifier = Modifier.fillMaxWidth(),
                onClick = { bundleMessage = viewModel.shareDriveQrPage(context, driveLink) }
            )
        }
        TextButton(onClick = { showDetails = !showDetails }) {
            Text(if (showDetails) "Hide seal details" else "Show seal details", color = VoAccentBlue)
        }
        if (showDetails) {
        SealTimestampProofPanel(result, onDownloadProof = { shareOtsProof(context, result, documentName) })
        Spacer(Modifier.height(16.dp))
        // Document metadata as .id-field label/value rows (§3.3).
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .background(VoSurfaceAlt.copy(alpha = 0.08f), RoundedCornerShape(12.dp))
                .border(1.dp, VoBorder, RoundedCornerShape(12.dp))
                .padding(horizontal = 16.dp, vertical = 8.dp)
        ) {
            VoIdField("Document", documentName.ifBlank { "Sealed document" })
            VoIdField("SHA-512", result.sha512, valueColor = VoGreen)
            VoIdField("Sealed", sealedAt)
        VoIdField("Seal ID", result.sealId, valueColor = VoTextPrimary, lastRow = result.priorChain.isEmpty())
            if (result.priorChain.isNotEmpty()) {
                VoIdField("Chain of Custody", result.priorChain.joinToString(", "), valueColor = VoAccentBlue, lastRow = true)
            }
        }
        Spacer(Modifier.height(16.dp))
        PreviewSection()
        Spacer(Modifier.height(16.dp))
        QrPreview(result.verifyUrl)
        Spacer(Modifier.height(16.dp))
        HashRow("SHA-256 (OpenTimestamps)", result.sha256, VoGreen)
        Spacer(Modifier.height(12.dp))
        HashRow("SHA-512 (Verum Fingerprint)", result.sha512, VoGreen)
        Spacer(Modifier.height(16.dp))
        OutlinedButton(
            onClick = onVerifyClick,
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(10.dp),
            colors = ButtonDefaults.outlinedButtonColors(contentColor = VoAccentBlue),
            border = ButtonDefaults.outlinedButtonBorder.copy(brush = Brush.horizontalGradient(listOf(VoBorder, VoBorder)))
        ) {
            Icon(Icons.Filled.Visibility, contentDescription = null, tint = VoAccentBlue)
            Spacer(Modifier.width(8.dp))
            Text("Verify on verumglobal.foundation", color = VoAccentBlue)
        }
        Spacer(Modifier.height(12.dp))
        }
    }
}

@Composable
internal fun SealTimestampProofPanel(result: SealResult, onDownloadProof: () -> Unit) {
    val timestamp = sealTimestampPresentation(
        result.timestampSubmission, result.timestampVerification, result.otsProof?.isNotEmpty() == true
    )
    Column {
        VoHonestyNote(title = timestamp.title, text = timestamp.description)
        if (timestamp.canDownloadProof) {
            Spacer(Modifier.height(12.dp))
            DownloadButton(
                label = "Download .OTS Proof", primary = false,
                modifier = Modifier.fillMaxWidth(), onClick = onDownloadProof
            )
        }
    }
}

@Composable
private fun PreviewSection() {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(VoBackground.copy(alpha = 0.4f), RoundedCornerShape(12.dp))
            .border(1.dp, VoBorder.copy(alpha = 0.5f), RoundedCornerShape(12.dp))
            .padding(16.dp)
    ) {
        Text("What Your Sealed Document Looks Like", fontFamily = Cormorant, fontSize = 18.sp, color = VoHeading)
        Spacer(Modifier.height(8.dp))
        Text(
            "Every page carries the watermark, a header QR code for verumglobal.foundation/verify.html, and a footer with the SHA-512 and SHA-256 fingerprints. The bundle also includes the Seal Certificate, the Private Certificate, and, when the calendar accepts it, the Blockchain Anchor Certificate and .ots proof.",
            fontSize = 13.sp,
            color = VoTextMuted,
            lineHeight = 20.sp
        )
    }
}

@Composable
private fun QrPreview(verifyUrl: String) {
    val context = LocalContext.current
    val qrBitmap = remember(verifyUrl) { generateQrBitmap(context, verifyUrl) }
    Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.fillMaxWidth()) {
        qrBitmap?.let {
            androidx.compose.foundation.Image(
                bitmap = it.asImageBitmap(),
                contentDescription = "QR preview",
                modifier = Modifier.size(160.dp)
            )
        } ?: Box(modifier = Modifier.size(160.dp).background(Color.White, RoundedCornerShape(12.dp)), contentAlignment = Alignment.Center) {
            Icon(Icons.Filled.QrCode2, contentDescription = null, tint = Color.Black)
        }
        Spacer(Modifier.height(8.dp))
        Text("Clean QR — no border, no interfering box. Scans instantly.", fontSize = 12.sp, color = VoAccentBlue)
    }
}

private fun generateQrBitmap(context: Context, content: String): Bitmap? {
    return try {
        QrCodeGenerator.generate(content, 400)
    } catch (e: Exception) {
        null
    }
}

@Composable
private fun HashRow(label: String, value: String, valueColor: Color) {
    Column {
        Text(label.uppercase(), fontFamily = JetBrainsMono, fontSize = 10.sp, color = VoAccentBlue, letterSpacing = 0.8.sp)
        Spacer(Modifier.height(4.dp))
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .background(VoBackground.copy(alpha = 0.6f), RoundedCornerShape(10.dp))
                .border(1.dp, VoBorder.copy(alpha = 0.5f), RoundedCornerShape(10.dp))
                .padding(14.dp)
        ) {
            SelectionContainer {
                Text(value, fontFamily = JetBrainsMono, fontSize = 12.sp, color = valueColor)
            }
        }
    }
}

@Composable
private fun DownloadButton(label: String, primary: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val bg = if (primary) Brush.horizontalGradient(listOf(VoGold, VoGoldSoft.copy(alpha = 0.85f))) else null
    Button(
        onClick = onClick,
        modifier = modifier.heightIn(min = 48.dp),
        shape = RoundedCornerShape(10.dp),
        colors = ButtonDefaults.buttonColors(
            containerColor = if (primary) Color.Transparent else VoAccentBlue.copy(alpha = 0.08f),
            contentColor = if (primary) VoBackground else VoAccentBlue
        ),
        border = if (!primary) androidx.compose.foundation.BorderStroke(1.dp, VoAccentBlue) else null,
        contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 12.dp, vertical = 0.dp)
    ) {
        Box(
            modifier = if (bg != null) Modifier.fillMaxWidth().heightIn(min = 48.dp).background(bg) else Modifier.fillMaxWidth().heightIn(min = 48.dp),
            contentAlignment = Alignment.Center
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(Icons.Filled.Download, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
                Text(
                    label,
                    fontSize = 12.sp,
                    fontWeight = if (primary) FontWeight.Bold else FontWeight.SemiBold,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.weight(1f)
                )
            }
        }
    }
}

private fun shareOtsProof(context: Context, result: SealResult, documentName: String) {
    result.otsProof?.takeIf { it.isNotEmpty() }?.let { proof ->
        val dir = File(context.filesDir, "vault/reports/sealed").apply { mkdirs() }
        val file = com.verumomnis.forensic.pdf.SealedOutputNames.createUniqueFile(
            dir,
            com.verumomnis.forensic.pdf.SealedOutputNames.timestampProof(
                documentName, result.sealId, result.sealedAtMs
            )
        ).apply { writeBytes(proof) }
        com.verumomnis.forensic.pdf.SealedPdfExporter(context).share(file)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun InfoSection() {
    Column(modifier = Modifier.fillMaxWidth()) {
        VoKicker("The Sealing Pipeline")
        Spacer(Modifier.height(6.dp))
        Text("How Document Sealing Works", fontFamily = Cormorant, fontWeight = FontWeight.Normal, fontSize = 26.sp, color = VoHeading)
        Spacer(Modifier.height(8.dp))
        VoGoldRule()
        Spacer(Modifier.height(12.dp))
        Text(
            "Every document sealed by Verum Omnis receives a forensic-grade cryptographic seal. A seal proves the truth of the record: an exact byte-for-byte copy of the document as it stood when sealed. The court decides the matter.",
            fontSize = 15.sp,
            color = VoTextMuted,
            lineHeight = 22.sp
        )
        Spacer(Modifier.height(16.dp))
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
            maxItemsInEachRow = 2
        ) {
            InfoItem("A4 Watermark Background", "The full-page Verum Omnis watermark is applied at 20% opacity behind your content. Your document stays at full original size for maximum readability when printed.", Modifier.weight(1f))
            InfoItem("Clean QR Code", "QR code modules only — no border, no box, no interfering elements. Positioned top-right with natural white quiet zone and subtle gray panel. Scans instantly with any phone.", Modifier.weight(1f))
            InfoItem("Dual Hash", "SHA-256 for OpenTimestamps blockchain anchoring. SHA-512 as the Verum forensic fingerprint. Two independent hashes, zero trust required.", Modifier.weight(1f))
            InfoItem("Bitcoin Blockchain", "OpenTimestamps can submit a digest for later Bitcoin attestation. Check the recorded proof status; confirmation timing varies. A hash alone does not establish time or legal admissibility.", Modifier.weight(1f))
            InfoItem("Identity Pipeline", "Optional sender identity (name, ID, address, email) stays on the Private Certificate, together with GPS and device details, unless the sealer chooses to include it in the public QR code.", Modifier.weight(1f))
            InfoItem("GPS + Device", "Automatic geolocation and device fingerprint capture. Proves where and from what device the seal was applied.", Modifier.weight(1f))
            InfoItem("Password Protection", "Optional AES-256 password protection with delivery receipt cover page. Recipient must email sender for password — that email IS the read receipt.", Modifier.weight(1f))
            InfoItem("Tamper Detection", "Recipient uploads document to the Verification Hub. If SHA-512 doesn't match — 'TAMPERED — DO NOT ACCEPT'. Cryptographically impossible to forge.", Modifier.weight(1f))
        }
    }
}

@Composable
private fun InfoItem(title: String, body: String, modifier: Modifier = Modifier) {
    Column(
        modifier = modifier
            .background(VoSurfaceAlt.copy(alpha = 0.08f), RoundedCornerShape(12.dp))
            .border(1.dp, VoBorder.copy(alpha = 0.4f), RoundedCornerShape(12.dp))
            .padding(16.dp)
    ) {
        Text(title, fontFamily = Cormorant, fontSize = 17.sp, color = VoHeading, fontWeight = FontWeight.Medium)
        Spacer(Modifier.height(6.dp))
        Text(body, fontSize = 12.sp, color = VoAccentBlue, lineHeight = 18.sp)
    }
}

@Composable
private fun Footer() {
    // Canonical seal footer bar (§3.7): top hairline + centered mono blue copy.
    VoSealFooter()
}

private fun formatFileSize(size: Long): String {
    val mb = size / (1024 * 1024)
    return if (mb > 0) "%.2f MB".format(size / (1024.0 * 1024.0)) else "%.0f KB".format(size / 1024.0)
}
