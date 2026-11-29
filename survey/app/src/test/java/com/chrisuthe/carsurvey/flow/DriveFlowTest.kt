package com.chrisuthe.carsurvey.flow

import com.chrisuthe.carsurvey.core.DeviceFacts
import com.chrisuthe.carsurvey.core.Outcome
import com.chrisuthe.carsurvey.core.Report
import com.chrisuthe.carsurvey.core.SectionId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Nothing is asked of anybody while the car is driven, and what was recorded counts. */
class DriveFlowTest : FlowRig() {
    private val drive = SectionId.DRIVE
    private val d get() = flow.drive
    private fun text() = d.page().joinToString("\n") { it.text }

    /** On the page before the drive. */
    private fun atPassenger() {
        atHome()
        flow.open(drive)
        assertEquals(Place.Begin(drive), flow.place)
        flow.beginSection()
        onStep("drive")
        assertFalse(d.driving)
    }

    private fun driving() {
        atPassenger()
        d.tick(); d.start()
        assertTrue(d.driving)
    }

    /** The app as it is after a kill. */
    private fun another(): Flow {
        val store2 = ProgressStore(tmp.root, { it.run() }).also { it.load() }
        val car2 = FakeCar().also { it.set(id = l, section = null) }
        return Flow(car2, store2, permissions, device) { now }.also { it.isHeadUnit = true; it.shown(true); it.update() }
    }

    @Test fun `first it says who it is for, and the tick must be given`() {
        atPassenger()
        assertTrue(text(), "For a passenger. The driver does not touch the unit." in text())
        d.start()
        assertFalse("not without the tick", d.driving)
        d.tick()
        assertTrue(d.ticked)
        d.tick()
        assertFalse("a second tap takes it back", d.ticked)
        d.tick(); d.start()
        assertTrue(d.driving)
        assertTrue(said.toString(), said.any { it.startsWith("drive PROMPT") && "passenger" in it })
        assertTrue("drive SIGNAL started" in said)
    }

    @Test fun `the tick is gone after every leave, and never saved`() {
        atPassenger()
        d.tick()
        flow.shown(false); flow.shown(true)
        assertFalse("leaving the app", d.ticked)
        d.tick()
        flow.home()
        flow.resume(drive); flow.resumeNow()
        assertFalse("HOME", d.ticked)
        d.tick()
        flow.back(); flow.open(drive); flow.beginSection()
        assertFalse("BACK", d.ticked)
        d.tick()
        later(5_000); car.set(section = null); flow.update()
        flow.resumeNow()
        assertFalse("a recording that stopped", d.ticked)
        d.tick(); d.start(); d.stop(); flow.next()
        assertFalse(progress.answers(drive, "drive").toString(), "passenger" in progress.answers(drive, "drive").toString())
    }

    @Test fun `it is not started while a press may be held, and says why`() {
        atPassenger()
        d.tick()
        for ((open, locked) in listOf(true to false, false to true)) {
            car.set(open = open, lockedOut = locked)
            assertTrue(d.blocked)
            assertTrue(text(), "A button press from before may not have been let go, so the drive is not started." in text())
            d.start()
            assertFalse(d.driving)
        }
        car.set()
        assertFalse(d.blocked)
        d.start()
        assertTrue(d.driving)
    }

    @Test fun `nor while nothing is recorded`() {
        atPassenger()
        d.tick()
        later(5_000)
        car.set(section = null); flow.update()
        d.start()
        assertFalse(d.driving)
    }

    @Test fun `the unit's BACK does nothing while driving, nor does anything else but STOP`() {
        driving()
        val drawn = flow.drawn()
        repeat(3) { assertTrue(flow.back()) }
        flow.skip(); flow.next(); flow.redo(); flow.go(); flow.answer("YES"); flow.choose(); flow.play(); d.skip(); d.tick(); d.start(); flow.resumeNow()
        flow.beginSection()
        assertEquals(drawn, flow.drawn())
        assertTrue(d.driving)
        assertTrue(flow.recording)
        assertNull(flow.tests.visit)
    }

    @Test fun `whatever the car does, the page stays`() {
        driving()
        val place = flow.place
        id(strange); settle()
        id(null, connected = false); later(60_000)
        id(h); settle()
        car.set(open = true, lockedOut = true); flow.update()
        car.set(); flow.update()
        assertEquals(place, flow.place)
        assertTrue(d.driving)
        assertFalse(flow.moved)
    }

    @Test fun `the time since START, and after STOP how much was recorded`() {
        driving()
        assertEquals("0:00", Words.clock(d.seconds))
        later(59_999)
        assertEquals("0:59", Words.clock(d.seconds))
        later(252_001)
        assertEquals("5:12", Words.clock(d.seconds))
        d.stop()
        assertEquals(Place.Drove(312), flow.place)
        assertEquals("Recorded for 5:12.", Words.drove(312))
        assertEquals("the recording has ended", "end", car.did.last())
        assertEquals(mapOf("seconds" to "312"), answers("drive", drive))
        assertEquals(Outcome.DONE, progress.outcome(drive, "drive"))
        assertTrue(said.toString(), "drive SIGNAL stopped after 5:12" in said)
        assertTrue(flow.back())
        assertEquals("it does nothing here", Place.Drove(312), flow.place)
        flow.next()
        assertEquals(Place.Finished(drive), flow.place)
        assertNull(flow.resumable())
        assertEquals("✓ all done", Words.progress(flow.count(drive)))
        assertEquals("1:00:01", Words.clock(3_601))
    }

    @Test fun `left without a kill, the STOP page is as it was`() {
        driving()
        later(20_000)
        flow.shown(false); flow.update()
        later(40_000)
        flow.shown(true)
        onStep("drive")
        assertTrue(d.driving)
        assertEquals(60, d.seconds)
        d.stop()
        assertEquals(Place.Drove(60), flow.place)
    }

    @Test fun `after a kill what was recorded counts, and the tick is asked for again`() {
        driving()
        later(65_000)
        assertEquals("not done with that", Outcome.SKIPPED, progress.outcome(drive, "drive"))
        val next = another()
        assertEquals(drive, next.resumable())
        assertEquals("1:05 recorded so far", Words.progress(next.count(drive)))
        next.resume(drive); next.resumeNow()
        assertEquals("drive", (next.place as Place.AtStep).step.id)
        assertFalse(next.drive.ticked)
        assertFalse(next.drive.driving)
        next.drive.start()
        assertFalse(next.drive.driving)
        next.drive.tick(); next.drive.start()
        assertEquals("the time is since START", 0, next.drive.seconds)
        now += 60_000; next.update()
        next.drive.stop()
        val total = (next.place as Place.Drove).seconds
        assertTrue("at most 10 s are missing: $total", total in 115..125)
        assertEquals("$total", next.saved(drive, "drive")!!.answers["seconds"])
        assertFalse("why" in next.saved(drive, "drive")!!.answers)
    }

    @Test fun `how long it was is saved at once and every 10 s, not more often`() {
        driving()
        assertEquals("0", answers("drive", drive)["seconds"])
        repeat(100) { later(90) }
        assertEquals("0", answers("drive", drive)["seconds"])
        later(1_000)
        assertEquals("10", answers("drive", drive)["seconds"])
        flow.shown(false)
        later(3_000)
        assertEquals("10", answers("drive", drive)["seconds"])
        later(7_000)
        assertEquals("also while the app is away", "20", answers("drive", drive)["seconds"])
    }

    @Test fun `a recording that ends by itself stops the time, and STOP is still the only way`() {
        driving()
        later(90_000)
        car.set(section = null); flow.update()
        later(60_000)
        assertEquals("what was recorded", 90, d.seconds)
        assertTrue(text(), Words.STOPPED in text())
        assertTrue(flow.back())
        assertTrue(d.driving)
        flow.resumeNow()
        assertTrue("nothing is asked", d.driving)
        d.stop()
        assertEquals(Place.Drove(90), flow.place)
    }

    @Test fun `SKIP, and SKIP after a part was recorded`() {
        atPassenger()
        d.skip()
        assertEquals(Outcome.SKIPPED, progress.outcome(drive, "drive"))
        assertEquals(emptyMap<String, String>(), answers("drive", drive))
        assertEquals(Place.Finished(drive), flow.place)
        flow.back(); flow.open(drive)
        assertEquals(Place.FinishedRun(drive), flow.place)
        flow.allAgain(); flow.beginSection()
        d.tick(); d.start(); later(30_000)
        val next = another()
        next.resume(drive); next.resumeNow()
        next.drive.skip()
        assertEquals("30", next.saved(drive, "drive")!!.answers["seconds"])
        assertEquals(Place.Finished(drive), next.place)
        assertNull(next.resumable())
    }

    @Test fun `done again, the old one stays until there is a new one`() {
        driving()
        later(60_000)
        d.stop(); flow.next(); flow.back()
        flow.open(drive); flow.lookThrough(); flow.redo(); flow.beginSection()
        onStep("drive")
        d.tick(); d.start(); later(25_000)
        assertEquals(mapOf("seconds" to "60"), answers("drive", drive))
        assertEquals(Outcome.DONE, progress.outcome(drive, "drive"))
        d.stop()
        assertEquals("not together with the old one", mapOf("seconds" to "25"), answers("drive", drive))
        flow.next(); flow.back(); flow.open(drive); flow.allAgain(); flow.beginSection()
        d.skip()
        assertEquals("nor is it skipped away", mapOf("seconds" to "25"), answers("drive", drive))
        assertEquals(Outcome.DONE, progress.outcome(drive, "drive"))
    }

    @Test fun `what Home says of a part is only of this round`() {
        driving()
        later(30_000)
        assertEquals("0:30 recorded so far", Words.progress(flow.count(drive)))
        d.stop(); flow.next(); flow.back()
        flow.open(drive); flow.allAgain(); flow.beginSection()
        assertEquals("the 30 s are of the round before", "not started", Words.progress(flow.count(drive)))
        flow.home()
        assertEquals("not started", Words.progress(flow.count(drive)))
    }

    @Test fun `the raw tick comes before it, never in it`() {
        atHome()
        chosen(strange)
        flow.open(drive); flow.beginSection()
        assertTrue(flow.place is Place.Raw)
        flow.rawDone()
        onStep("drive")
        d.tick(); d.start()
        assertTrue(d.driving)
        id(h); settle(); id(strange); settle()
        onStep("drive")
    }

    @Test fun `while driving a notice about a press has no buttons`() {
        driving()
        car.set(lockedOut = true); flow.update()
        assertTrue(flow.held)
        assertFalse(flow.noticeButtons)
        d.stop()
        assertTrue(flow.noticeButtons)
    }

    @Test fun `in the report`() {
        driving()
        later(30_000)
        fun part() = Report.text(progress, flow.snap.survey, DeviceFacts("b", "d", null, null, emptyList(), emptyList()), emptyList())
            .substringAfter("== Drive ==\n").substringBefore("\n==").trim().lines().map { it.trim() }
        assertEquals(listOf("Drive: skipped", "seconds: 30", "why: interrupted"), part())
        d.stop()
        assertEquals(listOf("Drive: done", "seconds: 30"), part())
        assertEquals(listOf("Recorded for 0:30"), Words.saved(answers("drive", drive)))
    }
}
