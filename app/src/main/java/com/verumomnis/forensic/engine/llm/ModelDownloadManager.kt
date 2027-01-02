package com.verumomnis.forensic.engine.llm

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/**
 * Downloads on-device model files, verifying SHA-256 before they're ever handed to
 * [LlamaModel.load] (ON_DEVICE_LLM_ARCHITECTURE.md section 6: "If a model fails
 * verification, the app refuses to load it and prompts for re-download").
 */
class ModelDownloadManager(
    private val context: Context,
    private val client: OkHttpClient = defaultClient()
) {
    data class ModelSpec(
        val id: String,
        val displayName: String,
        val url: String,
        val sha256: String,
        val sizeBytes: Long,
        /** The part of this model that sees pictures, where it has one. */
        val pictures: ModelSpec? = null
    ) {
        val totalBytes: Long get() = sizeBytes + (pictures?.sizeBytes ?: 0L)
    }

    /** Why the last [download] gave no file, in words for the person, and whether trying again can help. */
    data class Failure(val reason: String, val canRetry: Boolean)

    @Volatile
    var lastFailure: Failure? = null
        private set

    fun modelFile(spec: ModelSpec): File = File(modelsDir(), "${spec.id}.gguf")

    /**
     * True only if the file exists AND its SHA-256 matches — a size-only check isn't enough.
     * Positive full-hash verifications are memoised per process by (path, length, mtime) so
     * progress screens do not re-hash a multi-gigabyte model on every status tick; any file
     * change invalidates the memo automatically. A file is always hashed once per process
     * before it is trusted.
     */
    fun isVerified(spec: ModelSpec): Boolean {
        val file = modelFile(spec)
        if (!file.exists() || file.length() != spec.sizeBytes || spec.sizeBytes <= 0L) return false
        val key = "${file.absolutePath}|${spec.sha256.lowercase()}"
        val stamp = "${file.length()}:${file.lastModified()}"
        if (verifiedStamps[key] == stamp) return true
        val ok = verifyHash(file, spec.sha256)
        if (ok) verifiedStamps[key] = stamp else verifiedStamps.remove(key)
        return ok
    }

    /** True only if every file of the model is there and verified. */
    fun isComplete(spec: ModelSpec): Boolean = isVerified(spec) && spec.pictures?.let(::isVerified) != false

    /** The bytes of the model that are not on the phone yet. */
    fun missingBytes(spec: ModelSpec): Long {
        val here = if (isVerified(spec)) spec.sizeBytes else File(modelsDir(), "${spec.id}.gguf.part").length().coerceAtMost(spec.sizeBytes)
        return spec.sizeBytes - here + (spec.pictures?.let(::missingBytes) ?: 0L)
    }

    /** [download] for every file of the model. The model itself comes last, so where it stands the rest does too. */
    suspend fun downloadAll(
        spec: ModelSpec, mayContinue: () -> Boolean = { true }, onProgress: (Float) -> Unit = {}
    ): File? {
        var before = 0L
        spec.pictures?.let { part ->
            download(part, mayContinue) { onProgress((it * part.sizeBytes / spec.totalBytes.toDouble()).toFloat()) } ?: return null
            before = part.sizeBytes
        }
        return download(spec, mayContinue) { onProgress(((before + it.toDouble() * spec.sizeBytes) / spec.totalBytes).toFloat()) }
    }

    /**
     * Downloads and verifies [spec], reporting 0f..1f progress. Returns the verified file on
     * success. A file that does not match its hash is deleted; a dropped connection keeps the
     * part already fetched so the next attempt resumes. Either way this returns null — it never
     * hands back an unverified file — and [lastFailure] says why. [mayContinue] is asked while
     * bytes arrive, so a move from Wi-Fi to mobile data stops the download.
     */
    suspend fun download(
        spec: ModelSpec,
        mayContinue: () -> Boolean = { true },
        onProgress: (Float) -> Unit = {}
    ): File? =
        withContext(Dispatchers.IO) {
            lastFailure = null
            if (spec.sizeBytes <= 0L || spec.url.isBlank()) return@withContext null
            // Do not use the memoised isVerified() here. A same-size overwrite can keep
            // the same length and modification time, so the memo would treat a tampered
            // file as verified and skip the re-download.
            val existing = modelFile(spec)
            if (existing.isFile && existing.length() == spec.sizeBytes && verifyHash(existing, spec.sha256)) {
                onProgress(1f)
                return@withContext existing
            }

            val target = modelFile(spec)
            val tmp = File(target.parentFile, "${target.name}.part")
            target.parentFile?.mkdirs()

            var already = if (tmp.exists()) tmp.length() else 0L
            if (already > spec.sizeBytes) {
                tmp.delete()
                already = 0L
            }

            // A complete-size partial only needs its SHA-256 check; never re-request it.
            if (already == spec.sizeBytes) {
                if (verifyHash(tmp, spec.sha256)) {
                    if (target.exists()) target.delete()
                    return@withContext promote(tmp, target, spec.sha256, onProgress)
                }
                tmp.delete()
                already = 0L
            }

            fetchIntoPartial(spec, tmp, target, already, mayContinue, onProgress)
        }

    private fun fetchIntoPartial(
        spec: ModelSpec,
        tmp: File,
        target: File,
        already: Long,
        mayContinue: () -> Boolean,
        onProgress: (Float) -> Unit
    ): File? {
        val builder = Request.Builder().url(spec.url)
        if (already > 0) builder.header("Range", "bytes=$already-")

        try {
            client.newCall(builder.build()).execute().use { response ->
                if (response.code == HTTP_RANGE_NOT_SATISFIABLE) {
                    tmp.delete()
                    return failed("The download has to start again.", canRetry = true)
                }
                if (!response.isSuccessful) {
                    return failed(
                        "The download site refused the request (error ${response.code}).",
                        canRetry = response.code >= 500 || response.code == 429
                    )
                }
                val body = response.body ?: return failed("The download site sent nothing.", canRetry = true)

                val resuming = already > 0 && response.code == HTTP_PARTIAL
                val startedAt = if (resuming) already else 0L
                val total = body.contentLength().takeIf { it > 0 }?.plus(startedAt)
                    ?: spec.sizeBytes

                body.byteStream().use { input ->
                    java.io.FileOutputStream(tmp, resuming).use { output ->
                        val buffer = ByteArray(DOWNLOAD_BUFFER_BYTES)
                        var readTotal = startedAt
                        var checkedAt = System.nanoTime()
                        while (true) {
                            val read = input.read(buffer)
                            if (read == -1) break
                            output.write(buffer, 0, read)
                            readTotal += read
                            onProgress((readTotal.toFloat() / total).coerceIn(0f, 1f))
                            if (System.nanoTime() - checkedAt >= CONNECTION_CHECK_NANOS) {
                                if (!mayContinue()) {
                                    return failed("The phone moved off Wi-Fi.", canRetry = true)
                                }
                                checkedAt = System.nanoTime()
                            }
                        }
                        output.fd.sync()
                    }
                }
            }
        } catch (_: Exception) {
            // Keep the partial so the next attempt resumes instead of restarting.
            return failed("The connection dropped.", canRetry = true)
        }

        if (!verifyHash(tmp, spec.sha256)) {
            tmp.delete()
            return failed("The downloaded file was not the expected one, so it was deleted.", canRetry = false)
        }
        return promote(tmp, target, spec.sha256, onProgress)
    }

    private fun failed(reason: String, canRetry: Boolean): File? {
        lastFailure = Failure(reason, canRetry)
        return null
    }

    private fun promote(tmp: File, target: File, expectedSha256: String, onProgress: (Float) -> Unit): File? {
        if (target.exists() && !target.delete()) return null
        if (tmp.renameTo(target)) {
            onProgress(1f)
            return target
        }
        return runCatching {
            tmp.copyTo(target, overwrite = true)
            tmp.delete()
            if (verifyHash(target, expectedSha256)) {
                onProgress(1f)
                target
            } else {
                target.delete()
                null
            }
        }.getOrNull()
    }

    private fun modelsDir(): File = File(context.filesDir, "models")

    private fun verifyHash(file: File, expectedSha256: String): Boolean {
        if (!file.exists()) return false
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(DOWNLOAD_BUFFER_BYTES)
            while (true) {
                val read = input.read(buffer)
                if (read == -1) break
                digest.update(buffer, 0, read)
            }
        }
        val hex = digest.digest().joinToString("") { "%02x".format(it) }
        return hex.equals(expectedSha256, ignoreCase = true)
    }

    companion object {
        private val verifiedStamps = ConcurrentHashMap<String, String>()

        private fun defaultClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(30, TimeUnit.SECONDS)
            .readTimeout(120, TimeUnit.SECONDS)
            .writeTimeout(60, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
            .build()

        private const val HTTP_PARTIAL = 206
        private const val HTTP_RANGE_NOT_SATISFIABLE = 416
        private const val CONNECTION_CHECK_NANOS = 500_000_000L
        private const val DOWNLOAD_BUFFER_BYTES = 1 shl 16
    }
}
