package com.chrisuthe.carsurvey.flow

import com.chrisuthe.carsurvey.core.AnswerKeys
import com.chrisuthe.carsurvey.core.Outcome
import com.chrisuthe.carsurvey.core.Profiles
import com.chrisuthe.carsurvey.core.SectionId
import com.chrisuthe.carsurvey.core.Step
import com.chrisuthe.carsurvey.core.Unseen

/** What is saved of the touch tests. It decides nothing of what is shown or sent. */
internal class TouchSaves(private val flow: Flow) {
    data class Record(val stopped: String?, val watching: String?)

    fun record(s: SectionId): Record {
        val a = flow.saved(s, TESTS)?.answers.orEmpty()
        return Record(a[STOPPED], a[WATCHING])
    }

    fun setRecord(s: SectionId, r: Record) {
        if (r == record(s)) return
        val a = LinkedHashMap<String, String>()
        r.stopped?.let { a[STOPPED] = it }
        r.watching?.let { a[WATCHING] = it }
        flow.mark(s, TESTS, Outcome.DONE, a)
    }

    fun watched(v: TouchRun) = setRecord(v.section, record(v.section).copy(watching = null))

    fun stop(v: TouchRun, why: String) {
        val r = record(v.section)
        if (r.stopped == null) setRecord(v.section, r.copy(stopped = why))
        skipRest(v.section, v.round, STOPPED, except = v.step.id)
    }

    private fun common(id: Int?, round: Int): Map<String, String> = LinkedHashMap<String, String>().also { a ->
        id?.let { a[StartInfo.ID] = it.toString() }
        if (round > 0) a[StartInfo.AGAIN] = round.toString()
    }

    fun saveDone(v: TouchRun) {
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
    fun keep(v: TouchRun, why: String) {
        if (v.saved) return saveDone(v)
        if (flow.saved(v.section, v.step.id)?.outcome == Outcome.DONE) return
        flow.mark(v.section, v.step.id, Outcome.SKIPPED, v.facts() + mapOf(WHY to why) + common(v.id, v.round))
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
        val id = flow.startOf(s).id
        flow.mark(s, stepId, Outcome.SKIPPED, pressed + mapOf(WHY to why) + common(id, round))
    }

    fun skipRest(s: SectionId, round: Int, why: String, except: String? = null) {
        for (t in testsOf(s)) if (t.id != except && !flow.has(s, t.id, round)) markSkipped(s, t.id, round, why)
    }

    fun markSkippedIfOpen(v: TouchRun) {
        if (!flow.has(v.section, v.step.id, v.round)) markSkipped(v.section, v.step.id, v.round, STOPPED)
    }

    /** Nothing looked at what the car did: that counts as a stop. */
    fun killed(s: SectionId, key: String) {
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
        const val WHY = AnswerKeys.WHY

        /** Why, where there is no more to be said than this. */
        const val STOPPED = "stopped"
        const val NOT_WATCHED = Unseen.NOT_WATCHED
        const val KILLED = Unseen.KILLED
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
