package com.verumomnis.forensic.pdf

import com.tom_roush.pdfbox.io.MemoryUsageSetting
import com.tom_roush.pdfbox.multipdf.PDFMergerUtility
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.verumomnis.forensic.crypto.Sha512
import java.io.File

data class PdfBundleInput(val fileName: String, val file: File)

data class PdfBundleComponent(
    val fileName: String,
    val sha512: String,
    val pageCount: Int,
    val firstBundlePage: Int,
    val lastBundlePage: Int
)

data class PdfBundleResult(
    val bytes: ByteArray,
    val pageCount: Int,
    val components: List<PdfBundleComponent>
)

/**
 * Builds one ordered PDF from selected source PDFs and records the exact page
 * offset of every source. Original files are not changed.
 */
object PdfBundleBuilder {
    private val pdfHeader = "%PDF-".toByteArray(Charsets.US_ASCII)

    fun hasPdfHeader(bytes: ByteArray): Boolean =
        bytes.size >= pdfHeader.size &&
            bytes.copyOfRange(0, pdfHeader.size).contentEquals(pdfHeader)

    fun build(inputs: List<PdfBundleInput>, tempDirectory: File): PdfBundleResult {
        require(inputs.isNotEmpty()) { "Select at least one PDF." }
        require(inputs.all { it.file.isFile && it.file.length() > 0L }) {
            "One or more selected PDF files could not be read."
        }
        require(inputs.map { it.file.canonicalPath }.distinct().size == inputs.size) {
            "The same PDF was selected more than once."
        }
        tempDirectory.mkdirs()

        val components = mutableListOf<PdfBundleComponent>()
        var nextPage = 1
        val hashes = mutableSetOf<String>()
        for (input in inputs) {
            require(hasPdfHeader(input.file)) {
                "${input.fileName} is not a PDF. Timestamp proofs and other sidecar files cannot be added as document pages."
            }
            val pageCount = PDDocument.load(
                input.file,
                MemoryUsageSetting.setupTempFileOnly().setTempDir(tempDirectory)
            ).use { document ->
                require(!document.isEncrypted) {
                    "${input.fileName} is password-protected. Unlock it before adding it to a bundle."
                }
                document.numberOfPages
            }
            require(pageCount > 0) { "${input.fileName} has no PDF pages." }
            val sha512 = Sha512.hash(input.file)
            require(hashes.add(sha512)) {
                "Two selected files contain identical PDF bytes. Remove the duplicate before creating the bundle."
            }
            components += PdfBundleComponent(
                fileName = input.fileName,
                sha512 = sha512,
                pageCount = pageCount,
                firstBundlePage = nextPage,
                lastBundlePage = nextPage + pageCount - 1
            )
            nextPage += pageCount
        }

        if (inputs.size == 1) {
            return PdfBundleResult(
                bytes = inputs.single().file.readBytes(),
                pageCount = components.single().pageCount,
                components = components
            )
        }

        val output = File.createTempFile("verum-pdf-bundle-", ".pdf", tempDirectory)
        try {
            val merger = PDFMergerUtility()
            inputs.forEach { merger.addSource(it.file) }
            merger.destinationFileName = output.absolutePath
            merger.mergeDocuments(
                MemoryUsageSetting.setupTempFileOnly().setTempDir(tempDirectory)
            )
            val bytes = output.readBytes()
            require(hasPdfHeader(bytes)) { "The merged bundle is not a valid PDF." }
            val mergedPageCount = PDDocument.load(
                output,
                MemoryUsageSetting.setupTempFileOnly().setTempDir(tempDirectory)
            ).use { it.numberOfPages }
            require(mergedPageCount == nextPage - 1) {
                "The merged bundle page count did not match its source documents."
            }
            return PdfBundleResult(bytes, mergedPageCount, components)
        } finally {
            output.delete()
        }
    }

    private fun hasPdfHeader(file: File): Boolean =
        file.inputStream().use { input ->
            val header = ByteArray(pdfHeader.size)
            var offset = 0
            while (offset < header.size) {
                val read = input.read(header, offset, header.size - offset)
                if (read < 0) return@use false
                offset += read
            }
            header.contentEquals(pdfHeader)
        }

}
