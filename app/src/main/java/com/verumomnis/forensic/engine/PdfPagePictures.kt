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
import com.tom_roush.pdfbox.cos.COSNumber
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
    val pixelWidth: Int, val pixelHeight: Int, val key: String,
    /** The page could not be followed to its end: it holds a picture, and where it stands is not known. */
    val lost: Boolean = false
) {
    val share: Float get() = (right - left) * (bottom - top)
    /** Much taller than wide, such as a chat captured in one piece. */
    val isLong: Boolean get() = pixelHeight > pixelWidth * LONG
    /** How much of the smaller of the two the other one covers. */
    fun overlap(other: PictureArea): Float {
        val width = minOf(right, other.right) - maxOf(left, other.left)
        val height = minOf(bottom, other.bottom) - maxOf(top, other.top)
        return if (width <= 0f || height <= 0f) 0f else width * height / minOf(share, other.share)
    }

    fun holds(x: Float, y: Float): Boolean = x in left..right && y in top..bottom

    companion object { const val LONG: Float = 3.5f }
}

/**
 * A line of the text layer with the place of each of its letters, in the same parts of the page:
 * x, y, x, y and so on. Plain numbers, because a case file holds a million letters.
 */
internal class PlacedLine(val text: String, private val places: FloatArray) {
    fun lettersOn(picture: PictureArea): Int =
        (0 until places.size / 2).count { picture.holds(places[2 * it], places[2 * it + 1]) }

    /** Where the line begins, in hundredths of the page; null where places are not kept. */
    val start: Pair<Int, Int>? get() =
        if (places.size < 2) null else Math.round(places[0] * 100) to Math.round(places[1] * 100)

    fun withoutPlaces(): PlacedLine = PlacedLine(text, NONE)

    private companion object { val NONE = FloatArray(0) }
}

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
    private var places = FloatArray(256)
    private var used = 0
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
            textPositions.forEach {
                val (x, y) = page.place(it.textMatrix.translateX, it.textMatrix.translateY)
                if (used + 2 > places.size) places = places.copyOf(places.size * 2)
                places[used++] = x
                places[used++] = y
            }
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
        if (text.isNotBlank()) lines += PlacedLine(text.toString().trim(), places.copyOf(used))
        text.clear()
        used = 0
    }
}

/** Finds the pictures a page draws, without decoding them. */
internal class PdfPagePictures private constructor(
    private val page: PDPage, private val keys: MutableMap<COSStream, String>
) : PDFStreamEngine() {
    private val shown = ShownPage(page)
    private val found = mutableListOf<PictureArea>()
    private var depth = 0
    private var broken = false

    init {
        addOperator(Concatenate())
        addOperator(Save())
        addOperator(Restore())
        addOperator(SetGraphicsStateParameters())
        addOperator(SetMatrix())
        addOperator(object : OperatorProcessor() {
            override fun getName(): String = "Do"
            override fun process(operator: Operator, operands: List<COSBase>) {
                // The engine only logs a failure here and goes on, and the picture would be lost in silence.
                try { draw(operands) } catch (_: java.io.IOException) { broken = true } catch (_: RuntimeException) { broken = true }
            }
        })
        addOperator(object : OperatorProcessor() {
            override fun getName(): String = "BI"
            override fun process(operator: Operator, operands: List<COSBase>) = recordInline(operator)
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
            } else broken = true
        }
    }

    private fun record(stream: COSStream) =
        record(stream.getInt(COSName.WIDTH, 0), stream.getInt(COSName.HEIGHT, 0), keyOf(stream))

    /** A picture written into the page itself. */
    private fun recordInline(operator: Operator) {
        val about = operator.imageParameters ?: return
        fun size(short: COSName, long: COSName) = (about.getDictionaryObject(short, long) as? COSNumber)?.intValue() ?: 0
        record(size(COSName.W, COSName.WIDTH), size(COSName.H, COSName.HEIGHT), digest((operator.imageData ?: ByteArray(0)).inputStream()))
    }

    private fun record(width: Int, height: Int, key: String) {
        val matrix = graphicsState.currentTransformationMatrix
        val corners = listOf(0f to 0f, 1f to 0f, 0f to 1f, 1f to 1f).map { (x, y) ->
            val point = matrix.transformPoint(x, y)
            shown.placeFromOrigin(point.x, point.y)
        }
        val area = PictureArea(
            corners.minOf { it.first }.coerceIn(0f, 1f), corners.minOf { it.second }.coerceIn(0f, 1f),
            corners.maxOf { it.first }.coerceIn(0f, 1f), corners.maxOf { it.second }.coerceIn(0f, 1f),
            width, height, key
        )
        if (width > 0 && height > 0 && area.share > 0f) found += area
    }

    /** Only the same bytes are the same picture: two chats can have one size and one length. */
    private fun keyOf(stream: COSStream): String = keys.getOrPut(stream) { digest(stream.createRawInputStream()) }

    private fun digest(source: java.io.InputStream): String {
        val digest = java.security.MessageDigest.getInstance("SHA-256")
        source.use { input ->
            val buffer = ByteArray(65536)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                digest.update(buffer, 0, count)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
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
        private const val PART_INSIDE = 0.95f
        /** Pixels over the height of the whole: about what one rendered view can show. */
        private const val FINEST_PART = 3300f
        private const val LOST = "lost"

        /** In the order drawn. A page that cannot be followed to its end is marked where it holds a picture. */
        fun on(page: PDPage, keys: MutableMap<COSStream, String> = java.util.IdentityHashMap()): List<PictureArea> {
            val finder = PdfPagePictures(page, keys)
            try {
                finder.processPage(page)
            } catch (_: java.io.IOException) {
                finder.broken = true
            } catch (_: RuntimeException) {
                finder.broken = true
            }
            val pictures = joined(finder.found.distinct())
            return if (finder.broken && holdsPicture(page.resources?.cosObject, 0))
                pictures + PictureArea(0f, 0f, 1f, 1f, 0, 0, LOST, lost = true) else pictures
        }

        private fun holdsPicture(resources: COSDictionary?, depth: Int): Boolean {
            val objects = resources?.getDictionaryObject(COSName.XOBJECT) as? COSDictionary ?: return false
            return objects.keySet().any { name ->
                val stream = objects.getDictionaryObject(name) as? COSStream
                when (stream?.getCOSName(COSName.SUBTYPE)) {
                    COSName.IMAGE -> true
                    // Deeper than any real file goes: it may hold one, so it is not called read.
                    COSName.FORM -> depth >= MAX_DEPTH || holdsPicture(stream?.getDictionaryObject(COSName.RESOURCES) as? COSDictionary, depth + 1)
                    else -> false
                }
            }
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
         * The pictures whose words are not in the text: leaves out small ones, those with text standing on
         * them, and backgrounds. A background is drawn on a tenth of the pages or more, and somewhere text
         * or a less common picture stands on it; an exhibit that only comes back on many pages is not one.
         */
        fun toRead(pictures: List<List<PictureArea>>, lines: List<List<PlacedLine>>): List<List<PictureArea>> {
            val pagesWith = HashMap<String, Int>()
            pictures.forEach { page -> page.map { it.key }.distinct().forEach { pagesWith.merge(it, 1, Int::plus) } }
            val everywhere = pagesWith.filterValues { it >= EVERYWHERE_PAGES && it * 10 >= pictures.size }.keys
            val repeated = RepeatedLines.of(lines.map { page -> page.joinToString("\n") { it.text } }, RepeatedLines.stamps(lines))
            val own = pictures.indices.map { index ->
                lines.getOrNull(index).orEmpty().filterNot { repeated.contains(it.text) || EvidenceTextQuality.isSealArtifact(it.text) }
            }
            fun covered(index: Int, picture: PictureArea) = own[index].sumOf { it.lettersOn(picture) } >= COVERED_LETTERS
            val backgrounds = pictures.flatMapIndexed { index, page ->
                page.filter { picture ->
                    picture.key in everywhere && (covered(index, picture) || page.any {
                        !it.lost && pagesWith.getValue(it.key) < pagesWith.getValue(picture.key) && it.overlap(picture) >= 0.5f
                    })
                }.map { it.key }
            }.toSet()
            return pictures.mapIndexed { index, page ->
                withoutParts(page.filter { picture ->
                    picture.lost || picture.pixelWidth >= MIN_PIXELS && picture.pixelHeight >= MIN_PIXELS &&
                        picture.share >= MIN_SHARE && picture.key !in backgrounds && !covered(index, picture)
                })
            }
        }

        /**
         * A scan is often stored as a faint page with its print as sharper pictures on top. Rendering the
         * page shows them all, so it is read once, as sharply as its sharpest part. A part too fine
         * for one view of the page, such as a chat screenshot, is still read by itself.
         */
        private fun withoutParts(page: List<PictureArea>): List<PictureArea> {
            val parts = LinkedHashMap<Int, MutableList<PictureArea>>()
            page.indices.filterNot { page[it].lost }.sortedByDescending { page[it].share }.forEach { index ->
                val part = page[index]
                val whole = parts.keys.firstOrNull { page[it].let { whole ->
                    part.overlap(whole) >= PART_INSIDE && !part.isLong &&
                        part.pixelHeight * (whole.bottom - whole.top) / (part.bottom - part.top) <= FINEST_PART
                } }
                if (whole == null) parts[index] = mutableListOf() else parts.getValue(whole) += part
            }
            return page.mapIndexedNotNull { index, whole ->
                val inside = parts[index]
                if (whole.lost || inside?.isEmpty() == true) whole
                else inside?.let {
                    // As many pixels for the whole as its sharpest part has for its own size.
                    val sharper = it.maxOf { part -> maxOf(
                        part.pixelWidth * (whole.right - whole.left) / (part.right - part.left) / whole.pixelWidth,
                        part.pixelHeight * (whole.bottom - whole.top) / (part.bottom - part.top) / whole.pixelHeight
                    ) }.coerceAtLeast(1f)
                    whole.copy(
                        pixelWidth = Math.round(whole.pixelWidth * sharper), pixelHeight = Math.round(whole.pixelHeight * sharper),
                        // The same faint page under other print is not the same picture.
                        key = (listOf(whole) + it).joinToString("+") { picture -> picture.key }
                    )
                }
            }
        }
    }
}
