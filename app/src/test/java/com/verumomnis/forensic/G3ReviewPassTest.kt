package com.verumomnis.forensic

import com.verumomnis.forensic.crypto.Sha512
import com.verumomnis.forensic.engine.AudioBrain
import com.verumomnis.forensic.engine.EvidenceDocument
import com.verumomnis.forensic.engine.ForensicService
import com.verumomnis.forensic.engine.G3ReviewPass
import com.verumomnis.forensic.engine.ai.*
import com.verumomnis.forensic.llm.Gemma3Runtime
import com.verumomnis.forensic.llm.Gemma3RuntimeProvider
import com.verumomnis.forensic.llm.UnavailableGemma3Runtime
import com.verumomnis.forensic.model.PageExtraction
import com.verumomnis.forensic.model.PageReadStatus
import com.verumomnis.forensic.model.PdfExtractionCoverage
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import java.nio.charset.MalformedInputException
import java.time.Instant

class G3ReviewPassTest {

    private val now = Instant.parse("2026-12-21T00:00:00Z")
    private val constitutionText = "Test Constitution: sealed evidence before narrative."
    private val constitution = ConstitutionSnapshot("test", constitutionText, Sha512.hash(constitutionText))
    private val oldRuntime = Gemma3RuntimeProvider.runtime

    @After fun restoreRuntime() { Gemma3RuntimeProvider.runtime = oldRuntime }

    private fun fakeRuntime() = object : Gemma3Runtime {
        override val modelName = "Gemma 3 test"
        var calls = 0
        override fun isAvailable() = true
        override fun generate(prompt: String, maxTokens: Int): String {
            calls++
            return """{"candidates":[]}"""
        }
    }

    private fun doc(text: String = "sealed evidence"): EvidenceDocument {
        val bytes = text.toByteArray()
        return EvidenceDocument("DOC001", "a.txt", "text", text, Sha512.hash(bytes), originalBytes = bytes)
    }

    private fun findings() = ForensicService.scan(listOf(doc()), now).findings

    @Test
    fun review_runsFifthEditionProtocolWithConstitutionBeforeSource() {
        val runtime = fakeRuntime()
        Gemma3RuntimeProvider.runtime = runtime
        val outcome = G3ReviewPass.review(listOf(doc()), findings(), now, constitution = constitution)
        assertNotNull(outcome.constitutionalResult)
        assertEquals("ENGINE-ACCEPTED — CONSTITUTIONAL REVIEW PENDING", outcome.status)
        assertEquals(7, outcome.constitutionalResult!!.release.checks.size)
        assertTrue(runtime.calls > 0)
    }

    @Test
    fun missingModel_returnsNoAiModelWithoutFakeSuccess() {
        Gemma3RuntimeProvider.runtime = UnavailableGemma3Runtime
        val outcome = G3ReviewPass.review(listOf(doc()), findings(), now, constitution = constitution)
        assertEquals("NO_AI_MODEL", outcome.status)
        assertNull(outcome.constitutionalResult)
    }

    @Test
    fun missingOrWrongConstitution_returnsExplicitStatus() {
        Gemma3RuntimeProvider.runtime = fakeRuntime()
        val missing = G3ReviewPass.review(listOf(doc()), findings(), now)
        assertEquals("CONSTITUTION_V8_UNAVAILABLE", missing.status)
        val wrong = G3ReviewPass.review(listOf(doc()), findings(), now,
            constitution = constitution.copy(sha512 = "0".repeat(128)))
        assertEquals("CONSTITUTION_V8_HASH_MISMATCH", wrong.status)
    }

    @Test
    fun alteredOriginalBytes_neverReachTheModel() {
        val runtime = fakeRuntime()
        Gemma3RuntimeProvider.runtime = runtime
        val altered = doc().copy(originalBytes = byteArrayOf(1, 2, 3))
        val outcome = G3ReviewPass.review(listOf(altered), findings(), now, constitution = constitution)
        assertEquals("ORIGINAL_BYTES_HASH_MISMATCH:DOC001", outcome.status)
        assertEquals(0, runtime.calls)
    }

    @Test
    fun missingOriginalBytes_neverFallsBackToVaultedExtractedText() {
        val runtime = fakeRuntime()
        Gemma3RuntimeProvider.runtime = runtime
        val original = doc().copy(originalBytes = null)
        val outcome = G3ReviewPass.review(
            listOf(original), findings(), now, constitution = constitution,
            originalBytes = { null }, allowTextByteFallback = false
        )
        assertEquals("ORIGINAL_BYTES_UNAVAILABLE:DOC001", outcome.status)
        assertEquals(0, runtime.calls)
    }

    @Test
    fun directCallerTextFallback_requiresExactByteEqualityNotMerelyMatchingHash() {
        val runtime = fakeRuntime()
        Gemma3RuntimeProvider.runtime = runtime
        val source = "preview text"
        val bytes = source.toByteArray()
        val original = EvidenceDocument(
            "DOC001", "preview.txt", "text", "different preview", Sha512.hash(bytes), originalBytes = null
        )
        val outcome = G3ReviewPass.review(
            listOf(original), findings(), now, constitution = constitution,
            originalBytes = { null }, allowTextByteFallback = true
        )
        assertEquals("SEALED_PAGE_BINDING_FAILED:DOC001", outcome.status)
        assertEquals(0, runtime.calls)
    }

    @Test
    fun nonTextOriginalDecodingFailure_isExplicitNotModelReadableEvidence() {
        val runtime = fakeRuntime()
        Gemma3RuntimeProvider.runtime = runtime
        val bytes = byteArrayOf(0xC3.toByte(), 0x28)
        val original = EvidenceDocument(
            "DOC001", "invalid.txt", "text", "", Sha512.hash(bytes), originalBytes = bytes
        )
        val outcome = G3ReviewPass.review(listOf(original), findings(), now, constitution = constitution)
        assertEquals("SEALED_PAGE_BINDING_FAILED:DOC001", outcome.status)
        assertEquals(0, runtime.calls)
    }

    @Test
    fun nonTextOriginalReEncodingMismatch_isExplicitNotModelReadableEvidence() {
        val runtime = fakeRuntime()
        Gemma3RuntimeProvider.runtime = runtime
        val bytes = byteArrayOf(0xA0.toByte())
        val original = EvidenceDocument(
            "DOC001", "noncanonical.txt", "text", "\u00A0", Sha512.hash(bytes), originalBytes = bytes
        )
        val outcome = G3ReviewPass.review(listOf(original), findings(), now, constitution = constitution)
        assertEquals("SEALED_PAGE_BINDING_FAILED:DOC001", outcome.status)
        assertEquals(0, runtime.calls)
    }

    @Test
    fun originalReadFailure_isExplicitAndNeverFallsBackToExtractedText() {
        val runtime = fakeRuntime()
        Gemma3RuntimeProvider.runtime = runtime
        val original = doc().copy(originalBytes = null)
        val outcome = G3ReviewPass.review(
            listOf(original), findings(), now, constitution = constitution,
            originalBytes = { throw IllegalStateException("GCM authentication failed") }
        )
        assertEquals(
            "ORIGINAL_BYTES_READ_FAILED:DOC001:GCM authentication failed",
            outcome.status
        )
        assertEquals(0, runtime.calls)
    }

    @Test
    fun emptyOriginalPlainText_isDisclosedWithoutThrowingOrCallingModel() {
        val runtime = fakeRuntime()
        Gemma3RuntimeProvider.runtime = runtime
        val original = doc("")
        val outcome = G3ReviewPass.review(listOf(original), findings(), now, constitution = constitution)
        assertEquals("ORIGINAL_BYTES_UNAVAILABLE:DOC001", outcome.status)
        assertEquals(0, runtime.calls)
    }

    @Test
    fun duplicateSealedDocumentId_isExplicitAndNeverReachesTheModel() {
        val runtime = fakeRuntime()
        Gemma3RuntimeProvider.runtime = runtime
        val original = doc()
        val outcome = G3ReviewPass.review(
            listOf(original, original.copy(text = "other", originalBytes = "other".toByteArray())),
            findings(), now, constitution = constitution
        )
        assertEquals("DUPLICATE_SEALED_DOCUMENT_ID:DOC001", outcome.status)
        assertEquals(0, runtime.calls)
    }

    @Test
    fun missingPdfPageBinding_neverReachesTheModel() {
        val runtime = fakeRuntime()
        Gemma3RuntimeProvider.runtime = runtime
        val bytes = "%PDF-1.4 synthetic".toByteArray()
        val pdf = EvidenceDocument(
            "DOC001", "a.pdf", "pdf", "preview text", Sha512.hash(bytes), originalBytes = bytes,
            extractionCoverage = PdfExtractionCoverage(
                totalPages = 1,
                pages = listOf(PageExtraction(1, PageReadStatus.TEXT_LAYER, "embedded_text", extractedText = "preview text"))
            )
        )
        val outcome = G3ReviewPass.review(listOf(pdf), findings(), now, constitution = constitution)
        assertEquals("SEALED_PAGE_BINDING_FAILED:DOC001", outcome.status)
        assertEquals(0, runtime.calls)
    }

    @Test
    fun persistedPdfCoverage_bindsEachPageTextHashAndAllowsExtraction() {
        val runtime = fakeRuntime()
        Gemma3RuntimeProvider.runtime = runtime
        val bytes = "%PDF-1.4 synthetic".toByteArray()
        val pages = listOf(
            PageExtraction(1, PageReadStatus.TEXT_LAYER, "embedded_text", extractedText = "first"),
            PageExtraction(2, PageReadStatus.OCR, "ocr", extractedText = "second", ocrAttempted = true)
        )
        val coverage = PdfExtractionCoverage(totalPages = 2, pages = pages)
        val pdf = EvidenceDocument(
            "DOC001", "a.pdf", "pdf", pages.joinToString("\n") { it.extractedText.orEmpty() },
            Sha512.hash(bytes), originalBytes = bytes, extractionCoverage = coverage
        )
        val outcome = G3ReviewPass.review(
            listOf(pdf), findings(), now, constitution = constitution,
            coverageBinding = { doc ->
                com.verumomnis.forensic.model.DocumentExtractionCoverage(
                    "DOC001", doc.fileName, doc.sha512, coverage,
                    pageTextSha512 = mapOf(1 to Sha512.hash("first"), 2 to Sha512.hash("second"))
                )
            }
        )
        assertNotNull(outcome.constitutionalResult)
        assertEquals(
            mapOf("DOC001:1" to Sha512.hash("first"), "DOC001:2" to Sha512.hash("second")),
            outcome.constitutionalResult!!.manifest.pageTextSha512
        )
        assertTrue(runtime.calls > 0)
    }

    @Test
    fun callerCoverageWithSamePagesButNoIndependentRecord_isRejected() {
        val runtime = fakeRuntime()
        Gemma3RuntimeProvider.runtime = runtime
        val bytes = "%PDF-1.4 synthetic".toByteArray()
        val coverage = PdfExtractionCoverage(
            totalPages = 1,
            pages = listOf(PageExtraction(1, PageReadStatus.TEXT_LAYER, "embedded_text", extractedText = "caller"))
        )
        val pdf = EvidenceDocument(
            "DOC001", "a.pdf", "pdf", "caller", Sha512.hash(bytes),
            originalBytes = bytes, extractionCoverage = coverage
        )
        val outcome = G3ReviewPass.review(listOf(pdf), findings(), now, constitution = constitution)
        assertEquals("SEALED_PAGE_BINDING_FAILED:DOC001", outcome.status)
        assertEquals(0, runtime.calls)
    }

    @Test
    fun coverageMismatchBetweenIngestionAndScan_isRejected() {
        val runtime = fakeRuntime()
        Gemma3RuntimeProvider.runtime = runtime
        val bytes = "%PDF-1.4 synthetic".toByteArray()
        val persistedCoverage = PdfExtractionCoverage(
            totalPages = 1,
            pages = listOf(PageExtraction(1, PageReadStatus.TEXT_LAYER, "embedded_text", extractedText = "original"))
        )
        val scanCoverage = PdfExtractionCoverage(
            totalPages = 1,
            pages = listOf(PageExtraction(1, PageReadStatus.TEXT_LAYER, "embedded_text", extractedText = "changed"))
        )
        val pdf = EvidenceDocument(
            "DOC001", "a.pdf", "pdf", "changed", Sha512.hash(bytes),
            originalBytes = bytes, extractionCoverage = scanCoverage
        )
        val outcome = G3ReviewPass.review(
            listOf(pdf), findings(), now, constitution = constitution,
            coverageBinding = { doc ->
                com.verumomnis.forensic.model.DocumentExtractionCoverage(
                    "", doc.fileName, doc.sha512, persistedCoverage,
                    pageTextSha512 = mapOf(1 to Sha512.hash("original"))
                )
            }
        )
        assertEquals("SEALED_PAGE_BINDING_FAILED:DOC001", outcome.status)
        assertEquals(0, runtime.calls)
    }

    @Test
    fun mismatchedPersistedPageTextHash_isRejected() {
        val runtime = fakeRuntime()
        Gemma3RuntimeProvider.runtime = runtime
        val bytes = "%PDF-1.4 synthetic".toByteArray()
        val coverage = PdfExtractionCoverage(
            totalPages = 1,
            pages = listOf(PageExtraction(1, PageReadStatus.TEXT_LAYER, "embedded_text", extractedText = "first"))
        )
        val pdf = EvidenceDocument(
            "DOC001", "a.pdf", "pdf", "first", Sha512.hash(bytes),
            originalBytes = bytes, extractionCoverage = coverage
        )
        val outcome = G3ReviewPass.review(
            listOf(pdf), findings(), now, constitution = constitution,
            coverageBinding = { doc ->
                com.verumomnis.forensic.model.DocumentExtractionCoverage(
                    "DOC001", doc.fileName, doc.sha512, coverage,
                    pageTextSha512 = mapOf(1 to Sha512.hash("different"))
                )
            }
        )
        assertEquals("SEALED_PAGE_BINDING_FAILED:DOC001", outcome.status)
        assertEquals(0, runtime.calls)
    }

    @Test
    fun noContradictions_retainsSealedCoverageAndSevenReleaseChecks() {
        val runtime = fakeRuntime()
        Gemma3RuntimeProvider.runtime = runtime
        val result = G3ReviewPass.review(
            listOf(doc("neutral text")), findings(), now, constitution = constitution
        ).constitutionalResult!!
        assertTrue(result.manifest.findings.isEmpty())
        assertTrue(result.manifest.coverageWarnings.isEmpty())
        assertEquals(7, result.release.checks.size)
        assertFalse(result.release.authorized)
    }
}
