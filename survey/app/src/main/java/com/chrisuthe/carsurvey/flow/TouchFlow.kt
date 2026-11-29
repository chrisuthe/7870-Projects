package com.chrisuthe.carsurvey.flow

import com.chrisuthe.carsurvey.core.Answer
import com.chrisuthe.carsurvey.core.AnswerKeys
import com.chrisuthe.carsurvey.core.Confirm
import com.chrisuthe.carsurvey.core.DeadStreak
import com.chrisuthe.carsurvey.core.EngineState
import com.chrisuthe.carsurvey.core.Outcome
import com.chrisuthe.carsurvey.core.Profiles
import com.chrisuthe.carsurvey.core.Refusal
import com.chrisuthe.carsurvey.core.SectionId
import com.chrisuthe.carsurvey.core.Step
import com.chrisuthe.carsurvey.core.StepKind
import com.chrisuthe.carsurvey.core.Tap
import com.chrisuthe.carsurvey.core.TouchEvent
import com.chrisuthe.carsurvey.core.TouchTest

/** What is shown where a step would be, while the step is a touch test. */
internal enum class TestPage {
    LOCKOUT, PRESSING, WATCHING, UNDOING, UNDO_WATCHING, ASKING, CUT, OFFER_STOP, UNDONE, RECORDED, DONE_BEFORE,
    OTHER_PRESS, STOP, INTRO, WAITING, CONFIRM, TEST,
}

/** Something that a page says. */
internal data class Said(val text: String, val strong: Boolean = false, val warn: Boolean = false)

/**
 * The touch tests of a run: which of their pages is shown, what a tap there does, and what is saved. What may be sent
 * is decided in core; this decides when it is asked for, and it is only asked for in [send] and [takeBack]. As the [flow], it
 * runs on one thread, waits for nothing, and outlives the activity.
 */
internal class TouchFlow(private val flow: Flow, private val car: Car, private val nowMs: () -> Long) {
    /** One tap on SEND or UNDO, for as long as the process lives. It is [over] once it is known what became of it. */
    private class Press(val visit: TouchRun, val isUndo: Boolean, val tappedMs: Long) {
        var over = false
        var accepted = false
    }

    private val presses = HashMap<Long, Press>()
    private var lastNo = 0L
    private var lastTapMs: Long? = null
    private var confirmedMs: Long? = null
    private var streak = DeadStreak()
    private val introduced = HashSet<Pair<SectionId, Int>>()
    private val given = LinkedHashSet<Confirm>()
    private var logged: Any? = null

    /** The test that is shown, or null. */
    var visit: TouchRun? = null
        private set

    /** Where "Did you switch the ignition off, and on again?" was asked for. */
    private var askedAt: Place? = null

    private val state: EngineState? get() = flow.state

    // ---- which page ----

    /** Whether a press from before may still be held: then there is nothing but the lockout page. */
    val lockedOut: Boolean get() = state?.run { lockedOut || (open && !touching) } ?: false

    /** Whether it is asked now. Another screen does not ask it. */
    val asksCycled: Boolean get() = askedAt != null && askedAt == flow.place && state?.lockedOut == true

    /** Null if no touch test is shown, or if the run's own pages are: it has stopped, or the setting is another one. */
    val page: TestPage?
        get() {
            val v = visit ?: return null
            if (lockedOut) return TestPage.LOCKOUT
            if (!flow.recording || flow.moved) return null
            return when (v.phase) {
                TouchRun.Phase.PRESSING -> TestPage.PRESSING
                TouchRun.Phase.WATCHING -> TestPage.WATCHING
                TouchRun.Phase.UNDOING -> TestPage.UNDOING
                TouchRun.Phase.UNDO_WATCHING -> TestPage.UNDO_WATCHING
                TouchRun.Phase.ASKING -> if (confirmsFirst(v)) TestPage.CONFIRM else TestPage.ASKING
                TouchRun.Phase.CUT -> if (stopped(v.section)) TestPage.STOP else TestPage.CUT
                TouchRun.Phase.OFFER_STOP -> if (stopped(v.section)) TestPage.STOP else TestPage.OFFER_STOP
                TouchRun.Phase.UNDONE -> TestPage.UNDONE
                TouchRun.Phase.NOT_WATCHED -> TestPage.STOP
                TouchRun.Phase.RECORDED -> when {
                    confirmsFirst(v) -> TestPage.CONFIRM
                    stopped(v.section) -> TestPage.STOP
                    else -> TestPage.RECORDED
                }
                TouchRun.Phase.DONE_BEFORE -> if (otherPress) TestPage.OTHER_PRESS else TestPage.DONE_BEFORE
                TouchRun.Phase.READY -> when {
                    otherPress -> TestPage.OTHER_PRESS
                    stopped(v.section) -> TestPage.STOP
                    (v.section to v.round) !in introduced -> TestPage.INTRO
                    flow.live != v.id || !flow.steady -> TestPage.WAITING
                    !confirmed -> TestPage.CONFIRM
                    else -> TestPage.TEST
                }
            }
        }

    private fun confirmsFirst(v: TouchRun) = v.needsConfirm && !confirmed && state?.undoAllowed == v.test

    /** Something is still going on that was not tapped on this page: before HOME and RESUME. */
    private val otherPress: Boolean get() = state?.touching == true || presses.values.any { !it.over }

    private val confirmed: Boolean get() = confirmedMs?.let { nowMs() - it < CONFIRMED_MS } ?: false

    /** Whether the touch tests of [s] have ended for good. */
    fun stopped(s: SectionId): Boolean =
        record(s).stopped != null || state?.run { section == s && stopped } ?: false

    /** Why, as it is saved. */
    fun stopReason(s: SectionId): String? = record(s).stopped

    /** The tests of a run, by the id that it was begun with. None if it was carried on without them. */
    fun testsOf(s: SectionId): List<Step.Touch> {
        val info = flow.startOf(s)
        val profile = info.id?.takeIf { !info.withoutTests }?.let(Profiles::forId)
        return profile?.touches.orEmpty().map { Step.Touch(it) }
    }

    /** Whether the test that is shown has answers that nothing but new answers may erase. */
    val keptAnswers: Boolean get() = visit?.let { flow.saved(it.section, it.step.id)?.outcome == Outcome.DONE } ?: false

    val undoOffered: Boolean
        get() {
            val v = visit ?: return false
            val r = v.result ?: return false
            if (v.undone || v.cut || v.heldUp || state?.undoAllowed != v.test) return false
            return when (page) {
                TestPage.ASKING -> r.moved
                TestPage.RECORDED -> r.moved || v.answer == Answer.YES
                TestPage.STOP -> true
                else -> false
            }
        }

    /** What the undo of [test] presses. */
    fun undoLabel(test: TouchTest): String =
        Profiles.ALL.flatMap { it.touches }.firstOrNull { it.n == test.undoN && it.code == test.code }?.label ?: test.label

    // ---- what happens by itself ----

    /** [atMs] is when the engine said it. */
    fun onEvent(e: TouchEvent, atMs: Long) {
        val p = presses[e.no] ?: return
        val v = p.visit
        when (e) {
            is TouchEvent.Refused -> {
                if (p.over) return
                p.over = true
                watched(v)
                v.refused(p.isUndo, e.why)
                if (e.why == Refusal.NOT_CONFIRMED) dropConfirmation()
                log(v, StepKind.SIGNAL, (if (p.isUndo) "undo " else "") + "refused: ${e.why.name}")
            }
            is TouchEvent.Accepted -> {
                p.over = false
                p.accepted = true
                if (!p.isUndo) v.before = flow.saved(v.section, v.step.id)
                v.accepted(p.isUndo, atMs)
                setRecord(v.section, record(v.section).copy(watching = v.test.key))
                // They left before the undo was accepted, and will not answer any more.
                if (p.isUndo && v !== visit && !v.saved) saveDone(v)
                keep(v, WATCHED_NOW)
            }
            is TouchEvent.NotSent -> {
                p.over = true
                v.notSent(p.isUndo)
                watched(v)
                if (p.isUndo) keep(v, NOT_ANSWERED) else forgetPress(v)
            }
            is TouchEvent.Finished -> {
                p.over = true
                v.finished(p.isUndo, e.result, e.cut)
                watched(v)
                val stop = e.result.stop
                if (v.cut && v.result?.stop != null && !v.saved) saveDone(v) else keep(v, if (v.cut) INTERRUPTED else NOT_ANSWERED)
                if (stop != null) stop(v, stop.name)
            }
            is TouchEvent.NotWatched -> {
                p.over = true
                v.notWatched(p.isUndo)
                watched(v)
                if (p.isUndo) keep(v, NOT_ANSWERED) else saveDone(v)
                stop(v, NOT_WATCHED)
            }
        }
    }

    /** The connection or the CAN id is not what it was. The engine knows that by itself. */
    fun onBreak() {
        given.clear()
        confirmedMs = null
    }

    /** The app is not on the screen any more. Turning the screen is not that. */
    fun onLeft() = given.clear()

    fun update() {
        for (p in presses.values) {
            // The engine refuses a tap that is older than 2 s, so nothing becomes of this one any more.
            if (p.over || p.accepted || state?.touching == true || nowMs() - p.tappedMs < NO_ANSWER_MS) continue
            p.over = true
            watched(p.visit)
            p.visit.notSent(p.isUndo)
        }
        if (confirmedMs != null && !confirmed) dropConfirmation()
        if (lockedOut) {
            dropConfirmation()
            visit?.let { if (it.pressed) it.heldUp = true }
        }
        if (!asksCycled) askedAt = null
        val s = flow.run?.section
        if (s != null && state?.section == s && state?.stopped == true && record(s).stopped == null && presses.values.none { !it.over }) {
            setRecord(s, record(s).copy(stopped = STOPPED))
        }
        logPage()
    }

    /** A section was begun. What a process before this one left is known only here. */
    fun begun(s: SectionId) {
        leave()
        dropConfirmation()
        streak = DeadStreak()
        val r = record(s)
        if (r.watching != null && presses.values.none { !it.over && it.visit.section == s }) killed(s, r.watching)
        if (record(s).stopped != null) car.keepStopped(s)
    }

    /** Nothing looked at what the car did: that counts as a stop. */
    private fun killed(s: SectionId, key: String) {
        val id = "touch:$key"
        val old = flow.saved(s, id)
        if (old?.outcome != Outcome.DONE) {
            val known = old?.answers.orEmpty() + common(flow.startOf(s).id, flow.startOf(s).again)
            flow.mark(s, id, Outcome.DONE, known + mapOf(AnswerKeys.SENT to "true", WHY to KILLED))
        }
        val r = record(s)
        setRecord(s, r.copy(stopped = r.stopped ?: KILLED, watching = null))
        skipRest(s, flow.startOf(s).again, STOPPED, except = id)
    }

    /** The test that is shown, from here on. With [fresh] it is done again. */
    fun enter(s: SectionId, step: Step.Touch, fresh: Boolean, done: Boolean) {
        leave()
        val info = flow.startOf(s)
        val id = flow.run?.startId ?: info.id ?: return
        visit = TouchRun(step, s, info.again, id, fresh, doneBefore = done && !fresh)
        car.step(step.id, StepKind.START, step.label)
        logPage()
    }

    /** Nothing is asked any more. If they had it undone before they answered, it is saved without an answer. */
    fun leave() {
        val v = visit ?: return
        visit = null
        logged = null
        if (v.undone && v.answer == null && !v.saved) saveDone(v)
    }

    /** The run ends, or they go away from it. */
    fun end() {
        leave()
        dropConfirmation()
    }

    // ---- what is saved ----

    private data class Record(val stopped: String?, val watching: String?)

    private fun record(s: SectionId): Record {
        val a = flow.saved(s, TESTS)?.answers.orEmpty()
        return Record(a[STOPPED], a[WATCHING])
    }

    private fun setRecord(s: SectionId, r: Record) {
        if (r == record(s)) return
        val a = LinkedHashMap<String, String>()
        r.stopped?.let { a[STOPPED] = it }
        r.watching?.let { a[WATCHING] = it }
        flow.mark(s, TESTS, Outcome.DONE, a)
    }

    private fun watched(v: TouchRun) = setRecord(v.section, record(v.section).copy(watching = null))

    private fun stop(v: TouchRun, why: String) {
        val r = record(v.section)
        if (r.stopped == null) setRecord(v.section, r.copy(stopped = why))
        skipRest(v.section, v.round, STOPPED, except = v.step.id)
    }

    private fun common(id: Int?, round: Int): Map<String, String> = LinkedHashMap<String, String>().also { a ->
        id?.let { a[StartInfo.ID] = it.toString() }
        if (round > 0) a[StartInfo.AGAIN] = round.toString()
    }

    private fun saveDone(v: TouchRun) {
        val why = if (v.notWatched) mapOf(WHY to NOT_WATCHED) else emptyMap()
        val kept = v.saved || flow.saved(v.section, v.step.id)?.outcome != Outcome.DONE || v.answer != null
        if (!kept) return // Old answers are only replaced by new ones.
        v.saved = true
        flow.mark(v.section, v.step.id, Outcome.DONE, v.facts() + why + common(v.id, v.round))
    }

    /**
     * What is known of a press that was not answered: the step is not done with that, but if it stays so, nobody can
     * think that nothing was sent.
     */
    private fun keep(v: TouchRun, why: String) {
        if (v.saved) return saveDone(v)
        if (flow.saved(v.section, v.step.id)?.outcome == Outcome.DONE) return
        flow.mark(v.section, v.step.id, Outcome.SKIPPED, v.facts() + mapOf(WHY to why) + common(v.id, v.round))
    }

    /** It was not sent after all. What an earlier press left is said again. */
    private fun forgetPress(v: TouchRun) {
        val old = v.before
        if (old == null) return keep(v, NOT_SENT)
        if (old.outcome != Outcome.DONE) flow.mark(v.section, v.step.id, old.outcome, old.answers)
    }

    /** Never instead of answers, and what is known of a press stays. */
    private fun markSkipped(s: SectionId, stepId: String, round: Int, why: String) {
        val old = flow.saved(s, stepId)
        if (old?.outcome == Outcome.DONE) return
        val pressed = old?.answers.orEmpty().takeIf { it[AnswerKeys.SENT] == "true" }.orEmpty()
        val id = flow.startOf(s).id
        flow.mark(s, stepId, Outcome.SKIPPED, pressed + mapOf(WHY to why) + common(id, round))
    }

    private fun skipRest(s: SectionId, round: Int, why: String, except: String? = null) {
        for (t in testsOf(s)) if (t.id != except && !flow.has(s, t.id, round)) markSkipped(s, t.id, round, why)
    }

    // ---- what a tap does ----

    private fun mayAct(): Boolean = flow.mayAct(flow.live)

    fun begin() {
        val v = visit ?: return
        if (page != TestPage.INTRO || !mayAct()) return
        introduced += v.section to v.round
        logPage()
    }

    /** What is to be ticked, in this order. */
    val confirms: List<Confirm>
        get() = visit?.let { Profiles.forId(it.id) }?.let { p -> Confirm.entries.filter { it in p.confirms } }.orEmpty()

    fun ticked(c: Confirm): Boolean = c in given
    val allTicked: Boolean get() = confirms.isNotEmpty() && given.containsAll(confirms)

    fun tick(c: Confirm) {
        if (page != TestPage.CONFIRM || !mayAct()) return
        if (!given.remove(c)) given += c
    }

    /** CONTINUE. */
    fun confirm() {
        val v = visit ?: return
        if (page != TestPage.CONFIRM || !allTicked || !mayAct() || flow.live != v.id) return
        val items = given.toSet()
        given.clear()
        confirmedMs = nowMs()
        v.clear()
        car.confirm(items, Tap(++lastNo, v.section, v.id))
        logPage()
    }

    private fun dropConfirmation() {
        given.clear()
        val r = flow.run
        if (confirmedMs != null && r != null) car.confirm(emptySet(), Tap(++lastNo, r.section, r.startId ?: 0))
        confirmedMs = null
    }

    /** A finger on SEND ONE PRESS. */
    fun send() {
        val v = visit ?: return
        if (!maySend(v) || page != TestPage.TEST) return
        car.sendPress(v.test, tapped(v, isUndo = false))
    }

    /** A finger on UNDO. */
    fun takeBack() {
        val v = visit ?: return
        if (!maySend(v) || !undoOffered) return
        car.sendUndo(v.test, tapped(v, isUndo = true))
    }

    private fun maySend(v: TouchRun): Boolean {
        val r = flow.run ?: return false
        val s = state ?: return false
        val since = lastTapMs
        return mayAct() && s.connected && s.id == v.id && r.startId == v.id && r.section == v.section && s.section == v.section &&
            !r.withoutTests && s.profile?.touches.orEmpty().contains(v.test) && !lockedOut && !otherPress &&
            (since == null || nowMs() - since >= SPACING_MS)
    }

    private fun tapped(v: TouchRun, isUndo: Boolean): Tap {
        val no = ++lastNo
        lastTapMs = nowMs()
        presses[no] = Press(v, isUndo, nowMs())
        setRecord(v.section, record(v.section).copy(watching = v.test.key)) // Before it is sent: there may be a kill.
        v.tapped(isUndo)
        logPage()
        return Tap(no, v.section, v.id)
    }

    /** A touch of [label] that did not count, on a page that was drawn for [drawn]. */
    fun notTaken(label: String, why: Finger.No, drawn: Flow.Drawn) {
        val v = visit ?: return
        car.step(v.step.id, StepKind.TAP, "$label (refused: ${why.log})")
        if (drawn == flow.drawn()) v.notTaken = why
    }

    /** YES, NO or NOT SURE. */
    fun answer(a: Answer) {
        val v = visit ?: return
        if (page != TestPage.ASKING || !mayAct()) return
        val r = v.result ?: return
        val dead = streak.record(r.moved, a)
        v.answered(a, offerStop = dead)
        log(v, StepKind.ANSWER, "${AnswerKeys.ANSWER}=${a.name}")
        v.saved = true
        saveDone(v)
        logPage()
    }

    /** GO ON, though the car does not seem to take these presses. */
    fun goOn() {
        if (page != TestPage.OFFER_STOP || !mayAct()) return
        car.step(TESTS, StepKind.ANSWER, "go on")
        visit?.goOn()
        logPage()
    }

    /** STOP THE TESTS. */
    fun stopTests() {
        val v = visit ?: return
        if (page != TestPage.OFFER_STOP || !mayAct()) return
        car.step(TESTS, StepKind.ANSWER, "stop")
        skipRest(v.section, v.round, NO_EFFECT)
        flow.endOfRun(v.section)
    }

    /** PRESS IT ONCE MORE, DO IT AGAIN, and what follows a watch that was cut: the test page. Nothing is sent by that. */
    fun again() {
        val v = visit ?: return
        val can = page == TestPage.RECORDED || page == TestPage.CUT || (page == TestPage.DONE_BEFORE && !stopped(v.section))
        if (!can || !mayAct()) return
        enter(v.section, v.step, fresh = true, done = true)
    }

    /** NEXT. After a stop it ends the run. */
    fun next() {
        val v = visit ?: return
        val p = page
        if (!mayAct()) return
        val kept = p == TestPage.DONE_BEFORE || (p == TestPage.TEST && keptAnswers)
        when {
            p == TestPage.UNDONE && stopped(v.section) -> {
                v.seen() // Why they end comes after it.
                logPage()
            }
            p == TestPage.STOP -> {
                skipRest(v.section, v.round, STOPPED, except = v.step.id)
                if (!v.pressed) markSkippedIfOpen(v)
                log(v, StepKind.END, "stopped")
                flow.endOfRun(v.section)
            }
            p == TestPage.RECORDED || p == TestPage.UNDONE || kept -> {
                log(v, StepKind.END, if (kept) "kept" else Outcome.DONE.name)
                flow.afterTest(v)
            }
            else -> Unit
        }
    }

    private fun markSkippedIfOpen(v: TouchRun) {
        if (!flow.has(v.section, v.step.id, v.round)) markSkipped(v.section, v.step.id, v.round, STOPPED)
    }

    fun skip() {
        val v = visit ?: return
        if (page != TestPage.TEST || keptAnswers || !mayAct()) return
        markSkipped(v.section, v.step.id, v.round, SKIPPED)
        log(v, StepKind.END, Outcome.SKIPPED.name)
        flow.afterTest(v)
    }

    fun skipAll() {
        val v = visit ?: return
        if ((page != TestPage.INTRO && page != TestPage.CONFIRM) || v.needsConfirm || !mayAct()) return
        skipRest(v.section, v.round, SKIPPED_ALL)
        log(v, StepKind.END, Outcome.SKIPPED.name)
        flow.endOfRun(v.section)
    }

    /** The unit's own BACK and the one on the screen. False if it is to go to the step before. */
    fun back(): Boolean {
        val v = visit ?: return false
        return when (page) {
            null, TestPage.INTRO, TestPage.WAITING, TestPage.TEST, TestPage.DONE_BEFORE -> false
            TestPage.STOP -> v.result != null || v.notWatched
            TestPage.CONFIRM -> {
                val undo = v.needsConfirm
                given.clear()
                v.clear()
                undo
            }
            else -> true
        }
    }

    // ---- a press that may still be held ----

    /** I SWITCHED THE CAR OFF AND ON: asks once. */
    fun askCycled() {
        if (state?.lockedOut == true) askedAt = flow.place
    }

    fun cycled(yes: Boolean) {
        if (asksCycled && yes) car.powerCycled()
        askedAt = null
    }

    // ---- what is said ----

    /** What the page says, in order. */
    fun text(): List<Said> = Words.test(page ?: return emptyList(), checkNotNull(visit), this, state)

    private fun log(v: TouchRun, kind: StepKind, text: String) = car.step(v.step.id, kind, text)

    /** Once for each page. */
    private fun logPage() {
        val v = visit ?: return
        val p = page ?: return
        val now = Triple(v, p, v.undone)
        if (now == logged) return
        logged = now
        log(v, StepKind.PROMPT, text().joinToString(" ") { it.text })
    }

    companion object {
        /** The saved step that says how the tests of a run stand. */
        const val TESTS = "tests"
        private const val WATCHING = "watching"
        const val WHY = "why"

        /** Why, where there is no more to be said than this. */
        const val STOPPED = "stopped"
        const val NOT_WATCHED = "not watched"
        const val KILLED = "killed in the watch"
        private const val NO_EFFECT = "no effect"
        private const val SKIPPED = "skipped"
        private const val SKIPPED_ALL = "skipped all"

        private const val WATCHED_NOW = "being watched"
        private const val NOT_ANSWERED = "not answered"
        private const val INTERRUPTED = "interrupted"
        private const val NOT_SENT = "not sent"

        /** With these the test is still to be done. */
        private val OPEN = setOf(WATCHED_NOW, NOT_ANSWERED, INTERRUPTED, NOT_SENT)

        /** Whether what is saved of a touch test is an outcome, and not only what is known of a press. */
        fun isOutcome(saved: Saved): Boolean = saved.outcome != Outcome.SKIPPED || saved.answers[WHY] !in OPEN

        /** A second before the engine's ten minutes are over. */
        const val CONFIRMED_MS = 599_000L
        const val SPACING_MS = 2_000L
        const val NO_ANSWER_MS = 10_000L
        const val WATCH_MS = 5_000L
    }
}
