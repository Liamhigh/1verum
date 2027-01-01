package com.verumomnis.forensic.engine

import com.tom_roush.pdfbox.contentstream.PDFStreamEngine
import com.tom_roush.pdfbox.contentstream.operator.Operator
import com.tom_roush.pdfbox.contentstream.operator.OperatorProcessor
import com.tom_roush.pdfbox.contentstream.operator.state.Concatenate
import com.tom_roush.pdfbox.contentstream.operator.state.Restore
import com.tom_roush.pdfbox.contentstream.operator.state.Save
import com.tom_roush.pdfbox.contentstream.operator.state.SetGraphicsStateParameters
import com.tom_roush.pdfbox.contentstream.operator.state.SetMatrix
import com.tom_roush.pdfbox.cos.COSBase
import com.tom_roush.pdfbox.cos.COSDictionary
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.cos.COSStream
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.graphics.form.PDFormXObject
import com.tom_roush.pdfbox.pdmodel.graphics.form.PDTransparencyGroup
import com.tom_roush.pdfbox.text.PDFTextStripper
import com.tom_roush.pdfbox.text.TextPosition

/**
 * Where a picture stands on the page as it is shown: parts of the page's width and height from the
 * top left corner. [key] is the same for the same picture placed again elsewhere in the file.
 */
internal data class PictureArea(
    val left: Float, val top: Float, val right: Float, val bottom: Float,
    val pixelWidth: Int, val pixelHeight: Int, val key: String
) {
    val share: Float get() = (right - left) * (bottom - top)
    /** Much taller than wide, such as a chat captured in one piece. */
    val isLong: Boolean get() = pixelHeight > pixelWidth * LONG
    fun holds(x: Float, y: Float): Boolean = x in left..right && y in top..bottom

    companion object { const val LONG: Float = 3.5f }
}

/** A line of the text layer with the place of each of its letters, in the same parts of the page. */
internal class PlacedLine(val text: String, val places: List<Pair<Float, Float>>)

/** Maps the page's own coordinates to the page as it is shown, with its crop and rotation. */
internal class ShownPage(page: PDPage) {
    private val box = page.cropBox
    private val rotation = ((page.rotation % 360) + 360) % 360

    /** [x] and [y] are counted from the lower left corner of the crop box. */
    fun place(x: Float, y: Float): Pair<Float, Float> {
        val u = x / box.width.coerceAtLeast(1f)
        val v = y / box.height.coerceAtLeast(1f)
        return when (rotation) {
            90 -> v to u
            180 -> 1 - u to v
            270 -> 1 - v to 1 - u
            else -> u to 1 - v
        }
    }

    fun placeFromOrigin(x: Float, y: Float): Pair<Float, Float> = place(x - box.lowerLeftX, y - box.lowerLeftY)
}

/** The same text as [PDFTextStripper], and where it stands. */
internal class PlacedTextStripper : PDFTextStripper() {
    private val lines = mutableListOf<PlacedLine>()
    private val text = StringBuilder()
    private val places = mutableListOf<Pair<Float, Float>>()
    private var shown: ShownPage? = null

    fun takeLines(): List<PlacedLine> {
        endLine()
        return lines.toList().also { lines.clear() }
    }

    override fun processPage(page: PDPage) {
        shown = ShownPage(page)
        super.processPage(page)
    }

    override fun writeString(text: String, textPositions: List<TextPosition>) {
        this.text.append(text)
        shown?.let { page ->
            textPositions.mapTo(places) { page.place(it.textMatrix.translateX, it.textMatrix.translateY) }
        }
        super.writeString(text, textPositions)
    }

    override fun writeWordSeparator() {
        text.append(' ')
        super.writeWordSeparator()
    }

    override fun writeLineSeparator() {
        endLine()
        super.writeLineSeparator()
    }

    private fun endLine() {
        if (text.isNotBlank()) lines += PlacedLine(text.toString().trim(), places.toList())
        text.clear()
        places.clear()
    }
}

/** Finds the pictures a page draws, without decoding them. */
internal class PdfPagePictures private constructor(
    private val page: PDPage, private val keys: MutableMap<COSStream, String>
) : PDFStreamEngine() {
    private val shown = ShownPage(page)
    private val found = mutableListOf<PictureArea>()
    private var depth = 0

    init {
        addOperator(Concatenate())
        addOperator(Save())
        addOperator(Restore())
        addOperator(SetGraphicsStateParameters())
        addOperator(SetMatrix())
        addOperator(object : OperatorProcessor() {
            override fun getName(): String = "Do"
            override fun process(operator: Operator, operands: List<COSBase>) = draw(operands)
        })
    }

    private fun draw(operands: List<COSBase>) {
        val name = operands.firstOrNull() as? COSName ?: return
        val objects = resources?.cosObject?.getDictionaryObject(COSName.XOBJECT) as? COSDictionary ?: return
        val stream = objects.getDictionaryObject(name) as? COSStream ?: return
        when (stream.getCOSName(COSName.SUBTYPE)) {
            COSName.IMAGE -> record(stream)
            COSName.FORM -> if (depth < MAX_DEPTH) {
                depth++
                try {
                    when (val form = resources.getXObject(name)) {
                        is PDTransparencyGroup -> showTransparencyGroup(form)
                        is PDFormXObject -> showForm(form)
                    }
                } finally { depth-- }
            }
        }
    }

    private fun record(stream: COSStream) {
        val width = stream.getInt(COSName.WIDTH, 0)
        val height = stream.getInt(COSName.HEIGHT, 0)
        val matrix = graphicsState.currentTransformationMatrix
        val corners = listOf(0f to 0f, 1f to 0f, 0f to 1f, 1f to 1f).map { (x, y) ->
            val point = matrix.transformPoint(x, y)
            shown.placeFromOrigin(point.x, point.y)
        }
        val area = PictureArea(
            corners.minOf { it.first }.coerceIn(0f, 1f), corners.minOf { it.second }.coerceIn(0f, 1f),
            corners.maxOf { it.first }.coerceIn(0f, 1f), corners.maxOf { it.second }.coerceIn(0f, 1f),
            width, height, keyOf(stream)
        )
        if (width > 0 && height > 0 && area.share > 0f) found += area
    }

    /** Only the same bytes are the same picture: two chats can have one size and one length. */
    private fun keyOf(stream: COSStream): String = keys.getOrPut(stream) {
        val digest = java.security.MessageDigest.getInstance("SHA-256")
        stream.createRawInputStream().use { input ->
            val buffer = ByteArray(65536)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                digest.update(buffer, 0, count)
            }
        }
        digest.digest().joinToString("") { "%02x".format(it) }
    }

    companion object {
        /** Smaller than this it is an icon, a small logo or a signature, not a page of words. */
        private const val MIN_SHARE = 0.02f
        private const val MIN_PIXELS = 80
        private const val SEAM = 0.004f
        private const val MAX_DEPTH = 12
        /** Letters standing on a picture that show its words are in the text layer already. */
        private const val COVERED_LETTERS = 40
        private const val EVERYWHERE_PAGES = 4

        /** In the order drawn. A page that cannot be followed gives its whole area if it holds a picture. */
        fun on(page: PDPage, keys: MutableMap<COSStream, String> = java.util.IdentityHashMap()): List<PictureArea> {
            val finder = PdfPagePictures(page, keys)
            try {
                finder.processPage(page)
            } catch (broken: java.io.IOException) {
                finder.wholePageIfNothingFound()
            } catch (broken: RuntimeException) {
                finder.wholePageIfNothingFound()
            }
            return joined(finder.found.distinct())
                .filter { it.pixelWidth >= MIN_PIXELS && it.pixelHeight >= MIN_PIXELS && it.share >= MIN_SHARE }
        }

        /** Scanners often store a page as strips. Read apart, the line at each seam would be lost. */
        internal fun joined(pieces: List<PictureArea>): List<PictureArea> = pieces.fold(emptyList()) { done, next ->
            val last = done.lastOrNull()
            val follows = last != null && kotlin.math.abs(last.left - next.left) < SEAM && kotlin.math.abs(last.right - next.right) < SEAM &&
                kotlin.math.abs(last.bottom - next.top) < SEAM && last.pixelWidth == next.pixelWidth
            if (last == null || !follows) done + next else done.dropLast(1) + last.copy(
                bottom = next.bottom, pixelHeight = last.pixelHeight + next.pixelHeight, key = last.key + next.key
            )
        }

        /**
         * The pictures whose words are not in the text: leaves out those with text standing on them,
         * and backgrounds and watermarks drawn on a tenth of the pages or more.
         */
        fun toRead(pictures: List<List<PictureArea>>, lines: List<List<PlacedLine>>): List<List<PictureArea>> {
            val pagesWith = HashMap<String, Int>()
            pictures.forEach { page -> page.map { it.key }.distinct().forEach { pagesWith.merge(it, 1, Int::plus) } }
            val everywhere = pagesWith.filterValues { it >= EVERYWHERE_PAGES && it * 10 >= pictures.size }.keys
            val repeated = RepeatedLines.of(lines.map { page -> page.joinToString("\n") { it.text } })
            return pictures.mapIndexed { index, page ->
                val own = lines.getOrNull(index).orEmpty()
                    .filterNot { repeated.contains(it.text) || EvidenceTextQuality.isSealArtifact(it.text) }
                page.filter { picture ->
                    picture.key !in everywhere &&
                        own.sumOf { line -> line.places.count { (x, y) -> picture.holds(x, y) } } < COVERED_LETTERS
                }
            }
        }
    }

    private fun wholePageIfNothingFound() {
        if (found.isNotEmpty()) return
        val objects = page.resources?.cosObject?.getDictionaryObject(COSName.XOBJECT) as? COSDictionary ?: return
        val picture = objects.keySet().map { objects.getDictionaryObject(it) }.filterIsInstance<COSStream>()
            .filter { it.getCOSName(COSName.SUBTYPE) == COSName.IMAGE }.maxByOrNull { it.getInt(COSName.WIDTH, 0) } ?: return
        found += PictureArea(0f, 0f, 1f, 1f, picture.getInt(COSName.WIDTH, 0), picture.getInt(COSName.HEIGHT, 0), keyOf(picture))
    }
}
