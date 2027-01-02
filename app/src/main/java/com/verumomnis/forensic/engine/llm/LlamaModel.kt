package com.verumomnis.forensic.engine.llm

import com.verumomnis.forensic.engine.PagePicture
import com.verumomnis.forensic.engine.ReportWriter
import com.verumomnis.forensic.engine.Gemma3ReportWriter
import com.verumomnis.forensic.model.ForensicFindings
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

/**
 * What a running completion has done. [promptRead], [promptTotal] and [written] count tokens of
 * this call; the first [governingTotal] of them are the instructions. The rest counts since the
 * model was loaded: [governingMillis] is the time spent reading the instructions.
 */
data class GenerationProgress(
    val promptRead: Int = 0, val promptTotal: Int = 0, val written: Int = 0, val governingTotal: Int = 0,
    val governingMillis: Int = 0,
    val allRead: Int = 0, val allReadMillis: Int = 0, val allWritten: Int = 0, val allWrittenMillis: Int = 0
)

/**
 * An answer with fixed parts. [add] puts words in it, [write] is the model's own text up to a closing
 * quotation mark or [maxTokens], where it ends in "…", and [choose] is the option the model picks, which is then added whole.
 */
interface AnswerForm {
    fun add(text: String)
    fun write(maxTokens: Int): String
    fun choose(options: List<String>): Int
}

/**
 * A loaded on-device GGUF model (llama.cpp), lifecycle-managed on the Kotlin side.
 * Loading and generation are both blocking/synchronous — callers running this off the
 * main thread is their responsibility (see [Gemma3NativeReportWriter], [VerumViewModel]).
 */
class LlamaModel private constructor(private var handle: Long, val name: String, private val picturesFile: File) : AutoCloseable {

    private val closed = AtomicBoolean(false)

    /**
     * Serialises native generation. llama.cpp holds ONE context per model handle
     * and is not re-entrant: two concurrent `nativeGenerate` calls on the same
     * handle corrupt that context and the second caller hangs. This was reachable
     * in normal use — `adoptFallbackCommunicator()` deliberately points the chat
     * communicator at the report-writer model when only one model is installed,
     * so asking a question while a report was being written put two generations
     * on one handle and the conversation froze. Callers now queue instead.
     */
    private val generationLock = Any()

    /** Held by whoever reads [progress] or stops the model, so neither can meet a freed handle. */
    private val handleLock = Any()

    /**
     * Blocking, deterministic (greedy) text completion. Empty string if generation fails or is
     * stopped. [cuts] are character offsets in [prompt] where governing text that later calls
     * repeat word for word ends: the model keeps its memory of it and does not read it again.
     */
    fun complete(prompt: String, maxTokens: Int = 768, cuts: List<Int> = emptyList()): String {
        if (closed.get()) return ""
        return synchronized(generationLock) {
            if (closed.get()) return@synchronized ""
            try {
                LlamaBridge.nativeGenerate(
                    handle, prompt.toByteArray(Charsets.UTF_8), byteCuts(prompt, cuts), maxTokens
                )?.toString(Charsets.UTF_8).orEmpty()
            } catch (_: Exception) {
                ""
            }
        }
    }

    /**
     * As [complete], but the model fills in a form instead of writing freely: [fill] says what is
     * fixed, what the model writes and what it picks. Null if the form could not be filled to its end.
     */
    fun <T> fill(prompt: String, maxTokens: Int, cuts: List<Int>, fill: (AnswerForm) -> T): T? = synchronized(generationLock) {
        if (closed.get()) return@synchronized null
        try {
            if (!LlamaBridge.nativeBegin(handle, prompt.toByteArray(Charsets.UTF_8), byteCuts(prompt, cuts), maxTokens)) null
            else fill(NativeForm(handle))
        } catch (_: FormEnded) {
            null
        }
    }

    private var lookers = 0

    /** Loads the part of the model that sees, if its file is on the phone. It takes about 400 MB until [closePictures]. */
    fun openPictures(): Boolean = synchronized(generationLock) {
        (!closed.get() && picturesFile.isFile && LlamaBridge.nativeOpenPictures(handle, picturesFile.absolutePath.toByteArray(Charsets.UTF_8)))
            .also { if (it) lookers++ }
    }

    fun closePictures() = synchronized(generationLock) {
        // Two reports can be at work; the last one to finish closes it.
        if (lookers > 0) lookers--
        if (lookers == 0 && !closed.get()) LlamaBridge.nativeClosePictures(handle)
    }

    /** Asks [question] about one picture; [answer] takes the answer as in [fill]. Null if it could not be read. */
    fun <T> look(picture: PagePicture, question: String, answer: (AnswerForm) -> T): T? = synchronized(generationLock) {
        if (closed.get()) return@synchronized null
        try {
            if (!LlamaBridge.nativeLook(handle, picture.rgb, picture.width, picture.height, question.toByteArray(Charsets.UTF_8), ANSWER_TOKENS)) null
            else answer(NativeForm(handle))
        } catch (_: FormEnded) {
            null
        }
    }

    private class FormEnded : RuntimeException()

    private class NativeForm(private val handle: Long) : AnswerForm {
        override fun add(text: String) {
            if (!LlamaBridge.nativeAdd(handle, text.toByteArray(Charsets.UTF_8))) throw FormEnded()
        }

        override fun write(maxTokens: Int): String =
            (LlamaBridge.nativeWrite(handle, maxTokens) ?: throw FormEnded()).toString(Charsets.UTF_8)

        override fun choose(options: List<String>): Int =
            LlamaBridge.nativeChoose(handle, Array(options.size) { options[it].toByteArray(Charsets.UTF_8) })
                .also { if (it < 0) throw FormEnded() }
    }

    private fun byteCuts(prompt: String, cuts: List<Int>): IntArray = cuts.filter { it in 1 until prompt.length }
        .map { prompt.substring(0, it).toByteArray(Charsets.UTF_8).size }.toIntArray()

    /** How far the running completion is; safe to call from any thread. */
    fun progress(): GenerationProgress = synchronized(handleLock) {
        if (handle == 0L) return@synchronized GenerationProgress()
        val values = LlamaBridge.nativeProgress(handle)
        GenerationProgress(
            values[0], values[1], values[2], values[3], values[4], values[5], values[6], values[7], values[8]
        )
    }

    /** Ends the running completion at once, and refuses later ones until set back to false. */
    fun setStopped(stopped: Boolean) = synchronized(handleLock) {
        if (handle != 0L) LlamaBridge.nativeStop(handle, stopped)
    }

    override fun close() {
        if (closed.compareAndSet(false, true)) {
            // Freeing while a generation is in flight would pull the context out
            // from under the native call, so wait for it to finish first.
            synchronized(generationLock) {
                synchronized(handleLock) {
                    LlamaBridge.nativeFree(handle)
                    handle = 0
                }
            }
        }
    }

    companion object {
        /**
         * Loads [modelFile] with a context window of [nCtx] tokens. [nGpuLayers] offloads
         * that many transformer layers to GPU (0 = CPU-only, safest default across devices;
         * a negative value offloads all layers).
         *
         * Returns null if the native library isn't available (.so not built for this ABI)
         * or the model fails to load (missing/corrupt file, insufficient RAM) — callers must
         * fall back to the existing deterministic (no-model) behaviour, never fabricate.
         */
        fun load(modelFile: File, name: String, nCtx: Int = 16384, nGpuLayers: Int = 0): LlamaModel? {
            if (!LlamaBridge.isAvailable || !modelFile.exists()) return null
            val handle = try {
                LlamaBridge.nativeLoadModel(
                    modelFile.absolutePath.toByteArray(Charsets.UTF_8), nCtx, nGpuLayers,
                    LlamaBridge.libraryDir.toByteArray(Charsets.UTF_8),
                    memoryFile(modelFile).toByteArray(Charsets.UTF_8)
                )
            } catch (_: Exception) {
                0L
            }
            if (handle == 0L) return null
            return LlamaModel(handle, name, picturesFileOf(modelFile))
        }

        private const val ANSWER_TOKENS = 64

        /** The part of a model that sees stands beside it, under its name. */
        fun picturesFileOf(modelFile: File) = File(modelFile.parentFile, modelFile.nameWithoutExtension + PICTURES + ".gguf")

        const val PICTURES = "-pictures"

        /** One file for each model. Those of models no longer used are removed. */
        private fun memoryFile(modelFile: File): String {
            val dir = LlamaBridge.memoryDir.takeIf { it.isNotBlank() }?.let(::File) ?: return ""
            if (!dir.isDirectory && !dir.mkdirs()) return ""
            val name = "${modelFile.name}-${modelFile.length()}.memory"
            dir.listFiles()?.filterNot { it.name.startsWith(name) }?.forEach { it.delete() }
            return File(dir, name).absolutePath
        }
    }
}

/**
 * Real Gemma 3 narrative writer: builds the same structured prompt as [Gemma3ReportWriter]
 * (PROMPT.md Section 7) but runs it through a loaded native model instead of returning the
 * prompt text itself. Falls back to [Gemma3ReportWriter]'s prompt-echo behaviour if the
 * model produces no output, so the report body is never silently blank.
 */
class Gemma3NativeReportWriter(private val model: LlamaModel) : ReportWriter {
    override fun writeNarrative(findings: ForensicFindings, caseName: String, findingsJsonPath: String): String {
        val prompt = Gemma3ReportWriter.buildPrompt(findings, caseName, findingsJsonPath)
        val generated = model.complete(prompt).trim()
        return generated.ifEmpty { prompt }
    }
}
