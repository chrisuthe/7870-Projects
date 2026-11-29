package com.chrisuthe.carsurvey.flow

import com.chrisuthe.carsurvey.core.AnswerKeys
import com.chrisuthe.carsurvey.core.Outcome
import com.chrisuthe.carsurvey.core.Profiles
import com.chrisuthe.carsurvey.core.SectionId
import com.chrisuthe.carsurvey.core.Step
import com.chrisuthe.carsurvey.core.Unseen

/** What is saved of the touch tests. It decides nothing of what is shown or sent. */
internal class TouchSaves(private val flow: Flow) {
    /**
     * How the tests of a run stand. [watching] is the test of which something may be out: its undo if [undo], and
     * something of a press that repeats an answered one if [again]. [ended] is the round that the tester ended, [shown]
     * whether they have seen that the tests have [stopped], and [undoUnseen] that an undo was killed after that.
     */
    data class Record(
        val stopped: String? = null,
        val watching: String? = null,
        val undo: Boolean = false,
        val again: Boolean = false,
        val ended: Int? = null,
        val shown: Boolean = false,
        val undoUnseen: Boolean = false,
    ) {
        fun over() = copy(watching = null, undo = false, again = false)
    }

    fun record(s: SectionId): Record = recordOf(flow.saved(s, TESTS)?.answers.orEmpty())

    private fun recordOf(a: Map<String, String>): Record {
        val w = a[WATCHING]?.split(' ').orEmpty()
        return Record(
            a[STOPPED], w.firstOrNull(), OF_UNDO in w, OF_AGAIN in w, a[ENDED]?.toIntOrNull(), a[SHOWN] == "true", a[UNDO_UNSEEN] == "true",
        )
    }

    fun setRecord(s: SectionId, r: Record) {
        if (r == record(s)) return
        val a = LinkedHashMap<String, String>()
        r.stopped?.let { a[STOPPED] = it }
        r.watching?.let { w -> a[WATCHING] = listOfNotNull(w, OF_UNDO.takeIf { r.undo }, OF_AGAIN.takeIf { r.again }).joinToString(" ") }
        r.ended?.let { a[ENDED] = it.toString() }
        if (r.shown) a[SHOWN] = "true"
        if (r.undoUnseen) a[UNDO_UNSEEN] = "true"
        flow.mark(s, TESTS, Outcome.DONE, a)
    }

    /** Before it is sent: there may be a kill. */
    fun watch(v: TouchRun, isUndo: Boolean) =
        setRecord(v.section, record(v.section).copy(watching = v.test.key, undo = isUndo, again = !v.saved && answered(v)))

    /** Whether there are answers of an earlier press. */
    private fun answered(v: TouchRun) = flow.saved(v.section, v.step.id)?.outcome == Outcome.DONE

    /** After what is known of the press is saved. */
    fun watched(v: TouchRun) = setRecord(v.section, record(v.section).over())

    /** In one save with the end of the watch, and before anything else is saved: a kill may come after any save. */
    fun stopped(v: TouchRun, why: String) =
        record(v.section).let { setRecord(v.section, it.over().copy(stopped = it.stopped ?: why)) }

    /** The tester ended the tests of this round. What was answered in an earlier one stays, and is not asked for again. */
    fun end(s: SectionId, round: Int) = setRecord(s, record(s).copy(ended = round))

    /** Whether there is nothing left to do of the test in [round]. */
    fun settled(s: SectionId, stepId: String, round: Int): Boolean =
        flow.has(s, stepId, round) || (record(s).ended == round && flow.saved(s, stepId)?.outcome == Outcome.DONE)

    private fun common(id: Int?, round: Int): Map<String, String> = LinkedHashMap<String, String>().also { a ->
        id?.let { a[StartInfo.ID] = it.toString() }
        if (round > 0) a[StartInfo.AGAIN] = round.toString()
    }

    fun saveDone(v: TouchRun) {
        val why = if (v.notWatched) mapOf(WHY to NOT_WATCHED) else if (v.cut) mapOf(WHY to INTERRUPTED) else emptyMap()
        val kept = v.saved || flow.saved(v.section, v.step.id)?.outcome != Outcome.DONE || v.answer != null
        if (!kept) return // Old answers are only replaced by new ones.
        v.saved = true
        flow.mark(v.section, v.step.id, Outcome.DONE, v.facts() + why + common(v.id, v.round))
    }

    /**
     * What is known of a press that was not answered: the step is not done with that, but if it stays so, nobody can
     * think that nothing was sent.
     */
    fun keep(v: TouchRun, why: String) {
        if (v.saved) return saveDone(v)
        if (flow.saved(v.section, v.step.id)?.outcome == Outcome.DONE) return
        flow.mark(v.section, v.step.id, Outcome.SKIPPED, v.facts() + mapOf(WHY to why) + common(v.id, v.round))
    }

    /** The undo for which it was saved as done was not sent after all. */
    fun reopen(v: TouchRun) {
        if (v.saved && v.answer == null) {
            v.saved = false
            flow.mark(v.section, v.step.id, Outcome.SKIPPED, v.facts() + mapOf(WHY to NOT_ANSWERED) + common(v.id, v.round))
        } else {
            keep(v, NOT_ANSWERED)
        }
    }

    /** A press that repeats an answered one is under way, or its undo. The old answers stay until it has its own. */
    fun repeated(v: TouchRun) {
        val old = flow.saved(v.section, v.step.id) ?: return
        if (!v.saved && old.outcome == Outcome.DONE) flow.mark(v.section, v.step.id, Outcome.DONE, old.answers + (AGAIN_MAYBE to "true"))
    }

    /** It was not sent after all. What an earlier press left is said again. */
    fun forgetPress(v: TouchRun) {
        val old = v.before
        if (old == null) return keep(v, NOT_SENT)
        flow.mark(v.section, v.step.id, old.outcome, old.answers)
    }

    /** Never instead of answers, and what is known of a press stays. */
    fun markSkipped(s: SectionId, stepId: String, round: Int, why: String) {
        val old = flow.saved(s, stepId)
        if (old?.outcome == Outcome.DONE) return
        val pressed = old?.answers.orEmpty().takeIf { it[AnswerKeys.SENT] == "true" }.orEmpty()
        val unseen = pressed[WHY].orEmpty().split(", ").firstOrNull { it in Unseen.ALL }
        val id = flow.startOf(s).id
        flow.mark(s, stepId, Outcome.SKIPPED, pressed + mapOf(WHY to listOfNotNull(unseen, why).joinToString(", ")) + common(id, round))
    }

    fun skipRest(s: SectionId, round: Int, why: String, except: String? = null) {
        for (t in begunWith(s)) if (t.id != except && !flow.has(s, t.id, round)) markSkipped(s, t.id, round, why)
    }

    fun markSkippedIfOpen(v: TouchRun) {
        if (!flow.has(v.section, v.step.id, v.round)) markSkipped(v.section, v.step.id, v.round, STOPPED)
    }

    /**
     * Settles what a kill left, in every run: nothing looked at what the car did, and that counts as a stop. Only for
     * what another process saved, so before anything is done in this one. If it is killed itself, it is done again.
     */
    fun settleKills() {
        for (s in flow.snap.outcomes.keys) if (record(s).watching != null) killed(s)
    }

    private fun killed(s: SectionId) {
        val r = record(s)
        val id = "touch:${r.watching}"
        val old = flow.saved(s, id)
        val known = old?.answers.orEmpty()
        val more = LinkedHashMap<String, String>()
        if (r.undo && known[AnswerKeys.UNDO] != "true") {
            more[AnswerKeys.UNDO] = "true"
            more[AnswerKeys.UNDO_MAYBE] = "true"
        }
        if (old?.outcome != Outcome.DONE) {
            more[AnswerKeys.SENT] = "true"
            more[WHY] = if (r.undo) KILLED_UNDO else KILLED
            flow.mark(s, id, Outcome.DONE, known + common(flow.startOf(s).id, flow.startOf(s).again) + more)
        } else {
            if (r.again) more[AGAIN_MAYBE] = "true"
            if (more.isNotEmpty()) flow.mark(s, id, Outcome.DONE, known + more)
        }
        val why = if (r.undo) KILLED_UNDO else KILLED
        val unseen = r.undoUnseen || (r.undo && r.stopped != null && r.stopped != KILLED_UNDO)
        skipRest(s, flow.startOf(s).again, STOPPED, except = id) // Before the watch is over: until then a kill has it done again.
        setRecord(s, r.over().copy(stopped = r.stopped ?: why, shown = false, undoUnseen = unseen))
    }

    /**
     * The tests that a run has now: those of the id that it was begun with. None if it was carried on without them, if
     * that id is not the chosen car's, or if it was not at a start, or after a change of the car, since the run was
     * last started again.
     */
    fun testsOf(s: SectionId): List<Step.Touch> {
        val info = flow.startOf(s)
        return if (info.withoutTests || flow.isOtherCar(info.id)) emptyList() else begunWith(s)
    }

    /** Those of the id, whichever car is or was chosen, unless it was carried on without: what is settled does not depend on the car. */
    private fun begunWith(s: SectionId): List<Step.Touch> {
        if (!s.isRun) return emptyList()
        val info = flow.startOf(s)
        val profile = info.id?.takeIf { !info.carriedOn }?.let(Profiles::forId)
        return profile?.touches.orEmpty().map { Step.Touch(it) }
    }

    companion object {
        /** The saved step that says how the tests of a run stand. */
        const val TESTS = "tests"
        private const val WATCHING = "watching"
        private const val OF_UNDO = "undo"
        private const val OF_AGAIN = "again"
        private const val ENDED = "ended"
        private const val SHOWN = "shown"
        private const val UNDO_UNSEEN = "undoUnseen"
        const val WHY = AnswerKeys.WHY

        /** Why, where there is no more to be said than this. */
        const val STOPPED = "stopped"
        const val NOT_WATCHED = Unseen.NOT_WATCHED

        /** Of a test that has answers: it may have been pressed again, and nobody saw what that did. */
        const val AGAIN_MAYBE = "againMaybe"
        const val UNDO_NOT_WATCHED = "undo not watched"
        const val KILLED = Unseen.KILLED
        const val KILLED_UNDO = "killed in the undo"
        const val NO_EFFECT = "no effect"
        const val SKIPPED = "skipped"
        const val SKIPPED_ALL = "skipped all"

        const val WATCHED_NOW = Unseen.BEING_WATCHED
        const val UNDO_WATCHED = "undo being watched"
        const val NOT_ANSWERED = "not answered"
        const val INTERRUPTED = Unseen.INTERRUPTED
        const val NOT_SENT = "not sent"

        /** With these the test is still to be done. */
        private val OPEN = setOf(WATCHED_NOW, UNDO_WATCHED, NOT_ANSWERED, INTERRUPTED, NOT_SENT)

        /** Whether what is saved of a touch test is an outcome, and not only what is known of a press. */
        fun isOutcome(saved: Saved): Boolean = saved.outcome != Outcome.SKIPPED || saved.answers[WHY] !in OPEN
    }
}
