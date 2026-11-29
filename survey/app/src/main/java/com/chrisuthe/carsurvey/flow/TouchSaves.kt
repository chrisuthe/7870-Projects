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
     * [watching] is the test of which something may be out, its undo if [undo]; [ended] the round that they ended;
     * [shown] whether the tester has seen that they have [stopped].
     */
    data class Record(val stopped: String?, val watching: String?, val undo: Boolean, val ended: Int?, val shown: Boolean)

    fun record(s: SectionId): Record {
        val a = flow.saved(s, TESTS)?.answers.orEmpty()
        return Record(
            a[STOPPED], a[WATCHING]?.substringBefore(' '), a[WATCHING]?.endsWith(OF_UNDO) ?: false, a[ENDED]?.toIntOrNull(), a[SHOWN] == "true",
        )
    }

    fun setRecord(s: SectionId, r: Record) {
        if (r == record(s)) return
        val a = LinkedHashMap<String, String>()
        r.stopped?.let { a[STOPPED] = it }
        r.watching?.let { a[WATCHING] = if (r.undo) it + OF_UNDO else it }
        r.ended?.let { a[ENDED] = it.toString() }
        if (r.shown) a[SHOWN] = "true"
        flow.mark(s, TESTS, Outcome.DONE, a)
    }

    /** Before it is sent: there may be a kill. */
    fun watch(v: TouchRun, isUndo: Boolean) =
        setRecord(v.section, record(v.section).copy(watching = v.test.key, undo = isUndo))

    /** After what is known of the press is saved. */
    fun watched(v: TouchRun) = setRecord(v.section, record(v.section).copy(watching = null, undo = false))

    /** In one save with the end of the watch, and before anything else is saved: a kill may come after any save. */
    fun stopped(v: TouchRun, why: String) =
        record(v.section).let { setRecord(v.section, it.copy(stopped = it.stopped ?: why, watching = null, undo = false)) }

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

    /** It was not sent after all. What an earlier press left is said again. */
    fun forgetPress(v: TouchRun) {
        val old = v.before
        if (old == null) return keep(v, NOT_SENT)
        if (old.outcome != Outcome.DONE) flow.mark(v.section, v.step.id, old.outcome, old.answers)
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
        for (t in testsOf(s)) if (t.id != except && !flow.has(s, t.id, round)) markSkipped(s, t.id, round, why)
    }

    fun markSkippedIfOpen(v: TouchRun) {
        if (!flow.has(v.section, v.step.id, v.round)) markSkipped(v.section, v.step.id, v.round, STOPPED)
    }

    /** Nothing looked at what the car did: that counts as a stop. */
    fun killed(s: SectionId) {
        val r = record(s)
        val id = "touch:${r.watching}"
        val old = flow.saved(s, id)
        val known = old?.answers.orEmpty()
        val undo = if (!r.undo || known[AnswerKeys.UNDO] == "true") emptyMap()
        else mapOf(AnswerKeys.UNDO to "true", AnswerKeys.UNDO_MAYBE to "true")
        if (old?.outcome != Outcome.DONE) {
            val why = mapOf(AnswerKeys.SENT to "true", WHY to if (r.undo) KILLED_UNDO else KILLED)
            flow.mark(s, id, Outcome.DONE, known + common(flow.startOf(s).id, flow.startOf(s).again) + why + undo)
        } else if (undo.isNotEmpty()) {
            flow.mark(s, id, Outcome.DONE, known + undo)
        }
        setRecord(s, r.copy(stopped = r.stopped ?: if (r.undo) KILLED_UNDO else KILLED, watching = null, undo = false))
        skipRest(s, flow.startOf(s).again, STOPPED, except = id)
    }

    /** The tests of a run, by the id that it was begun with. None if it was carried on without them. */
    fun testsOf(s: SectionId): List<Step.Touch> {
        val info = flow.startOf(s)
        val profile = info.id?.takeIf { !info.withoutTests }?.let(Profiles::forId)
        return profile?.touches.orEmpty().map { Step.Touch(it) }
    }

    companion object {
        /** The saved step that says how the tests of a run stand. */
        const val TESTS = "tests"
        private const val WATCHING = "watching"
        private const val OF_UNDO = " undo"
        private const val ENDED = "ended"
        private const val SHOWN = "shown"
        const val WHY = AnswerKeys.WHY

        /** Why, where there is no more to be said than this. */
        const val STOPPED = "stopped"
        const val NOT_WATCHED = Unseen.NOT_WATCHED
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
