package com.verumomnis.forensic.engine.llm

/**
 * Raw JNI declarations for the native inference bridge (voinference_jni.cpp -> llama.cpp).
 * See [LlamaModel] for the higher-level, lifecycle-safe wrapper the rest of the app uses.
 */
internal object LlamaBridge {

    /** True once the native library has loaded successfully; false if the .so is missing. */
    val isAvailable: Boolean = try {
        System.loadLibrary("voinference")
        true
    } catch (_: UnsatisfiedLinkError) {
        false
    }

    /**
     * Where Android unpacked the app's native libraries. The bridge picks the processor build
     * this phone can run from here. Set by VerumApplication before any model is loaded.
     */
    @Volatile
    var libraryDir: String = ""

    /**
     * Where the model's memory of the governing text is saved, so a phone reads it once and
     * not for every report. Private to the app; no evidence is ever in it. Empty: not saved.
     */
    @Volatile
    var memoryDir: String = ""

    /**
     * Loads a GGUF model file. Returns an opaque native handle, or 0 on failure.
     * All text crosses as UTF-8 bytes; see voinference_jni.cpp.
     */
    external fun nativeLoadModel(modelPath: ByteArray, nCtx: Int, nGpuLayers: Int, libraryDir: ByteArray, keepPath: ByteArray): Long

    /**
     * Blocking, greedy (deterministic) text completion. [cuts] are byte offsets in [prompt]
     * where governing text that later calls repeat word for word ends; the model keeps its
     * memory of it. Null when nothing was generated: failed, too long, or stopped.
     */
    external fun nativeGenerate(handle: Long, prompt: ByteArray, cuts: IntArray, maxTokens: Int): ByteArray?

    /** Reads [prompt] for a form that [nativeAdd], [nativeWrite] and [nativeChoose] then fill in; see [AnswerForm]. */
    external fun nativeBegin(handle: Long, prompt: ByteArray, cuts: IntArray, maxTokens: Int): Boolean
    external fun nativeAdd(handle: Long, text: ByteArray): Boolean
    external fun nativeWrite(handle: Long, maxTokens: Int): ByteArray?
    external fun nativeChoose(handle: Long, options: Array<ByteArray>): Int

    /** Loads the part of the model that sees pictures, from its own file; [nativeClosePictures] frees it. */
    external fun nativeOpenPictures(handle: Long, path: ByteArray): Boolean
    external fun nativeClosePictures(handle: Long)

    /** Reads a picture ([rgb]: three bytes a point) and the question after it; the answer is then taken as from a form. */
    external fun nativeLook(handle: Long, rgb: ByteArray, width: Int, height: Int, question: ByteArray, maxTokens: Int): Boolean

    /** The fields of [GenerationProgress], in order. */
    external fun nativeProgress(handle: Long): IntArray

    /** Ends the running generation, and every later one until it is called with false. */
    external fun nativeStop(handle: Long, stop: Boolean)

    /** Frees the model and context associated with [handle]. Safe to call once per handle. */
    external fun nativeFree(handle: Long)
}
