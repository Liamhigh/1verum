package com.verumomnis.forensic.engine

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import java.io.File
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/** [PageSight] of a PDF on the phone: Android draws the page and ML Kit says where its words stand. Nothing leaves the phone. */
internal class PdfPageSight(file: File) : PageSight {
    private val descriptor = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
    private val renderer = try { PdfRenderer(descriptor) } catch (e: Exception) { descriptor.close(); throw e }
    private val recognizer by lazy { TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS).also { opened = true } }
    private var opened = false

    override fun words(page: Int): PageWords = renderer.openPage(page - 1).use { open ->
        val scale = minOf(WORDS_DPI / POINTS, MOST_PIXELS / maxOf(open.width, open.height))
        draw(open, PageBox(0f, 0f, open.width.toFloat(), open.height.toFloat()), scale) { bitmap ->
            val read = Tasks.await(recognizer.process(InputImage.fromBitmap(bitmap, 0)), WORDS_SECONDS, TimeUnit.SECONDS)
            PageWords(open.width.toFloat(), open.height.toFloat(), read.textBlocks.flatMap { it.lines }.flatMap { it.elements }.mapNotNull { word ->
                word.boundingBox?.let { PageWord(word.text, PageBox(it.left / scale, it.top / scale, it.right / scale, it.bottom / scale)) }
            })
        }
    }

    override fun picture(page: Int, view: PageBox, widest: Int): PagePicture = renderer.openPage(page - 1).use { open ->
        val scale = minOf(VIEW_DPI / POINTS, widest / maxOf(view.width, view.height))
        draw(open, view, scale) { bitmap ->
            val pixels = IntArray(bitmap.width * bitmap.height)
            bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
            val rgb = ByteArray(pixels.size * 3)
            pixels.forEachIndexed { i, pixel ->
                rgb[3 * i] = (pixel shr 16).toByte()
                rgb[3 * i + 1] = (pixel shr 8).toByte()
                rgb[3 * i + 2] = pixel.toByte()
            }
            PagePicture(bitmap.width, bitmap.height, rgb, scale)
        }
    }

    private fun <T> draw(page: PdfRenderer.Page, view: PageBox, scale: Float, use: (Bitmap) -> T): T {
        val bitmap = Bitmap.createBitmap(
            (view.width * scale).toInt().coerceAtLeast(1), (view.height * scale).toInt().coerceAtLeast(1), Bitmap.Config.ARGB_8888
        )
        var inUse = false
        return try {
            Canvas(bitmap).drawColor(Color.WHITE)
            page.render(bitmap, null, Matrix().apply {
                setScale(scale, scale)
                postTranslate(-view.left * scale, -view.top * scale)
            }, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
            use(bitmap)
        } catch (late: TimeoutException) {
            inUse = true
            throw late
        } finally {
            // A reader that took too long may still be at it.
            if (!inUse) bitmap.recycle()
        }
    }

    override fun close() {
        try { renderer.close() } finally {
            try { descriptor.close() } finally { if (opened) recognizer.close() }
        }
    }

    private companion object {
        const val POINTS = 72f
        const val WORDS_SECONDS = 30L
        const val WORDS_DPI = 200f
        const val VIEW_DPI = 300f
        const val MOST_PIXELS = 2600f
    }
}
