package com.chrisuthe.carsurvey.flow

import com.chrisuthe.carsurvey.StartOutcome
import com.chrisuthe.carsurvey.core.Answer
import com.chrisuthe.carsurvey.core.Confirm
import com.chrisuthe.carsurvey.core.Outcome
import com.chrisuthe.carsurvey.core.Refusal
import com.chrisuthe.carsurvey.core.StopReason
import com.chrisuthe.carsurvey.core.TouchEvent
import com.chrisuthe.carsurvey.core.TouchWatch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The touch tests as the tester goes through them. The car is faked at the line to the engine. */
class TouchFlowTest : TouchRig() {

    // Where they are

    @Test fun `they follow the steps of a run, in the same section, and end it`() {
        atTests()
        assertEquals(TestPage.INTRO, t.page)
        onStep("touch:temp_up")
        assertEquals(cur, car.state!!.section)
        assertFalse("end" in car.did)
        t.skipAll()
        assertEquals(Place.Finished(cur), flow.place)
        assertTrue("end" in car.did)
        assertEquals(6, tests.count { progress.outcome(cur, it) == Outcome.SKIPPED })
        assertEquals("skipped all", answers("touch:recirc")["why"])
        assertEquals(0, car.sent.size)
    }

    @Test fun `after a run that is put back, it is asked for after the tests`() {
        atHome(id = h)
        flow.open(ctsH); flow.proceed()
        skipSteps()
        assertEquals(TestPage.INTRO, t.page)
        t.skipAll()
        assertEquals(Place.PutBack, flow.place)
    }

    @Test fun `none without a profile for the run's id, nor when it was carried on without tests`() {
        atHome(id = 25)
        flow.open(xp); flow.proceed()
        skipSteps()
        assertEquals("XP is only read", Place.PutBack, flow.place)
        flow.putBackLater()
        chosen(l)
        flow.open(ctsH); flow.changing(); carryOn()
        skipSteps()
        assertEquals("its id has a profile", Place.PutBack, flow.place)
        assertEquals(emptyList<Any>(), t.testsOf(ctsH))
        assertEquals(0, car.sent.size)
    }

    @Test fun `a run without any id has none`() {
        atHome(id = null)
        flow.open(cur); carryOn()
        skipSteps()
        assertEquals(Place.Finished(cur), flow.place)
    }

    @Test fun `RESUME and Home count them, apart`() {
        assertEquals("✓ 32 of 32 done, tests 2 of 6", Words.progress(Count(32, 32, 0, 6, 2)))
        assertEquals("✓ 32 of 32 done, tests 0 of 6", Words.progress(Count(32, 32, 3, 6, 0)))
        assertEquals("✓ 3 of 32 done", Words.progress(Count(32, 3, 0, 6, 0)))
        assertEquals("✓ 3 of 32 done, tests 1 of 6", Words.progress(Count(32, 3, 0, 6, 1)))
        assertEquals("✓ done, 3 skipped", Words.progress(Count(32, 32, 3, 6, 6)))
        assertEquals("✓ all done", Words.progress(Count(32, 32, 0, 6, 6)))
        atTest()
        press(); finish(3, 4); t.answer(Answer.YES); t.next()
        onStep("touch:temp_down")
        t.skip()
        onStep("touch:fan_up")
        flow.home()
        assertEquals("✓ 32 of 32 done, tests 2 of 6", Words.progress(flow.count(cur)))
        assertEquals(cur, flow.resumable())
        resume()
        onStep("touch:fan_up")
        assertEquals("no introduction again", TestPage.CONFIRM, t.page)
    }

    @Test fun `a resume at another id goes through the start, and without tests it ends`() {
        atTest()
        flow.home()
        chosen(strange)
        flow.resume(cur); flow.resumeNow()
        assertEquals(cur, start().section)
        assertNull(t.visit)
    }

    @Test fun `looking through a run shows the tests too`() {
        atTest()
        press(); finish(220, 225); t.answer(Answer.YES)
        flow.home()
        resume()
        t.skipAll()
        flow.back()
        flow.open(cur)
        flow.lookThrough()
        repeat(32) { flow.next() }
        assertEquals("touch:temp_up", (flow.place as Place.Look).step.id)
        assertEquals(
            listOf("The button was pressed once", "Signal before: 220", "Signal after: 225", "The signal changed", "Did the car really change: YES"),
            Words.saved(flow.saved(cur, "touch:temp_up")!!.answers),
        )
        flow.redo()
        flow.proceed()
        onStep("touch:temp_up")
        confirmed()
        assertEquals(TestPage.TEST, t.page)
    }

    // The introduction and the confirmation

    @Test fun `the introduction comes once, then the confirmation with nothing ticked`() {
        atTests()
        assertTrue(text(), "never been tried on this car" in text())
        t.begin()
        assertEquals(TestPage.CONFIRM, t.page)
        assertEquals(Confirm.entries, t.confirms)
        assertTrue(Confirm.entries.none { t.ticked(it) })
        assertTrue(text(), "This presses a real climate button in your car. Use the car's own controls if anything looks wrong." in text())
        t.confirm()
        assertEquals("not without all of them", TestPage.CONFIRM, t.page)
        Confirm.entries.drop(1).forEach { t.tick(it) }
        assertFalse(t.allTicked)
        t.confirm()
        assertEquals(TestPage.CONFIRM, t.page)
        t.tick(Confirm.entries.first())
        assertTrue(t.allTicked)
        t.tick(Confirm.PARKED)
        assertFalse("a second tap takes it back", t.allTicked)
        t.tick(Confirm.PARKED)
        t.confirm()
        assertEquals(TestPage.TEST, t.page)
        assertEquals(listOf(Confirm.entries.toSet()), car.confirmed.map { it.first })
        assertEquals(cur to l, car.confirmed.single().second.let { it.section to it.id })
    }

    @Test fun `it comes again, with nothing ticked, when the engine says so`() {
        atTest()
        t.send()
        said(TouchEvent.Refused(test, false, Refusal.NOT_CONFIRMED, no))
        assertEquals(TestPage.CONFIRM, t.page)
        assertTrue(Words.refusal(Refusal.NOT_CONFIRMED) in text())
        assertTrue(Confirm.entries.none { t.ticked(it) })
        confirmed()
        assertEquals(TestPage.TEST, t.page)
        assertFalse(Words.refusal(Refusal.NOT_CONFIRMED) in text())
    }

    @Test fun `after a reconnect, also one between two looks`() {
        atTest()
        flow.update(listOf(News.Break(now)))
        assertNotEquals(TestPage.TEST, t.page)
        settle()
        assertEquals(TestPage.CONFIRM, t.page)
        t.tick(Confirm.PARKED)
        flow.update(listOf(News.Break(now)))
        settle()
        assertFalse(t.ticked(Confirm.PARKED))
    }

    @Test fun `while it is not connected it waits, then it is confirmed again`() {
        atTest()
        disconnect()
        assertEquals(TestPage.WAITING, t.page)
        t.send()
        assertEquals(0, car.sent.size)
        reconnect()
        assertEquals(TestPage.CONFIRM, t.page)
    }

    @Test fun `after another id in between`() {
        atTest()
        id(h); flow.update(listOf(News.Break(now)))
        assertTrue(flow.moved)
        assertNull("the run's own page", t.page)
        t.send()
        assertEquals(0, car.sent.size)
        id(l); flow.update(listOf(News.Break(now)))
        flow.goOn()
        settle()
        onStep("touch:temp_up")
        assertEquals(TestPage.CONFIRM, t.page)
    }

    @Test fun `after ten minutes, a second early`() {
        atTest()
        later(598_999)
        assertEquals(TestPage.TEST, t.page)
        later(1)
        assertEquals(TestPage.CONFIRM, t.page)
        assertTrue("taken back from the engine too", car.confirmed.last().first.isEmpty())
        t.send()
        assertEquals(0, car.sent.size)
    }

    @Test fun `it lasts over the tests, but not over a result`() {
        atTest()
        press(); finish(220, 225); t.answer(Answer.YES)
        later(600_000)
        assertEquals("not over this", TestPage.RECORDED, t.page)
        t.next()
        assertEquals(TestPage.CONFIRM, t.page)
        confirmed()
        assertEquals(TestPage.TEST, t.page)
        press(tests[1]); finish(225, 220); t.answer(Answer.YES); t.next()
        assertEquals(TestPage.TEST, t.page)
    }

    @Test fun `HOME, the end, a resume and a stopped recording take it back`() {
        atTest()
        flow.home()
        assertTrue(car.confirmed.last().first.isEmpty())
        resume()
        assertEquals(TestPage.CONFIRM, t.page)
        confirmed()
        car.set(section = null); later(Flow.SHOW_MS)
        assertNull("recording has stopped", t.page)
        flow.resumeNow()
        settle()
        assertEquals(TestPage.CONFIRM, t.page)
        assertTrue(car.confirmed.last().first.isEmpty())
        confirmed()
        t.back()
        assertEquals(TestPage.TEST, t.page)
    }

    @Test fun `ticks are gone when the page is left`() {
        atTests()
        t.begin()
        t.tick(Confirm.PARKED)
        flow.back()
        onStep("body:rev")
        flow.skip()
        assertEquals(TestPage.CONFIRM, t.page)
        assertFalse(t.ticked(Confirm.PARKED))
    }

    @Test fun `ticks are gone when the app is left, and after a lockout, but not when the screen is turned`() {
        atTests()
        t.begin()
        t.tick(Confirm.PARKED)
        repeat(3) { flow.drawn(); flow.update() }
        assertTrue(t.ticked(Confirm.PARKED))
        flow.shown(false); flow.shown(true)
        assertFalse(t.ticked(Confirm.PARKED))
        t.tick(Confirm.PARKED)
        car.state = car.state!!.copy(lockedOut = true); later(1)
        car.state = car.state!!.copy(lockedOut = false); later(1)
        assertEquals(TestPage.CONFIRM, t.page)
        assertFalse(t.ticked(Confirm.PARKED))
    }

    // SEND

    @Test fun `one tap asks for one press of what the page says`() {
        atTest()
        assertTrue("Temperature up, one press" in text())
        t.send(); t.send(); t.send()
        assertEquals(1, car.sent.size)
        val (what, tap) = car.sent.single()
        assertEquals("press temp_up", what)
        assertEquals(cur, tap.section)
        assertEquals(l, tap.id)
        assertEquals(TestPage.PRESSING, t.page)
    }

    @Test fun `the signal now is shown if there is one`() {
        atTest()
        assertFalse("now:" in text())
        car.state = car.state!!.copy(values = mapOf(27 to 220))
        assertTrue(text(), "Signal 27 now: 220" in text())
    }

    @Test fun `nothing within 2 s of the last one that was taken`() {
        atTest()
        t.send()
        said(TouchEvent.Refused(test, false, Refusal.MOVING, no))
        assertEquals(TestPage.TEST, t.page)
        later(1_999)
        t.send()
        assertEquals(1, car.sent.size)
        later(1)
        t.send()
        assertEquals(2, car.sent.size)
        assertNotEquals(car.sent[0].second.no, car.sent[1].second.no)
    }

    @Test fun `only HOME while it is pressed and watched`() {
        atTest()
        for (tap in 0..1) {
            assertTrue(flow.back())
            t.skip(); t.next(); t.again(); t.answer(Answer.YES); t.takeBack(); t.skipAll(); t.confirm(); flow.skip(); flow.next(); flow.redo()
            onStep("touch:temp_up")
            if (tap == 0) t.send()
        }
        assertEquals(TestPage.PRESSING, t.page)
        accepted()
        assertTrue(flow.back())
        t.skip(); t.next(); t.again(); t.answer(Answer.YES); t.takeBack(); t.send()
        assertEquals(TestPage.WATCHING, t.page)
        assertEquals(1, car.sent.size)
        flow.home()
        assertEquals(Place.Home, flow.place)
    }

    @Test fun `it is not asked for unless everything is as the page says`() {
        atTest()
        val fine = car.state!!
        fun refused(what: String, s: com.chrisuthe.carsurvey.core.EngineState?) {
            car.state = s
            t.send()
            assertEquals(what, 0, car.sent.size)
            car.state = fine
        }
        refused("another section", fine.copy(section = xp))
        refused("no section", fine.copy(section = null))
        refused("not connected", fine.copy(connected = false))
        refused("a press that is watched", fine.copy(touching = true))
        refused("open", fine.copy(open = true))
        refused("locked out", fine.copy(lockedOut = true))
        refused("stopped", fine.copy(stopped = true))
        refused("no engine", null)
        refused("no profile", fine.copy(profile = null))
        refused("another id", fine.copy(id = h))
        assertTrue("that it saw", flow.moved)
    }

    @Test fun `a tap that was drawn for another page is dropped, and is not sent`() {
        atTest()
        val drawn = flow.drawn()
        t.send()
        accepted()
        flow.tap("SEND ONE PRESS", drawn, same = true) { t.send() }
        finish(220, 225)
        flow.tap("SEND ONE PRESS", drawn, same = true) { t.send() }
        t.answer(Answer.YES)
        t.again()
        assertEquals(TestPage.TEST, t.page)
        flow.tap("SEND ONE PRESS", drawn, same = true) { t.send() }
        assertEquals("the same page, but another visit", 1, car.sent.size)
        assertEquals(3, said.count { it == "touch:temp_up TAP SEND ONE PRESS (dropped)" })
    }

    @Test fun `a touch that did not count says why, and is written`() {
        atTest()
        t.notTaken("SEND", Finger.No.COVERED, flow.drawn())
        assertTrue("another app is drawn over the button" in text())
        assertEquals("touch:temp_up TAP SEND (refused: another app over it)", said.last())
        assertEquals(0, car.sent.size)
        t.send()
        said(TouchEvent.Refused(test, false, Refusal.MOVING, no))
        assertFalse("until something else happens", "drawn over" in text())
        val drawn = flow.drawn()
        later(2_000)
        t.send()
        t.notTaken("SEND", Finger.No.SLIPPED, drawn)
        assertFalse("slipped" in text())
        assertEquals("touch:temp_up TAP SEND (refused: slipped off)", said.last())
    }

    // What becomes of a press

    @Test fun `accepted, watched, asked, saved`() {
        atTest()
        t.send()
        assertEquals(TestPage.PRESSING, t.page)
        accepted()
        assertEquals(TestPage.WATCHING, t.page)
        assertEquals(now, t.visit!!.sinceMs)
        finish(220, 225)
        assertEquals(TestPage.ASKING, t.page)
        assertTrue(text(), "Signal 27: 220 -> 225" in text())
        assertTrue("Did the car really change? Look and listen, do not go by the screen." in text())
        t.answer(Answer.NOT_SURE)
        assertEquals(TestPage.RECORDED, t.page)
        assertEquals(Outcome.DONE, progress.outcome(cur, "touch:temp_up"))
        assertEquals(
            mapOf("sent" to "true", "before" to "220", "after" to "225", "moved" to "true", "answer" to "NOT_SURE", "id" to "$l"),
            answers("touch:temp_up"),
        )
        assertTrue("touch:temp_up ANSWER answer=NOT_SURE" in said)
        t.next()
        onStep("touch:temp_down")
        assertEquals(TestPage.TEST, t.page)
        assertEquals(1, car.sent.size)
    }

    @Test fun `what the signal did is said as it was`() {
        fun r(b: Int?, a: Int?, m: Boolean) = Words.signal(21, TouchWatch.Result(b, a, m, null, true))
        assertEquals("Signal 21: 3 -> 4", r(3, 4, true))
        assertEquals("The signal did not change.", r(3, null, false))
        assertEquals("The signal did not change.", r(3, 3, false))
        assertEquals("The signal changed, and is 3 again.", r(3, 3, true))
        assertEquals("The car sent no signal.", r(null, null, false))
        assertEquals("Signal 21: none -> 4", r(null, 4, false))
        assertEquals("Signal 21: none -> 5", r(null, 5, true))
    }

    @Test fun `every page says which button it is about, and UNDO what it presses`() {
        atTest()
        t.send()
        assertTrue(text(), "Temperature up" in text())
        accepted()
        assertTrue(text(), "Temperature up" in text())
        assertFalse("it may not have been sent yet", "was pressed" in text())
        finish(220, 225)
        assertTrue(text(), "Temperature up" in text())
        assertFalse("UNDO" in text())
        allowUndo()
        assertTrue(text(), "UNDO presses Temperature down once." in text())
        t.takeBack()
        assertTrue(text(), "Temperature down" in text())
        accepted(undo = true); allowUndo(null)
        assertTrue(text(), "Temperature down" in text())
        finish(225, 220, undo = true)
        assertTrue(text(), "Temperature up" in text())
        t.answer(Answer.YES)
        t.again(); later(2_000); press(); finish(220, 225); allowUndo(); t.answer(Answer.YES)
        t.takeBack(); accepted(undo = true); finish(225, 220, undo = true)
        assertEquals(TestPage.UNDONE, t.page)
        assertTrue(text(), "Temperature up" in text())
        t.next(); flow.back()
        assertEquals(TestPage.DONE_BEFORE, t.page)
        assertTrue(text(), "Temperature up" in text())
        repeat(5) { t.next(); if (t.page == TestPage.TEST) t.skip() }
        for (id in tests) assertTrue(id, t.undoLabel(step(id)).isNotEmpty())
        assertEquals("A/C", t.undoLabel(step("touch:ac")))
        assertEquals("Fan down", t.undoLabel(step("touch:fan_up")))
    }

    @Test fun `an event of another tap changes nothing on the page`() {
        atTest()
        t.send()
        val first = no
        said(TouchEvent.Refused(test, false, Refusal.TOO_SOON, first + 100))
        said(TouchEvent.Finished(test, false, result(3, 4), false, false, first - 1))
        assertEquals(TestPage.PRESSING, t.page)
        accepted()
        said(TouchEvent.Refused(test, false, Refusal.TOO_SOON, first - 1))
        assertEquals(TestPage.WATCHING, t.page)
    }

    @Test fun `every refusal says one sentence and stays on the test`() {
        atTest()
        for (why in Refusal.entries - Refusal.NOT_CONFIRMED) {
            later(2_000)
            t.send()
            said(TouchEvent.Refused(test, false, why, no))
            onStep("touch:temp_up")
            assertEquals(why.name, TestPage.TEST, t.page)
            assertTrue(Words.refusal(why) in text())
            assertEquals("touch:temp_up SIGNAL refused: ${why.name}", said.last { "SIGNAL" in it })
        }
    }

    @Test fun `what was not sent is said, and the test page is back`() {
        atTest()
        t.send(); accepted()
        said(TouchEvent.NotSent(test, false, no))
        assertEquals(TestPage.TEST, t.page)
        assertTrue("It was not sent." in text())
        assertEquals(1, flow.count(cur).let { it.tests - it.testsDone - 5 })
    }

    @Test fun `what was not watched ends the tests`() {
        atTest()
        t.send(); accepted()
        car.state = car.state!!.copy(touching = false, stopped = true)
        later(100)
        assertEquals("until it is told", TestPage.WATCHING, t.page)
        said(TouchEvent.NotWatched(test, false, false, no))
        assertEquals(TestPage.STOP, t.page)
        assertTrue("It was sent, but the car's answer was not seen." in text())
        assertTrue("Tests end for this run. Use the car's own controls." in text())
        assertEquals("not watched", answers("touch:temp_up")["why"])
        assertEquals("stopped", answers("touch:fan_up")["why"])
        assertFalse(t.undoOffered)
        t.next()
        assertEquals(Place.Finished(cur), flow.place)
    }

    @Test fun `a tap that nothing answers is given up after 10 s, and a late answer is still heard`() {
        atTest()
        t.send()
        later(9_999)
        assertEquals(TestPage.PRESSING, t.page)
        later(1)
        assertEquals(TestPage.TEST, t.page)
        assertTrue("It was not sent." in text())
        accepted()
        assertEquals(TestPage.WATCHING, t.page)
        finish(220, 225)
        assertEquals(TestPage.ASKING, t.page)
    }

    @Test fun `a press that is accepted is waited for as long as it takes`() {
        atTest()
        t.send(); accepted()
        car.state = car.state!!.copy(touching = true)
        later(60_000)
        assertEquals(TestPage.WATCHING, t.page)
        t.send()
        assertEquals(1, car.sent.size)
    }

    // HOME and others in the middle

    @Test fun `HOME in the watch - it is not done, no answer is asked for later, and the next press waits`() {
        atTest()
        press()
        flow.home()
        assertNull(t.visit)
        resume()
        onStep("touch:temp_up")
        assertEquals(TestPage.OTHER_PRESS, t.page)
        t.send(); t.skip(); t.confirm()
        assertEquals(1, car.sent.size)
        finish(220, 225)
        assertEquals("the old result is nobody's answer", TestPage.CONFIRM, t.page)
        assertEquals(Outcome.SKIPPED, progress.outcome(cur, "touch:temp_up"))
        assertEquals("not answered", answers("touch:temp_up")["why"])
        assertEquals("true", answers("touch:temp_up")["sent"])
        assertFalse(t.undoOffered)
    }

    @Test fun `a stop that is seen after HOME counts for the run of the press`() {
        atTest()
        press()
        flow.home()
        finish(220, 225, StopReason.DEFROST)
        assertEquals("DEFROST", answers("tests")["stopped"])
        assertEquals("stopped", answers("touch:fan_up")["why"])
        assertNull("nothing left to do", flow.resumable())
        flow.open(cur)
        assertEquals(Place.FinishedRun(cur), flow.place)
    }

    @Test fun `while the engine still watches something nothing is offered`() {
        atTest()
        car.state = car.state!!.copy(touching = true)
        assertEquals(TestPage.OTHER_PRESS, t.page)
        car.state = car.state!!.copy(touching = false)
        assertEquals(TestPage.TEST, t.page)
    }

    @Test fun `a recording that stops in the watch shows the run's page, and its events are still taken in`() {
        atTest()
        press()
        car.set(section = null); later(Flow.SHOW_MS)
        assertNull(t.page)
        finish(220, 225)
        assertNull(t.page)
        assertEquals("not answered", answers("touch:temp_up")["why"])
        flow.resumeNow()
        settle()
        assertEquals(TestPage.CONFIRM, t.page)
    }

    @Test fun `a watch that was cut does not count`() {
        atTest()
        press()
        flow.update(listOf(News.Break(now), News.Break(now)))
        finish(220, null, cut = true)
        assertEquals(TestPage.CUT, t.page)
        assertTrue("The car's data was interrupted, so this one does not count. The button was pressed once." in text())
        assertFalse(t.undoOffered)
        t.answer(Answer.NO)
        assertEquals(TestPage.CUT, t.page)
        assertEquals("interrupted", answers("touch:temp_up")["why"])
        assertFalse("moved" in answers("touch:temp_up"))
        t.again()
        assertNotEquals(TestPage.TEST, t.page)
        settle()
        assertEquals(TestPage.CONFIRM, t.page)
        confirmed()
        assertEquals(TestPage.TEST, t.page)
    }

    @Test fun `a cut watch with a stop in it ends the tests without a question`() {
        atTest()
        press()
        finish(220, 225, StopReason.POWER, cut = true)
        assertEquals(TestPage.STOP, t.page)
        assertEquals(Outcome.DONE, progress.outcome(cur, "touch:temp_up"))
        assertEquals("POWER", answers("touch:temp_up")["stop"])
        assertFalse("moved" in answers("touch:temp_up"))
        assertFalse("answer" in answers("touch:temp_up"))
    }

    @Test fun `another id in the watch - the moved page, and then the confirmation`() {
        atTest()
        press()
        id(h); flow.update(listOf(News.Break(now)))
        finish(220, null, cut = true)
        assertNull(t.page)
        t.answer(Answer.YES); t.again()
        id(l); flow.update(listOf(News.Break(now)))
        flow.goOn()
        settle()
        onStep("touch:temp_up")
        assertEquals(TestPage.CONFIRM, t.page)
        assertEquals("interrupted", answers("touch:temp_up")["why"])
    }

    @Test fun `drawing again and turning the screen send nothing and lose nothing`() {
        atTest()
        press()
        flow.shown(false); flow.shown(true)
        repeat(20) { flow.drawn(); flow.update() }
        assertEquals(TestPage.WATCHING, t.page)
        finish(220, 225)
        assertEquals(TestPage.ASKING, t.page)
        assertEquals(1, car.sent.size)
    }

    // UNDO

    @Test fun `UNDO is there if the engine allows it, for this test, and the signal moved`() {
        atTest()
        press()
        allowUndo()
        assertFalse("not before Finished", t.undoOffered)
        t.takeBack()
        finish(220, 225)
        assertTrue(t.undoOffered)
        allowUndo(tests[2])
        assertFalse("another test's", t.undoOffered)
        t.takeBack()
        allowUndo(null)
        assertFalse(t.undoOffered)
        t.takeBack()
        assertEquals(1, car.sent.size)
    }

    @Test fun `without a signal it is there once they said YES, and not if they did not`() {
        for ((answer, there) in listOf(Answer.YES to true, Answer.NO to false, Answer.NOT_SURE to false)) {
            if (flow.place == Place.Loading) atTest() else t.next()
            val step = t.visit!!.test
            press(step.key); finish(3, null, test = step.key); allowUndo(step.key)
            assertFalse(t.undoOffered)
            t.answer(answer)
            assertEquals(there, t.undoOffered)
        }
    }

    @Test fun `it names its test, is watched, and is said`() {
        atTest()
        press(); finish(220, 225); allowUndo()
        t.answer(Answer.YES)
        t.takeBack(); t.takeBack()
        assertEquals(listOf("press temp_up", "undo temp_up"), car.sent.map { it.first })
        assertEquals(cur to l, car.sent[1].second.let { it.section to it.id })
        assertEquals(TestPage.UNDOING, t.page)
        accepted(undo = true)
        allowUndo(null)
        assertEquals(TestPage.UNDO_WATCHING, t.page)
        assertEquals("true", answers("touch:temp_up")["undo"])
        finish(225, 220, undo = true)
        assertEquals(TestPage.UNDONE, t.page)
        assertTrue("Undone: 225 -> 220" in text())
        assertEquals("true", answers("touch:temp_up")["undoMoved"])
        assertEquals("YES", answers("touch:temp_up")["answer"])
        t.takeBack(); t.again()
        assertEquals(TestPage.UNDONE, t.page)
        t.next()
        onStep("touch:temp_down")
    }

    @Test fun `undone before the answer, it is asked about the press`() {
        atTest()
        press(); finish(220, 225); allowUndo()
        t.takeBack(); accepted(undo = true); allowUndo(null)
        finish(225, 220, undo = true)
        assertEquals(TestPage.ASKING, t.page)
        assertTrue("Before you undid it: did the car really change?" in text())
        assertTrue("Undone: 225 -> 220" in text())
        assertFalse(Outcome.DONE == progress.outcome(cur, "touch:temp_up"))
        t.answer(Answer.YES)
        assertEquals(TestPage.RECORDED, t.page)
        assertEquals(
            mapOf("sent" to "true", "before" to "220", "after" to "225", "moved" to "true", "answer" to "YES",
                "undo" to "true", "undoMoved" to "true", "id" to "$l"),
            answers("touch:temp_up"),
        )
        assertFalse(t.undoOffered)
    }

    @Test fun `undone and then left without an answer, it is saved without one`() {
        atTest()
        press(); finish(220, 225); allowUndo()
        t.takeBack(); accepted(undo = true)
        flow.home()
        assertEquals(Outcome.DONE, progress.outcome(cur, "touch:temp_up"))
        assertEquals("true", answers("touch:temp_up")["undo"])
        finish(225, 220, undo = true)
        assertEquals("true", answers("touch:temp_up")["undoMoved"])
        assertFalse("answer" in answers("touch:temp_up"))
    }

    @Test fun `left before the undo was accepted`() {
        atTest()
        press(); finish(220, 225); allowUndo()
        t.takeBack()
        flow.home()
        assertEquals("not answered", answers("touch:temp_up")["why"])
        accepted(undo = true)
        assertEquals(Outcome.DONE, progress.outcome(cur, "touch:temp_up"))
        said(TouchEvent.NotSent(test, true, no))
        assertFalse("undo" in answers("touch:temp_up"))
        assertEquals("true", answers("touch:temp_up")["sent"])
    }

    @Test fun `an undo that is refused, or not sent, changes nothing that was saved`() {
        atTest()
        press(); finish(220, 225); allowUndo()
        t.answer(Answer.YES)
        val saved = answers("touch:temp_up")
        t.takeBack()
        said(TouchEvent.Refused(test, true, Refusal.MOVING, no))
        assertEquals(TestPage.RECORDED, t.page)
        assertTrue(Words.refusal(Refusal.MOVING) in text())
        later(2_000)
        t.takeBack(); accepted(undo = true)
        assertEquals("true", answers("touch:temp_up")["undo"])
        said(TouchEvent.NotSent(test, true, no))
        assertEquals(TestPage.RECORDED, t.page)
        assertTrue("It was not sent." in text())
        assertEquals(saved, answers("touch:temp_up"))
    }

    @Test fun `an undo that has to be confirmed again goes back to its page`() {
        atTest()
        press(); finish(220, 225); allowUndo()
        t.takeBack()
        said(TouchEvent.Refused(test, true, Refusal.NOT_CONFIRMED, no))
        assertEquals(TestPage.CONFIRM, t.page)
        t.skipAll()
        assertEquals(TestPage.CONFIRM, t.page)
        confirmed()
        assertEquals(TestPage.ASKING, t.page)
        assertTrue(t.undoOffered)
        t.takeBack()
        said(TouchEvent.Refused(test, true, Refusal.NOT_CONFIRMED, no))
        assertTrue(flow.back())
        assertEquals("or back without it", TestPage.ASKING, t.page)
        later(2_000)
        t.takeBack()
        said(TouchEvent.Refused(test, true, Refusal.NOT_CONFIRMED, no))
        allowUndo(null)
        assertEquals("there is nothing to confirm for", TestPage.ASKING, t.page)
    }

    @Test fun `an undo that was not watched or was cut`() {
        atTest()
        press(); finish(220, 225); allowUndo(); t.answer(Answer.YES)
        t.takeBack(); accepted(undo = true); allowUndo(null)
        finish(225, null, undo = true, cut = true)
        assertEquals(TestPage.UNDONE, t.page)
        assertTrue("Undone, but the car's data was interrupted." in text())
        assertFalse("undoMoved" in answers("touch:temp_up"))
        t.next()
        press(tests[1]); finish(225, 220, test = tests[1]); allowUndo(tests[1])
        t.takeBack(); accepted(tests[1], undo = true); allowUndo(null)
        said(TouchEvent.NotWatched(step(tests[1]), true, false, no))
        assertEquals("it is still asked", TestPage.ASKING, t.page)
        assertTrue("the car's answer was not seen" in text())
        t.answer(Answer.YES)
        assertEquals(TestPage.STOP, t.page)
        assertEquals("true", answers("touch:temp_down")["undo"])
    }

    // The stop

    @Test fun `with a stop it is still asked, and then the tests end`() {
        for ((reason, words) in listOf(
            StopReason.POWER to "The climate control went on or off.", StopReason.DEFROST to "A defroster went on or off.",
            StopReason.AUTO to "AUTO went on or off.", StopReason.WRONG_WAY to "The car changed in the wrong direction.",
        )) assertEquals(words, Words.stopped(reason.name))
        atTest()
        press()
        car.state = car.state!!.copy(stopped = true); allowUndo()
        finish(220, 215, StopReason.WRONG_WAY)
        assertEquals("stopped", answers("touch:fan_up")["why"])
        assertEquals(TestPage.ASKING, t.page)
        t.answer(Answer.YES)
        assertEquals(TestPage.STOP, t.page)
        assertTrue("The car changed in the wrong direction." in text())
        assertTrue("Tests end for this run. Use the car's own controls." in text())
        assertEquals("WRONG_WAY", answers("touch:temp_up")["stop"])
        assertTrue(t.undoOffered)
        t.send(); t.again(); t.skip()
        assertEquals(TestPage.STOP, t.page)
        t.takeBack(); accepted(undo = true); allowUndo(null)
        finish(215, 220, undo = true)
        assertEquals(TestPage.UNDONE, t.page)
        t.next()
        assertEquals("why they end is said after it", TestPage.STOP, t.page)
        assertFalse(t.undoOffered)
        t.takeBack()
        t.next()
        assertEquals(Place.Finished(cur), flow.place)
        assertEquals(listOf("press temp_up", "undo temp_up"), car.sent.map { it.first })
    }

    @Test fun `an undo that stops the tests says so after it`() {
        atTest()
        press(); finish(220, 225); allowUndo(); t.answer(Answer.YES)
        t.takeBack(); accepted(undo = true); allowUndo(null)
        finish(225, 230, StopReason.WRONG_WAY, undo = true)
        assertEquals(TestPage.UNDONE, t.page)
        t.next()
        assertEquals(TestPage.STOP, t.page)
        assertTrue("wrong direction" in text())
        t.send(); t.again()
        assertEquals(TestPage.STOP, t.page)
        assertFalse("it was the undo", "stop" in answers("touch:temp_up"))
        assertEquals("WRONG_WAY", answers("tests")["stopped"])
    }

    @Test fun `on the stop page UNDO is there also without a signal, unless the engine says no`() {
        atTest()
        press(); allowUndo()
        finish(220, null, StopReason.DEFROST)
        assertFalse(t.undoOffered)
        t.answer(Answer.NO)
        assertEquals(TestPage.STOP, t.page)
        assertTrue(t.undoOffered)
        allowUndo(null)
        assertFalse(t.undoOffered)
    }

    @Test fun `a stopped run stays so after HOME and RESUME`() {
        atTest()
        press(); finish(220, 215, StopReason.WRONG_WAY)
        flow.home()
        assertNull(flow.resumable())
        flow.open(cur); flow.lookThrough(); repeat(33) { flow.next() }
        flow.redo(); flow.proceed()
        onStep("touch:temp_down")
        assertEquals(TestPage.STOP, t.page)
        assertEquals(listOf(cur), car.kept)
        t.send(); t.begin(); t.again(); t.skip(); t.confirm()
        assertEquals(TestPage.STOP, t.page)
        assertFalse(t.undoOffered)
        assertEquals(1, car.sent.size)
    }

    @Test fun `and in another process`() {
        atTest()
        press(); finish(220, 215, StopReason.WRONG_WAY)
        val next = another()
        next.flow.open(cur)
        next.flow.allAgain(); next.flow.proceed()
        assertEquals("the engine is told", listOf(cur), next.car.kept)
        next.skipSteps()
        assertEquals(TestPage.STOP, next.t.page)
        assertTrue("wrong direction" in next.text())
    }

    @Test fun `a run that the engine says is stopped is so, whatever is saved`() {
        atTest()
        car.state = car.state!!.copy(stopped = true)
        later(100)
        assertEquals(TestPage.STOP, t.page)
        assertEquals("stopped", answers("tests")["stopped"])
        flow.home()
        car.state = car.state!!.copy(stopped = false)
        assertTrue(t.stopped(cur))
    }

    @Test fun `on a stopped run a test that was done shows what was saved and cannot be done again`() {
        atTest()
        press(); finish(220, 225); t.answer(Answer.YES); t.next()
        press(tests[1]); finish(225, 230, StopReason.WRONG_WAY, test = tests[1]); t.answer(Answer.NO)
        flow.home()
        flow.open(cur); flow.lookThrough(); repeat(32) { flow.next() }
        flow.redo(); flow.proceed()
        onStep("touch:temp_up")
        assertEquals("asked for again, but stopped", TestPage.STOP, t.page)
        t.again(); t.send()
        assertEquals(2, car.sent.size)
        assertEquals("YES", answers("touch:temp_up")["answer"])
    }

    @Test fun `a stop erases no answers of an earlier round`() {
        atTest()
        press(); finish(220, 225); t.answer(Answer.YES); t.next(); t.next()
        t.skip(); t.skip(); t.skip(); t.skip(); t.skip()
        assertEquals(Place.Finished(cur), flow.place)
        flow.back(); flow.open(cur); flow.allAgain(); flow.proceed()
        skipSteps()
        t.begin(); confirmed()
        assertTrue("it has answers", t.keptAnswers)
        t.skip()
        onStep("touch:temp_up")
        t.next()
        onStep("touch:temp_down")
        press(tests[1]); finish(225, 230, StopReason.WRONG_WAY, test = tests[1])
        assertEquals("YES", answers("touch:temp_up")["answer"])
        assertEquals("stopped", answers("touch:fan_up")["why"])
        t.answer(Answer.YES); t.next()
        assertEquals(Place.Finished(cur), flow.place)
        assertNull("and the run ends", flow.resumable())
    }

    // Two that did nothing

    @Test fun `two in a row with no signal and NO offer to stop`() {
        atTest()
        press(); finish(220, null); t.answer(Answer.NO)
        assertEquals(TestPage.RECORDED, t.page)
        t.next()
        press(tests[1]); finish(220, null, test = tests[1]); t.answer(Answer.NO)
        assertEquals(TestPage.OFFER_STOP, t.page)
        assertTrue("The car does not seem to take these presses." in text())
        t.next(); t.send(); t.again()
        assertEquals(TestPage.OFFER_STOP, t.page)
        t.stopTests()
        assertEquals(Place.Finished(cur), flow.place)
        assertTrue("tests ANSWER stop" in said)
        assertEquals("no effect", answers("touch:fan_up")["why"])
        assertEquals("NO", answers("touch:temp_down")["answer"])
        assertFalse("it is no stop of the engine's", t.stopped(cur))
    }

    @Test fun `or go on, and a YES or a signal starts the count again`() {
        atTest()
        press(); finish(220, null); t.answer(Answer.NO); t.next()
        press(tests[1]); finish(220, null, test = tests[1]); t.answer(Answer.NO)
        t.goOn()
        assertEquals(TestPage.RECORDED, t.page)
        assertTrue("tests ANSWER go on" in said)
        t.next()
        press(tests[2]); finish(3, 4, test = tests[2]); t.answer(Answer.NO)
        assertEquals(TestPage.RECORDED, t.page)
        t.next()
        press(tests[3]); finish(4, null, test = tests[3]); t.answer(Answer.NO)
        assertEquals(TestPage.RECORDED, t.page)
    }

    // The lockout

    @Test fun `while a press may be held there is nothing but the lockout page`() {
        atTest()
        press()
        car.state = car.state!!.copy(open = true, touching = false); allowUndo()
        finish(220, 225)
        assertEquals("open, and not watched any more", TestPage.LOCKOUT, t.page)
        assertTrue("trying to let it go" in text())
        t.askCycled()
        assertFalse("only while it is locked out", t.asksCycled)
        t.answer(Answer.YES); t.send(); t.takeBack(); t.next(); t.skip(); t.again()
        assertEquals(1, car.sent.size)
        car.state = car.state!!.copy(lockedOut = true)
        later(100)
        assertTrue(text(), "switch the car off and on before continuing" in text())
        assertFalse(t.undoOffered)
        t.askCycled()
        assertTrue("Did you switch the ignition off, and on again?" in text())
        t.cycled(false)
        assertFalse("cycled" in car.did)
        t.cycled(true)
        assertFalse("not without being asked", "cycled" in car.did)
        t.askCycled(); t.cycled(true)
        assertTrue("cycled" in car.did)
        car.state = car.state!!.copy(open = false, lockedOut = false)
        later(100)
        assertEquals("the question was not lost", TestPage.ASKING, t.page)
        assertFalse("but it is not undone by another press", t.undoOffered)
        t.takeBack()
        assertEquals(1, car.sent.size)
        t.answer(Answer.YES); t.next()
        assertEquals(TestPage.CONFIRM, t.page)
        assertTrue(car.confirmed.last().first.isEmpty())
    }

    @Test fun `also while the engine still watches, and while nothing is recorded`() {
        atTest()
        press()
        car.state = car.state!!.copy(touching = true, lockedOut = true, open = true)
        assertEquals(TestPage.LOCKOUT, t.page)
        car.state = car.state!!.copy(touching = false, section = null); later(Flow.SHOW_MS)
        assertEquals(TestPage.LOCKOUT, t.page)
        assertTrue(flow.back())
        onStep("touch:temp_up")
        flow.home()
        assertEquals(Place.Home, flow.place)
    }

    @Test fun `the question about the ignition is gone when the lockout is`() {
        atTest()
        car.state = car.state!!.copy(lockedOut = true); later(1)
        t.askCycled()
        assertTrue(t.asksCycled)
        car.state = car.state!!.copy(lockedOut = false); later(1)
        assertFalse(t.asksCycled)
        assertEquals(TestPage.CONFIRM, t.page)
    }

    @Test fun `nor is it carried to another screen`() {
        atTest()
        car.state = car.state!!.copy(lockedOut = true); later(1)
        t.askCycled()
        val drawn = flow.drawn()
        flow.home()
        car.state = car.state!!.copy(lockedOut = true); later(1)
        assertFalse(t.asksCycled)
        flow.tap("YES", drawn, same = true) { t.cycled(true) }
        t.cycled(true)
        assertFalse("cycled" in car.did)
        t.askCycled(); t.cycled(true)
        assertTrue("cycled" in car.did)
    }

    // Going through them

    @Test fun `done before, with NEXT and DO IT AGAIN, and the old answers stay until there are new ones`() {
        atTest()
        press(); finish(220, 225); t.answer(Answer.YES); t.next()
        assertTrue(flow.back())
        onStep("touch:temp_up")
        assertEquals(TestPage.DONE_BEFORE, t.page)
        t.send()
        assertEquals(1, car.sent.size)
        t.again()
        assertEquals("no press by that", 1, car.sent.size)
        assertEquals(TestPage.TEST, t.page)
        assertTrue(t.keptAnswers)
        later(2_000)
        press(); finish(225, null)
        assertEquals("YES", answers("touch:temp_up")["answer"])
        flow.home()
        assertEquals("YES", answers("touch:temp_up")["answer"])
        resume()
        assertTrue(flow.back())
        assertEquals(TestPage.DONE_BEFORE, t.page)
        t.again(); confirmed(); press(); finish(225, null); t.answer(Answer.NO)
        assertEquals("NO", answers("touch:temp_up")["answer"])
        assertEquals("false", answers("touch:temp_up")["moved"])
    }

    @Test fun `PRESS IT ONCE MORE asks for a new tap`() {
        atTest()
        press(); finish(220, 225); allowUndo(); t.answer(Answer.YES)
        t.again()
        assertEquals(TestPage.TEST, t.page)
        assertFalse("the one of the press before", t.undoOffered)
        assertEquals(1, car.sent.size)
        later(2_000)
        press(); finish(225, 230); t.answer(Answer.YES)
        assertEquals("230", answers("touch:temp_up")["after"])
    }

    @Test fun `SKIP skips one, and BACK goes back`() {
        atTest()
        t.skip()
        onStep("touch:temp_down")
        assertEquals("skipped", answers("touch:temp_up")["why"])
        assertTrue(flow.back())
        onStep("touch:temp_up")
        assertEquals(TestPage.TEST, t.page)
        assertTrue(flow.back())
        onStep("body:rev")
    }

    @Test fun `SKIP ALL erases nothing that was answered`() {
        atTest()
        press(); finish(220, 225); t.answer(Answer.YES); t.next()
        flow.update(listOf(News.Break(now))); settle()
        t.skipAll()
        assertEquals(Outcome.DONE, progress.outcome(cur, "touch:temp_up"))
        assertEquals("skipped all", answers("touch:temp_down")["why"])
    }

    @Test fun `a run that is resumed without tests and has nothing else left ends`() {
        atTest()
        flow.home()
        chosen(strange)
        flow.open(cur); flow.proceed()
        assertTrue(flow.place is Place.Again)
        id(null)
        flow.back(); flow.home()
        flow.open(cur); flow.carryOn(); flow.sure()
        assertTrue("${flow.place}", flow.place is Place.NoId)
    }

    @Test fun `what is said is recorded, page by page, under its own step`() {
        atTests()
        t.begin(); confirmed()
        press(); finish(220, 225); t.answer(Answer.YES); t.next()
        val mine = said.filter { it.startsWith("touch:temp_up ") }
        assertEquals("touch:temp_up START Temperature up", mine.first())
        assertEquals(1, mine.count { "never been tried" in it })
        assertEquals(1, mine.count { "PROMPT Temperature up, one press. Signal 27: 220 -> 225 Did the car really change?" in it })
        assertEquals("touch:temp_up END DONE", mine.last())
        assertTrue(said.indexOf("touch:temp_up END DONE") < said.indexOf("touch:temp_down START Temperature down"))
    }

    // A kill

    @Test fun `killed in the watch counts as a stop, and the test as sent`() {
        atTest()
        press()
        val next = another()
        next.resume()
        assertEquals("killed in the watch", next.answers("tests")["stopped"])
        assertFalse("watching" in next.answers("tests"))
        assertEquals(listOf(cur), next.car.kept)
        assertEquals("true", next.answers("touch:temp_up")["sent"])
        assertEquals("killed in the watch", next.answers("touch:temp_up")["why"])
        assertEquals("stopped", next.answers("touch:fan_up")["why"])
        assertEquals(TestPage.DONE_BEFORE, next.t.page)
        for (page in listOf(TestPage.DONE_BEFORE, TestPage.STOP)) {
            assertEquals(page, next.t.page)
            assertTrue(next.text(), "The app was closed while a press was being watched" in next.text())
            assertTrue(Words.TESTS_END in next.text())
            next.t.send(); next.t.again(); next.t.begin(); next.t.skip()
            assertEquals(page, next.t.page)
            assertEquals(0, next.car.sent.size)
            next.t.next()
        }
        assertEquals(Place.Finished(cur), next.flow.place)
    }

    @Test fun `killed right after the tap, before anything was said, it counts as sent`() {
        atTest()
        t.send()
        val next = another()
        next.resume()
        assertEquals("killed in the watch", next.answers("tests")["stopped"])
        assertEquals("true", next.answers("touch:temp_up")["sent"])
        assertEquals(listOf(cur), next.car.kept)
    }

    @Test fun `but not after a refusal, nor after a tap that was given up, nor one that was not sent`() {
        atTest()
        t.send(); said(TouchEvent.Refused(test, false, Refusal.MOVING, no))
        another().let { it.resume(); assertFalse(it.t.stopped(cur)) }
        later(2_000)
        t.send(); later(TouchFlow.NO_ANSWER_MS)
        another().let { it.resume(); assertFalse(it.t.stopped(cur)) }
        later(2_000)
        t.send(); accepted(); said(TouchEvent.NotSent(test, false, no))
        another().let { it.resume(); assertFalse(it.t.stopped(cur)); onStepOf(it, "touch:temp_up") }
    }

    @Test fun `killed at the question is no stop, and the test is still to be done`() {
        atTest()
        press(); finish(220, 225)
        val next = another()
        next.resume()
        onStepOf(next, "touch:temp_up")
        assertEquals(TestPage.INTRO, next.t.page)
        assertFalse(next.t.stopped(cur))
        assertEquals("not answered", next.answers("touch:temp_up")["why"])
    }

    @Test fun `killed in the watch of one that had answers, they stay`() {
        atTest()
        press(); finish(220, 225); t.answer(Answer.YES)
        t.again(); later(2_000)
        press()
        val next = another()
        next.resume()
        assertEquals("YES", next.answers("touch:temp_up")["answer"])
        assertEquals("killed in the watch", next.answers("tests")["stopped"])
    }

    @Test fun `a resume while the watch still goes on is no kill`() {
        atTest()
        press()
        flow.home()
        resume()
        assertFalse(t.stopped(cur))
        finish(220, 225)
        assertFalse(t.stopped(cur))
        assertFalse("watching" in answers("tests"))
    }

    @Test fun `a start that fails in between leaves the run's pages alone`() {
        atTest()
        flow.home()
        car.outcome = StartOutcome.NO_ENGINE
        flow.resume(cur); flow.resumeNow()
        assertEquals(Place.Home, flow.place)
        assertNull(t.visit)
        assertNull(t.page)
    }
}
