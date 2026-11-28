package com.chrisuthe.carsurvey.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.Timeout
import java.util.concurrent.TimeUnit

class RegistrationTest {
    @get:Rule val timeout: Timeout = Timeout(30, TimeUnit.SECONDS)

    @Test fun `the table is the spec's`() {
        val expected = mapOf(
            0 to (1..57).filter { it !in setOf(28, 35, 37, 49) },
            1 to (0..60).toList(),
            4 to (1..120).filter { it != 82 },
            7 to (0..206).toList() + (1000..1060).toList(),
            8 to (0..60).toList() + 500,
            15 to (0..60).toList(),
        )
        assertEquals(expected, Registration.MODULES)
    }

    @Test fun `an id change registers every module 7 code again except 1000, 1019 and 1052`() {
        val codes = Registration.onIdChange()
        assertEquals((0..206).toList() + (1001..1060).filter { it != 1019 && it != 1052 }, codes)
        assertTrue(1031 in codes)
        assertFalse(1000 in codes || 1019 in codes || 1052 in codes)
    }

    @Test fun `the table cannot be changed by a caller`() {
        assertThrows(UnsupportedOperationException::class.java) {
            (Registration.MODULES as MutableMap<Int, List<Int>>)[2] = listOf(1)
        }
        for (codes in Registration.MODULES.values) {
            assertThrows(UnsupportedOperationException::class.java) { (codes as MutableList<Int>).add(35) }
        }
        assertFalse(2 in Registration.MODULES)
    }
}
