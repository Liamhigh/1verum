package com.verumomnis.forensic.work

import com.verumomnis.forensic.engine.ai.AiRunControl
import com.verumomnis.forensic.engine.ai.AiStage
import com.verumomnis.forensic.engine.llm.GenerationProgress
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException

/**
 * The AI part of one report: how long it may take, how far it is, and how it is ended.
 *
 * On a phone the AI needs from under a minute to several minutes for each page, so a long
 * file cannot be read to the end. It gets [limitMillis] in all. Each stage may start new
 * work only until its share of that time is used, so there is time left to check what was
 * found. Time a stage does not need passes to the next.
 */
class ReportAiRun(
    private val limitMillis: Long = LIMIT_MILLIS,
    private val clock: () -> Long = { System.nanoTime() / 1_000_000 },
    private val setModelStopped: (Boolean) -> Unit = {}
) : AiRunControl {
    private enum class End { NONE, TIME, USER, ABANDONED }

    /** When the AI was first needed: the other checks run before it and do not use its time. */
    @Volatile private var startedAt: Long? = null
    @Volatile private var end = End.NONE
    @Volatile private var stage = AiStage.READING
    @Volatile private var done = 0
    @Volatile private var total = 0
    @Volatile private var page: Int? = null
    @Volatile private var pagesRead = -1
    @Volatile private var pagesWithText = 0

    override val limited = true

    private fun elapsed() = startedAt?.let { clock() - it } ?: 0L

    override fun mayStart(stage: AiStage): Boolean {
        if (startedAt == null) startedAt = clock()
        checkTime()
        if (end == End.ABANDONED) throw CancellationException("Report work was stopped.")
        return end == End.NONE && elapsed() < limitMillis * share(stage) / 100
    }

    override fun starting(stage: AiStage, done: Int, total: Int, page: Int?) {
        this.done = done
        this.total = total
        this.page = page
        this.stage = stage
    }

    override fun ended() = end != End.NONE

    override fun endReason() = if (end == End.USER) {
        "The person making the report chose to finish it at that point."
    } else {
        "The AI has ${limitMillis / 60_000} minutes for each report on this phone, and the time for this step ran out."
    }

    override fun pagesRead(read: Int, withText: Int) {
        pagesRead = read
        pagesWithText = withText
    }

    /** Ends the running AI call once the time is up. Called every few seconds. */
    fun checkTime() {
        if (elapsed() >= limitMillis) finish(End.TIME)
    }

    /** The user wants the report now, from what the AI has read so far. */
    fun finishNow() = finish(End.USER)

    /** The report job itself was stopped: nothing more may be made. */
    fun abandon() {
        end = End.ABANDONED
        setModelStopped(true)
    }

    /** Lets the model answer again, for chat and for the next report. */
    fun release() = setModelStopped(false)

    @Synchronized
    private fun finish(how: End) {
        if (end != End.NONE) return
        end = how
        setModelStopped(true)
    }

    /** What the AI is doing now, for the screen and the notification. */
    fun describe(call: GenerationProgress?): String {
        if (end != End.NONE) return "Finishing the report with what the AI has read"
        if (total == 0) return "Running the forensic checks on every page"
        val reading = call != null && call.promptTotal > 0 && call.promptRead < call.promptTotal
        val doing = when {
            // The first call reads the Constitution and the rules. They are kept after that.
            stage == AiStage.READING && done == 0 && reading ->
                "AI reading its instructions · ${100L * call!!.promptRead / call.promptTotal}%"
            stage == AiStage.READING -> "AI reading page ${page ?: 1} · ${done + 1} of $total"
            stage == AiStage.COMPARING -> "AI comparing pages · ${done + 1} of $total"
            stage == AiStage.CHECKING -> "AI checking what it found · ${done + 1} of $total"
            else -> "AI writing its summary"
        }
        val minutes = (limitMillis - elapsed() + 59_999) / 60_000
        return "$doing · at most $minutes min left"
    }

    /** 0 to 100, by time or by work done, whichever is further. */
    fun percent(): Int {
        val byTime = 100 * elapsed() / limitMillis
        val from = if (stage == AiStage.READING) 0 else share(AiStage.entries[stage.ordinal - 1])
        val byWork = if (total > 0) from + (share(stage) - from) * done / total else 0
        return maxOf(byTime.toInt(), byWork).coerceIn(0, 100)
    }

    /** One line for the finished screen, or null when the AI read every page. */
    fun note(): String? = if (pagesRead in 0 until pagesWithText) {
        "The AI read $pagesRead of $pagesWithText pages. The report lists which. " +
            "The other checks covered every page."
    } else null

    companion object {
        const val LIMIT_MILLIS = 30 * 60_000L

        private fun share(stage: AiStage): Int = when (stage) {
            AiStage.READING -> 55
            AiStage.COMPARING -> 70
            AiStage.CHECKING -> 85
            AiStage.WRITING -> 100
        }

        private val running = ConcurrentHashMap<UUID, ReportAiRun>()

        fun register(workId: UUID, run: ReportAiRun) { running[workId] = run }

        fun unregister(workId: UUID) { running.remove(workId) }

        /** From the report card: finish the report [workId] with what the AI has read. */
        fun finishNow(workId: UUID) { running[workId]?.finishNow() }
    }
}
