package com.chrisuthe.carsurvey.flow

import com.chrisuthe.carsurvey.core.Confirm
import com.chrisuthe.carsurvey.core.Profiles
import com.chrisuthe.carsurvey.flow.Finger.Contact
import com.chrisuthe.carsurvey.flow.Finger.End
import com.chrisuthe.carsurvey.flow.Finger.No
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.Timeout

class FingerTest {
    @get:Rule val timeout: Timeout = Timeout.seconds(30)

    private val f = Finger()
    private fun at(ms: Long) = Contact(finger = true, covered = false, inside = true, fingers = 1, atMs = ms)
    private fun no(why: No) = End.Refused(why)

    private fun tap(down: Contact = at(0), vararg moves: Contact, up: Contact = at(100)): End? {
        f.down(down)
        moves.forEach { f.move(it) }
        return f.up(up)
    }

    @Test fun `down and up inside, with one finger`() {
        assertEquals(End.Taken, tap())
        assertEquals("a slow finger is still a finger", End.Taken, tap(up = at(3_000)))
        assertEquals(End.Taken, tap(at(0), at(50), at(60), up = at(80)))
    }

    @Test fun `nothing before the up, and once`() {
        f.down(at(0))
        f.move(at(1_000))
        assertEquals(End.Taken, f.up(at(2_000)))
        assertNull(f.up(at(2_100)))
    }

    @Test fun `an up without a down is no tap`() {
        assertNull(f.up(at(100)))
        f.move(at(50))
        assertNull(f.up(at(100)))
        f.down(at(0)); f.cancel()
        assertNull("Android took it away", f.up(at(100)))
    }

    @Test fun `too long`() {
        assertEquals(no(No.TOO_LONG), tap(up = at(3_001)))
        assertEquals("time that goes back", no(No.TOO_LONG), tap(at(500), up = at(100)))
    }

    @Test fun `slipped off, also if it came back`() {
        val out = at(50).copy(inside = false)
        assertEquals(no(No.SLIPPED), tap(at(0), out, up = at(100)))
        assertEquals(no(No.SLIPPED), tap(up = out))
    }

    @Test fun `a window over it, at the down, in between or at the up`() {
        val c = at(50).copy(covered = true)
        assertEquals(no(No.COVERED), tap(c))
        assertEquals(no(No.COVERED), tap(at(0), c))
        assertEquals(no(No.COVERED), tap(up = c))
    }

    @Test fun `a second finger`() {
        assertEquals(no(No.SECOND), tap(at(0), at(50).copy(fingers = 2)))
        assertEquals(no(No.SECOND), tap(at(0).copy(fingers = 2)))
    }

    @Test fun `not a finger`() {
        assertEquals(no(No.NOT_A_FINGER), tap(at(0).copy(finger = false)))
        assertEquals(no(No.NOT_A_FINGER), tap(up = at(100).copy(finger = false)))
    }

    @Test fun `the first reason is the one that is said, and a new tap starts anew`() {
        assertEquals(no(No.SECOND), tap(at(0), at(50).copy(fingers = 2), at(60).copy(inside = false), up = at(9_000)))
        assertEquals(End.Taken, tap())
    }

    @Test fun `each has a plain sentence and something for the record`() {
        assertEquals(No.entries.size, No.entries.map { it.text }.toSet().size)
        assertEquals(No.entries.size, No.entries.map { it.log }.toSet().size)
        for (n in No.entries - No.PAGE_CHANGED - No.TOO_SOON) assertTrue(n.text.startsWith("That did not count: "))
        assertEquals("The page changed while your finger was on the button. Tap again.", No.PAGE_CHANGED.text)
        assertEquals("Wait two seconds, then tap again.", No.TOO_SOON.text)
    }

    @Test fun `what the tests say names no car, and every tick has words`() {
        val all = Confirm.entries.map { Words.confirm(it) } + listOf(Words.WARNING, Words.CYCLED, Words.TESTS_END, Words.MAYBE)
        assertEquals(all.size, all.toSet().size)
        for (text in all) for (p in Profiles.ALL) for (w in p.name.split(' ')) assertFalse(text, w in text)
        assertTrue("Park" in Words.confirm(Confirm.PARKED) && "brake" in Words.confirm(Confirm.PARKED))
    }
}
