package com.chrisuthe.carsurvey.flow

import com.chrisuthe.carsurvey.core.AnswerKeys
import com.chrisuthe.carsurvey.core.Outcome
import com.chrisuthe.carsurvey.core.SectionId
import com.chrisuthe.carsurvey.core.Step
import com.chrisuthe.carsurvey.core.StepKind
import com.chrisuthe.carsurvey.core.Unseen

/** The drive: the tick of a passenger, and then nothing but STOP. Nothing that happens meanwhile asks for anything. */
internal class DriveFlow(private val flow: Flow, private val car: Car, private val nowMs: () -> Long) {
    /** "I am a passenger." Never saved, and only for as long as the page is looked at. */
    var ticked = false
        private set
    private var startedMs: Long? = null

    /** The recording ended by itself then. */
    private var endedMs: Long? = null

    /** What was recorded before a kill, in seconds. */
    private var earlier = 0
    private var savedAt = 0
    private var logged: String? = null
    val driving: Boolean get() = startedMs != null

    /** What there is of the speed. Null where it is not to be said: while driving, and until something is recorded. */
    val speed: SpeedState? get() = if (driving || flow.state?.section == null) null else flow.gps.state

    /** Since START, and not after the recording has ended. */
    val seconds: Int get() = startedMs?.let { (((endedMs ?: nowMs()) - it) / 1000).toInt() } ?: 0

    /** A press may be held: the ignition may have to be switched off, which is not for a car that is driven. */
    val blocked: Boolean get() = flow.state?.run { open || lockedOut } ?: false

    private val here: Boolean get() = (flow.place as? Place.AtStep)?.step == Step.Drive && !driving

    /** The page before it. */
    fun enter() {
        reset()
        flow.updateGps() // So that nothing is said of it that is not so any more in a moment.
        car.step(Step.Drive.id, StepKind.START, Step.Drive.label)
        logPage()
    }

    fun reset() {
        ticked = false
        startedMs = null
        endedMs = null
        logged = null
    }

    /** The app is not on the screen any more. */
    fun onLeft() {
        ticked = false
    }

    fun tick() {
        if (here) ticked = !ticked
    }

    fun start() {
        if (!here || !ticked || blocked || !flow.onScreen || !flow.mayAct()) return
        val old = flow.saved(SectionId.DRIVE, Step.Drive.id)
        val mine = old != null && !flow.has(SectionId.DRIVE, Step.Drive.id) && round(old.answers) == round()
        earlier = old?.answers?.get(SECONDS)?.toIntOrNull()?.takeIf { mine && old.outcome == Outcome.SKIPPED } ?: 0
        startedMs = nowMs()
        car.step(Step.Drive.id, StepKind.SIGNAL, "started")
        logPage()
        saveSoFar()
    }

    fun update() {
        if (here && flow.recording && !flow.moved) logPage()
        if (!driving) return
        if (endedMs == null && !flow.recording) endedMs = nowMs()
        if (seconds - savedAt >= SAVE_EVERY_S) saveSoFar()
    }

    /** STOP: the recording ends with it. */
    fun stop() {
        if (!driving) return
        update()
        val total = earlier + seconds
        car.step(Step.Drive.id, StepKind.SIGNAL, "stopped after ${Words.clock(seconds)}")
        car.step(Step.Drive.id, StepKind.END, Outcome.DONE.name)
        flow.mark(SectionId.DRIVE, Step.Drive.id, Outcome.DONE, answers(total))
        flow.drove(total)
    }

    fun skip() {
        if (!here || !flow.mayAct()) return
        val old = flow.saved(SectionId.DRIVE, Step.Drive.id)
        if (old?.outcome != Outcome.DONE) {
            val part = old?.answers.orEmpty().filterKeys { it == SECONDS }
            flow.mark(SectionId.DRIVE, Step.Drive.id, Outcome.SKIPPED, part + answers(null))
        }
        car.step(Step.Drive.id, StepKind.END, Outcome.SKIPPED.name)
        flow.endOfRun(SectionId.DRIVE)
    }

    /** It is not done with that: what a kill leaves is gone on with. What was done before stays until there is a new one. */
    private fun saveSoFar() {
        savedAt = seconds
        if (flow.saved(SectionId.DRIVE, Step.Drive.id)?.outcome == Outcome.DONE) return
        flow.mark(SectionId.DRIVE, Step.Drive.id, Outcome.SKIPPED, answers(earlier + seconds) + (AnswerKeys.WHY to Unseen.INTERRUPTED))
    }

    private fun answers(seconds: Int?): Map<String, String> = LinkedHashMap<String, String>().also { a ->
        seconds?.let { a[SECONDS] = it.toString() }
        round().takeIf { it > 0 }?.let { a[StartInfo.AGAIN] = it.toString() }
    }

    /** What there is of the drive in [round], in seconds. Nothing in any other section. */
    fun soFar(s: SectionId, round: Int): Int =
        flow.saved(s, Step.Drive.id)?.answers?.takeIf { round(it) == round }?.get(SECONDS)?.toIntOrNull() ?: 0

    private fun round() = flow.startOf(SectionId.DRIVE).again
    private fun round(answers: Map<String, String>) = answers[StartInfo.AGAIN]?.toIntOrNull() ?: 0

    /** What the page says. */
    fun page(): List<Said> = Words.drive(this, flow.recording)

    /** Once for each thing that it says. */
    private fun logPage() {
        val text = page().joinToString(" ") { it.text }
        if (text == logged) return
        logged = text
        car.step(Step.Drive.id, StepKind.PROMPT, text)
    }

    companion object {
        const val SECONDS = "seconds"
        private const val SAVE_EVERY_S = 10
    }
}
