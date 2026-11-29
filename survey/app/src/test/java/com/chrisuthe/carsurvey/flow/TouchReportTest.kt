package com.chrisuthe.carsurvey.flow

import com.chrisuthe.carsurvey.core.Answer
import com.chrisuthe.carsurvey.core.DeviceFacts
import com.chrisuthe.carsurvey.core.Report
import com.chrisuthe.carsurvey.core.StopReason
import com.chrisuthe.carsurvey.core.TouchEvent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Every way a press can end, from the taps to the line in the report: what was sent never looks as if it was not. */
class TouchReportTest : TouchRig() {
    private fun report(rig: TouchRig = this): List<String> {
        rig.progress.seenId(cur, l)
        val device = DeviceFacts("build", "display", null, null, emptyList(), emptyList())
        return Report.text(rig.progress, rig.flow.snap.survey, device, emptyList()).lines()
    }

    /** The line of one test, with what belongs to it. */
    private fun line(label: String = "Temperature up", rig: TouchRig = this): String {
        val all = report(rig)
        val at = all.indexOfFirst { ": $label |" in it }
        if (at < 0) return "nothing at all"
        return (listOf(all[at]) + all.drop(at + 1).takeWhile { it.startsWith("    ") }).joinToString(" ") { it.trim() }
    }

    private val sent = "Temperature up | sent | 220 > 225"

    @Test fun answered() {
        atTest(); press(); finish(220, 225); t.answer(Answer.YES)
        assertEquals("WORKED: $sent | answered YES | stop none | no undo id: $l", line())
    }

    @Test fun `answered NO, with the signal moved`() {
        atTest(); press(); finish(220, 225); t.answer(Answer.NO)
        assertEquals("SIGNAL ONLY (signal moved, car did not): $sent | answered NO | stop none | no undo id: $l", line())
    }

    @Test fun `answered YES, without a signal, and nothing at all`() {
        atTest(); press(); finish(220, null); t.answer(Answer.YES); t.next()
        press(tests[1]); finish(220, null, test = tests[1]); t.answer(Answer.NO)
        assertTrue(line(), line().startsWith("CAR ONLY (car moved, no signal): Temperature up | sent | 220 > ? | answered YES"))
        assertTrue(line("Temperature down").startsWith("NOTHING: Temperature down | sent | 220 > ? | answered NO"))
    }

    @Test fun `not answered`() {
        atTest(); press(); finish(220, 225)
        flow.home()
        assertEquals("UNSURE: $sent | no answer | stop none | no undo id: $l why: not answered", line())
    }

    @Test fun `in the watch, and HOME in it`() {
        atTest(); press()
        assertEquals("UNSURE: Temperature up | may have been sent | ? > ? | no answer | stop none | no undo id: $l why: being watched", line())
        flow.home()
        assertEquals("UNSURE: Temperature up | may have been sent | ? > ? | no answer | stop none | no undo id: $l why: being watched", line())
        finish(220, 225)
        assertEquals("UNSURE: $sent | no answer | stop none | no undo id: $l why: not answered", line())
    }

    @Test fun `undone after the answer`() {
        atTest(); press(); finish(220, 225); allowUndo(); t.answer(Answer.YES)
        t.takeBack(); accepted(undo = true)
        assertEquals("WORKED: $sent | answered YES | stop none | undo may have been sent id: $l", line())
        finish(225, 220, undo = true)
        assertEquals("WORKED: $sent | answered YES | stop none | undo sent, signal moved id: $l", line())
    }

    @Test fun `undone before the answer`() {
        atTest(); press(); finish(220, 225); allowUndo()
        t.takeBack(); accepted(undo = true)
        assertEquals("UNSURE: $sent | no answer | stop none | undo may have been sent id: $l why: undo being watched", line())
        finish(225, null, undo = true)
        assertEquals("UNSURE: $sent | no answer | stop none | undo sent, signal did not move id: $l why: not answered", line())
        t.answer(Answer.YES)
        assertEquals("WORKED: $sent | answered YES | stop none | undo sent, signal did not move id: $l", line())
    }

    @Test fun `undone before the answer, and left`() {
        atTest(); press(); finish(220, 225); allowUndo()
        t.takeBack(); accepted(undo = true); finish(225, 220, undo = true)
        flow.home()
        assertEquals("UNSURE: $sent | no answer | stop none | undo sent, signal moved id: $l", line())
    }

    @Test fun `cut, and cut with a stop`() {
        atTest(); press(); finish(220, null, cut = true)
        assertEquals("UNSURE: Temperature up | may have been sent | 220 > ? | no answer | stop none | no undo id: $l why: interrupted", line())
        t.again(); confirmed0()
        press(); finish(220, 225, StopReason.DEFROST, cut = true)
        assertEquals("UNSURE: Temperature up | may have been sent | 220 > 225 | no answer | stop DEFROST | no undo id: $l why: interrupted", line())
    }

    /** Nothing was really broken here, so it is still confirmed. */
    private fun confirmed0() { if (t.page == TestPage.CONFIRM) confirmed() }

    @Test fun `not watched`() {
        atTest(); press()
        said(TouchEvent.NotWatched(test, false, false, no))
        assertEquals("UNSURE: Temperature up | may have been sent | ? > ? | no answer | stop none | no undo id: $l why: not watched", line())
    }

    @Test fun `killed in the watch, before and after it was opened again`() {
        atTest(); press()
        val next = another()
        assertTrue(line(rig = next).startsWith("UNSURE: Temperature up | may have been sent"))
        next.resume()
        val expected = "UNSURE: Temperature up | may have been sent | ? > ? | no answer | stop none | no undo id: $l why: killed in the watch"
        assertEquals(expected, line(rig = next))
        assertEquals("NOT SENT: Temperature down | skipped id: $l why: stopped", line("Temperature down", next))
        assertTrue(report(next).any { "stopped: killed in the watch" in it })
    }

    @Test fun `killed before what is known of the press was saved, it was sent all the same`() {
        atTest(); press()
        val next = another { p -> p.mark(cur, "touch:temp_up", com.chrisuthe.carsurvey.core.Outcome.SKIPPED, emptyMap()) }
        next.resume()
        assertTrue(line(rig = next), line(rig = next).startsWith("UNSURE: Temperature up | may have been sent | ? > ?"))
        // And with nothing saved of it at all, which only the order of two saves decides.
        val none = another { it.forget("touch:temp_up") }
        none.resume()
        assertEquals("UNSURE: Temperature up | may have been sent | ? > ? | no answer | stop none | no undo id: $l why: killed in the watch", line(rig = none))
    }

    @Test fun `killed in the watch of the undo`() {
        atTest(); press(); finish(220, 225); allowUndo()
        t.takeBack(); accepted(undo = true)
        val next = another()
        next.resume()
        assertEquals("UNSURE: $sent | no answer | stop none | undo may have been sent id: $l why: killed in the undo", line(rig = next))
    }

    @Test fun `killed right after the tap on UNDO`() {
        atTest(); press(); finish(220, 225); allowUndo()
        t.takeBack()
        val open = another()
        open.resume()
        assertEquals("UNSURE: $sent | no answer | stop none | undo may have been sent id: $l why: killed in the undo", line(rig = open))
        t.answer(Answer.YES)
    }

    @Test fun `also if it was answered, and nothing that was known is taken away`() {
        atTest(); press(); finish(220, 225); allowUndo(); t.answer(Answer.YES)
        t.takeBack()
        val next = another()
        next.resume()
        assertEquals("WORKED: $sent | answered YES | stop none | undo may have been sent id: $l", line(rig = next))
        assertTrue(next.t.stopped(cur))
    }

    @Test fun `an undo that is known to have been sent stays so when another is killed`() {
        atTest(); press(); finish(220, 225); allowUndo(); t.answer(Answer.YES)
        t.takeBack(); accepted(undo = true); finish(225, 220, undo = true)
        val known = "WORKED: $sent | answered YES | stop none | undo sent, signal moved id: $l"
        assertEquals(known, line())
        t.next(); flow.back(); t.again()
        press(); finish(220, 225); allowUndo()
        t.takeBack()
        val next = another()
        next.resume()
        assertEquals("and the press that it was of is not missing", known.replace(" id:", " againMaybe: true id:"), line(rig = next))
    }

    @Test fun `the bus threw, for the press and for the undo`() {
        atTest(); press(); finish(220, null, failed = true)
        val told = "Temperature up | sent, error: may not have arrived | 220 > ?"
        assertEquals("UNSURE: $told | no answer | stop none | no undo id: $l why: not answered", line())
        t.answer(Answer.NO)
        assertEquals("UNSURE: $told | answered NO | stop none | no undo id: $l", line())
        t.next()
        press(tests[1]); finish(225, 220, test = tests[1]); allowUndo(tests[1]); t.answer(Answer.YES)
        t.takeBack(); accepted(tests[1], undo = true); finish(220, null, test = tests[1], undo = true, failed = true)
        assertTrue(line("Temperature down"), "| undo may have been sent, signal did not move" in line("Temperature down"))
    }

    @Test fun `cut, and skipped later, it still may have been sent`() {
        atTest(); press(); finish(220, null, cut = true)
        flow.home(); resume(); confirmed()
        t.skip()
        assertEquals("UNSURE: Temperature up | may have been sent | 220 > ? | no answer | stop none | no undo id: $l why: interrupted, skipped", line())
        assertTrue(flow.back())
        t.skip()
        assertTrue(line(), line().endsWith("why: interrupted, skipped"))
    }

    @Test fun `failed and not watched, and killed before anything was said`() {
        atTest(); press()
        said(TouchEvent.NotWatched(test, false, true, no))
        assertEquals("UNSURE: Temperature up | sent, error: may not have arrived | ? > ? | no answer | stop none | no undo id: $l why: not watched", line())
    }

    @Test fun `killed right after the tap on SEND`() {
        atTest()
        later(2_000)
        t.send()
        val next = another()
        next.resume()
        assertEquals("UNSURE: Temperature up | may have been sent | ? > ? | no answer | stop none | no undo id: $l why: killed in the watch", line(rig = next))
    }

    @Test fun `skipped later, one way or the other`() {
        atTest(); press(); finish(220, 225)
        flow.home(); resume(); confirmed()
        t.skip()
        assertEquals("UNSURE: $sent | no answer | stop none | no undo id: $l why: skipped", line())
    }

    @Test fun `skipped with all of them`() {
        atTest(); press(); finish(220, 225)
        flow.home(); resume()
        t.skipAll()
        assertEquals("UNSURE: $sent | no answer | stop none | no undo id: $l why: skipped all", line())
        assertEquals("NOT SENT: Fan up | skipped id: $l why: skipped all", line("Fan up"))
    }

    @Test fun `skipped because of the stop of another`() {
        atTest(); press(); finish(220, 225)
        t.answer(Answer.YES); t.next()
        press(tests[1]); finish(225, 220, test = tests[1])
        flow.home(); resume()
        assertTrue(flow.back())
        t.again(); confirmed()
        press(); finish(220, 215, StopReason.WRONG_WAY)
        val told = "Temperature down | sent | 225 > 220 | no answer | stop none | no undo"
        assertEquals("UNSURE: $told id: $l why: stopped", line("Temperature down"))
        assertTrue("the old answers, as it was not answered again", line().startsWith("WORKED: $sent"))
    }

    @Test fun `stopped, answered and not`() {
        atTest(); press(); finish(220, 215, StopReason.WRONG_WAY)
        val told = "Temperature up | sent | 220 > 215"
        assertEquals("UNSURE: $told | no answer | stop WRONG_WAY | no undo id: $l why: not answered", line())
        t.answer(Answer.YES)
        assertEquals("WORKED: $told | answered YES | stop WRONG_WAY | no undo id: $l", line())
        assertEquals("NOT SENT: Fan up | skipped id: $l why: stopped", line("Fan up"))
        assertTrue(report().any { "stopped: WRONG_WAY" in it })
    }

    @Test fun `not sent is the only one that says so`() {
        atTest(); press()
        said(TouchEvent.NotSent(test, false, no))
        assertEquals("NOT SENT: Temperature up | skipped id: $l why: not sent", line())
        t.skip()
        assertEquals("NOT SENT: Temperature up | skipped id: $l why: skipped", line())
    }

    @Test fun `not sent the second time, the first one is still said`() {
        atTest(); press(); finish(220, 225)
        flow.home(); resume(); confirmed()
        press()
        assertTrue(line().startsWith("UNSURE: Temperature up | may have been sent | ? > ?"))
        said(TouchEvent.NotSent(test, false, no))
        assertEquals("UNSURE: $sent | no answer | stop none | no undo id: $l why: not answered", line())
    }

    @Test fun `an undo that was not sent`() {
        atTest(); press(); finish(220, 225); allowUndo()
        t.takeBack(); accepted(undo = true)
        said(TouchEvent.NotSent(test, true, no))
        assertEquals("UNSURE: $sent | no answer | stop none | no undo id: $l why: not answered", line())
    }

    @Test fun `killed in a press that repeats an answered test, and in its undo, without opening the run`() {
        atTest(); press(); finish(220, 225); allowUndo(); t.answer(Answer.YES)
        later(2_000)
        t.takeBack()
        assertEquals("WORKED: $sent | answered YES | stop none | undo may have been sent id: $l", line(rig = another()))
        accepted(undo = true)
        assertEquals("WORKED: $sent | answered YES | stop none | undo may have been sent id: $l", line(rig = another()))
        finish(225, 220, undo = true)
        t.next(); flow.back(); t.again(); later(2_000)
        t.send()
        val known = "WORKED: $sent | answered YES | stop none | undo sent, signal moved againMaybe: true id: $l"
        assertEquals(known, line(rig = another()))
        accepted()
        assertEquals(known, line(rig = another()))
        val next = another()
        assertTrue(report(next).any { "stopped: killed in the watch" in it })
        assertEquals("NOT SENT: Fan up | skipped id: $l why: stopped", line("Fan up", next))
    }

    @Test fun `a repeated press that was left at its question is not missing`() {
        atTest(); press(); finish(220, 225); t.answer(Answer.YES)
        t.again(); press(); finish(225, 230)
        flow.home()
        assertEquals("WORKED: $sent | answered YES | stop none | no undo againMaybe: true id: $l", line())
        resume(); flow.back(); t.again(); confirmed(); press(); finish(230, 235); t.answer(Answer.YES)
        assertEquals("WORKED: Temperature up | sent | 230 > 235 | answered YES | stop none | no undo id: $l", line())
    }

    @Test fun `with the answers of an earlier round it still says that`() {
        atTest(); press(); finish(220, 225); t.answer(Answer.YES); t.next()
        repeat(5) { t.skip() }
        flow.back(); flow.open(cur); flow.allAgain(); flow.proceed()
        skipSteps(); t.begin(); confirmed()
        press()
        val next = another()
        next.resume()
        assertTrue(line(rig = next).startsWith("WORKED: $sent"))
        assertTrue(report(next).any { "stopped: killed in the watch" in it })
    }

    @Test fun `the dead streak and no effect`() {
        atTest(); press(); finish(220, null); t.answer(Answer.NO); t.next()
        press(tests[1]); finish(220, null, test = tests[1]); t.answer(Answer.NO)
        t.stopTests()
        assertEquals("NOT SENT: Fan up | skipped id: $l why: no effect", line("Fan up"))
        assertTrue(line().startsWith("NOTHING: Temperature up | sent"))
    }
}
