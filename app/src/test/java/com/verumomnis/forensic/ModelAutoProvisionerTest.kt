package com.verumomnis.forensic

import androidx.test.core.app.ApplicationProvider
import com.verumomnis.forensic.core.Constitution
import com.verumomnis.forensic.engine.llm.ModelAutoProvisioner
import com.verumomnis.forensic.engine.llm.ModelCatalog
import com.verumomnis.forensic.engine.llm.ModelDownloadManager
import com.verumomnis.forensic.engine.llm.ModelDownloadPolicy
import com.verumomnis.forensic.engine.llm.ModelProvisionOutcome
import com.verumomnis.forensic.engine.llm.ModelProvisionStatus
import kotlinx.coroutines.runBlocking
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody
import okhttp3.ResponseBody.Companion.asResponseBody
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.buffer
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class ModelAutoProvisionerTest {
    private val app get() = ApplicationProvider.getApplicationContext<android.app.Application>()

    @Test
    fun autoSpecIsOneSharedModelWithMinimumRamPolicy() {
        val spec = ModelAutoProvisioner.autoSpecForRam(8)
        assertNotNull(spec)
        assertEquals(ModelCatalog.LFM3.id, spec!!.id)
        assertEquals(Constitution.MODEL_LFM3_SIZE_BYTES, spec.sizeBytes)
        assertEquals(ModelAutoProvisioner.autoSpecForRam(6), ModelAutoProvisioner.autoSpecForRam(16))
        assertNull("Below the 4 GB tier policy auto download stays off", ModelAutoProvisioner.autoSpecForRam(2))
    }

    @Test
    fun provisionDownloadsAutomaticallyWithProgressVerifiesAndLoadsOnce() = runBlocking {
        val spec = ModelDownloadManager.ModelSpec("test-auto", "Verum AI", "https://example.invalid/m.gguf", "ab".repeat(32), 100L)
        val fakeFile = File(app.cacheDir, "test-auto-ok.gguf").apply { writeBytes(byteArrayOf(1, 2, 3)) }
        var downloadCalls = 0
        var loadCalls = 0
        val statuses = mutableListOf<ModelProvisionStatus>()
        val outcome = ModelAutoProvisioner.runProvision(
            spec = spec,
            bridgeAvailable = true,
            isRuntimeAvailable = { false },
            isSpecVerified = { false },
            modelFile = { fakeFile },
            download = { _, cb ->
                downloadCalls++
                cb(0.25f); cb(0.6f); cb(1f)
                fakeFile
            },
            load = { f -> if (f == fakeFile) { loadCalls++; true } else false },
            emit = { statuses += it }
        )
        assertTrue(outcome.ready)
        assertTrue(outcome.downloadedNow)
        assertEquals(1, downloadCalls)
        assertEquals(1, loadCalls)
        assertTrue(statuses.any { it.progress == 0.25f })
        assertTrue(statuses.any { it.progress == 0.6f })
        assertEquals(ModelProvisionStatus.State.READY, statuses.last().state)
    }

    @Test
    fun verifiedOnDiskModelLoadsWithoutRedownloadingAndFailureNeverLoadsUnverified() = runBlocking {
        val spec = ModelDownloadManager.ModelSpec("test-v", "Verum AI", "https://example.invalid/v.gguf", "cd".repeat(32), 10L)
        val existing = File(app.cacheDir, "existing-verified.gguf").apply { writeBytes(byteArrayOf(9)) }
        var downloads = 0
        val ready = ModelAutoProvisioner.runProvision(
            spec = spec, bridgeAvailable = true, isRuntimeAvailable = { false },
            isSpecVerified = { true }, modelFile = { existing },
            download = { _, _ -> downloads++; null }, load = { true }
        )
        assertTrue(ready.ready)
        assertFalse(ready.downloadedNow)
        assertEquals(0, downloads)

        var loadAttempts = 0
        val failed = ModelAutoProvisioner.runProvision(
            spec = spec, bridgeAvailable = true, isRuntimeAvailable = { false },
            isSpecVerified = { false }, modelFile = { existing },
            download = { _, _ -> null }, load = { loadAttempts++; true }
        )
        assertFalse(failed.ready)
        assertEquals(ModelProvisionStatus.State.FAILED, failed.status.state)
        assertTrue(failed.status.detail.contains("download failed", ignoreCase = true))
        assertEquals(0, loadAttempts)
    }

    @Test
    fun nativeBridgeMissingLowRamAndAlreadyLoadedPathsNeverHitNetwork() = runBlocking {
        val spec = ModelAutoProvisioner.autoSpecForRam(8)!!
        var downloads = 0
        val noBridge = ModelAutoProvisioner.runProvision(
            spec = spec, bridgeAvailable = false, isRuntimeAvailable = { false },
            isSpecVerified = { false }, modelFile = { File("x") },
            download = { _, _ -> downloads++; null }, load = { true }
        )
        assertFalse(noBridge.ready)
        assertEquals(ModelProvisionStatus.State.SKIPPED, noBridge.status.state)

        val lowRam = ModelAutoProvisioner.runProvision(
            spec = null, bridgeAvailable = true, isRuntimeAvailable = { false },
            isSpecVerified = { false }, modelFile = { File("x") },
            download = { _, _ -> downloads++; null }, load = { true }
        )
        assertFalse(lowRam.ready)

        val already = ModelAutoProvisioner.runProvision(
            spec = spec, bridgeAvailable = true, isRuntimeAvailable = { true },
            isSpecVerified = { false }, modelFile = { File("x") },
            download = { _, _ -> downloads++; null }, load = { true }
        )
        assertTrue(already.ready)
        assertEquals(0, downloads)
    }

    @Test
    fun downloadManagerHandlesResumeFullPartShaMismatchAnd416WithTimeouts() = runBlocking {
        val bytes = ByteArray(4096) { (it % 251).toByte() }
        val sha = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
        val spec = ModelDownloadManager.ModelSpec("dl-test-${System.nanoTime()}", "Test", "https://cdn.test/model.gguf", sha, bytes.size.toLong())

        // Interceptor serves partial content (206) for Range requests and full content for plain requests.
        fun serverClient(intercept: (Request, Int) -> Response? = { _, _ -> null }): OkHttpClient =
            OkHttpClient.Builder()
                .connectTimeout(5, TimeUnit.SECONDS).readTimeout(5, TimeUnit.SECONDS)
                .addInterceptor { chain ->
                    val req = chain.request()
                    val custom = intercept(req, 0)
                    if (custom != null) custom else {
                        val range = req.header("Range")
                        if (range != null) {
                            val start = range.substringAfter("bytes=").substringBefore("-").toInt()
                            if (start >= bytes.size) {
                                Response.Builder().request(req).protocol(Protocol.HTTP_1_1).code(416)
                                    .message("Range Not Satisfiable").body(ByteArray(0).toResponseBody(null)).build()
                            } else {
                                Response.Builder().request(req).protocol(Protocol.HTTP_1_1).code(206)
                                    .message("Partial Content").body(bytes.copyOfRange(start, bytes.size).toResponseBody("application/octet-stream".toMediaType())).build()
                            }
                        } else {
                            Response.Builder().request(req).protocol(Protocol.HTTP_1_1).code(200)
                                .message("OK").body(bytes.toResponseBody("application/octet-stream".toMediaType())).build()
                        }
                    }
                }.build()

        val mgr = ModelDownloadManager(app, serverClient())
        val target = mgr.modelFile(spec)
        val part = File(target.parentFile, "${target.name}.part")
        target.parentFile?.mkdirs()
        target.delete(); part.delete()
        try {
            // 1. Partial resume from half file via 206 succeeds and verifies SHA-256.
            part.writeBytes(bytes.copyOfRange(0, 2000))
            val p1 = mutableListOf<Float>()
            val out = mgr.download(spec) { p1 += it }
            assertEquals(target, out)
            assertTrue(mgr.isVerified(spec))
            assertArrayEquals(bytes, target.readBytes())
            assertTrue(part.delete() || !part.exists())

            // 2. Tamper with stored file -> full re-download restores and verifies.
            target.writeBytes(ByteArray(bytes.size) { 0 })
            val out2 = mgr.download(spec)
            assertEquals(target, out2)
            assertArrayEquals(bytes, target.readBytes())

            // 3. Full-size .part file is promoted by hash without network request.
            target.delete()
            part.writeBytes(bytes)
            var networkCalls = 0
            val offlineMgr = ModelDownloadManager(app, OkHttpClient.Builder()
                .addInterceptor { networkCalls++; throw java.io.IOException("offline") }.build())
            val out3 = offlineMgr.download(spec)
            assertEquals(target, out3)
            assertEquals(0, networkCalls)
        } finally {
            target.delete(); part.delete()
        }
    }

    @Test
    fun aModelThatSeesIsOneDownloadOfTwoFilesAndNeitherPassesForTheWhole() = runBlocking {
        val seeing = ByteArray(1_000) { 3 }
        val reading = ByteArray(3_000) { 5 }
        fun sha(of: ByteArray) = MessageDigest.getInstance("SHA-256").digest(of).joinToString("") { "%02x".format(it) }
        val id = "lfm3test-${System.nanoTime()}"
        val spec = ModelDownloadManager.ModelSpec(id, "Test", "https://cdn.test/model.gguf", sha(reading), 3_000L,
            pictures = ModelDownloadManager.ModelSpec("$id-pictures", "Test", "https://cdn.test/pictures.gguf", sha(seeing), 1_000L))
        assertEquals(4_000L, spec.totalBytes)
        val asked = mutableListOf<String>()
        var modelThere = false
        val manager = ModelDownloadManager(app, OkHttpClient.Builder().addInterceptor {
            val name = it.request().url.encodedPath
            asked += name
            val there = name == "/pictures.gguf" || modelThere
            Response.Builder().request(it.request()).protocol(Protocol.HTTP_1_1).code(if (there) 200 else 503).message("x")
                .body((if (!there) ByteArray(0) else if (name == "/pictures.gguf") seeing else reading).toResponseBody(null)).build()
        }.build())
        val files = listOf(manager.modelFile(spec), manager.modelFile(spec.pictures!!))
        try {
            assertNull(manager.downloadAll(spec))
            assertFalse(manager.isComplete(spec))
            assertNull("the part that sees is never loaded as the model", com.verumomnis.forensic.llm.LlamaCppGemma3Runtime.discover(app.filesDir))
            assertEquals("only the rest needs room", 3_000L, manager.missingBytes(spec))
            modelThere = true
            val shown = mutableListOf<Float>()
            assertEquals(files[0], manager.downloadAll(spec) { shown += it })
            assertTrue(manager.isComplete(spec))
            assertEquals("the first file is not fetched twice", listOf("/pictures.gguf", "/model.gguf", "/model.gguf"), asked)
            assertEquals(shown.sorted(), shown)
            assertEquals(1f, shown.last(), 0.001f)
            files[1].writeBytes(ByteArray(1_000))
            assertFalse(ModelDownloadManager(app).isComplete(spec))
        } finally {
            files.forEach { it.delete(); File("${it.path}.part").delete() }
        }
    }

    @Test
    fun theTextOnlyModelOfAnEarlierVersionIsNotUsedAgain() {
        val old = File(File(app.filesDir, "models").apply { mkdirs() }, ModelCatalog.EARLIER_LFM3_FILE).apply { writeBytes(ByteArray(10)) }
        try {
            assertNull(com.verumomnis.forensic.llm.LlamaCppGemma3Runtime.discover(app.filesDir))
            assertEquals("turning the AI off removes it too", 10L, ModelAutoProvisioner.storedBytes(app))
        } finally {
            old.delete()
        }
        val half = File(old.parentFile, "${ModelCatalog.LFM3.id}.gguf").apply { writeBytes(ByteArray(10)) }
        try {
            assertNull(com.verumomnis.forensic.llm.LlamaCppGemma3Runtime.discover(app.filesDir))
        } finally {
            half.delete()
        }
        assertEquals(1_252_647_520L, ModelCatalog.LFM3.totalBytes)
    }

    private val gigabyte = ModelDownloadManager.ModelSpec("test-gb", "Verum AI", "https://example.invalid/g.gguf", "ab".repeat(32), 1_049_615_680L)

    private suspend fun provision(
        mayDownload: () -> Boolean = { true },
        connected: Boolean = true,
        failure: ModelDownloadManager.Failure? = null,
        seen: MutableList<ModelProvisionStatus> = mutableListOf(),
        download: suspend ((Float) -> Unit) -> File?
    ) = ModelAutoProvisioner.runProvision(
        spec = gigabyte, bridgeAvailable = true, isRuntimeAvailable = { false },
        isSpecVerified = { false }, modelFile = { File("x") },
        download = { _, progress -> download(progress) }, load = { true },
        mayDownload = mayDownload, connected = { connected }, downloadFailure = { failure },
        emit = { seen += it }
    )

    @Test
    fun theDownloadSaysHowMuchOfTheModelHasArrived() = runBlocking {
        val seen = mutableListOf<ModelProvisionStatus>()
        provision(seen = seen) { progress -> progress(0.43f); File("x") }
        assertTrue(seen.any { it.detail == "Downloading the AI model: 43% (451 MB of 1,050 MB)" })
    }

    @Test
    fun mobileDataIsNotUsedUntilThePersonSaysYes() = runBlocking {
        var downloads = 0
        val waiting = provision(mayDownload = { false }) { downloads++; File("x") }
        assertEquals(ModelProvisionStatus.State.WAITING_FOR_WIFI, waiting.status.state)
        assertEquals(0, downloads)
        assertTrue(waiting.status.detail.contains("1,050 MB"))

        // Wi-Fi that turns into mobile data part way is a wait, not a failure.
        var onWifi = true
        val moved = provision(mayDownload = { onWifi }) { onWifi = false; null }
        assertEquals(ModelProvisionStatus.State.WAITING_FOR_WIFI, moved.status.state)
    }

    @Test
    fun aFailedDownloadSaysWhy() = runBlocking {
        val refused = provision(
            failure = ModelDownloadManager.Failure("The download site refused the request (error 404).", false)
        ) { null }
        assertEquals(ModelProvisionStatus.State.FAILED, refused.status.state)
        assertTrue(refused.status.detail.contains("error 404"))
        assertFalse(refused.canRetry)

        val offline = provision(connected = false) { fail("no download without a connection"); null }
        assertTrue(offline.status.detail.contains("no internet connection"))
        assertTrue(offline.canRetry)
    }

    private fun outcome(state: ModelProvisionStatus.State, canRetry: Boolean = false) =
        ModelProvisionOutcome(state == ModelProvisionStatus.State.READY, ModelProvisionStatus(state, 0f, state.name), canRetry = canRetry)

    @Test
    fun aReportWaitsForWifiOrForThePersonAndNeverForEver() = runBlocking {
        val waiting = outcome(ModelProvisionStatus.State.WAITING_FOR_WIFI)
        var wifi = false
        val afterWifi = ModelAutoProvisioner.provisionForReport(
            ensure = { if (wifi) outcome(ModelProvisionStatus.State.READY) else waiting },
            withoutAi = { false }, mayDownload = { wifi }, pause = { wifi = true }
        )
        assertTrue(afterWifi.ready)

        var skip = false
        val chosen = ModelAutoProvisioner.provisionForReport(
            ensure = { waiting }, withoutAi = { skip }, mayDownload = { false }, pause = { skip = true }
        )
        assertFalse(chosen.ready)
        assertTrue(chosen.status.detail.contains("You chose"))

        var paused = 0L
        val timedOut = ModelAutoProvisioner.provisionForReport(
            ensure = { waiting }, withoutAi = { false }, mayDownload = { false }, pause = { paused += it }
        )
        assertFalse(timedOut.ready)
        assertEquals(ModelAutoProvisioner.REPORT_MAX_WAIT_MS, paused)
    }

    @Test
    fun aReportTriesADroppedDownloadAgainButNotARefusedOne() = runBlocking {
        var tries = 0
        val recovered = ModelAutoProvisioner.provisionForReport(
            ensure = { if (++tries < 3) outcome(ModelProvisionStatus.State.FAILED, canRetry = true) else outcome(ModelProvisionStatus.State.READY) },
            withoutAi = { false }, mayDownload = { true }, pause = {}
        )
        assertTrue(recovered.ready)

        tries = 0
        val gaveUp = ModelAutoProvisioner.provisionForReport(
            ensure = { tries++; outcome(ModelProvisionStatus.State.FAILED, canRetry = true) },
            withoutAi = { false }, mayDownload = { true }, pause = {}
        )
        assertFalse(gaveUp.ready)
        assertEquals(4, tries)

        tries = 0
        ModelAutoProvisioner.provisionForReport(
            ensure = { tries++; outcome(ModelProvisionStatus.State.FAILED) },
            withoutAi = { false }, mayDownload = { true }, pause = {}
        )
        assertEquals(1, tries)
    }

    @Test
    fun aStoppedDownloadKeepsItsPartAndARefusalIsNamed() = runBlocking {
        val spec = gigabyte.copy(id = "stop-test-${System.nanoTime()}", sizeBytes = 400_000L)
        fun manager(code: Int, body: () -> ResponseBody) = ModelDownloadManager(app, OkHttpClient.Builder().addInterceptor {
            Response.Builder().request(it.request()).protocol(Protocol.HTTP_1_1).code(code).message("x").body(body()).build()
        }.build())
        // Slow enough for the connection to be checked while bytes arrive.
        val slow = object : okio.Source {
            private var sent = 0
            override fun read(sink: okio.Buffer, byteCount: Long): Long {
                if (sent >= 400_000) return -1
                Thread.sleep(300)
                sink.write(ByteArray(8_000)); sent += 8_000
                return 8_000
            }
            override fun timeout() = okio.Timeout.NONE
            override fun close() = Unit
        }
        val moving = manager(200) { slow.buffer().asResponseBody(null, 400_000L) }
        val part = File(moving.modelFile(spec).parentFile, "${spec.id}.gguf.part")
        try {
            assertNull(moving.download(spec, mayContinue = { false }))
            assertEquals("The phone moved off Wi-Fi.", moving.lastFailure!!.reason)
            assertTrue("the part already fetched is kept", part.length() in 1L until 400_000L)
        } finally {
            part.delete()
        }

        val missing = manager(404) { ByteArray(0).toResponseBody(null) }
        assertNull(missing.download(spec))
        assertTrue(missing.lastFailure!!.reason.contains("404"))
        assertFalse(missing.lastFailure!!.canRetry)
    }

    private fun network(type: Int) = org.robolectric.shadows.ShadowNetworkInfo.newInstance(
        android.net.NetworkInfo.DetailedState.CONNECTED, type, 0, true, android.net.NetworkInfo.State.CONNECTED
    )

    @Test
    fun thePhoneDecidesWhatCountsAsMobileData() {
        val connectivity = app.getSystemService(android.content.Context.CONNECTIVITY_SERVICE) as android.net.ConnectivityManager
        val shadow = org.robolectric.Shadows.shadowOf(connectivity)
        shadow.setActiveNetworkInfo(network(android.net.ConnectivityManager.TYPE_MOBILE))
        assertEquals(ModelDownloadPolicy.Connection.MOBILE_DATA, ModelDownloadPolicy.connection(app))
        assertFalse(ModelDownloadPolicy.mayDownload(app))
        ModelDownloadPolicy.setMobileDataAllowed(app, true)
        assertTrue(ModelDownloadPolicy.mayDownload(app))
        ModelDownloadPolicy.setMobileDataAllowed(app, false)
        shadow.setActiveNetworkInfo(network(android.net.ConnectivityManager.TYPE_WIFI))
        assertEquals(ModelDownloadPolicy.Connection.WIFI, ModelDownloadPolicy.connection(app))
        assertTrue(ModelDownloadPolicy.mayDownload(app))
        shadow.setDefaultNetworkActive(false)
        assertEquals(ModelDownloadPolicy.Connection.NONE, ModelDownloadPolicy.connection(app))
    }
}
