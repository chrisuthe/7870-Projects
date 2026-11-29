package com.chrisuthe.carsurvey.flow

import com.chrisuthe.carsurvey.StartOutcome
import com.chrisuthe.carsurvey.core.AnswerKeys
import com.chrisuthe.carsurvey.core.EngineState
import com.chrisuthe.carsurvey.core.Outcome
import com.chrisuthe.carsurvey.core.Profiles
import com.chrisuthe.carsurvey.core.Restored
import com.chrisuthe.carsurvey.core.SectionId
import com.chrisuthe.carsurvey.core.Step
import com.chrisuthe.carsurvey.core.StepKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.rules.TemporaryFolder
import org.junit.rules.Timeout
import java.util.concurrent.Executor

class FlowTest {
    private val tmp = TemporaryFolder()
    @get:Rule val rules: RuleChain = RuleChain.outerRule(tmp).around(Timeout.seconds(30))

    private val l = 1507707
    private val h = 1573243
    private val strange = 2687350
    private val xp = SectionId.run("xp")
    private val ctsH = SectionId.run("cts_h")

    private var now = 1_000_000L
    private val said = ArrayList<String>()

    private inner class FakeCar : Car {
        override var state: EngineState? = null
        var outcome: StartOutcome? = StartOutcome.STARTED
        var waiting: Pair<SectionId, (StartOutcome) -> Unit>? = null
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
        override fun fullRaw(on: Boolean) { did += "raw $on"; set(raw = on) }
        override fun touched() { did += "touched" }
        override fun powerCycled() { did += "cycled" }
    }

    private val car = FakeCar()
    private var missing = emptySet<String>()
    private val permissions = object : Permissions {
        override val notifications get() = "n" in missing
        override val location get() = "l" in missing
    }
    private val store by lazy { ProgressStore(tmp.root, Executor { it.run() }) }
    private val progress get() = store.await()
    private val flow by lazy { Flow(car, store, permissions) { now } }

    private fun later(ms: Long) { now += ms; flow.update() }

    /** The app is open on a head unit, and the car question is answered. */
    private fun atHome(id: Int? = l, profile: String = "cts-bnr") {
        store.load()
        if (id != null) progress.originalId = id
        store.setProfile(profile)
        car.set(id = id, section = null)
        flow.isHeadUnit = true
        flow.update()
        assertEquals(Place.Home, flow.place)
    }

    private fun onStep(id: String): Place.AtStep {
        val p = flow.place as Place.AtStep
        assertEquals(id, p.step.id)
        return p
    }

    /** In the current setting's run, at its first step. */
    private fun inCurrent() {
        atHome()
        flow.open(SectionId.CURRENT)
        flow.proceed()
        onStep("snapshot")
    }

    private fun value(code: Int, before: Int?, after: Int) = flow.update(listOf(News.Value(code, before, after, now)))

    // The first time

    @Test fun `nothing is shown before it is known whether this is a head unit and what is saved`() {
        flow.update()
        assertEquals(Place.Loading, flow.place)
        flow.isHeadUnit = true
        flow.update()
        assertEquals(Place.Loading, flow.place)
        store.load()
        flow.update()
        assertEquals(Place.Welcome, flow.place)
    }

    @Test fun `no head unit, no survey`() {
        flow.isHeadUnit = false
        flow.update()
        assertEquals(Place.Unsupported, flow.place)
        assertFalse(flow.back())
    }

    @Test fun `from the welcome through the permissions that are missing to the car and home`() {
        store.load()
        flow.isHeadUnit = true
        missing = setOf("n", "l")
        flow.update()
        flow.welcomed()
        assertEquals(Place.Notifications, flow.place)
        flow.permissionAnswered()
        assertEquals(Place.Location, flow.place)
        flow.permissionAnswered()
        assertEquals(Place.WhichCar, flow.place)
        flow.chooseCar("cts-bnr")
        assertEquals(Place.Details, flow.place)
        flow.drafts["details.car"] = " Some car "
        flow.drafts["details.unit"] = "Unit"
        flow.drafts["details.trim"] = "  "
        flow.saveDetails()
        assertEquals(Place.Home, flow.place)
        assertEquals("cts-bnr", progress.profileKey)
        assertEquals(mapOf("car" to "Some car", "unit" to "Unit"), progress.answers(SectionId.NOTES, "details"))
    }

    @Test fun `permissions that are there are not asked for`() {
        store.load()
        flow.isHeadUnit = true
        flow.update()
        flow.welcomed()
        assertEquals(Place.WhichCar, flow.place)
        assertTrue(flow.back())
        missing = setOf("l")
        flow.welcomed()
        assertEquals(Place.Location, flow.place)
        missing = setOf("n")
        flow.back()
        flow.welcomed()
        flow.permissionAnswered()
        assertEquals(Place.WhichCar, flow.place)
    }

    @Test fun `details left out save nothing`() {
        atHome()
        flow.chooseCar(Flow.OTHER_CAR)
        flow.saveDetails()
        assertNull(progress.outcome(SectionId.NOTES, "details"))
        flow.chooseCar(Flow.OTHER_CAR)
        flow.drafts["details.car"] = "x"
        flow.skipDetails()
        assertNull(progress.outcome(SectionId.NOTES, "details"))
        assertEquals("other", progress.profileKey)
    }

    // The start of a run

    @Test fun `the current setting is started by CONTINUE, not before`() {
        atHome()
        flow.open(SectionId.CURRENT)
        flow.update()
        assertEquals(emptyList<String>(), car.did)
        assertEquals(StartView.READY, flow.startView(flow.place as Place.Start))
        flow.proceed()
        assertEquals(listOf("start run:current"), car.did)
        onStep("snapshot")
        assertEquals(mapOf("id" to "$l", "withoutTests" to "false"), progress.answers(SectionId.CURRENT, "start"))
        assertEquals(SectionId.CURRENT, store.snapshot.last)
        assertEquals("start START Current setting", said.first())
        assertTrue(said[1].startsWith("start PROMPT Now: CAN setting $l"))
        assertTrue("start END done" in said)
    }

    @Test fun `another run starts when they say that they are changing it, and goes on when it has come`() {
        atHome()
        flow.open(ctsH)
        assertEquals(StartView.INTRO, flow.startView(flow.place as Place.Start))
        flow.proceed()
        flow.carryOn()
        assertEquals("only I'M CHANGING IT NOW does anything", emptyList<String>(), car.did)
        flow.changing()
        assertEquals(listOf("start run:cts_h"), car.did)
        assertEquals(StartView.OTHER, flow.startView(flow.place as Place.Start))
        car.set(id = null); flow.update()
        assertEquals(StartView.CHANGING, flow.startView(flow.place as Place.Start))
        car.set(id = h); flow.update()
        assertEquals(StartView.MATCH, flow.startView(flow.place as Place.Start))
        flow.carryOn()
        assertTrue("a late tap on a button that is gone", flow.place is Place.Start)
        flow.proceed()
        onStep("snapshot")
        assertEquals(mapOf("id" to "$h", "withoutTests" to "false"), progress.answers(ctsH, "start"))
        assertTrue(said.any { it.startsWith("start PROMPT Now: CAN setting $h") })
    }

    @Test fun `if it is chosen already, CONTINUE starts it`() {
        atHome(h)
        flow.open(ctsH)
        assertEquals(StartView.READY, flow.startView(flow.place as Place.Start))
        assertEquals(emptyList<String>(), car.did)
        flow.proceed()
        onStep("snapshot")
    }

    @Test fun `one that never comes is carried on without tests, whatever comes later`() {
        atHome()
        flow.open(xp)
        flow.changing()
        flow.carryOn()
        onStep("snapshot")
        assertTrue(flow.run!!.withoutTests)
        assertEquals(mapOf("id" to "$l", "withoutTests" to "true"), progress.answers(xp, "start"))
        car.set(id = 25); later(100)
        assertTrue(flow.run!!.withoutTests)
        // Also after a resume, straight to the step or through the start of the run.
        car.set(section = null); later(Flow.SHOW_MS)
        flow.resumeHere()
        onStep("snapshot")
        assertTrue(flow.run!!.withoutTests)
        car.set(id = h, section = null); later(Flow.SHOW_MS)
        flow.resumeHere()
        val p = flow.place as Place.Start
        assertTrue(p.stayWithoutTests)
        assertEquals("snapshot", p.resume)
        assertEquals(StartView.INTRO, flow.startView(p))
        flow.changing()
        car.set(id = 25); flow.update()
        flow.proceed()
        assertTrue(flow.run!!.withoutTests)
        assertEquals("true", progress.answers(xp, "start")["withoutTests"])
    }

    @Test fun `without an id the current setting can be carried on with, without tests`() {
        atHome(null)
        car.set(id = null, connected = false)
        flow.open(SectionId.CURRENT)
        assertEquals(StartView.NO_ID, flow.startView(flow.place as Place.Start))
        flow.carryOn()
        onStep("snapshot")
        assertTrue(flow.run!!.withoutTests)
        assertEquals(mapOf("withoutTests" to "true"), progress.answers(SectionId.CURRENT, "start"))
    }

    @Test fun `leaving while it is being changed ends the section`() {
        atHome()
        flow.open(ctsH)
        flow.changing()
        flow.back()
        assertEquals("end", car.did.last())
        assertNull(flow.run)
        assertEquals(Place.Home, flow.place)
    }

    @Test fun `done again, a run forgets that it was put back, and the current one does not`() {
        atHome()
        progress.setRestored(ctsH, Restored.VERIFIED); progress.setRestored(SectionId.CURRENT, Restored.VERIFIED)
        store.refresh()
        flow.open(ctsH)
        flow.changing()
        assertNull(progress.restored(ctsH))
        flow.home()
        flow.open(SectionId.CURRENT)
        flow.proceed()
        assertEquals(Restored.VERIFIED, progress.restored(SectionId.CURRENT))
    }

    // What becomes of a start

    @Test fun `without a service they are told`() {
        atHome()
        car.outcome = StartOutcome.STARTED_WITHOUT_SERVICE
        flow.open(SectionId.CURRENT)
        flow.proceed()
        onStep("snapshot")
        assertTrue(flow.run!!.noService)
    }

    @Test fun `without an engine it is said at home`() {
        atHome()
        car.outcome = StartOutcome.NO_ENGINE
        flow.open(SectionId.CURRENT)
        flow.proceed()
        assertEquals(Place.Home, flow.place)
        assertEquals(Words.NO_ENGINE, flow.message)
        assertNull(flow.run)
        assertNull(progress.outcome(SectionId.CURRENT, "start"))
    }

    @Test fun `a start that takes long is told after a second, and can be cancelled`() {
        atHome()
        car.outcome = null
        flow.open(SectionId.CURRENT)
        flow.proceed()
        flow.proceed()
        assertEquals(listOf("start run:current"), car.did)
        assertFalse(flow.startingLong)
        later(1_000)
        assertTrue(flow.startingLong)
        flow.cancelStart()
        assertNull(flow.starting)
        assertTrue(flow.place is Place.Start)
        assertNull(flow.run)
    }

    @Test fun `what begins after they left is ended`() {
        atHome()
        car.outcome = null
        flow.open(SectionId.CURRENT)
        flow.proceed()
        flow.home()
        car.did.clear()
        car.answer(StartOutcome.STARTED)
        assertEquals(listOf("end"), car.did)
        assertNull(flow.run)
        assertEquals(Place.Home, flow.place)
    }

    @Test fun `if it took so long that something else is chosen by then, nothing goes on by itself`() {
        atHome(h)
        car.outcome = null
        flow.open(ctsH)
        flow.proceed()
        car.set(id = l)
        car.answer(StartOutcome.STARTED)
        assertTrue(flow.place is Place.Start)
        assertEquals(StartView.OTHER, flow.startView(flow.place as Place.Start))
    }

    // The tick

    private fun atRaw() {
        atHome(strange, Flow.OTHER_CAR)
        flow.open(SectionId.CURRENT)
        flow.proceed()
        assertTrue(flow.place is Place.Raw)
    }

    @Test fun `the tick is asked for only where the messages are not known, and off at first`() {
        atRaw()
        assertFalse(car.state!!.fullRaw)
        assertFalse(car.did.any { it.startsWith("raw") })
        flow.rawDone()
        onStep("snapshot")
        assertTrue("raw ANSWER full raw data=false" in said)
    }

    @Test fun `a tap on the tick goes to the engine, and back`() {
        atRaw()
        flow.tickRaw(strange)
        assertTrue(car.state!!.fullRaw)
        flow.update()
        assertTrue("it stays on", car.state!!.fullRaw)
        flow.tickRaw(strange)
        assertEquals(listOf("raw true", "raw false"), car.did.takeLast(2))
    }

    @Test fun `a tick for another id than the one on the screen is not given`() {
        atRaw()
        car.set(id = 99_999)
        flow.tickRaw(strange)
        flow.tickRaw(null)
        assertFalse(car.did.any { it.startsWith("raw") })
    }

    @Test fun `a tick that fell on another id is taken back`() {
        atRaw()
        flow.tickRaw(strange)
        car.set(id = 99_999, raw = true) // the id came between the tap and the engine
        flow.update()
        assertEquals("raw false", car.did.last())
    }

    @Test fun `a tick stays over a reconnect on the same id`() {
        atRaw()
        flow.tickRaw(strange)
        car.set(id = null, raw = true, connected = false); flow.update()
        car.set(id = strange, raw = true); flow.update()
        assertFalse("raw false" in car.did)
    }

    @Test fun `it is never given without a section, nor for an id whose messages are known`() {
        atHome(strange)
        flow.tickRaw(strange)
        assertEquals(emptyList<String>(), car.did)
        car.set(id = l)
        flow.open(SectionId.CURRENT)
        flow.proceed()
        flow.tickRaw(l)
        assertFalse(car.did.any { it.startsWith("raw") })
    }

    @Test fun `after a resume the tick is asked for again`() {
        atRaw()
        flow.rawDone()
        car.set(section = null); later(Flow.SHOW_MS)
        flow.resumeHere()
        assertEquals(Place.Raw(SectionId.CURRENT, Step.Snapshot), flow.place)
        assertFalse(car.state!!.fullRaw)
    }

    // The steps

    @Test fun `the snapshot ends by itself, and its busy codes are left out of what follows`() {
        inCurrent()
        repeat(20) { value(1032, 700, 710); later(1_000) }
        onStep("button:ac")
        assertEquals(Outcome.DONE, progress.outcome(SectionId.CURRENT, "snapshot"))
        assertEquals("1032", progress.answers(SectionId.CURRENT, "snapshot")["busy"])
        flow.go()
        value(1032, 700, 710)
        value(11, 1, 0)
        later(5_000)
        assertEquals(listOf("Signal 11: 1 -> 0"), flow.step!!.seen!!.shown())
        flow.answer("YES")
        val a = progress.answers(SectionId.CURRENT, "button:ac")
        assertEquals("11:1>0", a[AnswerKeys.CHANGED])
        assertEquals("1032:700>710", a["busy"])
        assertEquals("YES", a[AnswerKeys.FOLLOWED])
        onStep("button:recirc")
    }

    @Test fun `the busy codes of a saved snapshot count after a kill`() {
        atHome()
        store.mark(SectionId.CURRENT, "start", Outcome.DONE, mapOf("id" to "$l", "withoutTests" to "false"))
        store.mark(SectionId.CURRENT, "snapshot", Outcome.DONE, mapOf("busy" to "1032"))
        store.setLast(SectionId.CURRENT)
        flow.resume(SectionId.CURRENT)
        onStep("button:ac")
        flow.go()
        value(1032, 1, 2)
        later(5_000)
        assertEquals(emptyList<String>(), flow.step!!.seen!!.shown())
    }

    @Test fun `everything a step does is recorded in order`() {
        inCurrent()
        flow.skip()
        said.clear()
        flow.notFitted()
        flow.tapped("SKIP"); flow.skip()
        assertEquals("button:ac END NOT_FITTED", said[0])
        assertEquals("button:recirc START Recirculation button", said[1])
        assertTrue(said[2].startsWith("button:recirc PROMPT Press Recirculation button once"))
        assertEquals("button:recirc TAP SKIP", said[3])
        assertEquals("button:recirc END SKIPPED", said[4])
        assertEquals(Outcome.SKIPPED, progress.outcome(SectionId.CURRENT, "snapshot"))
        assertEquals(Outcome.NOT_FITTED, progress.outcome(SectionId.CURRENT, "button:ac"))
        assertEquals(emptyMap<String, String>(), progress.answers(SectionId.CURRENT, "button:recirc"))
    }

    @Test fun `BACK goes to the step before, and from the first one home`() {
        inCurrent()
        flow.skip()
        flow.skip()
        assertTrue(flow.back())
        onStep("button:ac")
        flow.back()
        onStep("snapshot")
        flow.back()
        assertEquals(Place.Home, flow.place)
        assertEquals("end", car.did.last())
        assertTrue("snapshot END left" in said)
    }

    @Test fun `HOME ends the section, and RESUME goes to the first step without an outcome`() {
        inCurrent()
        flow.skip()
        flow.home()
        assertEquals("end", car.did.last())
        assertEquals(SectionId.CURRENT, flow.resumable())
        flow.resume(SectionId.CURRENT)
        onStep("button:ac")
        assertTrue("start PROMPT Resumed" in said)
    }

    @Test fun `when the recording has stopped nothing goes on until it is resumed, on the same step`() {
        inCurrent()
        flow.skip()
        flow.go()
        car.set(section = null)
        later(Flow.SHOW_MS)
        assertFalse(flow.recording)
        val n = said.size
        flow.answer("YES"); flow.skip(); flow.notFitted(); flow.tapped("SKIP"); later(60_000)
        assertEquals(n, said.size)
        onStep("button:ac")
        assertNull(progress.outcome(SectionId.CURRENT, "button:ac"))
        flow.resumeHere()
        onStep("button:ac")
        assertTrue(flow.recording)
        assertEquals(StepRun.Phase.READY, flow.step!!.phase)
    }

    @Test fun `a resume on a step goes through the start if something else is chosen by now`() {
        inCurrent()
        flow.skip()
        car.set(id = h, section = null); later(Flow.SHOW_MS)
        flow.resumeHere()
        assertEquals(Place.Start(SectionId.CURRENT, "button:ac", stayWithoutTests = false), flow.place)
        flow.proceed()
        onStep("button:ac")
    }

    @Test fun `a resume from Home goes through the start if something else is chosen by now`() {
        atHome()
        flow.open(ctsH)
        flow.changing()
        car.set(id = h); flow.update()
        flow.proceed()
        flow.skip()
        flow.home()
        car.set(id = l)
        flow.resume(ctsH)
        assertEquals(Place.Start(ctsH, "button:ac", stayWithoutTests = false), flow.place)
        assertEquals(StartView.INTRO, flow.startView(flow.place as Place.Start))
        assertNull(flow.run)
    }

    @Test fun `a resume that took so long that something else is chosen goes through the start`() {
        inCurrent()
        flow.skip()
        flow.home()
        car.outcome = null
        flow.resume(SectionId.CURRENT)
        car.set(id = h)
        car.answer(StartOutcome.STARTED)
        assertEquals(Place.Start(SectionId.CURRENT, "button:ac", stayWithoutTests = false), flow.place)
    }

    @Test fun `an interrupted watch saves nothing and is done again`() {
        inCurrent()
        flow.skip()
        flow.go()
        value(11, 1, 0)
        flow.update(listOf(News.Break(now)))
        later(60_000)
        assertEquals(StepRun.Phase.INTERRUPTED, flow.step!!.phase)
        assertNull(progress.outcome(SectionId.CURRENT, "button:ac"))
        flow.again()
        flow.go()
        later(5_000)
        flow.answer("NO")
        assertEquals("none", progress.answers(SectionId.CURRENT, "button:ac")[AnswerKeys.CHANGED])
    }

    /** SKIP until the run is over. */
    private fun skipAll() {
        var n = 0
        while (flow.place is Place.AtStep) { check(n++ < 100); flow.skip() }
    }

    @Test fun `the current run ends with the finished screen, its section ended`() {
        inCurrent()
        skipAll()
        assertEquals(Place.Finished(SectionId.CURRENT), flow.place)
        assertEquals("end", car.did.last())
        assertNull(flow.resumable())
        assertEquals(flow.stepsOf(SectionId.CURRENT).size, flow.done(SectionId.CURRENT))
        assertFalse("no touch tests here", flow.stepsOf(SectionId.CURRENT).any { it is Step.Touch })
        flow.back()
        assertEquals(Place.Home, flow.place)
        flow.open(SectionId.CURRENT); flow.proceed()
        onStep("snapshot")
    }

    // Putting it back

    private fun doneCtsH() {
        atHome()
        flow.open(ctsH)
        flow.changing()
        car.set(id = h); flow.update()
        flow.proceed()
        skipAll()
        assertEquals(Place.PutBack, flow.place)
        assertEquals("end", car.did.last())
    }

    @Test fun `after another run it is to be put back, and is verified by itself`() {
        doneCtsH()
        flow.update()
        assertNull(progress.restored(ctsH))
        car.set(id = l); flow.update()
        assertEquals(Restored.VERIFIED, progress.restored(ctsH))
        assertNull(progress.restored(SectionId.CURRENT))
        assertEquals(Place.PutBack, flow.place)
    }

    @Test fun `what the tester says is kept as that, and weakens no check`() {
        doneCtsH()
        flow.saidSo()
        assertEquals(Restored.SAID_SO, progress.restored(ctsH))
        assertEquals(Place.Home, flow.place)
        flow.update()
        assertEquals("not asked again", Place.Home, flow.place)
        assertTrue(Restore.needed(flow.original, flow.live, false))
        car.set(id = l); flow.update()
        assertEquals(Restored.VERIFIED, progress.restored(ctsH))
        store.restored(Restored.SAID_SO)
        assertEquals(Restored.VERIFIED, progress.restored(ctsH))
    }

    @Test fun `LATER records nothing, and is asked again for another id or the next time`() {
        doneCtsH()
        flow.putBackLater()
        flow.update()
        assertEquals(Place.Home, flow.place)
        assertNull(progress.restored(ctsH))
        car.set(id = 25); flow.update()
        assertEquals(Place.PutBack, flow.place)
        flow.putBackLater()
        car.set(id = l); flow.update()
        car.set(id = h); flow.update()
        assertEquals(Place.PutBack, flow.place)
    }

    @Test fun `Home asks for it when another id is seen, but not while something is recorded`() {
        atHome()
        car.set(id = h, section = SectionId.CURRENT); flow.update()
        assertEquals(Place.Home, flow.place)
        car.set(id = h, section = null, connected = false); flow.update()
        assertEquals(Place.Home, flow.place)
        car.set(id = h, section = null); flow.update()
        assertEquals(Place.PutBack, flow.place)
    }

    // The rest

    @Test fun `sections of later versions, and runs that are added`() {
        atHome()
        flow.open(SectionId.AUDIO)
        assertEquals(Place.NotYet("Audio"), flow.place)
        flow.back()
        flow.addRun()
        flow.drafts["run"] = "  "
        flow.saveRun()
        assertEquals(Place.AddRun, flow.place)
        flow.drafts["run"] = " My car "
        flow.saveRun()
        assertEquals(Place.Home, flow.place)
        assertEquals("My car", flow.title(SectionId.added(1)))
        flow.open(SectionId.added(1))
        assertEquals(StartView.INTRO_OR_READY, flow.startView(flow.place as Place.Start))
        flow.changing()
        assertEquals(StartView.MATCH, flow.startView(flow.place as Place.Start))
    }

    @Test fun `a press that is not let go is told, except while it is watched`() {
        atHome()
        assertFalse(flow.held)
        car.set(open = true); assertTrue(flow.held)
        car.set(lockedOut = true); assertTrue(flow.held)
        car.state = car.state!!.copy(touching = true); assertFalse(flow.held)
        car.set(); assertFalse(flow.held)
        flow.powerCycled()
        assertEquals("cycled", car.did.last())
    }

    @Test fun `touches count on a run's screens only`() {
        atHome()
        flow.touched()
        assertEquals(emptyList<String>(), car.did)
        flow.open(SectionId.CURRENT)
        flow.touched()
        assertEquals(listOf("touched"), car.did)
    }

    @Test fun `BACK during a start cancels it, and at Home leaves the app`() {
        atHome()
        car.outcome = null
        flow.open(SectionId.CURRENT)
        flow.proceed()
        assertTrue(flow.back())
        assertTrue(flow.place is Place.Start)
        assertEquals("cancel", car.did.last())
        assertTrue(flow.back())
        assertFalse(flow.back())
    }

    @Test fun `reopened after a kill it is Home, with RESUME for the section last worked on`() {
        atHome()
        flow.open(SectionId.CURRENT); flow.proceed(); flow.skip()
        flow.home()
        flow.open(ctsH); flow.changing(); car.set(id = h); flow.proceed(); flow.skip()
        val store2 = ProgressStore(tmp.root, Executor { it.run() }).also { it.load() }
        val car2 = FakeCar().also { it.set(id = h, section = null) }
        val again = Flow(car2, store2, permissions) { now }
        again.isHeadUnit = true
        again.update()
        assertEquals("Home, which asks for the setting first", Place.PutBack, again.place)
        again.putBackLater()
        assertEquals(ctsH, again.resumable())
        again.resume(ctsH)
        assertEquals("button:ac", (again.place as Place.AtStep).step.id)
    }
}
