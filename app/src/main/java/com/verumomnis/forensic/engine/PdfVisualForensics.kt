package com.verumomnis.forensic.engine

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.cos.COSDictionary
import com.tom_roush.pdfbox.cos.COSArray
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.graphics.image.PDImageXObject
import com.verumomnis.forensic.model.PdfExtractionCoverage
import java.io.File
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlin.math.sqrt

/**
 * Pure-JVM PDF internal-structure inspection for Brain B2 (Constitution v8.0 §2.3).
 * Structural facts and file-internal anomalies only; screening indicators never assert
 * forgery, which is stated as established only when internal structure proves alteration.
 */
object PdfStructuralForensics {
    data class StructuralReport(
        val readable: Boolean,
        val pageCount: Int,
        val signals: List<String>,
        val summaryLines: List<String>,
        val imageHeavyPages: Set<Int>,
        val imageCountByPage: Map<Int, Int>,
        val creatorTool: String? = null,
        val producerTool: String? = null,
        val sealRanges: List<V527IntegrityAudit.SealRangeAudit> = emptyList(),
        val outerSealId: String? = null,
        val creationDateText: String? = null,
        val modificationDateText: String? = null
    )

    fun analyzeBytes(bytes: ByteArray, fileName: String): StructuralReport {
        if (bytes.isEmpty()) {
            return StructuralReport(false, 0, listOf("PDF_STRUCTURE_EMPTY: $fileName has zero bytes — integrity anomaly"), emptyList(), emptySet(), emptyMap())
        }
        val doc = runCatching { PDDocument.load(bytes) }.getOrElse { err ->
            return StructuralReport(
                false, 0,
                listOf("PDF_STRUCTURE_UNREADABLE: $fileName failed PDF structural parse (${err.javaClass.simpleName}: ${(err.message ?: "unparseable").take(80)}) — integrity signal; examine original file"),
                listOf("B2 STRUCTURAL COVERAGE: $fileName could not be parsed by PDFBox (${err.javaClass.simpleName}); page rendering/OCR attempted separately."),
                emptySet(), emptyMap()
            )
        }
        return doc.use { d ->
            val signals = mutableListOf<String>()
            val summary = mutableListOf<String>()
            val imageHeavy = mutableSetOf<Int>()
            val imageCount = mutableMapOf<Int, Int>()
            val n = d.numberOfPages
            if (n == 0) {
                signals += "PDF_ZERO_PAGES: $fileName is a PDF with zero pages — structural anomaly"
            }
            val info = d.documentInformation
            val creation = runCatching { info.creationDate }.getOrNull()
            val modified = runCatching { info.modificationDate }.getOrNull()
            if (creation != null && modified != null) {
                val deltaMs = modified.timeInMillis - creation.timeInMillis
                if (deltaMs < 0L) {
                    signals += "METADATA_DATE_INVERSION: $fileName modification date precedes creation date by ${abs(deltaMs) / 60_000L} minute(s) (document metadata) — integrity signal; examine original metadata"
                } else if (deltaMs > 30L * 24 * 3600 * 1000) {
                    signals += "METADATA_DATE_DELTA: $fileName modification date is ${deltaMs / (24 * 3600 * 1000)} days after creation date (document metadata) — informational metadata delta, not proof of alteration"
                }
            }
            val creator = info.creator?.trim()?.takeIf { it.isNotBlank() }
            val producer = info.producer?.trim()?.takeIf { it.isNotBlank() }
            val toolText = listOfNotNull(creator, producer).joinToString(" ").lowercase()
            if (listOf("photoshop", "gimp", "canva", "paint.net", "pixelmator").any { toolText.contains(it) }) {
                signals += "CREATOR_TOOL_EDITOR_MARKER: $fileName metadata creator/producer references an image/layout editing tool (document metadata) — integrity signal; examine original"
            }

            val eofCount = countBytePattern(bytes, "%%EOF".toByteArray(Charsets.US_ASCII))
            val isVerumSealed = bytes.containsAscii("VO-SEAL2|") || bytes.containsAscii("verum,seal,")
            if (eofCount > 1) {
                signals += "PDF_REVISION_MARKERS: $fileName contains $eofCount PDF end-of-file/revision markers${if (isVerumSealed) " (Verum sealing append included)" else ""} (document structure) — informational revision note; multiple revisions are normal after sealing or saving"
            }
            val lastEof = lastIndexOf(bytes, "%%EOF".toByteArray(Charsets.US_ASCII))
            if (lastEof >= 0 && !isVerumSealed) {
                val tail = String(bytes.copyOfRange(lastEof, bytes.size), Charsets.US_ASCII)
                    .substringAfter("%%EOF").trim()
                if (tail.length in 65..200_000) {
                    signals += "PDF_TRAILING_BYTES_AFTER_EOF: $fileName has non-whitespace data after its final %%EOF marker (document structure) — integrity signal; examine original"
                }
            }

            val catalogDict = d.documentCatalog.cosObject
            val namesDict = runCatching { catalogDict.getDictionaryObject(COSName.getPDFName("Names")) as? COSDictionary }.getOrNull()
            val embeddedNode = namesDict?.getDictionaryObject(COSName.getPDFName("EmbeddedFiles"))
            if (embeddedNode != null) {
                val embeddedCount = runCatching {
                    val arr = (embeddedNode as? COSDictionary)?.getDictionaryObject(COSName.getPDFName("Names")) as? COSArray
                    (arr?.size() ?: 0) / 2
                }.getOrDefault(0)
                signals += "PDF_EMBEDDED_FILES: $fileName embeds ${embeddedCount} attached file object(s) (document Names/EmbeddedFiles dictionary) — integrity signal; examine attached objects in original"
            }
            val hasJs = namesDict?.getDictionaryObject(COSName.getPDFName("JavaScript")) != null ||
                catalogDict.getDictionaryObject(COSName.getPDFName("OpenAction")) != null ||
                catalogDict.getDictionaryObject(COSName.getPDFName("AA")) != null
            if (hasJs) {
                signals += "PDF_SCRIPT_OR_OPEN_ACTION: $fileName declares JavaScript or automatic open-action behaviour in the PDF catalog — integrity signal; examine original in a viewer with scripts disabled"
            }

            val pageAreas = mutableListOf<Double>()
            val pageDims = mutableListOf<Triple<Int, Int, Int>>()
            val fontSets = mutableMapOf<Int, Set<String>>()
            val baseBoxes = mutableListOf<String>()
            val pageSignalList = mutableListOf<V527IntegrityAudit.PageSignals>()

            for (p in 1..n) {
                val page = d.getPage(p - 1)
                val mb = page.mediaBox
                val cb = runCatching { page.cropBox }.getOrNull() ?: mb
                val w = mb.width.toInt()
                val h = mb.height.toInt()
                val area = mb.width.toDouble() * mb.height.toDouble()
                pageAreas += area
                pageDims += Triple(p, w, h)
                baseBoxes += "${cb.lowerLeftX.toInt()},${cb.lowerLeftY.toInt()},${cb.width.toInt()},${cb.height.toInt()}"
                if (page.cosObject.getDictionaryObject(COSName.getPDFName("AA")) != null) {
                    signals += "PDF_PAGE_AUTO_ACTION: $fileName PDF page $p declares an automatic additional-action entry — integrity signal; examine original"
                }
                val fonts = runCatching {
                    page.resources?.let { res ->
                        res.fontNames.map { fn -> runCatching { res.getFont(fn)?.cosObject?.getNameAsString(COSName.getPDFName("BaseFont")) }.getOrNull().orEmpty().ifBlank { fn.name } }
                            .map { it.substringAfter('+') }.toSet()
                    }.orEmpty()
                }.getOrDefault(emptySet())
                fontSets[p] = fonts

                var imgs = 0
                var largeImgs = 0
                var hasLargeImage = false
                val imgNames = runCatching { page.resources?.xObjectNames?.toList().orEmpty() }.getOrDefault(emptyList())
                imgNames.forEach { name ->
                    val isImg = runCatching { page.resources?.isImageXObject(name) == true }.getOrDefault(false)
                    if (isImg) {
                        imgs++
                        val dims = runCatching {
                            val x = page.resources?.getXObject(name)
                            if (x is PDImageXObject) x.width to x.height else 0 to 0
                        }.getOrDefault(0 to 0)
                        if (dims.first * dims.second >= area * 0.6 && dims.first > 0) hasLargeImage = true
                        if (dims.first >= 200 && dims.second >= 200) largeImgs++
                    }
                }
                val pageText = runCatching { com.tom_roush.pdfbox.text.PDFTextStripper().apply { startPage = p; endPage = p }.getText(d) }.getOrDefault("")
                val hasInvisibleTextOp = runCatching {
                    val raw = page.getContents()?.use { it.readBytes() } ?: ByteArray(0)
                    val content = String(raw, Charsets.ISO_8859_1).replace(Regex("""\((?:\\.|[^\\)])*\)"""), " ")
                    Regex("""(?<![\d.])3\s+Tr\b""").containsMatchIn(content)
                }.getOrDefault(false)
                pageSignalList += V527IntegrityAudit.PageSignals(p, pageText, fonts.toList(), hasInvisibleTextOp, largeImgs, imgs)
                if (imgs > 0) {
                    imageCount[p] = imgs
                    val layerChars = pageText.trim().length
                    if (layerChars < 120) imageHeavy.add(p)
                    signals += "IMAGE_EMBEDDED_IN_PDF: $fileName PDF page $p contains $imgs embedded raster image XObject(s) and $layerChars text-layer character(s)${if (hasLargeImage) "; image(s) sized for large page area" else ""} — visual observation; image presence alone is normal, verify page visually"
                }
                if (hasLargeImage) imageHeavy.add(p)
            }

            if (n >= 2) {
                val p1w = pageDims[0].second
                val p1h = pageDims[0].third
                val outliers = pageDims.drop(1).filter { (_, w, h) ->
                    abs(w - p1w) > maxOf(24, (p1w * 0.05).toInt()) || abs(h - p1h) > maxOf(24, (p1h * 0.05).toInt())
                }
                outliers.take(12).forEach { (p, w, h) ->
                    signals += "PAGE_GEOMETRY_OUTLIER: $fileName PDF page $p page box ${w}x${h} pt differs from page 1 (${p1w}x${p1h} pt) — integrity signal; consistent with mixed sources or appended pages, examine original"
                }
                if (outliers.size > 12) summary += "B2 GEOMETRY SUMMARY: $fileName has ${outliers.size} pages with page-box dimensions differing from page 1 (${outliers.joinToString(", ") { it.first.toString() }})."

                val p1Fonts = fontSets[1].orEmpty()
                val newFontPages = pageDims.drop(1).filter { (p, _, _) ->
                    p1Fonts.isNotEmpty() && fontSets[p].orEmpty().any { it !in p1Fonts }
                }.map { it.first }
                if (newFontPages.isNotEmpty()) {
                    val sample = newFontPages.take(10).joinToString(", ")
                    signals += "PAGE_FONT_SET_CHANGE: $fileName PDF pages [$sample] (${newFontPages.size} page(s) total) use font resources absent from PDF page 1 — integrity signal; new chapters or appended pages also change fonts, examine original"
                }
            }

            summary += "B2 STRUCTURAL COVERAGE: $fileName — $n PDF pages structurally inspected by PDFBox; ${imageCount.size} page(s) hold embedded image XObjects; ${imageHeavy.size} image-heavy/thin-text page(s) selected for OCR cross-check."
            val creationText = creation?.let { java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss Z", java.util.Locale.US).format(it.time) }
            val modificationText = modified?.let { java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss Z", java.util.Locale.US).format(it.time) }
            val v527Audit = runCatching {
                V527IntegrityAudit.audit(pageSignalList, producer, creator, creationText, modificationText, eofCount, info.subject)
            }.getOrNull()
            if (v527Audit != null) {
                signals += v527Audit.indicators
                summary += v527Audit.summaryLines
            }
            StructuralReport(true, n, signals.distinct(), summary, imageHeavy, imageCount, creator, producer,
                v527Audit?.sealRanges.orEmpty(), v527Audit?.outerSealId, creationText, modificationText)
        }
    }

    private fun countBytePattern(haystack: ByteArray, needle: ByteArray): Int {
        if (needle.isEmpty() || haystack.size < needle.size) return 0
        var count = 0
        var i = 0
        while (i <= haystack.size - needle.size) {
            var match = true
            for (j in needle.indices) if (haystack[i + j] != needle[j]) { match = false; break }
            if (match) { count++; i += needle.size } else i++
        }
        return count
    }

    private fun lastIndexOf(haystack: ByteArray, needle: ByteArray): Int {
        for (i in haystack.size - needle.size downTo 0) {
            var match = true
            for (j in needle.indices) if (haystack[i + j] != needle[j]) { match = false; break }
            if (match) return i
        }
        return -1
    }

    private fun ByteArray.containsAscii(s: String): Boolean {
        val n = s.toByteArray(Charsets.US_ASCII)
        return lastIndexOf(this, n) >= 0
    }
}

/**
 * Pure-JVM pixel screening on ARGB int arrays. Indicators are screening candidates with
 * page anchors — they never assert forgery.
 */
object PixelScreening {
    private fun lum(px: Int): Int =
        (((px shr 16) and 255) * 299 + ((px shr 8) and 255) * 587 + (px and 255) * 114) / 1000

    /**
     * Coarse copy-move detection on textured 32x32 blocks (variance-gated so flat paper
     * never matches). Requires at least 4 matching blocks sharing one displacement vector.
     */
    fun copyMoveCandidate(pixels: IntArray, width: Int, height: Int): Boolean {
        if (width < 128 || height < 128 || pixels.size < width * height) return false
        val block = 32
        val stride = 16
        val buckets = HashMap<String, MutableList<Pair<Int, Int>>>()
        var y = 0
        while (y + block <= height) {
            var x = 0
            while (x + block <= width) {
                var sum = 0L
                var sumSq = 0L
                for (by in 0 until block step 2) {
                    val row = (y + by) * width + x
                    for (bx in 0 until block step 2) {
                        val l = lum(pixels[row + bx]).toLong()
                        sum += l
                        sumSq += l * l
                    }
                }
                val cnt = 256L
                val mean = sum / cnt
                val variance = (sumSq / cnt) - mean * mean
                if (variance >= 150) {
                    val key = buildString {
                        for (sy in 0 until 8) {
                            val py = y + sy * 4 + 2
                            for (sx in 0 until 8) {
                                val l = lum(pixels[py * width + x + sx * 4 + 2])
                                val q = (((l - mean) / 14L).coerceIn(-12L, 12L)).toInt() + 20
                                append(q.toChar())
                            }
                        }
                    }
                    buckets.getOrPut(key) { mutableListOf() }.add(x to y)
                }
                x += stride
            }
            y += stride
        }
        val displacementCounts = HashMap<Long, Int>()
        buckets.values.forEach { list ->
            if (list.size !in 2..16) return@forEach
            for (i in list.indices) {
                for (j in i + 1 until list.size) {
                    val dx = list[j].first - list[i].first
                    val dy = list[j].second - list[i].second
                    if (abs(dx) < 64 && abs(dy) < 64) continue
                    val dKey = (dx.toLong() shl 32) xor (dy.toLong() and 0xffffffffL)
                    val next = (displacementCounts[dKey] ?: 0) + 1
                    if (next >= 4) return true
                    displacementCounts[dKey] = next
                }
            }
        }
        return false
    }

    /** Returns number of high-discontinuity 8x8 block-boundary segments above threshold. */
    fun elevatedBlockBoundaries(pixels: IntArray, width: Int, height: Int): Int {
        if (width < 64 || height < 64 || pixels.size < width * height) return 0
        var boundaryGrad = 0L
        var boundaryCount = 0
        var interiorGrad = 0L
        var interiorCount = 0
        var y = 2
        while (y < height - 2) {
            var x = 2
            while (x < width - 2) {
                val g = abs(lum(pixels[y * width + x]).toInt() - lum(pixels[y * width + x - 1]).toInt())
                if (x % 8 == 0) { boundaryGrad += g; boundaryCount++ } else { interiorGrad += g; interiorCount++ }
                x += 2
            }
            y += 2
        }
        if (boundaryCount == 0 || interiorCount == 0) return 0
        val bMean = boundaryGrad.toDouble() / boundaryCount
        val iMean = interiorGrad.toDouble() / interiorCount
        if (bMean < 9.0) return 0
        return if (bMean > maxOf(iMean, 1.0) * 1.55) boundaryCount else 0
    }

    fun ocrTextLayerMismatch(layerText: String, ocrText: String): Boolean {
        val a = Regex("[a-z0-9]{3,}").findAll(layerText.lowercase()).map { it.value }.toSet()
        val b = Regex("[a-z0-9]{3,}").findAll(ocrText.lowercase()).map { it.value }.toSet()
        if (a.size < 8 || b.size < 8) return false
        val inter = a.intersect(b).size.toDouble()
        val union = a.union(b).size.coerceAtLeast(1).toDouble()
        return inter / union < 0.35
    }
}

/**
 * On-device B2 visual + structural + OCR cross-check pass. Renders pages off the main
 * thread, computes pure pixel screening, runs ML Kit OCR cross-checks on image-heavy and
 * thin-text pages, and reports exact coverage counts with explicit limits.
 */
class PdfVisualForensics(private val context: Context) {
    data class VisualInspectionResult(
        val signals: List<String>,
        val summaryLines: List<String>,
        val pagesTotal: Int,
        val pagesStructurallyInspected: Int,
        val pagesVisuallyScreened: Int,
        val pagesOcrCrossChecked: Int,
        val ocrTextByPage: Map<Int, String>,
        val creatorTool: String? = null,
        val notes: List<String> = emptyList(),
        val producerTool: String? = null,
        val creationDateText: String? = null,
        val modificationDateText: String? = null,
        val sealRanges: List<V527IntegrityAudit.SealRangeAudit> = emptyList(),
        val outerSealId: String? = null
    )

    fun inspectPdf(
        file: File,
        coverage: PdfExtractionCoverage?,
        sourceName: String = file.name,
        maxVisualPages: Int = 180,
        maxVisualOcrPages: Int = 120,
        enablePixelPass: Boolean = true,
        enableOcrPass: Boolean = true,
        onProgress: (stage: String, done: Int, total: Int) -> Unit = { _, _, _ -> }
    ): VisualInspectionResult {
        val fileName = sourceName.ifBlank { file.name }
        val structural = PdfStructuralForensics.analyzeBytes(file.readBytes(), fileName)
        val totalPages = when {
            structural.pageCount > 0 -> structural.pageCount
            coverage?.totalPages != null -> coverage.totalPages ?: 0
            else -> coverage?.pages?.size ?: 0
        }
        val signals = structural.signals.toMutableList()
        val summary = structural.summaryLines.toMutableList()
        val notes = mutableListOf<String>()
        val ocrTextByPage = mutableMapOf<Int, String>()
        var pagesVisually = 0
        var pagesOcrChecked = 0

        val layerCharsByPage = coverage?.pages?.associate { it.page to (it.extractedText?.length ?: it.textLayerChars) }.orEmpty()

        if ((enablePixelPass || enableOcrPass) && totalPages > 0) {
            runCatching {
                ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use { pfd ->
                    PdfRenderer(pfd).use { renderer ->
                        val pageCount = renderer.pageCount
                        val pixelCandidates = selectPages(totalPages, (structural.imageHeavyPages + structural.signals
                            .mapNotNull { Regex("""PDF page (\d+)""").find(it)?.groupValues?.get(1)?.toIntOrNull() }
                            .toSet()).toSet(), maxVisualPages)
                        val ocrCandidates = if (enableOcrPass) selectPages(totalPages,
                            structural.imageHeavyPages + layerCharsByPage.filterValues { it < 120 }.keys +
                                (1..totalPages).filter { page -> (layerCharsByPage[page] ?: 0) < 120 },
                            maxVisualOcrPages
                        ) else emptyList()

                        val needRender = (if (enablePixelPass) pixelCandidates else emptyList()) + ocrCandidates
                        val renderSet = needRender.toSet().sorted()
                        val inSandboxTest = context.javaClass.classLoader?.javaClass?.name?.contains("Sandbox", ignoreCase = true) == true
                        if (inSandboxTest && enableOcrPass) notes += "Sandbox unit-test runtime: live ML Kit OCR cross-check deferred to on-device Android runtime; PDFBox structure and pixel screening still executed."
                        val effectiveOcr = enableOcrPass && !inSandboxTest
                        val ocrClient = if (effectiveOcr) runCatching { TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS) }.getOrElse { notes += "ML Kit OCR client could not initialize (${it.javaClass.simpleName}); pixel screening continued without OCR cross-check."; null } else null
                        try {
                            renderSet.forEachIndexed { idx, pageNum ->
                                if (pageNum !in 1..pageCount) return@forEachIndexed
                                val doPixel = enablePixelPass && pageNum in pixelCandidates.toSet()
                                val doOcr = effectiveOcr && pageNum in ocrCandidates.toSet()
                                onProgress("Visual B2 check", idx, renderSet.size)
                                var bitmap: Bitmap? = null
                                try {
                                    val pdfPage = renderer.openPage(pageNum - 1)
                                    try {
                                        val dpiTargetW = if (doOcr) 1200 else 760
                                        val scale = (dpiTargetW.toFloat() / pdfPage.width.coerceAtLeast(1)).coerceIn(0.6f, 3.0f)
                                        var bw = (pdfPage.width * scale).toInt().coerceIn(200, 1800)
                                        var bh = (pdfPage.height * scale).toInt().coerceIn(200, 2400)
                                        if (bw.toLong() * bh.toLong() > 2_600_000L) {
                                            val k = kotlin.math.sqrt(2_600_000.0 / (bw.toDouble() * bh))
                                            bw = (bw * k).toInt().coerceAtLeast(100)
                                            bh = (bh * k).toInt().coerceAtLeast(100)
                                        }
                                        bitmap = Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888)
                                        bitmap.eraseColor(Color.WHITE)
                                        pdfPage.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                                        if (doPixel) {
                                            val pixels = IntArray(bw * bh)
                                            bitmap.getPixels(pixels, 0, bw, 0, 0, bw, bh)
                                            if (PixelScreening.copyMoveCandidate(pixels, bw, bh)) {
                                                signals += "COPY_MOVE_CANDIDATE: $fileName PDF page $pageNum visually shows repeated textured pixel patches at non-adjacent positions — visual screening candidate only (pasted text/image or legitimate repeated logo/form element); examine original visually"
                                            }
                                            if (PixelScreening.elevatedBlockBoundaries(pixels, bw, bh) > 0) {
                                                signals += "JPEG_BLOCK_DISCONTINUITY: $fileName PDF page $pageNum shows elevated 8x8 compression-block boundary discontinuity — visual screening indicator only (also occurs in normal re-saved scans); examine original visually"
                                            }
                                            pagesVisually++
                                        }
                                        if (doOcr && ocrClient != null) {
                                            val text = runCatching {
                                                Tasks.await(
                                                    ocrClient.process(InputImage.fromBitmap(bitmap, 0)),
                                                    45, TimeUnit.SECONDS
                                                ).text
                                            }.getOrNull().orEmpty()
                                            if (text.isNotBlank()) ocrTextByPage[pageNum] = text
                                            pagesOcrChecked++
                                            val layerText = coverage?.pages?.firstOrNull { it.page == pageNum }?.extractedText.orEmpty()
                                            if (layerText.trim().length >= 40 && text.trim().length >= 40 &&
                                                PixelScreening.ocrTextLayerMismatch(layerText, text)
                                            ) {
                                                signals += "OCR_TEXT_LAYER_MISMATCH: $fileName PDF page $pageNum rendered-page OCR disagrees with the embedded PDF text layer (low token agreement) — integrity signal suggesting hidden, stale or mismatched text layer; examine original visually"
                                            }
                                        }
                                    } finally {
                                        runCatching { pdfPage.close() }
                                    }
                                } catch (t: Throwable) {
                                    notes += "Page $pageNum visual/OCR pass skipped: ${t.javaClass.simpleName}"
                                } finally {
                                    bitmap?.let { runCatching { it.recycle() } }
                                }
                            }
                        } finally {
                            runCatching { ocrClient?.close() }
                        }
                    }
                }
            }.onFailure { err ->
                notes += "PDF page renderer could not open $fileName for pixel/OCR pass: ${err.javaClass.simpleName} (${(err.message ?: "unavailable").take(80)})"
            }
        }

        if (enableOcrPass) {
            summary += "B2 VISUAL + OCR CROSS-CHECK COVERAGE: $fileName — $pagesVisually of $totalPages page(s) pixel-screened (page cap $maxVisualPages, image-heavy/flagged pages first); $pagesOcrChecked page(s) OCR cross-checked on rendered bitmaps (cap $maxVisualOcrPages); ${structural.pageCount} page(s) PDFBox structural inspection."
        } else {
            summary += "B2 VISUAL PIXEL COVERAGE: $fileName — $pagesVisually of $totalPages page(s) pixel-screened (page cap $maxVisualPages, image-heavy/flagged pages first); ${structural.pageCount} page(s) PDFBox structural inspection."
        }
        notes.forEach { summary += "B2 VISUAL NOTE: $fileName — $it" }

        return VisualInspectionResult(
            signals = signals.distinct(),
            summaryLines = summary,
            pagesTotal = totalPages,
            pagesStructurallyInspected = structural.pageCount,
            pagesVisuallyScreened = pagesVisually,
            pagesOcrCrossChecked = pagesOcrChecked,
            ocrTextByPage = ocrTextByPage,
            creatorTool = structural.creatorTool,
            notes = notes,
            producerTool = structural.producerTool,
            creationDateText = structural.creationDateText,
            modificationDateText = structural.modificationDateText,
            sealRanges = structural.sealRanges,
            outerSealId = structural.outerSealId
        )
    }

    private fun selectPages(total: Int, preferred: Set<Int>, cap: Int): List<Int> {
        if (cap <= 0 || total <= 0) return emptyList()
        val sortedPreferred = preferred.filter { it in 1..total }.sorted()
        if (sortedPreferred.size >= cap) return sortedPreferred.take(cap)
        val chosen = sortedPreferred.toMutableList()
        val stride = maxOf(1, total / (cap - sortedPreferred.size + 1))
        var p = 1
        while (chosen.size < cap && p <= total) {
            if (p !in chosen) chosen += p
            p += stride
        }
        var extra = 1
        while (chosen.size < cap && extra <= total) {
            if (extra !in chosen) chosen += extra
            extra++
        }
        return chosen.take(cap).sorted()
    }
}
