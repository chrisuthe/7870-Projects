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

    // What it may not be used for

    private val unchecked = ", so the app cannot check that the car is standing still. Make sure that it is."

    @Test fun `what is not allowed is not off`() {
        gps.allowed = false
        assertEquals(SpeedState.NOT_ALLOWED, switch.state)
        switch.update(onScreen = true, section = true)
        assertEquals(SpeedState.NOT_ALLOWED, switch.state)
        gps.allowed = true
        assertEquals("allowed, and switched off or not there", SpeedState.OFF, switch.state)
        gps.ready = true
        switch.update(onScreen = true, section = true)
        assertEquals(SpeedState.NO_SIGNAL, switch.state)
        gps.allowed = false; gps.ready = false
        switch.update(onScreen = true, section = true)
        assertEquals("it was taken away", SpeedState.NOT_ALLOWED, switch.state)
    }

    @Test fun `the introduction of the touch tests says which of the three it is`() {
        gps.allowed = false
        atTests()
        val notAllowed = "The app may not use the speed from GPS$unchecked"
        val off = "GPS is off$unchecked"
        val noSignal = "GPS has no signal yet$unchecked"
        fun says(line: String) = assertEquals(text(), listOf(line), listOf(notAllowed, off, noSignal).filter { it in text() })
        says(notAllowed)
        gps.allowed = true; flow.update()
        says(off)
        gps.ready = true; flow.update()
        says(noSignal)
        gps.allowed = false; gps.ready = false; flow.update()
        says(notAllowed)
        assertEquals(TestPage.INTRO, t.page)
        t.begin()
        assertEquals("and it goes on all the same", TestPage.CONFIRM, t.page)
    }

    @Test fun `the passenger's page says so too, and that the drive is worth less, not that it cannot be done`() {
        fun text() = flow.drive.page().joinToString("\n") { it.text }
        val less = "the drive is worth less: there is nothing to compare the car's own speed with. Record it all the same if you like."
        val all = listOf("The app may not use the speed from GPS, so $less", "GPS is off, so $less", "GPS has no signal yet. Without it $less")
        fun says(line: String?) {
            assertEquals(text(), listOfNotNull(line), all.filter { it in text() })
            assertEquals(text(), line != null, less in text())
        }
        gps.allowed = false
        atHome()
        flow.open(SectionId.DRIVE); flow.beginSection()
        says(all[0])
        assertTrue("it is recorded as it is shown", said.any { it.startsWith("drive PROMPT") && all[0] in it && less in it })
        gps.allowed = true; flow.update()
        says(all[1])
        gps.ready = true; flow.update()
        says(all[2])
        gps.out!!(0f, 3f)
        says(null)
        later(5_000)
        says(all[2])
        gps.ready = false; gps.allowed = false; flow.update()
        flow.drive.tick(); flow.drive.start()
        assertTrue(flow.drive.driving)
        says(null)
        assertTrue("on the driving page nothing new", "Tap STOP when you are done." in text())
    }

    @Test fun `what it says is never what it was before it was asked`() {
        gps.ready = true
        atHome()
        flow.open(SectionId.DRIVE); flow.beginSection()
        assertFalse("$said", said.any { "GPS is off" in it })
        assertTrue("$said", said.any { it.startsWith("drive PROMPT") && "GPS has no signal yet" in it })
    }

    @Test fun `each thing that the passenger's page says is recorded once`() {
        gps.ready = true
        atHome()
        flow.open(SectionId.DRIVE); flow.beginSection()
        repeat(5) { flow.update() }
        assertEquals(1, said.count { it.startsWith("drive PROMPT") })
        gps.out!!(0f, 3f); repeat(5) { flow.update() }
        assertEquals(2, said.count { it.startsWith("drive PROMPT") })
        flow.drive.tick(); flow.drive.start(); repeat(5) { flow.update() }
        assertEquals(3, said.count { it.startsWith("drive PROMPT") })
        later(60_000)
        assertEquals("not while driving", 3, said.count { it.startsWith("drive PROMPT") })
    }

    @Test fun `the answer to ALLOW there changes nothing else`() {
        gps.allowed = false
        atTests()
        val place = flow.place
        flow.update()
        assertEquals(place, flow.place); assertEquals(TestPage.INTRO, t.page)
        assertEquals(0, car.sent.size); assertEquals(0, car.confirmed.size)
    }

    // The unit's own service does not answer

    private fun noAnswer(after: Long) { later(after - 1); assertFalse(flow.noAnswer); later(1); assertTrue(flow.noAnswer) }

    @Test fun `after a minute without a connection in a section it is said, and the waiting goes on`() {
        for (open in listOf<() -> Unit>(
            { flow.open(cur); flow.proceed() },
            { flow.open(SectionId.AUDIO); flow.beginSection() },
            { flow.open(SectionId.RADIO); flow.beginSection() },
            { flow.open(SectionId.DRIVE); flow.beginSection() },
        )) {
            atHome()
            open()
            assertTrue("$place", flow.recording)
            val at = flow.place
            id(null, connected = false)
            noAnswer(60_000)
            assertEquals(at, flow.place)
            assertTrue(flow.recording)
            id(l)
            assertFalse("it is back", flow.noAnswer)
            id(null, connected = false)
            assertFalse(flow.noAnswer)
            noAnswer(60_000)
            flow.home()
            assertFalse("at Home there is no section", flow.noAnswer)
            id(l); settle()
        }
    }

    private val place get() = flow.place

    @Test fun `it counts from the begin of the section`() {
        atHome()
        id(null, connected = false)
        later(300_000)
        assertFalse(flow.noAnswer)
        flow.open(SectionId.AUDIO); flow.beginSection()
        id(null, connected = false) // The rig's car connects with the start.
        noAnswer(60_000)
    }

    @Test fun `without an engine it is no different, and nobody who drives is told`() {
        atHome()
        flow.open(SectionId.DRIVE); flow.beginSection()
        id(null, connected = false)
        later(60_000)
        assertTrue(flow.noAnswer)
        flow.drive.tick(); flow.drive.start()
        assertTrue(flow.drive.driving)
        assertFalse(flow.noAnswer)
        later(60_000)
        assertFalse(flow.noAnswer)
        assertEquals(
            "The unit's own service does not answer. Restart the unit, or tap HOME and export what there is.", Words.NO_ANSWER,
        )
    }
}
