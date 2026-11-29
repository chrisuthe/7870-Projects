package com.chrisuthe.carsurvey.flow

import com.chrisuthe.carsurvey.StartOutcome
import com.chrisuthe.carsurvey.core.EngineState
import com.chrisuthe.carsurvey.core.Outcome
import com.chrisuthe.carsurvey.core.Restored
import com.chrisuthe.carsurvey.core.SectionId
import com.chrisuthe.carsurvey.core.Step
import com.chrisuthe.carsurvey.core.StepKind

/** What the screens need of the recorder. None of it waits. */
internal interface Car {
    /** Null while there is no engine. */
    val state: EngineState?
    fun start(section: SectionId, onOutcome: (StartOutcome) -> Unit)
    fun cancelStart()
    fun end()
    fun step(stepId: String, kind: StepKind, text: String)
    fun fullRaw(on: Boolean)
    fun touched()
    fun powerCycled()
}

/** Which of the optional permissions are still to be asked for. */
internal interface Permissions {
    val notifications: Boolean
    val location: Boolean
}

/** What came from the engine, in order. */
internal sealed interface News {
    val atMs: Long

    data class Value(val code: Int, val before: Int?, val after: Int, override val atMs: Long) : News

    /** The connection or the CAN id is not what it was. */
    data class Break(override val atMs: Long) : News
}

/** Which screen is shown. */
internal sealed interface Place {
    data object Loading : Place
    data object Unsupported : Place
    data object Welcome : Place
    data object Notifications : Place
    data object Location : Place
    data object WhichCar : Place
    data object Details : Place
    data object Home : Place
    data object AddRun : Place
    data class NotYet(val title: String) : Place

    /** [resume] is the step to go on with; a run that is gone on with stays without tests if it was. */
    data class Start(val section: SectionId, val resume: String?, val stayWithoutTests: Boolean) : Place
    data class Raw(val section: SectionId, val step: Step) : Place
    data class AtStep(val section: SectionId, val step: Step) : Place
    data class Finished(val section: SectionId) : Place
    data object PutBack : Place
}

/**
 * Where the tester is and what a tap does. It outlives the activity, so that turning the screen loses nothing.
 * Everything here runs on one thread, waits for nothing, and asks for the state anew each time.
 */
internal class Flow(
    private val car: Car,
    private val store: ProgressStore,
    private val permissions: Permissions,
    private val nowMs: () -> Long,
) {
    /** A section that was asked for. */
    class Starting(val section: SectionId, val sinceMs: Long)

    /** A section that was started. */
    class Run(val section: SectionId, val sinceMs: Long, val noService: Boolean) {
        var startId: Int? = null
        var withoutTests = false

        /** The busy codes of its snapshot, if it was taken now: the saved ones may not be there yet. */
        var busy: Set<Int>? = null
    }

    var place: Place = Place.Loading
        private set
    var starting: Starting? = null
        private set
    var run: Run? = null
        private set
    var step: StepRun? = null
        private set

    /** Said on Home, until something else is done there. */
    var message: String? = null
        private set

    /** What the tester is typing, by field. */
    val drafts = HashMap<String, String>()

    /** Set once it is known. Null until then. */
    var isHeadUnit: Boolean? = null

    private var later: Int? = null
    private var tickedFor: Int? = null
    private var verifiedAt: Snap? = null
    private var prompted: Pair<StartView, Int?>? = null

    val snap: Snap get() = store.snapshot
    val state: EngineState? get() = car.state
    val live: Int? get() = state?.takeIf { it.connected }?.id
    val original: Int? get() = snap.originalId ?: state?.originalId
    fun title(s: SectionId): String = snap.survey.title(s)

    /** Whether the section of [run] is being recorded. Just after the start the state may not say so yet. */
    val recording: Boolean
        get() {
            val r = run ?: return false
            return state?.section == r.section || nowMs() - r.sinceMs < SHOW_MS
        }

    /** Whether the start has taken so long that the tester is to be told. */
    val startingLong: Boolean get() = starting?.let { nowMs() - it.sinceMs >= PATIENCE_MS } ?: false

    /** Whether a press from before is to be told about. */
    val held: Boolean get() = state?.run { !touching && (open || lockedOut) } ?: false

    val onRunScreen: Boolean
        get() = place.let { it is Place.Start || it is Place.Raw || it is Place.AtStep || it is Place.Finished || it == Place.PutBack }

    // ---- what happens by itself ----

    /** Called whenever something may have changed, and while a screen is shown. */
    fun update(news: List<News> = emptyList()) {
        for (n in news) when (n) {
            is News.Value -> step?.onValue(n.code, n.before, n.after, n.atMs)
            is News.Break -> step?.onBreak(n.atMs)
        }
        if (place == Place.Loading) enter()
        val s = state
        if (s != null && s.fullRaw && s.id != null && s.id != tickedFor) car.fullRaw(false) // Given for another id than it fell on.
        run?.let { if (recording) keepStep() }
        logPrompt()
        if (Restore.matches(original, live)) {
            later = null
            verify()
        }
        if (place == Place.Home && later != live && Restore.needed(original, live, busy)) place = Place.PutBack
    }

    private val busy: Boolean get() = state?.section != null || run != null || starting != null

    private fun enter() {
        if (isHeadUnit == false) {
            place = Place.Unsupported
        } else if (isHeadUnit != null && snap.loaded) {
            place = if (snap.profileKey == null) Place.Welcome else Place.Home
        }
    }

    private fun keepStep() {
        val s = step ?: return
        s.tick(nowMs())
        if (s.phase == StepRun.Phase.DONE) finish(Outcome.DONE)
    }

    private fun verify() {
        if (busy || !snap.loaded || snap === verifiedAt || Restore.toMark(snap, Restored.VERIFIED).isEmpty()) return
        verifiedAt = snap
        store.restored(Restored.VERIFIED)
    }

    // ---- the first time ----

    fun welcomed() {
        place = when {
            permissions.notifications -> Place.Notifications
            permissions.location -> Place.Location
            else -> Place.WhichCar
        }
    }

    fun permissionAnswered() {
        place = if (place == Place.Notifications && permissions.location) Place.Location else Place.WhichCar
    }

    /** [key] is a profile's, or [OTHER_CAR]. */
    fun chooseCar(key: String) {
        store.setProfile(key)
        place = Place.Details
    }

    fun saveDetails() {
        val typed = DETAILS.associateWith { drafts["details.$it"].orEmpty().trim() }.filterValues { it.isNotEmpty() }
        if (typed.isNotEmpty()) store.mark(SectionId.NOTES, "details", Outcome.DONE, typed)
        place = Place.Home
    }

    fun skipDetails() {
        place = Place.Home
    }

    // ---- home ----

    /** The section that RESUME goes to, if there is something left to do in it. */
    fun resumable(): SectionId? = snap.last?.takeIf { s ->
        s in snap.survey.sections() && stepsOf(s).any { snap.outcome(s, it.id) == null }
    }

    fun stepsOf(s: SectionId): List<Step> = snap.survey.steps(s, null)

    fun done(s: SectionId): Int = stepsOf(s).count { snap.outcome(s, it.id) != null }

    fun open(s: SectionId) {
        message = null
        prompted = null
        place = if (stepsOf(s).isEmpty()) Place.NotYet(title(s)) else Place.Start(s, null, stayWithoutTests = false)
    }

    fun notYet(title: String) {
        message = null
        place = Place.NotYet(title)
    }

    fun addRun() {
        message = null
        drafts.remove("run")
        place = Place.AddRun
    }

    fun saveRun() {
        val name = drafts.remove("run").orEmpty().trim().take(NAME_MAX)
        if (name.isEmpty()) return
        store.addRun(name)
        place = Place.Home
    }

    fun putBack() {
        place = Place.PutBack
    }

    /** From Home. */
    fun resume(s: SectionId) {
        message = null
        val step = stepsOf(s).firstOrNull { snap.outcome(s, it.id) == null }?.id
        resumeAt(s, step)
    }

    /** On a screen that says that the recording has stopped. */
    fun resumeHere() {
        when (val p = place) {
            is Place.AtStep -> resumeAt(p.section, p.step.id)
            is Place.Raw -> resumeAt(p.section, p.step.id)
            else -> Unit
        }
    }

    private fun resumeAt(s: SectionId, stepId: String?) {
        val start = snap.answers(s, START)
        val startId = start[KEY_ID]?.toIntOrNull()
        val without = start[KEY_WITHOUT_TESTS] == "true" || (run?.section == s && run?.withoutTests == true)
        prompted = null
        fun mayGo() = RunStart.resumesAt(RunStart.kind(s), live, expected(s), startId, without)
        val viaStart = Place.Start(s, stepId, stayWithoutTests = without)
        if (!mayGo()) {
            endRun()
            place = viaStart
            return
        }
        begin(s) {
            // It may have taken a while, and something else may be chosen by now.
            if (mayGo()) {
                logStart(s, "Resumed")
                enterRun(s, stepId, without)
            } else {
                place = viaStart
            }
        }
    }

    // ---- the start of a run ----

    fun expected(s: SectionId): Boolean = live?.let { snap.survey.expects(s, it) } ?: false

    fun startView(p: Place.Start): StartView =
        RunStart.view(RunStart.kind(p.section), live, expected(p.section), run?.section == p.section && recording)

    /** CONTINUE. */
    fun proceed() {
        val p = place as? Place.Start ?: return
        when (val view = startView(p)) {
            StartView.READY, StartView.INTRO_OR_READY -> begin(p.section) {
                logStart(p.section, startText(p, view))
                // Otherwise it is recorded from here on, and the screen goes on from what it sees.
                if (expected(p.section)) enterRun(p.section, p.resume, p.stayWithoutTests)
            }
            StartView.MATCH -> enterRun(p.section, p.resume, p.stayWithoutTests)
            else -> Unit
        }
    }

    /** I'M CHANGING IT NOW. */
    fun changing() {
        val p = place as? Place.Start ?: return
        val text = startText(p, startView(p))
        begin(p.section) { logStart(p.section, text) }
    }

    /** CARRY ON WITHOUT TESTS. */
    fun carryOn() {
        val p = place as? Place.Start ?: return
        val view = startView(p)
        if (view == StartView.CHANGING || view == StartView.OTHER) enterRun(p.section, p.resume, withoutTests = true)
        if (view == StartView.NO_ID) begin(p.section) {
            logStart(p.section, startText(p, view))
            enterRun(p.section, p.resume, withoutTests = true)
        }
    }

    private fun begin(s: SectionId, then: () -> Unit) {
        if (starting != null) return
        val mine = Starting(s, nowMs())
        starting = mine
        message = null
        car.start(s) { outcome ->
            if (starting !== mine) {
                // Given up meanwhile: what begins all the same is ended, unless it is the next one's.
                if (outcome != StartOutcome.CANCELLED && outcome != StartOutcome.NO_ENGINE && starting == null && run == null) car.end()
                return@start
            }
            starting = null
            when (outcome) {
                StartOutcome.STARTED, StartOutcome.STARTED_WITHOUT_SERVICE -> {
                    run = Run(s, nowMs(), outcome == StartOutcome.STARTED_WITHOUT_SERVICE)
                    step = null
                    tickedFor = null
                    later = null
                    if (s != SectionId.CURRENT) store.clearRestored(s)
                    store.setLast(s)
                    then()
                }
                StartOutcome.NO_ENGINE -> {
                    endRun()
                    message = Words.NO_ENGINE
                    place = Place.Home
                }
                StartOutcome.CANCELLED -> Unit
            }
        }
    }

    fun cancelStart() {
        if (starting != null) car.cancelStart()
    }

    private fun enterRun(s: SectionId, stepId: String?, withoutTests: Boolean) {
        val r = run ?: return
        r.startId = live
        r.withoutTests = r.withoutTests || withoutTests
        val answers = LinkedHashMap<String, String>()
        live?.let { answers[KEY_ID] = it.toString() }
        answers[KEY_WITHOUT_TESTS] = r.withoutTests.toString()
        store.mark(s, START, Outcome.DONE, answers)
        car.step(START, StepKind.ANSWER, answers.entries.joinToString(" ") { "${it.key}=${it.value}" })
        car.step(START, StepKind.END, "done")
        val steps = stepsOf(s)
        val first = steps.firstOrNull { it.id == stepId } ?: steps.firstOrNull { snap.outcome(s, it.id) == null } ?: steps.first()
        if (RunStart.asksForRaw(live)) {
            place = Place.Raw(s, first)
            car.step(RAW, StepKind.START, RAW)
            car.step(RAW, StepKind.PROMPT, Words.RAW + " " + Words.RAW_TICK)
        } else {
            goTo(s, first)
        }
    }

    /** What the start screen says. */
    private fun startText(p: Place.Start, view: StartView): String =
        (listOf(Words.setting(live)) + Words.start(view, RunStart.kind(p.section), title(p.section))).joinToString(" ")

    private fun logStart(s: SectionId, text: String) {
        prompted = null
        car.step(START, StepKind.START, title(s))
        car.step(START, StepKind.PROMPT, text)
    }

    /** While the start screen waits, once for each thing that it says. */
    private fun logPrompt() {
        val p = place as? Place.Start ?: return
        if (run == null || !recording) return
        val now = startView(p) to live
        if (now == prompted) return
        prompted = now
        car.step(START, StepKind.PROMPT, startText(p, now.first))
    }

    // ---- the tick ----

    /** A tap on the tick while [shownId] was on the screen. Whether it is on is only ever read from the state. */
    fun tickRaw(shownId: Int?) {
        val s = state ?: return
        if (s.fullRaw) return car.fullRaw(false)
        val r = run ?: return
        if (shownId == null || shownId != live || s.section != r.section || !RunStart.asksForRaw(shownId)) return
        tickedFor = shownId
        car.fullRaw(true)
    }

    fun rawDone() {
        val p = place as? Place.Raw ?: return
        car.step(RAW, StepKind.ANSWER, "full raw data=" + (state?.fullRaw == true))
        car.step(RAW, StepKind.END, "done")
        goTo(p.section, p.step)
    }

    // ---- the steps ----

    private fun goTo(s: SectionId, next: Step) {
        drafts.remove("step")
        val busyCodes = run?.busy ?: BusyCodes.parse(snap.answers(s, Step.Snapshot.id)[StepRun.BUSY])
        place = Place.AtStep(s, next)
        step = StepRun(next, busyCodes) { kind, text -> if (recording) car.step(next.id, kind, text) }.also { it.begin(nowMs()) }
    }

    /** Any button of a run's screen. */
    fun tapped(label: String) {
        if (!recording) return
        val id = when (val p = place) {
            is Place.AtStep -> p.step.id
            is Place.Raw -> RAW
            is Place.Start -> START
            else -> return
        }
        car.step(id, StepKind.TAP, label)
    }

    /** The screen was touched, anywhere. */
    fun touched() {
        if (onRunScreen) car.touched()
    }

    fun go() = act { it.go(nowMs()) }
    fun again() = act { it.again(nowMs()) }
    fun answer(value: String) = act { it.answer(value, nowMs()) }
    fun nextPage() = act { it.next() }
    fun write() = act { it.write(drafts.remove("step").orEmpty(), nowMs()) }
    fun skip() = act { finish(Outcome.SKIPPED) }
    fun notFitted() = act { finish(Outcome.NOT_FITTED) }

    private inline fun act(what: (StepRun) -> Unit) {
        val s = step ?: return
        if (!recording) return
        what(s)
        if (step === s && s.phase == StepRun.Phase.DONE) finish(Outcome.DONE)
    }

    private fun finish(outcome: Outcome) {
        val p = place as? Place.AtStep ?: return
        val s = step ?: return
        store.mark(p.section, p.step.id, outcome, if (outcome == Outcome.DONE) s.answers else emptyMap())
        car.step(p.step.id, StepKind.END, outcome.name)
        if (p.step == Step.Snapshot && outcome == Outcome.DONE) run?.busy = BusyCodes.parse(s.answers[StepRun.BUSY])
        val steps = stepsOf(p.section)
        val next = steps.getOrNull(steps.indexOf(p.step) + 1)
        if (next != null) return goTo(p.section, next)
        endRun()
        place = if (p.section == SectionId.CURRENT) Place.Finished(p.section) else Place.PutBack
    }

    // ---- leaving ----

    /** BACK, on the screen or the unit's own. False if the app is to be left. */
    fun back(): Boolean {
        if (starting != null) {
            cancelStart()
            return true
        }
        when (val p = place) {
            Place.Loading, Place.Unsupported, Place.Welcome, Place.Home -> return false
            Place.Notifications, Place.Location, Place.WhichCar -> place = Place.Welcome
            Place.Details -> place = Place.WhichCar
            Place.AddRun, is Place.NotYet, is Place.Finished -> place = Place.Home
            Place.PutBack -> putBackLater()
            is Place.Start, is Place.Raw -> home()
            is Place.AtStep -> {
                val steps = stepsOf(p.section)
                val before = steps.getOrNull(steps.indexOf(p.step) - 1)
                if (before == null || !recording) {
                    home()
                } else {
                    car.step(p.step.id, StepKind.END, "back")
                    goTo(p.section, before)
                }
            }
        }
        return true
    }

    /** HOME: a run ends with that. */
    fun home() {
        if (recording) (place as? Place.AtStep)?.let { car.step(it.step.id, StepKind.END, "left") }
        starting = null
        endRun()
        place = Place.Home
    }

    private fun endRun() {
        car.end()
        run = null
        step = null
        prompted = null
    }

    // ---- putting it back ----

    fun saidSo() {
        if (!Restore.matches(original, live)) store.restored(Restored.SAID_SO)
        later = live
        place = Place.Home
    }

    fun putBackLater() {
        later = live
        place = Place.Home
    }

    fun powerCycled() = car.powerCycled()

    companion object {
        const val OTHER_CAR = "other"
        const val START = "start"
        const val RAW = "raw"
        const val KEY_ID = "id"
        const val KEY_WITHOUT_TESTS = "withoutTests"
        val DETAILS = listOf("car", "year", "trim", "unit")
        const val NAME_MAX = 60

        /** How long a section that was started may be missing in the state. */
        const val SHOW_MS = 3_000L
        const val PATIENCE_MS = 1_000L
    }
}
