package com.verumomnis.forensic.ui

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.widget.Toast
import androidx.core.content.FileProvider
import android.graphics.Bitmap
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import androidx.compose.foundation.Image
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.verumomnis.forensic.crypto.Sha512
import com.verumomnis.forensic.ui.theme.JetBrainsMono
import com.verumomnis.forensic.ui.theme.VoGreenBright
import com.verumomnis.forensic.ui.theme.VoRedText
import com.verumomnis.forensic.ui.theme.VoAccentBlue
import com.verumomnis.forensic.ui.theme.VoBackground
import com.verumomnis.forensic.ui.theme.VoGold
import com.verumomnis.forensic.ui.theme.VoHeading
import com.verumomnis.forensic.ui.theme.VoSurface
import com.verumomnis.forensic.ui.theme.VoTextMuted
import com.verumomnis.forensic.ui.theme.VoTextPrimary
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.io.OutputStream

/**
 * Which Constitution a reader view shows. v8.0 is the primary view; v6.1 and
 * v6.0 stay reachable as earlier versions.
 */
private enum class ConstitutionEdition(
    val chip: String,
    val textAsset: String?,
    val pdfAsset: String,
    val note: String
) {
    V8(
        chip = "v8.0",
        textAsset = "constitution-v8.md",
        pdfAsset = "constitution-v8.pdf",
        note = "Verum Omnis Constitution v8.0 — sealed"
    ),
    V6_1(
        chip = "v6.1 · EARLIER VERSION",
        textAsset = "constitution.md",
        pdfAsset = "",
        note = "Earlier version — v6.1, the engine's operating instrument"
    ),
    V6_0(
        chip = "v6.0 · EARLIER VERSION",
        textAsset = null,
        pdfAsset = "constitution.pdf",
        note = "Earlier version — v6.0, the version filed with the Constitutional Court"
    )
}

/** Seal ID of the sealed Constitution v8.0 PDF published at verumglobal.foundation. */
private const val CONSTITUTION_V8_SEAL_ID = "VO-9A4F3C5E825C"

/** SHA-512 of the sealed v8.0 PDF file itself, as served at verumglobal.foundation/constitution-v8.pdf. */
private const val CONSTITUTION_V8_PDF_SHA512 =
    "3360e3844641ec889b9718dfc645831a16a58802388a68086ca106ae45a598170ef9a74e64301385cf22061236beaebb22637d2c82f0a18c0fd16728df341b4b"

private const val CONSTITUTION_V8_DOWNLOAD_NAME = "Verum-Omnis-Constitution-v8.0-sealed.pdf"

/**
 * Full-bleed constitution reader (verumglobal.foundation style).
 *
 * The primary view is Constitution v8.0: its text (assets/constitution-v8.md,
 * copied byte-for-byte from the repo's CONSTITUTION-v8.md) and the sealed v8.0
 * PDF (assets/constitution-v8.pdf, byte-for-byte the file published at
 * verumglobal.foundation/constitution-v8.pdf). v6.1 text and the v6.0 sealed
 * PDF stay reachable, labelled as earlier versions.
 *
 * Pages of the PDF are rendered as full-width bitmaps with pinch-to-zoom and
 * double-tap zoom (pan while zoomed, state resets on page change). The shared
 * VerumTopBar supplies the slim top bar (logo + title); this screen is the
 * reader canvas plus the bottom page bar.
 */
@Composable
fun ConstitutionScreen() {
    val context = LocalContext.current
    var pageCount by remember { mutableIntStateOf(0) }
    var page by remember { mutableIntStateOf(0) }
    var bitmap by remember { mutableStateOf<Bitmap?>(null) }

    var edition by remember { mutableStateOf(ConstitutionEdition.V8) }
    var showSealedPdf by remember { mutableStateOf(false) }
    var blocks by remember { mutableStateOf<List<ConstitutionBlock>>(emptyList()) }
    // Runtime SHA-512 check of the bundled v8.0 PDF: null while checking.
    var v8PdfHash by remember { mutableStateOf<String?>(null) }
    var v8PdfChecked by remember { mutableStateOf(false) }

    // v6.0 has only the sealed PDF in the app.
    val pdfView = showSealedPdf || edition.textAsset == null

    LaunchedEffect(Unit) {
        v8PdfHash = withContext(Dispatchers.IO) {
            runCatching {
                context.assets.open(ConstitutionEdition.V8.pdfAsset).use { Sha512.hash(it) }
            }.getOrNull()
        }
        v8PdfChecked = true
    }

    LaunchedEffect(edition) {
        page = 0
        bitmap = null
        pageCount = 0
        blocks = emptyList()
        val asset = edition.textAsset ?: return@LaunchedEffect
        blocks = withContext(Dispatchers.IO) {
            runCatching {
                ConstitutionMarkdown.parse(
                    context.assets.open(asset).bufferedReader().use { it.readText() }
                )
            }.getOrDefault(emptyList())
        }
    }

    LaunchedEffect(page, pdfView, edition) {
        if (!pdfView) return@LaunchedEffect
        val (bmp, count) = renderConstitutionPage(context, edition.pdfAsset, page)
        if (count > 0) pageCount = count
        if (bmp != null) bitmap = bmp
    }

    Column(modifier = Modifier.fillMaxSize().background(VoBackground)) {
        EditionBar(edition = edition, onSelect = { edition = it; showSealedPdf = false })
        ReaderModeBar(
            edition = edition,
            showSealedPdf = pdfView,
            onSelect = { showSealedPdf = it }
        )
        if (edition == ConstitutionEdition.V8) {
            V8SealPanel(
                pdfHash = v8PdfHash,
                checked = v8PdfChecked,
                onDownload = { downloadConstitutionV8(context) },
                onShare = { shareConstitutionV8(context) }
            )
        }
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .clipToBounds(),
            contentAlignment = Alignment.Center
        ) {
            if (pdfView) {
                val bmp = bitmap
                if (bmp == null) CircularProgressIndicator(color = VoAccentBlue)
                else ZoomablePage(bitmap = bmp, page = page)
            } else {
                if (blocks.isEmpty()) CircularProgressIndicator(color = VoAccentBlue)
                else ConstitutionText(blocks)
            }
        }
        if (pdfView && pageCount > 0) {
            PageBar(
                page = page,
                pageCount = pageCount,
                onPrev = { if (page > 0) page -= 1 },
                onNext = { if (page < pageCount - 1) page += 1 }
            )
        }
    }
}

/** Chooses v8.0 (primary) or an earlier version. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun EditionBar(edition: ConstitutionEdition, onSelect: (ConstitutionEdition) -> Unit) {
    Column(modifier = Modifier.fillMaxWidth().background(VoSurface)) {
        FlowRow(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            ConstitutionEdition.values().forEach { e ->
                ModeChip(e.chip, selected = e == edition) { onSelect(e) }
            }
        }
        Text(
            edition.note,
            color = if (edition == ConstitutionEdition.V8) VoGold else VoTextMuted,
            fontFamily = JetBrainsMono,
            fontSize = 10.sp,
            modifier = Modifier.padding(start = 12.dp, end = 12.dp, bottom = 6.dp)
        )
    }
}

/** Switches between the text and the sealed PDF artifact. */
@Composable
private fun ReaderModeBar(edition: ConstitutionEdition, showSealedPdf: Boolean, onSelect: (Boolean) -> Unit) {
    if (edition != ConstitutionEdition.V8) return
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(VoSurface)
            .padding(horizontal = 12.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        ModeChip("TEXT", selected = !showSealedPdf) { onSelect(false) }
        ModeChip("SEALED PDF", selected = showSealedPdf) { onSelect(true) }
    }
}

/** Seal ID, PDF SHA-512, the runtime check result, and download / share for the v8.0 PDF. */
@Composable
private fun V8SealPanel(pdfHash: String?, checked: Boolean, onDownload: () -> Unit, onShare: () -> Unit) {
    val matches = pdfHash == CONSTITUTION_V8_PDF_SHA512
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(VoSurface)
            .padding(horizontal = 12.dp, vertical = 4.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp)
    ) {
        Text(
            "Seal ID: $CONSTITUTION_V8_SEAL_ID",
            color = VoTextPrimary, fontFamily = JetBrainsMono, fontSize = 10.sp
        )
        Text(
            "Sealed PDF SHA-512:",
            color = VoTextMuted, fontFamily = JetBrainsMono, fontSize = 10.sp
        )
        Text(
            CONSTITUTION_V8_PDF_SHA512,
            color = VoTextPrimary, fontFamily = JetBrainsMono, fontSize = 9.sp, lineHeight = 12.sp
        )
        Text(
            when {
                !checked -> "Checking bundled PDF…"
                matches -> "✓ Bundled PDF SHA-512 matches (checked on this device)"
                else -> "✗ Bundled PDF SHA-512 does not match" +
                    (pdfHash?.let { " (got $it)" } ?: " (PDF could not be read)")
            },
            color = when {
                !checked -> VoTextMuted
                matches -> VoGreenBright
                else -> VoRedText
            },
            fontFamily = JetBrainsMono, fontSize = 10.sp, lineHeight = 13.sp
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            ModeChip("▼ DOWNLOAD PDF", selected = false, onClick = onDownload)
            ModeChip("↗ SHARE PDF", selected = false, onClick = onShare)
        }
    }
}

/** Copies the bundled sealed v8.0 PDF byte-for-byte to [out]. */
private fun copyV8Pdf(context: Context, out: OutputStream) {
    context.assets.open(ConstitutionEdition.V8.pdfAsset).use { input -> input.copyTo(out) }
}

/** Saves the sealed v8.0 PDF to the device's Downloads folder. */
private fun downloadConstitutionV8(context: Context) {
    val message = runCatching {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, CONSTITUTION_V8_DOWNLOAD_NAME)
                put(MediaStore.Downloads.MIME_TYPE, "application/pdf")
                put(MediaStore.Downloads.IS_PENDING, 1)
            }
            val resolver = context.contentResolver
            val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                ?: error("Downloads unavailable")
            resolver.openOutputStream(uri)?.use { copyV8Pdf(context, it) } ?: error("Cannot write")
            values.clear()
            values.put(MediaStore.Downloads.IS_PENDING, 0)
            resolver.update(uri, values, null, null)
        } else {
            // minSdk is 29, so this branch is only a safety net.
            @Suppress("DEPRECATION")
            val dir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
            dir.mkdirs()
            File(dir, CONSTITUTION_V8_DOWNLOAD_NAME).outputStream().use { copyV8Pdf(context, it) }
        }
        "Saved to Downloads: $CONSTITUTION_V8_DOWNLOAD_NAME"
    }.getOrElse { "Could not save the Constitution PDF to Downloads." }
    Toast.makeText(context, message, Toast.LENGTH_LONG).show()
}

/** Opens the Android share sheet with the sealed v8.0 PDF attached. */
private fun shareConstitutionV8(context: Context) {
    runCatching {
        val dir = File(context.cacheDir, "constitution").apply { mkdirs() }
        val file = File(dir, CONSTITUTION_V8_DOWNLOAD_NAME)
        file.outputStream().use { copyV8Pdf(context, it) }
        val uri = FileProvider.getUriForFile(context, context.packageName + ".fileprovider", file)
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "application/pdf"
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_SUBJECT, "Verum Omnis Constitution v8.0 (sealed $CONSTITUTION_V8_SEAL_ID)")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(Intent.createChooser(send, "Share Constitution v8.0"))
    }.onFailure {
        Toast.makeText(context, "Android could not open the sharing menu.", Toast.LENGTH_LONG).show()
    }
}

@Composable
private fun ModeChip(label: String, selected: Boolean, onClick: () -> Unit) {
    Text(
        label,
        color = if (selected) VoBackground else VoTextMuted,
        fontFamily = JetBrainsMono,
        fontSize = 10.sp,
        fontWeight = FontWeight.Bold,
        letterSpacing = 1.sp,
        modifier = Modifier
            .clip(RoundedCornerShape(8.dp))
            .background(if (selected) VoGold else Color.Transparent)
            .clickable { onClick() }
            .padding(horizontal = 12.dp, vertical = 6.dp)
    )
}

/** Renders the parsed Constitution as scrollable, selectable text. */
@Composable
private fun ConstitutionText(blocks: List<ConstitutionBlock>) {
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 18.dp, vertical = 16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        items(blocks) { block ->
            when (block) {
                is ConstitutionBlock.Heading -> Text(
                    ConstitutionMarkdown.stripInline(block.text),
                    color = if (block.level <= 2) VoHeading else VoTextPrimary,
                    fontSize = when (block.level) {
                        1 -> 22.sp; 2 -> 18.sp; 3 -> 15.sp; else -> 13.sp
                    },
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(top = if (block.level <= 2) 14.dp else 8.dp)
                )
                is ConstitutionBlock.Paragraph -> Text(
                    ConstitutionMarkdown.stripInline(block.text),
                    color = VoTextPrimary, fontSize = 13.sp, lineHeight = 20.sp
                )
                is ConstitutionBlock.ListItem -> Row {
                    Text(
                        block.marker, color = VoAccentBlue, fontSize = 13.sp,
                        modifier = Modifier.width(26.dp)
                    )
                    Text(
                        ConstitutionMarkdown.stripInline(block.text),
                        color = VoTextPrimary, fontSize = 13.sp, lineHeight = 20.sp
                    )
                }
                is ConstitutionBlock.Quote -> Text(
                    ConstitutionMarkdown.stripInline(block.text),
                    color = VoTextMuted, fontSize = 12.sp, lineHeight = 19.sp,
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(VoSurface, RoundedCornerShape(8.dp))
                        .padding(12.dp)
                )
                is ConstitutionBlock.Code -> Text(
                    block.text,
                    color = VoTextMuted, fontFamily = JetBrainsMono, fontSize = 11.sp,
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(VoSurface, RoundedCornerShape(8.dp))
                        .padding(12.dp)
                )
                is ConstitutionBlock.Table -> ConstitutionTable(block)
                ConstitutionBlock.Rule -> Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(1.dp)
                        .background(VoAccentBlue.copy(alpha = 0.25f))
                )
            }
        }
    }
}

/**
 * Tables are rendered as stacked label/value pairs rather than columns: a
 * two-to-four column table with prose in every cell is unreadable at phone
 * width, and truncating a clause to make it fit is not an option here.
 */
@Composable
private fun ConstitutionTable(table: ConstitutionBlock.Table) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(VoSurface, RoundedCornerShape(10.dp))
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        table.rows.forEach { row ->
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                row.forEachIndexed { index, cell ->
                    if (cell.isBlank()) return@forEachIndexed
                    val label = table.header.getOrElse(index) { "" }
                    if (index == 0) {
                        Text(
                            ConstitutionMarkdown.stripInline(cell),
                            color = VoAccentBlue, fontSize = 12.sp, fontWeight = FontWeight.Bold
                        )
                    } else {
                        Text(
                            buildString {
                                if (label.isNotBlank()) append("$label: ")
                                append(ConstitutionMarkdown.stripInline(cell))
                            },
                            color = VoTextPrimary, fontSize = 12.sp, lineHeight = 18.sp
                        )
                    }
                }
            }
        }
    }
}

/**
 * Page bitmap: vertical scroll at 1x (so the bottom of an A4 page is always
 * reachable), pinch-to-zoom 1x-4x with bounded pan while zoomed, and
 * double-tap zoom towards the tap point. Zoom/pan state resets on page change.
 */
@Composable
private fun ZoomablePage(bitmap: Bitmap, page: Int) {
    var scale by remember(page) { mutableStateOf(1f) }
    var offset by remember(page) { mutableStateOf(Offset.Zero) }
    val scrollState = remember(page) { ScrollState(0) }
    val scope = rememberCoroutineScope()

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(scrollState, enabled = scale <= 1f)
    ) {
        Image(
            bitmap = bitmap.asImageBitmap(),
            contentDescription = "Constitution page ${page + 1}",
            contentScale = ContentScale.FillWidth,
            alignment = Alignment.TopCenter,
            modifier = Modifier
                .fillMaxWidth()
                .pointerInput(page) {
                    awaitEachGesture {
                        awaitFirstDown()
                        do {
                            val event = awaitPointerEvent()
                            val zoom = event.calculateZoom()
                            val pan = event.calculatePan()
                            // Consume only zoom gestures, or pans while zoomed in; at 1x
                            // un-consumed drags fall through to the vertical scroller.
                            if (zoom != 1f || scale > 1f) {
                                val newScale = (scale * zoom).coerceIn(1f, 4f)
                                scale = newScale
                                offset = if (newScale <= 1f) {
                                    Offset.Zero
                                } else {
                                    if (scrollState.value > 0) scope.launch { scrollState.scrollTo(0) }
                                    constrainPan(offset + pan, newScale, size)
                                }
                                event.changes.forEach { if (it.position != it.previousPosition) it.consume() }
                            }
                        } while (event.changes.any { it.pressed })
                    }
                }
                .pointerInput(page) {
                    detectTapGestures(
                        onDoubleTap = { tap ->
                            if (scale > 1f) {
                                scale = 1f
                                offset = Offset.Zero
                            } else {
                                scale = 2f
                                offset = constrainPan(
                                    Offset(size.width / 2f - tap.x, size.height / 2f - tap.y),
                                    2f,
                                    size
                                )
                            }
                        }
                    )
                }
                .graphicsLayer {
                    scaleX = scale
                    scaleY = scale
                    translationX = offset.x
                    translationY = offset.y
                }
        )
    }
}

/** Bounds pan so the zoomed page can never be dragged fully off-screen. */
private fun constrainPan(offset: Offset, scale: Float, size: IntSize): Offset {
    val maxX = size.width * (scale - 1f) / 2f
    val maxY = size.height * (scale - 1f) / 2f + size.height * 0.1f
    return Offset(offset.x.coerceIn(-maxX, maxX), offset.y.coerceIn(-maxY, maxY))
}

/** Bottom bar: "‹ PREVIOUS" | "PAGE N / 13" | "NEXT ›" — 48dp, horizontal. */
@Composable
private fun PageBar(page: Int, pageCount: Int, onPrev: () -> Unit, onNext: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(48.dp)
            .background(VoSurface),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        TextButton(onClick = onPrev, enabled = page > 0) {
            Text(
                "‹ PREVIOUS",
                fontFamily = JetBrainsMono,
                fontSize = 12.sp,
                letterSpacing = 1.sp,
                fontWeight = FontWeight.Bold,
                color = if (page > 0) VoAccentBlue else VoTextMuted
            )
        }
        Text(
            "PAGE ${page + 1} / $pageCount",
            fontFamily = JetBrainsMono,
            fontSize = 12.sp,
            letterSpacing = 1.sp,
            color = VoTextPrimary
        )
        TextButton(onClick = onNext, enabled = pageCount > 0 && page < pageCount - 1) {
            Text(
                "NEXT ›",
                fontFamily = JetBrainsMono,
                fontSize = 12.sp,
                letterSpacing = 1.sp,
                fontWeight = FontWeight.Bold,
                color = if (pageCount > 0 && page < pageCount - 1) VoAccentBlue else VoTextMuted
            )
        }
    }
}

/**
 * Renders one page of the bundled PDF [assetName] as a full-width bitmap
 * (width = screen width at 2x density for sharp pinch-zoom, height
 * proportional). Returns the bitmap and the total page count.
 */
private suspend fun renderConstitutionPage(context: Context, assetName: String, pageIndex: Int): Pair<Bitmap?, Int> =
    withContext(Dispatchers.IO) {
        runCatching {
            // One cache file per bundled PDF, so switching versions never shows stale pages.
            val file = File(context.cacheDir, "constitution_reader_$assetName")
            if (!file.exists()) {
                context.assets.open(assetName).use { input ->
                    FileOutputStream(file).use { output -> input.copyTo(output) }
                }
            }
            val pfd = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
            val renderer = PdfRenderer(pfd)
            try {
                val count = renderer.pageCount
                val index = pageIndex.coerceIn(0, count - 1)
                val pdfPage = renderer.openPage(index)
                try {
                    val targetWidth = (context.resources.displayMetrics.widthPixels * 2).coerceAtMost(2048)
                    val scaleFactor = targetWidth.toFloat() / pdfPage.width.toFloat()
                    val targetHeight = (pdfPage.height * scaleFactor).toInt().coerceAtLeast(1)
                    val bitmap = Bitmap.createBitmap(targetWidth, targetHeight, Bitmap.Config.ARGB_8888)
                    bitmap.eraseColor(android.graphics.Color.WHITE)
                    pdfPage.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_PRINT)
                    bitmap to count
                } finally {
                    pdfPage.close()
                }
            } finally {
                renderer.close()
                pfd.close()
            }
        }.getOrElse { null to 0 }
    }
