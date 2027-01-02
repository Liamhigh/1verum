package com.verumomnis.forensic.engine.ai

/** The parts of a report that need the on-device AI, in the order they run. */
enum class AiStage { LOOKING, READING, COMPARING, CHECKING, WRITING }

/**
 * Lets the caller follow the AI part of a scan and end it early. The engine never reads a
 * clock: how long the AI may take is the caller's decision, made in [mayStart].
 */
interface AiRunControl {
    /**
     * True when there may not be time for every page. The engine then reads the pages with
     * the most dates and figures first, so the time goes where a contradiction can be.
     */
    val limited: Boolean

    /** Asked before every AI call. False: no more calls of this stage. */
    fun mayStart(stage: AiStage): Boolean

    /** An AI call is about to start: [done] of [total] in this stage are finished. */
    fun starting(stage: AiStage, done: Int, total: Int, page: Int? = null)

    /** True when the AI part was ended, so an empty answer is not the model's failure. */
    fun ended(): Boolean

    /** Why the AI part ended early, as a sentence for the report. */
    fun endReason(): String

    /** How many of the pages that hold text the AI read in full. */
    fun pagesRead(read: Int, withText: Int)
}

/** No limit: every selected window is read. */
object UnlimitedAiRun : AiRunControl {
    override val limited = false
    override fun mayStart(stage: AiStage) = true
    override fun starting(stage: AiStage, done: Int, total: Int, page: Int?) = Unit
    override fun ended() = false
    override fun endReason() = ""
    override fun pagesRead(read: Int, withText: Int) = Unit
}
