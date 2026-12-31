package com.verumomnis.forensic.ui

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Chat
import androidx.compose.material.icons.filled.AccountBalance
import androidx.compose.material.icons.filled.AccessTime
import androidx.compose.material.icons.filled.Calculate
import androidx.compose.material.icons.automirrored.filled.CompareArrows
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Difference
import androidx.compose.material.icons.filled.Email
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.automirrored.filled.MenuBook
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.PhotoCamera
import androidx.compose.material.icons.filled.QrCodeScanner
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.TravelExplore
import androidx.compose.material.icons.filled.UploadFile
import androidx.compose.material.icons.filled.Verified
import androidx.compose.material.icons.filled.VerifiedUser
import androidx.compose.material.icons.filled.TaskAlt
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import com.verumomnis.forensic.ui.theme.JetBrainsMono
import com.verumomnis.forensic.ui.theme.VoBackground
import com.verumomnis.forensic.ui.theme.VoTextMuted
import com.verumomnis.forensic.ui.theme.VoTextPrimary
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

private enum class Screen { STORY, LANDING, SCAN_HOME, CHAT, REPORT, EMAIL, TAX, VAULT, SEAL_DOCUMENT, VERIFY_DOCUMENT, SCAN_SEAL, SCAN_SEAL_RESULT, CONSTITUTION, SEALING_GUIDE, TIMELINE, ACTOR_PROFILE, CONTRADICTION_DETAIL, REPORT_COMPARISON, SETTINGS }

/**
 * Verification is centralised on the website (Constitution §7: the
 * Verification Hub) — all verify actions open the one canonical URL,
 * shared with the QR seal metadata.
 */
private val WEBSITE_VERIFY_URL = com.verumomnis.forensic.seal.SealMetadataCodec.VERIFY_BASE_URL

/** Debug-only: show the device-tier/RAM readout in the chat top bar. */
private const val DEBUG_SHOW_DEVICE_TIER = false

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun VerumApp(
    viewModel: VerumViewModel,
    onCaptureLocation: () -> Unit = {},
    onSharePdf: (java.io.File) -> String? = { null },
    onExportEmail: (com.verumomnis.forensic.model.SealedEmail) -> Unit = {},
    onReadConstitution: () -> Unit = {},
    onStorySeen: () -> Unit = {},
    initialScreen: String = "STORY",
    initialMenuOpen: Boolean = false
) {
    val state by viewModel.state.collectAsState()
    var screen by rememberSaveable { mutableStateOf(runCatching { Screen.valueOf(initialScreen) }
        .getOrDefault(Screen.LANDING).let { if (it == Screen.SCAN_HOME) Screen.SEAL_DOCUMENT else it }) }
    var showMenu by remember { mutableStateOf(initialMenuOpen) }
    var confirmNewScan by remember { mutableStateOf(false) }
    val context = LocalContext.current

    // Persisted in-app back stack (saved across screen rotation).
    var backStackNames by rememberSaveable { mutableStateOf(emptyList<String>()) }
    fun navigate(target: Screen) {
        val destination = if (target == Screen.SCAN_HOME) Screen.SEAL_DOCUMENT else target
        if (destination != screen) {
            backStackNames = backStackNames + screen.name
            screen = destination
        }
    }
    fun goBack() {
        if (backStackNames.isNotEmpty()) {
            val prev = runCatching { Screen.valueOf(backStackNames.last()) }.getOrDefault(Screen.LANDING)
            backStackNames = backStackNames.dropLast(1)
            screen = prev
        } else {
            screen = Screen.LANDING
        }
    }
    fun resetToHome() {
        backStackNames = emptyList()
        viewModel.clearSealDocument()
        screen = Screen.LANDING
    }
    fun openSealing() {
        if (!state.sealBusy) viewModel.clearSealDocument()
        navigate(Screen.SEAL_DOCUMENT)
    }
    BackHandler(enabled = backStackNames.isNotEmpty() && !showMenu) { goBack() }

    val scope = rememberCoroutineScope()
    val locationPermission = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted -> if (granted) onCaptureLocation() }

    LaunchedEffect(Unit) {
        val granted = ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED
        if (granted) onCaptureLocation() else locationPermission.launch(Manifest.permission.ACCESS_FINE_LOCATION)
    }

    // A constitutional hard stop dismisses any open menu and blocks the entire UI.
    LaunchedEffect(state.guardianBlock) {
        if (state.guardianBlock != null) showMenu = false
    }

    // Auto-advance from the scan home to the report once the seal pipeline completes.
    LaunchedEffect(state.sealStage) {
        if (screen == Screen.SCAN_HOME && state.sealStage == SealStage.DONE && state.report != null) {
            navigate(Screen.REPORT)
        }
    }

    // Everything picked is validated, hashed and previewed before the user confirms the seal.
    val sealPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isEmpty()) return@rememberLauncherForActivityResult
        val gps = state.gps
        val resolver = context.contentResolver
        scope.launch(Dispatchers.IO) {
            viewModel.setSealStage(SealStage.HASHING)
            val ingestor = MediaIngestor(context)
            val previews = mutableListOf<PendingFilePreview>()
            val errors = mutableListOf<String>()
            val baseMediaCount = viewModel.mediaCount()
            uris.forEachIndexed { index, uri ->
                val mime = resolver.getType(uri) ?: ""
                val result = runCatching {
                    if (mime.startsWith("image") || mime.startsWith("video")) {
                        ingestor.ingest(uri, gps, baseMediaCount + index + 1)
                    } else {
                        ingestor.ingestDocument(uri)
                    }
                }.getOrElse { IngestResult.Error.ReadFailed(it.message ?: "unknown error") }

                when (result) {
                    is IngestResult.DocumentSuccess -> previews += PendingFilePreview(
                        fileName = result.fileName,
                        mimeType = result.mimeType,
                        sizeBytes = result.sizeBytes,
                        sha512 = result.sha512,
                        displayText = listOfNotNull(
                            result.extractionCoverage?.summary(),
                            result.text.take(280) + if (result.text.length > 280) "…" else ""
                        ).joinToString("\n"),
                        isMedia = false,
                        documentText = result.text,
                        extractionCoverage = result.extractionCoverage
                    )
                    is IngestResult.MediaSuccess -> previews += PendingFilePreview(
                        fileName = result.evidence.fileName,
                        mimeType = result.evidence.mimeType,
                        sizeBytes = result.sizeBytes,
                        sha512 = result.evidence.sha512,
                        displayText = buildString {
                            append(result.evidence.kind.name)
                            result.evidence.width?.let { append(" · ${it}×${result.evidence.height ?: 0}") }
                            result.evidence.durationMs?.let { append(" · ${it / 1000}s") }
                        },
                        isMedia = true,
                        mediaEvidence = result.evidence
                    )
                    is IngestResult.Error -> errors += "${uri.lastPathSegment ?: result.javaClass.simpleName}: ${result.message}"
                }
            }
            launch(Dispatchers.Main) {
                if (previews.isNotEmpty()) {
                    viewModel.setPendingFiles(previews)
                } else {
                    viewModel.setSealStage(SealStage.IDLE)
                }
                errors.forEach { viewModel.postEngine("Upload error · $it") }
            }
        }
    }
    val verifyPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let {
            runCatching { MediaIngestor(context).hashOf(it) }
                .onSuccess { (name, hash) -> viewModel.verifyUploaded(name, hash) }
        }
    }

    Surface(modifier = Modifier.fillMaxSize(), color = VoBackground) {
        Box(modifier = Modifier.fillMaxSize()) {
            ConstellationBackground(modifier = Modifier.fillMaxSize())

            if (screen == Screen.STORY) {
                StoryScreen(
                    onEnter = { onStorySeen(); resetToHome() },
                    onReadConstitution = { onStorySeen(); navigate(Screen.CONSTITUTION) }
                )
            } else if (screen == Screen.LANDING) {
                // Landing per the Verum Vault mock-up (§3.1). Stat tiles are bound
                // to real vault state rather than the mock-up's literals: a count
                // that does not move when you seal something is worse than no count.
                LandingScreen(
                    sealedCount = state.vaultSealedCount,
                    verifiedCount = state.vaultVerifiedCount,
                    flaggedCount = state.vaultFlaggedCount,
                    recent = state.recentActivity,
                    onVerify = { openWebsiteVerify(context) },
                    onSeal = { openSealing() },
                    onAskVerum = { navigate(Screen.CHAT) },
                    onViewAll = { navigate(Screen.VAULT) },
                    onOpenRecent = { navigate(Screen.VAULT) },
                    onConstitution = { navigate(Screen.CONSTITUTION) },
                    onSealingGuide = { navigate(Screen.SEALING_GUIDE) },
                    onDocuments = { navigate(Screen.VAULT) },
                    onScanQr = { navigate(Screen.SCAN_SEAL) },
                    onSettings = { navigate(Screen.SETTINGS) }
                )
            } else {
                Scaffold(
                    containerColor = Color.Transparent,
                    // Only the top inset is handled elsewhere: VerumTopBar consumes the
                    // status-bar inset itself so its background paints behind the clock.
                    // The bottom inset MUST be kept here, or screen content is clipped
                    // underneath the system navigation bar.
                    contentWindowInsets = WindowInsets.navigationBars,
                    topBar = {
                        VerumTopBar(
                            title = when (screen) {
                                Screen.SCAN_HOME -> "Seal Document"
                                // Spec §1/§3.7: the AI is "Verum Omnis" everywhere.
                                Screen.CHAT -> "Verum Omnis"
                                Screen.REPORT -> "Forensic Report"
                                Screen.EMAIL -> "Sealed Email"
                                Screen.TAX -> "Tax Return"
                                Screen.VAULT -> "Evidence Vault"
                                Screen.SEAL_DOCUMENT -> "Seal Document"
                                Screen.VERIFY_DOCUMENT -> "Verify Document"
                                Screen.SCAN_SEAL -> "Scan Seal QR"
                                Screen.SCAN_SEAL_RESULT -> "Seal Verification"
                                Screen.CONSTITUTION -> "Constitution"
                                Screen.SEALING_GUIDE -> "Sealing guide"
                                Screen.TIMELINE -> "Event Timeline"
                                Screen.ACTOR_PROFILE -> "Actor Profiles"
                                Screen.CONTRADICTION_DETAIL -> "Contradictions"
                                Screen.REPORT_COMPARISON -> "Report Comparison"
                                Screen.SETTINGS -> "Settings"
                                Screen.STORY -> ""
                                Screen.LANDING -> ""
                            },
                            onBack = if (screen == Screen.LANDING) null else ({ goBack() }),
                            trailing = {
                                // The device tier / RAM readout used to live here, but on the
                                // chat screen (back arrow + logo + 2 icons) it squeezed the
                                // wordmark down to "V…". It is diagnostic information and is
                                // already shown in Settings > About (Device / RAM rows).
                                if (screen == Screen.CHAT) {
                                    IconButton(
                                        onClick = { navigate(Screen.REPORT) },
                                        enabled = state.report != null
                                    ) { Icon(Icons.Filled.Description, contentDescription = "Report", tint = if (state.report != null) com.verumomnis.forensic.ui.theme.VoAccentBlue else VoTextMuted) }
                                }
                                if (screen == Screen.VAULT) {
                                    IconButton(onClick = { navigate(Screen.SETTINGS) }) { Icon(Icons.Filled.Settings, contentDescription = "Settings", tint = com.verumomnis.forensic.ui.theme.VoAccentBlue) }
                                } else {
                                    IconButton(onClick = { navigate(Screen.VAULT) }) { Icon(Icons.Filled.Folder, contentDescription = "Vault", tint = com.verumomnis.forensic.ui.theme.VoAccentBlue) }
                                }
                            }
                        )
                    }
                ) { padding ->
                    // imePadding here (rather than per-screen) keeps every text field in the
                    // app — chat, case name, email, tax, seal — above the on-screen keyboard.
                    Box(
                        modifier = Modifier
                            .padding(padding)
                            .imePadding()
                            .fillMaxSize()
                    ) {
                        when (screen) {
                            Screen.CHAT -> ChatScreen(state, viewModel, onPlus = { showMenu = true })
                            Screen.REPORT -> ReportScreen(
                                state = state,
                                viewModel = viewModel,
                                onSharePdf = onSharePdf,
                                onNewScan = {
                                    if (state.report == null && state.scanResult == null) {
                                        openSealing()
                                    } else {
                                        confirmNewScan = true
                                    }
                                }
                            )
                            Screen.EMAIL -> EmailScreen(state, viewModel, onExportEmail)
                            Screen.TAX -> TaxScreen(viewModel)
                            Screen.VAULT -> {
                                // Read the vault as it is now, not as it was when the last job finished.
                                LaunchedEffect(Unit) { viewModel.refreshVaultStats() }
                                VaultRedesignScreen(
                                    allSets = state.scanSets,
                                    onOpenArtifact = { openVaultArtifact(context, it.file) },
                                    onDeleteSet = { viewModel.deleteScanSet(it) },
                                    onEmptyVault = { viewModel.emptyVault() },
                                    onNewDocument = { openSealing() },
                                    onRetryReportPdf = viewModel::retryReportPdf,
                                    reportPdfError = state.reportPdfError,
                                    reportPdfGenerating = state.reportPdfGenerating,
                                    onShareArtifact = { artifact ->
                                        com.verumomnis.forensic.pdf.SealedPdfExporter(context).share(artifact.file)
                                    },
                                    archivedChats = state.archivedChats,
                                    onOpenArchivedChatPdf = { session -> viewModel.openArchivedChatPdf(context, session) },
                                    onShareArchivedChatPdf = { session -> viewModel.shareArchivedChatPdf(context, session) }
                                )
                            }
                            Screen.STORY -> {}
                            Screen.LANDING -> {}
                            Screen.VERIFY_DOCUMENT -> VerifyDocumentScreen(
                                state = state,
                                viewModel = viewModel,
                                onBack = { goBack() },
                                onNavigateSeal = { navigate(Screen.SEAL_DOCUMENT) }
                            )
                            Screen.SCAN_HOME, Screen.SEAL_DOCUMENT -> SealDocumentScreen(
                                state = state,
                                viewModel = viewModel,
                                onBack = { goBack() },
                                onNavigateReport = { navigate(Screen.REPORT) },
                                onNavigateDocuments = { navigate(Screen.VAULT) },
                                onOpenSealingGuide = { navigate(Screen.SEALING_GUIDE) }
                            )
                            Screen.SCAN_SEAL -> ScanSealScreen(
                                state = state,
                                viewModel = viewModel,
                                onBack = { goBack() },
                                onResult = { navigate(Screen.SCAN_SEAL_RESULT) }
                            )
                            Screen.SCAN_SEAL_RESULT -> ScanSealResultScreen(
                                state = state,
                                onBack = { goBack() },
                                onScanAgain = {
                                    viewModel.clearScanSeal()
                                    if (backStackNames.lastOrNull() == Screen.SCAN_SEAL.name) {
                                        goBack()
                                    } else {
                                        screen = Screen.SCAN_SEAL
                                    }
                                }
                            )
                            Screen.CONSTITUTION -> ConstitutionScreen()
                            Screen.SEALING_GUIDE -> CryptographicSealingScreen()
                            Screen.TIMELINE -> TimelineVisualizationScreen(state = state)
                            Screen.ACTOR_PROFILE -> ActorProfileScreen(state = state)
                            Screen.CONTRADICTION_DETAIL -> ContradictionDetailScreen(state = state)
                            Screen.REPORT_COMPARISON -> ReportComparisonScreen(state = state, viewModel = viewModel)
                            Screen.SETTINGS -> SettingsScreen(
                                state = state,
                                viewModel = viewModel,
                                onNavigateConstitution = { navigate(Screen.CONSTITUTION) },
                                onNavigateSealingGuide = { navigate(Screen.SEALING_GUIDE) }
                            )
                        }
                    }
                }
            }

            if (showMenu) {
                ModalBottomSheet(
                    onDismissRequest = { showMenu = false },
                    sheetState = rememberModalBottomSheetState(),
                    containerColor = VoBackground
                ) {
                    ActionsSheet(
                        onSealDocument = { showMenu = false; openSealing() },
                        onAddMedia = { showMenu = false; sealPicker.launch(arrayOf("image/*", "video/*")) },
                        onVerify = { showMenu = false; verifyPicker.launch(arrayOf("application/pdf", "*/*")) },
                        onVerifyWebsite = { showMenu = false; openWebsiteVerify(context) },
                        onScanSeal = { showMenu = false; navigate(Screen.SCAN_SEAL) },
                        onDeepResearch = { showMenu = false; viewModel.deepResearch() },
                        onDraftEmail = { showMenu = false; navigate(Screen.EMAIL) },
                        onTax = { showMenu = false; navigate(Screen.TAX) },
                        onReport = {
                            showMenu = false
                            if (state.report != null) navigate(Screen.REPORT)
                            else viewModel.postEngine("Choose Seal document with forensic report to create a report.")
                        },
                        onVault = { showMenu = false; navigate(Screen.VAULT) },
                        onTimeline = { showMenu = false; navigate(Screen.TIMELINE) },
                        onActorProfile = { showMenu = false; navigate(Screen.ACTOR_PROFILE) },
                        onContradictionDetail = { showMenu = false; navigate(Screen.CONTRADICTION_DETAIL) },
                        onReportComparison = { showMenu = false; navigate(Screen.REPORT_COMPARISON) },
                        onSettings = { showMenu = false; navigate(Screen.SETTINGS) },
                        onReadConstitution = { showMenu = false; navigate(Screen.CONSTITUTION) },
                        onSealingGuide = { showMenu = false; navigate(Screen.SEALING_GUIDE) }
                    )
                }
            }

            if (confirmNewScan) {
                VoConfirmDialog(
                    title = "Start a new scan?",
                    message = "This clears the current case from this session. Sealed files already in the vault are kept. This cannot be undone.",
                    confirmLabel = "New scan",
                    onConfirm = { viewModel.clearCase(); resetToHome() },
                    onDismiss = { confirmNewScan = false }
                )
            }

            if (screen != Screen.CONSTITUTION) state.guardianBlock?.let { assessment ->
                GuardianBlockScreen(
                    assessment = assessment,
                    report = state.report,
                    reportPdfFile = state.reportPdfFile,
                    reportPdfGenerating = state.reportPdfGenerating,
                    reportPdfError = state.reportPdfError,
                    onRetryPdf = viewModel::retryReportPdf,
                    onSharePdf = onSharePdf,
                    onClearCase = {
                        viewModel.clearCase()
                        viewModel.clearGuardianBlock()
                        resetToHome()
                    },
                    onReadConstitution = { navigate(Screen.CONSTITUTION) }
                )
            }
        }
    }
}

/**
 * The sealed-action sheet: seven entries, no duplicates. Format choices live
 * inside the seal screen (private/commercial chips); verify lives on the
 * verify screen.
 */
@Composable
private fun ActionsSheet(
    onSealDocument: () -> Unit,
    onAddMedia: () -> Unit,
    onVerify: () -> Unit,
    onVerifyWebsite: () -> Unit,
    onScanSeal: () -> Unit,
    onDeepResearch: () -> Unit,
    onDraftEmail: () -> Unit,
    onTax: () -> Unit,
    onReport: () -> Unit,
    onVault: () -> Unit,
    onTimeline: () -> Unit,
    onActorProfile: () -> Unit,
    onContradictionDetail: () -> Unit,
    onReportComparison: () -> Unit,
    onSettings: () -> Unit,
    onReadConstitution: () -> Unit,
    onSealingGuide: () -> Unit
) {
    var moreTools by remember { mutableStateOf(false) }
    Column(modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 8.dp)) {
        Text("SEALED ACTIONS", color = com.verumomnis.forensic.ui.theme.VoAccentBlue, fontSize = 11.sp, letterSpacing = 2.sp, fontWeight = FontWeight.Bold)
        Text(
            "Seal only, or add a forensic report. Saved evidence stays in your vault.",
            color = VoTextMuted, fontSize = 11.sp, modifier = Modifier.padding(top = 4.dp, bottom = 8.dp)
        )
        ActionRow(Icons.Filled.Verified, "Seal document", "Choose seal only or seal with a forensic report", onSealDocument)
        ActionRow(Icons.Filled.TaskAlt, "Check document", "Open the website Verification Hub", onVerifyWebsite)
        ActionRow(Icons.Filled.Description, "View sealed report", "Open your current forensic report", onReport)
        ActionRow(Icons.Filled.Lock, "Open vault", "Your saved documents and reports", onVault)
        ActionRow(Icons.Filled.Settings, "Settings", "Privacy, security and app configuration", onSettings)
        ActionRow(Icons.AutoMirrored.Filled.MenuBook, "How sealing works", "Fingerprints, certificates, QR details and verification", onSealingGuide)
        ActionRow(Icons.Filled.Add, if (moreTools) "Fewer tools" else "More tools", "Other case and legal tools", { moreTools = !moreTools })
        if (moreTools) {
        ActionRow(Icons.Filled.PhotoCamera, "Add photo / video", "GPS + timestamp anchored, sealed", onAddMedia)
        // Constitution §7: verification authority lives at the Verification Hub.
        // The on-device option is a vault integrity check, never a verdict.
        ActionRow(Icons.Filled.VerifiedUser, "Vault integrity check", "Compare a file's hash against the sealed vault (not verification)", onVerify)
        ActionRow(Icons.Filled.QrCodeScanner, "Scan Seal QR", "Point camera at a sealed document QR", onScanSeal)
        ActionRow(Icons.Filled.TravelExplore, "Deep research", "AI reads the sealed case file", onDeepResearch)
        ActionRow(Icons.Filled.Email, "Draft sealed email", "AI-drafted, delivered as a sealed PDF", onDraftEmail)
        ActionRow(Icons.Filled.Calculate, "Tax return", "Company or individual · 50% of accountant fee", onTax)
        ActionRow(Icons.Filled.AccessTime, "Event timeline", "Chronological reconstruction of evidence", onTimeline)
        ActionRow(Icons.Filled.Person, "Actor profiles", "Anchored person mentions and contradictions", onActorProfile)
        ActionRow(Icons.Filled.Difference, "Contradiction analysis", "Detailed contradiction breakdown", onContradictionDetail)
        ActionRow(Icons.AutoMirrored.Filled.CompareArrows, "Report comparison", "Side-by-side report analysis", onReportComparison)
        ActionRow(Icons.Filled.AccountBalance, "Read Constitution", "Verum Omnis governing principles", onReadConstitution)
        }
        Spacer(Modifier.height(12.dp))
    }
}

private fun openWebsiteVerify(context: android.content.Context) {
    runCatching {
        context.startActivity(
            android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(WEBSITE_VERIFY_URL))
        )
    }
}

@Composable
private fun ActionRow(icon: ImageVector, title: String, subtitle: String, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .clickable(onClick = onClick)
            .padding(vertical = 10.dp, horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(icon, contentDescription = title, tint = com.verumomnis.forensic.ui.theme.VoAccentBlue, modifier = Modifier.size(24.dp))
        Spacer(Modifier.width(14.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(title, color = VoTextPrimary, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
            Text(subtitle, color = VoTextMuted, fontSize = 11.sp)
        }
    }
}
