package com.verumomnis.forensic

import com.verumomnis.forensic.engine.*
import com.verumomnis.forensic.model.PdfExtractionCoverage
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.time.Instant

/** Replays phone-exported text, not independent PDF extraction or OCR validation. */
class CachedBundleEvidenceReplayTest {
    @Test fun latestPhoneTextPreservesAnchorsWithoutRepeatingKnownFalsePairs() {
        val path = System.getenv("VERUM_REPORTED_BUNDLE")
        assumeTrue(path != null)
        val json = Json { ignoreUnknownKeys = true }
        val report = json.parseToJsonElement(File(requireNotNull(path)).readText()).jsonObject
        val record = report.getValue("extractionCoverage").jsonArray.single().jsonObject
        val coverage = json.decodeFromJsonElement<PdfExtractionCoverage>(record.getValue("coverage"))
        assertEquals(639, coverage.totalPages)
        val doc = EvidenceDocument(
            "DOC001", "reported-bundle.pdf", "pdf",
            coverage.pages.joinToString("\n\n") { it.extractedText.orEmpty() },
            record.getValue("sha512").jsonPrimitive.content, extractionCoverage = coverage
        )
        val findings = ForensicService.scan(listOf(doc), Instant.parse("2026-12-06T16:10:02Z")).findings
        val output = File(System.getProperty("user.dir"), "../generated-artifacts/forensic-review").canonicalFile
        output.mkdirs()
        File(output, "reported-639-page-replay.json").writeText(Json.encodeToString(findings))
        File(output, "reported-639-page-summary.txt").writeText(buildString {
            appendLine("INPUT=phone-exported page text; original merged PDF and phone OCR not revalidated")
            appendLine("candidates=${findings.contradictions.size}")
            appendLine("contract_observations=${findings.contractEvidence.size}")
            findings.contradictions.forEach {
                appendLine("${it.contradictionId}:${it.engineType}:${it.claimA.page}/${it.claimB.page}")
                appendLine("A: ${it.claimA.text}")
                appendLine("B: ${it.claimB.text}")
            }
        })
        assertFalse(findings.contradictions.any {
            it.claimA.text.contains("If goodwill had no value", true) ||
                it.claimB.text.contains("If goodwill had no value", true) ||
                setOf(it.claimA.page, it.claimB.page) == setOf(52, 112) ||
                setOf(it.claimA.page, it.claimB.page) == setOf(111, 326)
        })
        assertTrue(findings.contractEvidence.any { it.source.page == 50 })
        assertTrue(findings.contractEvidence.any {
            it.source.page == 376 && it.label == "Consensual holding-over account"
        })
        assertTrue(findings.contractEvidence.any {
            it.source.page == 639 && it.label == "Fee obligation" &&
                it.source.text.contains("investment", ignoreCase = true)
        })
        assertTrue(findings.contractEvidence.all { it.source.sha512 == doc.sha512 })
    }
}
