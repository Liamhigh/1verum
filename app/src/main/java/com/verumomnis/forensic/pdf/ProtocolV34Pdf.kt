package com.verumomnis.forensic.pdf

import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.cos.COSString
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import com.tom_roush.pdfbox.text.PDFTextStripper
import com.verumomnis.forensic.crypto.Sha512
import com.verumomnis.forensic.engine.ai.ConstitutionalExtractionEngine
import com.verumomnis.forensic.engine.ai.RunManifest
import com.verumomnis.forensic.seal.SealChain
import com.verumomnis.forensic.seal.SealV2IntegrityChecker
import java.io.ByteArrayOutputStream
import kotlin.collections.ArrayDeque

/**
 * Layout verifier and VO-SEAL2 sealer for Hybrid Protocol v3-4 (VO-33126E9986AC)
 * The Report and The Ledger PDFs.
 */
object ProtocolLayoutVerifier {
    const val FOOTER_LINE_1 = "PRIVATE SEAL — FREE TIER"
    const val FOOTER_LINE_2 = "verumglobal.foundation/verify.html | Anchoring: not performed | Patent Pending"
    const val FOOTER_LINE_2_ANCHORED = "verumglobal.foundation/verify.html | Source document anchored to Bitcoin by its .ots receipt | Patent Pending"
    val FOOTER_LINES_2 = setOf(FOOTER_LINE_2, FOOTER_LINE_2_ANCHORED)
    fun footerLine2(sourceHasReceipt: Boolean) = if (sourceHasReceipt) FOOTER_LINE_2_ANCHORED else FOOTER_LINE_2
    val FOOTER_LINE_3 = Regex("""^VERUM OMNIS SEALED ORIGINAL \| Seal: (\S+) \| page (\d+)/(\d+)$""")
    val PDF_PAGE_FIELD = Regex("""PDF page: \d+""")
    val TITLE_LINE = Regex("""^'.*' \(PDF p\. \d+\)$""")
    val FRAGMENT_TITLE_TAIL = Regex("""^[^']*' \(PDF p\. \d+\)$""")
    val DASH_END = charArrayOf('-', '–', '—')
    private val WHITESPACE = Regex("""\s+""")
    private val INLINE_PAGE_TOKEN = Regex("""PDF pages?:\s*\d+""")

    data class Result(
        val passed: Boolean,
        val violations: List<String>
    )

    fun norm(s: String): String = s.replace(WHITESPACE, " ").trim()

    fun expectedTitleLines(text: String): List<String> =
        text.lines().map { norm(it) }.filter { TITLE_LINE.matches(it) }
            .map { PDF_PAGE_INLINE_SAFE(it) }.distinct()

    private fun PDF_PAGE_INLINE_SAFE(s: String): String = s

    fun verifyPages(
        pageTexts: List<String>,
        expectedTitleLines: List<String> = emptyList(),
        expectedSealId: String? = null,
        fullTextLastNonBlankLine: String? = null
    ): Result {
        val violations = mutableListOf<String>()
        if (pageTexts.isEmpty()) return Result(false, listOf("PDF has no pages"))

        pageTexts.forEachIndexed { index, rawText ->
            val pageNum = index + 1
            val lines = rawText.lines().map { it.trim() }.filter { it.isNotEmpty() }
            val i1 = lines.indexOf(FOOTER_LINE_1)
            val i2 = lines.indexOfFirst { it in FOOTER_LINES_2 }
            val f3Indices = lines.withIndex().filter { FOOTER_LINE_3.matches(it.value) }.map { it.index }
            if (i1 < 0 || i2 < 0 || f3Indices.size != 1) {
                violations += "page $pageNum: footer band incomplete or duplicated (f1=$i1, f2=$i2, f3=${f3Indices.size})"
            } else {
                val f3 = f3Indices.single()
                if (!(i1 < i2 && i2 < f3)) {
                    violations += "page $pageNum: footer lines out of order"
                }
                val m = FOOTER_LINE_3.find(lines[f3])!!
                val seal = m.groupValues[1]
                val pageLabel = m.groupValues[2].toIntOrNull()
                val totalLabel = m.groupValues[3].toIntOrNull()
                if (expectedSealId != null && seal != expectedSealId) {
                    violations += "page $pageNum: footer seal $seal does not match $expectedSealId"
                }
                if (pageLabel != pageNum || totalLabel != pageTexts.size) {
                    violations += "page $pageNum: footer page numbering ${pageLabel}/$totalLabel mismatch"
                }
            }
            lines.forEach { line ->
                if (line.isNotEmpty() && line.last() in DASH_END) {
                    violations += "page $pageNum: line ends in a dash: ${line.takeLast(30)}"
                }
                if (INLINE_PAGE_TOKEN.containsMatchIn(line) && !PDF_PAGE_FIELD.matches(line)) {
                    violations += "page $pageNum: malformed or merged PDF page field: ${line.take(80)}"
                }
                if (line.startsWith("[Person:")) {
                    violations += "page $pageNum: orphan [Person:] tag line"
                }
                if (FRAGMENT_TITLE_TAIL.matches(line) && !TITLE_LINE.matches(line)) {
                    violations += "page $pageNum: split document title fragment: $line"
                }
                if (line.startsWith("'") && "PDF p." in line && !TITLE_LINE.matches(line)) {
                    violations += "page $pageNum: malformed quoted title line: ${line.take(90)}"
                }
            }
        }

        val allNormalizedLines = pageTexts.flatMap { page -> page.lines().map(::norm).filter { it.isNotEmpty() } }.toSet()
        expectedTitleLines.forEach { expected ->
            val e = norm(expected)
            if (e !in allNormalizedLines) {
                violations += "quoted title line not whole on its own extracted line: ${e.take(90)}"
            }
        }

        val lastPageNonBlank = pageTexts.last().lines().map { it.trim() }.lastOrNull { it.isNotEmpty() }
        if (lastPageNonBlank != ConstitutionalExtractionEngine.FINAL_LINE) {
            violations += "last page last non-blank line is not FINAL_LINE: ${lastPageNonBlank?.take(60)}"
        }
        if (fullTextLastNonBlankLine != null && fullTextLastNonBlankLine != ConstitutionalExtractionEngine.FINAL_LINE) {
            violations += "whole extraction last non-blank line is not FINAL_LINE"
        }
        return Result(violations.isEmpty(), violations)
    }

    fun verifyPdf(
        pdfBytes: ByteArray,
        expectedTitleLines: List<String> = emptyList(),
        expectedSealId: String? = null
    ): Result {
        return runCatching {
            PDDocument.load(pdfBytes).use { doc ->
                val pages = mutableListOf<String>()
                for (i in 1..doc.numberOfPages) {
                    val stripper = PDFTextStripper()
                    stripper.sortByPosition = false
                    stripper.startPage = i
                    stripper.endPage = i
                    pages += stripper.getText(doc)
                }
                val full = pages.joinToString("\n")
                verifyPages(
                    pageTexts = pages,
                    expectedTitleLines = expectedTitleLines,
                    expectedSealId = expectedSealId,
                    fullTextLastNonBlankLine = full.lines().map { it.trim() }.lastOrNull { it.isNotEmpty() }
                )
            }
        }.getOrElse { Result(false, listOf("PDF verification threw ${it.javaClass.simpleName}: ${it.message}")) }
    }
}

data class ProtocolPdfResult(
    val kind: String,
    val sealId: String,
    val pdfBytes: ByteArray,
    val voSeal2Hash: String,
    val sha512: String,
    val origTextSha512: String,
    val pageCount: Int,
    val layoutVerified: Boolean,
    val layoutViolations: List<String>,
    val dateLine: String,
    val verifyUrl: String = "https://verumglobal.foundation/verify.html"
) {
    val selfIntegrityMatch: Boolean
        get() = pdfBytes.isNotEmpty() && voSeal2Hash.length == 128 &&
            SealV2IntegrityChecker.check(pdfBytes, voSeal2Hash).match

    override fun equals(other: Any?): Boolean =
        other is ProtocolPdfResult && kind == other.kind && sealId == other.sealId &&
            pdfBytes.contentEquals(other.pdfBytes) && origTextSha512 == other.origTextSha512

    override fun hashCode(): Int = 31 * kind.hashCode() + sealId.hashCode()
}

object ProtocolV34PdfSealer {
    private val font = PDType1Font.HELVETICA
    private val PAGE_W = PDRectangle.A4.width
    private val PAGE_H = PDRectangle.A4.height
    private const val LEFT = 34f
    private val CONTENT_W = PAGE_W - 2 * LEFT
    private val TOP_Y = PAGE_H - 38f
    private const val MIN_BODY_Y = 86f
    private val PDF_PAGE_INLINE = Regex("""PDF page: \d+""")

    private val WINANSI_EXTRA = setOf(
        0x20AC, 0x201A, 0x0192, 0x201E, 0x2026, 0x2020, 0x2021, 0x02C6, 0x2030, 0x0160,
        0x2039, 0x0152, 0x017D, 0x2018, 0x2019, 0x201C, 0x201D, 0x2022, 0x2013, 0x2014,
        0x02DC, 0x2122, 0x0161, 0x203A, 0x0153, 0x017E, 0x0178
    )

    private sealed class Op {
        data class TextLine(val text: String, val size: Float, val lineHeight: Float) : Op()
        data class Gap(val height: Float) : Op()
        data object Rule : Op()
    }

    fun winAnsiSafe(text: String): String {
        val sb = StringBuilder(text.length)
        for (c in text) {
            val code = c.code
            when {
                c == '\t' || c == ' ' -> sb.append(' ')
                code in 32..126 -> sb.append(c)
                code in 160..255 && code != 173 -> sb.append(c)
                code in WINANSI_EXTRA -> sb.append(c)
                c == '→' -> sb.append("->")
                c == '←' -> sb.append("<-")
                c == '↔' -> sb.append("<->")
                c == '≥' -> sb.append(">=")
                c == '≤' -> sb.append("<=")
                c == '✓' || c == '✔' -> sb.append("ok")
                c == '■' || c == '▪' || c == '□' || c == '☐' -> sb.append('*')
                c.code < 32 -> Unit
                else -> sb.append('?')
            }
        }
        return sb.toString()
    }

    private fun fitSingleLineSize(text: String, baseSize: Float, maxWidth: Float, minSize: Float): Float {
        val w = runCatching { font.getStringWidth(text) / 1000f * baseSize }.getOrDefault(maxWidth * 2)
        if (w <= maxWidth || w <= 0f) return baseSize
        return (baseSize * maxWidth / w).coerceIn(minSize, baseSize)
    }

    private fun stringWidth(text: String, fontSize: Float): Float =
        font.getStringWidth(text) / 1000f * fontSize

    private fun wrapProse(text: String, maxWidth: Float, fontSize: Float): List<String> {
        if (text.isBlank()) return listOf("")
        val tokens = mutableListOf<String>()
        val segments = mutableListOf<String>()
        var lastIdx = 0
        for (m in PDF_PAGE_INLINE.findAll(text)) {
            if (m.range.first > lastIdx) segments += text.substring(lastIdx, m.range.first)
            segments += m.value
            lastIdx = m.range.last + 1
        }
        if (lastIdx < text.length) segments += text.substring(lastIdx)
        for (part in segments) {
            part.split(Regex("\\s+")).filter { it.isNotEmpty() }.forEach { rawTok ->
                if (stringWidth(rawTok, fontSize) <= maxWidth) {
                    tokens += rawTok
                } else {
                    var remaining = rawTok
                    while (stringWidth(remaining, fontSize) > maxWidth) {
                        var fit = remaining.length
                        while (fit > 1 && stringWidth(remaining.take(fit), fontSize) > maxWidth) fit--
                        while (fit > 1 && remaining[fit - 1] in ProtocolLayoutVerifier.DASH_END) fit--
                        tokens += remaining.take(fit)
                        remaining = remaining.drop(fit)
                    }
                    if (remaining.isNotEmpty()) tokens += remaining
                }
            }
        }
        if (tokens.isEmpty()) return listOf("")

        val queue = ArrayDeque<String>(tokens)
        val lines = mutableListOf<String>()
        var cur = ""
        while (queue.isNotEmpty()) {
            val tok = queue.removeFirst()
            val cand = if (cur.isEmpty()) tok else "$cur $tok"
            if (cur.isEmpty() || stringWidth(cand, fontSize) <= maxWidth) {
                cur = cand
            } else if (cur.last() in ProtocolLayoutVerifier.DASH_END) {
                var fit = tok.length
                while (fit > 1 && stringWidth("$cur ${tok.take(fit)}", fontSize) > maxWidth) fit--
                if (stringWidth("$cur ${tok.take(fit)}", fontSize) <= maxWidth) {
                    lines += "$cur ${tok.take(fit)}"
                    val restTok = tok.drop(fit)
                    if (restTok.isNotEmpty()) queue.addFirst(restTok)
                    cur = ""
                } else {
                    lines += "$cur$tok"
                    cur = ""
                }
            } else {
                lines += cur
                cur = tok
            }
        }
        if (cur.isNotEmpty()) {
            if (cur.last() in ProtocolLayoutVerifier.DASH_END && lines.isNotEmpty()) {
                lines[lines.lastIndex] = "${lines.last()} $cur"
            } else {
                lines += cur
            }
        }
        return lines.map { line ->
            if (line.isNotEmpty() && line.last() in ProtocolLayoutVerifier.DASH_END && lines.size == 1) "$line." else line
        }
    }

    private fun layoutBodyLines(text: String, contentWidth: Float): List<List<Op>> {
        val pages = mutableListOf<MutableList<Op>>()
        var current = mutableListOf<Op>()
        var y = TOP_Y

        fun ensureCapacity(h: Float) {
            if (y - h < MIN_BODY_Y && current.isNotEmpty()) {
                pages += current
                current = mutableListOf()
                y = TOP_Y
            }
        }

        text.lines().forEach { raw ->
            val t = winAnsiSafe(raw).trimEnd()
            if (t.isBlank()) {
                val h = 4.5f
                ensureCapacity(h)
                current += Op.Gap(h)
                y -= h
                return@forEach
            }
            val trimmed = t.trim()
            when {
                trimmed == "---" || trimmed == "===" || trimmed == "___" -> {
                    ensureCapacity(8f)
                    current += Op.Rule
                    y -= 8f
                }
                ProtocolLayoutVerifier.TITLE_LINE.matches(trimmed) -> {
                    val size = fitSingleLineSize(trimmed, 9.5f, contentWidth, 4.0f)
                    val h = size + 4f
                    ensureCapacity(h)
                    current += Op.TextLine(trimmed, size, h)
                    y -= h
                }
                trimmed == ConstitutionalExtractionEngine.STATUS_LINE ||
                    trimmed == ConstitutionalExtractionEngine.FINAL_LINE -> {
                    val size = fitSingleLineSize(trimmed, 9.0f, contentWidth, 3.5f)
                    val h = size + 5f
                    ensureCapacity(h)
                    current += Op.TextLine(trimmed, size, h)
                    y -= h
                }
                "[Person:" in t -> {
                    val size = fitSingleLineSize(t, 8.5f, contentWidth, 3.2f)
                    val h = size + 4.5f
                    ensureCapacity(h)
                    current += Op.TextLine(t, size, h)
                    y -= h
                }
                else -> {
                    val wrapped = wrapProse(t, contentWidth, 8.8f)
                    wrapped.forEach { wl ->
                        val safeLine = if (wl.isNotEmpty() && wl.last() in ProtocolLayoutVerifier.DASH_END) "$wl." else wl
                        val h = 12.4f
                        ensureCapacity(h)
                        current += Op.TextLine(safeLine, 8.8f, h)
                        y -= h
                    }
                }
            }
        }
        if (current.isNotEmpty()) pages += current
        return pages.ifEmpty { listOf(listOf(Op.TextLine(ConstitutionalExtractionEngine.FINAL_LINE, 9f, 14f))) }
    }

    private fun coverOps(kind: String, manifest: RunManifest, text: String): List<Op> {
        val sealId = if (kind == "REPORT") manifest.reportSealId else manifest.ledgerSealId
        val textHash = Sha512.hash(text)
        val ops = mutableListOf<Op>()
        fun line(s: String, size: Float = 8.8f, minSize: Float = 3.5f, extra: Float = 6f) {
            val safe = winAnsiSafe(s).replace(Regex("\\s+"), " ").trim()
            val fitted = fitSingleLineSize(safe, size, CONTENT_W, minSize)
            ops += Op.TextLine(safe, fitted, fitted + extra)
        }
        line(if (kind == "REPORT") "VERUM OMNIS — THE REPORT" else "VERUM OMNIS — THE LEDGER", 14f, 10f, 12f)
        line(ConstitutionalExtractionEngine.STATUS_LINE, 9.5f, 3.6f, 10f)
        line(manifest.dateLine, 9.2f, 5f, 8f)
        line("Document role: ${if (kind == "REPORT") "The Report — readable documented findings" else "The Ledger — complete sealed companion record"}")
        line("Hybrid Protocol v3-4 seal: ${manifest.protocolSealId} (carries forward v3-3)")
        line("Source seal IDs: ${manifest.sourceSealIds.values.distinct().joinToString(", ").ifBlank { "sealed bundle" }}")
        line("Report seal ID: ${manifest.reportSealId} | Ledger seal ID: ${manifest.ledgerSealId}", 8.5f, 4f)
        line("Pages examined: ${manifest.pagesExamined} | Legal track: ${manifest.track}")
        line(if (manifest.anchoringStatus.startsWith("Anchoring:")) manifest.anchoringStatus else "Anchoring: ${manifest.anchoringStatus}")
        line("Verify at verumglobal.foundation/verify.html", 9f, 5f)
        line("Constitution v${manifest.constitutionVersion} SHA-512: ${manifest.constitutionSha512}", 8.2f, 3.5f)
        line("Sealed text SHA-512 (${kind.lowercase()}): $textHash", 8.2f, 3.5f)
        line("Seal scope: byte-for-byte record of what the sealed bundle documents; never an accusation, never a guilt finding, never a verdict.", 8f, 3.4f)
        line("Sealed timestamp (SAST): ${manifest.sealedAtIso} | Sealed date (SAST): ${manifest.dateLine}", 8.2f, 3.5f)
        ops += Op.Gap(8f)
        return ops
    }

    private fun drawOps(cs: PDPageContentStream, ops: List<Op>) {
        var y = TOP_Y
        for (op in ops) {
            when (op) {
                is Op.TextLine -> {
                    cs.beginText()
                    cs.setFont(font, op.size)
                    cs.newLineAtOffset(LEFT, y)
                    cs.showText(op.text)
                    cs.endText()
                    y -= op.lineHeight
                }
                is Op.Gap -> y -= op.height
                Op.Rule -> {
                    cs.addRect(LEFT, y - 1f, CONTENT_W, 0.6f)
                    cs.fill()
                    y -= 8f
                }
            }
        }
    }

    private fun drawFooterBand(cs: PDPageContentStream, sealId: String, pageNum: Int, totalPages: Int, footerLine2: String) {
        cs.addRect(LEFT, 70f, CONTENT_W, 0.6f)
        cs.fill()
        val lines = listOf(
            ProtocolLayoutVerifier.FOOTER_LINE_1,
            footerLine2,
            "VERUM OMNIS SEALED ORIGINAL | Seal: $sealId | page $pageNum/$totalPages"
        )
        val ys = listOf(56f, 42f, 28f)
        lines.forEachIndexed { i, text ->
            val safe = winAnsiSafe(text)
            cs.beginText()
            cs.setFont(font, 7.5f)
            cs.newLineAtOffset(LEFT, ys[i])
            cs.showText(safe)
            cs.endText()
        }
    }

    private fun renderPdf(kind: String, manifest: RunManifest, text: String, bodyPages: List<List<Op>>, sealId: String): ByteArray {
        val cover = coverOps(kind, manifest, text)
        val allPages = listOf(cover) + bodyPages
        val totalPages = allPages.size
        PDDocument().use { doc ->
            allPages.forEachIndexed { idx, pageOps ->
                val page = PDPage(PDRectangle.A4)
                doc.addPage(page)
                PDPageContentStream(doc, page).use { cs ->
                    drawFooterBand(cs, sealId, idx + 1, totalPages, ProtocolLayoutVerifier.footerLine2(manifest.anchoringStatus == com.verumomnis.forensic.seal.AnchorWording.REPORT_ANCHORED))
                    drawOps(cs, pageOps)
                }
            }
            val info = doc.documentInformation
            info.title = if (kind == "REPORT") "Verum Omnis — The Report ($sealId)" else "Verum Omnis — The Ledger ($sealId)"
            info.author = "Verum Omnis"
            info.creator = "Verum Omnis Android — Hybrid Protocol v3-4"
            info.producer = SealChain.PRODUCER
            val subject = SealChain.buildSubject(
                sha512 = SealV2IntegrityChecker.HASH_PLACEHOLDER,
                sealId = sealId,
                previousChain = emptyList(),
                scheme = "v2",
                origHash = Sha512.hash(text)
            )
            val cosSubject = COSString(
                byteArrayOf(0xFE.toByte(), 0xFF.toByte()) + subject.toByteArray(Charsets.UTF_16BE)
            )
            cosSubject.setForceHexForm(true)
            info.cosObject.setItem(COSName.getPDFName("Subject"), cosSubject)
            info.keywords = SealChain.buildKeywords(Sha512.hash(text), kind.lowercase())
            val out = ByteArrayOutputStream()
            doc.save(out)
            return out.toByteArray()
        }
    }

    fun buildAndSeal(kind: String, text: String, manifest: RunManifest): ProtocolPdfResult {
        require(kind == "REPORT" || kind == "LEDGER") { "Protocol kind must be REPORT or LEDGER" }
        val sealId = if (kind == "REPORT") manifest.reportSealId else manifest.ledgerSealId
        require(sealId.startsWith("VO-")) { "Missing protocol $kind seal ID" }
        val origTextSha512 = Sha512.hash(text)
        val bodyPages = layoutBodyLines(text, CONTENT_W)
        val expectedTitles = ProtocolLayoutVerifier.expectedTitleLines(text)

        val unpatched = renderPdf(kind, manifest, text, bodyPages, sealId)
        val preLayout = ProtocolLayoutVerifier.verifyPdf(unpatched, expectedTitles, sealId)
        if (!preLayout.passed) {
            return ProtocolPdfResult(
                kind = kind, sealId = sealId, pdfBytes = ByteArray(0), voSeal2Hash = "",
                sha512 = "", origTextSha512 = origTextSha512,
                pageCount = 1 + bodyPages.size, layoutVerified = false,
                layoutViolations = preLayout.violations, dateLine = manifest.dateLine
            )
        }

        val (sealedHash, sealedBytes) = SealV2IntegrityChecker.embedSealedHash(unpatched)
        val postLayout = ProtocolLayoutVerifier.verifyPdf(sealedBytes, expectedTitles, sealId)
        val integrityOk = SealV2IntegrityChecker.check(sealedBytes, sealedHash).match
        val ok = postLayout.passed && integrityOk
        val violations = postLayout.violations.toMutableList()
        if (!integrityOk) violations += "VO-SEAL2 self-integrity check failed after embedding"

        return ProtocolPdfResult(
            kind = kind,
            sealId = sealId,
            pdfBytes = if (ok) sealedBytes else ByteArray(0),
            voSeal2Hash = if (ok) sealedHash else "",
            sha512 = if (ok) Sha512.hash(sealedBytes) else "",
            origTextSha512 = origTextSha512,
            pageCount = 1 + bodyPages.size,
            layoutVerified = ok,
            layoutViolations = violations,
            dateLine = manifest.dateLine
        )
    }
}
