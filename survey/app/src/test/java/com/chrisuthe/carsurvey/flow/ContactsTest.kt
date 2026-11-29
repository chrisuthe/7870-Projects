package com.chrisuthe.carsurvey.flow

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.Timeout

class ContactsTest {
    @get:Rule val timeout: Timeout = Timeout.seconds(30)

    private val c = Contacts()
    private fun down() = c.on(begins = true, count = 1)
    private fun event(count: Int) = c.on(begins = false, count = count)

    @Test fun `one contact is one`() {
        down(); event(1); event(1)
        assertFalse(c.many)
    }

    @Test fun `a palm that was there before, or comes later, makes it many`() {
        down(); event(2)
        assertTrue(c.many)
        down()
        assertFalse(c.many)
        event(1); event(2)
        assertTrue(c.many)
    }

    @Test fun `it stays so until all of them are up, also if the other is gone`() {
        down(); event(2); event(1); event(1)
        assertTrue(c.many)
        down()
        assertFalse(c.many)
    }
}
