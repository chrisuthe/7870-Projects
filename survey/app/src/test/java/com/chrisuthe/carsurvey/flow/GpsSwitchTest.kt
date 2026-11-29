package com.chrisuthe.carsurvey.flow

import com.chrisuthe.carsurvey.core.Refusal
import com.chrisuthe.carsurvey.core.SectionId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** When the GPS is on, and what comes of it: by itself, and in the flow. */
class GpsSwitchTest : TouchRig() {
    private val told = ArrayList<Pair<Float, Float?>>()
    private val switch by lazy { GpsSwitch(gps, { now }) { mps, accuracy -> told += mps to accuracy } }

    @Test fun `it is on only on the screen, in a section, and where there is one`() {
        for (n in 0 until 8) {
            gps.ready = n and 1 != 0
            switch.update(onScreen = n and 2 != 0, section = n and 4 != 0)
            assertEquals("$n", n == 7, gps.on)
        }
        assertEquals(listOf("start"), gps.did)
    }

    @Test fun `it is started once, and stopped for each reason`() {
        gps.ready = true
        repeat(3) { switch.update(onScreen = true, section = true) }
        assertEquals(listOf("start"), gps.did)
        val reasons = listOf<() -> Unit>(
            { switch.update(onScreen = false, section = true) },
            { switch.update(onScreen = true, section = false) },
            { gps.ready = false; switch.update(onScreen = true, section = true) },
        )
        for (why in reasons) {
            gps.did.clear()
            repeat(2) { why() }
            assertEquals(listOf("stop"), gps.did)
            gps.ready = true
            switch.update(onScreen = true, section = true)
            assertEquals(listOf("stop", "start"), gps.did)
        }
    }

    @Test fun `it does not ask for what it cannot use, so that nothing is asked in the background`() {
        switch.update(onScreen = false, section = true)
        switch.update(onScreen = true, section = false)
        assertEquals(0, gps.asked)
    }

    @Test fun `what comes is handed on, but nothing after it was stopped`() {
        gps.ready = true
        switch.update(onScreen = true, section = true)
        val first = gps.out!!
        first(1.5f, 4f)
        first(2f, null)
        switch.update(onScreen = false, section = true)
        first(9f, 1f)
        switch.update(onScreen = true, section = true)
        first(9f, 1f)
        gps.out!!(3f, 5f)
        assertEquals(listOf(1.5f to 4f, 2f to null, 3f to 5f), told)
    }

    @Test fun `one that fails is not asked again and again, only after something changed`() {
        gps.ready = true
        gps.fails = true
        repeat(20) { switch.update(onScreen = true, section = true) }
        assertEquals(listOf("start"), gps.did)
        assertFalse(switch.gives)
        switch.update(onScreen = false, section = true)
        assertEquals("nothing to stop", listOf("start"), gps.did)
        gps.fails = false
        switch.update(onScreen = true, section = true)
        assertTrue(gps.on)
    }

    @Test fun `it gives something as long as the gate would look at it`() {
        gps.ready = true
        assertFalse(switch.gives)
        switch.update(onScreen = true, section = true)
        assertFalse("not yet", switch.gives)
        gps.out!!(0f, null)
        assertTrue(switch.gives)
        now += 4_999
        assertTrue(switch.gives)
        now += 1
        assertFalse(switch.gives)
        gps.out!!(0f, null)
        switch.update(onScreen = true, section = false)
        assertFalse(switch.gives)
        switch.update(onScreen = true, section = true)
        assertFalse("that one was of before", switch.gives)
    }

    // In the flow

    @Test fun `from the start of a section to its end`() {
        gps.ready = true
        atHome()
        later(1_000)
        assertFalse(gps.on)
        flow.open(cur)
        assertFalse(gps.on)
        flow.proceed(); flow.update()
        assertTrue(gps.on)
        gps.out!!(3f, 2f)
        assertEquals(listOf(3f to 2f), car.speeds)
        flow.home(); flow.update()
        assertFalse(gps.on)
    }

    @Test fun `also when the section ends by itself, whatever it is`() {
        gps.ready = true
        inCurrent(); flow.update()
        assertTrue(gps.on)
        car.set(section = null); flow.update()
        assertFalse(gps.on)
        for (s in listOf(SectionId.DRIVE, SectionId.AUDIO, SectionId.RADIO)) {
            car.set(section = s); flow.update()
            assertTrue(gps.on)
            car.state = null; flow.update()
            assertFalse("there is no engine", gps.on)
            car.set(id = l)
        }
    }

    @Test fun `leaving the app stops it at once, and coming back starts it`() {
        gps.ready = true
        inCurrent(); flow.update()
        flow.shown(false)
        assertFalse(gps.on)
        flow.update()
        assertFalse("not in the background, whatever happens there", gps.on)
        flow.shown(true)
        assertTrue(gps.on)
    }

    @Test fun `the permission goes, or the GPS is switched off`() {
        gps.ready = true
        inCurrent(); flow.update()
        gps.ready = false; flow.update()
        assertFalse(gps.on)
        gps.ready = true; flow.update()
        assertTrue(gps.on)
    }

    @Test fun `the introduction of the touch tests says when nothing looks at the speed`() {
        val line = "GPS is off, so the app cannot check that the car is standing still. Make sure that it is."
        atTests()
        assertTrue(text(), line in text())
        val noSignal = "GPS has no signal yet, so the app cannot check that the car is standing still. Make sure that it is."
        gps.ready = true; flow.update()
        assertTrue("on, and there is no speed yet", noSignal in text() && line !in text())
        gps.out!!(0f, 3f)
        assertFalse(text(), line in text() || noSignal in text())
        later(5_000)
        assertTrue(text(), noSignal in text() && line !in text())
        gps.ready = false; flow.update()
        assertTrue(text(), line in text() && noSignal !in text())
    }

    @Test fun `off, on without a signal, and seen`() {
        assertEquals(SpeedState.OFF, switch.state)
        gps.ready = true
        switch.update(onScreen = true, section = true)
        assertEquals(SpeedState.NO_SIGNAL, switch.state)
        gps.out!!(0f, null)
        assertEquals(SpeedState.SEEN, switch.state)
        now += 5_000
        assertEquals(SpeedState.NO_SIGNAL, switch.state)
        switch.update(onScreen = true, section = false)
        assertEquals(SpeedState.OFF, switch.state)
        gps.fails = true
        switch.update(onScreen = true, section = true)
        assertEquals("it could not be started", SpeedState.OFF, switch.state)
    }

    @Test fun `who is refused for moving knows what to do`() {
        val words = Words.refusal(Refusal.MOVING)
        assertTrue(words, "wait a moment and tap again" in words)
    }
}
