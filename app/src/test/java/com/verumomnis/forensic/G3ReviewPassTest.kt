package com.verumomnis.forensic

import com.verumomnis.forensic.crypto.Sha512
import com.verumomnis.forensic.engine.EvidenceDocument
import com.verumomnis.forensic.engine.G3ReviewPass
import com.verumomnis.forensic.engine.ai.ConstitutionSnapshot
import com.verumomnis.forensic.llm.Gemma3Runtime
import com.verumomnis.forensic.llm.UnavailableGemma3Runtime
import com.verumomnis.forensic.model.DocumentExtractionCoverage
import com.verumomnis.forensic.model.ForensicFindings
import com.verumomnis.forensic.model.JurisdictionSource
import com.verumomnis.forensic.model.PageExtraction
import com.verumomnis.forensic.model.PageReadStatus
import com.verumomnis.forensic.model.PdfExtractionCoverage
import org.junit.Assert.*
import org.junit.Test
import java.time.Instant

class G3ReviewPassTest {
    private val now = Instant.parse("2026-12-21T00:00:00Z")
    private val constitutionText = "Constitution before sealed evidence."
    private val constitution = ConstitutionSnapshot("test", constitutionText, Sha512.hash(constitutionText))

    private fun findings() = ForensicFindings(
        documentsAnalyzed = 1,
        evidenceAtoms = emptyList(), contradictions = emptyList(), timeline = emptyList(),
        legalMappings = emptyList(), jurisdiction = "ZA-KZN",
        jurisdictionSource = JurisdictionSource(jurisdiction = "ZA-KZN"), brainVerdicts = emptyMap()
    )

    private fun doc(fileName: String, text: String, original: ByteArray? = text.toByteArray()) = EvidenceDocument(
        evidenceId = "DOC001", fileName = fileName,
        type = if (fileName.endsWith(".pdf")) "pdf" else "document",
        text = text, sha512 = Sha512.hash(original ?: text.toByteArray()), originalBytes = original,
        extractionCoverage = if (fileName.endsWith(".pdf")) PdfExtractionCoverage(
            totalPages = 1,
            pages = listOf(PageExtraction(1, PageReadStatus.TEXT_LAYER, "embedded_text", extractedText = text))
        ) else null
    )

    private fun binding(document: EvidenceDocument): DocumentExtractionCoverage {
        val coverage = requireNotNull(document.extractionCoverage)
        return DocumentExtractionCoverage(
            evidenceId = document.evidenceId,
            fileName = document.fileName,
            sha512 = document.sha512,
            coverage = coverage,
            pageTextSha512 = coverage.pages.associate { page ->
                page.page to Sha512.hash(page.extractedText.orEmpty())
            }
        )
    }

    private class FakeRuntime(private val response: String = """{"candidates":[]}""") : Gemma3Runtime {
        override val modelName = "shared-test-model"
        var calls = 0
        override fun isAvailable() = true
        override fun generate(prompt: String, maxTokens: Int): String {
            calls++
            return response
        }
    }

    @Test
    fun unavailableRuntime_isExplicitNoOp() {
        val outcome = G3ReviewPass.review(
            listOf(doc("a.pdf", "some text")), findings(), now,
            runtime = UnavailableGemma3Runtime, constitution = constitution
        )
        assertEquals("NO_AI_MODEL", outcome.status)
        assertNull(outcome.constitutionalResult)
        assertTrue(outcome.candidateRecords.isEmpty())
    }

    @Test
    fun constitutionHashMismatch_returnsDisclosedStatusWithoutModelOrCrash() {
        val runtime = FakeRuntime()
        val outcome = G3ReviewPass.review(
            listOf(doc("a.txt", "valid sealed text")), findings(), now,
            runtime = runtime, constitution = constitution.copy(sha512 = "0".repeat(128))
        )
        assertEquals("CONSTITUTION_V8_HASH_MISMATCH", outcome.status)
        assertNull(outcome.constitutionalResult)
        assertEquals(0, runtime.calls)
    }

    @Test
    fun duplicateDocumentIds_returnDisclosedStatusWithoutModelOrCrash() {
        val runtime = FakeRuntime()
        val outcome = G3ReviewPass.review(
            listOf(doc("a.txt", "first"), doc("b.txt", "second")), findings(), now,
            runtime = runtime, constitution = constitution
        )
        assertEquals("DUPLICATE_SEALED_DOCUMENT_ID:DOC001", outcome.status)
        assertNull(outcome.constitutionalResult)
        assertEquals(0, runtime.calls)
    }

    @Test
    fun plainTextExactBytes_reachStrictModel() {
        val runtime = FakeRuntime()
        val outcome = G3ReviewPass.review(
            listOf(doc("a.txt", "Alice says A. Bob says B.")), findings(), now,
            runtime = runtime, constitution = constitution
        )
        assertNotNull(outcome.constitutionalResult)
        assertEquals(1, runtime.calls)
        assertEquals(outcome.constitutionalResult!!.status, outcome.status)
        assertEquals("ENGINE-ACCEPTED — CONSTITUTIONAL REVIEW PENDING", outcome.status)
    }

    @Test
    fun emptyPlainTextOriginal_returnsDisclosedStatusWithoutModelOrCrash() {
        val runtime = FakeRuntime()
        val outcome = G3ReviewPass.review(
            listOf(doc("empty.txt", "", original = ByteArray(0))), findings(), now,
            runtime = runtime, constitution = constitution
        )
        assertEquals("ORIGINAL_BYTES_UNAVAILABLE:DOC001", outcome.status)
        assertNull(outcome.constitutionalResult)
        assertEquals(0, runtime.calls)
    }

    @Test
    fun plainTextDifferentFromSealedBytes_neverReachesModel() {
        val runtime = FakeRuntime()
        val document = doc("a.txt", "altered extracted text", "original sealed text".toByteArray())
        val outcome = G3ReviewPass.review(
            listOf(document), findings(), now, runtime = runtime, constitution = constitution
        )
        assertEquals("SEALED_PAGE_BINDING_FAILED:DOC001", outcome.status)
        assertEquals(0, runtime.calls)
    }

    @Test
    fun pdfDeclaringMorePagesThanSupplied_neverReachesModel() {
        val runtime = FakeRuntime()
        val document = doc("a.pdf", "page one")
        val incomplete = document.copy(
            extractionCoverage = document.extractionCoverage!!.copy(totalPages = 2)
        )
        val outcome = G3ReviewPass.review(
            listOf(incomplete), findings(), now, runtime = runtime, constitution = constitution
        )
        assertEquals("SEALED_PAGE_BINDING_FAILED:DOC001", outcome.status)
        assertEquals(0, runtime.calls)
    }

    @Test
    fun pdfRequiresOneBasedCompletePageSequence() {
        val runtime = FakeRuntime()
        val document = doc("a.pdf", "page two")
        val wrongPage = document.copy(
            extractionCoverage = document.extractionCoverage!!.copy(
                pages = listOf(PageExtraction(2, PageReadStatus.TEXT_LAYER, "embedded_text", extractedText = "page two"))
            )
        )
        val outcome = G3ReviewPass.review(
            listOf(wrongPage), findings(), now, runtime = runtime, constitution = constitution
        )
        assertEquals("SEALED_PAGE_BINDING_FAILED:DOC001", outcome.status)
        assertEquals(0, runtime.calls)
    }

    @Test
    fun validPdfPageMap_preservesOriginalPageAndHashBinding() {
        val runtime = FakeRuntime()
        val outcome = G3ReviewPass.review(
            listOf(doc("a.pdf", "page one")), findings(), now,
            runtime = runtime, constitution = constitution,
            coverageBinding = { binding(it) }
        )
        assertNotNull(outcome.constitutionalResult)
        assertEquals(1, runtime.calls)
        val manifest = outcome.constitutionalResult!!.manifest
        assertEquals(Sha512.hash("page one"), manifest.pageTextSha512["DOC001:1"])
        assertEquals(Sha512.hash("page one".toByteArray()), manifest.sourceDocumentSha512["DOC001"])
    }

    @Test
    fun blankIngestionEvidenceId_withExactSourceAndCoverageBinding_reachesModel() {
        val runtime = FakeRuntime()
        val document = doc("a.pdf", "page one")
        val ingestionBinding = binding(document).copy(evidenceId = "")
        val outcome = G3ReviewPass.review(
            listOf(document), findings(), now,
            runtime = runtime, constitution = constitution,
            coverageBinding = { ingestionBinding }
        )
        assertNotNull(outcome.constitutionalResult)
        assertEquals(1, runtime.calls)
    }

    @Test
    fun vaultRequiredTextDocument_cannotFallBackToReencodedText() {
        val runtime = FakeRuntime()
        val document = doc("a.txt", "vaulted text", original = null)
        val outcome = G3ReviewPass.review(
            listOf(document), findings(), now,
            runtime = runtime, constitution = constitution,
            originalBytes = { null }, allowTextByteFallback = false
        )
        assertEquals("ORIGINAL_BYTES_UNAVAILABLE:DOC001", outcome.status)
        assertEquals(0, runtime.calls)
    }

    @Test
    fun vaultedOriginalIntegrityFailure_isDisclosedNotTreatedAsCacheMiss() {
        val runtime = FakeRuntime()
        val outcome = G3ReviewPass.review(
            listOf(doc("a.txt", "vaulted text")), findings(), now,
            runtime = runtime, constitution = constitution,
            originalBytes = { throw IllegalStateException("Evidence integrity check failed") },
            allowTextByteFallback = false
        )
        assertTrue(outcome.status.startsWith("ORIGINAL_BYTES_READ_FAILED:DOC001"))
        assertTrue(outcome.status.contains("integrity check failed"))
        assertEquals(0, runtime.calls)
    }

    @Test
    fun pdfWithoutIndependentPageBinding_neverReachesModel() {
        val runtime = FakeRuntime()
        val outcome = G3ReviewPass.review(
            listOf(doc("a.pdf", "page one")), findings(), now,
            runtime = runtime, constitution = constitution
        )
        assertEquals("SEALED_PAGE_BINDING_FAILED:DOC001", outcome.status)
        assertEquals(0, runtime.calls)
    }

    @Test
    fun pdfCoverageFromAnotherSource_neverReachesModel() {
        val runtime = FakeRuntime()
        val document = doc("a.pdf", "text from PDF B")
        val wrongBinding = binding(document).copy(sha512 = "0".repeat(128))
        val outcome = G3ReviewPass.review(
            listOf(document), findings(), now,
            runtime = runtime, constitution = constitution,
            coverageBinding = { wrongBinding }
        )
        assertEquals("SEALED_PAGE_BINDING_FAILED:DOC001", outcome.status)
        assertEquals(0, runtime.calls)
    }

    @Test
    fun malformedModelOutput_isLedgeredNotSilentlyDropped() {
        val runtime = FakeRuntime("I could not return JSON")
        val outcome = G3ReviewPass.review(
            listOf(doc("a.txt", "source")), findings(), now,
            runtime = runtime, constitution = constitution
        )
        val result = outcome.constitutionalResult!!
        assertEquals(1, result.manifest.rejections.size)
        assertEquals("MODEL_EXTRACTION", result.manifest.rejections.single().stage)
        assertTrue(result.manifest.coverageWarnings.single().contains("STRICT_JSON_REJECTION"))
    }
}
