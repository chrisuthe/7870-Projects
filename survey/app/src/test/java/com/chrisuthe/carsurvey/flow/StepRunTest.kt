package com.chrisuthe.carsurvey.flow

import com.chrisuthe.carsurvey.core.Step
import com.chrisuthe.carsurvey.core.StepKind
import com.chrisuthe.carsurvey.flow.StepRun.Phase
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.Timeout

class StepRunTest {
    @get:Rule val timeout: Timeout = Timeout.seconds(30)

    private val said = ArrayList<String>()
    private fun run(step: Step, busy: Set<Int> = emptySet()) =
        StepRun(step, busy) { k, t -> said += "$k $t" }.also { it.begin(0) }

    @Test fun `seconds count down to 1 and then to 0`() {
        assertEquals(listOf(5, 5, 4, 1, 1, 0, 0), listOf(0L, 1L, 1_000L, 4_000L, 4_999L, 5_000L, 9_000L).map { secondsLeft(5_000, it) })
    }

    @Test fun `a button from the tap through 5 seconds to the answer`() {
        val r = run(Step.PhysicalButton("fan_up"))
        assertEquals(Phase.READY, r.phase)
        r.tick(60_000, true)
        assertEquals("nothing runs before the tap", Phase.READY, r.phase)
        r.onValue(21, 2, 3, 60_000)
        r.answer("YES", 60_000)
        r.go(100_000, 5)
        r.onValue(21, 3, 4, 102_000)
        r.onValue(21, 4, 5, 105_000)
        r.onValue(21, 5, 6, 105_001)
        r.tick(104_999, true)
        assertEquals(Phase.WATCHING, r.phase)
        r.tick(105_000, true)
        assertEquals(Phase.ASKING, r.phase)
        r.next(); r.go(105_000, 5); r.write("x", 105_000)
        assertEquals(Phase.ASKING, r.phase)
        r.answer("NOT_SURE", 106_000)
        assertEquals(Phase.DONE, r.phase)
        assertEquals(mapOf("changed" to "21:3>5", "followed" to "NOT_SURE"), r.answers)
        assertEquals(
            listOf(
                "START Fan up button",
                "PROMPT Press the fan up button once, on the car. Use the car's own button, not this screen.",
                "SIGNAL changed=21:3>5",
                "PROMPT Did the climate display on the head unit change to match?",
                "ANSWER followed=NOT_SURE",
            ),
            said,
        )
    }

    @Test fun `units are watched twice, until DONE, then asked about`() {
        val r = run(Step.Units)
        r.go(0, 5); r.onValue(37, 0, 1, 30_000); r.done(30_000, true)
        assertEquals(Phase.READY, r.phase)
        assertEquals(listOf("Signal 37: 0 -> 1"), r.seen!!.shown())
        r.go(40_000, 5); r.onValue(37, 1, 0, 41_000); r.done(44_000, true)
        r.answer("F", 45_000)
        assertEquals(mapOf("changed" to "37:0>1", "changed2" to "37:1>0", "setting" to "F"), r.answers)
    }

    @Test fun `DONE is taken after 3 s, and the watch ends by itself after 60`() {
        val r = run(Step.Units)
        r.go(0, 5)
        r.done(2_999, true)
        assertEquals(Phase.WATCHING, r.phase)
        r.done(3_000, true)
        assertEquals(Phase.READY, r.phase)
        r.go(10_000, 5)
        r.onValue(1, 0, 1, 70_000)
        r.tick(69_999, true)
        assertEquals(Phase.WATCHING, r.phase)
        r.tick(70_000, true)
        assertEquals(Phase.ASKING, r.phase)
        assertEquals("1:0>1", r.answers["changed2"])
        val b = run(Step.PhysicalButton("ac"))
        b.go(0, 5); b.done(4_000, true)
        assertEquals("a button has no DONE", Phase.WATCHING, b.phase)
    }

    @Test fun `what comes after DONE does not count`() {
        val r = run(Step.Body("tailgate"))
        r.go(0, 5); r.onValue(1, 0, 1, 5_000); r.done(10_000, true); r.onValue(1, 1, 2, 10_001)
        assertEquals("1:0>1", r.answers["changed"])
    }

    @Test fun `nothing ends without the car`() {
        val r = run(Step.PhysicalButton("ac"))
        r.go(0, 5); r.tick(5_000, false)
        assertEquals(Phase.INTERRUPTED, r.phase)
        val u = run(Step.Units)
        u.go(0, 5); u.done(5_000, false)
        assertEquals(Phase.INTERRUPTED, u.phase)
        val s = run(Step.Snapshot)
        s.tick(0, true); s.tick(20_000, false)
        assertEquals(Phase.INTERRUPTED, s.phase)
        assertEquals(emptyMap<String, String>(), s.answers)
    }

    @Test fun `the second half at another id starts the step again`() {
        val r = run(Step.Units)
        r.go(0, 5); r.onValue(37, 0, 1, 10); r.done(4_000, true)
        assertEquals(5, r.id)
        r.go(5_000, 6)
        assertEquals(Phase.READY, r.phase)
        assertEquals(emptyMap<String, String>(), r.answers)
        assertNull(r.seen)
        assertNull(r.id)
        r.go(6_000, 6); r.done(9_000, true)
        assertEquals(6, r.id)
    }

    @Test fun `climate off and on takes 10 s each, with a note between`() {
        val r = run(Step.ClimateOffOn, busy = setOf(1032))
        r.go(0, 5)
        r.onValue(10, 1, 0, 9_999); r.onValue(1032, 1, 2, 5); r.tick(9_999, true)
        assertEquals(Phase.WATCHING, r.phase)
        r.tick(10_000, true)
        assertEquals(Phase.WRITING, r.phase)
        r.write("  31 F \n", 10_000)
        assertEquals(Phase.READY, r.phase)
        r.go(20_000, 5); r.onValue(10, 0, 1, 21_000); r.tick(30_000, true)
        assertEquals("what changed is shown", Phase.RESULT, r.phase)
        r.next()
        assertEquals(Phase.DONE, r.phase)
        assertEquals(mapOf("changed" to "10:1>0", "busy" to "1032:1>2", "note" to "31 F", "changed2" to "10:0>1"), r.answers)
    }

    @Test fun `an empty note is none`() {
        val r = run(Step.ClimateOffOn)
        r.go(0, 5); r.tick(10_000, true); r.write(" ", 10_000)
        assertNull(r.answers["note"])
        assertEquals(Phase.READY, r.phase)
    }

    @Test fun `lights take 10 s, and what takes time has DONE`() {
        for (action in listOf("headlights_on", "headlights_off")) {
            val r = run(Step.Body(action))
            r.go(0, 5); r.done(9_000, true); r.tick(9_999, true)
            assertEquals(Phase.WATCHING, r.phase)
            r.tick(10_000, true)
            assertEquals(Phase.RESULT, r.phase)
            assertEquals(mapOf("changed" to "none"), r.answers)
        }
        for (action in listOf("door_front_left", "tailgate", "rev", "reverse")) {
            val r = run(Step.Body(action))
            r.go(0, 5); r.done(50_000, true)
            assertEquals(if (action == "reverse") Phase.ASKING else Phase.RESULT, r.phase)
        }
        val r = run(Step.Body("reverse"))
        r.go(0, 5); r.done(9_000, true)
        r.answer("YES", 9_000)
        assertEquals(mapOf("changed" to "none", "camera" to "YES"), r.answers)
    }

    @Test fun `the snapshot starts and ends by itself after 20 s`() {
        val r = run(Step.Snapshot)
        r.tick(0, false)
        assertEquals("it waits for the car", Phase.READY, r.phase)
        r.tick(0, true)
        assertEquals(Phase.WATCHING, r.phase)
        repeat(30) { r.onValue(1032, 1, 2, 5_000L + it * 100) } // 5.0 to 7.9: from 5.0 on is 15 s before the end
        r.tick(19_999, true)
        assertEquals(Phase.WATCHING, r.phase)
        r.tick(20_000, true)
        assertEquals(Phase.DONE, r.phase)
        assertEquals(mapOf("busy" to "1032"), r.answers)
    }

    @Test fun `an interruption ends the watch, and only a watch`() {
        for (step in listOf(Step.Snapshot, Step.Units)) {
            val r = run(step)
            r.go(0, 5); r.tick(0, true)
            r.onBreak(1_000)
            assertEquals(Phase.INTERRUPTED, r.phase)
            r.tick(60_000, true); r.go(60_000, 5); r.next(); r.answer("F", 60_000)
            assertEquals(Phase.INTERRUPTED, r.phase)
            assertEquals(emptyMap<String, String>(), r.answers)
            r.again(70_000)
            assertEquals(Phase.READY, r.phase)
        }
        val r = run(Step.Units)
        r.onBreak(1)
        assertEquals(Phase.READY, r.phase)
        r.go(10, 5); r.onBreak(5)
        assertEquals("one from before the tap", Phase.WATCHING, r.phase)
        r.onBreak(60_011)
        assertEquals("one from after the end", Phase.WATCHING, r.phase)
    }

    @Test fun `what came before an interruption does not count`() {
        val r = run(Step.Body("rev"))
        r.go(0, 5); r.onValue(50, 1, 2, 10); r.onBreak(20); r.again(30)
        r.go(40, 5); r.done(10_040, true)
        assertEquals("none", r.answers["changed"])
    }
}
