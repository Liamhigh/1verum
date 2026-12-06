package com.verumomnis.forensic

import com.verumomnis.forensic.model.BundleDocumentProvenance
import com.verumomnis.forensic.model.LinkedDocumentRecord
import com.verumomnis.forensic.work.ReportProvenance
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

class ReportProvenanceBundleTest {
    @Test
    fun reportMapsBundlePagesToOriginalFilesAndHashes() {
        val sourceHash = "a".repeat(128)
        val bundleHash = "b".repeat(128)
        val link = LinkedDocumentRecord(
            id = "bundle-link",
            sourceName = "agreement_bundle.pdf",
            sourceSha512 = bundleHash,
            createdAt = "2026-12-06T12:00:00Z",
            sourcePath = "evidence/raw/pdf_source_$bundleHash.pdf",
            forensicRequested = true,
            bundleSources = listOf(
                BundleDocumentProvenance(
                    fileName = "first.pdf",
                    sha512 = sourceHash,
                    pageCount = 2,
                    firstBundlePage = 1,
                    lastBundlePage = 2
                )
            )
        )

        val lines = ReportProvenance.lines(
            link = link,
            analysedSha512 = bundleHash,
            reportTime = Instant.parse("2026-12-06T12:01:00Z")
        ).joinToString("\n")

        assertTrue(lines.contains("Analysed bundle SHA-512: $bundleHash"))
        assertTrue(lines.contains("Finding page numbers refer to the merged bundle"))
        assertTrue(lines.contains("Bundle pages 1–2 map to first.pdf pages 1–2"))
        assertTrue(lines.contains("source SHA-512: $sourceHash"))
        assertTrue(lines.contains("Original component seals and signatures"))
    }
}
