package com.chrisuthe.carsurvey.flow

import com.chrisuthe.carsurvey.StartOutcome
import com.chrisuthe.carsurvey.core.AnswerKeys
import com.chrisuthe.carsurvey.core.Confirm
import com.chrisuthe.carsurvey.core.EngineState
import com.chrisuthe.carsurvey.core.Outcome
import com.chrisuthe.carsurvey.core.Profiles
import com.chrisuthe.carsurvey.core.Restored
import com.chrisuthe.carsurvey.core.SectionId
import com.chrisuthe.carsurvey.core.Step
import com.chrisuthe.carsurvey.core.StepKind
import com.chrisuthe.carsurvey.core.Tap
import com.chrisuthe.carsurvey.core.TouchEvent
import com.chrisuthe.carsurvey.core.TouchTest
import com.chrisuthe.carsurvey.core.Trouble
import java.util.Collections
import java.util.WeakHashMap

/** What the screens need of the recorder. None of it waits. */
internal interface Car {
    /** Null while there is no engine. */
    val state: EngineState?

    /** What is wrong with the recording now. */
    val trouble: Set<Trouble>

    /** What went wrong since the process started. */
    val logProblems: List<String>
    fun start(section: SectionId, onOutcome: (StartOutcome) -> Unit)
    fun cancelStart()
    fun end()
    fun step(stepId: String, kind: StepKind, text: String)
    fun fullRaw(on: Boolean)
    fun touched()
    fun powerCycled()
    fun confirm(items: Set<Confirm>, tap: Tap)

    /** How fast it goes, for what decides about a press. */
    fun speed(mps: Float, accuracyM: Float?)

    /** One press of one button in the car. */
    fun sendPress(test: TouchTest, tap: Tap)

    /** One press that undoes the last one. */
    fun sendUndo(test: TouchTest, tap: Tap)
    fun keepStopped(section: SectionId)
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

    /** It has changed, and what it was may not be written. */
    data class Unmasked(val code: Int, val after: Int, override val atMs: Long) : News

    /** It has changed, and what it is may not be written. */
    data class Masked(val code: Int, override val atMs: Long) : News

    /** The connection or the CAN id is not what it was. */
    data class Break(override val atMs: Long) : News

    data class Touch(val event: TouchEvent, override val atMs: Long) : News
}

/**
 * How much of a run there is, in its latest round. [all] and [done] are without the tests, [skipped] is with them.
 * [ended] if the tests have ended, and the tester was not shown that yet. [soFar] is what there is of the drive, in seconds.
 */
internal data class Count(val all: Int, val done: Int, val skipped: Int, val tests: Int = 0, val testsDone: Int = 0, val ended: Boolean = false, val soFar: Int = 0)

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
    data object More : Place

    /** Before a section that is not a run. [resume], [redo] and [again] are as in [Start]. */
    data class Begin(
        val section: SectionId, val resume: String? = null, val again: Boolean = false, val redo: Boolean = false,
    ) : Place
    data object AddRun : Place
    data class Rename(val section: SectionId) : Place
    data object Apps : Place
    data object Notes : Place

    /**
     * [resume] is the step to go on with, [redo] if it is to be done again; a run that is gone on with stays without
     * tests if it was. [again] is for a run that is done all again.
     */
    data class Start(
        val section: SectionId,
        val resume: String? = null,
        val stayWithoutTests: Boolean = false,
        val again: Boolean = false,
        val redo: Boolean = false,
    ) : Place

    /** CARRY ON WITHOUT TESTS was tapped. */
    data class Sure(val start: Start) : Place

    /** It was begun with another setting than [id]. */
    data class Again(val start: Start, val id: Int?, val withoutTests: Boolean) : Place

    /** It was begun with a setting, and the head unit does not say which one is chosen now. */
    data class NoId(val start: Start, val withoutTests: Boolean) : Place

    /** Before RESUME from Home. */
    data class Resume(val section: SectionId, val step: String?) : Place

    /** A run in which nothing is left to do was opened. */
    data class FinishedRun(val section: SectionId) : Place

    /** Looking at what was saved. Nothing is recorded. */
    data class Look(val section: SectionId, val step: Step) : Place
    data class Raw(val section: SectionId, val step: Step, val redo: Boolean = false) : Place
    data class AtStep(val section: SectionId, val step: Step) : Place
    data class Finished(val section: SectionId) : Place

    /** The drive was stopped. [seconds] is all that there is of it. */
    data class Drove(val seconds: Int) : Place
    data object PutBack : Place
    data object Export : Place
}

/**
 * Where the tester is and what a tap does. It outlives the activity, so that turning the screen loses nothing.
 * Everything here runs on one thread, waits for nothing, and asks for the state anew each time; what decides reads
 * the id once.
 */
internal class Flow(
    private val car: Car,
    private val store: ProgressStore,
    private val permissions: Permissions,
    device: Device,
    private val nowMs: () -> Long,
) {
    /** A section that was asked for. */
    class Starting(val section: SectionId, val sinceMs: Long)

    /** A section that was started. */
    class Run(val section: SectionId, val sinceMs: Long, val noService: Boolean) {
        var startId: Int? = null
        var withoutTests = false

        /** The steps are gone through, so another id is a change in the middle. */
        var entered = false

        /** The busy codes of its snapshot, if it was taken now. */
        var busy: Set<Int>? = null
        var raw = false

        /** It was written what a touch on it is like. */
        var touched = false
    }

    var place: Place = Place.Loading
        private set
    var starting: Starting? = null
        private set
    var run: Run? = null
        private set

    /** The step that is being done. Null on one that was done before. */
    var step: StepRun? = null
        private set

    /** Said on Home, until something else is done there. */
    var message: String? = null
        private set

    /** A name was to be saved, and there was none. */
    var nameMissing = false
        private set

    /** The setting is not the one that the run is recorded with, and the tester has not gone on since. */
    var moved = false
        private set

    /** They said that they put it back. */
    var movedWaiting = false
        private set

    /** CONTINUE was tapped, and the tick is not saved yet. */
    var rawLeaving = false
        private set

    /** The touch tests, which follow the run's steps. */
    val tests = TouchFlow(this, car, nowMs)

    val gps = GpsSwitch(device.speed, nowMs, car::speed)

    val audio = AudioFlow(device.speaker)

    val drive = DriveFlow(this, car, nowMs)

    val apps = AppsFlow(this, device.usage)

    val notes = NotesFlow(this)

    val export = ExportFlow(this, device.exports)

    /** What the tester is typing, by field. */
    val drafts = HashMap<String, String>()

    /** Set once it is known. Null until then. */
    var isHeadUnit: Boolean? = null

    /** What was saved here, which the store may not have done yet. */
    private val mine = HashMap<Pair<SectionId, String>, Saved>()
    private var later: Int? = null
    private var waitsForId = false

    /** Since when the app is on the screen. */
    private var shownMs: Long? = null
    private var tickedFor: Int? = null
    private var tickedMs: Long? = null
    private var verifiedAt: Snap? = null
    private var prompted: Pair<StartView, Int?>? = null
    private var changedFrom: Int? = null
    private var breakMs = nowMs()
    private var lastLive: Int? = null

    /** Since when there is no connection. */
    private var goneMs: Long? = nowMs()
    private val hadTrouble = HashSet<Trouble>()

    /** The car or the details are changed, from Home. */
    private var editing = false

    /** The car that was chosen here, which the store may not know yet. */
    private var chosenCar: String? = null

    /** The section that was started last, which the store may not know yet. */
    private var lastStarted: SectionId? = null

    val snap: Snap get() = store.snapshot
    val state: EngineState? get() = car.state
    val live: Int? get() = state?.takeIf { it.connected }?.id
    val original: Int? get() = snap.originalId ?: state?.originalId
    val originalLost: Boolean get() = snap.originalLost
    fun title(s: SectionId): String = snap.survey.title(s)

    /** Whether which car it is has to be said again, because what was saved of it may be older than the last answer. */
    val carDamaged: Boolean get() = snap.carLost && chosenCar == null

    /** Whether the touch tests of [id], if it has any, are not for the car that was chosen. */
    fun isOtherCar(id: Int?): Boolean = isOtherCar(id, chosenCar ?: snap.profileKey)

    private fun isOtherCar(id: Int?, key: String?): Boolean = id?.let(Profiles::forId)?.let { it.key != key } ?: false

    /** Whether the section of [run] is being recorded. Just after the start the state may not say so yet. */
    val recording: Boolean
        get() {
            val r = run ?: return false
            return state?.section == r.section || nowMs() - r.sinceMs < SHOW_MS
        }

    /** Whether it has been connected, with the same id, for long enough to watch something. */
    val steady: Boolean get() = steady(live)

    private fun steady(id: Int?): Boolean {
        noticeId(id)
        return id != null && nowMs() - breakMs >= STEADY_MS
    }

    /** Whether the app is on the screen. */
    val onScreen: Boolean get() = shownMs != null

    /** Whether the step that is shown may begin to watch, or go on. */
    val mayWatch: Boolean get() = mayWatch(live)

    /** A snapshot is of a car that is left alone, so it is only taken while the app is on the screen. */
    private fun mayWatch(id: Int?): Boolean {
        val since = shownMs
        val alone = step?.step != Step.Snapshot || (since != null && nowMs() - since >= STEADY_MS)
        return steady(id) && alone
    }

    /** The app came to the screen, or left it. Other steps go on without it: they may need the unit's own settings. */
    fun shown(now: Boolean) {
        if (!now) {
            if (shownMs != null && step?.step == Step.Snapshot) step?.onLeft()
            shownMs = null
            tests.onLeft()
            audio.stop()
            drive.onLeft()
            notes.save()
        } else if (shownMs == null) {
            shownMs = nowMs()
            apps.look()
        }
        updateGps()
    }

    fun updateGps() = gps.update(onScreen, state?.section != null)

    /** Whether the unit's own service has not answered for so long that the tester is to be told. Nobody who drives is. */
    val noAnswer: Boolean
        get() {
            val r = run ?: return false
            val since = maxOf(goneMs ?: return false, r.sinceMs)
            return recording && !drive.driving && nowMs() - since >= NO_ANSWER_MS
        }

    private fun noticeId(id: Int?) {
        if (id != lastLive) breakMs = nowMs()
        lastLive = id
    }

    /** Whether the start has taken so long that the tester is to be told. */
    val startingLong: Boolean get() = starting?.let { nowMs() - it.sinceMs >= PATIENCE_MS } ?: false

    /** Whether a press from before is to be told about. */
    val held: Boolean get() = state?.run { !touching && (open || lockedOut) } ?: false

    /** Whether the step that is shown was done before, and is not being done again. */
    val doneBefore: Boolean get() = (place as? Place.AtStep)?.let { it.step !is Step.Touch && step == null } ?: false

    /** Whether what is asked for may be left undone: not if there is an answer that this would erase. */
    val canSkip: Boolean get() = (place as? Place.AtStep)?.let { saved(it.section, it.step.id)?.outcome != Outcome.DONE } ?: false

    val mayBeDone: Boolean get() = step?.mayBeDone(nowMs()) ?: false

    val onRunScreen: Boolean
        get() = when (place) {
            is Place.Start, is Place.Begin, is Place.Sure, is Place.Again, is Place.NoId, is Place.Resume, is Place.Raw, is Place.AtStep,
            is Place.Finished, Place.PutBack -> true
            else -> false
        }

    // ---- what happens by itself ----

    /** Called whenever something may have changed, and while a screen is shown. */
    fun update(news: List<News> = emptyList()) {
        for (n in news) when (n) {
            is News.Value -> step?.onValue(n.code, n.before, n.after, n.atMs)
            is News.Unmasked -> step?.onUnmasked(n.code, n.after, n.atMs)
            is News.Masked -> step?.onMasked(n.code, n.atMs)
            is News.Break -> {
                breakMs = maxOf(breakMs, n.atMs)
                step?.onBreak(n.atMs)
                tests.onBreak()
            }
            is News.Touch -> tests.onEvent(n.event, n.atMs)
        }
        val s = state
        val id = s?.takeIf { it.connected }?.id
        noticeId(id)
        goneMs = if (s?.connected == true) null else goneMs ?: nowMs()
        updateGps()
        if (!recording) audio.stop()
        drive.update()
        // What a process before this one left, before any page can show or count it. It is asked of the store whether
        // this process did it already: what is watched in this one was not killed.
        if (snap.read && SETTLED.add(store)) tests.settleKills()
        if (place == Place.Loading) enter()
        if (s != null && s.fullRaw && s.id != null && s.id != tickedFor) car.fullRaw(false) // Given for another id than it fell on.
        logRaw(s)
        if (run != null && recording) {
            checkId(id)
            leaveRaw(s)
            if (!moved) keepStep(id)
        }
        tests.update()
        checkWaiting(id)
        logPrompt(id)
        hadTrouble += car.trouble
        if (Restore.matches(original, id)) {
            later = null
            verify()
        }
        if (place == Place.Home && later != id && Restore.needed(original, id, busy)) place = Place.PutBack
    }

    private val busy: Boolean get() = state?.section != null || run != null || starting != null

    private fun enter() {
        if (isHeadUnit == false) {
            place = Place.Unsupported
        } else if (isHeadUnit != null && snap.loaded) {
            place = if (snap.carLost) Place.WhichCar else if (snap.profileKey == null) Place.Welcome else Place.Home
        }
    }

    private fun keepStep(id: Int?) {
        val s = step ?: return
        s.tick(nowMs(), mayWatch(id), id)
        if (s.phase == StepRun.Phase.DONE) finish(Outcome.DONE)
    }

    private fun verify() {
        if (busy || !snap.loaded || snap === verifiedAt || Restore.toMark(snap, Restored.VERIFIED).isEmpty()) return
        verifiedAt = snap
        store.restored(Restored.VERIFIED)
    }

    /** One run is recorded with one setting. False while it is not that one. */
    private fun checkId(id: Int?): Boolean {
        val r = run ?: return false
        if (!r.entered || id == null) return !moved
        if (r.startId == null) {
            r.startId = id
            val info = startOf(r.section).next(id, r.withoutTests, again = false, isOtherCar(id))
            r.withoutTests = info.withoutTests
            saveStart(r.section, info)
        } else if (id != r.startId) {
            if (!moved) car.step(START, StepKind.SIGNAL, "id=$id")
            moved = true
        } else if (moved && movedWaiting) {
            goOnNow(r)
        }
        return !moved
    }

    /** PUT IT BACK AND GO ON. */
    fun goOn() {
        val r = run ?: return
        if (!moved || !recording) return
        movedWaiting = true
        if (live == r.startId) goOnNow(r)
    }

    /** What was begun is begun again, and the tick is asked for again: it is off. */
    private fun goOnNow(r: Run) {
        moved = false
        movedWaiting = false
        forgetTick()
        when (val p = place) {
            is Place.AtStep -> enterStep(p.section, p.step, fresh = tests.visit?.again ?: (step != null && !canSkip), r.startId)
            is Place.Raw -> enterStep(p.section, p.step, p.redo, r.startId)
            else -> Unit
        }
    }

    // ---- what is wrong ----

    /** What is to be said about saving. On the screens of a run it is one line at most. */
    fun troubles(home: Boolean): List<Line> {
        // Storage counts only for what is recorded: without a section nothing looks at it.
        val now = if (state?.section == null) car.trouble - Trouble.DETAILS_LOST else car.trouble
        val recording = listOfNotNull(
            Line(Words.NOT_WRITTEN, red = true).takeIf { Trouble.NOT_WRITTEN in now },
            Line(Words.DETAILS_LOST).takeIf { Trouble.DETAILS_LOST in now },
        )
        val answers = Words.answersTrouble(snap.problems, snap.saving)
        if (!home) return (recording + answers.filter { it.red }).sortedByDescending { it.red }.take(1)
        val gone = hadTrouble + Words.lost(car.logProblems) - now
        val some = Line(Words.SOME_LOST).takeIf { gone.isNotEmpty() && Trouble.NOT_WRITTEN !in now }
        return recording + listOfNotNull(some) + answers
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
        // First, so that no kill leaves the car without it.
        for (s in (snap.outcomes.keys + mine.keys.map { it.first }).filter { it.isRun }) {
            val info = startOf(s)
            if (isOtherCar(info.id, key) && !info.otherCar) saveStart(s, info.ofOtherCar())
        }
        chosenCar = key
        store.setProfile(key)
        if (editing) {
            place = Place.More
        } else {
            fillDetails()
            place = Place.Details
        }
    }

    fun saveDetails() {
        val typed = DETAILS.associateWith { drafts["details.$it"].orEmpty().trim() }.filterValues { it.isNotEmpty() }
        if (typed.isNotEmpty() || saved(SectionId.NOTES, DETAILS_STEP) != null) mark(SectionId.NOTES, DETAILS_STEP, Outcome.DONE, typed)
        afterDetails()
    }

    fun skipDetails() = afterDetails()

    private fun afterDetails() {
        place = if (editing) Place.More else Place.Home
    }

    /** What is saved, not what was typed and left. */
    private fun fillDetails() {
        val saved = saved(SectionId.NOTES, DETAILS_STEP)?.answers.orEmpty()
        for (k in DETAILS) drafts["details.$k"] = saved[k].orEmpty()
    }

    // ---- home ----

    /** What there is of a step, saved or about to be. */
    fun saved(s: SectionId, stepId: String): Saved? = mine[s to stepId] ?: snap.saved(s, stepId)

    fun mark(s: SectionId, stepId: String, outcome: Outcome, answers: Map<String, String>) {
        mine[s to stepId] = Saved(outcome, LinkedHashMap(answers))
        store.mark(s, stepId, outcome, answers)
    }

    /** The latest start of a run, or one that says nothing. */
    fun startOf(s: SectionId): StartInfo = StartInfo.of(saved(s, START)?.answers) ?: StartInfo.NONE

    private fun saveStart(s: SectionId, info: StartInfo) = mark(s, START, Outcome.DONE, info.answers())

    /** With which setting the run was begun. */
    fun begunWith(s: SectionId): Int? = startOf(s).id

    /** Whether the step has an outcome in the run's latest round. */
    fun has(s: SectionId, stepId: String, round: Int = startOf(s).again): Boolean =
        saved(s, stepId)?.let { (it.answers[StartInfo.AGAIN]?.toIntOrNull() ?: 0) == round && TouchSaves.isOutcome(it) } ?: false

    /** Without the touch tests. */
    fun stepsOf(s: SectionId): List<Step> = snap.survey.steps(s, null)

    fun allOf(s: SectionId): List<Step> = stepsOf(s) + tests.testsOf(s)

    fun done(s: SectionId): Int = count(s).done

    fun count(s: SectionId): Count {
        val round = startOf(s).again
        val done = stepsOf(s).filter { has(s, it.id, round) }
        val all = tests.testsOf(s)
        // What a stop leaves undone is not going to be done any more.
        val tested = all.filter { tests.settled(s, it, round) || tests.stopped(s) }
        val skipped = (done + tested).count { saved(s, it.id)?.outcome == Outcome.SKIPPED }
        val soFar = drive.soFar(s, round)
        return Count(stepsOf(s).size, done.size, skipped, all.size, tested.size, all.isNotEmpty() && tests.mustShow(s), soFar)
    }

    private fun firstLeft(s: SectionId): Step? = startOf(s).again.let { round ->
        stepsOf(s).firstOrNull { !has(s, it.id, round) }
            ?: tests.testsOf(s).let { all ->
                val open = all.firstOrNull { !tests.settled(s, it, round) }
                // Nothing is left to do of tests that have ended, but that they have is shown once.
                if (!tests.stopped(s)) open else if (tests.mustShow(s)) open ?: all.firstOrNull() else null
            }
    }

    /** The section that RESUME goes to, if there is something left to do in it. */
    fun resumable(): SectionId? =
        (lastStarted ?: snap.last)?.takeIf { s -> s in snap.survey.sections() && firstLeft(s) != null }

    fun open(s: SectionId) {
        message = null
        changedFrom = null
        if (stepsOf(s).isEmpty()) return
        place = when {
            s == SectionId.APPS -> Place.Apps.also { apps.open() }
            s == SectionId.NOTES -> Place.Notes.also { notes.open() }
            firstLeft(s) == null -> Place.FinishedRun(s)
            else -> startOfSection(s)
        }
    }

    private fun startOfSection(s: SectionId, resume: String? = null, again: Boolean = false, redo: Boolean = false): Place =
        if (s.isRun) Place.Start(s, resume, again = again, redo = redo) else Place.Begin(s, resume, again, redo)

    fun more() {
        message = null
        editing = true
        place = Place.More
    }

    fun changeCar() {
        editing = true
        place = Place.WhichCar
    }

    fun changeDetails() {
        editing = true
        fillDetails()
        place = Place.Details
    }

    fun addRun() {
        message = null
        nameMissing = false
        drafts.remove("run")
        place = Place.AddRun
    }

    /** Only while nothing is recorded under the old name. */
    fun mayRename(s: SectionId): Boolean =
        RunStart.kind(s) == RunStart.Kind.ADDED && s in snap.survey.sections() && snap.idsSeen[s].isNullOrEmpty() &&
            lastStarted != s && snap.last != s && saved(s, START) == null && stepsOf(s).none { saved(s, it.id) != null }

    fun rename() {
        val s = (place as? Place.Start)?.section ?: return
        if (!mayRename(s) || run != null) return
        nameMissing = false
        drafts["run"] = title(s)
        place = Place.Rename(s)
    }

    /** ADD, or SAVE of another name. */
    fun saveRun() {
        val name = drafts["run"].orEmpty().trim().take(NAME_MAX)
        nameMissing = name.isEmpty()
        if (nameMissing) return
        drafts.remove("run")
        val p = place
        if (p is Place.Rename) {
            store.renameRun(p.section.value.substringAfter("added-").toInt() - 1, name)
            place = Place.Start(p.section)
        } else {
            store.addRun(name)
            place = Place.Home
        }
    }

    fun putBack() {
        place = Place.PutBack
    }

    // ---- export ----

    /** Why EXPORT is not for now, if it is not. */
    val notNow: NotNow? get() = ExportGate.why(state, busy, apps.reading)

    /** EXPORT, on Home. It ends nothing. */
    fun openExport() {
        if (place != Place.Home || refusesExport()) return
        export.afterPutBack = Restore.needed(original, live, sectionActive = false)
        if (export.afterPutBack) place = Place.PutBack else toExport()
    }

    /** Says why on Home, if it does. */
    private fun refusesExport(): Boolean {
        val no = notNow
        message = no?.let { Words.notNow(it) }
        return no != null
    }

    private fun toExport() {
        place = Place.Export
        export.open()
    }

    /** The way back from it. */
    fun leaveExport() {
        if (place == Place.Export) place = Place.Home
    }

    // ---- looking through ----

    fun lookThrough() {
        val s = (place as? Place.FinishedRun)?.section ?: return
        place = Place.Look(s, stepsOf(s).first())
    }

    fun allAgain() {
        val s = (place as? Place.FinishedRun)?.section ?: return
        place = startOfSection(s, again = true)
    }

    private fun look(p: Place.Look, by: Int) {
        val steps = allOf(p.section)
        place = steps.getOrNull(steps.indexOf(p.step) + by)?.let { Place.Look(p.section, it) } ?: Place.FinishedRun(p.section)
    }

    // ---- resume ----

    /** From Home. Nothing is recorded before [resumeNow]. */
    fun resume(s: SectionId) {
        message = null
        changedFrom = null
        place = Place.Resume(s, firstLeft(s)?.id)
    }

    /** RESUME, there or on a screen that says that the recording has stopped. */
    fun resumeNow() {
        if (drive.driving) return
        when (val p = place) {
            is Place.Resume -> resumeAt(p.section, p.step)
            is Place.AtStep -> if (!recording) resumeAt(p.section, p.step.id)
            is Place.Raw -> if (!recording) resumeAt(p.section, p.step.id)
            else -> Unit
        }
    }

    private fun resumeAt(s: SectionId, stepId: String?) {
        if (!s.isRun) {
            return begin(s) {
                logStart(s, "Resumed")
                enterSection(Place.Begin(s, resume = stepId))
            }
        }
        val info = StartInfo.of(saved(s, START)?.answers)
        val id = live
        val viaStart = Place.Start(s, stepId, stayWithoutTests = info?.carriedOn ?: false)
        if (!RunStart.resumesAt(id, expected(s, id), info)) {
            endRun()
            place = viaStart
            return
        }
        begin(s) {
            // It may have taken a while, and something else may be chosen by now.
            if (live == id) {
                logStart(s, "Resumed")
                enterRun(viaStart, id, viaStart.stayWithoutTests, again = false)
            } else {
                place = viaStart
            }
        }
    }

    // ---- the start of a run ----

    private fun expected(s: SectionId, id: Int?): Boolean = id != null && snap.survey.expects(s, id)

    fun startView(p: Place.Start, id: Int?): StartView =
        RunStart.view(RunStart.kind(p.section), id, expected(p.section, id), run?.section == p.section && recording)

    /** What is to be done about the note of the first setting, while [id] is chosen. */
    fun note(id: Int?): Note = when {
        originalLost -> Note.LOST
        original != null && id == null -> Note.UNKNOWN
        original != null && id != original -> Note.KEEP
        else -> Note.WRITE
    }

    /** Whether it is still the one from when they tapped I'M CHANGING IT NOW, in a run that cannot tell. */
    fun unchanged(id: Int?): Boolean =
        id != null && id == changedFrom && (place as? Place.Start)?.let { RunStart.kind(it.section) } == RunStart.Kind.ADDED

    private fun hint(s: SectionId): String =
        Profiles.ALL.firstOrNull { it.key == snap.profileKey }?.runs?.firstOrNull { SectionId.run(it.key) == s }?.hint.orEmpty()

    fun startWords(p: Place.Start, view: StartView, id: Int?): List<String> =
        Words.start(view, RunStart.kind(p.section), title(p.section), hint(p.section), note(id))

    /** CONTINUE. */
    fun proceed() {
        val p = place as? Place.Start ?: return
        val id = live
        val view = startView(p, id)
        if (view == StartView.READY || view == StartView.INTRO_OR_READY || view == StartView.MATCH) {
            enterOrAsk(p, view, id, p.stayWithoutTests)
        }
    }

    /** I'M CHANGING IT NOW. */
    fun changing() {
        val p = place as? Place.Start ?: return
        val id = live
        val text = startText(p, startView(p, id), id)
        begin(p.section) {
            changedFrom = id
            logStart(p.section, text)
        }
    }

    /** CARRY ON WITHOUT TESTS: asks once. */
    fun carryOn() {
        val p = place as? Place.Start ?: return
        if (startView(p, live) in WITHOUT) place = Place.Sure(p)
    }

    /** YES. */
    fun sure() {
        val p = (place as? Place.Sure)?.start ?: return
        val id = live
        val view = startView(p, id)
        place = p
        if (view in WITHOUT) enterOrAsk(p, view, id, withoutTests = true)
    }

    private fun enterOrAsk(p: Place.Start, view: StartView, id: Int?, withoutTests: Boolean) {
        val info = startOf(p.section)
        if (id == null && info.id != null) {
            place = Place.NoId(p, withoutTests)
        } else if (!p.again && RunStart.isAnother(id, info)) {
            place = Place.Again(p, id, withoutTests)
        } else {
            enter(p, view, id, withoutTests, p.again)
        }
    }

    /** Whether it goes on by itself when the head unit says which setting is chosen. */
    val waitingForId: Boolean get() = place is Place.NoId && waitsForId && recording

    /** WAIT. It is recorded from here on: the id may come while another app is on the screen. */
    fun waitForId() {
        val p = place as? Place.NoId ?: return
        val s = p.start.section
        if (run?.section == s && recording) {
            waitsForId = true
            return checkWaiting(live)
        }
        begin(s) {
            startOf(s).id?.let { logStart(s, Words.noId(it)) }
            waitsForId = true
            checkWaiting(live)
        }
    }

    private fun checkWaiting(id: Int?) {
        val p = place as? Place.NoId ?: return
        if (id == null || starting != null) return
        if (!waitingForId) {
            place = p.start // Where there is another way on now.
            return
        }
        waitsForId = false
        val info = startOf(p.start.section)
        if (id != info.id) {
            place = Place.Again(p.start, id, p.withoutTests)
        } else {
            logStart(p.start.section, "Resumed")
            enterRun(p.start, id, info.carriedOn, p.start.again)
        }
    }

    /** START THIS RUN AGAIN, at the id that was asked about. */
    fun startAgain() {
        val p = place as? Place.Again ?: return
        val id = live
        place = p.start
        if (id == p.id) enter(p.start, startView(p.start, id), id, p.withoutTests, again = true)
    }

    private fun enter(p: Place.Start, view: StartView, id: Int?, withoutTests: Boolean, again: Boolean) {
        if (run?.section == p.section && recording) return enterRun(p, id, withoutTests, again)
        val text = startText(p, view, id)
        begin(p.section) {
            logStart(p.section, text)
            // Otherwise it is recorded from here on, and the screen goes on from what it sees.
            if (live == id) enterRun(p, id, withoutTests, again)
        }
    }

    /** CONTINUE, before a section that is not a run. It has no CAN setting of its own: whichever is chosen is fine. */
    fun beginSection() {
        val p = place as? Place.Begin ?: return
        begin(p.section) {
            logStart(p.section, (listOf(Words.BLUETOOTH) + Words.begin(p.section).map { it.text }).joinToString(" "))
            enterSection(p)
        }
    }

    private fun enterSection(p: Place.Begin) {
        val s = p.section
        if (p.again) mark(s, START, Outcome.DONE, mapOf(StartInfo.AGAIN to (startOf(s).again + 1).toString()))
        car.step(START, StepKind.END, "done")
        val first = stepsOf(s).firstOrNull { it.id == p.resume && !p.again } ?: firstLeft(s) ?: return endOfRun(s)
        enterStep(s, first, p.redo, live)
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
                    waitsForId = false
                    forgetTick()
                    moved = false
                    movedWaiting = false
                    later = null
                    lastStarted = s
                    tests.begun(s)
                    audio.begun()
                    if (s.isRun && s != SectionId.CURRENT) store.clearRestored(s)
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

    private fun enterRun(p: Place.Start, id: Int?, withoutTests: Boolean, again: Boolean) {
        val r = run ?: return
        val s = p.section
        r.startId = id
        val info = startOf(s).next(id, r.withoutTests || withoutTests, again, isOtherCar(id))
        r.withoutTests = info.withoutTests
        r.entered = true
        r.busy = null
        saveStart(s, info)
        car.step(START, StepKind.ANSWER, info.answers().entries.joinToString(" ") { "${it.key}=${it.value}" })
        car.step(START, StepKind.END, "done")
        val resumed = allOf(s).firstOrNull { it.id == p.resume && !again }
        val first = resumed ?: firstLeft(s) ?: return endOfRun(s)
        val toShow = first is Step.Touch && tests.mustShow(s)
        enterStep(s, first, p.redo || toShow, id)
    }

    /** The tick comes before a step if the messages of [id] are not known. */
    private fun enterStep(s: SectionId, first: Step, fresh: Boolean, id: Int?) {
        step = null
        tests.leave()
        if (!RunStart.asksForRaw(id)) return goTo(s, first, fresh)
        place = Place.Raw(s, first, fresh)
        car.step(RAW, StepKind.START, RAW)
        car.step(RAW, StepKind.PROMPT, Words.RAW + " " + Words.RAW_TICK)
    }

    /** What the start screen says. */
    private fun startText(p: Place.Start, view: StartView, id: Int?): String =
        (listOf(Words.setting(id)) + startWords(p, view, id)).joinToString(" ")

    private fun logStart(s: SectionId, text: String) {
        prompted = null
        car.step(START, StepKind.START, title(s))
        car.step(START, StepKind.PROMPT, text)
    }

    /** While the start screen waits, once for each thing that it says. */
    private fun logPrompt(id: Int?) {
        val p = place as? Place.Start ?: return
        if (run == null || !recording) return
        val now = startView(p, id) to id
        if (now == prompted) return
        prompted = now
        car.step(START, StepKind.PROMPT, startText(p, now.first, id))
    }

    // ---- the tick ----

    /** A tap on the tick while [shownId] was on the screen. Whether it is on is only ever read from the state. */
    fun tickRaw(shownId: Int?) {
        val s = state ?: return
        if (s.fullRaw || tickedMs != null) {
            forgetTick()
            return car.fullRaw(false)
        }
        val r = run ?: return
        val id = s.takeIf { it.connected }?.id
        if (shownId == null || shownId != id || s.section != r.section || !RunStart.asksForRaw(id)) return
        tickedFor = id
        tickedMs = nowMs()
        car.fullRaw(true)
    }

    private fun forgetTick() {
        tickedMs = null
        rawLeaving = false
    }

    /** TAP TO TURN OFF. */
    fun turnOffRaw() {
        forgetTick()
        car.fullRaw(false)
    }

    /** CONTINUE. What is recorded is what is in force, so a tick that is not saved yet is waited for. */
    fun rawDone() {
        if (place !is Place.Raw || !recording || moved) return
        rawLeaving = true
        leaveRaw(state)
    }

    private fun leaveRaw(s: EngineState?) {
        val p = place as? Place.Raw ?: return
        val on = s?.fullRaw == true
        val since = tickedMs
        if (on) tickedMs = null
        if (!rawLeaving || moved || (!on && since != null && nowMs() - since < SAVED_MS)) return
        forgetTick()
        run?.raw = on
        car.step(RAW, StepKind.ANSWER, "full raw data=$on")
        car.step(RAW, StepKind.END, "done")
        goTo(p.section, p.step, p.redo)
    }

    /** Where it changes after that answer. */
    private fun logRaw(s: EngineState?) {
        val r = run ?: return
        if (place !is Place.AtStep || s == null || s.section != r.section || s.fullRaw == r.raw) return
        r.raw = s.fullRaw
        car.step(RAW, StepKind.SIGNAL, "full raw data=${s.fullRaw}")
    }

    // ---- the steps ----

    /** A step that is done in this round is only shown, unless it is to be done afresh. */
    private fun goTo(s: SectionId, next: Step, fresh: Boolean = false) {
        drafts.remove("step")
        audio.newPage()
        place = Place.AtStep(s, next)
        tests.leave()
        if (next is Step.Touch) {
            step = null
            return tests.enter(s, next, fresh, has(s, next.id) && saved(s, next.id)?.outcome == Outcome.DONE)
        }
        if (next is Step.Drive) {
            step = null
            return drive.enter()
        }
        if (!fresh && has(s, next.id) && saved(s, next.id)?.outcome == Outcome.DONE) {
            step = null
            car.step(next.id, StepKind.START, next.label)
            car.step(next.id, StepKind.PROMPT, "Done before")
            return
        }
        val isSet = next is Step.Sound && audio.set == next.balance
        step = StepRun(next, busyCodes(s), isSet) { kind, text -> if (recording && !moved) car.step(next.id, kind, text) }
            .also { it.begin(nowMs()) }
        if (step?.phase == StepRun.Phase.TELLING) audio.set = null // Whoever sees that page may change it, and leave without IT IS SET.
        keepStep(live) // What begins by itself begins now.
    }

    /** Those of this round's snapshot, and no others. */
    private fun busyCodes(s: SectionId): Set<Int> = run?.busy
        ?: saved(s, Step.Snapshot.id)?.takeIf { has(s, Step.Snapshot.id) }?.let { BusyCodes.parse(it.answers[StepRun.BUSY]) }.orEmpty()

    /** What a screen was drawn for. */
    data class Drawn(
        val place: Place, val step: StepRun?, val moved: Boolean, val test: TouchRun?, val page: TestPage?, val asksCycled: Boolean,
    )

    fun drawn() = Drawn(place, step, moved, tests.visit, tests.page, tests.asksCycled)

    /**
     * A tap on a screen that was drawn for [drawn], after all that was said before it. It counts only if that is
     * still shown, and what was tapped is the [same] as then.
     */
    fun tap(label: String, drawn: Drawn, same: Boolean, what: () -> Unit) {
        val counts = same && drawn == drawn()
        logTap(if (counts) label else "$label (dropped)", drawn)
        if (counts) what()
    }

    private fun logTap(text: String, drawn: Drawn) {
        if (!recording) return
        val id = when (val p = drawn.place) {
            is Place.AtStep -> if (drawn.moved) START else p.step.id
            is Place.Raw -> RAW
            is Place.Start, is Place.Begin, is Place.Sure, is Place.Again, is Place.NoId -> START
            else -> return
        }
        car.step(id, StepKind.TAP, text)
    }

    /** The screen was touched, anywhere. */
    fun touched() {
        if (onRunScreen) car.touched()
    }

    /**
     * A contact on the window. The first of each section that is recorded is written, in Android's numbers: what a
     * panel calls a finger can only be seen in the car. It decides nothing.
     */
    fun firstTouch(tool: Int, source: Int, flags: Int, pointers: Int) {
        val r = run ?: return
        if (r.touched || state?.section != r.section) return
        r.touched = true
        car.step("input", StepKind.SIGNAL, "tool=$tool source=$source flags=$flags pointers=$pointers")
    }

    /** Nobody who drives is asked anything. */
    val noticeButtons: Boolean get() = !drive.driving

    fun go() = act { s, id -> if (id != null && steady(id)) s.go(nowMs(), id) }
    fun done() = act { s, id -> s.done(nowMs(), steady(id)) }
    fun again() = act { s, _ -> s.again() }
    fun answer(value: String) = act { s, _ -> s.answer(value, drafts["step"].orEmpty()) }
    fun notSure() = act { s, _ -> s.notSure() }
    fun told() = act { s, _ ->
        val asked = s.phase == StepRun.Phase.TELLING
        s.told()
        (s.step as? Step.Sound)?.takeIf { asked }?.let { audio.set = it.balance }
    }
    fun pick(value: String) = act { s, _ -> s.pick(value) }

    /** Whether what is ticked may be said: something is, and what was to be listened to was played, or tried. */
    val mayChoose: Boolean get() = step?.run { picked.isNotEmpty() && (tone == null || audio.tried) } ?: false

    /** Whether what is typed may be said. Where there is NOT SURE, nothing is no answer. */
    val mayWrite: Boolean get() = (step?.stage as? Stage.Write)?.notSure != true || drafts["step"].orEmpty().isNotBlank()

    /** NEXT, below the ticks. */
    fun choose() = act { s, _ ->
        if (mayChoose) s.choose(drafts["step"].orEmpty(), if (s.tone != null) audio.answers() else emptyMap())
    }

    /** PLAY. Nothing else plays anything. */
    fun play() = act { s, _ ->
        val tone = s.tone
        if (tone != null && onScreen && !audio.playing) {
            audio.play(tone)
            car.step(s.step.id, StepKind.SIGNAL, "tone: level ${audio.gain}" + (audio.problem?.let { " ${it.name}" } ?: ""))
        }
    }

    fun louder() = act { s, _ -> if (s.tone != null) audio.louder() }
    fun quieter() = act { s, _ -> if (s.tone != null) audio.quieter() }
    fun nextPage() = act { s, _ -> s.next() }
    fun write() = act { s, _ -> if (mayWrite) s.write(drafts.remove("step").orEmpty()) }
    fun skip() = act { _, _ -> if (canSkip) finish(Outcome.SKIPPED) }
    fun notFitted() = act { _, _ -> if (canSkip) finish(Outcome.NOT_FITTED) }

    private inline fun act(what: (StepRun, Int?) -> Unit) {
        val s = step ?: return
        val id = live
        if (!mayAct(id)) return
        what(s, id)
        if (step === s && s.phase == StepRun.Phase.DONE) finish(Outcome.DONE)
    }

    /** Nothing is recorded into a step at another id, also if the screen did not show it yet. */
    fun mayAct(id: Int? = live): Boolean {
        noticeId(id)
        return recording && checkId(id)
    }

    /** NEXT, on what was answered before. It marks nothing. */
    fun next() {
        if (drive.driving) return
        when (val p = place) {
            is Place.Look -> look(p, 1)
            is Place.Drove -> place = Place.Finished(SectionId.DRIVE)
            is Place.AtStep -> if (p.step is Step.Touch) tests.next() else if (!canSkip && mayAct()) {
                car.step(p.step.id, StepKind.END, "kept")
                after(p)
            }
            else -> Unit
        }
    }

    /** DO IT AGAIN, on what was done before. The old answers stay until there are new ones. */
    fun redo() {
        if (drive.driving) return
        when (val p = place) {
            is Place.Look -> place = startOfSection(p.section, resume = p.step.id, redo = true)
            is Place.AtStep -> if (p.step is Step.Touch) tests.again() else if (step == null && mayAct()) goTo(p.section, p.step, fresh = true)
            else -> Unit
        }
    }

    private fun finish(outcome: Outcome) {
        val p = place as? Place.AtStep ?: return
        val s = step ?: return
        val answers = LinkedHashMap<String, String>()
        if (outcome == Outcome.DONE) answers.putAll(s.answers)
        if (outcome == Outcome.SKIPPED && s.takesNote) keptNote(p)?.let { answers[AnswerKeys.NOTE] = it }
        (s.id ?: run?.startId)?.let { answers[StartInfo.ID] = it.toString() }
        startOf(p.section).again.takeIf { it > 0 }?.let { answers[StartInfo.AGAIN] = it.toString() }
        mark(p.section, p.step.id, outcome, answers)
        car.step(p.step.id, StepKind.END, outcome.name)
        if (p.step == Step.Snapshot && outcome == Outcome.DONE) run?.busy = BusyCodes.parse(s.answers[StepRun.BUSY])
        after(p)
    }

    /** What is typed beside a question that is skipped. If nothing was touched, what was when it was skipped before in this round. */
    private fun keptNote(p: Place.AtStep): String? {
        val typed = drafts["step"]?.trim()
            ?: return saved(p.section, p.step.id)?.answers?.get(AnswerKeys.NOTE)?.takeIf { has(p.section, p.step.id) }
        if (typed.isEmpty()) return null
        car.step(p.step.id, StepKind.ANSWER, "${AnswerKeys.NOTE}=$typed")
        return typed
    }

    private fun after(p: Place.AtStep) {
        val steps = allOf(p.section)
        val next = steps.getOrNull(steps.indexOf(p.step) + 1)
        if (next != null) goTo(p.section, next) else endOfRun(p.section)
    }

    fun afterTest(v: TouchRun) = after(Place.AtStep(v.section, v.step))

    fun drove(seconds: Int) {
        endRun()
        place = Place.Drove(seconds)
    }

    fun endOfRun(s: SectionId) {
        endRun()
        place = if (s == SectionId.CURRENT || !s.isRun) Place.Finished(s) else Place.PutBack
    }

    // ---- leaving ----

    /** BACK, on the screen or the unit's own. False if the app is to be left. */
    fun back(): Boolean {
        if (drive.driving) return true
        if (starting != null) {
            cancelStart()
            return true
        }
        when (val p = place) {
            Place.Loading, Place.Unsupported, Place.Welcome, Place.Home -> return false
            Place.Notifications, Place.Location -> place = Place.Welcome
            Place.WhichCar -> place = if (editing) Place.More else Place.Welcome
            Place.Details -> place = if (editing) Place.More else Place.WhichCar
            Place.More -> {
                editing = false
                place = Place.Home
            }
            is Place.Begin -> home()
            is Place.Drove -> Unit
            Place.Apps, Place.Notes -> home()
            Place.AddRun, is Place.Finished, is Place.FinishedRun, is Place.Resume -> place = Place.Home
            is Place.Rename -> place = Place.Start(p.section)
            is Place.Sure -> place = p.start
            is Place.Look -> look(p, -1)
            Place.PutBack -> putBackLater()
            Place.Export -> export.leave()
            is Place.Start, is Place.Again, is Place.NoId, is Place.Raw -> home()
            is Place.AtStep -> if (!tests.back()) {
                val steps = allOf(p.section)
                val before = steps.getOrNull(steps.indexOf(p.step) - 1)
                if (before == null || !mayAct()) {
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
        notes.save()
        if (recording && !moved) (place as? Place.AtStep)?.let { car.step(it.step.id, StepKind.END, "left") }
        starting = null
        editing = false
        endRun()
        place = Place.Home
    }

    private fun endRun() {
        tests.end()
        audio.stop()
        drive.reset()
        car.end()
        run = null
        step = null
        prompted = null
        changedFrom = null
        waitsForId = false
        moved = false
        movedWaiting = false
        forgetTick()
    }

    // ---- putting it back ----

    /** Where the export comes next: without putting it back, or now that it is. */
    fun goOnWithout() {
        later = live
        leavePutBack(goOn = true)
    }

    fun saidSo() {
        val id = live
        if (!Restore.matches(original, id)) store.restored(Restored.SAID_SO)
        later = id
        leavePutBack(goOn = true)
    }

    fun putBackLater() {
        later = live
        leavePutBack(goOn = false)
    }

    private fun leavePutBack(goOn: Boolean) {
        val next = goOn && export.afterPutBack
        export.afterPutBack = false
        if (next && !refusesExport()) toExport() else place = Place.Home
    }

    companion object {
        /** The stores, of which a process has one, whose kills are settled. */
        private val SETTLED: MutableSet<ProgressStore> =
            Collections.synchronizedSet(Collections.newSetFromMap(WeakHashMap<ProgressStore, Boolean>()))

        const val OTHER_CAR = Profiles.OTHER
        const val START = "start"
        const val RAW = "raw"
        val DETAILS = listOf("car", "year", "trim", "unit")
        private const val DETAILS_STEP = "details"
        const val NAME_MAX = 60

        /** How long a section that was started may be missing in the state. */
        const val SHOW_MS = 3_000L
        const val PATIENCE_MS = 1_000L

        /** How long it must be connected, with the same id, before anything is watched. */
        const val STEADY_MS = 2_000L

        /** How long there may be no connection in a section before it is said. */
        const val NO_ANSWER_MS = 60_000L

        /** How long a tick may take to be saved. */
        const val SAVED_MS = 3_000L

        /** Where CARRY ON WITHOUT TESTS is offered. */
        private val WITHOUT = setOf(StartView.NO_ID, StartView.CHANGING, StartView.OTHER)
    }
}
