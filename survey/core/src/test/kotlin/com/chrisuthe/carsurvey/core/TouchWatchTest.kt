package com.chrisuthe.carsurvey.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.Timeout
import java.util.concurrent.TimeUnit

class TouchWatchTest {
    @get:Rule val timeout: Timeout = Timeout(30, TimeUnit.SECONDS)

    private val cts = Profiles.ALL.single()
    private fun touch(key: String) = cts.touches.single { it.key == key }
    private val start = 1_000L

    private fun watch(key: String, before: Map<Int, Int>, undo: Boolean = false) =
        TouchWatch(cts, touch(key), undo, before, start)

    /** Feeds [values] for [code] at 100 ms past the press, then reads the result at 5 s. */
    private fun run(key: String, before: Map<Int, Int>, code: Int, vararg values: Int, undo: Boolean = false): TouchWatch.Result {
        val w = watch(key, before, undo)
        values.forEach { w.onValue(code, it, start + 100) }
        return w.result(start + 5000)!!
    }

    @Test fun `wrong way stops`() {
        assertEquals(StopReason.WRONG_WAY, run("temp_up", mapOf(27 to 200), 27, 195).stop)
        assertEquals(StopReason.WRONG_WAY, run("fan_down", mapOf(21 to 3), 21, 4).stop)
    }

    @Test fun `right way does not`() {
        val r = run("temp_up", mapOf(27 to 200), 27, 205)
        assertTrue(r.moved)
        assertNull(r.stop)
        assertEquals(200, r.before)
        assertEquals(205, r.after)
    }

    @Test fun `sentinels have no direction`() {
        val toSentinel = run("temp_up", mapOf(27 to 310), 27, -3)
        assertNull(toSentinel.stop)
        assertTrue(toSentinel.moved)
        val fromSentinel = run("temp_up", mapOf(27 to -2), 27, 160)
        assertNull(fromSentinel.stop)
        assertTrue(fromSentinel.moved)
    }

    @Test fun `an undo's right way is reversed`() {
        assertNull(run("fan_up", mapOf(21 to 4), 21, 3, undo = true).stop)
        assertEquals(StopReason.WRONG_WAY, run("fan_up", mapOf(21 to 4), 21, 5, undo = true).stop)
    }

    @Test fun `toggles have no direction`() {
        assertNull(run("ac", mapOf(11 to 1), 11, 0).stop)
        assertNull(run("ac", mapOf(11 to 0), 11, 1).stop)
    }

    @Test fun `power, defrost and auto stop`() {
        val before = mapOf(10 to 1, 15 to 0, 16 to 0, 65 to 0, 49 to 0)
        assertEquals(StopReason.POWER, run("ac", before, 10, 0).stop)
        assertEquals(StopReason.DEFROST, run("ac", before, 15, 1).stop)
        assertEquals(StopReason.DEFROST, run("ac", before, 16, 1).stop)
        assertEquals(StopReason.DEFROST, run("ac", before, 65, 1).stop)
        assertEquals(StopReason.AUTO, run("ac", before, 49, 1).stop)
    }

    @Test fun `an unchanged repeat is not a change`() {
        assertNull(run("ac", mapOf(10 to 1), 10, 1).stop)
    }

    @Test fun `after five seconds nothing counts`() {
        val w = watch("ac", mapOf(10 to 1))
        w.onValue(10, 0, start + 5001)
        assertNull(w.result(start + 5001)!!.stop)
    }

    @Test fun `a report at exactly five seconds counts`() {
        val w = watch("ac", mapOf(10 to 1))
        w.onValue(10, 0, start + 5000)
        assertEquals(StopReason.POWER, w.result(start + 5000)!!.stop)
    }

    @Test fun `a report before the press does not count`() {
        val w = watch("ac", mapOf(10 to 1))
        w.onValue(10, 0, start - 1)
        assertNull(w.result(start + 5000)!!.stop)
    }

    @Test fun `undo is allowed unless power changed`() {
        assertTrue(run("ac", mapOf(10 to 1), 10, 1).undoAllowed)
        assertTrue(run("ac", mapOf(49 to 0), 49, 1).undoAllowed)
        assertFalse(run("ac", mapOf(10 to 1), 10, 0).undoAllowed)
    }

    @Test fun `undo is refused when power changed after another stop came first`() {
        val w = watch("ac", mapOf(49 to 0, 10 to 1))
        w.onValue(49, 1, start + 100)
        w.onValue(10, 0, start + 200)
        val r = w.result(start + 5000)!!
        assertEquals(StopReason.AUTO, r.stop)
        assertFalse(r.undoAllowed)
    }

    @Test fun `a code with no known start is not a change for a stop code`() {
        assertNull(run("ac", emptyMap(), 10, 0).stop)
    }

    @Test fun `the test's own code is not moved until it differs from a known value`() {
        val first = run("ac", emptyMap(), 11, 1)
        assertFalse(first.moved)
        assertNull(first.before)
        assertEquals(1, first.after)
        val later = run("ac", emptyMap(), 11, 1, 0)
        assertTrue(later.moved)
    }

    @Test fun `first stop wins`() {
        val w = watch("ac", mapOf(49 to 0, 15 to 0))
        w.onValue(49, 1, start + 100)
        w.onValue(15, 1, start + 200)
        assertEquals(StopReason.AUTO, w.result(start + 5000)!!.stop)
    }

    @Test fun `a stop code that is also the test's code applies both rules`() {
        val both = cts.copy(stopCodes = cts.stopCodes + (27 to StopReason.AUTO))
        val w = TouchWatch(both, touch("temp_up"), false, mapOf(27 to 200), start)
        w.onValue(27, 195, start + 100)
        val r = w.result(start + 5000)!!
        assertEquals(StopReason.AUTO, r.stop)
        assertTrue(r.moved)
        assertEquals(195, r.after)
    }

    @Test fun `a stop code that is also the test's code needs a known start for both rules`() {
        val both = cts.copy(stopCodes = cts.stopCodes + (27 to StopReason.AUTO))
        val unknown = TouchWatch(both, touch("temp_up"), false, emptyMap(), start)
        unknown.onValue(27, 195, start + 100)
        assertNull(unknown.result(start + 5000)!!.stop)
    }

    @Test fun `result is null until five seconds unless stopped, then stable`() {
        val w = watch("ac", mapOf(10 to 1))
        assertNull(w.result(start + 4999))
        assertNull(w.result(start - 1))
        val atFive = w.result(start + 5000)!!
        assertEquals(atFive, w.result(start + 9000))
    }

    @Test fun `a later power change still withdraws the undo after an early stop`() {
        val w = watch("ac", mapOf(15 to 0, 10 to 1))
        w.onValue(15, 1, start + 1000)
        val early = w.result(start + 1000)!!
        assertEquals(StopReason.DEFROST, early.stop)
        assertTrue(early.undoAllowed)
        w.onValue(10, 0, start + 2000)
        val later = w.result(start + 2000)!!
        assertEquals(StopReason.DEFROST, later.stop)
        assertFalse(later.undoAllowed)
    }

    @Test fun `after and moved keep updating after an early result`() {
        val w = watch("ac", mapOf(15 to 0, 11 to 1))
        w.onValue(15, 1, start + 1000)
        val early = w.result(start + 1000)!!
        assertFalse(early.moved)
        assertNull(early.after)
        w.onValue(11, 0, start + 2000)
        val later = w.result(start + 2000)!!
        assertTrue(later.moved)
        assertEquals(0, later.after)
    }

    @Test fun `a result does not go back to null when asked with an earlier time`() {
        val w = watch("ac", mapOf(15 to 0))
        w.onValue(15, 1, start + 1000)
        assertTrue(w.result(start + 1000) != null)
        assertTrue(w.result(start - 5) != null)
        val plain = watch("ac", mapOf(10 to 1))
        assertTrue(plain.result(start + 5000) != null)
        assertTrue(plain.result(start + 10) != null)
    }

    @Test fun `after is the last report and before is the value at the press`() {
        val r = run("temp_up", mapOf(27 to 200), 27, 205, 210)
        assertEquals(200, r.before)
        assertEquals(210, r.after)
        assertNull(run("temp_up", mapOf(27 to 200), 15, 0).after)
    }

    @Test fun `direction zero never gives wrong way`() {
        val zero = touch("temp_up").copy(direction = 0)
        val w = TouchWatch(cts, zero, false, mapOf(27 to 200), start)
        w.onValue(27, 100, start + 100)
        assertNull(w.result(start + 5000)!!.stop)
    }

    @Test fun `dead streak`() {
        val a = DeadStreak()
        assertFalse(a.record(false, Answer.NO))
        assertTrue(a.record(false, Answer.NO))
        assertTrue(a.record(false, Answer.NO))
        val b = DeadStreak()
        assertFalse(b.record(false, Answer.NO))
        assertFalse(b.record(false, Answer.NOT_SURE))
        assertFalse(b.record(false, Answer.NO))
        val c = DeadStreak()
        assertFalse(c.record(false, Answer.NO))
        assertFalse(c.record(true, Answer.NO))
        assertFalse(c.record(false, Answer.NO))
        val d = DeadStreak()
        assertFalse(d.record(false, Answer.NO))
        assertFalse(d.record(false, Answer.YES))
        assertFalse(d.record(false, Answer.NO))
    }
}
