package com.verumomnis.forensic.seal

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.text.TextPaint
import com.tom_roush.pdfbox.cos.COSDictionary
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.documentinterchange.markedcontent.PDPropertyList
import com.tom_roush.pdfbox.pdmodel.font.PDFont
import com.tom_roush.pdfbox.pdmodel.font.PDType0Font
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import com.tom_roush.pdfbox.pdmodel.graphics.image.JPEGFactory
import com.tom_roush.pdfbox.pdmodel.graphics.image.LosslessFactory
import com.tom_roush.pdfbox.pdmodel.graphics.image.PDImageXObject
import java.io.ByteArrayOutputStream
import java.text.Normalizer
import kotlin.math.ceil

/** Ink or paper colour, 0..1 per channel. */
internal data class Rgb(val r: Float, val g: Float, val b: Float) {
    fun toArgb(): Int = Color.rgb((r * 255).toInt(), (g * 255).toInt(), (b * 255).toInt())

    companion object {
        val BLACK = Rgb(0f, 0f, 0f)
        val WHITE = Rgb(1f, 1f, 1f)
    }
}

/**
 * Draws the words of a record on a PDF page exactly as they are.
 *
 * The standard PDF typefaces know Western European letters only, and the sealed
 * chat pages used to print a question mark for everything else. Here:
 *  - Western European text is drawn with the standard typeface;
 *  - other Latin, Greek and Cyrillic text is drawn with the embedded Source Sans 3;
 *  - anything neither typeface has (emoji, Arabic, Chinese and so on) is drawn by the
 *    phone's own typefaces and placed on the page as a small picture, with the
 *    characters recorded behind it (PDF ActualText) so that they can be copied and searched.
 *
 * Nothing is replaced by a question mark and nothing is cut off.
 */
internal class EvidenceText(private val doc: PDDocument, context: Context?) {

    private val wide: PDFont? = context?.let { ctx ->
        runCatching {
            ctx.assets.open("fonts/source_sans_3_regular.ttf").use { PDType0Font.load(doc, it, true) }
        }.getOrNull()
    }
    private val encodable = HashMap<Pair<PDFont, Int>, Boolean>()
    private val pictures = HashMap<PictureKey, PDImageXObject>()

    private data class PictureKey(val text: String, val size: Float, val ink: Rgb, val paper: Rgb)

    /** [font] null means: drawn by the phone and placed as a picture. */
    private data class Run(val text: String, val font: PDFont?)

    fun measure(text: String, font: PDFont, size: Float): Float =
        runs(clean(text), font).sumOf { widthOf(it, size).toDouble() }.toFloat()

    /** Draws one line at the baseline [x], [y] and returns its width. */
    fun draw(
        cs: PDPageContentStream,
        text: String,
        font: PDFont,
        size: Float,
        x: Float,
        y: Float,
        ink: Rgb = Rgb.BLACK,
        paper: Rgb = Rgb.WHITE
    ): Float {
        var at = x
        for (run in runs(clean(text), font)) {
            if (run.font != null) {
                cs.beginText()
                cs.setFont(run.font, size)
                cs.setNonStrokingColor(ink.r, ink.g, ink.b)
                cs.newLineAtOffset(at, y)
                cs.showText(run.text)
                cs.endText()
            } else {
                drawPicture(cs, run.text, size, at, y, ink, paper)
            }
            at += widthOf(run, size)
        }
        return at - x
    }

    /**
     * Breaks [text] into lines no wider than [maxWidth]. A word that is wider than the
     * line (a hash, a link, a long file name) continues on the next line.
     */
    fun wrap(text: String, font: PDFont, size: Float, maxWidth: Float): List<String> {
        val lines = mutableListOf<String>()
        for (paragraph in clean(text).split('\n')) {
            var line = StringBuilder()
            var width = 0f
            for (token in TOKENS.findAll(paragraph).map { it.value }) {
                val tokenWidth = measure(token, font, size)
                if (width + tokenWidth <= maxWidth) {
                    line.append(token)
                    width += tokenWidth
                    continue
                }
                if (token.isBlank()) {
                    lines += line.toString()
                    line = StringBuilder()
                    width = 0f
                    continue
                }
                if (line.isNotBlank()) {
                    lines += line.toString().trimEnd()
                    line = StringBuilder()
                    width = 0f
                }
                if (tokenWidth <= maxWidth) {
                    line.append(token)
                    width += tokenWidth
                    continue
                }
                for (cluster in clusters(token)) {
                    val clusterWidth = measure(cluster, font, size)
                    if (line.isNotEmpty() && width + clusterWidth > maxWidth) {
                        lines += line.toString()
                        line = StringBuilder()
                        width = 0f
                    }
                    line.append(cluster)
                    width += clusterWidth
                }
            }
            lines += line.toString().trimEnd()
        }
        return lines
    }

    private fun widthOf(run: Run, size: Float): Float =
        if (run.font != null) run.font.getStringWidth(run.text) / 1000f * size
        else phonePaint(size, Rgb.BLACK).measureText(run.text)

    private fun phonePaint(size: Float, ink: Rgb) = TextPaint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
        textSize = size
        color = ink.toArgb()
    }

    private fun drawPicture(
        cs: PDPageContentStream, text: String, size: Float, x: Float, y: Float, ink: Rgb, paper: Rgb
    ) {
        val metrics = phonePaint(size, ink).fontMetrics
        val image = pictures.getOrPut(PictureKey(text, size, ink, paper)) { picture(text, size, ink, paper) }
        val behind = COSDictionary().apply { setString(COSName.ACTUAL_TEXT, text) }
        cs.beginMarkedContent(COSName.getPDFName("Span"), PDPropertyList.create(behind))
        cs.drawImage(image, x, y - metrics.descent, image.width / SCALE, image.height / SCALE)
        cs.endMarkedContent()
    }

    private fun picture(text: String, size: Float, ink: Rgb, paper: Rgb): PDImageXObject {
        val paint = phonePaint(size * SCALE, ink)
        val metrics = paint.fontMetrics
        val bitmap = Bitmap.createBitmap(
            ceil(paint.measureText(text)).toInt().coerceAtLeast(1),
            ceil(metrics.descent - metrics.ascent).toInt().coerceAtLeast(1),
            Bitmap.Config.ARGB_8888
        )
        try {
            Canvas(bitmap).apply {
                drawColor(paper.toArgb())
                drawText(text, 0f, -metrics.ascent, paint)
            }
            // Android PDFBox swaps red and blue when it stores a colour picture without
            // loss, so only black and grey ones are stored that way; the rest go in as JPEG.
            if (isGrey(bitmap)) {
                bitmap.setHasAlpha(false)
                return LosslessFactory.createFromImage(doc, bitmap)
            }
            val jpeg = ByteArrayOutputStream()
            bitmap.compress(Bitmap.CompressFormat.JPEG, 92, jpeg)
            return JPEGFactory.createFromByteArray(doc, jpeg.toByteArray())
        } finally {
            bitmap.recycle()
        }
    }

    private fun isGrey(bitmap: Bitmap): Boolean {
        val pixels = IntArray(bitmap.width * bitmap.height)
        bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
        return pixels.all { Color.red(it) == Color.green(it) && Color.green(it) == Color.blue(it) }
    }

    private fun runs(text: String, font: PDFont): List<Run> {
        if (text.isEmpty()) return emptyList()
        // Right-to-left text is ordered by the whole line, so the phone draws the whole line.
        if (codePoints(text).any(::isRightToLeft)) return listOf(Run(text, null))
        val clusters = clusters(text)
        // One typeface for a line: a word is never half in one and half in the other.
        val base = when {
            wide == null || clusters.all { has(font, it) } -> font
            clusters.any { !has(font, it) && has(wide, it) } -> wide
            else -> font
        }
        val runs = mutableListOf<Run>()
        for (cluster in clusters) {
            val use = when {
                has(base, cluster) -> base
                has(font, cluster) -> font
                else -> null
            }
            val last = runs.lastOrNull()
            if (last != null && last.font === use) runs[runs.size - 1] = Run(last.text + cluster, use)
            else runs += Run(cluster, use)
        }
        return runs.map { if (it.font != null) Run(INVISIBLE.replace(it.text, ""), it.font) else it }
            .filter { it.text.isNotEmpty() }
    }

    private fun has(font: PDFont, cluster: String): Boolean = codePoints(cluster).all { code ->
        isInvisible(code) || encodable.getOrPut(font to code) {
            runCatching { font.encode(String(Character.toChars(code))) }.isSuccess
        }
    }

    /**
     * A letter with its accents, or an emoji with its joiners and variation marks. A cluster
     * of more than one visible character is drawn by the phone, which knows how to combine it.
     */
    private fun clusters(text: String): List<String> {
        val out = mutableListOf<String>()
        var join = false
        for (code in codePoints(text)) {
            val piece = String(Character.toChars(code))
            if (out.isNotEmpty() && (join || attaches(code))) out[out.size - 1] = out.last() + piece
            else out += piece
            join = code == ZERO_WIDTH_JOINER
        }
        return out
    }

    private fun attaches(code: Int): Boolean = code == ZERO_WIDTH_JOINER || code in 0xFE00..0xFE0F ||
        code in 0x1F3FB..0x1F3FF || code in 0xE0020..0xE007F || when (Character.getType(code)) {
            Character.NON_SPACING_MARK.toInt(), Character.ENCLOSING_MARK.toInt(),
            Character.COMBINING_SPACING_MARK.toInt() -> true
            else -> false
        }

    companion object {
        private const val SCALE = 4f
        private const val ZERO_WIDTH_JOINER = 0x200D
        private val TOKENS = Regex("\\s+|\\S+")
        /** Direction and joining marks: they print nothing, and no PDF typeface has them. */
        private val INVISIBLE = Regex("[\\u00AD\\u200B-\\u200F\\u202A-\\u202E\\u2060-\\u2069\\uFE00-\\uFE0F\\uFEFF]")

        private fun isInvisible(code: Int) = code <= 0xFFFF && INVISIBLE.matches(code.toChar().toString())

        private fun isRightToLeft(code: Int): Boolean = when (Character.getDirectionality(code)) {
            Character.DIRECTIONALITY_RIGHT_TO_LEFT, Character.DIRECTIONALITY_RIGHT_TO_LEFT_ARABIC -> true
            else -> false
        }

        private fun codePoints(text: String): List<Int> {
            val out = ArrayList<Int>(text.length)
            var i = 0
            while (i < text.length) {
                val code = text.codePointAt(i)
                out += code
                i += Character.charCount(code)
            }
            return out
        }

        /** One form of line break and space. A control character is named, not hidden. */
        fun clean(text: String): String {
            val out = StringBuilder(text.length)
            for (ch in Normalizer.normalize(text.replace("\r\n", "\n"), Normalizer.Form.NFC)) {
                when {
                    ch == '\n' || ch == '\r' || ch == '\u2028' || ch == '\u2029' || ch == '\u0085' -> out.append('\n')
                    ch == '\t' -> out.append("    ")
                    Character.getType(ch) == Character.SPACE_SEPARATOR.toInt() -> out.append(' ')
                    Character.isISOControl(ch) -> out.append("[U+%04X]".format(ch.code))
                    else -> out.append(ch)
                }
            }
            return out.toString()
        }
    }
}

/** Writes [EvidenceText] down A4 pages and starts a new page whenever one is full. */
internal class EvidencePages(
    private val doc: PDDocument,
    context: Context?,
    private val paper: Rgb = Rgb.WHITE,
    private val ink: Rgb = Rgb.BLACK
) : AutoCloseable {
    val text = EvidenceText(doc, context)
    private var cs = newPage()
    private var y = TOP

    private fun newPage(): PDPageContentStream {
        val page = PDPage(PDRectangle.A4)
        doc.addPage(page)
        return PDPageContentStream(doc, page).also {
            if (paper != Rgb.WHITE) {
                it.setNonStrokingColor(paper.r, paper.g, paper.b)
                it.addRect(0f, 0f, page.mediaBox.width, page.mediaBox.height)
                it.fill()
            }
        }
    }

    /** Keeps the next [height] points together on one page. */
    fun keepTogether(height: Float) {
        if (y - height >= BOTTOM || y == TOP) return
        cs.close()
        cs = newPage()
        y = TOP
    }

    fun line(value: String, size: Float = 10f, font: PDFont = PDType1Font.HELVETICA, ink: Rgb = this.ink, gap: Float = 5f) {
        for (part in text.wrap(value, font, size, WIDTH)) {
            keepTogether(0f)
            text.draw(cs, part, font, size, LEFT, y, ink, paper)
            y -= size + gap
        }
    }

    /** A SHA-512 is printed whole, 64 characters to a line. */
    fun hash(value: String, size: Float = 10f, ink: Rgb = this.ink) =
        value.chunked(64).forEach { line(it, size, PDType1Font.COURIER, ink) }

    fun space(height: Float) {
        y -= height
    }

    override fun close() = cs.close()

    companion object {
        private const val LEFT = 42f
        private const val TOP = 780f
        private const val BOTTOM = 56f
        private val WIDTH = PDRectangle.A4.width - 2 * LEFT

        /** The finished PDF of whatever [write] puts on the pages. */
        fun pdf(
            context: Context?,
            paper: Rgb = Rgb.WHITE,
            ink: Rgb = Rgb.BLACK,
            title: String? = null,
            subject: String? = null,
            write: EvidencePages.() -> Unit
        ): ByteArray = PDDocument().use { doc ->
            EvidencePages(doc, context, paper, ink).use(write)
            title?.let { doc.documentInformation.title = it }
            subject?.let { doc.documentInformation.subject = it }
            ByteArrayOutputStream().also { doc.save(it) }.toByteArray()
        }
    }
}
