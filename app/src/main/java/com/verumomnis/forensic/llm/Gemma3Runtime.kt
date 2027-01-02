package com.verumomnis.forensic.llm

/**
 * On-device Gemma 3 inference seam for the G3 Hybrid Report Pipeline (GHRP).
 *
 * The deterministic engine never depends on this being available: every
 * consumer must treat an unavailable runtime (or a null generation) as
 * "fall back to the deterministic output". The runtime is only ever additive —
 * narrative appendices and G3-raised candidates — and never contributes to
 * the sealed report body.
 */
interface Gemma3Runtime {

    /** Model identifier recorded in provenance metadata (e.g. "gemma-3-4b-it"). */
    val modelName: String

    /** True only when a model is loaded and inference can actually run. */
    fun isAvailable(): Boolean

    /**
     * Run one bounded generation. Returns null when the runtime is
     * unavailable or inference fails; callers must fall back deterministically.
     */
    fun generate(prompt: String, maxTokens: Int = 1024): String?

    /**
     * As above. [cuts] are character offsets in [prompt] where governing text that later
     * calls repeat word for word ends, so the runtime can keep it instead of reading it again.
     */
    fun generate(prompt: String, maxTokens: Int, cuts: List<Int>): String? = generate(prompt, maxTokens)

    /** True when [fill] works. A runtime that cannot fill in a form is asked for free text instead. */
    val fillsForms: Boolean get() = false

    /** See [com.verumomnis.forensic.engine.llm.LlamaModel.fill]. */
    fun <T> fill(prompt: String, maxTokens: Int, cuts: List<Int>, fill: (com.verumomnis.forensic.engine.llm.AnswerForm) -> T): T? = null

    /** Gets the runtime ready to see pictures until [closePictures]. False when it cannot. */
    fun openPictures(): Boolean = false
    fun closePictures() = Unit

    /** See [com.verumomnis.forensic.engine.llm.LlamaModel.look]. */
    fun <T> look(picture: com.verumomnis.forensic.engine.PagePicture, question: String, answer: (com.verumomnis.forensic.engine.llm.AnswerForm) -> T): T? = null

    /** How far the running generation is, or null when the runtime cannot say. */
    fun progress(): com.verumomnis.forensic.engine.llm.GenerationProgress? = null

    /** Ends the running generation, and refuses new ones until set back to false. */
    fun setStopped(stopped: Boolean) = Unit
}

/** Default runtime when no model is installed: always unavailable. */
object UnavailableGemma3Runtime : Gemma3Runtime {
    override val modelName: String = "gemma-3-4b-it"
    override fun isAvailable(): Boolean = false
    override fun generate(prompt: String, maxTokens: Int): String? = null
}

/**
 * App-wide runtime holder. [MainActivity] installs a real llama.cpp-backed
 * runtime here when a Gemma 3 GGUF model is present on the device; tests may
 * install a fake. Everything else reads through this provider so the engine
 * stays pure Kotlin and unit-testable off-device.
 */
object Gemma3RuntimeProvider {
    @Volatile
    var runtime: Gemma3Runtime = UnavailableGemma3Runtime
}
