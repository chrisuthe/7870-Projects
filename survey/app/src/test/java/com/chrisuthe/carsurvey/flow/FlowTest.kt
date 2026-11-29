package com.chrisuthe.carsurvey.flow

import com.chrisuthe.carsurvey.StartOutcome
import com.chrisuthe.carsurvey.core.AnswerKeys
import com.chrisuthe.carsurvey.core.Outcome
import com.chrisuthe.carsurvey.core.Restored
import com.chrisuthe.carsurvey.core.SectionId
import com.chrisuthe.carsurvey.core.Step
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.Executor

class FlowTest : FlowRig() {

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
        store.load()
        flow.isHeadUnit = true
        flow.update()
        flow.welcomed()
        flow.chooseCar(Flow.OTHER_CAR)
        for (k in Flow.DETAILS) flow.drafts["details.$k"] = "  "
        flow.saveDetails()
        assertEquals(Place.Home, flow.place)
        assertNull(progress.outcome(SectionId.NOTES, "details"))
        flow.chooseCar(Flow.OTHER_CAR)
        flow.drafts["details.car"] = "x"
        flow.skipDetails()
        assertEquals(Place.Home, flow.place)
        assertNull(progress.outcome(SectionId.NOTES, "details"))
        assertEquals("other", progress.profileKey)
    }

    // The start of a run

    @Test fun `the current setting is started by CONTINUE, not before`() {
        atHome()
        flow.open(cur)
        flow.update()
        assertEquals(emptyList<String>(), car.did)
        assertEquals(StartView.READY, view())
        flow.proceed()
        assertEquals(listOf("start run:current"), car.did)
        onStep("snapshot")
        assertEquals(mapOf("id" to "$l", "withoutTests" to "false", "starts" to "$l:false"), answers("start"))
        assertEquals(cur, store.snapshot.last)
        assertEquals("start START Current setting", said.first())
        assertTrue(said[1].startsWith("start PROMPT Now: CAN setting $l (379 / 23)"))
        assertTrue("start END done" in said)
    }

    @Test fun `another run starts when they say that they are changing it, and goes on when it has come`() {
        atHome()
        flow.open(ctsH)
        assertEquals(StartView.INTRO, view())
        flow.proceed()
        flow.carryOn()
        assertEquals("only I'M CHANGING IT NOW does anything", emptyList<String>(), car.did)
        flow.changing()
        assertEquals(listOf("start run:cts_h"), car.did)
        assertEquals(StartView.OTHER, view())
        car.set(id = null); flow.update()
        assertEquals(StartView.CHANGING, view())
        car.set(id = h); flow.update()
        assertEquals(StartView.MATCH, view())
        flow.carryOn()
        assertTrue("a late tap on a button that is gone", flow.place is Place.Start)
        flow.proceed()
        onStep("snapshot")
        assertEquals("$h", progress.answers(ctsH, "start")["id"])
        assertTrue(said.any { it.startsWith("start PROMPT Now: CAN setting $h") })
    }

    @Test fun `if it is chosen already, CONTINUE starts it`() {
        atHome(h)
        flow.open(ctsH)
        assertEquals(StartView.READY, view())
        assertEquals(emptyList<String>(), car.did)
        flow.proceed()
        onStep("snapshot")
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
        progress.setRestored(ctsH, Restored.VERIFIED); progress.setRestored(cur, Restored.VERIFIED)
        store.refresh()
        flow.open(ctsH)
        flow.changing()
        assertNull(progress.restored(ctsH))
        flow.home()
        flow.open(cur)
        flow.proceed()
        assertEquals(Restored.VERIFIED, progress.restored(cur))
    }

    // What becomes of a start

    @Test fun `without a service they are told`() {
        atHome()
        car.outcome = StartOutcome.STARTED_WITHOUT_SERVICE
        flow.open(cur)
        flow.proceed()
        onStep("snapshot")
        assertTrue(flow.run!!.noService)
    }

    @Test fun `without an engine it is said at home`() {
        atHome()
        car.outcome = StartOutcome.NO_ENGINE
        flow.open(cur)
        flow.proceed()
        assertEquals(Place.Home, flow.place)
        assertEquals(Words.NO_ENGINE, flow.message)
        assertNull(flow.run)
        assertNull(progress.outcome(cur, "start"))
    }

    @Test fun `a start that takes long is told after a second, and can be cancelled`() {
        atHome()
        car.outcome = null
        flow.open(cur)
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
        flow.open(cur)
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
        assertEquals(StartView.OTHER, view())
    }

    // The tick

    private fun atRaw() {
        atHome(strange, Flow.OTHER_CAR)
        flow.open(cur)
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
        chosen(l)
        flow.open(cur)
        flow.proceed()
        flow.tickRaw(l)
        assertFalse(car.did.any { it.startsWith("raw") })
    }

    @Test fun `after a resume the tick is asked for again`() {
        atRaw()
        flow.rawDone()
        car.set(section = null); later(Flow.SHOW_MS)
        flow.resumeNow()
        assertEquals(Place.Raw(cur, Step.Snapshot), flow.place)
        assertFalse(car.state!!.fullRaw)
    }

    // The steps

    @Test fun `the snapshot ends by itself, and its busy codes are left out of what follows`() {
        inCurrent()
        repeat(20) { value(1032, 700, 710); later(1_000) }
        onStep("button:ac")
        assertEquals(Outcome.DONE, progress.outcome(cur, "snapshot"))
        assertEquals("1032", answers("snapshot")["busy"])
        flow.go()
        value(1032, 700, 710)
        value(11, 1, 0)
        later(5_000)
        assertEquals(listOf("Signal 11: 1 -> 0"), flow.step!!.seen!!.shown())
        flow.answer("YES")
        val a = answers("button:ac")
        assertEquals("11:1>0", a[AnswerKeys.CHANGED])
        assertEquals("1032:700>710", a["busy"])
        assertEquals("YES", a[AnswerKeys.FOLLOWED])
        onStep("button:recirc")
    }

    @Test fun `the busy codes of a saved snapshot count after a kill`() {
        atHome()
        store.mark(cur, "start", Outcome.DONE, mapOf("id" to "$l", "withoutTests" to "false"))
        store.mark(cur, "snapshot", Outcome.DONE, mapOf("busy" to "1032"))
        store.setLast(cur)
        flow.resume(cur); flow.resumeNow()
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
        flow.tap("SKIP", flow.drawn(), same = true) { flow.skip() }
        assertEquals("button:ac END NOT_FITTED", said[0])
        assertEquals("button:recirc START Recirculation button", said[1])
        assertTrue(said[2].startsWith("button:recirc PROMPT Press the recirculation button once, on the car."))
        assertEquals("button:recirc TAP SKIP", said[3])
        assertEquals("button:recirc END SKIPPED", said[4])
        assertEquals(Outcome.SKIPPED, progress.outcome(cur, "snapshot"))
        assertEquals(Outcome.NOT_FITTED, progress.outcome(cur, "button:ac"))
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

    @Test fun `when the recording has stopped nothing goes on until it is resumed, on the same step`() {
        inCurrent()
        flow.skip()
        flow.go()
        car.set(section = null)
        later(Flow.SHOW_MS)
        assertFalse(flow.recording)
        val n = said.size
        flow.answer("YES"); flow.skip(); flow.notFitted(); flow.tap("SKIP", flow.drawn(), same = true) {}; flow.next(); flow.done(); later(60_000)
        assertEquals(n, said.size)
        onStep("button:ac")
        assertNull(progress.outcome(cur, "button:ac"))
        flow.resumeNow()
        onStep("button:ac")
        assertTrue(flow.recording)
        assertEquals(StepRun.Phase.READY, flow.step!!.phase)
    }

    @Test fun `a resume that took so long that something else is chosen goes through the start`() {
        inCurrent()
        flow.skip()
        flow.home()
        car.outcome = null
        flow.resume(cur); flow.resumeNow()
        car.set(id = h)
        car.answer(StartOutcome.STARTED)
        assertEquals(Place.Start(cur, "button:ac"), flow.place)
    }

    @Test fun `an interrupted watch saves nothing and is done again`() {
        inCurrent()
        flow.skip()
        flow.go()
        value(11, 1, 0)
        flow.update(listOf(News.Break(now)))
        later(60_000)
        assertEquals(StepRun.Phase.INTERRUPTED, flow.step!!.phase)
        assertNull(progress.outcome(cur, "button:ac"))
        flow.again()
        flow.go()
        later(5_000)
        flow.answer("NO")
        assertEquals("none", answers("button:ac")[AnswerKeys.CHANGED])
    }

    @Test fun `the current run ends with the finished screen, its section ended`() {
        inCurrent()
        skipAll()
        assertEquals(Place.Finished(cur), flow.place)
        assertEquals("end", car.did.last())
        assertNull(flow.resumable())
        assertEquals(flow.stepsOf(cur).size, flow.done(cur))
        assertFalse("no touch tests here", flow.stepsOf(cur).any { it is Step.Touch })
        flow.back()
        assertEquals(Place.Home, flow.place)
    }

    // Putting it back

    private fun doneCtsH() {
        atHome()
        flow.open(ctsH)
        flow.changing()
        id(h); settle()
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
        assertNull(progress.restored(cur))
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
        car.set(id = h, section = cur); flow.update()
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
        assertTrue("it says why", flow.nameMissing)
        flow.drafts["run"] = " My car "
        flow.saveRun()
        assertEquals(Place.Home, flow.place)
        assertEquals("My car", flow.title(SectionId.added(1)))
        flow.open(SectionId.added(1))
        assertEquals(StartView.INTRO_OR_READY, view())
        flow.changing()
        assertEquals(StartView.MATCH, view())
    }

    @Test fun `a press that is not let go is told, except while it is watched`() {
        atHome()
        assertFalse(flow.held)
        car.set(open = true); assertTrue(flow.held)
        car.set(lockedOut = true); assertTrue(flow.held)
        car.state = car.state!!.copy(touching = true); assertFalse(flow.held)
        car.set(); assertFalse(flow.held)
        car.set(lockedOut = true)
        flow.tests.askCycled()
        assertFalse("it is asked first", "cycled" in car.did)
        flow.tests.cycled(true)
        assertEquals("cycled", car.did.last())
    }

    @Test fun `touches count on a run's screens only`() {
        atHome()
        flow.touched()
        assertEquals(emptyList<String>(), car.did)
        flow.open(cur)
        flow.touched()
        assertEquals(listOf("touched"), car.did)
    }

    @Test fun `BACK during a start cancels it, and at Home leaves the app`() {
        atHome()
        car.outcome = null
        flow.open(cur)
        flow.proceed()
        assertTrue(flow.back())
        assertTrue(flow.place is Place.Start)
        assertEquals("cancel", car.did.last())
        assertTrue(flow.back())
        assertFalse(flow.back())
    }

    @Test fun `reopened after a kill it is Home, with RESUME for the section last worked on`() {
        atHome()
        flow.open(cur); flow.proceed(); flow.skip()
        flow.home()
        flow.open(ctsH); flow.changing(); id(h); settle(); flow.proceed(); flow.skip()
        val store2 = ProgressStore(tmp.root, Executor { it.run() }).also { it.load() }
        val car2 = FakeCar().also { it.set(id = h, section = null) }
        val again = Flow(car2, store2, permissions, gps) { now }
        again.isHeadUnit = true
        again.shown(true)
        again.update()
        assertEquals("Home, which asks for the setting first", Place.PutBack, again.place)
        again.putBackLater()
        assertEquals(ctsH, again.resumable())
        again.resume(ctsH)
        again.resumeNow()
        assertEquals("button:ac", (again.place as Place.AtStep).step.id)
    }
}
