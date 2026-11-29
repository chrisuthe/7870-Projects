package com.chrisuthe.carsurvey.flow

import com.chrisuthe.carsurvey.core.Answer
import com.chrisuthe.carsurvey.core.AnswerKeys
import com.chrisuthe.carsurvey.core.Step
import com.chrisuthe.carsurvey.core.StepKind
import com.chrisuthe.carsurvey.core.Tone

/** One thing after another that a step asks for. */
internal sealed interface Stage {
    val text: String

    /** Nothing to do: it watches and ends by itself. */
    data class Wait(override val text: String, val seconds: Int) : Stage

    /** The tester says when it begins; what changes is listed. With [byHand] the tester also says when it ends. */
    data class Do(override val text: String, val seconds: Int, val byHand: Boolean = false) : Stage

    /** With [note] there is a field too. */
    data class Ask(override val text: String, val key: String, val options: List<Option>, val note: Boolean = false) : Stage

    /** With [notSure] it can be left open without skipping it. */
    data class Write(override val text: String, val key: String, val notSure: Boolean = false) : Stage

    /** Something to do that nothing is watched of. */
    data class Tell(override val text: String) : Stage

    /** Several may be ticked, but with one of [alone] no other. With [tone] it is to be listened to first. */
    data class Pick(
        override val text: String, val key: String, val options: List<Option>, val alone: Set<String>,
        val note: Boolean = false, val tone: Tone? = null,
    ) : Stage
}

internal data class Option(val label: String, val value: String)

/** Seconds that are left, for the screen: 1 until the very end. */
internal fun secondsLeft(endsAtMs: Long, nowMs: Long): Int = (((endsAtMs - nowMs).coerceAtLeast(0) + 999) / 1000).toInt()

/**
 * One step as the tester goes through it. Knows no screen and no clock. What is to be recorded goes to [log]. Once
 * [phase] is DONE, [answers] is what is to be saved, as it was at [id]. Nothing is watched, and no watch ends, unless
 * the caller says that the connection is steady. With [isSet] what it would ask to be set is so already.
 */
internal class StepRun(val step: Step, private val busy: Set<Int>, private val isSet: Boolean = false, private val log: (StepKind, String) -> Unit) {
    enum class Phase { READY, WATCHING, INTERRUPTED, ASKING, WRITING, TELLING, PICKING, RESULT, DONE }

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

    /** The CAN id at which it was watched, once it was. */
    var id: Int? = null
        private set

    /** Why the last watch that was interrupted does not count. */
    var interruption = Words.INTERRUPTED
        private set

    /** What changed in the last watch that ended, if there was one in this step. */
    var seen: ChangeList? = null
        private set
    val answers = LinkedHashMap<String, String>()

    /** What is ticked now. */
    val picked: Set<String> get() = ticked
    private val ticked = LinkedHashSet<String>()

    /** What is to be listened to before this page is answered. */
    val tone: Tone? get() = (stage as? Stage.Pick)?.tone.takeIf { phase == Phase.PICKING }

    val stage: Stage get() = script[at.coerceAtMost(script.size - 1)]

    fun begin(nowMs: Long) {
        log(StepKind.START, step.label)
        if (isSet && stage is Stage.Tell) at++
        enter()
    }

    /** Whether a note may be typed on this page. */
    val takesNote: Boolean
        get() = when (val s = stage) {
            is Stage.Ask -> phase == Phase.ASKING && s.note
            is Stage.Pick -> phase == Phase.PICKING && s.note
            else -> false
        }

    /** I'M DOING IT NOW, while [id] is reported. At another id than before, the step starts again. */
    fun go(nowMs: Long, id: Int) {
        val s = stage as? Stage.Do ?: return
        if (phase != Phase.READY) return
        if (this.id != null && this.id != id) return restart()
        this.id = id
        watch(nowMs, s.seconds)
    }

    /** DONE, for what ends by hand. */
    fun done(nowMs: Long, steady: Boolean) {
        if (!mayBeDone(nowMs)) return
        endsAtMs = nowMs
        tick(nowMs, steady)
    }

    fun mayBeDone(nowMs: Long): Boolean =
        phase == Phase.WATCHING && (stage as? Stage.Do)?.byHand == true && nowMs - startedMs >= BY_HAND_MS

    /** DO IT AGAIN, after an interruption. */
    fun again() {
        if (phase == Phase.INTERRUPTED) enter()
    }

    fun answer(value: String, note: String = "") {
        val s = stage as? Stage.Ask ?: return
        if (phase != Phase.ASKING) return
        if (s.note) add(AnswerKeys.NOTE, note.trim())
        give(s.key, value)
    }

    /** It is as it was asked to be. */
    fun told() {
        if (phase == Phase.TELLING) forward()
    }

    /** A tap on one of the ticks. */
    fun pick(value: String) {
        val s = stage as? Stage.Pick ?: return
        if (phase != Phase.PICKING || ticked.remove(value)) return
        if (value in s.alone) ticked.clear() else ticked.removeAll(s.alone)
        ticked += value
    }

    /** NEXT, with [more] that is to be saved. */
    fun choose(note: String, more: Map<String, String> = emptyMap()) {
        val s = stage as? Stage.Pick ?: return
        if (phase != Phase.PICKING || ticked.isEmpty()) return
        for ((k, v) in more) add(k, v)
        if (s.note) add(AnswerKeys.NOTE, note.trim())
        give(s.key, s.options.map { it.value }.filter { it in ticked }.joinToString(" "))
    }

    /** NOT SURE, for what is to be written. */
    fun notSure() {
        val s = stage as? Stage.Write ?: return
        if (phase == Phase.WRITING && s.notSure) give(s.key, Answer.NOT_SURE.name)
    }

    fun write(text: String) {
        val s = stage as? Stage.Write ?: return
        if (phase == Phase.WRITING) give(s.key, text.trim())
    }

    /** NEXT, on the page that only shows what changed. */
    fun next() {
        if (phase == Phase.RESULT) phase = Phase.DONE
    }

    fun onValue(code: Int, before: Int?, after: Int, atMs: Long) {
        if (phase != Phase.WATCHING || atMs < startedMs || atMs > endsAtMs) return
        if (stage is Stage.Wait) busyCodes.onValue(code, atMs) else changes.onValue(code, before, after)
    }

    /** It changed, and what it is may not be written. */
    fun onMasked(code: Int, atMs: Long) {
        if (phase != Phase.WATCHING || atMs < startedMs || atMs > endsAtMs) return
        if (stage is Stage.Wait) busyCodes.onValue(code, atMs) else changes.onMasked(code)
    }

    /** As [onValue], of a code whose value before might not be written. */
    fun onUnmasked(code: Int, after: Int, atMs: Long) {
        if (phase == Phase.WATCHING && atMs in startedMs..endsAtMs && stage !is Stage.Wait) changes.onUnmasked(code)
        onValue(code, null, after, atMs)
    }

    /** The connection or the CAN id is not what it was: what was watched may be of another car. */
    fun onBreak(atMs: Long) {
        if (phase == Phase.WATCHING && atMs in startedMs..endsAtMs) interrupt(Words.INTERRUPTED)
    }

    /** The tester is elsewhere. */
    fun onLeft() {
        if (phase == Phase.WATCHING) interrupt(Words.LEFT)
    }

    /** [currentId] is only for what begins by itself. */
    fun tick(nowMs: Long, steady: Boolean, currentId: Int? = null) {
        val s = stage
        if (phase == Phase.READY && s is Stage.Wait && steady) {
            id = currentId
            watch(nowMs, s.seconds)
        }
        if (phase != Phase.WATCHING || nowMs < endsAtMs) return
        if (!steady) return interrupt(Words.INTERRUPTED)
        if (s is Stage.Wait) {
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
        forward()
    }

    private fun interrupt(why: String) {
        interruption = why
        phase = Phase.INTERRUPTED
        log(StepKind.SIGNAL, "interrupted")
    }

    private fun restart() {
        at = 0
        watches = 0
        id = null
        seen = null
        answers.clear()
        log(StepKind.SIGNAL, "started again at another id")
        enter()
    }

    private fun give(key: String, value: String) {
        if (value.isNotEmpty()) answers[key] = value
        log(StepKind.ANSWER, "$key=$value")
        forward()
    }

    private fun add(key: String, value: String) {
        if (value.isEmpty()) return
        answers[key] = value
        log(StepKind.ANSWER, "$key=$value")
    }

    private fun forward() {
        at++
        if (at < script.size) return enter()
        phase = if (script.last() is Stage.Do) Phase.RESULT else Phase.DONE
    }

    private fun enter() {
        log(StepKind.PROMPT, stage.text)
        phase = when (stage) {
            is Stage.Wait, is Stage.Do -> Phase.READY
            is Stage.Ask -> Phase.ASKING
            is Stage.Write -> Phase.WRITING
            is Stage.Tell -> Phase.TELLING
            is Stage.Pick -> Phase.PICKING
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
        const val BY_HAND_MS = 3_000L
        val YES_NO = listOf(
            Option("YES", Answer.YES.name), Option("NO", Answer.NO.name), Option("NOT SURE", Answer.NOT_SURE.name),
        )
    }
}
