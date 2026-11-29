package com.chrisuthe.carsurvey.flow

import com.chrisuthe.carsurvey.core.AnswerKeys
import com.chrisuthe.carsurvey.core.Outcome
import com.chrisuthe.carsurvey.core.Restored
import com.chrisuthe.carsurvey.core.SectionId
import com.chrisuthe.carsurvey.core.Step
import com.chrisuthe.carsurvey.core.Trouble
import com.chrisuthe.carsurvey.flow.StepRun.Phase
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The rulings of the review: answers are never wrong, lost, or under the wrong setting. */
class FlowFixesTest : FlowRig() {

    // I1: no watch without the car

    @Test fun `nothing is watched until it has been connected for 2 s`() {
        inCurrent()
        flow.skip()
        id(null, connected = false)
        assertFalse(flow.steady)
        flow.go()
        assertEquals(Phase.READY, flow.step!!.phase)
        id(l)
        later(Flow.STEADY_MS - 1)
        flow.go()
        assertEquals(Phase.READY, flow.step!!.phase)
        later(1)
        assertTrue(flow.steady)
        flow.go()
        assertEquals(Phase.WATCHING, flow.step!!.phase)
    }

    @Test fun `the snapshot waits too`() {
        atHome()
        car.outcome = null
        flow.open(cur)
        flow.proceed()
        id(null, connected = false); id(l)
        car.answer(com.chrisuthe.carsurvey.StartOutcome.STARTED)
        onStep("snapshot")
        assertEquals(Phase.READY, flow.step!!.phase)
        later(Flow.STEADY_MS)
        assertEquals(Phase.WATCHING, flow.step!!.phase)
    }

    @Test fun `a reconnect between two looks counts, by what the engine said`() {
        inCurrent()
        flow.skip()
        flow.update(listOf(News.Break(now)))
        assertFalse(flow.steady)
    }

    @Test fun `a watch does not end while it is not connected`() {
        inCurrent()
        flow.skip()
        flow.go()
        now += 4_900
        car.set(id = null, connected = false)
        now += 200
        flow.update()
        assertEquals(Phase.INTERRUPTED, flow.step!!.phase)
        assertNull(progress.outcome(cur, "button:ac"))
        flow.again()
        flow.go()
        assertEquals(Phase.READY, flow.step!!.phase)
        id(l); settle()
        flow.go()
        assertEquals(Phase.WATCHING, flow.step!!.phase)
    }

    @Test fun `a run carried on without an id takes the first one that comes`() {
        atHome(null)
        id(null, connected = false)
        flow.open(cur)
        carryOn()
        onStep("snapshot")
        assertEquals("-:true", answers("start")["starts"])
        later(60_000)
        assertEquals("no watch without the car", Phase.READY, flow.step!!.phase)
        flow.skip()
        id(l)
        assertFalse(flow.moved)
        assertEquals("-:true $l:true", answers("start")["starts"])
        assertTrue(flow.run!!.withoutTests)
        settle()
        button()
        assertEquals("$l", answers("button:ac")["id"])
    }

    // I2: what is done is not lost

    @Test fun `a step that is done opens as that, and nothing there erases it`() {
        inCurrent()
        later(20_000)
        button(code = 11)
        val before = answers("button:ac")
        flow.back()
        onStep("button:ac")
        assertTrue(flow.doneBefore)
        assertNull(flow.step)
        flow.skip(); flow.notFitted(); flow.go(); flow.answer("NO"); later(60_000)
        onStep("button:ac")
        assertEquals(before, answers("button:ac"))
        flow.next()
        onStep("button:recirc")
        assertEquals(before, answers("button:ac"))
        assertFalse(flow.doneBefore)
    }

    @Test fun `DO IT AGAIN keeps the old answers until there are new ones`() {
        inCurrent()
        later(20_000)
        button(code = 11)
        val before = answers("button:ac")
        flow.back()
        flow.redo()
        assertFalse(flow.doneBefore)
        assertFalse(flow.canSkip)
        flow.go(); value(12, 0, 1)
        flow.skip(); flow.notFitted()
        onStep("button:ac")
        assertEquals(before, answers("button:ac"))
        later(5_000)
        flow.back()
        onStep("snapshot")
        assertEquals("left in the middle", before, answers("button:ac"))
        flow.next()
        assertTrue(flow.doneBefore)
        flow.redo()
        button("NO", code = 12)
        assertEquals("12:0>1", answers("button:ac")[AnswerKeys.CHANGED])
        assertEquals("NO", answers("button:ac")[AnswerKeys.FOLLOWED])
    }

    @Test fun `a step that was skipped is not done`() {
        inCurrent()
        flow.skip()
        flow.back()
        onStep("snapshot")
        assertFalse(flow.doneBefore)
        assertTrue(flow.canSkip)
    }

    @Test fun `a finished run opens with a question, and looking through it records nothing`() {
        inCurrent()
        later(20_000)
        button(code = 11)
        skipAll()
        flow.back()
        car.did.clear()
        val n = said.size
        flow.open(cur)
        assertEquals(Place.FinishedRun(cur), flow.place)
        id(null, connected = false) // it needs no car
        flow.lookThrough()
        assertEquals(Place.Look(cur, Step.Snapshot), flow.place)
        flow.next()
        assertEquals("button:ac", (flow.place as Place.Look).step.id)
        assertEquals("11:0>1", flow.saved(cur, "button:ac")!!.answers["changed"])
        flow.back()
        assertEquals(Place.Look(cur, Step.Snapshot), flow.place)
        repeat(flow.allOf(cur).size) { flow.next() }
        assertEquals(Place.FinishedRun(cur), flow.place)
        assertEquals(emptyList<String>(), car.did)
        assertEquals(n, said.size)
        id(l); settle()
        flow.lookThrough(); flow.next()
        flow.redo()
        assertEquals(Place.Start(cur, resume = "button:ac", redo = true), flow.place)
        flow.proceed()
        onStep("button:ac")
        assertFalse("it is done again, not shown", flow.doneBefore)
    }

    @Test fun `DO IT ALL AGAIN clears nothing until each step is done again`() {
        inCurrent()
        later(20_000)
        button(code = 11)
        skipAll()
        val before = answers("button:ac")
        flow.back()
        flow.open(cur)
        flow.allAgain()
        assertEquals(Place.Start(cur, again = true), flow.place)
        flow.proceed()
        onStep("snapshot")
        assertEquals(0, flow.done(cur))
        assertEquals(before, answers("button:ac"))
        later(20_000)
        onStep("button:ac")
        button(code = 12)
        assertEquals("12:0>1", answers("button:ac")["changed"])
        assertEquals("1", answers("button:ac")["again"])
        flow.home()
        assertEquals(cur, flow.resumable())
        flow.resume(cur); flow.resumeNow()
        onStep("button:recirc")
        assertEquals(2, flow.done(cur))
    }

    @Test fun `all done is said only if nothing was skipped`() {
        inCurrent()
        assertEquals("not started", Words.progress(flow.count(ctsH)))
        later(20_000)
        assertEquals("✓ 1 of 32 done", Words.progress(flow.count(cur)))
        skipAll()
        assertEquals("✓ done, 37 skipped", Words.progress(flow.count(cur)))
        assertEquals("✓ all done", Words.progress(Count(32, 32, 0)))
        assertEquals("✓ 5 of 32 done", Words.progress(Count(32, 5, 2)))
    }

    // I3: one run, one setting

    @Test fun `every step says at which id it was`() {
        inCurrent()
        later(20_000)
        assertEquals("$l", answers("snapshot")["id"])
        button()
        assertEquals("$l", answers("button:ac")["id"])
        flow.skip()
        assertEquals(mapOf("id" to "$l"), answers("button:recirc"))
        flow.notFitted()
        assertEquals(mapOf("id" to "$l"), answers("button:auto"))
    }

    @Test fun `a start at another id asks, and START AGAIN begins at the snapshot`() {
        inCurrent()
        later(20_000)
        button()
        flow.home()
        chosen(h)
        flow.open(cur)
        flow.proceed()
        assertTrue("asked before anything is recorded", flow.place is Place.Again)
        assertEquals(1, car.did.count { it.startsWith("start ") })
        assertEquals(l, flow.begunWith(cur))
        flow.home()
        assertEquals(Place.Home, flow.place)
        flow.open(cur); flow.proceed(); flow.startAgain()
        onStep("snapshot")
        assertEquals("$l:false $h:false", answers("start")["starts"])
        assertEquals("1", answers("start")["again"])
        assertEquals(0, flow.done(cur))
        assertEquals("nothing is cleared", "$l", answers("button:ac")["id"])
        later(20_000)
        assertEquals("$h", answers("snapshot")["id"])
        assertEquals("1", answers("snapshot")["again"])
        onStep("button:ac")
        assertNotNull("asked afresh", flow.step)
        assertFalse("but nothing that was answered can be skipped away", flow.canSkip)
        flow.skip(); flow.notFitted()
        onStep("button:ac")
        flow.next()
        onStep("button:recirc")
        assertEquals("$l", answers("button:ac")["id"])
        assertTrue(flow.canSkip)
    }

    @Test fun `begun at A, again at B, again at A - the first A does not count`() {
        inCurrent()
        later(20_000)
        flow.home()
        chosen(h)
        flow.open(cur); flow.proceed(); flow.startAgain()
        flow.home()
        chosen(l)
        flow.open(cur); flow.proceed()
        assertTrue(flow.place is Place.Again)
        flow.startAgain()
        onStep("snapshot")
        assertEquals("2", answers("start")["again"])
        assertEquals(0, flow.done(cur))
    }

    @Test fun `a start at the same id goes on without asking`() {
        inCurrent()
        later(20_000)
        flow.home()
        flow.open(cur); flow.proceed()
        onStep("button:ac")
        assertNull(answers("start")["again"])
    }

    @Test fun `while recording it asks too, and leaving ends it`() {
        atHome()
        flow.open(ctsH); flow.changing(); id(h); settle(); flow.proceed()
        flow.home()
        chosen(l)
        flow.open(ctsH); flow.changing(); carryOn()
        assertTrue(flow.place is Place.Again)
        flow.back()
        assertEquals("end", car.did.last())
        assertEquals(Place.Home, flow.place)
    }

    @Test fun `the id it asked about must still be there`() {
        inCurrent()
        flow.home()
        chosen(h)
        flow.open(cur); flow.proceed()
        id(25)
        flow.startAgain()
        assertEquals(Place.Start(cur), flow.place)
        assertEquals("$l:false", answers("start")["starts"])
    }

    @Test fun `the old snapshot's busy codes are not used at another id`() {
        inCurrent()
        repeat(20) { value(1032, 1, 2); later(1_000) }
        onStep("button:ac")
        flow.home()
        chosen(h)
        flow.open(cur); flow.proceed(); flow.startAgain()
        flow.next() // keeps the old snapshot
        onStep("button:ac")
        flow.go(); value(1032, 1, 2); later(5_000)
        assertEquals(listOf("Signal 1032: 1 -> 2"), flow.step!!.seen!!.shown())
    }

    @Test fun `a change of the id in the middle stops the steps until it is back`() {
        inCurrent()
        later(20_000)
        flow.go()
        value(11, 1, 0)
        flow.update(listOf(News.Break(now)))
        id(h)
        assertTrue(flow.moved)
        val n = said.size
        flow.go(); flow.answer("YES"); flow.skip(); flow.notFitted(); flow.again(); flow.next(); later(60_000)
        onStep("button:ac")
        assertNull(progress.outcome(cur, "button:ac"))
        assertEquals("nothing is recorded into steps", emptyList<String>(), said.drop(n).filter { it.startsWith("button:") })
        flow.goOn()
        assertTrue(flow.movedWaiting)
        assertTrue(flow.moved)
        id(l)
        assertFalse(flow.moved)
        onStep("button:ac")
        assertEquals("the step starts again", Phase.READY, flow.step!!.phase)
        assertFalse(flow.steady)
        settle()
        button(code = 11)
        assertEquals("$l", answers("button:ac")["id"])
    }

    @Test fun `it is back before they said anything`() {
        inCurrent()
        later(20_000)
        id(h); id(l)
        assertTrue("it is still told", flow.moved)
        flow.goOn()
        assertFalse(flow.moved)
        onStep("button:ac")
    }

    @Test fun `a tap that comes before the change is seen does nothing`() {
        inCurrent()
        flow.skip()
        car.set(id = h)
        flow.skip()
        onStep("button:ac")
        assertTrue(flow.moved)
        assertNull(progress.outcome(cur, "button:ac"))
    }

    @Test fun `an answer given at another id is not taken`() {
        inCurrent()
        flow.skip()
        flow.go(); later(5_000)
        assertEquals(Phase.ASKING, flow.step!!.phase)
        car.set(id = h)
        flow.answer("YES")
        assertNull(progress.outcome(cur, "button:ac"))
        flow.update()
        flow.goOn(); id(l)
        assertEquals(Phase.READY, flow.step!!.phase)
    }

    @Test fun `a question can be answered while it is not connected`() {
        inCurrent()
        flow.skip()
        flow.go(); later(5_000)
        id(null, connected = false)
        flow.answer("YES")
        assertEquals("$l", answers("button:ac")["id"])
    }

    @Test fun `HOME from there ends the run`() {
        inCurrent()
        id(h)
        flow.home()
        assertFalse(flow.moved)
        assertEquals("end", car.did.last())
    }

    // A snapshot is only taken while the app is on the screen

    @Test fun `WAIT goes on while the app is away, but the snapshot begins when it is back, and waits 2 s`() {
        inCurrent()
        flow.home()
        id(null, connected = false)
        flow.open(cur); carryOn(); flow.waitForId()
        flow.shown(false)
        id(l)
        onStep("snapshot")
        later(60_000)
        assertEquals(Phase.READY, flow.step!!.phase)
        assertFalse(flow.mayWatch)
        flow.shown(true)
        later(Flow.STEADY_MS - 1)
        assertEquals(Phase.READY, flow.step!!.phase)
        assertFalse(flow.mayWatch)
        later(1)
        assertEquals(Phase.WATCHING, flow.step!!.phase)
        later(19_999)
        onStep("snapshot")
        later(1)
        onStep("button:ac")
        assertEquals(Outcome.DONE, progress.outcome(cur, "snapshot"))
    }

    @Test fun `leaving the app in a snapshot interrupts it, and it is done again`() {
        inCurrent()
        later(10_000)
        flow.shown(false)
        assertEquals(Phase.INTERRUPTED, flow.step!!.phase)
        later(60_000)
        assertNull(progress.outcome(cur, "snapshot"))
        flow.shown(true)
        later(60_000)
        assertEquals("the tester says when", Phase.INTERRUPTED, flow.step!!.phase)
        flow.again()
        later(0)
        assertEquals(Phase.WATCHING, flow.step!!.phase)
        later(20_000)
        onStep("button:ac")
    }

    @Test fun `an interruption says why, that of the last one`() {
        inCurrent()
        later(10_000)
        flow.shown(false)
        assertEquals("You left the app, so this one does not count.", flow.step!!.interruption)
        flow.update(listOf(News.Break(now)))
        assertEquals("it was over by then", Words.LEFT, flow.step!!.interruption)
        flow.shown(true)
        settle()
        flow.again()
        later(0)
        later(1_000)
        flow.update(listOf(News.Break(now)))
        assertEquals(Phase.INTERRUPTED, flow.step!!.phase)
        assertEquals("The car's data was interrupted, so this one does not count.", flow.step!!.interruption)
    }

    @Test fun `DO IT AGAIN right after coming back waits its 2 s`() {
        inCurrent()
        later(10_000)
        flow.shown(false); flow.shown(true)
        flow.again()
        later(0)
        assertEquals(Phase.READY, flow.step!!.phase)
        later(Flow.STEADY_MS)
        assertEquals(Phase.WATCHING, flow.step!!.phase)
    }

    @Test fun `left before it began, it has not begun`() {
        inCurrent()
        flow.home()
        car.outcome = null
        flow.open(cur); flow.proceed()
        flow.shown(false)
        later(60_000)
        car.answer(com.chrisuthe.carsurvey.StartOutcome.STARTED)
        onStep("snapshot")
        later(60_000)
        assertEquals("by CONTINUE", Phase.READY, flow.step!!.phase)
        flow.home()
        flow.resume(cur)
        flow.resumeNow()
        car.answer(com.chrisuthe.carsurvey.StartOutcome.STARTED)
        later(60_000)
        onStep("snapshot")
        assertEquals("by RESUME", Phase.READY, flow.step!!.phase)
    }

    @Test fun `what ended before they left has ended`() {
        inCurrent()
        later(20_000)
        flow.shown(false)
        onStep("button:ac")
        assertEquals(Outcome.DONE, progress.outcome(cur, "snapshot"))
    }

    @Test fun `the other steps go on while the app is away, and are not held up when it is back`() {
        inCurrent()
        flow.skip()
        flow.shown(false)
        flow.go()
        value(11, 0, 1)
        later(5_000)
        assertEquals(Phase.ASKING, flow.step!!.phase)
        flow.answer("YES")
        assertEquals("11:0>1", answers("button:ac")["changed"])
        while ((flow.place as Place.AtStep).step.id != "body:tailgate") flow.skip()
        flow.go()
        flow.shown(true)
        assertTrue(flow.mayWatch)
        later(Flow.STEADY_MS - 1)
        flow.shown(false); flow.shown(true)
        later(5_000)
        assertEquals(Phase.WATCHING, flow.step!!.phase)
        flow.done()
        assertEquals(Phase.RESULT, flow.step!!.phase)
    }

    @Test fun `told again that it is shown changes nothing`() {
        inCurrent()
        later(10_000)
        flow.shown(true)
        later(10_000)
        onStep("button:ac")
    }

    @Test fun `an app that was never shown takes no snapshot`() {
        store.load()
        progress.originalId = l
        store.setProfile("cts-bnr")
        car.set(id = l, section = null)
        flow.isHeadUnit = true
        flow.update(); settle()
        flow.open(cur); flow.proceed()
        onStep("snapshot")
        later(60_000)
        onStep("snapshot")
        assertEquals(Phase.READY, flow.step!!.phase)
    }

    // I4

    @Test fun `a new note is asked for only while it is the first one`() {
        atHome()
        assertEquals(Note.WRITE, flow.note(l))
        assertEquals(Note.KEEP, flow.note(h))
        assertEquals("it may be either", Note.UNKNOWN, flow.note(null))
    }

    @Test fun `with no original yet there is nothing to keep`() {
        store.load()
        assertNull(flow.original)
        assertEquals(Note.WRITE, flow.note(null))
        assertEquals(Note.WRITE, flow.note(l))
    }

    private val ifThereIsOne = "If you already have a note or photo of the one you had at first, keep it; do not replace it."
    private val ifThereIsNone = "If you have none, write down or photograph the CAN setting you have now in your head unit's settings."

    @Test fun `while the id is not known it says both, and the right one by itself when it comes`() {
        atHome()
        id(null, connected = false)
        flow.open(ctsH)
        fun words() = flow.startWords(start(), view(), flow.live)
        assertEquals(StartView.INTRO, view())
        assertEquals(listOf(ifThereIsOne, ifThereIsNone), words().take(2))
        id(l)
        assertTrue(words().first().startsWith("First write down or photograph"))
        assertFalse(words().any { it == ifThereIsOne || it == ifThereIsNone })
        id(25)
        assertTrue(words().first().startsWith("This is not the one you had at first."))
        assertFalse(words().any { "write down" in it })
        id(null, connected = false)
        assertEquals(listOf(ifThereIsOne, ifThereIsNone), words().take(2))
    }

    @Test fun `while it is being changed only to keep is said, as the one they have now may be the new one`() {
        atHome()
        flow.open(ctsH)
        flow.changing()
        id(null)
        assertEquals(StartView.CHANGING, view())
        val words = flow.startWords(start(), view(), flow.live)
        assertTrue(ifThereIsOne in words)
        assertFalse(words.any { "write down" in it })
        assertTrue("and it is recorded as it was shown", said.last().endsWith(ifThereIsOne))
    }

    // I5 and M10

    private fun lines() = flow.troubles(home = true).map { it.text }

    @Test fun `what is wrong with the recording is said while it is, and afterwards on Home only`() {
        atHome()
        assertEquals(emptyList<String>(), lines())
        car.set(section = cur)
        car.trouble = setOf(Trouble.NOT_WRITTEN, Trouble.DETAILS_LOST); flow.update()
        assertEquals(listOf(Words.NOT_WRITTEN, Words.DETAILS_LOST), lines())
        assertTrue(flow.troubles(home = true).first().red)
        assertEquals("one line there", listOf(Words.NOT_WRITTEN), flow.troubles(home = false).map { it.text })
        car.trouble = setOf(Trouble.DETAILS_LOST); flow.update()
        assertEquals(listOf(Words.DETAILS_LOST), flow.troubles(home = false).map { it.text })
        assertEquals(listOf(Words.DETAILS_LOST, Words.SOME_LOST), lines())
        car.trouble = emptySet(); flow.update()
        assertEquals(listOf(Words.SOME_LOST), lines())
        assertEquals(emptyList<String>(), flow.troubles(home = false).map { it.text })
        car.trouble = setOf(Trouble.NOT_WRITTEN); flow.update()
        assertEquals("a second time", listOf(Words.NOT_WRITTEN), lines())
    }

    @Test fun `storage is never said to be low while nothing is recorded`() {
        atHome()
        car.set(section = cur)
        car.trouble = setOf(Trouble.DETAILS_LOST); flow.update()
        assertEquals(listOf(Words.DETAILS_LOST), lines())
        car.set(section = null); flow.update()
        assertEquals(listOf(Words.SOME_LOST), lines())
        assertEquals(emptyList<Line>(), flow.troubles(home = false))
        car.trouble = setOf(Trouble.DETAILS_LOST, Trouble.NOT_WRITTEN); flow.update()
        assertEquals("that the recording is not saved still is", listOf(Words.NOT_WRITTEN), lines())
        car.state = null
        car.trouble = setOf(Trouble.DETAILS_LOST); flow.update()
        assertEquals(listOf(Words.SOME_LOST), lines())
    }

    // A tap counts for what was drawn

    @Test fun `SKIP on the snapshot as it ends by itself skips nothing`() {
        inCurrent()
        val drawn = flow.drawn()
        later(20_000) // what was said until the tap
        onStep("button:ac")
        flow.tap("SKIP", drawn, same = true) { flow.skip() }
        onStep("button:ac")
        assertNull(progress.outcome(cur, "button:ac"))
        assertEquals(Outcome.DONE, progress.outcome(cur, "snapshot"))
        assertEquals("snapshot TAP SKIP (dropped)", said.last())
    }

    @Test fun `a tap on what is still there counts, under the step that was drawn`() {
        inCurrent()
        flow.tap("SKIP", flow.drawn(), same = true) { flow.skip() }
        assertEquals(Outcome.SKIPPED, progress.outcome(cur, "snapshot"))
        assertEquals("snapshot TAP SKIP", said.first { " TAP " in it })
    }

    @Test fun `a button that is another one by now does nothing`() {
        inCurrent()
        flow.skip()
        flow.go()
        val drawn = flow.drawn()
        later(5_000)
        assertEquals("the same step, which asks now", drawn, flow.drawn())
        flow.tap("WATCHING", drawn, same = false) { flow.answer("YES") }
        assertEquals(Phase.ASKING, flow.step!!.phase)
        assertEquals("button:ac TAP WATCHING (dropped)", said.last())
    }

    @Test fun `a step that was begun again, or a setting that changed, is not what was drawn`() {
        inCurrent()
        later(20_000)
        val before = flow.drawn()
        flow.skip(); flow.back()
        onStep("button:ac")
        assertFalse(before == flow.drawn())
        val drawn = flow.drawn()
        id(h)
        var ran = false
        flow.tap("SKIP", drawn, same = true) { ran = true }
        assertFalse(ran)
        assertEquals("button:ac TAP SKIP (dropped)", said.last())
        flow.tap("PUT IT BACK AND GO ON", flow.drawn(), same = true) { ran = true }
        assertTrue(ran)
        assertEquals("start TAP PUT IT BACK AND GO ON", said.last())
    }

    @Test fun `what is dropped elsewhere is not recorded, and does nothing`() {
        atHome()
        val drawn = flow.drawn()
        flow.more()
        var ran = false
        flow.tap("START", drawn, same = true) { ran = true }
        assertFalse(ran)
        assertEquals(emptyList<String>(), said)
    }

    // An id that is not known is not another one

    /** Begun with the first setting, one step done, and nothing is known of the car now. */
    private fun begunThenGone() {
        inCurrent()
        later(20_000)
        flow.home()
        id(null, connected = false)
        car.did.clear(); said.clear()
    }

    private fun noId() = flow.place as? Place.NoId ?: throw AssertionError("not there: ${flow.place}")

    @Test fun `an id that is not known is not called another one, and nothing is started again`() {
        begunThenGone()
        flow.open(cur)
        assertEquals(StartView.NO_ID, view())
        carryOn()
        assertEquals(Place.Start(cur), noId().start)
        assertEquals(l, flow.begunWith(cur))
        assertEquals("nothing is recorded yet", emptyList<String>(), car.did)
        flow.startAgain(); flow.proceed(); flow.sure()
        noId()
        assertEquals("$l:false", answers("start")["starts"])
        assertNull(answers("start")["again"])
        flow.back()
        assertEquals(Place.Home, flow.place)
        assertEquals(
            "The head unit has not said which CAN setting is chosen. This run was begun with 1507707 (379 / 23).",
            Words.noId(1507707),
        )
    }

    @Test fun `WAIT records, and goes on as a RESUME when it is the run's id`() {
        begunThenGone()
        flow.open(cur); carryOn()
        assertFalse(flow.waitingForId)
        flow.waitForId()
        assertEquals(listOf("start run:current"), car.did)
        assertTrue(flow.waitingForId)
        later(60_000)
        noId()
        id(l)
        onStep("button:ac")
        assertFalse(flow.waitingForId)
        assertTrue("start PROMPT Resumed" in said)
        assertFalse("as before, not as it was about to be carried on", flow.run!!.withoutTests)
        assertEquals("$l:false $l:false", answers("start")["starts"])
        assertNull(answers("start")["again"])
    }

    @Test fun `it stays without tests if it was`() {
        atHome()
        flow.open(xp); flow.changing(); carryOn()
        flow.home()
        id(null, connected = false)
        flow.open(xp); flow.changing()
        assertEquals(StartView.CHANGING, view())
        carryOn()
        noId()
        val starts = car.did.count { it.startsWith("start ") }
        flow.waitForId()
        assertEquals("it is recorded already", starts, car.did.count { it.startsWith("start ") })
        id(l)
        onStep("snapshot")
        assertTrue(flow.run!!.withoutTests)
    }

    @Test fun `at another id it asks`() {
        begunThenGone()
        flow.open(cur); carryOn(); flow.waitForId()
        id(h)
        assertEquals(Place.Again(Place.Start(cur), h, withoutTests = true), flow.place)
        assertEquals("$l:false", answers("start")["starts"])
        flow.startAgain()
        onStep("snapshot")
        assertEquals("1", answers("start")["again"])
        assertTrue(flow.run!!.withoutTests)
    }

    @Test fun `a run that was begun without an id can be carried on without one`() {
        atHome(null)
        id(null, connected = false)
        flow.open(cur); carryOn()
        onStep("snapshot")
        flow.home()
        flow.open(cur); carryOn()
        onStep("snapshot")
        assertEquals("-:true -:true", answers("start")["starts"])
    }

    @Test fun `DO IT ALL AGAIN waits too, and counts up when it goes on`() {
        inCurrent()
        skipAll()
        flow.back()
        id(null, connected = false)
        flow.open(cur); flow.allAgain(); carryOn()
        noId()
        assertNull(answers("start")["again"])
        flow.waitForId()
        id(l)
        onStep("snapshot")
        assertEquals("1", answers("start")["again"])
    }

    @Test fun `HOME ends the waiting`() {
        begunThenGone()
        flow.open(cur); carryOn(); flow.waitForId()
        flow.home()
        assertEquals("end", car.did.last())
        assertFalse(flow.waitingForId)
        id(l)
        assertEquals(Place.Home, flow.place)
    }

    @Test fun `an id that comes before WAIT leads back to the start`() {
        begunThenGone()
        flow.open(cur); carryOn()
        id(l)
        assertEquals(Place.Start(cur), flow.place)
        assertEquals(emptyList<String>(), car.did)
    }

    @Test fun `if the recording stopped meanwhile nothing goes on by itself`() {
        begunThenGone()
        flow.open(cur); carryOn(); flow.waitForId()
        car.set(section = null); later(Flow.SHOW_MS)
        assertFalse(flow.waitingForId)
        val n = said.size
        id(l)
        assertEquals(Place.Start(cur), flow.place)
        assertEquals(n, said.size)
        assertEquals("$l:false", answers("start")["starts"])
    }

    @Test fun `an id that comes while the recording is being started is not missed`() {
        begunThenGone()
        flow.open(cur); carryOn()
        car.outcome = null
        flow.waitForId()
        id(l)
        noId()
        car.answer(com.chrisuthe.carsurvey.StartOutcome.STARTED)
        onStep("button:ac")
    }

    @Test fun `the waiting screen counts as one of a run`() {
        begunThenGone()
        flow.open(cur); carryOn(); flow.waitForId()
        car.did.clear(); said.clear()
        flow.touched()
        assertEquals(listOf("touched"), car.did)
        flow.tap("HOME", flow.drawn(), same = true) {}
        assertEquals(listOf("start TAP HOME"), said)
    }

    @Test fun `trouble that came and went while nobody looked is found in the log's problems`() {
        atHome()
        for (p in listOf("events: IOException", "steps: IOException", "dropped 3 values: storage too slow", "raw frames stopped: storage low")) {
            car.logProblems = listOf(p)
            assertEquals(p, listOf(Words.SOME_LOST), lines())
        }
        car.logProblems = listOf("service: start X", "engine: Y", "123 of 624 registrations failed")
        assertEquals(emptyList<String>(), lines())
    }

    @Test fun `answers that are not saved are said in plain words`() {
        fun said(vararg problems: String, saving: Boolean = true) = Words.answersTrouble(problems.toList(), saving).map { it.text }
        assertEquals(emptyList<String>(), said())
        assertEquals(listOf("Your last answer may be missing."), said("progress: restored the previous copy"))
        assertEquals(listOf("Earlier answers could not be read."), said("progress: could not be read"))
        assertEquals(listOf("Your answers are not being saved."), said("progress: IOException", saving = false))
        assertEquals(listOf("Some answers may not be saved."), said("progress: IOException"))
        assertEquals(listOf("Some answers may not be saved."), said("store: IOException"))
        atHome()
        assertEquals(emptyList<String>(), lines())
    }

    // I6

    @Test fun `RESUME from Home passes the screen about Bluetooth, and goes to the first step without an outcome`() {
        inCurrent()
        flow.skip()
        flow.home()
        assertEquals(cur, flow.resumable())
        flow.resume(cur)
        assertEquals(Place.Resume(cur, "button:ac"), flow.place)
        assertEquals("nothing is recorded yet", 1, car.did.count { it.startsWith("start ") })
        flow.resumeNow()
        onStep("button:ac")
        assertTrue("start PROMPT Resumed" in said)
        assertEquals("$l:false $l:false", answers("start")["starts"])
        flow.home()
        flow.resume(cur)
        flow.back()
        assertEquals(Place.Home, flow.place)
    }

    @Test fun `a resume at another id goes through the start, and is asked there`() {
        inCurrent()
        flow.skip()
        car.set(id = h, section = null); later(Flow.SHOW_MS)
        flow.resumeNow()
        assertEquals(Place.Start(cur, "button:ac"), flow.place)
        assertNull(flow.run)
        flow.proceed()
        assertTrue(flow.place is Place.Again)
        flow.home()
        flow.update(); flow.putBackLater(); settle()
        flow.resume(cur); flow.resumeNow()
        assertEquals(Place.Start(cur, "button:ac"), flow.place)
        id(l); settle()
        flow.proceed()
        onStep("button:ac")
    }

    @Test fun `also if it is another id of the same run`() {
        atHome()
        flow.open(xp); flow.changing(); id(25); settle(); flow.proceed()
        flow.skip()
        flow.home()
        chosen(131097)
        flow.resume(xp); flow.resumeNow()
        assertEquals(StartView.READY, view())
        flow.proceed()
        assertTrue(flow.place is Place.Again)
    }

    // K5

    @Test fun `without tests lasts through every resume, and a fresh start at the run's own id clears it`() {
        atHome()
        flow.open(xp)
        flow.changing()
        carryOn()
        onStep("snapshot")
        assertEquals("$l:true", answers("start", xp)["starts"])
        car.set(section = null); later(Flow.SHOW_MS)
        flow.resumeNow()
        onStep("snapshot")
        assertTrue(flow.run!!.withoutTests)
        flow.home()
        flow.resume(xp)
        flow.resumeNow()
        assertTrue(flow.run!!.withoutTests)
        flow.home()
        chosen(25)
        flow.resume(xp); flow.resumeNow()
        assertTrue(start().stayWithoutTests)
        flow.proceed(); flow.startAgain()
        onStep("snapshot")
        assertTrue("again, but by a resume", flow.run!!.withoutTests)
        flow.home()
        flow.open(xp)
        flow.proceed()
        assertFalse(flow.run!!.withoutTests)
        assertEquals("$l:true $l:true $l:true 25:true 25:false", answers("start", xp)["starts"])
    }

    // I7

    @Test fun `what takes time ends with DONE`() {
        inCurrent()
        while ((flow.place as Place.AtStep).step.id != "body:tailgate") flow.skip()
        flow.go()
        later(2_999)
        assertFalse(flow.mayBeDone)
        flow.done()
        assertEquals(Phase.WATCHING, flow.step!!.phase)
        later(1)
        assertTrue(flow.mayBeDone)
        later(20_000)
        value(164, 0, 1)
        flow.done()
        assertEquals(Phase.RESULT, flow.step!!.phase)
        flow.nextPage()
        assertEquals("164:0>1", answers("body:tailgate")["changed"])
        assertEquals("$l", answers("body:tailgate")["id"])
    }

    @Test fun `DONE does not end a watch while it is not connected`() {
        inCurrent()
        while ((flow.place as Place.AtStep).step.id != "body:tailgate") flow.skip()
        flow.go()
        now += 10_000
        car.set(id = null, connected = false)
        flow.done()
        assertEquals(Phase.INTERRUPTED, flow.step!!.phase)
    }

    // M1

    @Test fun `what was just done counts, however slow the disk is`() {
        inCurrent()
        slow = true
        later(20_000)
        button(code = 11)
        flow.home()
        assertEquals(cur, flow.resumable())
        assertEquals(2, flow.done(cur))
        flow.resume(cur)
        assertEquals(Place.Resume(cur, "button:recirc"), flow.place)
        flow.resumeNow()
        flow.back()
        onStep("button:ac")
        assertTrue(flow.doneBefore)
        flow.home()
        chosen(h)
        flow.open(cur); flow.proceed()
        assertTrue("its latest start is known too", flow.place is Place.Again)
        flow.startAgain()
        assertEquals(0, flow.done(cur))
        flow.home()
        chosen(l)
        flow.resume(cur); flow.resumeNow()
        assertTrue(flow.place is Place.Start)
        flow.proceed()
        assertTrue(flow.place is Place.Again)
        while (true) (queue.removeFirstOrNull() ?: break).run()
        assertEquals("1", answers("start")["again"])
        assertEquals("11:0>1", answers("button:ac")["changed"])
    }

    @Test fun `without tests is known too, however slow the disk is`() {
        atHome()
        flow.open(xp); flow.changing()
        slow = true
        carryOn()
        flow.home()
        flow.resume(xp); flow.resumeNow()
        onStep("snapshot")
        assertTrue(flow.run!!.withoutTests)
    }

    // M2

    private fun atRaw() {
        atHome(strange, Flow.OTHER_CAR)
        flow.open(cur)
        flow.proceed()
        assertTrue(flow.place is Place.Raw)
    }

    @Test fun `CONTINUE waits for the tick to be saved, and records what is in force`() {
        atRaw()
        car.saves = false
        flow.tickRaw(strange)
        flow.rawDone()
        assertTrue(flow.rawLeaving)
        assertTrue(flow.place is Place.Raw)
        later(1_000)
        car.set(raw = true); flow.update()
        onStep("snapshot")
        assertTrue("raw ANSWER full raw data=true" in said)
    }

    @Test fun `or for 3 s`() {
        atRaw()
        car.saves = false
        flow.tickRaw(strange)
        flow.rawDone()
        later(2_999)
        assertTrue(flow.place is Place.Raw)
        later(1)
        onStep("snapshot")
        assertTrue("raw ANSWER full raw data=false" in said)
        car.set(raw = true); flow.update()
        assertEquals("and it is recorded if it comes after that", "raw SIGNAL full raw data=true", said.last())
    }

    @Test fun `a second tap before it is saved takes it back`() {
        atRaw()
        car.saves = false
        flow.tickRaw(strange)
        flow.tickRaw(strange)
        assertEquals(listOf("raw true", "raw false"), car.did.takeLast(2))
        flow.rawDone()
        onStep("snapshot")
    }

    @Test fun `it can be taken back on any step`() {
        atRaw()
        flow.tickRaw(strange)
        flow.rawDone()
        flow.turnOffRaw()
        assertEquals("raw false", car.did.last())
        flow.update()
        assertEquals("raw SIGNAL full raw data=false", said.last())
    }

    @Test fun `after another id in between the tick is asked for again`() {
        atRaw()
        flow.rawDone()
        car.set(id = h, raw = false); flow.update()
        flow.goOn()
        id(strange)
        assertEquals(Place.Raw(cur, Step.Snapshot), flow.place)
    }

    // M3

    @Test fun `an added run knows which id it was when they began to change it`() {
        atHome()
        flow.addRun(); flow.drafts["run"] = "Mine"; flow.saveRun()
        flow.open(SectionId.added(1))
        assertFalse(flow.unchanged(l))
        flow.changing()
        assertEquals(StartView.MATCH, view())
        assertTrue("still the one from before", flow.unchanged(flow.live))
        id(h)
        assertFalse(flow.unchanged(flow.live))
        id(l)
        assertTrue(flow.unchanged(flow.live))
        flow.home()
        flow.open(SectionId.added(1))
        assertFalse(flow.unchanged(l))
    }

    // M4

    @Test fun `without tests is asked once more`() {
        atHome()
        flow.open(xp)
        flow.changing()
        flow.carryOn()
        assertEquals(Place.Sure(Place.Start(xp)), flow.place)
        assertNull(progress.outcome(xp, "start"))
        flow.back()
        assertEquals(Place.Start(xp), flow.place)
        flow.carryOn()
        id(25)
        flow.sure()
        assertEquals("it came meanwhile", Place.Start(xp), flow.place)
        assertEquals(StartView.MATCH, view())
        id(l)
        carryOn()
        onStep("snapshot")
        assertTrue(flow.run!!.withoutTests)
    }

    // M6

    @Test fun `an added run can be renamed until something is recorded in it`() {
        atHome()
        for (n in listOf("One", "Two")) { flow.addRun(); flow.drafts["run"] = n; flow.saveRun() }
        val two = SectionId.added(2)
        assertFalse(flow.mayRename(cur))
        assertFalse(flow.mayRename(ctsH))
        assertTrue(flow.mayRename(two))
        flow.open(two)
        flow.rename()
        assertEquals(Place.Rename(two), flow.place)
        assertEquals("Two", flow.drafts["run"])
        flow.drafts["run"] = " "
        flow.saveRun()
        assertTrue(flow.nameMissing)
        flow.drafts["run"] = "Second"
        flow.saveRun()
        assertEquals(Place.Start(two), flow.place)
        assertEquals(listOf("One", "Second"), progress.addedRuns)
        flow.changing()
        flow.home()
        assertFalse("a section of it was recorded", flow.mayRename(two))
        flow.open(two)
        flow.rename()
        assertTrue(flow.place is Place.Start)
    }

    // M7

    @Test fun `the car and the details can be changed from Home`() {
        atHome()
        flow.more()
        flow.changeDetails()
        flow.drafts["details.car"] = "Two"
        flow.drafts["details.year"] = "2011"
        flow.saveDetails()
        assertEquals(Place.More, flow.place)
        assertEquals(mapOf("car" to "Two", "year" to "2011"), progress.answers(SectionId.NOTES, "details"))
        flow.drafts["details.car"] = "an old draft"
        flow.changeDetails()
        assertEquals("what is saved is shown", "Two", flow.drafts["details.car"])
        flow.drafts["details.car"] = ""
        flow.drafts["details.year"] = ""
        flow.saveDetails()
        assertEquals("taken out again", emptyMap<String, String>(), progress.answers(SectionId.NOTES, "details"))
        flow.changeCar()
        assertEquals(Place.WhichCar, flow.place)
        flow.chooseCar(Flow.OTHER_CAR)
        assertEquals(Place.More, flow.place)
        assertEquals("other", progress.profileKey)
        flow.changeCar()
        flow.back()
        assertEquals(Place.More, flow.place)
        flow.back()
        assertEquals(Place.Home, flow.place)
    }

    // K4

    @Test fun `with the original lost nothing is ever verified`() {
        store.load()
        progress.loseOriginal()
        store.setProfile("cts-bnr")
        car.set(id = l, section = null)
        flow.isHeadUnit = true
        flow.shown(true)
        flow.update(); settle()
        assertEquals(Place.Home, flow.place)
        assertTrue(flow.originalLost)
        assertEquals(Note.LOST, flow.note(l))
        flow.open(ctsH); flow.changing(); id(h); settle(); flow.proceed()
        skipAll()
        assertEquals(Place.PutBack, flow.place)
        for (i in listOf(l, h, 25)) { id(i); later(1_000) }
        assertNull(progress.restored(ctsH))
        flow.saidSo()
        assertEquals(Restored.SAID_SO, progress.restored(ctsH))
        assertEquals(Place.Home, flow.place)
    }

    // ---- what the first touch of a section is like ----

    private fun inputs() = said.filter { it.startsWith("input ") }

    @Test fun `the first touch of each section is written, with numbers only, and no other`() {
        atHome()
        flow.firstTouch(1, 4098, 0, 1)
        assertEquals("nothing is recorded there", emptyList<String>(), inputs())
        flow.open(cur); flow.proceed()
        flow.firstTouch(1, 4098, 0, 1)
        flow.firstTouch(0, 4098, 2049, 2)
        later(60_000)
        flow.firstTouch(3, 8194, 0, 1)
        assertEquals(listOf("input SIGNAL tool=1 source=4098 flags=0 pointers=1"), inputs())
        flow.home()
        flow.firstTouch(1, 4098, 0, 1)
        flow.open(SectionId.AUDIO); flow.beginSection()
        flow.firstTouch(0, 20_482, 2, 1)
        assertEquals("input SIGNAL tool=0 source=20482 flags=2 pointers=1", inputs().last())
        assertEquals(2, inputs().size)
        flow.home()
        flow.resume(cur); flow.resumeNow()
        flow.firstTouch(1, 4098, 0, 3)
        assertEquals("the same section, begun once more", 3, inputs().size)
    }

    @Test fun `a touch that comes before the section is recorded does not count as its first`() {
        atHome()
        car.outcome = null
        flow.open(cur); flow.proceed()
        flow.firstTouch(1, 4098, 0, 1)
        car.answer(com.chrisuthe.carsurvey.StartOutcome.STARTED)
        car.set(section = null) // The engine has not begun it yet.
        flow.firstTouch(2, 4098, 0, 1)
        car.set(section = cur)
        flow.firstTouch(3, 4098, 0, 1)
        assertEquals(listOf("input SIGNAL tool=3 source=4098 flags=0 pointers=1"), inputs())
    }

    @Test fun `what it is like changes nothing`() {
        inCurrent()
        val before = flow.drawn()
        car.did.clear()
        flow.firstTouch(0, 0, 4095, 9)
        assertEquals(before, flow.drawn())
        assertEquals(emptyList<String>(), car.did)
        assertEquals(0, car.sent.size)
    }
}
