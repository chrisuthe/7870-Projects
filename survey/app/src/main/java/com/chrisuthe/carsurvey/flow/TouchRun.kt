package com.chrisuthe.carsurvey.flow

import com.chrisuthe.carsurvey.core.Answer
import com.chrisuthe.carsurvey.core.AnswerKeys
import com.chrisuthe.carsurvey.core.LiveSignal
import com.chrisuthe.carsurvey.core.Refusal
import com.chrisuthe.carsurvey.core.SectionId
import com.chrisuthe.carsurvey.core.Step
import com.chrisuthe.carsurvey.core.TouchWatch

/**
 * One touch test as the tester goes through it: one press at most, and one undo of it. Knows no screen, no clock and
 * no engine. It outlives its page: what the engine says later still belongs to it.
 */
internal class TouchRun(
    val step: Step.Touch,
    val section: SectionId,
    val round: Int,

    /** The CAN id that the run is recorded with. */
    val id: Int,

    /** It is done again, though it was done before. */
    val again: Boolean,
    doneBefore: Boolean,
) {
    enum class Phase { DONE_BEFORE, READY, PRESSING, WATCHING, CUT, ASKING, UNDOING, UNDO_WATCHING, RECORDED, OFFER_STOP, UNDONE, NOT_WATCHED }

    val test get() = step.test

    var phase = if (doneBefore) Phase.DONE_BEFORE else Phase.READY
        private set

    /** When what is watched began. */
    var sinceMs = 0L
        private set

    /** The last thing that was tapped was refused for this, until something else happens. */
    var refusal: Refusal? = null
        private set

    /** The signal for which it was refused, if it was for one. */
    var refusedBy: LiveSignal? = null
        private set

    /** [refusal] and [notSent] are about the undo. */
    var ofUndo = false
        private set

    /** The last thing that was tapped was accepted, but not sent. */
    var notSent = false
        private set

    /** A touch of the button that did not count, until something else happens. */
    var notTaken: Finger.No? = null

    /** The undo waits for the confirmation. */
    var needsConfirm = false

    /** The press was accepted, and it is not known that it was not sent. */
    var pressed = false
        private set
    var result: TouchWatch.Result? = null
        private set
    var cut = false
        private set
    var notWatched = false
        private set

    /** The bus did not take the press without an error: it may not have arrived. */
    var sendFailed = false
        private set
    var answer: Answer? = null
        private set

    /** The undo was accepted, and it is not known that it was not sent. */
    var undone = false
        private set
    var undoResult: TouchWatch.Result? = null
        private set
    var undoCut = false
        private set
    var undoFailed = false
        private set

    /** Nobody knows whether the undo arrived, or nobody does yet. */
    var undoMaybe = false
        private set

    /** A press was not let go for a while: then it is not undone by another one. */
    var heldUp = false

    /** The answers of this visit are saved as done. */
    var saved = false

    /** What was saved of this test when its press was accepted. */
    var before: Saved? = null

    fun tapped(isUndo: Boolean) {
        clear()
        if (isUndo) back = phase
        phase = if (isUndo) Phase.UNDOING else Phase.PRESSING
    }

    private var back = Phase.READY

    fun refused(isUndo: Boolean, why: Refusal, signal: LiveSignal? = null) {
        clear()
        refusal = why
        refusedBy = signal
        ofUndo = isUndo
        needsConfirm = isUndo && why == Refusal.NOT_CONFIRMED
        phase = if (isUndo) back else Phase.READY
    }

    fun accepted(isUndo: Boolean, atMs: Long) {
        clear()
        sinceMs = atMs
        if (isUndo) {
            undone = true
            undoMaybe = true
        } else {
            pressed = true
        }
        phase = if (isUndo) Phase.UNDO_WATCHING else Phase.WATCHING
    }

    /** Also if nobody answered: then it cannot be accepted any more. */
    fun notSent(isUndo: Boolean) {
        clear()
        notSent = true
        ofUndo = isUndo
        if (isUndo) undone = false else pressed = false
        phase = if (isUndo) back else Phase.READY
    }

    fun finished(isUndo: Boolean, r: TouchWatch.Result, wasCut: Boolean, failed: Boolean) {
        clear()
        if (isUndo) {
            undoResult = r
            undoCut = wasCut
            undoFailed = failed
            undoMaybe = wasCut || failed
            phase = afterUndo()
        } else {
            result = r
            cut = wasCut
            sendFailed = failed
            phase = if (wasCut) Phase.CUT else Phase.ASKING
        }
    }

    fun notWatched(isUndo: Boolean, failed: Boolean) {
        clear()
        if (isUndo) {
            undoFailed = failed
        } else {
            notWatched = true
            sendFailed = failed
        }
        phase = if (isUndo) afterUndo() else Phase.NOT_WATCHED
    }

    private fun afterUndo() = if (answer == null) Phase.ASKING else Phase.UNDONE

    fun answered(a: Answer, offerStop: Boolean) {
        clear()
        answer = a
        phase = if (offerStop) Phase.OFFER_STOP else Phase.RECORDED
    }

    fun goOn() {
        if (phase == Phase.OFFER_STOP) phase = Phase.RECORDED
    }

    /** NEXT, on what the undo did. */
    fun seen() {
        if (phase == Phase.UNDONE) phase = Phase.RECORDED
    }

    fun clear() {
        refusal = null
        refusedBy = null
        notSent = false
        notTaken = null
        needsConfirm = false
    }

    /** What is to be saved of the press. What is not known is left out. */
    fun facts(): Map<String, String> = LinkedHashMap<String, String>().also { a ->
        if (!pressed) return@also
        a[AnswerKeys.SENT] = "true"
        if (sendFailed) a[AnswerKeys.SEND_FAILED] = "true"
        result?.let { r ->
            r.before?.let { a[AnswerKeys.BEFORE] = it.toString() }
            r.after?.let { a[AnswerKeys.AFTER] = it.toString() }
            if (!cut) a[AnswerKeys.MOVED] = r.moved.toString()
            r.stop?.let { a[AnswerKeys.STOP] = it.name }
        }
        answer?.let { a[AnswerKeys.ANSWER] = it.name }
        if (undone) {
            a[AnswerKeys.UNDO] = "true"
            if (undoMaybe) a[AnswerKeys.UNDO_MAYBE] = "true"
            undoResult?.let { r -> if (!undoCut || r.moved) a[AnswerKeys.UNDO_MOVED] = r.moved.toString() }
        }
    }
}
