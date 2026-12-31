package com.verumomnis.forensic

import com.verumomnis.forensic.crypto.Sha512
import com.verumomnis.forensic.engine.EvidenceDocument
import com.verumomnis.forensic.engine.ai.ConstitutionSnapshot
import com.verumomnis.forensic.engine.ForensicService
import com.verumomnis.forensic.llm.Gemma3Runtime
import com.verumomnis.forensic.llm.Gemma3RuntimeProvider
import com.verumomnis.forensic.model.PageExtraction
import com.verumomnis.forensic.model.PageReadStatus
import com.verumomnis.forensic.model.PdfExtractionCoverage
import com.verumomnis.forensic.vault.EvidenceVault
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File
import java.time.Instant
import javax.crypto.spec.SecretKeySpec

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class ForensicServiceProvenanceTest {
    private val oldRuntime = Gemma3RuntimeProvider.runtime
    private val now = Instant.parse("2026-12-21T00:00:00Z")
    private val constitutionText = "Test Constitution: sealed evidence before narrative."
    private val constitution = ConstitutionSnapshot("test", constitutionText, Sha512.hash(constitutionText))
    private val key = SecretKeySpec(ByteArray(32) { 7 }, "AES")

    @After fun restoreRuntime() {
        Gemma3RuntimeProvider.runtime = oldRuntime
    }

    private fun vault(root: File) = EvidenceVault(root, masterKeyProvider = { key }).apply { initialize() }

    private fun document(text: String): EvidenceDocument {
        val bytes = text.toByteArray()
        return EvidenceDocument("DOC001", "reused.txt", "text", text, Sha512.hash(bytes), originalBytes = bytes)
    }

    @Test
    fun reusedIdAndFilename_preserveBothOriginalsAndSameSecondManifests() {
        val root = File(RuntimeEnvironment.getApplication().cacheDir, "provenance-${System.nanoTime()}")
        val vault = vault(root)
        Gemma3RuntimeProvider.runtime = object : Gemma3Runtime {
            override val modelName = "provenance-test"
            override fun isAvailable() = true
            override fun generate(prompt: String, maxTokens: Int) = """{"candidates":[]}"""
        }
        val firstDocument = document("first original")
        val secondDocument = document("second original")

        val first = ForensicService.scan(
            listOf(firstDocument), now = now, vault = vault, caseName = "Same", constitution = constitution
        )
        val firstCiphertext = File(vault.evidenceRaw, "original_${firstDocument.sha512}")
        val firstCiphertextHash = Sha512.hash(firstCiphertext)
        val second = ForensicService.scan(
            listOf(secondDocument), now = now, vault = vault, caseName = "Same", constitution = constitution
        )
        val repeated = ForensicService.scan(
            listOf(firstDocument), now = now, vault = vault, caseName = "Same", constitution = constitution
        )

        assertArrayEquals(firstDocument.originalBytes, vault.readEvidence("original_${firstDocument.sha512}"))
        assertArrayEquals(secondDocument.originalBytes, vault.readEvidence("original_${secondDocument.sha512}"))
        assertEquals(firstCiphertextHash, Sha512.hash(firstCiphertext))
        assertNotEquals(first.constitutionalAiJsonPath, second.constitutionalAiJsonPath)
        assertNotEquals(second.constitutionalAiJsonPath, repeated.constitutionalAiJsonPath)
        val paths = listOf(first, second, repeated).map { it.constitutionalAiJsonPath!! }
        assertTrue(paths.all { File(it).isFile })
        assertEquals(3, paths.toSet().size)
        assertNotEquals(File(paths[0]).readText(), File(paths[1]).readText())
        assertEquals(File(paths[0]).readText(), File(paths[2]).readText())
        assertEquals(3, vault.findings.listFiles { file -> file.name.startsWith("constitutional_ai_") }!!.size)
    }

    @Test
    fun blankCaseName_stillRetainsConstitutionalRunManifestAppendOnly() {
        val root = File(RuntimeEnvironment.getApplication().cacheDir, "uncased-manifest-${System.nanoTime()}")
        val vault = vault(root)
        Gemma3RuntimeProvider.runtime = object : Gemma3Runtime {
            override val modelName = "uncased-manifest-test"
            override fun isAvailable() = true
            override fun generate(prompt: String, maxTokens: Int) = """{"candidates":[]}"""
        }

        val first = ForensicService.scan(
            listOf(document("uncased original")), now = now, vault = vault, constitution = constitution
        )
        val second = ForensicService.scan(
            listOf(document("uncased original")), now = now, vault = vault, constitution = constitution
        )

        val firstPath = requireNotNull(first.constitutionalAiJsonPath)
        val secondPath = requireNotNull(second.constitutionalAiJsonPath)
        assertNotEquals(firstPath, secondPath)
        assertTrue(File(firstPath).isFile)
        assertTrue(File(secondPath).isFile)
        assertTrue(File(firstPath).name.startsWith("constitutional_ai_findings_uncased_"))
        assertEquals(2, vault.findings.listFiles { file ->
            file.name.startsWith("constitutional_ai_findings_uncased_")
        }!!.size)
    }

    @Test
    fun originalEncryptionFailure_withholdsAiInsteadOfSilentlyContinuing() {
        val root = File(RuntimeEnvironment.getApplication().cacheDir, "preservation-failure-${System.nanoTime()}")
        val vault = EvidenceVault(root, masterKeyProvider = { error("key unavailable") }).apply { initialize() }
        var calls = 0
        Gemma3RuntimeProvider.runtime = object : Gemma3Runtime {
            override val modelName = "must-not-run"
            override fun isAvailable() = true
            override fun generate(prompt: String, maxTokens: Int): String {
                calls++
                return """{"candidates":[]}"""
            }
        }
        val result = ForensicService.scan(
            listOf(document("must be preserved")), now = now, vault = vault,
            caseName = "Failure", constitution = constitution
        )
        assertTrue(result.constitutionalAiStatus.startsWith("ORIGINAL_PRESERVATION_FAILED:DOC001"))
        assertNull(result.constitutionalAiResult)
        assertEquals(0, calls)
    }

    @Test
    fun hashMismatchedInput_neverPoisonsContentAddressedVaultSlot() {
        val root = File(RuntimeEnvironment.getApplication().cacheDir, "hash-mismatch-${System.nanoTime()}")
        val vault = vault(root)
        var calls = 0
        Gemma3RuntimeProvider.runtime = object : Gemma3Runtime {
            override val modelName = "must-not-run"
            override fun isAvailable() = true
            override fun generate(prompt: String, maxTokens: Int): String {
                calls++
                return """{"candidates":[]}"""
            }
        }
        val valid = document("declared source")
        val mismatched = valid.copy(originalBytes = "different bytes".toByteArray())

        val result = ForensicService.scan(
            listOf(mismatched), now = now, vault = vault, caseName = "Mismatch", constitution = constitution
        )

        assertTrue(result.constitutionalAiStatus.startsWith("ORIGINAL_PRESERVATION_FAILED:DOC001"))
        assertFalse(vault.hasEvidence("original_${valid.sha512}"))
        assertFalse(vault.hasEvidence("original_${Sha512.hash("different bytes".toByteArray())}"))
        assertEquals(0, calls)
    }

    @Test
    fun blankIngestionIdPdf_bindsByOriginalHashAndExactCoverage() {
        val root = File(RuntimeEnvironment.getApplication().cacheDir, "pdf-binding-${System.nanoTime()}")
        val vault = vault(root)
        Gemma3RuntimeProvider.runtime = object : Gemma3Runtime {
            override val modelName = "pdf-binding-test"
            override fun isAvailable() = true
            override fun generate(prompt: String, maxTokens: Int) = """{"candidates":[]}"""
        }
        val bytes = "%PDF-1.4 synthetic sealed bytes".toByteArray()
        val hash = Sha512.hash(bytes)
        val coverage = PdfExtractionCoverage(
            totalPages = 1,
            pages = listOf(PageExtraction(
                1, PageReadStatus.TEXT_LAYER, "embedded_text", extractedText = "page one"
            ))
        )
        vault.storePdfExtraction("", "source.pdf", hash, coverage)
        val document = EvidenceDocument(
            "DOC001", "source.pdf", "pdf", "page one", hash,
            extractionCoverage = coverage, originalBytes = bytes
        )

        val result = ForensicService.scan(
            listOf(document), now = now, vault = vault, caseName = "PDF", constitution = constitution
        )

        assertNotNull(result.constitutionalAiResult)
        assertEquals(Sha512.hash("page one"), result.constitutionalAiResult!!.manifest.pageTextSha512["DOC001:1"])
    }

    @Test
    fun legacyPlainFilenameOriginal_isAuthenticatedAndMigratedToContentAddress() {
        val root = File(RuntimeEnvironment.getApplication().cacheDir, "legacy-original-${System.nanoTime()}")
        val vault = vault(root)
        Gemma3RuntimeProvider.runtime = object : Gemma3Runtime {
            override val modelName = "legacy-migration-test"
            override fun isAvailable() = true
            override fun generate(prompt: String, maxTokens: Int) = """{"candidates":[]}"""
        }
        val original = document("legacy plain filename").copy(originalBytes = null)
        vault.storeEvidence(original.fileName, "legacy plain filename".toByteArray())

        val result = ForensicService.scan(
            listOf(original), now = now, vault = vault, caseName = "Legacy", constitution = constitution
        )

        assertNotNull(result.constitutionalAiResult)
        assertArrayEquals(
            "legacy plain filename".toByteArray(),
            vault.readEvidence("original_${original.sha512}")
        )
    }

    @Test
    fun vaultlessScan_neverInvokesAiFromPreviewTextOrUnpreservedByteArray() {
        var calls = 0
        Gemma3RuntimeProvider.runtime = object : Gemma3Runtime {
            override val modelName = "must-not-run"
            override fun isAvailable() = true
            override fun generate(prompt: String, maxTokens: Int): String {
                calls++
                return """{"candidates":[]}"""
            }
        }
        val withBytes = document("preview text is not an authenticated original")
        listOf(withBytes, withBytes.copy(originalBytes = null)).forEach { document ->
            val result = ForensicService.scan(
                listOf(document), now = now, constitution = constitution
            )
            assertEquals("ORIGINAL_BYTES_UNAVAILABLE:DOC001", result.constitutionalAiStatus)
            assertNull(result.constitutionalAiResult)
        }
        assertEquals(0, calls)
    }

    @Test
    fun missingOrAlteredVaultOriginal_neverFallsBackToDocumentText() {
        listOf("missing", "altered").forEach { scenario ->
            val root = File(RuntimeEnvironment.getApplication().cacheDir, "$scenario-original-${System.nanoTime()}")
            val vault = vault(root)
            var calls = 0
            Gemma3RuntimeProvider.runtime = object : Gemma3Runtime {
                override val modelName = "must-not-run"
                override fun isAvailable() = true
                override fun generate(prompt: String, maxTokens: Int): String {
                    calls++
                    return """{"candidates":[]}"""
                }
            }
            val original = document("text fallback must not be used").copy(originalBytes = null)
            vault.storeEvidence(original.fileName, "text fallback must not be used".toByteArray())
            val stored = File(vault.evidenceRaw, original.fileName)
            if (scenario == "missing") assertTrue(stored.delete()) else stored.writeText("altered")

            val result = ForensicService.scan(
                listOf(original), now = now, vault = vault, caseName = scenario, constitution = constitution
            )

            assertTrue(result.constitutionalAiStatus.startsWith("ORIGINAL_PRESERVATION_FAILED:DOC001"))
            assertNull(result.constitutionalAiResult)
            assertEquals(0, calls)
        }
    }
}
