package com.verumomnis.forensic

import android.app.Application
import android.content.Context
import android.os.Looper
import android.provider.OpenableColumns
import android.webkit.MimeTypeMap
import androidx.core.content.FileProvider
import com.verumomnis.forensic.blockchain.BlockchainService
import com.verumomnis.forensic.crypto.Sha512
import com.verumomnis.forensic.identity.IdentityService
import com.verumomnis.forensic.identity.InMemoryIdentityKeyStore
import com.verumomnis.forensic.model.*
import com.verumomnis.forensic.pdf.SealedOutputNames
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.verumomnis.forensic.pdf.PdfBundleInput
import com.verumomnis.forensic.seal.DocumentSealer
import com.verumomnis.forensic.seal.OpenTimestampsClient
import com.verumomnis.forensic.seal.SealMetadataCodec
import com.verumomnis.forensic.ui.DocumentSealServices
import com.verumomnis.forensic.ui.VerumViewModel
import com.verumomnis.forensic.engine.PdfExtractionResult
import com.verumomnis.forensic.model.PdfExtractionCoverage
import com.verumomnis.forensic.model.PageExtraction
import com.verumomnis.forensic.model.PageReadStatus
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import androidx.work.Configuration
import androidx.work.ListenableWorker
import androidx.work.WorkerFactory
import androidx.work.WorkerParameters
import androidx.work.testing.WorkManagerTestInitHelper
import com.verumomnis.forensic.work.ForensicReportWorker
import java.io.File
import java.time.Instant
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

/** Workflow tests: real analysis/report generation, substituted device PDF/OCR/network boundaries. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class DocumentSealFlowTest {
    private val app get() = RuntimeEnvironment.getApplication() as Application
    private val now = Instant.parse("2026-11-21T19:00:00Z")
    private val input = "%PDF-1.4\nsynthetic input".toByteArray()
    private val extractionCalls = AtomicInteger()
    private val sealCalls = AtomicInteger()
    private fun savedLinks() = com.verumomnis.forensic.vault.EvidenceVault(File(app.filesDir, "vault")).listDocumentLinks()

    private val offline = object : BlockchainService {
        override fun anchor(sha512Hex: String) = OtsAnchorResult(
            status = OtsStatus.OFFLINE, sha512 = sha512Hex, sha256Digest = "",
            calendarUrls = emptyList(), otsProofBase64 = "", otsProofFile = "", submittedAt = now.toString()
        )
        override fun verify(otsProofBase64: String) = OtsVerifyResult(
            status = OtsStatus.OFFLINE, pending = false, bitcoinAttested = false, message = "Offline fixture"
        )
        override fun upgrade(otsProofBase64: String) = anchor("")
    }

    private fun vm(
        text: String = "A neutral copied record was identified and verified.",
        writer: (ForensicReport, String?) -> File = { report, sourceName ->
            SealedOutputNames.createUniqueFile(
                app.cacheDir, SealedOutputNames.forensicReport(sourceName, report.reference)
            ).apply { writeText("%PDF-1.4\nsynthetic report writer boundary") }
        },
        inspectOptions: (DocumentSealer.SealOptions) -> Unit = {},
        coverage: PdfExtractionCoverage? = null,
        initializeWorkManager: Boolean = true,
        anchor: () -> OpenTimestampsClient.OtsResult = {
            OpenTimestampsClient.OtsResult.Failure("Offline fixture")
        },
        onExtractPdf: ((ByteArray) -> Unit)? = null
    ): VerumViewModel {
        val workerVault = com.verumomnis.forensic.vault.EvidenceVault(File(app.filesDir, "vault"),
            masterKeyProvider = { javax.crypto.spec.SecretKeySpec(ByteArray(32) { 7 }, "AES") })
        val workerIdentity = IdentityService(app, InMemoryIdentityKeyStore())
        if (initializeWorkManager) WorkManagerTestInitHelper.initializeTestWorkManager(
            app,
            Configuration.Builder().setWorkerFactory(object : WorkerFactory() {
                override fun createWorker(
                    appContext: Context,
                    workerClassName: String,
                    workerParameters: WorkerParameters
                ): ListenableWorker? {
                    if (workerClassName != ForensicReportWorker::class.java.name) return null
                    return ForensicReportWorker(
                        appContext, workerParameters, workerVault, workerIdentity,
                        extractPdf = { file, progress ->
                            onExtractPdf?.invoke(file.readBytes())
                            extractionCalls.incrementAndGet()
                            val savedCoverage = coverage ?: PdfExtractionCoverage(documentFailure = "Synthetic legacy extractor")
                            savedCoverage.pages.forEach { page ->
                                progress(com.verumomnis.forensic.engine.PdfPageProgress(
                                    page.page, savedCoverage.totalPages ?: 0, page.status, page.ocrAttempted
                                ))
                            }
                            PdfExtractionResult(text, savedCoverage)
                        },
                        writeReport = { report, source -> writer(report, source) },
                        anchorReport = { hash -> offline.anchor(hash) }
                    )
                }
            }).build()
        )
        return VerumViewModel(
        application = app, identityService = workerIdentity,
        vault = com.verumomnis.forensic.vault.EvidenceVault(File(app.filesDir, "vault"),
            masterKeyProvider = { javax.crypto.spec.SecretKeySpec(ByteArray(32) { 7 }, "AES") }),
        blockchainService = offline, reportPdfWriter = writer,
        documentSealServices = DocumentSealServices(
            seal = { bytes, options ->
                sealCalls.incrementAndGet()
                inspectOptions(options)
                DocumentSealer.SealedDocument(
                    // A real seal always changes the file bytes.
                    sealedPdf = bytes + "\n%fixture-seal".toByteArray(), sealId = "fixture-seal",
                    sha256 = "b".repeat(64), sha512 = Sha512.hash(bytes),
                    verifyUrl = "https://verumglobal.foundation/verify.html",
                    metadata = SealMetadataCodec.SealMetadata(v = "1.2", t = options.timestampMs, type = options.sealType),
                    priorChain = emptyList(), ots = null, pageCount = 1, pageErrors = 0, passwordProtected = false
                )
            },
            extractText = { extractionCalls.incrementAndGet(); text },
            anchor = { anchor() },
            extractPdf = {
                extractionCalls.incrementAndGet()
                PdfExtractionResult(text, coverage ?: PdfExtractionCoverage(documentFailure = "Synthetic legacy extractor"))
            }
        )
        )
    }

    private fun await(predicate: () -> Boolean) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20)
        while (!predicate() && System.nanoTime() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(10)
        }
        assertTrue("Workflow did not finish within the test deadline", predicate())
    }

    private fun createPdf(name: String, pageCount: Int): File {
        val directory = File(app.cacheDir, "test-${java.util.UUID.randomUUID()}").apply { mkdirs() }
        val file = File(directory, name)
        PDDocument().use { document ->
            repeat(pageCount) { document.addPage(PDPage()) }
            document.save(file)
        }
        return file
    }

    @Test fun sealOnlyNeverReadsContentsOrCreatesAForensicReport() {
        val vm = vm()
        vm.selectPdfForSealing(input, "original.pdf", input.size.toLong())
        vm.sealDocument(now)
        await { !vm.state.value.sealBusy }
        val state = vm.state.value
        assertNotNull(state.sealResult)
        assertTrue(state.websiteSealedFile!!.isFile)
        assertEquals("original-sealed.pdf", state.websiteSealedFile!!.name)
        // PR #53: the vault file itself is not exposed. Only a copy staged by
        // SealedExportGateway, inside cache/share-sealed/, can be shared.
        val vaultUri = runCatching {
            FileProvider.getUriForFile(
                app, "${app.packageName}.fileprovider", state.websiteSealedFile!!
            )
        }
        assertTrue("Vault sealed file must not be exposed by FileProvider", vaultUri.isFailure)
        // This workflow fixture is not a real sealed PDF, so the gateway must refuse it.
        val fixtureDecision = com.verumomnis.forensic.seal.SealedExportGateway.prepareForExport(
            context = app,
            sourceFile = state.websiteSealedFile!!
        )
        assertTrue(fixtureDecision.toString(), fixtureDecision is com.verumomnis.forensic.seal.SealedExportGateway.ExportDecision.Blocked)
        PDFBoxResourceLoader.init(app)
        val realSource = javaClass.classLoader!!.getResourceAsStream("website-cover-qr/sample-evidence.pdf")!!.use { it.readBytes() }
        val realSealed = DocumentSealer.seal(
            realSource,
            DocumentSealer.SealOptions(timestampMs = now.toEpochMilli(), anchorToBlockchain = false, originalName = "original.pdf")
        ).sealedPdf
        val realFile = java.io.File(app.filesDir, "vault/reports/sealed/real-original-sealed.pdf").apply {
            parentFile!!.mkdirs()
            writeBytes(realSealed)
        }
        val staged = com.verumomnis.forensic.seal.SealedExportGateway.prepareForExport(
            context = app,
            sourceFile = realFile
        )
        assertTrue(staged.toString(), staged is com.verumomnis.forensic.seal.SealedExportGateway.ExportDecision.Allowed)
        val allowed = staged as com.verumomnis.forensic.seal.SealedExportGateway.ExportDecision.Allowed
        assertEquals("share-sealed", allowed.stagedFile.parentFile!!.name)
        assertTrue(allowed.stagedFile.readBytes().contentEquals(realSealed))
        val sharedUri = allowed.uri
        // Robolectric starts with an empty MIME registry; Android includes PDF.
        shadowOf(MimeTypeMap.getSingleton()).addExtensionMimeTypeMapping("pdf", "application/pdf")
        assertEquals("application/pdf", app.contentResolver.getType(sharedUri))
        app.contentResolver.query(
            sharedUri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null
        )!!.use { cursor ->
            assertTrue(cursor.moveToFirst())
            assertEquals(allowed.stagedFile.name, cursor.getString(0))
        }
        assertEquals(0, extractionCalls.get())
        assertFalse(state.sealForensicRequested)
        assertNull(state.report)
        assertNull(state.reportPdfFile)
        val link = savedLinks().single()
        assertEquals("original.pdf", link.sourceName)
        assertEquals(Sha512.hash(input), link.sourceSha512)
        assertFalse(link.forensicRequested)
        assertEquals(state.websiteSealedFile!!.name, File(link.sealedPdfPath!!).name)
        assertNull(link.reportPdfPath)
        assertNull(link.timestampProofPath)
        assertEquals(OtsStatus.OFFLINE, state.sealResult!!.timestampSubmission)
        assertEquals(OtsStatus.OFFLINE, link.timestampSubmission)
    }

    @Test fun multiplePdfsAreSealedOnceAndReportPagesAnchorToTheBundle() {
        PDFBoxResourceLoader.init(app)
        val first = createPdf("bundle-first.pdf", 2)
        val second = createPdf("bundle-second.pdf", 1)
        val firstBytes = first.readBytes()
        val secondBytes = second.readBytes()
        val firstHash = Sha512.hash(firstBytes)
        val secondHash = Sha512.hash(secondBytes)
        val extractedBundle = AtomicReference<ByteArray?>()
        val vm = vm(
            text = "Text extracted from every page in the combined evidence bundle.",
            onExtractPdf = { extractedBundle.set(it.copyOf()) }
        )

        vm.selectPdfsForSealing(listOf(
            PdfBundleInput(first.name, first),
            PdfBundleInput(second.name, second)
        ))
        await { !vm.state.value.sealPdfLoading && vm.state.value.sealPdfBytes != null }
        val bundleBytes = vm.state.value.sealPdfBytes!!.copyOf()
        PDDocument.load(bundleBytes).use { assertEquals(3, it.numberOfPages) }

        vm.setSealMode("forensic")
        vm.sealDocument(now)
        await { !vm.state.value.sealBusy && vm.state.value.reportPdfFile?.isFile == true }

        val link = savedLinks().single()
        assertEquals(1, sealCalls.get())
        assertEquals(1, extractionCalls.get())
        assertEquals("bundle-first_bundle.pdf", link.sourceName)
        assertEquals(Sha512.hash(bundleBytes), link.sourceSha512)
        assertEquals(2, link.bundleSources.size)
        assertEquals(listOf(1 to 2, 3 to 3), link.bundleSources.map {
            it.firstBundlePage to it.lastBundlePage
        })
        val analysed = requireNotNull(extractedBundle.get())
        assertEquals(link.sourceSha512, Sha512.hash(analysed))
        PDDocument.load(analysed).use { assertEquals(3, it.numberOfPages) }
        assertTrue(vm.state.value.report!!.sourceProvenance.any {
            it.contains("Finding page numbers refer to the merged bundle")
        })
        assertTrue(vm.state.value.report!!.sourceProvenance.any {
            it.contains("Bundle pages 3 map to bundle-second.pdf pages 1–1")
        })

        val vault = com.verumomnis.forensic.vault.EvidenceVault(
            File(app.filesDir, "vault"),
            masterKeyProvider = { javax.crypto.spec.SecretKeySpec(ByteArray(32) { 7 }, "AES") }
        )
        assertArrayEquals(firstBytes, vault.readEvidence("pdf_source_$firstHash.pdf"))
        assertArrayEquals(secondBytes, vault.readEvidence("pdf_source_$secondHash.pdf"))
        assertTrue(link.bundleSources.all { it.sourcePath != null })
    }

    @Test fun timestampSidecarIsExplicitlyLinkedToItsSealedSource() {
        val proof = "synthetic pending timestamp proof".toByteArray()
        val vm = vm(anchor = { OpenTimestampsClient.OtsResult.Success("synthetic-calendar", proof) })
        vm.selectPdfForSealing(input, "timestamp.pdf", input.size.toLong())
        vm.sealDocument(now)
        await { !vm.state.value.sealBusy }
        val vault = com.verumomnis.forensic.vault.EvidenceVault(File(app.filesDir, "vault"))
        val link = vault.listDocumentLinks().single()
        assertNotNull(link.sealedPdfPath)
        assertNotNull(link.timestampProofPath)
        assertArrayEquals(proof, vault.resolveDocumentPath(link.timestampProofPath!!).readBytes())
        assertEquals(Sha512.hash(input), link.sourceSha512)
        assertEquals(OtsStatus.PENDING, link.timestampSubmission)
        assertEquals(OtsStatus.PENDING, vm.state.value.sealResult!!.timestampSubmission)
    }

    @Test fun failedSubmissionIsNotRecordedAsPendingAndSavesNoProof() {
        val vm = vm(anchor = { OpenTimestampsClient.OtsResult.Failure("Synthetic rejection", OtsStatus.FAILED) })
        vm.selectPdfForSealing(input, "failed-timestamp.pdf", input.size.toLong())
        vm.sealDocument(now)
        await { !vm.state.value.sealBusy }
        assertEquals(OtsStatus.FAILED, vm.state.value.sealResult!!.timestampSubmission)
        assertNull(vm.state.value.sealResult!!.otsProof)
        assertEquals(OtsStatus.FAILED, savedLinks().single().timestampSubmission)
        assertNull(savedLinks().single().timestampProofPath)
    }

    @Test fun documentVerificationIsKeptSeparateFromTheForensicReportAnchor() {
        val verified = OtsVerifyResult(OtsStatus.CONFIRMED, pending = false, bitcoinAttested = true)
        val vm = vm(anchor = {
            OpenTimestampsClient.OtsResult.Success(
                "synthetic-calendar", "synthetic-proof".toByteArray(), OtsStatus.CONFIRMED, verified
            )
        })
        vm.selectPdfForSealing(input, "confirmed-source.pdf", input.size.toLong())
        vm.setSealMode("forensic")
        vm.sealDocument(now)
        await { !vm.state.value.sealBusy && vm.state.value.otsResult != null }
        assertEquals(OtsStatus.OFFLINE, vm.state.value.otsResult!!.status)
        assertEquals(verified, vm.state.value.sealResult!!.timestampVerification)
        assertEquals(OtsStatus.CONFIRMED, vm.state.value.sealResult!!.timestampSubmission)
        assertEquals(verified, savedLinks().single().timestampVerification)
    }

    @Test fun deletingOneAttemptKeepsTheSharedOriginalAndOtherAttempt() {
        val vm = vm()
        repeat(2) { index ->
            vm.selectPdfForSealing(input, "duplicate-name.pdf", input.size.toLong())
            vm.sealDocument(now.plusSeconds(index.toLong()))
            await { !vm.state.value.sealBusy }
        }
        vm.refreshVaultStats()
        await { vm.state.value.scanSets.count { it.sourceSha512 != null } == 2 }
        val toDelete = vm.state.value.scanSets.first { it.sourceSha512 != null }
        val kept = vm.state.value.scanSets.last { it.sourceSha512 != null }
        vm.deleteScanSet(toDelete)
        await { savedLinks().size == 1 }
        val vault = com.verumomnis.forensic.vault.EvidenceVault(
            File(app.filesDir, "vault"),
            masterKeyProvider = { javax.crypto.spec.SecretKeySpec(ByteArray(32) { 7 }, "AES") }
        )
        assertEquals(kept.id, "linked:${vault.listDocumentLinks().single().id}")
        assertArrayEquals(input, vault.readEvidence("pdf_source_${Sha512.hash(input)}.pdf"))
        assertTrue(kept.artifacts.all { it.available })
    }

    @Test fun forensicChoiceWaitsForPdfAndIgnoresDoubleTapOrModeChanges() {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val vm = vm(writer = { report, sourceName ->
            entered.countDown()
            check(release.await(15, TimeUnit.SECONDS))
            SealedOutputNames.createUniqueFile(
                app.cacheDir, SealedOutputNames.forensicReport(sourceName, report.reference)
            ).apply { writeText("%PDF-1.4\nfixture") }
        })
        vm.selectPdfForSealing(input, "original.pdf", input.size.toLong())
        vm.setSealMode("forensic")
        vm.sealDocument(now)
        try {
            await { entered.count == 0L }
            assertTrue(vm.state.value.sealBusy)
            assertTrue(vm.state.value.sealForensicRunning)
            vm.setSealMode("seal-only")
            vm.clearSealDocument()
            vm.sealDocument(now)
            assertEquals("forensic", vm.state.value.sealMode)
            assertEquals(1, sealCalls.get())
        } finally { release.countDown() }
        await { !vm.state.value.sealBusy }
        val state = vm.state.value
        assertEquals(1, extractionCalls.get())
        assertNotNull(state.report)
        assertTrue(state.reportPdfFile!!.isFile)
        assertTrue(state.reportPdfFile!!.name.startsWith("original_forensic_report_"))
        assertEquals(state.report!!.reference, state.sealReportReference)
        assertTrue(state.sealForensicError.isBlank())
        assertNull(state.guardianBlock)
        assertEquals(Sha512.hash(input), state.files.single().sha512)
        val link = savedLinks().single()
        assertEquals(state.reportPdfFile!!.name, File(link.reportPdfPath!!).name)
        assertEquals(state.report!!.reference, link.reportReference)
        assertEquals(state.websiteSealedFile!!.name, File(link.sealedPdfPath!!).name)
    }

    @Test fun reportContinuesAfterViewModelIsClearedAndReopensTheSameWork() {
        val writing = CountDownLatch(1)
        val release = CountDownLatch(1)
        val original = vm(writer = { report, sourceName ->
            writing.countDown()
            check(release.await(20, TimeUnit.SECONDS))
            SealedOutputNames.createUniqueFile(
                app.cacheDir, SealedOutputNames.forensicReport(sourceName, report.reference)
            ).apply { writeText("%PDF-1.4\nreopen fixture") }
        })
        original.selectPdfForSealing(input, "background-evidence.pdf", input.size.toLong())
        original.setSealMode("forensic")
        original.sealDocument(now)
        await { writing.count == 0L }
        val preferences = app.getSharedPreferences(
            com.verumomnis.forensic.work.ForensicReportWorkScheduler.PREFS, Context.MODE_PRIVATE
        )
        val workId = preferences.getString(
            com.verumomnis.forensic.work.ForensicReportWorkScheduler.PREF_WORK_ID, null
        )
        assertNotNull(workId)
        val store = androidx.lifecycle.ViewModelStore()
        store.put("seal", original)
        store.clear()
        val reopened = vm(initializeWorkManager = false)
        try {
            await { reopened.state.value.sealForensicRunning }
            assertEquals("background-evidence.pdf", reopened.state.value.sealPdfName)
            assertEquals(workId, preferences.getString(
                com.verumomnis.forensic.work.ForensicReportWorkScheduler.PREF_WORK_ID, null
            ))
        } finally {
            release.countDown()
        }
        await { !reopened.state.value.sealBusy && reopened.state.value.reportPdfFile?.isFile == true }
        assertEquals(1, extractionCalls.get())
        assertTrue(reopened.state.value.reportPdfFile!!.name.startsWith("background-evidence_forensic_report_"))
        assertEquals(reopened.state.value.report!!.reference, savedLinks().single().reportReference)
        val notifications = shadowOf(app.getSystemService(Context.NOTIFICATION_SERVICE) as android.app.NotificationManager)
            .allNotifications
        assertTrue(notifications.any {
            it.extras.getString(android.app.Notification.EXTRA_TITLE) == "Forensic report ready"
        })
    }

    @Test fun unreadableEvidenceKeepsSealedPdfButNeverClaimsAReportWasCreated() {
        val vm = vm(text = "")
        vm.selectPdfForSealing(input, "unreadable.pdf", input.size.toLong())
        vm.setSealMode("forensic")
        vm.sealDocument(now)
        await { !vm.state.value.sealBusy }
        assertNotNull(vm.state.value.sealResult)
        assertTrue(vm.state.value.websiteSealedFile!!.isFile)
        assertTrue(vm.state.value.sealForensicError.contains("No readable text"))
        assertTrue(vm.state.value.sealForensicError.contains("incomplete PDF coverage"))
        assertTrue(vm.state.value.sealReportReference.isBlank())
        assertNull(vm.state.value.report)
        assertNull(savedLinks().single().reportPdfPath)
        assertTrue(File(app.filesDir, "vault/findings/pdf_extraction_${Sha512.hash(input)}.json").isFile)
    }

    @Test fun reportWriteFailureKeepsDocumentAndSupportsPdfRetry() {
        var fail = true
        val vm = vm(writer = { report, sourceName ->
            if (fail) error("Simulated writer failure")
            SealedOutputNames.createUniqueFile(
                app.cacheDir, SealedOutputNames.forensicReport(sourceName, report.reference)
            ).apply { writeText("%PDF-1.4\nretry") }
        })
        vm.selectPdfForSealing(input, "retry.pdf", input.size.toLong())
        vm.setSealMode("forensic")
        vm.sealDocument(now)
        await { !vm.state.value.sealBusy }
        assertTrue(vm.state.value.websiteSealedFile!!.isFile)
        assertNotNull(vm.state.value.report)
        assertTrue(vm.state.value.reportPdfError.isNotBlank())
        assertNull(vm.state.value.reportPdfFile)
        assertNull(savedLinks().single().reportPdfPath)
        fail = false
        // Merely choosing another input must not rename an already-created report.
        vm.selectPdfForSealing(input, "newly-selected.pdf", input.size.toLong())
        vm.retryReportPdf()
        await { !vm.state.value.reportPdfGenerating }
        assertTrue(vm.state.value.reportPdfFile!!.isFile)
        assertTrue(vm.state.value.reportPdfFile!!.name.startsWith("retry_forensic_report_"))
        assertTrue(vm.state.value.reportPdfError.isBlank())
        assertEquals(vm.state.value.reportPdfFile!!.name, File(savedLinks().single().reportPdfPath!!).name)
    }

    @Test fun nextDocumentDoesNotReuseOldReportOrMixOldEvidence() {
        val vm = vm()
        vm.selectPdfForSealing(input, "first.pdf", input.size.toLong())
        vm.setSealMode("forensic")
        vm.sealDocument(now)
        await { !vm.state.value.sealBusy }
        val firstPdf = vm.state.value.reportPdfFile!!
        assertTrue(firstPdf.name.startsWith("first_forensic_report_"))
        assertTrue(vm.state.value.websiteSealedFile!!.name.startsWith("first-sealed"))
        val firstBytes = firstPdf.readBytes()
        vm.clearSealDocument()
        vm.selectPdfForSealing(input, "second.pdf", input.size.toLong())
        assertFalse(vm.state.value.sealForensicRequested)
        assertTrue(vm.state.value.sealReportReference.isBlank())
        vm.setSealMode("forensic")
        vm.sealDocument(now.plusSeconds(2))
        await { !vm.state.value.sealBusy }
        assertTrue(vm.state.value.reportPdfFile!!.name.startsWith("second_forensic_report_"))
        assertTrue(vm.state.value.websiteSealedFile!!.name.startsWith("second-sealed"))
        assertEquals(listOf("second.pdf"), vm.state.value.files.map { it.name })
        assertArrayEquals(firstBytes, firstPdf.readBytes())
        assertEquals(2, extractionCalls.get())
    }

    @Test fun bothModesPassCapturedGpsToTheSealer() {
        for (mode in listOf("seal-only", "forensic")) {
            var observed: DocumentSealer.SealOptions? = null
            val vm = vm(inspectOptions = { observed = it })
            vm.setGps(GpsRecord(latitude = 0.0, longitude = 0.0, accuracy = 12.0, timestamp = now.toString()))
            vm.selectPdfForSealing(input, "gps.pdf", input.size.toLong())
            vm.setSealMode(mode)
            vm.sealDocument(now)
            await { !vm.state.value.sealBusy }
            assertEquals("0.0", observed!!.gpsLat)
            assertEquals("0.0", observed!!.gpsLng)
            assertEquals(12, observed!!.gpsAccuracyM)
            assertEquals(now.toEpochMilli(), observed!!.timestampMs)
            assertFalse(observed!!.includeIdentityAndGpsInQr)
        }
    }

    @Test fun forensicReportRetainsPartialCoverageThroughThePrimarySealFlow() {
        val coverage = PdfExtractionCoverage(totalPages = 2, pages = listOf(
            PageExtraction(1, PageReadStatus.TEXT_LAYER, "embedded_text", 50, 50),
            PageExtraction(2, PageReadStatus.FAILED, "page_render_or_ocr_failed", ocrAttempted = true)
        ))
        val vm = vm(coverage = coverage)
        vm.selectPdfForSealing(input, "synthetic-partial.pdf", input.size.toLong())
        vm.setSealMode("forensic")
        vm.sealDocument(now)
        await { !vm.state.value.sealBusy }
        assertTrue(vm.state.value.sealForensicError.isBlank())
        assertEquals(coverage, vm.state.value.report!!.extractionCoverage.single().coverage)
        assertTrue(vm.state.value.report!!.body.contains("Page 2: FAILED"))
        assertTrue(vm.state.value.report!!.executiveSummary.contains("WARNING"))
        assertTrue(vm.state.value.scanLog.contains("incomplete page coverage"))
        assertTrue(vm.state.value.sealPipeline.last().detail.contains("incomplete page coverage"))
    }

    @Test fun previewConfirmationDoesNotLosePageProvenance() {
        val coverage = PdfExtractionCoverage(totalPages = 1, pages = listOf(
            PageExtraction(1, PageReadStatus.SKIPPED, "ocr_page_limit")
        ))
        val vm = vm()
        vm.setPendingFiles(listOf(com.verumomnis.forensic.ui.PendingFilePreview(
            "synthetic-preview.pdf", "application/pdf", 100, "a".repeat(128),
            coverage.summary(), false, documentText = "", extractionCoverage = coverage
        )))
        vm.confirmAndSeal("SyntheticPreview", now)
        await { vm.state.value.report != null }
        assertEquals(coverage, vm.state.value.report!!.extractionCoverage.single().coverage)
        assertTrue(vm.state.value.report!!.executiveSummary.contains("not a clean-content assurance"))
    }

    @Test fun alreadySealedOriginalIsVerifiedNotResealedAndReportCitesItsSeal() {
        val vm = vm()
        vm.selectPdfForSealing(input, "contract.pdf", input.size.toLong())
        vm.setSealMode("forensic")
        vm.sealDocument(now)
        await { !vm.state.value.sealBusy && vm.state.value.reportPdfFile?.isFile == true }
        val firstReport = vm.state.value.report!!.reference
        val sealedBytes = vm.state.value.websiteSealedFile!!.readBytes()
        val firstLink = savedLinks().single()
        assertEquals("fixture-seal", firstLink.sealId)
        assertEquals(Sha512.hash(sealedBytes), firstLink.sealedSha512)
        assertEquals(1, sealCalls.get())

        vm.clearSealDocument()
        vm.selectPdfForSealing(sealedBytes, "contract_sealed.pdf", sealedBytes.size.toLong())
        vm.setSealMode("forensic")
        val later = now.plusSeconds(3600)
        vm.sealDocument(later)
        await { !vm.state.value.sealBusy && vm.state.value.reportPdfFile?.isFile == true &&
            vm.state.value.report?.body?.contains("NOT sealed again") == true }

        // Never resealed: the sealer ran once in total.
        assertEquals(1, sealCalls.get())
        assertTrue(vm.state.value.sealSourceAlreadySealed)
        assertNull(vm.state.value.sealResult)
        assertTrue(vm.state.value.sealNotice.contains("not sealed again"))
        val body = vm.state.value.report!!.body
        assertTrue(body.contains("seal fixture-seal"))
        assertTrue(body.contains(Sha512.hash(sealedBytes)))
        assertTrue(body.contains("Earlier forensic report(s) on this document, kept unchanged: $firstReport"))
        val second = savedLinks().single { it.id != firstLink.id }
        assertTrue(second.sourceAlreadySealed)
        assertNull(second.sealedPdfPath)
        assertEquals(Sha512.hash(sealedBytes), second.sourceSha512)
        // The first document's records are unchanged.
        assertEquals(firstLink, savedLinks().single { it.id == firstLink.id })
    }

    @Test fun alreadySealedOriginalInSealOnlyModeIsNotSealedAgain() {
        val vm = vm()
        vm.selectPdfForSealing(input, "deed.pdf", input.size.toLong())
        vm.sealDocument(now)
        await { !vm.state.value.sealBusy }
        val sealedBytes = vm.state.value.websiteSealedFile!!.readBytes()
        vm.clearSealDocument()
        vm.selectPdfForSealing(sealedBytes, "deed_sealed.pdf", sealedBytes.size.toLong())
        vm.sealDocument(now.plusSeconds(60))
        await { !vm.state.value.sealBusy && vm.state.value.sealSourceAlreadySealed }
        assertEquals(1, sealCalls.get())
        assertEquals(1, savedLinks().size)
        assertEquals(0, extractionCalls.get())
        assertEquals("Seal check", vm.state.value.sealPipeline.single().name)
    }

    @Test fun newDocumentReportCitesTheExactSealedPdfAndCurrentReportTime() {
        val vm = vm()
        vm.selectPdfForSealing(input, "statement.pdf", input.size.toLong())
        vm.setSealMode("forensic")
        vm.sealDocument(now)
        await { !vm.state.value.sealBusy && vm.state.value.reportPdfFile?.isFile == true }
        val link = savedLinks().single()
        val sealedHash = Sha512.hash(vm.state.value.websiteSealedFile!!.readBytes())
        assertEquals(sealedHash, link.sealedSha512)
        assertEquals(now.toString(), link.sealedAt)
        val report = vm.state.value.report!!
        assertTrue(report.body.contains("Sealed PDF SHA-512: $sealedHash"))
        assertTrue(report.body.contains("Sealed once on this device as seal fixture-seal at $now"))
        assertTrue(report.body.contains("Analysed content SHA-512 (original file before sealing): ${Sha512.hash(input)}"))
        assertTrue(report.body.contains("Report generated: ${report.createdAt}"))
        assertEquals(report.sourceProvenance.size, report.sourceProvenance.distinct().size)
    }

    @Test fun finishedReportJobResetsAndIsNotRestoredOnNextLaunch() {
        val vm = vm()
        vm.selectPdfForSealing(input, "finished.pdf", input.size.toLong())
        vm.setSealMode("forensic")
        vm.sealDocument(now)
        await { !vm.state.value.sealBusy && vm.state.value.reportPdfFile?.isFile == true }
        val preferences = app.getSharedPreferences(
            com.verumomnis.forensic.work.ForensicReportWorkScheduler.PREFS, Context.MODE_PRIVATE
        )
        await { preferences.getString(com.verumomnis.forensic.work.ForensicReportWorkScheduler.PREF_WORK_ID, null) == null }
        assertFalse(vm.state.value.sealForensicRunning)
        // Ready for another document straight away.
        vm.selectPdfForSealing("%PDF-1.4\nnext".toByteArray(), "next.pdf", 13)
        assertEquals("next.pdf", vm.state.value.sealPdfName)
        val reopened = vm(initializeWorkManager = false)
        shadowOf(Looper.getMainLooper()).idle()
        assertFalse(reopened.state.value.sealBusy)
        assertFalse(reopened.state.value.sealForensicRunning)
    }

    @Test fun staleReportJobForARemovedDocumentDoesNotHoldTheScreen() {
        val preferences = app.getSharedPreferences(
            com.verumomnis.forensic.work.ForensicReportWorkScheduler.PREFS, Context.MODE_PRIVATE
        )
        vm() // initialise the test WorkManager
        preferences.edit()
            .putString(com.verumomnis.forensic.work.ForensicReportWorkScheduler.PREF_WORK_ID, java.util.UUID.randomUUID().toString())
            .putString(com.verumomnis.forensic.work.ForensicReportWorkScheduler.PREF_LINK_ID, "removed-link")
            .putString(com.verumomnis.forensic.work.ForensicReportWorkScheduler.PREF_SOURCE_NAME, "Combine 26 November 2026.PDF")
            .commit()
        val vm = vm(initializeWorkManager = false)
        await { preferences.getString(com.verumomnis.forensic.work.ForensicReportWorkScheduler.PREF_WORK_ID, null) == null }
        assertFalse(vm.state.value.sealBusy)
        assertFalse(vm.state.value.sealForensicRunning)
    }

    @Test fun unknownReportJobIdResetsInsteadOfRestoringForever() {
        val preferences = app.getSharedPreferences(
            com.verumomnis.forensic.work.ForensicReportWorkScheduler.PREFS, Context.MODE_PRIVATE
        )
        vm()
        preferences.edit()
            .putString(com.verumomnis.forensic.work.ForensicReportWorkScheduler.PREF_WORK_ID, java.util.UUID.randomUUID().toString())
            .putString(com.verumomnis.forensic.work.ForensicReportWorkScheduler.PREF_SOURCE_NAME, "old.pdf")
            .commit()
        val vm = vm(initializeWorkManager = false)
        await { preferences.getString(com.verumomnis.forensic.work.ForensicReportWorkScheduler.PREF_WORK_ID, null) == null }
        assertFalse(vm.state.value.sealBusy)
        assertFalse(vm.state.value.sealForensicRunning)
        assertEquals("", vm.state.value.sealPdfName)
    }

    @Test fun emptyingTheVaultStopsReportWorkAndResetsTheSealScreen() {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val vm = vm(writer = { report, sourceName ->
            entered.countDown()
            check(release.await(15, TimeUnit.SECONDS))
            SealedOutputNames.createUniqueFile(
                app.cacheDir, SealedOutputNames.forensicReport(sourceName, report.reference)
            ).apply { writeText("%PDF-1.4\nfixture") }
        })
        vm.selectPdfForSealing(input, "Combine 26 November 2026.PDF", input.size.toLong())
        vm.setSealMode("forensic")
        vm.sealDocument(now)
        try {
            await { entered.count == 0L }
            vm.emptyVault()
            assertFalse(vm.state.value.sealBusy)
            assertFalse(vm.state.value.sealForensicRunning)
            assertEquals("", vm.state.value.sealPdfName)
        } finally { release.countDown() }
        val preferences = app.getSharedPreferences(
            com.verumomnis.forensic.work.ForensicReportWorkScheduler.PREFS, Context.MODE_PRIVATE
        )
        assertNull(preferences.getString(com.verumomnis.forensic.work.ForensicReportWorkScheduler.PREF_WORK_ID, null))
        vm.selectPdfForSealing(input, "again.pdf", input.size.toLong())
        assertEquals("again.pdf", vm.state.value.sealPdfName)
    }

    @Test fun sealWritesTheWebsiteCertificateBundleAndKeepsIdentityPrivate() {
        val vm = vm()
        vm.setIdentity(com.verumomnis.forensic.ui.SealIdentityInput("Ada Example", "ID-1", "1 Example Road", "ada@example.com"))
        vm.selectPdfForSealing(input, "bundle.pdf", input.size.toLong())
        vm.sealDocument(now)
        await { !vm.state.value.sealBusy }
        val link = savedLinks().last { it.sourceName == "bundle.pdf" }
        assertTrue(vm.state.value.websiteSealedFile!!.name.startsWith("bundle-sealed"))
        assertTrue(link.sealCertificatePath!!.contains("-seal-certificate.pdf"))
        assertTrue(link.privateCertificatePath!!.contains("PRIVATE-do-not-share"))
        assertNull(link.anchorCertificatePath)
        assertFalse(link.identityInPublicQr)
        assertEquals(
            listOf("Sealed document", "Seal certificate", "Private certificate"),
            vm.state.value.sealOutputs.map { it.label }
        )
        val vaultRoot = File(app.filesDir, "vault")
        val privateText = com.tom_roush.pdfbox.pdmodel.PDDocument.load(File(vaultRoot, link.privateCertificatePath!!)).use {
            com.tom_roush.pdfbox.text.PDFTextStripper().getText(it)
        }
        val publicText = com.tom_roush.pdfbox.pdmodel.PDDocument.load(File(vaultRoot, link.sealCertificatePath!!)).use {
            com.tom_roush.pdfbox.text.PDFTextStripper().getText(it)
        }
        assertTrue(privateText.contains("Ada Example"))
        assertTrue(privateText.contains("1 Example Road"))
        assertFalse(publicText.contains("Ada Example"))
        assertFalse(publicText.contains("1 Example Road"))
        assertTrue(publicText.contains("verumglobal.foundation/verify.html"))
    }
}
