package com.verumomnis.forensic

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import androidx.work.Data
import androidx.work.ListenableWorker
import androidx.work.WorkerFactory
import androidx.work.WorkerParameters
import androidx.work.testing.TestListenableWorkerBuilder
import androidx.work.testing.WorkManagerTestInitHelper
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import com.tom_roush.pdfbox.pdmodel.graphics.image.PDImageXObject
import com.tom_roush.pdfbox.text.PDFTextStripper
import com.verumomnis.forensic.crypto.Sha512
import com.verumomnis.forensic.engine.PdfExtractionResult
import com.verumomnis.forensic.engine.ai.ConstitutionalExtractionEngine
import com.verumomnis.forensic.identity.IdentityService
import com.verumomnis.forensic.identity.InMemoryIdentityKeyStore
import com.verumomnis.forensic.llm.Gemma3RuntimeProvider
import com.verumomnis.forensic.model.*
import com.verumomnis.forensic.pdf.ProtocolLayoutVerifier
import com.verumomnis.forensic.seal.SealV2IntegrityChecker
import com.verumomnis.forensic.vault.EvidenceVault
import com.verumomnis.forensic.work.ForensicReportWorker
import com.verumomnis.forensic.work.ReportWorkSnapshot
import androidx.work.OneTimeWorkRequestBuilder
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.ByteArrayOutputStream
import java.io.File
import java.time.Instant
import javax.crypto.spec.SecretKeySpec

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ProtocolReportWorkerIntegrationTest {
    private val quoteA = "Alice confirmed payment of R50,000 on 12 December 2026 for the supply agreement."
    private val quoteB = "Bob confirmed no payment of R50,000 was received for the supply agreement."

    @Before
    fun setUp() {
        PDFBoxResourceLoader.init(ApplicationProvider.getApplicationContext())
    }

    private fun buildSamplePdf(secondPage: List<String> = listOf(quoteB)): Triple<ByteArray, List<String>, Int> {
        val png = android.util.Base64.decode(
            "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mNk+M9QDwADhgGAWjR9awAAAABJRU5ErkJggg==",
            android.util.Base64.DEFAULT
        )
        val out = ByteArrayOutputStream()
        val pages = listOf(listOf(quoteA), secondPage)
        PDDocument().use { doc ->
            pages.forEachIndexed { idx, lines ->
                val page = PDPage(PDRectangle.A4)
                doc.addPage(page)
                PDPageContentStream(doc, page).use { cs ->
                    cs.beginText()
                    cs.setFont(PDType1Font.HELVETICA, 12f)
                    cs.newLineAtOffset(48f, 740f)
                    lines.forEach { cs.showText(it); cs.newLineAtOffset(0f, -40f) }
                    cs.endText()
                    if (idx == 1) {
                        val img = PDImageXObject.createFromByteArray(doc, png, "stamp")
                        cs.drawImage(img, 120f, 300f, 80f, 80f)
                    }
                }
            }
            doc.save(out)
        }
        return Triple(out.toByteArray(), pages.map { it.joinToString("\n") }, 2)
    }

    private fun workerWith(
        runtime: com.verumomnis.forensic.llm.Gemma3Runtime,
        aiLimitMillis: Long = com.verumomnis.forensic.work.ReportAiRun.LIMIT_MILLIS,
        phoneAiOn: Boolean = true,
        sourceReceipt: String? = null,
        openPages: (File) -> com.verumomnis.forensic.engine.PageSight = { error("the pages are not opened in this test") },
        secondPage: List<String> = listOf(quoteB)
    ): Pair<ForensicReportWorker, EvidenceVault> {
        val app = ApplicationProvider.getApplicationContext<Application>()
        com.verumomnis.forensic.core.SettingsRepository(app).phoneAiEnabled = phoneAiOn
        WorkManagerTestInitHelper.initializeTestWorkManager(app)
        Gemma3RuntimeProvider.runtime = runtime

        val root = File(app.filesDir, "protocol-worker-vault-${System.nanoTime()}")
        val masterKey = { SecretKeySpec(ByteArray(32) { 7 }, "AES") }
        val vault = EvidenceVault(root, masterKeyProvider = masterKey)
        val identity = IdentityService(app, InMemoryIdentityKeyStore())
        val (bytes, pageTexts, totalPages) = buildSamplePdf(secondPage)
        val sha512 = Sha512.hash(bytes)
        vault.initialize()
        File(vault.evidenceRaw, "pdf_source_$sha512.pdf").writeBytes(bytes)
        val linkId = "link-${System.nanoTime()}"
        vault.saveDocumentLink(
            LinkedDocumentRecord(
                id = linkId,
                sourceName = "Case Bundle.PDF",
                sourceSha512 = sha512,
                createdAt = Instant.now().toString(),
                sourcePath = "pdf_source_$sha512.pdf",
                forensicRequested = true,
                sourceAlreadySealed = true,
                sealId = "VO-SOURCE1234",
                timestampProofPath = sourceReceipt,
                timestampSubmission = sourceReceipt?.let { OtsStatus.PENDING }
            )
        )

        val coverage = PdfExtractionCoverage(
            totalPages = totalPages,
            pages = pageTexts.mapIndexed { i, t ->
                PageExtraction(i + 1, PageReadStatus.TEXT_LAYER, "embedded_text", t.length, t.length, extractedText = t)
            }
        )
        val input = Data.Builder()
            .putString(ForensicReportWorker.INPUT_SOURCE_SHA512, sha512)
            .putString(ForensicReportWorker.INPUT_SOURCE_NAME, "Case Bundle.PDF")
            .putString(ForensicReportWorker.INPUT_LINK_ID, linkId)
            .build()

        val offlineAnchor = com.verumomnis.forensic.model.OtsAnchorResult(
            status = OtsStatus.OFFLINE, sha512 = Sha512.hash("x"), sha256Digest = "", calendarUrls = emptyList(), submittedAt = Instant.now().toString(), message = "offline test"
        )
        val worker = TestListenableWorkerBuilder.from(app, ForensicReportWorker::class.java)
            .setInputData(input)
            .setWorkerFactory(object : WorkerFactory() {
                override fun createWorker(
                    appContext: android.content.Context,
                    workerClassName: String,
                    workerParameters: WorkerParameters
                ): ListenableWorker = ForensicReportWorker(
                    appContext, workerParameters,
                    vault = EvidenceVault(root, masterKeyProvider = masterKey),
                    identity = identity,
                    extractPdf = { _, _ -> PdfExtractionResult(pageTexts.joinToString("\n\n"), coverage) },
                    writeReport = { _, _ ->
                        val f = File(app.cacheDir, "legacy-intermediate-${System.nanoTime()}.pdf")
                        PDDocument().use { d ->
                            d.addPage(PDPage(PDRectangle.A4))
                            d.save(f)
                        }
                        f
                    },
                    anchorReport = { offlineAnchor },
                    ensureAiModel = {
                        assertTrue("the AI model is not looked for when it is turned off", phoneAiOn)
                        com.verumomnis.forensic.engine.llm.ModelProvisionOutcome(
                            false,
                            com.verumomnis.forensic.engine.llm.ModelProvisionStatus(
                                com.verumomnis.forensic.engine.llm.ModelProvisionStatus.State.SKIPPED, 0f,
                                "Test: native bridge unavailable; deterministic and structural checks run."
                            )
                        )
                    },
                    aiLimitMillis = aiLimitMillis,
                    openPages = openPages
                )
            }).build()
        return worker to vault
    }

    @Test
    fun withThePhonesAiTurnedOffTheEngineMakesTheReportAndSaysSo() = runBlocking {
        val (worker, _) = workerWith(com.verumomnis.forensic.llm.UnavailableGemma3Runtime, phoneAiOn = false)
        val result = worker.doWork()
        assertTrue("Worker failed: ${result.outputData.getString(ForensicReportWorker.OUTPUT_ERROR)}", result is androidx.work.ListenableWorker.Result.Success)
        assertEquals(ForensicReportWorker.NOTE_AI_OFF, result.outputData.getString(ForensicReportWorker.OUTPUT_AI_NOTE))
        val text = com.tom_roush.pdfbox.pdmodel.PDDocument.load(File(result.outputData.getString(ForensicReportWorker.OUTPUT_PDF_PATH)!!))
            .use { PDFTextStripper().getText(it) }.replace(Regex("\\s+"), " ")
        assertTrue(text, text.contains("none ran for this report (the AI on this phone is turned off)"))
        assertTrue(text, text.contains("No AI read this record for this report."))
        listOf("analysed by the AI model", "AI page coverage", "NO_AI_MODEL", "Paired comparison budget", "%EOF", "observed ()").forEach {
            assertFalse("$it: $text", text.contains(it))
        }
        assertTrue("the cover's labels are whole", text.contains("COMPONENT / SOURCE SEAL IDS OBSERVED") || text.contains("SEAL IDS OBSERVED"))
        assertTrue(text.contains("The verdict on any named person is reserved for the court."))
    }

    @Test
    fun aReportOnADocumentWithItsReceiptSaysItIsAnchoredOnEveryPage() = runBlocking {
        val (worker, vault) = workerWith(com.verumomnis.forensic.llm.UnavailableGemma3Runtime, phoneAiOn = false, sourceReceipt = "source.ots")
        val result = worker.doWork()
        assertTrue("Worker failed: ${result.outputData.getString(ForensicReportWorker.OUTPUT_ERROR)}", result is androidx.work.ListenableWorker.Result.Success)
        val report = File(result.outputData.getString(ForensicReportWorker.OUTPUT_PDF_PATH)!!)
        val ledger = vault.reportsSealed.listFiles { f -> f.name.contains("_Ledger_") && f.extension == "pdf" }!!.single()
        listOf(report, ledger).forEach { file ->
            com.tom_roush.pdfbox.pdmodel.PDDocument.load(file).use { doc ->
                (1..doc.numberOfPages).forEach { p ->
                    val page = PDFTextStripper().apply { startPage = p; endPage = p }.getText(doc)
                    assertTrue("${file.name} page $p", page.contains(ProtocolLayoutVerifier.FOOTER_LINE_2_ANCHORED))
                }
                val text = PDFTextStripper().getText(doc).replace(Regex("\\s+"), " ")
                assertFalse(file.name, text.contains("Anchoring: not performed"))
                assertTrue(file.name, text.contains(com.verumomnis.forensic.seal.AnchorWording.REPORT_ANCHORED))
            }
        }
        report.copyTo(File("${System.getProperty("java.io.tmpdir")}/verum-build-1verum/app/screenshots/report-anchored.pdf"), true)
        Unit
    }

    @Test
    fun workerWithoutPreloadedAiRunsB2VisualStructuralChecksAndSealsV34ReportPdf() = runBlocking {
        val (worker, vault) = workerWith(object : com.verumomnis.forensic.llm.Gemma3Runtime {
            override val modelName = "test-none"
            override fun isAvailable() = false
            override fun generate(prompt: String, maxTokens: Int) = ""
        })
        val result = worker.doWork()
        assertTrue("Worker failed: ${result.outputData.getString(ForensicReportWorker.OUTPUT_ERROR)}", result is androidx.work.ListenableWorker.Result.Success)

        val aiNote = result.outputData.getString(ForensicReportWorker.OUTPUT_AI_NOTE).orEmpty()
        assertTrue(aiNote.startsWith("This report was made without the on-device AI."))
        assertTrue("the reason is carried to the screen", aiNote.contains("native bridge unavailable"))

        val pdfPath = result.outputData.getString(ForensicReportWorker.OUTPUT_PDF_PATH)!!
        val pdfFile = File(pdfPath)
        assertTrue(pdfFile.isFile)
        // Filename must satisfy companion naming and clean source extension (no .PDF.pdf).
        assertTrue("Linked PDF was ${pdfFile.name}; reportsSealed=${vault.reportsSealed.listFiles()?.map { it.name }}", pdfFile.name.startsWith("Case Bundle_forensic_report_"))
        assertFalse(pdfFile.name.contains(".PDF.pdf", ignoreCase = true))

        val pdfBytes = pdfFile.readBytes()
        val sealIds = vault.seals.listFiles { f -> f.name.startsWith("seal_VO-") && f.extension == "json" }!!.map { it.name }
        assertTrue(sealIds.isNotEmpty())

        val doc = com.tom_roush.pdfbox.pdmodel.PDDocument.load(pdfBytes)
        val pageTextsOut = (1..doc.numberOfPages).map { p ->
            PDFTextStripper().apply { sortByPosition = false; startPage = p; endPage = p }.getText(doc)
        }
        val fullText = pageTextsOut.joinToString("\n")
        doc.close()

        // Primary linked report is the v5.2.7 (v3-4 aligned) navy-and-gold forensic memo report.
        val linkedSealId = Regex("""Seal: (VO-[0-9A-F]+) \|""").find(pageTextsOut.first())?.groupValues?.get(1)
        assertTrue("v5.2.7 seal ID present in footer of page 1", linkedSealId != null)
        assertEquals(ConstitutionalExtractionEngine.FINAL_LINE, fullText.lines().map { it.trim() }.last { it.isNotBlank() })
        val bodyOnly = pageTextsOut.joinToString("\n") { raw ->
            raw.lines().filterNot {
                val t = it.trim()
                t == ProtocolLayoutVerifier.FOOTER_LINE_1 || t == ProtocolLayoutVerifier.FOOTER_LINE_2 || t.startsWith("VERUM OMNIS SEALED ORIGINAL |")
            }.joinToString("\n")
        }
        assertFalse("pending outside footer band: " + bodyOnly.lines().filter { it.contains("pending", true) }.take(3), bodyOnly.contains("pending", ignoreCase = true))
        assertFalse(bodyOnly.contains("CRITICAL"))
        assertTrue(bodyOnly.contains("VO-33126E9986AC"))
        assertTrue(bodyOnly.contains("VO-6AE3D1034652"))
        assertTrue(bodyOnly.contains("A seal proves the truth of the record"))
        assertTrue(bodyOnly.contains("Anchoring: not performed"))

        val v527Layout = com.verumomnis.forensic.pdf.V527PdfVerifier.verifyPdf(pdfBytes, linkedSealId)
        assertTrue("v5.2.7 report PDF layout failed: ${v527Layout.violations}", v527Layout.passed)

        val allSealJsons = vault.seals.listFiles { f -> f.name.startsWith("seal_VO-") && f.extension == "json" }!!.map { it.readText() }
        val reportSealJson = JSONObject(allSealJsons.first { it.contains("\"kind\":\"REPORT_V527\"") })
        val seal2Hash = reportSealJson.getString("voSeal2Hash")
        assertEquals(linkedSealId, reportSealJson.getString("sealId"))
        assertTrue(SealV2IntegrityChecker.check(pdfBytes, seal2Hash).match)
        // v3-4 Report and Ledger seals and PDFs remain preserved alongside the v5.2.7 report.
        assertTrue(allSealJsons.any { it.contains("\"kind\":\"REPORT\"") })
        assertTrue(allSealJsons.any { it.contains("\"kind\":\"LEDGER\"") })

        // B2 ran real PDFBox image-object inspection with page anchor and coverage disclosure, and ledger sealed too.
        val snapshotPath = result.outputData.getString(ForensicReportWorker.OUTPUT_SCAN_PATH)!!
        val snapshot = Json.decodeFromString(ReportWorkSnapshot.serializer(), File(snapshotPath).readText())
        assertTrue(snapshot.findings.documentForensics.any {
            it.startsWith("IMAGE_EMBEDDED_IN_PDF:") && it.contains("PDF page 2")
        })
        assertTrue(snapshot.findings.documentForensicsSummary.any { it.contains("B2 STRUCTURAL COVERAGE") })
        assertNotNull(snapshot.constitutionalAi)
        assertTrue(snapshot.constitutionalAi!!.manifest.protocolSealId == "VO-33126E9986AC")
        assertTrue(snapshot.constitutionalAi!!.manifest.ledgerSealId.startsWith("VO-"))
        assertTrue(vault.reportsSealed.listFiles { f -> f.name.contains("_Ledger_") && f.extension == "pdf" }!!.isNotEmpty())

        // Linked bundle groups under REPORTS filter criteria.
        val links = vault.listDocumentLinks()
        assertEquals(1, links.size)
        assertEquals(pdfFile.canonicalFile, vault.resolveDocumentPath(links.single().reportPdfPath!!).canonicalFile)
    }

    @Test
    fun aPageThatIsToBeSignedIsLookedAtAlsoWithTheAiTurnedOff() = runBlocking {
        var closed = false
        val sight = object : com.verumomnis.forensic.engine.PageSight {
            private fun word(text: String, left: Float, width: Float) =
                com.verumomnis.forensic.engine.PageWord(text, com.verumomnis.forensic.engine.PageBox(left, 700f, left + width, 709f))
            override fun words(page: Int) = com.verumomnis.forensic.engine.PageWords(595f, 842f, listOf(word("Signature", 380f, 45f), word("of", 428f, 10f), word("Buyer", 441f, 28f)))
            override fun picture(page: Int, view: com.verumomnis.forensic.engine.PageBox, widest: Int) =
                com.verumomnis.forensic.engine.PagePicture(600, 300, ByteArray(600 * 300 * 3) { 255.toByte() }, 3f)
            override fun close() { closed = true }
        }
        val (worker, _) = workerWith(com.verumomnis.forensic.llm.UnavailableGemma3Runtime, phoneAiOn = false, openPages = { sight }, secondPage = listOf(quoteB, "Signature of Buyer"))
        val result = worker.doWork()
        assertTrue("Worker failed: ${result.outputData.getString(ForensicReportWorker.OUTPUT_ERROR)}", result is androidx.work.ListenableWorker.Result.Success)
        assertTrue(closed)
        val text = PDDocument.load(File(result.outputData.getString(ForensicReportWorker.OUTPUT_PDF_PATH)!!)).use { PDFTextStripper().getText(it) }.replace(Regex("\\s+"), " ")
        assertTrue(text, text.contains("Signing Places: What the Pictures of the Pages Show"))
        assertTrue(text, text.contains("\"Signature of Buyer\": empty on PDF page: 2"))
    }

    @Test
    fun aPageThatCannotBeOpenedNeverStopsTheReport() = runBlocking {
        var opened = 0
        val (worker, _) = workerWith(
            com.verumomnis.forensic.llm.UnavailableGemma3Runtime, phoneAiOn = false, secondPage = listOf(quoteB, "Signature of Buyer"),
            openPages = { opened++; error("synthetic") }
        )
        val result = worker.doWork()
        assertTrue("Worker failed: ${result.outputData.getString(ForensicReportWorker.OUTPUT_ERROR)}", result is androidx.work.ListenableWorker.Result.Success)
        assertEquals(1, opened)
        val text = PDDocument.load(File(result.outputData.getString(ForensicReportWorker.OUTPUT_PDF_PATH)!!)).use { PDFTextStripper().getText(it) }.replace(Regex("\\s+"), " ")
        assertTrue(text, text.contains("their pictures were not looked at: PDF page: 2"))
    }

    /** Reads the first page it is given, then hangs on the next, as a slow phone does. */
    private class HangingRuntime : com.verumomnis.forensic.llm.Gemma3Runtime {
        val stopped = java.util.concurrent.atomic.AtomicBoolean(false)
        val hanging = java.util.concurrent.CountDownLatch(1)
        val calls = java.util.concurrent.atomic.AtomicInteger(0)
        override val modelName = "test-slow"
        override fun isAvailable() = true
        override fun setStopped(stopped: Boolean) = this.stopped.set(stopped)
        override fun generate(prompt: String, maxTokens: Int): String? {
            if (calls.incrementAndGet() == 1) return """{"candidates":[]}"""
            hanging.countDown()
            while (!stopped.get()) Thread.sleep(20)
            return null
        }
    }

    @Test(timeout = 120_000)
    fun aSlowAiIsCutOffAtTheLimitAndTheReportIsStillMade() = runBlocking {
        val runtime = HangingRuntime()
        val (worker, vault) = workerWith(runtime, aiLimitMillis = 9_000)
        val result = worker.doWork()
        assertTrue("Worker failed: ${result.outputData.getString(ForensicReportWorker.OUTPUT_ERROR)}", result is androidx.work.ListenableWorker.Result.Success)
        assertEquals("nothing is asked after the limit", 2, runtime.calls.get())
        assertFalse("chat can use the model again", runtime.stopped.get())
        assertEquals(
            "The AI read 1 of 2 pages. The report lists which. The other checks covered every page.",
            result.outputData.getString(ForensicReportWorker.OUTPUT_AI_NOTE)
        )
        val pdf = File(result.outputData.getString(ForensicReportWorker.OUTPUT_PDF_PATH)!!)
        assertTrue(pdf.name.startsWith("Case Bundle_forensic_report_"))
        // A sentence can run over a page break, where the footer and the running title stand.
        val furniture = Regex("^(?:PRIVATE SEAL|verumglobal\\.foundation/verify\\.html \\||VERUM OMNIS SEALED ORIGINAL|VERUM OMNIS\\s+\\|).*")
        val text = PDDocument.load(pdf).use { PDFTextStripper().getText(it) }.lines().filterNot { it.trim().matches(furniture) }
            .joinToString(" ").replace(Regex("\\s+"), " ")
        assertTrue("the report says how far the AI got", text.contains("AI page coverage: the on-device AI read 1 of the 2 pages"))
        assertTrue(text.contains("Not read by the AI: "))
        assertTrue(vault.listDocumentLinks().single().reportPdfPath != null)
    }

    @Test(timeout = 120_000)
    fun stoppingTheJobEndsASlowAiAtOnceAndMakesNoReport() = runBlocking {
        val runtime = HangingRuntime()
        val (worker, vault) = workerWith(runtime)
        val job = launch(kotlinx.coroutines.Dispatchers.Default) { worker.doWork() }
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { runtime.hanging.await() }
        job.cancel()
        job.join()
        assertTrue(job.isCancelled)
        assertFalse("the model is free again", runtime.stopped.get())
        assertEquals(2, runtime.calls.get())
        assertTrue(vault.listDocumentLinks().single().reportPdfPath == null)
    }
}
