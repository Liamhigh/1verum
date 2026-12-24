package com.verumomnis.forensic.ui

import android.graphics.Bitmap
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File

private val PdfNavy = Color(0xFF0D2240)
private val PdfNavyDeep = Color(0xFF081628)
private val PdfGold = Color(0xFFC9A227)
private val PdfGoldSoft = Color(0x33C9A227)
private val PdfPaper = Color(0xFFF7F4EC)
private val PdfInkMuted = Color(0xFF5C6B82)

private val renderMutex = Mutex()

private class RendererSession(file: File) : AutoCloseable {
    private val pfd: ParcelFileDescriptor? = if (file.exists()) {
        runCatching { ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY) }.getOrNull()
    } else null
    private val renderer: PdfRenderer? = pfd?.let {
        runCatching { PdfRenderer(it) }.getOrNull()
    }

    val pageCount: Int get() = renderer?.pageCount ?: 0

    fun renderPage(index: Int, maxWidth: Int = 1400): Bitmap? = runCatching {
        val r = renderer ?: return null
        if (index < 0 || index >= r.pageCount) return null
        val page = r.openPage(index)
        try {
            val scale = (maxWidth.toFloat() / page.width.toFloat()).coerceIn(1f, 3f)
            val w = (page.width * scale).toInt().coerceAtLeast(1)
            val h = (page.height * scale).toInt().coerceAtLeast(1)
            val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            val canvas = android.graphics.Canvas(bmp)
            canvas.drawColor(android.graphics.Color.WHITE)
            page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
            bmp
        } finally {
            page.close()
        }
    }.getOrNull()

    override fun close() {
        runCatching { renderer?.close() }
        runCatching { pfd?.close() }
    }
}

/**
 * Interactive PDF page review card used by Vault, Scan and Review surfaces.
 * Renders real PDF pages through PdfRenderer (never screenshots or placeholders).
 */
@Composable
fun PdfPageReviewCard(
    filePath: String?,
    fileName: String,
    modifier: Modifier = Modifier,
    initialPage: Int = 0,
    highlightPage: Int? = null,
    caption: String? = null,
    onPageSelected: ((Int) -> Unit)? = null
) {
    val context = LocalContext.current
    var session by remember(filePath) { mutableStateOf<RendererSession?>(null) }
    var pageCount by remember(filePath) { mutableIntStateOf(0) }
    var currentPage by remember(filePath, initialPage) { mutableIntStateOf(initialPage.coerceAtLeast(0)) }
    var bitmap by remember(filePath) { mutableStateOf<Bitmap?>(null) }
    var loading by remember(filePath) { mutableStateOf(true) }
    var errorText by remember(filePath) { mutableStateOf<String?>(null) }
    var scale by remember(filePath) { mutableFloatStateOf(1f) }
    var offset by remember(filePath) { mutableStateOf(Offset.Zero) }

    LaunchedEffect(filePath) {
        loading = true
        errorText = null
        session?.close()
        session = null
        bitmap?.recycle()
        bitmap = null
        if (filePath.isNullOrBlank()) {
            errorText = "No local PDF file available for this record."
            pageCount = 0
            loading = false
            return@LaunchedEffect
        }
        val f = File(filePath)
        if (!f.exists()) {
            errorText = "Sealed file not found on this device: ${f.name}"
            pageCount = 0
            loading = false
            return@LaunchedEffect
        }
        withContext(Dispatchers.IO) {
            val s = RendererSession(f)
            if (s.pageCount == 0) {
                s.close()
                withContext(kotlinx.coroutines.Main) {
                    errorText = "Unable to open PDF renderer for ${f.name}"
                    loading = false
                }
            } else {
                session = s
                pageCount = s.pageCount
                currentPage = currentPage.coerceIn(0, s.pageCount - 1)
                loading = false
            }
        }
    }

    LaunchedEffect(currentPage, session, scale) {
        val s = session ?: return@LaunchedEffect
        if (pageCount == 0) return@LaunchedEffect
        val target = currentPage.coerceIn(0, pageCount - 1)
        withContext(Dispatchers.IO) {
            renderMutex.withLock {
                val bmp = s.renderPage(target, (1300 * scale.coerceIn(1f, 2.5f)).toInt())
                withContext(kotlinx.coroutines.Main) {
                    val old = bitmap
                    bitmap = bmp
                    if (old != null && old !== bmp && !old.isRecycled) old.recycle()
                }
            }
        }
        onPageSelected?.invoke(target + 1)
    }

    DisposableEffect(Unit) {
        onDispose {
            session?.close()
        }
    }

    Card(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        colors = CardDefaults.cardColors(containerColor = PdfNavy),
        elevation = CardDefaults.cardElevation(defaultElevation = 3.dp)
    ) {
        Column(modifier = Modifier.fillMaxWidth().padding(12.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = fileName.ifBlank { "Evidence document" },
                        color = Color.White,
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 14.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = if (pageCount > 0) "Page ${currentPage + 1} of $pageCount" else "PDF page viewer",
                        color = PdfGold,
                        fontSize = 11.sp
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    OutlinedButton(
                        onClick = {
                            scale = (scale - 0.25f).coerceIn(0.75f, 3f)
                            if (scale <= 1.05f) offset = Offset.Zero
                        },
                        modifier = Modifier.height(30.dp),
                        contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 8.dp)
                    ) { Text("−", fontSize = 13.sp) }
                    OutlinedButton(
                        onClick = {
                            scale = 1f
                            offset = Offset.Zero
                        },
                        modifier = Modifier.height(30.dp),
                        contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 8.dp)
                    ) { Text("Fit", fontSize = 11.sp) }
                    OutlinedButton(
                        onClick = { scale = (scale + 0.25f).coerceIn(0.75f, 3f) },
                        modifier = Modifier.height(30.dp),
                        contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 8.dp)
                    ) { Text("+", fontSize = 13.sp) }
                }
            }

            Spacer(modifier = Modifier.height(10.dp))

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(340.dp)
                    .background(PdfNavyDeep, RoundedCornerShape(8.dp))
                    .border(1.dp, PdfGold.copy(alpha = 0.35f), RoundedCornerShape(8.dp)),
                contentAlignment = Alignment.Center
            ) {
                when {
                    loading -> CircularProgressIndicator(color = PdfGold)
                    errorText != null -> Column(
                        modifier = Modifier.padding(20.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Text(errorText ?: "", color = Color(0xFFE5EAF2), fontSize = 13.sp)
                        Spacer(modifier = Modifier.height(6.dp))
                        Text(
                            "Original file is never modified. Re-import the source PDF to preview.",
                            color = PdfInkMuted,
                            fontSize = 11.sp
                        )
                    }
                    bitmap != null -> {
                        val bmp = bitmap!!
                        Image(
                            bitmap = bmp.asImageBitmap(),
                            contentDescription = "PDF page ${currentPage + 1} of $fileName",
                            contentScale = ContentScale.Fit,
                            modifier = Modifier
                                .fillMaxSize()
                                .pointerInput(Unit) {
                                    detectTransformGestures { _, pan, zoom, _ ->
                                        scale = (scale * zoom).coerceIn(0.75f, 3.5f)
                                        if (scale > 1.05f) {
                                            val maxX = size.width * (scale - 1f) / 2f
                                            val maxY = size.height * (scale - 1f) / 2f
                                            offset = Offset(
                                                (offset.x + pan.x * scale).coerceIn(-maxX, maxX),
                                                (offset.y + pan.y * scale).coerceIn(-maxY, maxY)
                                            )
                                        } else {
                                            offset = Offset.Zero
                                        }
                                    }
                                }
                                .graphicsLayer(
                                    scaleX = scale,
                                    scaleY = scale,
                                    translationX = offset.x,
                                    translationY = offset.y
                                )
                        )
                        if (highlightPage != null && highlightPage == currentPage + 1) {
                            Surface(
                                color = PdfGoldSoft,
                                shape = RoundedCornerShape(6.dp),
                                modifier = Modifier.align(Alignment.TopEnd).padding(8.dp)
                            ) {
                                Text(
                                    "Cited page",
                                    color = PdfGold,
                                    fontSize = 11.sp,
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                                )
                            }
                        }
                    }
                    else -> Text("Preparing page…", color = PdfInkMuted, fontSize = 12.sp)
                }
            }

            Spacer(modifier = Modifier.height(8.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Button(
                    onClick = {
                        if (pageCount > 0) {
                            currentPage = (currentPage - 1).coerceAtLeast(0)
                        }
                    },
                    enabled = pageCount > 0 && currentPage > 0,
                    colors = ButtonDefaults.buttonColors(containerColor = PdfGold, contentColor = PdfNavyDeep),
                    modifier = Modifier.height(32.dp),
                    contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 12.dp)
                ) { Text("Previous", fontSize = 11.sp, fontWeight = FontWeight.SemiBold) }

                Text(
                    text = if (pageCount > 0) "${currentPage + 1} / $pageCount" else "—",
                    color = Color.White,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium
                )

                Button(
                    onClick = {
                        if (pageCount > 0) {
                            currentPage = (currentPage + 1).coerceAtMost(pageCount - 1)
                        }
                    },
                    enabled = pageCount > 0 && currentPage < pageCount - 1,
                    colors = ButtonDefaults.buttonColors(containerColor = PdfGold, contentColor = PdfNavyDeep),
                    modifier = Modifier.height(32.dp),
                    contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 12.dp)
                ) { Text("Next", fontSize = 11.sp, fontWeight = FontWeight.SemiBold) }
            }

            if (pageCount > 1) {
                Spacer(modifier = Modifier.height(8.dp))
                val windowStart = (currentPage - 4).coerceAtLeast(0)
                val windowEnd = (windowStart + 11).coerceAtMost(pageCount)
                LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    items((windowStart until windowEnd).toList()) { idx ->
                        val selected = idx == currentPage
                        Box(
                            modifier = Modifier
                                .size(width = 34.dp, height = 30.dp)
                                .background(if (selected) PdfGold else Color(0xFF1B3558), RoundedCornerShape(6.dp))
                                .clickable { currentPage = idx }
                                .then(
                                    Modifier.border(
                                        1.dp,
                                        if (highlightPage == idx + 1) PdfGold else Color.Transparent,
                                        RoundedCornerShape(6.dp)
                                    )
                                ),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                "${idx + 1}",
                                color = if (selected) PdfNavyDeep else Color(0xFFDCE4F0),
                                fontSize = 11.sp,
                                fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal
                            )
                        }
                    }
                }
            }

            if (!caption.isNullOrBlank()) {
                Spacer(modifier = Modifier.height(8.dp))
                Text(caption, color = Color(0xFFB8C4D8), fontSize = 11.sp)
            }
        }
    }
}

@Composable
fun CompactPdfPreviewChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    FilterChip(
        selected = selected,
        onClick = onClick,
        label = { Text(label, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        modifier = modifier.height(28.dp),
        shape = RoundedCornerShape(16.dp),
        colors = FilterChipDefaults.filterChipColors(
            containerColor = Color(0xFFF0F3F8),
            labelColor = PdfNavy,
            selectedContainerColor = PdfNavy,
            selectedLabelColor = Color(0xFFF5D76E)
        ),
        border = FilterChipDefaults.filterChipBorder(
            enabled = true,
            selected = selected,
            borderColor = if (selected) PdfGold else Color(0xFFD4DCE8),
            selectedBorderColor = PdfGold,
            borderWidth = 1.dp,
            selectedBorderWidth = 1.dp
        )
    )
}
