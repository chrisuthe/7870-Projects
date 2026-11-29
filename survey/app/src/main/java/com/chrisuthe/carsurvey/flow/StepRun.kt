package com.chrisuthe.carsurvey.flow

import com.chrisuthe.carsurvey.core.Answer
import com.chrisuthe.carsurvey.core.AnswerKeys
import com.chrisuthe.carsurvey.core.Step
import com.chrisuthe.carsurvey.core.StepKind

/** One thing after another that a step asks for. */
internal sealed interface Stage {
    val text: String

    /** Nothing to do: it watches and ends by itself. */
    data class Wait(override val text: String, val seconds: Int) : Stage

    /** The tester says when it begins; what changes is listed. */
    data class Do(override val text: String, val seconds: Int) : Stage

    data class Ask(override val text: String, val key: String, val options: List<Option>) : Stage
    data class Write(override val text: String, val key: String) : Stage
}

internal data class Option(val label: String, val value: String)

/** Seconds that are left, for the screen: 1 until the very end. */
internal fun secondsLeft(endsAtMs: Long, nowMs: Long): Int = (((endsAtMs - nowMs).coerceAtLeast(0) + 999) / 1000).toInt()

/**
 * One step as the tester goes through it. Knows no screen and no clock. What is to be recorded goes to [log]. Once
 * [phase] is DONE, [answers] is what is to be saved.
 */
internal class StepRun(val step: Step, private val busy: Set<Int>, private val log: (StepKind, String) -> Unit) {
    enum class Phase { READY, WATCHING, INTERRUPTED, ASKING, WRITING, RESULT, DONE }

    private val script = Words.script(step)
    private var at = 0
    private var changes = Changes()
    private var busyCodes = BusyCodes()
    private var watches = 0
    private var startedMs = 0L

    var phase = Phase.READY
        private set
    var endsAtMs = 0L
        private set

    /** What changed in the last watch that ended, if there was one in this step. */
    var seen: ChangeList? = null
        private set
    val answers = LinkedHashMap<String, String>()

    val stage: Stage get() = script[at.coerceAtMost(script.size - 1)]

    fun begin(nowMs: Long) {
        log(StepKind.START, step.label)
        enter(nowMs)
    }

    /** I'M DOING IT NOW. */
    fun go(nowMs: Long) {
        val s = stage as? Stage.Do ?: return
        if (phase == Phase.READY) watch(nowMs, s.seconds)
    }

    /** DO IT AGAIN, after an interruption. */
    fun again(nowMs: Long) {
        if (phase == Phase.INTERRUPTED) enter(nowMs)
    }

    fun answer(value: String, nowMs: Long) {
        val s = stage as? Stage.Ask ?: return
        if (phase == Phase.ASKING) give(s.key, value, nowMs)
    }

    fun write(text: String, nowMs: Long) {
        val s = stage as? Stage.Write ?: return
        if (phase == Phase.WRITING) give(s.key, text.trim(), nowMs)
    }

    /** NEXT, on the page that only shows what changed. */
    fun next() {
        if (phase == Phase.RESULT) phase = Phase.DONE
    }

    fun onValue(code: Int, before: Int?, after: Int, atMs: Long) {
        if (phase != Phase.WATCHING || atMs < startedMs || atMs > endsAtMs) return
        if (stage is Stage.Wait) busyCodes.onValue(code, atMs) else changes.onValue(code, before, after)
    }

    /** The connection or the CAN id is not what it was: what was watched may be of another car. */
    fun onBreak(atMs: Long) {
        if (phase != Phase.WATCHING || atMs < startedMs || atMs > endsAtMs) return
        phase = Phase.INTERRUPTED
        log(StepKind.SIGNAL, "interrupted")
    }

    fun tick(nowMs: Long) {
        if (phase != Phase.WATCHING || nowMs < endsAtMs) return
        if (stage is Stage.Wait) {
            answers[BUSY] = BusyCodes.saved(busyCodes.at(endsAtMs))
            phase = Phase.DONE
            return
        }
        val list = changes.list(busy)
        val n = if (++watches == 1) "" else watches.toString()
        answers[AnswerKeys.CHANGED + n] = ChangeList.saved(list.changes)
        if (list.busy.isNotEmpty()) answers[BUSY + n] = ChangeList.saved(list.busy)
        log(StepKind.SIGNAL, AnswerKeys.CHANGED + n + "=" + ChangeList.saved(list.changes))
        seen = list
        forward(nowMs)
    }

    private fun give(key: String, value: String, nowMs: Long) {
        if (value.isNotEmpty()) answers[key] = value
        log(StepKind.ANSWER, "$key=$value")
        forward(nowMs)
    }

    private fun forward(nowMs: Long) {
        at++
        if (at < script.size) return enter(nowMs)
        phase = if (script.last() is Stage.Do) Phase.RESULT else Phase.DONE
    }

    private fun enter(nowMs: Long) {
        log(StepKind.PROMPT, stage.text)
        when (val s = stage) {
            is Stage.Wait -> watch(nowMs, s.seconds)
            is Stage.Do -> phase = Phase.READY
            is Stage.Ask -> phase = Phase.ASKING
            is Stage.Write -> phase = Phase.WRITING
        }
    }

    private fun watch(nowMs: Long, seconds: Int) {
        changes = Changes()
        busyCodes = BusyCodes()
        startedMs = nowMs
        endsAtMs = nowMs + seconds * 1000L
        phase = Phase.WATCHING
    }

    companion object {
        const val BUSY = "busy"
        const val SETTING = "setting"
        val YES_NO = listOf(
            Option("YES", Answer.YES.name), Option("NO", Answer.NO.name), Option("NOT SURE", Answer.NOT_SURE.name),
        )
    }
}
