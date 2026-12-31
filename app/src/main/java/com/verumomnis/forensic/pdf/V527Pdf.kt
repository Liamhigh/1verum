package com.verumomnis.forensic.pdf

import android.content.Context
import android.graphics.Bitmap
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.cos.COSString
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.font.PDFont
import com.tom_roush.pdfbox.pdmodel.font.PDType0Font
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import com.tom_roush.pdfbox.pdmodel.graphics.image.LosslessFactory
import com.tom_roush.pdfbox.text.PDFTextStripper
import com.verumomnis.forensic.R
import com.verumomnis.forensic.crypto.Sha512
import com.verumomnis.forensic.engine.V527Block
import com.verumomnis.forensic.engine.V527ReportComposer
import com.verumomnis.forensic.engine.V527ReportVerifier
import com.verumomnis.forensic.seal.SealChain
import com.verumomnis.forensic.seal.SealV2IntegrityChecker
import java.io.ByteArrayOutputStream
import kotlin.math.min

data class V527PdfResult(
    val pdfBytes: ByteArray,
    val sealId: String,
    val voSeal2Hash: String,
    val sha512: String,
    val origTextSha512: String,
    val pageCount: Int,
    val layoutVerified: Boolean,
    val layoutViolations: List<String>,
    val acceptanceFailures: List<String>,
    val dateLine: String,
    val verifyUrl: String = "https://verumglobal.foundation/verify.html"
) {
    val selfIntegrityMatch: Boolean
        get() = pdfBytes.isNotEmpty() && voSeal2Hash.length == 128 &&
            SealV2IntegrityChecker.check(pdfBytes, voSeal2Hash).match
}

object V527PdfVerifier {
    private val footer3 = Regex("""^VERUM OMNIS SEALED ORIGINAL \| Seal: (\S+) \| page (\d+)/(\d+)$""")

    fun verifyPdf(pdfBytes: ByteArray, expectedSealId: String? = null): ProtocolLayoutVerifier.Result {
        return runCatching {
            PDDocument.load(pdfBytes).use { doc ->
                val n = doc.numberOfPages
                if (n == 0) return@runCatching ProtocolLayoutVerifier.Result(false, listOf("PDF has zero pages"))
                val violations = mutableListOf<String>()
                var lastPageLastLine = ""
                for (p in 1..n) {
                    val stripper = PDFTextStripper().apply { sortByPosition = false; startPage = p; endPage = p }
                    val text = stripper.getText(doc)
                    val lines = text.lines().map { it.trim() }.filter { it.isNotEmpty() }
                    val i1 = lines.indexOf(ProtocolLayoutVerifier.FOOTER_LINE_1)
                    val i2 = lines.indexOfFirst { it in ProtocolLayoutVerifier.FOOTER_LINES_2 }
                    val f3Idx = lines.withIndex().filter { footer3.matches(it.value) }.map { it.index }
                    if (i1 < 0 || i2 < 0 || f3Idx.size != 1) {
                        violations += "page $p: footer band missing or duplicated"
                    } else {
                        val m = footer3.find(lines[f3Idx.single()])!!
                        if (m.groupValues[1] != expectedSealId && expectedSealId != null) violations += "page $p: footer seal mismatch"
                        if (m.groupValues[2].toIntOrNull() != p || m.groupValues[3].toIntOrNull() != n) violations += "page $p: footer numbering mismatch"
                        if (!(i1 < i2 && i2 < f3Idx.single())) violations += "page $p: footer order incorrect"
                    }
                    if (p == n) lastPageLastLine = lines.lastOrNull().orEmpty()
                }
                if (lastPageLastLine != V527ReportComposer.finalLine) {
                    violations += "last extracted line on final page is not closing court line: $lastPageLastLine"
                }
                ProtocolLayoutVerifier.Result(violations.isEmpty(), violations)
            }
        }.getOrElse { ProtocolLayoutVerifier.Result(false, listOf("verify threw ${it.javaClass.simpleName}: ${it.message}")) }
    }
}

object V527PdfSealer {
    private val NAVY = floatArrayOf(0.035f, 0.09f, 0.17f)
    private val NAVY_MID = floatArrayOf(0.06f, 0.15f, 0.27f)
    private val GOLD = floatArrayOf(0.85f, 0.67f, 0.24f)
    private val GOLD_PALE = floatArrayOf(0.97f, 0.95f, 0.89f)
    private val ROW_ALT = floatArrayOf(0.95f, 0.965f, 0.985f)
    private val INK = floatArrayOf(0.09f, 0.12f, 0.17f)
    private val MUTED = floatArrayOf(0.35f, 0.4f, 0.48f)
    private val WHITE = floatArrayOf(1f, 1f, 1f)
    private val GRID = floatArrayOf(0.82f, 0.85f, 0.9f)

    private const val PAGE_W = 595.28f
    private const val PAGE_H = 841.89f
    private const val LEFT = 34f
    private val CONTENT_W = PAGE_W - 2 * LEFT
    private const val TOP_Y = PAGE_H - 66f
    private const val MIN_BODY_Y = 98f

    private class Fonts(
        val body: PDFont,
        val bold: PDFont,
        val serif: PDFont,
        val mono: PDFont
    )

    private sealed class DrawOp {
        data class Rect(val x: Float, val y: Float, val w: Float, val h: Float, val color: FloatArray) : DrawOp()
        data class Text(val text: String, val font: PDFont, val size: Float, val color: FloatArray, val x: Float, val y: Float) : DrawOp()
        data class Image(val bitmap: Bitmap, val x: Float, val y: Float, val w: Float, val h: Float) : DrawOp()
    }

    private fun loadFonts(context: Context, doc: PDDocument): Fonts {
        fun ttf(resId: Int): PDFont? = runCatching {
            context.resources.openRawResource(resId).use { input -> PDType0Font.load(doc, input, true) }
        }.getOrNull()
        return Fonts(
            body = ttf(R.font.source_sans3) ?: PDType1Font.HELVETICA,
            bold = ttf(R.font.source_sans3) ?: PDType1Font.HELVETICA_BOLD,
            serif = ttf(R.font.cormorant_garamond) ?: PDType1Font.TIMES_ROMAN,
            mono = ttf(R.font.jetbrains_mono) ?: PDType1Font.COURIER
        )
    }

    private fun safeText(font: PDFont, s: String): String {
        if (font is PDType0Font) {
            val sb = StringBuilder()
            for (ch in s) {
                val c = ch.code
                when {
                    c in 32..126 || c in 160..255 -> sb.append(ch)
                    c in 0x2000..0x206F || ch == '•' -> sb.append(ch)
                    ch == '→' -> sb.append("->")
                    ch == '≥' -> sb.append(">=")
                    ch == '≤' -> sb.append("<=")
                    else -> sb.append(' ')
                }
            }
            return sb.toString()
        }
        return ProtocolV34PdfSealer.winAnsiSafe(s)
    }

    private fun widthOf(font: PDFont, s: String, size: Float): Float =
        runCatching { font.getStringWidth(safeText(font, s)) / 1000f * size }.getOrDefault(s.length * size * 0.5f)

    private fun wrap(text: String, font: PDFont, size: Float, maxWidth: Float): List<String> {
        val clean = text.replace(Regex("\\s+"), " ").trim()
        if (clean.isEmpty()) return listOf("")
        val out = mutableListOf<String>()
        var current = StringBuilder()
        for (rawWord in clean.split(' ')) {
            var word = rawWord
            // Break very long tokens (hashes, URLs) into fitting chunks.
            if (widthOf(font, word, size) > maxWidth) {
                if (current.isNotEmpty()) { out += current.toString(); current = StringBuilder() }
                val sb = StringBuilder()
                for (ch in word) {
                    val cand = sb.toString() + ch
                    if (sb.isNotEmpty() && widthOf(font, cand, size) > maxWidth) { out += sb.toString(); sb.clear() }
                    sb.append(ch)
                }
                if (sb.isNotEmpty()) word = sb.toString() else continue
            }
            val candidate = if (current.isEmpty()) word else "$current $word"
            if (widthOf(font, candidate, size) <= maxWidth || current.isEmpty()) {
                current = StringBuilder(candidate)
            } else {
                out += current.toString()
                current = StringBuilder(word)
            }
        }
        if (current.isNotEmpty()) out += current.toString()
        return out.ifEmpty { listOf("") }
    }

    fun buildAndSeal(context: Context, composed: V527ReportComposer.Composed, sealId: String, dateLine: String, qrPayload: String, sourcePages: Map<Int, String> = emptyMap()): V527PdfResult {
        require(sealId.startsWith("VO-")) { "Protocol seal ID must start with VO-" }
        val tResult = V527ReportVerifier.verifyText(composed.plainText, sourcePages, composed.sourceHasReceipt)
        val origTextSha512 = Sha512.hash(composed.plainText)
        if (!tResult.passed) {
            return V527PdfResult(ByteArray(0), sealId, "", "", origTextSha512, 0, false, emptyList(), tResult.failedTests, dateLine)
        }

        val unpatched = renderDocument(context, composed, sealId, qrPayload)
        val preVerify = V527PdfVerifier.verifyPdf(unpatched, sealId)
        if (!preVerify.passed) {
            return V527PdfResult(ByteArray(0), sealId, "", "", origTextSha512, 0, false, preVerify.violations, emptyList(), dateLine)
        }
        val (sealedHash, sealedBytes) = SealV2IntegrityChecker.embedSealedHash(unpatched)
        val postVerify = V527PdfVerifier.verifyPdf(sealedBytes, sealId)
        val integrityOk = SealV2IntegrityChecker.check(sealedBytes, sealedHash).match
        val ok = postVerify.passed && integrityOk
        val violations = postVerify.violations.toMutableList()
        if (!integrityOk) violations += "VO-SEAL2 self-integrity mismatch on v5.2.7 PDF"
        val pages = runCatching { PDDocument.load(sealedBytes).use { it.numberOfPages } }.getOrDefault(0)
        return V527PdfResult(
            pdfBytes = if (ok) sealedBytes else ByteArray(0),
            sealId = sealId,
            voSeal2Hash = if (ok) sealedHash else "",
            sha512 = if (ok) Sha512.hash(sealedBytes) else "",
            origTextSha512 = origTextSha512,
            pageCount = pages,
            layoutVerified = ok,
            layoutViolations = violations,
            acceptanceFailures = emptyList(),
            dateLine = dateLine
        )
    }

    private fun renderDocument(context: Context, composed: V527ReportComposer.Composed, sealId: String, qrPayload: String): ByteArray {
        PDDocument().use { doc ->
            val fonts = loadFonts(context, doc)
            val pagesOps = mutableListOf<MutableList<DrawOp>>()
            var currentOps = mutableListOf<DrawOp>()
            pagesOps.add(currentOps)
            var y = TOP_Y

            fun newPage() {
                currentOps = mutableListOf()
                pagesOps.add(currentOps)
                y = TOP_Y
            }

            fun ensureSpace(height: Float) {
                if (y - height < MIN_BODY_Y) newPage()
            }

            fun drawWrapped(text: String, font: PDFont, size: Float, color: FloatArray, maxWidth: Float, indent: Float = 0f, lineHeight: Float = size + 3.6f) {
                val lines = wrap(text, font, size, maxWidth)
                for (line in lines) {
                    ensureSpace(lineHeight)
                    currentOps.add(DrawOp.Text(line, font, size, color, LEFT + indent, y))
                    y -= lineHeight
                }
            }

            // Body blocks (cover is index 0 prepended at the end)
            composed.blocks.forEach { block ->
                when (block) {
                    is V527Block.MemoHeader -> {
                        ensureSpace(120f)
                        drawWrapped(block.title, fonts.serif, 20f, NAVY, CONTENT_W, lineHeight = 23f)
                        drawWrapped(block.subtitle, fonts.body, 9.5f, MUTED, CONTENT_W, lineHeight = 13f)
                        y -= 4f
                        // TO / FROM two-column memo card
                        val colW = (CONTENT_W - 10f) / 2f
                        val toText = block.toLines.joinToString("\n")
                        val fromText = block.fromLines.joinToString("\n")
                        val toLines = toText.lines().flatMap { wrap(it, fonts.body, 8.8f, colW - 20f) }
                        val fromLines = fromText.lines().flatMap { wrap(it, fonts.body, 8.8f, colW - 20f) }
                        val cardH = (maxOf(toLines.size, fromLines.size) * 12f + 34f).coerceAtLeast(64f)
                        ensureSpace(cardH + 8f)
                        currentOps.add(DrawOp.Rect(LEFT, y - cardH + 8f, CONTENT_W, cardH, GOLD_PALE))
                        currentOps.add(DrawOp.Text("TO", fonts.mono, 8f, GOLD_MUTED(), LEFT + 10f, y))
                        var ty = y - 15f
                        toLines.forEach { l -> currentOps.add(DrawOp.Text(l, fonts.body, 8.8f, INK, LEFT + 10f, ty)); ty -= 12f }
                        currentOps.add(DrawOp.Text("FROM", fonts.mono, 8f, GOLD_MUTED(), LEFT + colW + 16f, y))
                        var fy = y - 15f
                        fromLines.forEach { l -> currentOps.add(DrawOp.Text(l, fonts.body, 8.8f, INK, LEFT + colW + 16f, fy)); fy -= 12f }
                        y -= cardH + 4f
                    }
                    is V527Block.Callout -> {
                        val labelLines = wrap(block.label, fonts.mono, 8.2f, CONTENT_W - 30f)
                        val bodyLines = wrap(V527ReportComposer.sanitizeProse(block.body), fonts.body, 8.9f, CONTENT_W - 30f)
                        val boxH = labelLines.size * 11f + bodyLines.size * 12.4f + 18f
                        ensureSpace(boxH + 10f)
                        currentOps.add(DrawOp.Rect(LEFT, y - boxH + 4f, CONTENT_W, boxH, GOLD_PALE))
                        currentOps.add(DrawOp.Rect(LEFT, y - boxH + 4f, 4f, boxH, GOLD))
                        var by = y - 10f
                        labelLines.forEach { l -> currentOps.add(DrawOp.Text(l, fonts.mono, 8.2f, GOLD_MUTED(), LEFT + 12f, by)); by -= 11f }
                        bodyLines.forEach { l -> currentOps.add(DrawOp.Text(l, fonts.body, 8.9f, INK, LEFT + 12f, by)); by -= 12.4f }
                        y -= boxH + 8f
                    }
                    is V527Block.Heading -> {
                        ensureSpace(46f)
                        y -= 6f
                        currentOps.add(DrawOp.Text(block.number, fonts.mono, 11f, GOLD_MUTED(), LEFT, y))
                        val numW = widthOf(fonts.mono, block.number, 11f) + 10f
                        val titleLines = wrap(block.title, fonts.serif, 14f, CONTENT_W - numW)
                        var hy = y
                        titleLines.forEach { l ->
                            currentOps.add(DrawOp.Text(l, fonts.serif, 14f, NAVY, LEFT + numW, hy))
                            hy -= 16f
                        }
                        currentOps.add(DrawOp.Rect(LEFT, hy - 1f, CONTENT_W, 1.2f, GOLD))
                        y = hy - 12f
                    }
                    is V527Block.Paragraph -> {
                        drawWrapped(V527ReportComposer.paragraphText(block), fonts.body, 9.2f, INK, CONTENT_W, lineHeight = 12.8f)
                        y -= 5f
                    }
                    is V527Block.Bullets -> {
                        block.lines().forEach { item ->
                            val lines = wrap(item, fonts.body, 9f, CONTENT_W - 14f)
                            lines.forEachIndexed { idx, l ->
                                ensureSpace(12.6f)
                                if (idx == 0) currentOps.add(DrawOp.Text("•", fonts.bold, 9f, GOLD_MUTED(), LEFT + 2f, y))
                                currentOps.add(DrawOp.Text(l, fonts.body, 9f, INK, LEFT + 14f, y))
                                y -= 12.6f
                            }
                        }
                        y -= 5f
                    }
                    is V527Block.Table -> {
                        val cols = block.headers.size.coerceAtLeast(1)
                        val weights = if (block.weights.size == cols) block.weights else List(cols) { 1f }
                        val totalW = weights.sum().takeIf { it > 0 } ?: cols.toFloat()
                        val colWs = weights.map { w -> CONTENT_W * w / totalW }
                        val pad = 5f

                        fun drawHeaderRow() {
                            val cellLines = block.headers.mapIndexed { i, h -> wrap(h, fonts.bold, 8.2f, colWs[i] - 2 * pad) }
                            val rh = (cellLines.maxOf { it.size } * 10.6f + 9f).coerceAtLeast(20f)
                            var x = LEFT
                            cellLines.forEachIndexed { i, lines ->
                                currentOps.add(DrawOp.Rect(x, y - rh + 5f, colWs[i], rh, NAVY_MID))
                                var ty = y - 7f
                                lines.forEach { l -> currentOps.add(DrawOp.Text(l, fonts.bold, 8.2f, WHITE, x + pad, ty)); ty -= 10.6f }
                                x += colWs[i]
                            }
                            y -= rh
                        }

                        val rowCells = block.rows.map { row ->
                            List(cols) { i -> wrap(V527ReportComposer.sanitizeProse(row.getOrElse(i) { "" }), fonts.body, 8.1f, colWs[i] - 2 * pad) }
                        }
                        fun rowHeight(cells: List<List<String>>) = (cells.maxOf { it.size } * 10.8f + 8f).coerceAtLeast(19f)

                        // The headings never stand at the foot of a page without the first row.
                        ensureSpace(32f + (rowCells.firstOrNull()?.let(::rowHeight) ?: 20f))
                        drawHeaderRow()
                        rowCells.forEachIndexed { rIdx, cellLines ->
                            val rh = rowHeight(cellLines)
                            if (y - rh < MIN_BODY_Y) {
                                newPage()
                                drawHeaderRow()
                            }
                            if (rIdx % 2 == 1) currentOps.add(DrawOp.Rect(LEFT, y - rh + 5f, CONTENT_W, rh, ROW_ALT))
                            var x = LEFT
                            cellLines.forEachIndexed { i, lines ->
                                var ty = y - 8f
                                lines.forEach { l -> currentOps.add(DrawOp.Text(l, fonts.body, 8.1f, INK, x + pad, ty)); ty -= 10.8f }
                                currentOps.add(DrawOp.Rect(x, y - rh + 4.4f, colWs[i], 0.6f, GRID))
                                x += colWs[i]
                            }
                            y -= rh
                        }
                        y -= 8f
                    }
                    V527Block.Divider -> {
                        // Clear of the capitals of the line below it.
                        if (y - 30f < MIN_BODY_Y) newPage()
                        currentOps.add(DrawOp.Rect(LEFT, y + 4f, CONTENT_W, 0.5f, GRID))
                        y -= 10f
                    }
                }
            }

            // Build complete document: cover + body pages, footer drawn FIRST on each page.
            val bodyCount = pagesOps.size
            val totalPages = bodyCount + 1
            val coverOps = buildCoverOps(context, doc, fonts, composed, sealId, qrPayload)

            for (pIdx in 0 until totalPages) {
                val page = PDPage(PDRectangle.A4)
                doc.addPage(page)
                PDPageContentStream(doc, page).use { cs ->
                    if (pIdx == 0) {
                        cs.setNonStrokingColor(NAVY[0], NAVY[1], NAVY[2])
                        cs.addRect(0f, 0f, PAGE_W, PAGE_H)
                        cs.fill()
                    }
                    drawFooter(cs, fonts, sealId, pIdx + 1, totalPages, ProtocolLayoutVerifier.footerLine2(composed.sourceHasReceipt))
                    if (pIdx > 0) drawRunningHeader(cs, fonts)
                    val ops = if (pIdx == 0) coverOps else pagesOps[pIdx - 1]
                    ops.forEach { op -> drawOp(cs, doc, op) }
                }
            }

            val info = doc.documentInformation
            info.title = "Verum Omnis Forensic Report (v5.2.7) — $sealId"
            info.author = "Verum Omnis"
            info.creator = "Verum Omnis Android — AI Rules v5.2.7 (v3-4 aligned)"
            info.producer = SealChain.PRODUCER
            val subject = SealChain.buildSubject(
                sha512 = SealV2IntegrityChecker.HASH_PLACEHOLDER,
                sealId = sealId,
                previousChain = emptyList(),
                scheme = "v2",
                origHash = Sha512.hash(composed.plainText)
            )
            val cosSubject = COSString(byteArrayOf(0xFE.toByte(), 0xFF.toByte()) + subject.toByteArray(Charsets.UTF_16BE))
            cosSubject.setForceHexForm(true)
            info.cosObject.setItem(COSName.getPDFName("Subject"), cosSubject)
            info.keywords = SealChain.buildKeywords(Sha512.hash(composed.plainText), "forensic-report-v5.2.7")

            val out = ByteArrayOutputStream()
            doc.save(out)
            return out.toByteArray()
        }
    }

    private fun GOLD_MUTED() = floatArrayOf(0.50f, 0.36f, 0.08f)

    private fun buildCoverOps(context: Context, doc: PDDocument, fonts: Fonts, composed: V527ReportComposer.Composed, sealId: String, qrPayload: String): List<DrawOp> {
        val ops = mutableListOf<DrawOp>()
        val header = composed.blocks.firstOrNull() as? V527Block.MemoHeader
        ops += DrawOp.Text("VERUM OMNIS", fonts.serif, 28f, WHITE, LEFT + 6f, PAGE_H - 74f)
        ops += DrawOp.Text("AI FORENSICS FOR TRUTH", fonts.mono, 8.5f, GOLD, LEFT + 6f, PAGE_H - 92f)
        ops += DrawOp.Rect(LEFT + 6f, PAGE_H - 102f, CONTENT_W - 12f, 1.5f, GOLD)
        var y = PAGE_H - 146f
        wrap("FORENSIC ANALYSIS REPORT", fonts.serif, 26f, CONTENT_W - 12f).forEach { l ->
            ops += DrawOp.Text(l, fonts.serif, 26f, WHITE, LEFT + 6f, y); y -= 30f
        }
        y -= 6f
        wrap("v5.2.7 · v3-4 Aligned · Sealed Forensic Record", fonts.mono, 10f, CONTENT_W - 12f).forEach { l ->
            ops += DrawOp.Text(l, fonts.mono, 10f, GOLD, LEFT + 6f, y); y -= 14f
        }
        y -= 12f

        // QR code in white card
        val qrBitmap = runCatching { QrCodeGenerator.generate(qrPayload, 320) }.getOrNull()
        if (qrBitmap != null) {
            val box = 156f
            val bx = LEFT + 6f
            ops += DrawOp.Rect(bx - 8f, y - box - 8f + 8f, box + 16f, box + 16f, WHITE)
            ops += DrawOp.Image(qrBitmap, bx, y - box, box, box)
            val tx = bx + box + 22f
            var ty = y - 4f
            listOf("SEAL ID" to GOLD, sealId to WHITE, "ONLINE VERIFICATION" to GOLD, "verumglobal.foundation/verify.html" to WHITE).forEach { (txt, col) ->
                wrap(txt, fonts.mono, 9f, CONTENT_W - box - 56f).forEach { l -> ops += DrawOp.Text(l, fonts.mono, 9f, col, tx, ty); ty -= 14f }
            }
            y -= box + 28f
        } else {
            wrap("Verify online at https://verumglobal.foundation/verify.html | Seal ID: $sealId", fonts.mono, 10f, CONTENT_W).forEach { l ->
                ops += DrawOp.Text(l, fonts.mono, 10f, GOLD, LEFT + 6f, y); y -= 14f
            }
            y -= 12f
        }

        val metaBlock = composed.blocks.filterIsInstance<V527Block.Table>().firstOrNull()
        val metaRows = metaBlock?.rows?.take(10).orEmpty()
        val cardHeight = metaRows.size * 26f + 28f
        val metaTop = y
        var my = metaTop - 4f
        var bottom = metaTop
        for (row in metaRows) {
            if (my - 40f < 96f) break
            val label = row.getOrElse(0) { "" }
            val value = row.getOrElse(1) { "" }
            val valueLines = wrap(value, fonts.body, 8.4f, CONTENT_W - 210f).take(3)
            val labelLines = wrap(label.uppercase(), fonts.mono, 7.5f, 146f)
            val rowH = maxOf(24f, valueLines.size * 11f + 8f, labelLines.size * 10f + 8f)
            if (my - rowH < 96f) break
            labelLines.forEachIndexed { i, l -> ops += DrawOp.Text(l, fonts.mono, 7.5f, GOLD, LEFT + 16f, my - i * 10f) }
            var vy = my
            valueLines.forEach { l ->
                ops += DrawOp.Text(l, fonts.body, 8.4f, WHITE, LEFT + 170f, vy)
                vy -= 11f
            }
            my -= rowH
            bottom = my
        }
        if (metaRows.isNotEmpty() && bottom < metaTop) {
            val boxH = metaTop - bottom + 22f
            ops.add(0, DrawOp.Rect(LEFT + 6f, bottom - 14f, CONTENT_W - 12f, boxH, NAVY_MID))
        }
        return ops
    }

    private fun drawFooter(cs: PDPageContentStream, fonts: Fonts, sealId: String, pageNum: Int, totalPages: Int, footerLine2: String) {
        cs.setNonStrokingColor(1f, 1f, 1f)
        cs.addRect(0f, 0f, PAGE_W, 80f)
        cs.fill()
        cs.setStrokingColor(GOLD[0], GOLD[1], GOLD[2])
        cs.addRect(LEFT, 80f, CONTENT_W, 0.8f)
        cs.stroke()
        val lines = listOf(
            ProtocolLayoutVerifier.FOOTER_LINE_1,
            footerLine2,
            "VERUM OMNIS SEALED ORIGINAL | Seal: $sealId | page $pageNum/$totalPages"
        )
        val ys = listOf(62f, 47f, 32f)
        lines.forEachIndexed { i, text ->
            cs.beginText()
            cs.setNonStrokingColor(INK[0], INK[1], INK[2])
            cs.setFont(PDType1Font.COURIER, 7.4f)
            cs.newLineAtOffset(LEFT, ys[i])
            cs.showText(ProtocolV34PdfSealer.winAnsiSafe(text))
            cs.endText()
        }
    }

    private fun drawRunningHeader(cs: PDPageContentStream, fonts: Fonts) {
        cs.setNonStrokingColor(NAVY[0], NAVY[1], NAVY[2])
        cs.addRect(LEFT, PAGE_H - 44f, CONTENT_W, 24f)
        cs.fill()
        cs.beginText()
        cs.setNonStrokingColor(GOLD[0], GOLD[1], GOLD[2])
        cs.setFont(fonts.mono, 7.8f)
        cs.newLineAtOffset(LEFT + 8f, PAGE_H - 36f)
        cs.showText(safeText(fonts.mono, "VERUM OMNIS  |  FORENSIC REPORT (v5.2.7 · v3-4 ALIGNED)"))
        cs.endText()
    }

    private fun drawOp(cs: PDPageContentStream, doc: PDDocument, op: DrawOp) {
        when (op) {
            is DrawOp.Rect -> {
                cs.setNonStrokingColor(op.color[0], op.color[1], op.color[2])
                cs.addRect(op.x, op.y, op.w, op.h)
                cs.fill()
            }
            is DrawOp.Text -> {
                cs.beginText()
                cs.setNonStrokingColor(op.color[0], op.color[1], op.color[2])
                cs.setFont(op.font, op.size)
                cs.newLineAtOffset(op.x, op.y)
                cs.showText(safeText(op.font, op.text))
                cs.endText()
            }
            is DrawOp.Image -> {
                runCatching {
                    val pdImg = LosslessFactory.createFromImage(doc, op.bitmap)
                    cs.drawImage(pdImg, op.x, op.y, op.w, op.h)
                }
            }
        }
    }
}
