package com.chrisuthe.carsurvey.core

import com.chrisuthe.carsurvey.core.Refusal.*
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class SendGateTest {
    private val cts = Profiles.ALL.single()
    private fun touch(key: String) = cts.touches.single { it.key == key }
    private val fan_up = touch("fan_up")
    private val temp_up = touch("temp_up")
    private val idle = PressStatus(open = false, lockedOut = false, stopped = false, undoAllowed = null, lastPressAtMs = null)
    private fun undoable(test: TouchTest) = idle.copy(undoAllowed = test)

    /** Connected on a profile id, everything confirmed, no signal live, no GPS. Allows fan_up at [NOW]. */
    private inner class Rig(id: Int? = L, confirms: Set<Confirm> = cts.confirms, var car: String? = cts.key) {
        val state = VehicleState()
        val gate = SendGate(state) { car }

        init {
            state.onConnected()
            if (id != null) v(1000, id)
            gate.confirm(confirms, NOW)
        }

        fun v(code: Int, x: Int) = state.onValue(7, code, intArrayOf(x))

        /** Makes [x] the live value of [code], whatever [x] is. */
        fun live(code: Int, x: Int) { v(code, x + 1); v(code, x) }

        fun press(test: TouchTest = fan_up, status: PressStatus = idle, at: Long = NOW) = gate.press(test, status, at)
        fun undo(of: TouchTest = fan_up, status: PressStatus = undoable(of), at: Long = NOW) = gate.undo(of, status, at)
    }

    private fun ready() = Rig()
    private fun rig(build: Rig.() -> Unit) = Rig().apply(build)
    private fun withId(id: Int) = Rig(id = id)
    private fun connectedNoId() = Rig(id = null)
    private fun confirmedAllBut(c: Confirm) = Rig(confirms = cts.confirms - c)

    private fun assertRefused(why: Refusal, result: GateResult) = assertEquals(GateResult.Refused(why), result)
    private fun assertRefused(why: Refusal, rig: Rig) = assertRefused(why, rig.press())
    private fun allowed(result: GateResult): GateResult.Allowed {
        assertTrue("expected Allowed but was $result", result is GateResult.Allowed)
        return result as GateResult.Allowed
    }

    // What Allowed carries

    @Test fun `ready is allowed`() = assertEquals(10, (ready().press(fan_up) as GateResult.Allowed).n)

    @Test fun `both profile ids allow every touch, and say what was allowed`() {
        for (id in listOf(L, H)) for (t in cts.touches) {
            val a = allowed(withId(id).press(t))
            assertSame(cts, a.profile); assertEquals(t, a.test); assertFalse(a.isUndo); assertEquals(id, a.id)
            assertEquals(t.n, a.n)
            val u = allowed(withId(id).undo(t))
            assertSame(cts, u.profile); assertEquals(t, u.test); assertTrue(u.isUndo); assertEquals(id, u.id)
            assertEquals(t.undoN, u.n)
        }
    }

    @Test fun `an allowed result cannot be copied into another`() {
        val names = GateResult.Allowed::class.java.methods.map { it.name }
        assertTrue(names.none { it.startsWith("copy") || it.startsWith("component") })
    }

    // What a refusal names

    private fun signal(result: GateResult) = (result as GateResult.Refused).signal

    @Test fun `a refusal by a live signal names it and what it was, for press and undo`() {
        val cases = listOf(
            Triple(VETO_AUTO, 49, 1), Triple(VETO_FAN, 21, 7), Triple(VETO_TEMP, 27, 300), Triple(VETO_TEMP, 27, -1),
            Triple(VETO_POWER, 10, 0), Triple(MOVING, 1031, 5), Triple(MOVING, 1031, -1),
        )
        for ((why, code, value) in cases) {
            val r = rig { live(code, value) }
            assertRefused(why, r)
            assertEquals("$why", LiveSignal(code, value), signal(r.press()))
            val undo = r.undo()
            if (why == VETO_FAN || why == VETO_TEMP) allowed(undo) else {
                assertRefused(why, undo)
                assertEquals("$why", LiveSignal(code, value), signal(undo))
            }
        }
    }

    @Test fun `of more than one it names the one that decided`() {
        val r = rig { live(49, 1); live(21, 7); live(10, 0) }
        assertRefused(VETO_AUTO, r)
        assertEquals(LiveSignal(49, 1), signal(r.press()))
        r.live(1031, 60)
        assertRefused(MOVING, r)
        assertEquals(LiveSignal(1031, 60), signal(r.press()))
    }

    @Test fun `every other refusal names none`() {
        val none = listOf(
            connectedNoId().press(), withId(25).press(), Rig(car = "other").press(), ready().press(fan_up.copy(n = 23)), ready().undo(status = idle),
            ready().press(status = idle.copy(open = true)), ready().press(status = idle.copy(lockedOut = true)), ready().press(status = idle.copy(stopped = true)),
            confirmedAllBut(Confirm.PARKED).press(), ready().press(status = idle.copy(lastPressAtMs = NOW)), rig { state.onGps(5f, NOW) }.press(),
        )
        for (r in none) assertEquals("$r", null, signal(r))
        val both = rig { state.onGps(5f, NOW); live(1031, 60) }
        assertEquals("the speed of GPS decided", null, signal(both.press()))
    }

    // Connection and id

    @Test fun `never connected and disconnected are refused`() {
        val s = VehicleState(); val g = SendGate(s) { cts.key }; g.confirm(cts.confirms, NOW)
        assertRefused(NOT_CONNECTED, g.press(fan_up, idle, NOW))
        assertRefused(NOT_CONNECTED, g.undo(fan_up, undoable(fan_up), NOW))
        assertRefused(NOT_CONNECTED, rig { state.onDisconnected() })
        assertRefused(NOT_CONNECTED, rig { state.onDisconnected(); gate.confirm(cts.confirms, NOW) })
    }

    @Test fun `every id but two is refused`() {
        for (id in listOf(2687350, 379, 25, 1507706, 1573244, 852347)) assertRefused(WRONG_ID, withId(id))
    }

    @Test fun `every chosen car with every id, press and undo`() {
        for (car in listOf(null, "", "other", "CTS-BNR", "cts-bnr ", cts.key)) for (id in listOf(L, H, 25, 2687350)) for (t in cts.touches) {
            val r = Rig(id = id, car = car)
            for (result in listOf(r.press(t), r.undo(t))) {
                if (id !in cts.ids) assertRefused(WRONG_ID, result)
                else if (car != cts.key) assertRefused(WRONG_CAR, result)
                else allowed(result)
            }
        }
    }

    @Test fun `the chosen car is asked for each time`() {
        val r = ready()
        allowed(r.press())
        r.car = "other"
        assertRefused(WRONG_CAR, r.press()); assertRefused(WRONG_CAR, r.undo())
        r.car = null
        assertRefused(WRONG_CAR, r.press()); assertRefused(WRONG_CAR, r.undo())
        r.car = cts.key
        allowed(r.press()); allowed(r.undo())
    }

    @Test fun `another car comes after the id and before everything else`() {
        val r = Rig(car = "other")
        val status = PressStatus(open = true, lockedOut = true, stopped = true, undoAllowed = null, lastPressAtMs = NOW)
        assertRefused(WRONG_CAR, r.press(fan_up.copy(n = 23), status))
        r.v(1000, 25); assertRefused(WRONG_ID, r.press())
        r.state.onDisconnected(); assertRefused(NOT_CONNECTED, r.press())
    }

    @Test fun `no id yet is refused`() = assertRefused(WRONG_ID, connectedNoId())

    @Test fun `the profile is the one for the id now, not the original id`() {
        val s = VehicleState(originalId = L); val g = SendGate(s) { cts.key }
        s.onConnected(); g.confirm(cts.confirms, NOW)
        assertRefused(WRONG_ID, g.press(fan_up, idle, NOW))
        s.onValue(7, 1000, intArrayOf(25)); g.confirm(cts.confirms, NOW)
        assertRefused(WRONG_ID, g.press(fan_up, idle, NOW))
    }

    // Confirmation

    @Test fun `five of six confirmations is not confirmed`() =
        Confirm.entries.forEach { assertRefused(NOT_CONFIRMED, confirmedAllBut(it)) }

    @Test fun `never confirmed is refused`() {
        val s = VehicleState(); s.onConnected(); s.onValue(7, 1000, intArrayOf(L))
        assertRefused(NOT_CONFIRMED, SendGate(s) { cts.key }.press(fan_up, idle, NOW))
    }

    @Test fun `confirmation lasts ten minutes`() {
        allowed(ready().press(at = NOW + 600_000))
        assertRefused(NOT_CONFIRMED, ready().press(at = NOW + 600_001))
    }

    @Test fun `a confirmation from the future is not one`() =
        assertRefused(NOT_CONFIRMED, ready().press(at = NOW - 1))

    @Test fun `confirming again restarts the ten minutes`() {
        val r = rig { gate.confirm(cts.confirms, NOW + 500_000) }
        allowed(r.press(at = NOW + 1_100_000))
        assertRefused(NOT_CONFIRMED, r.press(at = NOW + 1_100_001))
        assertRefused(NOT_CONFIRMED, r.press(at = NOW + 499_999)) // the first confirmation is gone
    }

    @Test fun `a later partial or empty confirmation replaces a full one`() {
        assertRefused(NOT_CONFIRMED, rig { gate.confirm(cts.confirms - Confirm.PARKED, NOW) })
        assertRefused(NOT_CONFIRMED, rig { gate.confirm(emptySet(), NOW) })
        // Two halves do not add up
        assertRefused(NOT_CONFIRMED, confirmedAllBut(Confirm.PARKED).apply { gate.confirm(setOf(Confirm.PARKED), NOW) })
        allowed(rig { gate.confirm(emptySet(), NOW); gate.confirm(cts.confirms, NOW) }.press())
    }

    @Test fun `changing the caller's set afterwards does not change the confirmation`() {
        val items = (cts.confirms - Confirm.PARKED).toMutableSet()
        val r = Rig(confirms = items)
        items.add(Confirm.PARKED)
        assertRefused(NOT_CONFIRMED, r)
    }

    @Test fun `confirmation dies with an id change and back`() {
        val r = ready()
        r.v(1000, H); assertRefused(NOT_CONFIRMED, r)
        r.v(1000, L); assertRefused(NOT_CONFIRMED, r)
        r.gate.confirm(cts.confirms, NOW); allowed(r.press())
    }

    @Test fun `confirmation dies with a reconnect`() {
        assertRefused(NOT_CONFIRMED, rig { state.onDisconnected(); state.onConnected(); v(1000, L) })
        // Reconnected with no disconnect seen
        assertRefused(NOT_CONFIRMED, rig { state.onConnected(); v(1000, L) })
    }

    @Test fun `confirming before the id arrives does not count`() =
        assertRefused(NOT_CONFIRMED, connectedNoId().apply { v(1000, L) })

    @Test fun `a repeated id report keeps the confirmation`() { allowed(rig { v(1000, L) }.press()) }

    @Test fun `any state change during a check refuses`() {
        val changes = listOf<Rig.() -> Unit>(
            { v(1000, H) },
            { v(1000, H); v(1000, L) },
            { state.onDisconnected() },
            { state.onDisconnected(); state.onConnected(); v(1000, L) },
        )
        for (change in changes) {
            for (code in cts.limits.map { it.code } + cts.speedCode) {
                val r = ready()
                val fired = r.duringLiveRead(code) { r.change() }
                assertRefused(NOT_CONFIRMED, r.press())
                assertTrue("live($code) was never read", fired())
            }
            val r = ready()
            val fired = r.duringLiveRead(cts.speedCode) { r.change() }
            assertRefused(NOT_CONFIRMED, r.undo())
            assertTrue(fired())
        }
    }

    /** Runs [change] once, inside the gate's read of live([code]), by swapping VehicleState's set of live codes. */
    private fun Rig.duringLiveRead(code: Int, change: () -> Unit): () -> Boolean {
        var fired = false
        val field = VehicleState::class.java.getDeclaredField("liveCodes").apply { isAccessible = true }
        field.set(state, object : HashSet<Int>() {
            override fun contains(element: Int): Boolean {
                if (element == code && !fired) { fired = true; change() }
                return super.contains(element)
            }
        })
        return { fired }
    }

    // Motion

    private fun withGps(speed: Float, ageMs: Long) = rig { state.onGps(speed, NOW - ageMs) }

    @Test fun `gps motion refuses, stale gps does not`() {
        assertRefused(MOVING, withGps(1.34f, 4999))
        assertRefused(MOVING, withGps(1.34f, 0))
        assertRefused(MOVING, withGps(30f, 4999))
        allowed(withGps(1.34f, 5000).press())
        allowed(withGps(30f, 5000).press())
        allowed(withGps(1.33f, 4999).press())
        allowed(withGps(0f, 0).press())
    }

    @Test fun `a nonsense gps speed refuses while the fix counts`() {
        for (speed in listOf(Float.NaN, -0.01f, -1f, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY)) {
            assertRefused(MOVING, withGps(speed, 4999))
            allowed(withGps(speed, 5000).press())
        }
    }

    @Test fun `a gps fix from the future is current`() {
        assertRefused(MOVING, withGps(1.34f, -1))
        assertRefused(MOVING, withGps(1.34f, -60_000))
        allowed(withGps(1.33f, -60_000).press())
    }

    @Test fun `bus speed refuses only when live`() {
        assertRefused(MOVING, rig { v(1031, 5) })
        assertRefused(MOVING, rig { v(1031, 200) })
        assertRefused(MOVING, rig { v(1031, -1) })
        allowed(ready().press())
        allowed(rig { v(1031, 4) }.press())
        allowed(rig { v(1031, 0) }.press())
        allowed(rig { live(1031, 0) }.press())
    }

    // Spacing

    private fun pressedAt(ms: Long) = idle.copy(lastPressAtMs = ms)

    @Test fun `spacing is two seconds`() {
        assertRefused(TOO_SOON, ready().press(status = pressedAt(NOW - 1999)))
        allowed(ready().press(status = pressedAt(NOW - 2000)))
        assertRefused(TOO_SOON, ready().press(status = pressedAt(NOW)))
    }

    @Test fun `a last press in the future is too soon`() {
        assertRefused(TOO_SOON, ready().press(status = pressedAt(NOW + 1)))
        assertRefused(TOO_SOON, ready().press(status = pressedAt(NOW + 60_000)))
    }

    // Vetoes

    @Test fun `vetoes apply only to live signals`() {
        assertRefused(VETO_AUTO, rig { v(49, 1) })
        assertRefused(VETO_FAN, rig { v(21, 1) })
        assertRefused(VETO_FAN, rig { v(21, 6) })
        assertRefused(VETO_TEMP, rig { v(27, 179) })
        assertRefused(VETO_TEMP, rig { v(27, 281) })
        assertRefused(VETO_TEMP, rig { v(27, -1) })
        assertRefused(VETO_POWER, rig { v(10, 1); v(10, 0) })
        allowed(ready().press())
        // Reported and out of range, but not live
        for (code in listOf(21, 27, 10)) allowed(rig { v(code, 0) }.press())
    }

    @Test fun `every live value inside its range is allowed`() {
        for (fan in 2..5) allowed(rig { live(21, fan) }.press())
        for (temp in listOf(180, 181, 279, 280)) allowed(rig { live(27, temp) }.press())
        allowed(rig { live(49, 0); live(21, 3); live(27, 220); live(10, 1); live(1031, 0) }.press())
    }

    @Test fun `every sentinel vetoes every limit`() {
        for (l in cts.limits) for (s in cts.sentinels) assertRefused(vetoOf(l.veto), rig { live(l.code, s) })
    }

    @Test fun `a sentinel inside the allowed range is still outside it`() {
        val limit = Limit(27, -5..5, Veto.TEMP)
        assertTrue(limit.refuses(-1, setOf(-1, -2)))
        assertTrue(limit.refuses(-2, setOf(-1, -2)))
        assertFalse(limit.refuses(-3, setOf(-1, -2)))
        assertFalse(limit.refuses(5, setOf(-1, -2)))
        assertTrue(limit.refuses(6, setOf(-1, -2)))
    }

    private fun vetoOf(veto: Veto) = when (veto) {
        Veto.AUTO -> VETO_AUTO
        Veto.FAN -> VETO_FAN
        Veto.TEMP -> VETO_TEMP
        Veto.POWER -> VETO_POWER
    }

    // Press status and the list

    @Test fun `open, locked out and stopped refuse`() {
        assertRefused(PRESS_OPEN, ready().press(status = idle.copy(open = true)))
        assertRefused(LOCKED_OUT, ready().press(status = idle.copy(lockedOut = true)))
        assertRefused(STOPPED, ready().press(status = idle.copy(stopped = true)))
    }

    @Test fun `a test that is not exactly the profile's is not on the list`() {
        val wrong = listOf(
            fan_up.copy(n = 23), fan_up.copy(n = 1), fan_up.copy(undoN = 23), fan_up.copy(code = 27),
            fan_up.copy(direction = -1), fan_up.copy(key = "x"), fan_up.copy(label = "x"),
        )
        for (t in wrong) {
            assertRefused(NOT_ON_LIST, ready().press(t))
            assertRefused(NOT_ON_LIST, ready().undo(t))
        }
        allowed(ready().press(fan_up.copy()))
    }

    // Undo

    @Test fun `undo at the edge is allowed`() {
        assertEquals(9, allowed(rig { live(21, 6) }.undo(fan_up)).n)
        assertEquals(2, allowed(rig { live(27, 285) }.undo(temp_up)).n)
        // Both limits are skipped, whichever press is being undone
        assertEquals(9, allowed(rig { live(27, 285); live(21, 1) }.undo(fan_up)).n)
    }

    @Test fun `undo still needs everything else`() {
        assertRefused(VETO_AUTO, rig { live(49, 1) }.undo())
        assertRefused(VETO_POWER, rig { live(10, 0) }.undo())
        assertRefused(MOVING, rig { state.onGps(1.34f, NOW) }.undo())
        assertRefused(MOVING, rig { v(1031, 5) }.undo())
        assertRefused(WRONG_ID, withId(25).undo())
        assertRefused(WRONG_ID, connectedNoId().undo())
        assertRefused(NOT_CONNECTED, rig { state.onDisconnected() }.undo())
        assertRefused(NOT_CONFIRMED, confirmedAllBut(Confirm.PARKED).undo())
        assertRefused(NOT_CONFIRMED, ready().undo(at = NOW + 600_001))
        assertRefused(NOT_CONFIRMED, rig { v(1000, H); v(1000, L) }.undo())
        assertRefused(LOCKED_OUT, ready().undo(status = undoable(fan_up).copy(lockedOut = true)))
        assertRefused(PRESS_OPEN, ready().undo(status = undoable(fan_up).copy(open = true)))
        assertRefused(TOO_SOON, ready().undo(status = undoable(fan_up).copy(lastPressAtMs = NOW - 1999)))
        allowed(ready().undo(status = undoable(fan_up).copy(lastPressAtMs = NOW - 2000)))
    }

    @Test fun `undo works while stopped, once named`() {
        val stopped = undoable(fan_up).copy(stopped = true)
        assertEquals(9, allowed(ready().undo(fan_up, stopped)).n)
        assertRefused(NOT_ON_LIST, ready().undo(temp_up, stopped))
        assertRefused(STOPPED, ready().press(fan_up, stopped))
    }

    @Test fun `undo of nothing named is not on the list`() {
        assertRefused(NOT_ON_LIST, ready().undo(fan_up, idle))
        assertRefused(NOT_ON_LIST, ready().undo(fan_up, undoable(temp_up)))
    }

    @Test fun `a named undo does not change what a press needs`() {
        assertEquals(10, allowed(ready().press(fan_up, undoable(temp_up))).n)
        assertRefused(VETO_FAN, rig { live(21, 6) }.press(fan_up, undoable(fan_up)))
    }

    // Order

    @Test fun `the first failing condition is the one reported`() {
        // Everything wrong at once; fixing each in turn uncovers the next.
        val r = Rig(confirms = emptySet())
        r.state.onDisconnected()
        r.state.onGps(30f, NOW)
        val notListed = fan_up.copy(n = 23)
        var status = PressStatus(open = true, lockedOut = true, stopped = true, undoAllowed = null, lastPressAtMs = NOW)
        assertRefused(NOT_CONNECTED, r.press(notListed, status))
        r.state.onConnected(); assertRefused(WRONG_ID, r.press(notListed, status))
        r.v(1000, 25); assertRefused(WRONG_ID, r.press(notListed, status))
        r.v(1000, L); r.live(49, 1); r.live(21, 6); r.live(27, 285); r.live(10, 0)
        assertRefused(NOT_ON_LIST, r.press(notListed, status))
        assertRefused(LOCKED_OUT, r.press(fan_up, status))
        status = status.copy(lockedOut = false); assertRefused(PRESS_OPEN, r.press(fan_up, status))
        status = status.copy(open = false); assertRefused(STOPPED, r.press(fan_up, status))
        status = status.copy(stopped = false); assertRefused(NOT_CONFIRMED, r.press(fan_up, status))
        r.gate.confirm(cts.confirms, NOW); assertRefused(TOO_SOON, r.press(fan_up, status))
        status = status.copy(lastPressAtMs = null); assertRefused(MOVING, r.press(fan_up, status))
        r.state.onGps(0f, NOW); assertRefused(VETO_AUTO, r.press(fan_up, status))
        r.live(49, 0); assertRefused(VETO_FAN, r.press(fan_up, status))
        r.live(21, 3); assertRefused(VETO_TEMP, r.press(fan_up, status))
        r.live(27, 220); assertRefused(VETO_POWER, r.press(fan_up, status))
        r.live(10, 1); allowed(r.press(fan_up, status))
    }

    @Test fun `bus speed comes before the vetoes`() = assertRefused(MOVING, rig { v(1031, 5); v(49, 1); v(21, 6) })

    private companion object {
        const val L = 1507707
        const val H = 1573243
        const val NOW = 10_000_000L
    }
}
