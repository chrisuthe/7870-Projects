package com.chrisuthe.carsurvey.flow

import com.chrisuthe.carsurvey.StartOutcome
import com.chrisuthe.carsurvey.core.Confirm
import com.chrisuthe.carsurvey.core.EngineState
import com.chrisuthe.carsurvey.core.Profiles
import com.chrisuthe.carsurvey.core.SectionId
import com.chrisuthe.carsurvey.core.StepKind
import com.chrisuthe.carsurvey.core.Tap
import com.chrisuthe.carsurvey.core.Tone
import com.chrisuthe.carsurvey.core.TouchTest
import com.chrisuthe.carsurvey.core.Trouble
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.rules.RuleChain
import org.junit.rules.TemporaryFolder
import org.junit.rules.Timeout
import java.util.concurrent.Executor

/** A flow with a car that does as it is told and a clock that only moves when told to. */
abstract class FlowRig {
    internal val tmp = TemporaryFolder()
    @get:Rule val rules: RuleChain = RuleChain.outerRule(tmp).around(Timeout.seconds(30))

    internal val l = 1507707
    internal val h = 1573243
    internal val strange = 2687350
    internal val cur = SectionId.CURRENT
    internal val xp = SectionId.run("xp")
    internal val ctsH = SectionId.run("cts_h")

    internal var now = 1_000_000L
    internal val said = ArrayList<String>()

    internal inner class FakeCar : Car {
        override var state: EngineState? = null
        override var trouble = emptySet<Trouble>()
        override var logProblems = emptyList<String>()
        var outcome: StartOutcome? = StartOutcome.STARTED
        var waiting: Pair<SectionId, (StartOutcome) -> Unit>? = null

        /** Whether a tick takes effect at once. */
        var saves = true
        val did = ArrayList<String>()

        fun set(id: Int? = state?.id, section: SectionId? = state?.section, raw: Boolean = state?.fullRaw ?: false,
                connected: Boolean = true, open: Boolean = false, lockedOut: Boolean = false) {
            state = EngineState(connected, id, null, id?.let(Profiles::forId), section, open, lockedOut, false, null, false, emptyMap(), raw)
        }

        override fun start(section: SectionId, onOutcome: (StartOutcome) -> Unit) {
            did += "start ${section.value}"
            waiting = section to onOutcome
            outcome?.let { answer(it) }
        }

        fun answer(o: StartOutcome) {
            val (s, tell) = waiting!!
            waiting = null
            if (o != StartOutcome.CANCELLED && o != StartOutcome.NO_ENGINE) set(section = s, raw = false)
            tell(o)
        }

        override fun cancelStart() { did += "cancel"; if (waiting != null) answer(StartOutcome.CANCELLED) }
        override fun end() { did += "end"; if (state != null) set(section = null, raw = false) }
        override fun step(stepId: String, kind: StepKind, text: String) { if (state?.section != null) said += "$stepId $kind $text" }
        override fun fullRaw(on: Boolean) { did += "raw $on"; if (saves || !on) set(raw = on) }
        override fun touched() { did += "touched" }
        override fun powerCycled() { did += "cycled" }

        /** What was asked for with a finger. */
        val sent = ArrayList<Pair<String, Tap>>()
        val confirmed = ArrayList<Pair<Set<Confirm>, Tap>>()
        val kept = ArrayList<SectionId>()

        val speeds = ArrayList<Pair<Float, Float?>>()

        override fun speed(mps: Float, accuracyM: Float?) { speeds += mps to accuracyM }
        override fun confirm(items: Set<Confirm>, tap: Tap) { confirmed += items to tap }
        override fun sendPress(test: TouchTest, tap: Tap) { sent += "press ${test.key}" to tap }
        override fun sendUndo(test: TouchTest, tap: Tap) { sent += "undo ${test.key}" to tap }
        override fun keepStopped(section: SectionId) {
            kept += section
            state = state?.run { copy(stopped = stopped || this.section == section) }
        }
    }

    /** A GPS that is not there until it is [ready]. */
    internal class FakeGps : SpeedSource {
        var fails = false
        var asked = 0
        var out: ((Float, Float?) -> Unit)? = null
        var on = false
        val did = ArrayList<String>()
        override var allowed = true
        override var ready = false
            get() { asked++; return field }

        override fun start(onSpeed: (Float, Float?) -> Unit): Boolean {
            did += "start"
            if (fails) return false
            out = onSpeed
            on = true
            return true
        }

        override fun stop() { did += "stop"; on = false }
    }

    /** Plays nothing, and ends when it is told to. */
    internal class FakeSpeaker : Speaker {
        var answer: NoSound? = null
        var end: ((NoSound?) -> Unit)? = null
        val did = ArrayList<String>()

        /** What is heard now. */
        var sounds: Tone? = null

        override fun play(tone: Tone, gain: Float, onEnd: (NoSound?) -> Unit): NoSound? {
            check(sounds == null) { "two at once" }
            did += "play ${tone.key} $gain"
            answer?.let { return it }
            sounds = tone
            end = { sounds = null; onEnd(it) }
            return null
        }

        override fun stop() { did += "stop"; sounds = null }
    }

    /** Reads nothing, and is done when it is told to be. */
    internal class FakeUsage : Usage {
        override var allowed = false
        val reads = ArrayList<String>()
        var done: ((UsageResult) -> Unit)? = null
        var cleaned = 0

        override fun clean() { cleaned++ }

        override fun read(events: Boolean, showAll: Boolean, onDone: (UsageResult) -> Unit) {
            reads += if (events) "read all names: $showAll" else "own only"
            done = onDone
        }
    }

    /** Saves nothing, and is done when it is told to be. */
    internal class FakeExports : Exports {
        override var lastMs: Long? = null
        override var folder: String? = null
        var lists = 0
        var asked = 0
        val saves = ArrayList<Set<String>>()
        val pages = ArrayList<Contents>()
        val vendors = ArrayList<Pair<SavedFile, Set<String>>>()
        val copies = ArrayList<Pair<SavedFile, String>>()
        val discarded = ArrayList<String>()
        var work: Work? = null
        var listed: ((Contents?) -> Unit)? = null
        var saved: ((SaveResult) -> Unit)? = null
        var vendorSaved: ((VendorResult) -> Unit)? = null
        var copied: ((CopyResult) -> Unit)? = null
        var there: ((Boolean) -> Unit)? = null

        override fun list(work: Work, onDone: (Contents?) -> Unit) { lists++; this.work = work; listed = onDone }

        override fun save(page: Contents, vendor: Set<String>, work: Work, onDone: (SaveResult) -> Unit) {
            saves += vendor
            pages += page
            this.work = work
            saved = onDone
        }

        override fun saveVendor(device: DeviceReading, main: SavedFile, names: Set<String>, work: Work, onDone: (VendorResult) -> Unit) {
            vendors += main to names
            this.work = work
            vendorSaved = onDone
        }

        override fun copy(file: SavedFile, to: String, work: Work, onDone: (CopyResult) -> Unit) {
            copies += file to to
            this.work = work
            copied = onDone
        }

        override fun isThere(file: SavedFile, onDone: (Boolean) -> Unit) { asked++; there = onDone }
        override fun discard(uri: String) { discarded += uri }
    }

    internal val exports = FakeExports()
    internal val usage = FakeUsage()
    internal val gps = FakeGps()
    internal val speaker = FakeSpeaker()
    internal val device by lazy { Device(gps, speaker, usage, exports) }
    internal val car = FakeCar()
    internal var missing = emptySet<String>()
    internal val permissions = object : Permissions {
        override val notifications get() = "n" in missing
        override val location get() = "l" in missing
    }

    /** What the store has not done yet, while [slow]. */
    internal val queue = ArrayDeque<Runnable>()
    internal var slow = false
    internal val store by lazy { ProgressStore(tmp.root, Executor { if (slow) queue.add(it) else it.run() }) }
    internal val progress get() = store.await()
    internal val flow by lazy { Flow(car, store, permissions, device) { now } }

    internal fun later(ms: Long) { now += ms; flow.update() }

    /** It is connected for long enough now. */
    internal fun settle() = later(Flow.STEADY_MS)

    internal fun id(id: Int?, connected: Boolean = true) { car.set(id = id, connected = connected); flow.update() }

    /** Another setting is chosen while at Home, and the tester does not put it back now. */
    internal fun chosen(id: Int) {
        id(id)
        if (flow.place == Place.PutBack) flow.putBackLater()
        settle()
    }

    /** The app is open on a head unit, and the car question is answered. */
    internal fun atHome(id: Int? = l, profile: String = "cts-bnr") {
        store.load()
        if (id != null) progress.originalId = id
        store.setProfile(profile)
        car.set(id = id, section = null)
        flow.isHeadUnit = true
        flow.shown(true)
        flow.update()
        settle()
        assertEquals(Place.Home, flow.place)
    }

    internal fun onStep(id: String): Place.AtStep {
        val p = flow.place as? Place.AtStep ?: throw AssertionError("not on a step: ${flow.place}")
        assertEquals(id, p.step.id)
        return p
    }

    internal fun start() = flow.place as? Place.Start ?: throw AssertionError("not at a start: ${flow.place}")
    internal fun view() = flow.startView(start(), flow.live)

    /** In the current setting's run, at its first step. */
    internal fun inCurrent() {
        atHome()
        flow.open(cur)
        flow.proceed()
        onStep("snapshot")
    }

    internal fun carryOn() { flow.carryOn(); flow.sure() }
    internal fun value(code: Int, before: Int?, after: Int) = flow.update(listOf(News.Value(code, before, after, now)))
    internal fun answers(step: String, s: SectionId = cur) = progress.answers(s, step)

    /** The button step that is shown, done and answered. */
    internal fun button(answer: String = "YES", code: Int? = null) {
        flow.go()
        code?.let { value(it, 0, 1) }
        later(5_000)
        flow.answer(answer)
    }

    /** SKIP until the run is over. */
    internal fun skipAll() {
        var n = 0
        while (flow.place is Place.AtStep) {
            check(n++ < 100)
            if (flow.tests.visit == null) flow.skip() else flow.tests.skipAll()
        }
    }
}
