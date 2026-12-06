package com.verumomnis.forensic.pdf

import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.verumomnis.forensic.crypto.Sha512
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class PdfBundleBuilderTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private lateinit var directory: File

    @Before
    fun setUp() {
        PDFBoxResourceLoader.init(app)
        directory = File(app.cacheDir, "pdf-bundle-test-${UUID.randomUUID()}").apply { mkdirs() }
    }

    @After
    fun tearDown() {
        directory.deleteRecursively()
    }

    @Test
    fun mergesSelectedPdfsInOrderAndMapsTheirBundlePages() {
        val first = pdf("first.pdf", 2)
        val second = pdf("second.pdf", 3)

        val result = PdfBundleBuilder.build(
            listOf(PdfBundleInput("first.pdf", first), PdfBundleInput("second.pdf", second)),
            directory
        )

        assertEquals(5, result.pageCount)
        assertEquals(
            listOf(1 to 2, 3 to 5),
            result.components.map { it.firstBundlePage to it.lastBundlePage }
        )
        assertEquals(Sha512.hash(first), result.components[0].sha512)
        assertEquals(Sha512.hash(second), result.components[1].sha512)
        PDDocument.load(result.bytes).use { assertEquals(5, it.numberOfPages) }
        assertTrue(first.isFile && second.isFile)
    }

    @Test
    fun rejectsOpenTimestampsProofEvenWhenNamedPdf() {
        val sidecarNamedPdf = File(directory, "sealed-proof.pdf").apply {
            writeBytes(byteArrayOf(0, 79, 112, 101, 110, 84, 105, 109, 101, 115, 116, 97, 109, 112))
        }

        val failure = runCatching {
            PdfBundleBuilder.build(listOf(PdfBundleInput(sidecarNamedPdf.name, sidecarNamedPdf)), directory)
        }.exceptionOrNull()

        assertTrue(failure is IllegalArgumentException)
        assertTrue(failure?.message.orEmpty().contains("not a PDF"))
        assertFalse(PdfBundleBuilder.hasPdfHeader(sidecarNamedPdf.readBytes()))
    }

    private fun pdf(name: String, pages: Int): File {
        val file = File(directory, name)
        PDDocument().use { document ->
            repeat(pages) { document.addPage(PDPage()) }
            document.save(file)
        }
        return file
    }
}
