package com.chrisuthe.carsurvey.flow

import com.chrisuthe.carsurvey.StartOutcome
import com.chrisuthe.carsurvey.core.Answer
import com.chrisuthe.carsurvey.core.Confirm
import com.chrisuthe.carsurvey.core.GateResult
import com.chrisuthe.carsurvey.core.LiveSignal
import com.chrisuthe.carsurvey.core.Outcome
import com.chrisuthe.carsurvey.core.PressStatus
import com.chrisuthe.carsurvey.core.Refusal
import com.chrisuthe.carsurvey.core.SectionId
import com.chrisuthe.carsurvey.core.SendGate
import com.chrisuthe.carsurvey.core.StopReason
import com.chrisuthe.carsurvey.core.TouchEvent
import com.chrisuthe.carsurvey.core.TouchWatch
import com.chrisuthe.carsurvey.core.VehicleState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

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

    @Test fun `a resume at another id goes through the start, and is asked there`() {
        atTest()
        flow.home()
        chosen(strange)
        flow.resume(cur); flow.resumeNow()
        assertEquals(cur, start().section)
        assertNull(t.visit)
        flow.proceed()
        assertTrue("and is asked there", flow.place is Place.Again)
        assertNull(t.visit)
        assertEquals(0, car.sent.size)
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
        assertTrue(text(), "Wait two seconds, then tap again." in text())
        assertEquals("touch:temp_up TAP SEND (refused: too soon)", said.last())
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

    @Test fun `the right car that is not saved yet, SEND is refused and says why, and goes once it is saved`() {
        atHome(l, Flow.OTHER_CAR)
        val vehicle = VehicleState().apply { onConnected(); onValue(7, 1000, intArrayOf(l)) }
        val gate = SendGate(vehicle) { progress.profileKey }
        gate.confirm(Confirm.entries.toSet(), now)
        val idle = PressStatus(open = false, lockedOut = false, stopped = false, undoAllowed = null, lastPressAtMs = null)
        slow = true
        flow.more(); flow.changeCar(); flow.chooseCar("cts-bnr"); flow.back()
        flow.open(cur); flow.proceed(); settle()
        skipSteps(); settle()
        t.begin(); confirmed()
        t.send()
        assertEquals("press temp_up", car.sent.single().first)
        val result = gate.press(test, idle, now)
        assertEquals(GateResult.Refused(Refusal.WRONG_CAR), result)
        said(TouchEvent.Refused(test, false, (result as GateResult.Refused).why, no))
        assertEquals(TestPage.TEST, t.page)
        assertTrue(text(), text().lines().contains(Words.refusal(Refusal.WRONG_CAR)))
        assertTrue("touch:temp_up SIGNAL refused: WRONG_CAR" in said)
        assertTrue("still confirmed", car.confirmed.none { it.first.isEmpty() })
        slow = false
        while (queue.isNotEmpty()) queue.removeFirst().run()
        assertNull("nothing was sent", answers(tests[0])["sent"])
        assertNull("nothing is watched", answers("tests")["watching"])
        later(2_000)
        t.send()
        assertEquals(2, car.sent.size)
        assertTrue(gate.press(test, idle, now) is GateResult.Allowed)
        accepted()
        assertEquals(TestPage.WATCHING, t.page)
        assertFalse(text(), Words.refusal(Refusal.WRONG_CAR) in text())
    }

    @Test fun `an UNDO that is refused for the car says so, and stays offered`() {
        atTest()
        press(); finish(220, 225); allowUndo(); t.answer(Answer.YES)
        later(2_000)
        t.takeBack()
        said(TouchEvent.Refused(test, true, Refusal.WRONG_CAR, no))
        assertEquals(TestPage.RECORDED, t.page)
        assertTrue(text(), "The undo was not sent. " + Words.refusal(Refusal.WRONG_CAR) in text())
        assertTrue("touch:temp_up SIGNAL undo refused: WRONG_CAR" in said)
        assertTrue(t.undoOffered)
        assertNull(answers(tests[0])["undo"])
        assertNull(answers("tests")["watching"])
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

    @Test fun `a finger that was on it when the page changed`() {
        atTest()
        val drawn = flow.drawn()
        flow.update(listOf(News.Break(now)))
        assertFalse(drawn == flow.drawn())
        t.notTaken("SEND", Finger.No.PAGE_CHANGED, drawn)
        assertEquals("touch:temp_up TAP SEND (refused: the page changed)", said.last())
        assertFalse("there is nothing to tap: " + text(), "Tap again" in text())
        assertEquals(0, car.sent.size)
        settle()
        assertFalse(text(), "Tap again" in text())
        confirmed()
        assertFalse("nor later: " + text(), "Tap again" in text())
        t.notTaken("SEND", Finger.No.PAGE_CHANGED, drawn)
        assertTrue(text(), Finger.No.PAGE_CHANGED.text in text())
        t.skip()
        onStep("touch:temp_down")
        t.notTaken("SEND", Finger.No.PAGE_CHANGED, drawn)
        assertEquals("under the one that the finger was on", "touch:temp_up TAP SEND (refused: the page changed)", said.last())
        assertFalse("and not on another test's page", Finger.No.PAGE_CHANGED.text in text())
    }

    @Test fun `it is told to tap again only where there is something to tap`() {
        atTest()
        later(Flow.SHOW_MS)
        val test = flow.drawn()
        val fine = car.state!!
        for (other in listOf(fine.copy(lockedOut = true), fine.copy(open = true), fine.copy(stopped = true), fine.copy(touching = true),
            fine.copy(section = null), fine.copy(connected = false, id = null))) {
            car.state = other
            t.notTaken("SEND", Finger.No.PAGE_CHANGED, test)
            if (other.section != null) assertEquals("touch:temp_up TAP SEND (refused: the page changed)", said.last())
            assertFalse("${t.page}: " + text(), "Tap again" in text())
            car.state = fine
            assertFalse("nor when it is back: " + text(), "Tap again" in text())
        }
        press(); finish(220, 225); allowUndo()
        val question = flow.drawn()
        t.notTaken("UNDO", Finger.No.SLIPPED, question)
        assertTrue(text(), Finger.No.SLIPPED.text in text())
        allowUndo(null)
        assertFalse("UNDO is gone: " + text(), "Tap again" in text())
        t.notTaken("UNDO", Finger.No.PAGE_CHANGED, question)
        assertFalse(text(), "Tap again" in text())
        allowUndo()
        car.state = car.state!!.copy(lockedOut = true)
        t.notTaken("UNDO", Finger.No.PAGE_CHANGED, question)
        assertEquals(TestPage.LOCKOUT, t.page)
        assertFalse(text(), "Tap again" in text())
        car.state = car.state!!.copy(lockedOut = false)
        t.answer(Answer.YES)
        t.notTaken("UNDO", Finger.No.PAGE_CHANGED, question)
        assertTrue("there it is: " + text(), Finger.No.PAGE_CHANGED.text in text())
    }

    @Test fun `a second tap that finds the page changed by the first one is not told to tap again`() {
        atTest()
        val drawn = flow.drawn()
        t.send()
        for (step in 0..1) {
            t.notTaken("SEND", Finger.No.PAGE_CHANGED, drawn)
            assertEquals("touch:temp_up TAP SEND (refused: the page changed)", said.last())
            assertFalse(text(), "Tap again" in text())
            accepted()
        }
        finish(220, 225)
        assertFalse(text(), "Tap again" in text())
        t.notTaken("SEND", Finger.No.PAGE_CHANGED, drawn)
        assertFalse("there is no SEND: " + text(), "Tap again" in text())
        assertEquals(1, car.sent.size)
    }

    // Whether it arrived

    @Test fun `a press that may not have arrived is asked about, with a line before it`() {
        atTest()
        press(); finish(220, 225, failed = true)
        assertEquals(TestPage.ASKING, t.page)
        assertTrue(text(), text().indexOf("The press may not have arrived.") in 0 until text().indexOf("Did the car really change?"))
        assertEquals("true", answers("touch:temp_up")["sendFailed"])
        t.answer(Answer.NO)
        assertTrue(text(), "The press may not have arrived." in text())
        assertEquals("true", answers("touch:temp_up")["sendFailed"])
        assertEquals("true", answers("touch:temp_up")["sent"])
        t.next()
        press(tests[1]); finish(225, 230, test = tests[1])
        assertFalse(text(), "may not have arrived" in text())
        assertFalse("sendFailed" in answers("touch:temp_down"))
    }

    @Test fun `it does not count in the dead streak, neither as one nor as the end of one`() {
        atTest()
        press(); finish(220, null); t.answer(Answer.NO); t.next()
        press(tests[1]); finish(220, null, test = tests[1], failed = true); t.answer(Answer.NO)
        assertEquals("not as one", TestPage.RECORDED, t.page)
        t.next()
        press(tests[2]); finish(3, 4, test = tests[2], failed = true); t.answer(Answer.YES); t.next()
        press(tests[3]); finish(3, null, test = tests[3]); t.answer(Answer.NO)
        assertEquals("nor as the end of one", TestPage.OFFER_STOP, t.page)
    }

    @Test fun `what is shown of it later does not say more than is known`() {
        fun saved(vararg a: Pair<String, String>) = Words.saved(mapOf("sent" to "true") + a).first()
        assertEquals("The button was pressed once", saved())
        assertEquals("The button was pressed once", saved("why" to "not answered"))
        assertEquals("The press may not have arrived", saved("sendFailed" to "true"))
        for (why in listOf("interrupted", "killed in the watch", "not watched", "being watched", "interrupted, skipped")) {
            assertEquals("The button may have been pressed once", saved("why" to why))
        }
        assertEquals(listOf("It was undone"), Words.saved(mapOf("undo" to "true")))
        assertEquals(listOf("The undo may have been sent"), Words.saved(mapOf("undo" to "true", "undoMaybe" to "true")))
        for (reason in listOf("killed in the watch", "not watched")) {
            assertTrue(Words.stopped(reason), Words.stopped(reason).endsWith("The button may have been pressed once."))
        }
        for (reason in listOf("killed in the undo", "undo not watched")) {
            assertTrue(Words.stopped(reason), Words.stopped(reason).endsWith("The undo may have been sent."))
        }
    }

    @Test fun `an undo that may not have arrived is not called undone`() {
        atTest()
        press(); finish(220, 225); allowUndo(); t.answer(Answer.YES)
        t.takeBack(); accepted(undo = true); allowUndo(null)
        assertEquals("not known yet", "true", answers("touch:temp_up")["undoMaybe"])
        finish(225, null, undo = true, failed = true)
        assertTrue(text(), "The undo may not have arrived." in text())
        assertFalse(text(), "Undone" in text() || "The undo was pressed" in text())
        assertEquals("true", answers("touch:temp_up")["undoMaybe"])
        assertFalse("the press did", "sendFailed" in answers("touch:temp_up"))
        t.again()
        t.next()
        press(tests[1]); finish(225, 220, test = tests[1]); allowUndo(tests[1]); t.answer(Answer.YES)
        t.takeBack(); accepted(tests[1], undo = true); allowUndo(null)
        finish(220, 225, test = tests[1], undo = true)
        assertTrue(text(), "Undone: 220 -> 225" in text())
        assertFalse("undoMaybe" in answers("touch:temp_down"))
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
        assertEquals("none of the six is done", 0, flow.count(cur).testsDone)
    }

    @Test fun `what was not watched ends the tests`() {
        atTest()
        t.send(); accepted()
        car.state = car.state!!.copy(touching = false, stopped = true)
        later(100)
        assertEquals("until it is told", TestPage.WATCHING, t.page)
        said(TouchEvent.NotWatched(test, false, false, no))
        assertEquals(TestPage.STOP, t.page)
        assertTrue(text(), "The car's answer was not seen. The button may have been pressed once." in text())
        assertFalse(text(), "It was sent" in text())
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
        assertEquals("that it has ended was never shown", cur, flow.resumable())
        flow.open(cur); flow.proceed()
        assertEquals(TestPage.STOP, t.page)
        assertTrue(text(), "The signal of a defroster changed." in text())
        t.next()
        assertEquals(Place.Finished(cur), flow.place)
        assertNull("now it was: nothing left to do", flow.resumable())
        flow.back(); flow.open(cur)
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
        assertTrue("The car's data was interrupted, so this one does not count. The button may have been pressed once." in text())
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
        val without = answers("touch:temp_up")
        accepted(undo = true)
        assertEquals(Outcome.DONE, progress.outcome(cur, "touch:temp_up"))
        said(TouchEvent.NotSent(test, true, no))
        assertEquals("as it would have been without the undo", without, answers("touch:temp_up"))
        assertEquals(Outcome.SKIPPED, progress.outcome(cur, "touch:temp_up"))
        assertEquals(cur, flow.resumable())
        resume()
        onStep("touch:temp_up")
    }

    @Test fun `the same if it was accepted before they left`() {
        atTest()
        press(); finish(220, 225); allowUndo()
        val without = answers("touch:temp_up")
        t.takeBack(); accepted(undo = true)
        flow.home()
        assertEquals(Outcome.DONE, progress.outcome(cur, "touch:temp_up"))
        said(TouchEvent.NotSent(test, true, no))
        assertEquals(without, answers("touch:temp_up"))
        assertEquals(Outcome.SKIPPED, progress.outcome(cur, "touch:temp_up"))
    }

    @Test fun `an undo that is refused, or not sent, changes nothing that was saved`() {
        atTest()
        press(); finish(220, 225); allowUndo()
        t.answer(Answer.YES)
        val saved = answers("touch:temp_up")
        t.takeBack()
        said(TouchEvent.Refused(test, true, Refusal.MOVING, no))
        assertEquals(TestPage.RECORDED, t.page)
        assertTrue(text(), "The undo was not sent. " + Words.refusal(Refusal.MOVING) in text())
        later(2_000)
        t.takeBack(); accepted(undo = true)
        assertEquals("true", answers("touch:temp_up")["undo"])
        said(TouchEvent.NotSent(test, true, no))
        assertEquals(TestPage.RECORDED, t.page)
        assertTrue(text(), "The undo was not sent." in text())
        assertFalse(text(), "It was not sent." in text())
        assertEquals(saved, answers("touch:temp_up"))
    }

    @Test fun `no sentence after an undo reads as one about the press`() {
        atTest()
        press(); finish(220, 225); allowUndo()
        for (why in Refusal.entries - Refusal.NOT_CONFIRMED) {
            later(2_000)
            t.takeBack()
            said(TouchEvent.Refused(test, true, why, no))
            assertTrue(text(), text().contains("The undo was not sent. "))
            assertFalse(text(), "This button cannot be pressed" in text())
            assertFalse(text(), "This test is not for" in text())
        }
        later(2_000)
        t.takeBack()
        later(TouchFlow.NO_ANSWER_MS)
        assertTrue("given up: " + text(), "The undo was not sent." in text() && "It was not sent." !in text())
        t.answer(Answer.YES)
        later(2_000)
        t.takeBack()
        said(TouchEvent.Refused(test, true, Refusal.NOT_CONFIRMED, no))
        assertEquals(TestPage.CONFIRM, t.page)
        assertTrue(text(), "The undo was not sent. " + Words.refusal(Refusal.NOT_CONFIRMED) in text())
    }

    /** What none of the pages after an undo may say, if the press was answered YES and arrived. */
    private fun nothingOfThePress(where: String, text: String) {
        for (wrong in listOf(
            "It was not sent", "The button may have been pressed", "The press may not have arrived", "a press was being watched",
            "The car's answer was not seen", "this one does not count", "This test is not for", "cannot be pressed",
        )) assertFalse("$where: $text", wrong in text)
    }

    @Test fun `nor does any page that follows one, however it ends`() {
        val notSeen = "The car's answer to the undo was not seen. The undo may have been sent."
        val ends = listOf<Pair<String, TouchRig.() -> Unit>>(
            "finished" to { finish(225, 220, undo = true) },
            "nothing" to { finish(225, null, undo = true) },
            "no signal" to { finish(null, null, undo = true) },
            "failed" to { finish(225, null, undo = true, failed = true) },
            "cut" to { finish(225, null, undo = true, cut = true) },
            "cut with a stop" to { finish(225, 230, StopReason.WRONG_WAY, undo = true, cut = true) },
            "stop" to { finish(225, 230, StopReason.WRONG_WAY, undo = true) },
            "power" to { finish(225, 220, StopReason.POWER, undo = true) },
            "not sent" to { said(TouchEvent.NotSent(test, true, no)) },
            "not watched" to { said(TouchEvent.NotWatched(test, true, false, no)) },
            "failed and not watched" to { said(TouchEvent.NotWatched(test, true, true, no)) },
        )
        atTests()
        flow.home()
        for ((name, end) in ends) for (answered in listOf(true, false)) {
            val rig = another()
            rig.resume(); rig.t.begin(); rig.confirmed()
            rig.press(); rig.finish(220, 225); rig.allowUndo()
            if (answered) rig.t.answer(Answer.YES)
            rig.later(2_000)
            rig.t.takeBack()
            nothingOfThePress("$name, undoing", rig.text())
            rig.accepted(undo = true); rig.allowUndo(null)
            nothingOfThePress("$name, watching", rig.text())
            rig.end()
            nothingOfThePress(name, rig.text())
            if (!answered) { rig.t.answer(Answer.YES); nothingOfThePress("$name, answered", rig.text()) }
            if (rig.t.page == TestPage.UNDONE) { rig.t.next(); nothingOfThePress("$name, after it", rig.text()) }
            if ("not watched" in name) {
                assertEquals(TestPage.STOP, rig.t.page)
                assertTrue(rig.text(), notSeen in rig.text())
                assertEquals("undo not watched", rig.answers("tests")["stopped"])
            }
        }
    }

    @Test fun `nor after a kill in one`() {
        val words = "The app was closed while an undo was being watched, so the car's answer to it was not seen. The undo may have been sent."
        atTests()
        flow.home()
        for (answered in listOf(true, false)) for (accepted in listOf(true, false)) {
            val rig = another()
            rig.resume(); rig.t.begin(); rig.confirmed()
            rig.press(); rig.finish(220, 225); rig.allowUndo()
            if (answered) rig.t.answer(Answer.YES)
            rig.later(2_000)
            rig.t.takeBack()
            if (accepted) rig.accepted(undo = true)
            val next = rig.another()
            next.resume()
            assertEquals("killed in the undo", next.answers("tests")["stopped"])
            for (i in 0..1) {
                nothingOfThePress("killed, ${next.t.page}", next.text())
                assertTrue(next.text(), words in next.text())
                if (next.t.page != TestPage.STOP) next.t.next()
            }
            assertEquals(TestPage.STOP, next.t.page)
            val lines = Words.saved(next.flow.saved(cur, "touch:temp_up")!!.answers)
            assertEquals("The button was pressed once", lines.first())
            assertTrue("$lines", "The undo may have been sent" in lines)
        }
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
        assertTrue(text(), "The undo may have been sent, but the car's data was interrupted." in text())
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
            StopReason.POWER to "The signal of climate on and off changed.", StopReason.DEFROST to "The signal of a defroster changed.",
            StopReason.AUTO to "The signal of AUTO changed.", StopReason.WRONG_WAY to "The signal changed in the wrong direction.",
        )) assertEquals(words, Words.stopped(reason.name))
        atTest()
        press()
        car.state = car.state!!.copy(stopped = true); allowUndo()
        finish(220, 215, StopReason.WRONG_WAY)
        assertEquals("stopped", answers("touch:fan_up")["why"])
        assertEquals(TestPage.ASKING, t.page)
        t.answer(Answer.YES)
        assertEquals(TestPage.STOP, t.page)
        assertTrue("The signal changed in the wrong direction." in text())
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
        assertEquals("the stop page was not shown yet", cur, flow.resumable())
        resume()
        assertEquals(TestPage.STOP, t.page)
        flow.home()
        assertNull("once is enough", flow.resumable())
        flow.open(cur); flow.lookThrough(); repeat(33) { flow.next() }
        flow.redo(); flow.proceed()
        onStep("touch:temp_down")
        assertEquals(TestPage.STOP, t.page)
        assertEquals(listOf(cur, cur), car.kept)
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

    @Test fun `SKIP ALL in a later round finishes it, and the answers stay`() {
        atTest()
        press(); finish(220, 225); t.answer(Answer.YES); t.next()
        repeat(5) { t.skip() }
        flow.back(); flow.open(cur); flow.allAgain(); flow.proceed()
        skipSteps()
        assertEquals(TestPage.INTRO, t.page)
        t.skipAll()
        assertEquals(Place.Finished(cur), flow.place)
        assertEquals("YES", answers("touch:temp_up")["answer"])
        assertNull(flow.resumable())
        assertEquals(6, flow.count(cur).testsDone)
        flow.back(); flow.open(cur)
        assertEquals(Place.FinishedRun(cur), flow.place)
        flow.allAgain(); flow.proceed()
        assertEquals("a round after that has them all again", 0, flow.count(cur).testsDone)
        skipSteps()
        assertEquals(TestPage.INTRO, t.page)
    }

    @Test fun `so does STOP THE TESTS`() {
        atTest()
        for (i in 0..1) { press(tests[i]); finish(220, 225, test = tests[i]); t.answer(Answer.YES); t.next() }
        repeat(4) { t.skip() }
        flow.back(); flow.open(cur); flow.allAgain(); flow.proceed()
        skipSteps(); t.begin(); confirmed()
        t.next(); t.next()
        for (i in 2..3) { press(tests[i]); finish(3, null, test = tests[i]); t.answer(Answer.NO); if (i == 2) t.next() }
        t.stopTests()
        assertNull(flow.resumable())
        assertEquals("YES", answers("touch:temp_up")["answer"])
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

    @Test fun `the stop page counts as shown only while the app is on the screen`() {
        atTest()
        press()
        flow.shown(false)
        finish(220, 215, StopReason.WRONG_WAY, cut = true)
        later(100)
        assertEquals(TestPage.STOP, t.page)
        flow.home()
        assertEquals(cur, flow.resumable())
        flow.shown(true)
        resume()
        assertEquals(TestPage.STOP, t.page)
        flow.home()
        assertNull(flow.resumable())
    }

    @Test fun `a run killed in its last test shows the stop page before its end too`() {
        atTest()
        repeat(5) { t.skip() }
        onStep(tests[5])
        press(tests[5])
        val next = another()
        next.resume()
        assertEquals(TestPage.STOP, next.t.page)
        next.t.next()
        assertEquals(Place.Finished(cur), next.flow.place)
        assertNull(next.flow.resumable())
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

    @Test fun `while the app cannot reach the car the lockout page does not say that it tries`() {
        atTest()
        press()
        val untrue = "The app is trying to let it go."
        val cannot = "A button press may not have been let go, and the app can't reach the car now. Use the car's own controls. " +
            "If a button seems held, switch the car off and on."
        val fine = car.state!!.copy(open = true, touching = false)
        for (there in listOf(fine.copy(connected = false, id = null), fine.copy(id = null), fine.copy(id = h))) {
            car.state = there
            assertEquals(TestPage.LOCKOUT, t.page)
            assertTrue(text(), cannot in text())
            assertFalse(text(), untrue in text())
            later(1)
            assertTrue("touch:temp_up PROMPT $cannot" in said || car.state!!.section == null)
        }
        car.state = fine
        assertTrue(text(), untrue in text())
        assertFalse(text(), cannot in text())
        car.state = fine.copy(connected = false, id = null, lockedOut = true)
        assertTrue(text(), "switch the car off and on before continuing" in text())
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

    // YES, and the press has not come back

    @Test fun `if YES changes nothing it is said why, and what to do`() {
        atTest()
        press()
        car.state = car.state!!.copy(open = true, touching = false, lockedOut = true); later(1)
        assertFalse(t.stuck)
        t.askCycled(); t.cycled(false)
        later(5_000)
        assertFalse("NO is no reason", t.stuck)
        t.askCycled(); t.cycled(true)
        assertTrue("cycled" in car.did)
        later(999)
        assertFalse("the engine may still be at it", t.stuck || Words.STUCK in text())
        later(1)
        assertTrue(t.stuck)
        assertEquals(TestPage.LOCKOUT, t.page)
        for (part in listOf("has not come back", "restart the unit itself", "may only put it to sleep", "need not be uninstalled")) assertTrue(text(), part in text())
        assertTrue("it can be said again", run { t.askCycled(); t.asksCycled })
        t.cycled(false)
        val locked = car.state!!
        flow.home()
        car.state = locked.copy(section = null)
        assertTrue("on other pages too", t.stuck)
        car.state = car.state!!.copy(open = false, lockedOut = false); later(1)
        assertFalse(t.stuck)
        car.state = car.state!!.copy(open = true, lockedOut = true); later(5_000)
        assertFalse("another one", t.stuck)
    }

    @Test fun `if YES is enough nothing is said`() {
        atTest()
        press()
        car.state = car.state!!.copy(open = true, touching = false, lockedOut = true); later(1)
        t.askCycled(); t.cycled(true)
        car.state = car.state!!.copy(open = false, lockedOut = false)
        repeat(20) { later(100); assertFalse(t.stuck) }
    }

    // A refusal by a signal

    private fun refusedBy(why: Refusal, undo: Boolean = false, signal: LiveSignal?) =
        said(TouchEvent.Refused(test, undo, why, no).also { it.signal = signal })

    @Test fun `a refusal by a signal names it, on the page and in the steps`() {
        atTest()
        for ((why, signal, words) in listOf(
            Triple(Refusal.VETO_AUTO, LiveSignal(49, 1), "Signal 49 is 1."),
            Triple(Refusal.VETO_FAN, LiveSignal(21, 7), "Signal 21 is 7."),
            Triple(Refusal.MOVING, LiveSignal(1031, null), "Signal 1031 is unknown."),
        )) {
            later(2_000)
            t.send()
            refusedBy(why, signal = signal)
            assertTrue(text(), text().lines().contains(Words.refusal(why) + " " + words))
            assertEquals("touch:temp_up SIGNAL refused: ${why.name}, " + words.replaceFirstChar { 's' }.trimEnd('.'), said.last { "refused: ${why.name}" in it })
        }
        later(2_000)
        t.send()
        refusedBy(Refusal.MOVING, signal = null)
        assertTrue(text(), text().lines().contains(Words.refusal(Refusal.MOVING)))
        assertFalse("not the one before", "Signal 1031" in text())
        assertEquals("touch:temp_up SIGNAL refused: MOVING", said.last { "refused" in it })
    }

    @Test fun `so does one of an undo`() {
        atTest()
        press(); finish(220, 225); allowUndo()
        later(2_000)
        t.takeBack()
        refusedBy(Refusal.VETO_POWER, undo = true, signal = LiveSignal(10, 0))
        assertTrue(text(), "The undo was not sent. " + Words.refusal(Refusal.VETO_POWER) + " Signal 10 is 0." in text())
    }

    @Test fun `it goes with the next thing that happens`() {
        atTest()
        later(2_000); t.send()
        refusedBy(Refusal.VETO_AUTO, signal = LiveSignal(49, 1))
        press()
        assertFalse(text(), "Signal 49" in text())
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

    @Test fun `a run that is gone on with and has nothing left shows its stop once, and then ends with its section`() {
        atTest()
        t.skip()
        press(tests[1]); finish(225, 220, test = tests[1])
        // Killed in the watch, and then opened by CONTINUE: what is left is only known once it has begun.
        t.answer(Answer.YES); t.next()
        press(tests[2])
        val next = another()
        next.flow.open(cur)
        next.flow.proceed()
        assertEquals(TestPage.STOP, next.t.page)
        assertTrue(next.text(), "The app was closed while a press was being watched" in next.text())
        next.t.send(); next.t.again(); next.t.skip(); next.t.begin()
        assertEquals(TestPage.STOP, next.t.page)
        next.t.next()
        assertEquals(Place.Finished(cur), next.flow.place)
        assertEquals("nothing that was saved is changed by it", "YES", next.answers("touch:temp_down")["answer"])
        assertEquals("killed in the watch", next.answers("touch:fan_up")["why"])
        val after = next.another()
        assertNull("not again, also in another process", after.flow.resumable())
        assertNull(next.t.visit)
        assertNull(next.flow.run)
        assertNull(next.car.state!!.section)
        assertEquals(0, next.car.sent.size)
    }

    @Test fun `a run without tests ends with its last step, also when it is resumed`() {
        atHome(id = h)
        flow.open(ctsH); flow.changing()
        id(null)
        flow.carryOn(); flow.sure()
        skipSteps()
        assertEquals(Place.PutBack, flow.place)
        assertEquals(emptyList<Any>(), t.testsOf(ctsH))
        assertNull(flow.resumable())
        flow.resume(ctsH); flow.resumeNow()
        assertEquals("it has no id, so it goes through the start", ctsH, start().section)
        flow.changing(); carryOn()
        assertEquals("and there is nothing left", Place.PutBack, flow.place)
        assertNull(flow.run)
        assertNull(t.visit)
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

    private class Case(
        val name: String, val stops: Boolean = false, val accepted: Boolean = true, val undo: Boolean = false, val answered: Boolean = false,
        val what: TouchRig.() -> Unit,
    )

    /** What a kill leaves, once the app has been opened again and nothing more: the run is not gone into. */
    private fun Again.settled(step: String) = answers(step) to answers("tests")

    /** The ways back into a run whose stop was not shown: each of them shows it, once. */
    private fun shownOnce(from: TouchRig, what: String, words: String) {
        for (way in listOf("CONTINUE", "RESUME")) {
            val next = from.another()
            assertEquals(what, cur, next.flow.resumable())
            assertEquals("$what, Home", "tests ended", Words.progress(next.flow.count(cur)))
            if (way == "RESUME") next.resume() else { next.flow.open(cur); next.flow.proceed() }
            assertEquals("$what, $way", TestPage.STOP, next.t.page)
            assertTrue("$what, $way: " + next.text(), words in next.text())
            next.t.send(); next.t.takeBack(); next.t.again(); next.t.skip(); next.t.begin()
            assertEquals(0, next.car.sent.size)
            assertEquals(TestPage.STOP, next.t.page)
            next.t.next()
            assertEquals("$what, $way", Place.Finished(cur), next.flow.place)
            assertNull("$what, $way", next.flow.resumable())
            assertTrue(Words.progress(next.flow.count(cur)), Words.progress(next.flow.count(cur)).startsWith("✓ "))
            next.flow.back(); next.flow.open(cur)
            assertEquals("$what, $way: not twice", Place.FinishedRun(cur), next.flow.place)
            next.flow.lookThrough(); repeat(32) { next.flow.next() }
            next.flow.redo(); next.flow.proceed()
            assertEquals("$what, LOOK THROUGH IT, DO IT AGAIN", TestPage.STOP, next.t.page)
            assertEquals(0, next.car.sent.size)
        }
    }

    /** All tests but the last one skipped, and that one answered YES. */
    private fun lastAnswered() {
        atTest()
        repeat(5) { t.skip() }
        onStep("touch:recirc")
        press("recirc"); finish(0, 1, test = "touch:recirc"); allowUndo("touch:recirc"); t.answer(Answer.YES)
        assertEquals("nothing is left", "✓ done, 37 skipped", Words.progress(flow.count(cur)))
        later(2_000)
    }

    @Test fun `killed in the undo of the last test, it is settled before anything is opened`() {
        lastAnswered()
        t.takeBack()
        killedInUndo(this, "before Accepted")
        accepted("touch:recirc", undo = true)
        killedInUndo(this, "after Accepted")
    }

    private fun killedInUndo(rig: TouchRig, what: String) {
        val (test, tests) = rig.another().settled("touch:recirc")
        assertEquals("$what: $test", "YES", test["answer"])
        assertEquals("$what: $test", "true", test["undo"])
        assertEquals("$what: $test", "true", test["undoMaybe"])
        assertFalse("$what: $test", "againMaybe" in test)
        assertEquals("$what: $tests", mapOf("stopped" to "killed in the undo"), tests)
        shownOnce(rig, what, "The app was closed while an undo was being watched, so the car's answer to it was not seen. The undo may have been sent.")
    }

    @Test fun `killed in a press that repeats the last test, the answers stay and it is not missing`() {
        lastAnswered()
        t.again()
        t.send()
        for (what in listOf("before Accepted", "after Accepted")) {
            val (test, tests) = another().settled("touch:recirc")
            assertEquals("$what: $test", "YES", test["answer"])
            assertEquals("$what: $test", "1", test["after"])
            assertEquals("$what: $test", "true", test["againMaybe"])
            assertFalse("$what: $test", "undo" in test || "why" in test)
            assertEquals("$what: $tests", mapOf("stopped" to "killed in the watch"), tests)
            val lines = Words.saved(test)
            assertEquals("$lines", "The button was pressed once", lines.first())
            assertTrue("$lines", "It may have been pressed once more. There is no answer for that." in lines)
            shownOnce(this, what, "The app was closed while a press was being watched, so the car's answer was not seen. The button may have been pressed once.")
            accepted("touch:recirc")
        }
    }

    @Test fun `killed in the undo of a press that repeats a test, neither is missing`() {
        lastAnswered()
        t.again(); press("recirc"); finish(1, 0, test = "touch:recirc"); allowUndo("touch:recirc")
        later(2_000)
        t.takeBack()
        val (test, _) = another().settled("touch:recirc")
        assertEquals("$test", "true", test["againMaybe"])
        assertEquals("$test", "true", test["undoMaybe"])
        assertEquals("$test", "YES", test["answer"])
    }

    @Test fun `killed in the undo on the stop page, it is told again, with both reasons`() {
        atTest()
        press(); allowUndo(); finish(220, 215, StopReason.WRONG_WAY); t.answer(Answer.YES)
        assertEquals(TestPage.STOP, t.page)
        assertNull("it was shown", flow.resumable())
        later(2_000)
        t.takeBack()
        for (what in listOf("before Accepted", "after Accepted")) {
            val next = another()
            val (test, tests) = next.settled("touch:temp_up")
            assertEquals("$what: $test", "YES", test["answer"])
            assertEquals("$what: $test", "true", test["undoMaybe"])
            assertEquals("$what: $tests", "WRONG_WAY", tests["stopped"])
            assertFalse("$what: $tests", "shown" in tests || "watching" in tests)
            shownOnce(this, what, "The undo may have been sent, but the car's answer was not seen.")
            next.resume()
            assertTrue(next.text(), "The signal changed in the wrong direction." in next.text())
            accepted(undo = true)
        }
    }

    @Test fun `it is settled for every run, and before Home is there`() {
        atTest()
        press()
        val other = ctsH
        val next = another { p ->
            for (s in listOf(other, SectionId.added(1))) {
                p.mark(s, "start", Outcome.DONE, p.answers(cur, "start"))
                p.mark(s, "tests", Outcome.DONE, mapOf("watching" to "fan_up"))
            }
        }
        for (s in listOf(cur, other, SectionId.added(1))) assertEquals("killed in the watch", next.progress.answers(s, "tests")["stopped"])
        assertEquals("true", next.progress.answers(other, "touch:fan_up")["sent"])
        assertEquals("nothing was opened for it", emptyList<String>(), next.car.did)
        val late = Again()
        late.disk(this, {}, open = false)
        assertEquals(Place.Loading, late.flow.place)
        assertEquals("also if nobody knows yet what this unit is", "killed in the watch", late.answers("tests")["stopped"])
        late.tmp.delete()
    }

    @Test fun `a watch of this process is never taken for a killed one`() {
        atTest()
        press()
        // Another Flow on the same store: that is what a new Session would be.
        val second = Flow(car, store, permissions, device) { now }
        second.isHeadUnit = true
        second.shown(true)
        second.update()
        assertEquals(Place.Home, second.place)
        assertFalse(second.tests.stopped(cur))
        second.resume(cur); second.resumeNow()
        now += 3_000; second.update()
        assertFalse("nor when the run is begun", second.tests.stopped(cur))
        assertEquals("temp_up", answers("tests")["watching"])
        repeat(5) { flow.update(); later(100) }
        finish(220, 225)
        assertFalse(t.stopped(cur))
    }

    @Test fun `settling that is killed itself goes on the next time`() {
        lastAnswered()
        t.again(); t.send()
        val half = Again()
        half.slow = true
        half.disk(this, {})
        while (half.queue.size > 1) half.queue.removeFirst().run()
        val done = half.another()
        assertEquals("killed in the watch", done.answers("tests")["stopped"])
        assertEquals("true", done.answers("touch:recirc")["againMaybe"])
        half.tmp.delete()
    }

    @Test fun `settling that is killed itself with open tests leaves none without an outcome`() {
        atTest()
        press()
        var k = 0
        while (true) {
            val half = Again()
            half.slow = true
            half.disk(this, {})
            if (k > half.queue.size) break
            repeat(k) { half.queue.removeFirst().run() }
            val next = half.another()
            val at = "killed after $k of ${k + half.queue.size}"
            assertEquals(at, "killed in the watch", next.answers("tests")["stopped"])
            assertFalse(at, "watching" in next.answers("tests"))
            assertEquals(at, "killed in the watch", next.answers("touch:temp_up")["why"])
            for (other in tests.drop(1)) assertEquals("$at, $other", "stopped", next.answers(other)["why"])
            next.resume(); next.t.send()
            assertEquals(at, 0, next.car.sent.size)
            assertEquals(at, listOf(cur), next.car.kept)
            half.tmp.delete()
            k++
        }
        assertTrue("$k", k >= 7)
    }

    @Test fun `what a kill left is settled once it was really read`() {
        atTest()
        press()
        val dir = tmp.newFolder()
        File(tmp.root, "progress").copyTo(File(dir, "progress"))
        val store = ProgressStore(dir, { it.run() })
        val second = Flow(car, store, permissions, device) { now }
        second.isHeadUnit = true
        second.shown(true)
        Thread.currentThread().interrupt()
        store.refresh() // Which is interrupted before there is anything.
        assertTrue("there is a snapshot", store.snapshot.loaded)
        assertEquals("with nothing in it", emptyMap<Any, Any>(), store.snapshot.outcomes)
        second.update()
        store.load()
        second.update()
        assertEquals("killed in the watch", second.saved(cur, "tests")!!.answers["stopped"])
        assertEquals("true", second.saved(cur, "touch:temp_up")!!.answers["sent"])
    }

    @Test fun `tests that a run has no more have not ended`() {
        atTest()
        press()
        val next = another()
        next.flow.open(cur); next.id(strange); next.settle()
        next.flow.proceed(); next.flow.startAgain()
        (next.flow.place as? Place.Raw)?.let { next.flow.rawDone() }
        next.skipSteps()
        val c = next.flow.count(cur)
        assertEquals(0, c.tests)
        assertFalse("there is no page that says it", c.ended)
        assertEquals("✓ done, 32 skipped", Words.progress(c))
        val without = another { p ->
            p.mark(ctsH, "start", Outcome.DONE, mapOf("id" to "$h", "withoutTests" to "false", "starts" to "$h:false"))
            p.mark(ctsH, "tests", Outcome.DONE, mapOf("watching" to "fan_up"))
        }
        assertEquals("killed in the watch", without.progress.answers(ctsH, "tests")["stopped"])
        assertTrue("it has them, and they ended", without.flow.count(ctsH).let { it.tests == 6 && it.ended })
        without.flow.open(ctsH); without.flow.changing(); without.carryOn(); without.flow.startAgain()
        without.onStep("snapshot")
        assertEquals(0, without.flow.count(ctsH).tests)
        assertFalse(without.flow.count(ctsH).ended)
    }

    @Test fun `a press that repeats an answered one says so from Accepted on`() {
        lastAnswered()
        val answered = answers("touch:recirc")
        t.again(); later(2_000)
        t.send()
        said(TouchEvent.Refused(step("recirc"), false, Refusal.MOVING, no))
        assertEquals("refused", answered, answers("touch:recirc"))
        later(2_000)
        t.send(); accepted("touch:recirc")
        assertEquals("accepted", answered + ("againMaybe" to "true"), answers("touch:recirc"))
        assertEquals("killed", "true", another().answers("touch:recirc")["againMaybe"])
        said(TouchEvent.NotSent(step("recirc"), false, no))
        assertEquals("not sent", answered, answers("touch:recirc"))

        press("recirc"); finish(1, 0, test = "touch:recirc")
        assertEquals("finished", answered + ("againMaybe" to "true"), answers("touch:recirc"))
        assertEquals("killed at the question", "true", another().answers("touch:recirc")["againMaybe"])
        flow.home()
        assertEquals("left at the question", answered + ("againMaybe" to "true"), answers("touch:recirc"))
        assertEquals(Outcome.DONE, progress.outcome(cur, "touch:recirc"))
    }

    @Test fun `so does its undo, and its own answers take that back`() {
        lastAnswered()
        val answered = answers("touch:recirc")
        t.again(); press("recirc"); finish(1, 0, test = "touch:recirc"); allowUndo("touch:recirc")
        later(2_000)
        t.takeBack(); accepted("touch:recirc", undo = true)
        assertEquals("true", answers("touch:recirc")["againMaybe"])
        said(TouchEvent.NotSent(step("recirc"), true, no))
        assertEquals("the press was sent all the same", answered + ("againMaybe" to "true"), answers("touch:recirc"))
        later(2_000)
        t.takeBack(); accepted("touch:recirc", undo = true); finish(0, 1, undo = true, test = "touch:recirc")
        assertEquals("not answered", answered + ("againMaybe" to "true"), answers("touch:recirc"))
        t.answer(Answer.NO)
        assertEquals("NO", answers("touch:recirc")["answer"])
        assertFalse("${answers("touch:recirc")}", "againMaybe" in answers("touch:recirc"))
        t.next()
    }

    @Test fun `an unanswered repeat that another one follows is not forgotten by a press that was not sent`() {
        lastAnswered()
        val answered = answers("touch:recirc")
        t.again(); press("recirc"); finish(1, 0, test = "touch:recirc")
        flow.home()
        flow.open(cur); flow.lookThrough(); repeat(37) { flow.next() }
        assertEquals("touch:recirc", (flow.place as Place.Look).step.id)
        flow.redo(); flow.proceed(); settle(); confirmed()
        press("recirc")
        said(TouchEvent.NotSent(step("recirc"), false, no))
        assertEquals(answered + ("againMaybe" to "true"), answers("touch:recirc"))
    }

    @Test fun `Home says that the tests have ended until it was shown`() {
        assertEquals("tests ended", Words.progress(Count(32, 32, 38, 6, 6, ended = true)))
        assertEquals("but not before the steps are done", "✓ 3 of 32 done", Words.progress(Count(32, 3, 0, 6, 0, ended = true)))
        atTest()
        press()
        flow.home()
        finish(220, 215, StopReason.WRONG_WAY)
        assertEquals("tests ended", Words.progress(flow.count(cur)))
        flow.open(cur); flow.proceed()
        assertEquals(TestPage.STOP, t.page)
        flow.home()
        assertEquals("✓ done, 38 skipped", Words.progress(flow.count(cur)))
    }

    @Test fun `a refusal that was not shown does not appear later`() {
        atTest()
        press(); finish(220, 225); allowUndo()
        val drawn = flow.drawn()
        allowUndo(null)
        assertEquals("what was drawn does not say whether there is an UNDO", drawn, flow.drawn())
        for (why in Finger.No.entries) {
            t.notTaken("UNDO", why, drawn)
            assertEquals("touch:temp_up TAP UNDO (refused: ${why.log})", said.last())
            allowUndo()
            assertFalse(text(), why.text in text())
            allowUndo(null)
        }
    }

    @Test fun `a kill between two saves forgets neither a stop nor a press`() = killedAfterEverySave("open", 60)
    @Test fun `nor where nothing else is left to do`() = killedAfterEverySave("nothing open", 60)
    @Test fun `nor of a press that repeats one`() = killedAfterEverySave("repeated", 25)
    @Test fun `nor of an undo on the stop page`() = killedAfterEverySave("stop page", 15)

    /** Every way in which a press or an undo can end, with a kill after each of its saves. */
    private fun killedAfterEverySave(start: String, atLeast: Int) {
        val way = StopReason.WRONG_WAY
        val presses = listOf(
            Case("tap", accepted = false) { t.send() },
            Case("accepted") { t.send(); accepted() },
            Case("refused", accepted = false) { t.send(); said(TouchEvent.Refused(test, false, Refusal.MOVING, no)) },
            Case("not sent", accepted = false) { t.send(); accepted(); said(TouchEvent.NotSent(test, false, no)) },
            Case("finished") { t.send(); accepted(); finish(220, 225) },
            Case("finished, answered") { t.send(); accepted(); finish(220, 225); t.answer(Answer.YES) },
            Case("failed") { t.send(); accepted(); finish(220, null, failed = true) },
            Case("stop", stops = true) { t.send(); accepted(); finish(220, 215, way) },
            Case("stop, answered", stops = true) { t.send(); accepted(); finish(220, 215, way); t.answer(Answer.YES) },
            Case("cut") { t.send(); accepted(); finish(220, null, cut = true) },
            Case("cut with a stop", stops = true) { t.send(); accepted(); finish(220, 215, way, cut = true) },
            Case("not watched", stops = true) { t.send(); accepted(); said(TouchEvent.NotWatched(test, false, false, no)) },
            Case("stop after HOME", stops = true) { t.send(); accepted(); flow.home(); finish(220, 215, way) },
        )
        val undos = listOf(false, true).flatMap { a ->
            listOf(
                Case("undo tap", accepted = false, undo = true, answered = a) { t.takeBack() },
                Case("undo refused", accepted = false, undo = true, answered = a) { t.takeBack(); said(TouchEvent.Refused(test, true, Refusal.MOVING, no)) },
                Case("undo not sent", accepted = false, undo = true, answered = a) { t.takeBack(); accepted(undo = true); said(TouchEvent.NotSent(test, true, no)) },
                Case("undo accepted", undo = true, answered = a) { t.takeBack(); accepted(undo = true) },
                Case("undo finished", undo = true, answered = a) { t.takeBack(); accepted(undo = true); finish(225, 220, undo = true) },
                Case("undo left", undo = true, answered = a) { t.takeBack(); accepted(undo = true); flow.home(); finish(225, 220, undo = true) },
                Case("undo stop", stops = true, undo = true, answered = a) { t.takeBack(); accepted(undo = true); finish(225, 230, way, undo = true) },
                Case("undo cut", undo = true, answered = a) { t.takeBack(); accepted(undo = true); finish(225, null, undo = true, cut = true) },
                Case("undo not watched", stops = true, undo = true, answered = a) {
                    t.takeBack(); accepted(undo = true); said(TouchEvent.NotWatched(test, true, false, no))
                },
            )
        }
        atTests()
        flow.home()
        var kills = 0
        val wrong = ArrayList<String>()
        for (c in if (start == "stop page") undos.filter { it.answered } else presses + undos) {
            if (start == "repeated" && c.undo) continue
            var k = 1
            while (true) {
                val rig = another()
                rig.resume()
                rig.t.begin(); rig.confirmed()
                if (start == "nothing open" || start == "repeated") {
                    val first = rig.t.visit!!.step
                    rig.t.skip(); repeat(5) { if (rig.t.page == TestPage.TEST) rig.t.skip() }
                    rig.flow.resume(cur)
                    rig.flow.back(); rig.flow.open(cur); rig.flow.lookThrough(); repeat(32) { rig.flow.next() }
                    assertEquals(first.id, (rig.flow.place as Place.Look).step.id)
                    rig.flow.redo(); rig.flow.proceed(); rig.settle()
                    rig.confirmed()
                }
                if (start == "repeated") {
                    rig.press(); rig.finish(220, 225); rig.t.answer(Answer.YES); rig.t.again()
                }
                if (start == "stop page") {
                    rig.press(); rig.finish(220, 225, way); rig.allowUndo(); rig.t.answer(Answer.YES)
                } else if (c.undo) {
                    rig.press(); rig.finish(220, 225); rig.allowUndo()
                    if (c.answered) rig.t.answer(Answer.YES)
                }
                rig.later(2_000)
                rig.slow = true
                c.what(rig)
                val all = rig.queue.size
                if (k > all) break
                repeat(k) { rig.queue.removeFirst().run() }
                val next = rig.another()
                next.resume()
                kills++
                val a = next.answers("touch:temp_up")
                val at = "$start, ${c.name}${if (c.answered) " after the answer" else ""}, killed after $k of $all: $a ${next.answers("tests")}"
                if (c.stops && !(next.t.stopped(cur) && cur in next.car.kept)) wrong += "unstopped: $at"
                if ((c.accepted || c.undo) && a["sent"] != "true") wrong += "unsent: $at"
                if (c.undo && c.accepted && a["undo"] != "true") wrong += "no undo: $at"
                if (c.undo && (a["before"] != "220" || a["after"] != "225")) wrong += "lost: $at"
                if (c.answered && a["answer"] != "YES") wrong += "answer lost: $at"
                if (start == "repeated" && a["answer"] != "YES") wrong += "answer lost: $at"
                if (start == "stop page" && !next.t.stopped(cur)) wrong += "unstopped: $at"
                if ("watching" in next.answers("tests")) wrong += "not settled: $at"
                if (c.name == "accepted" && start == "repeated" && a["againMaybe"] != "true") wrong += "again lost: $at"
                if ((c.name == "accepted" || c.name == "undo accepted") && next.t.page != TestPage.STOP) wrong += "not told, ${next.t.page}: $at"
                next.t.send()
                if (c.stops && next.car.sent.size > 0) wrong += "sent: $at"
                k++
            }
        }
        assertEquals(wrong.joinToString("\n"), 0, wrong.size)
        assertTrue("$kills", kills >= atLeast)
    }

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
        assertEquals(TestPage.STOP, next.t.page)
        for (page in listOf(TestPage.STOP)) {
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
