package com.chrisuthe.carsurvey.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class ProfilesTest {
    private val cts = Profiles.forId(1507707)!!

    @Test fun `the CTS profile is exactly this`() {
        assertEquals(setOf(1507707, 1573243), cts.ids); assertEquals(10, cts.command)
        assertEquals(setOf(2, 3, 9, 10, 23, 25), cts.ns)
        assertEquals(listOf("temp_up", "temp_down", "fan_up", "fan_down", "ac", "recirc"), cts.touches.map { it.key })
    }

    @Test fun `every suggested run says how its entry is found`() {
        for (r in cts.runs) assertTrue(r.key, r.hint.startsWith("In the list, look for the maker ") && r.hint.endsWith("."))
        assertTrue("low version (L)" in cts.runs.first { it.key == "cts_l" }.hint)
        assertTrue("high version (H)" in cts.runs.first { it.key == "cts_h" }.hint)
    }

    @Test fun `no profile for any other id`() {
        for (id in listOf(2687350, 379, 25, 1507706, 852347, 0, -1)) assertNull(Profiles.forId(id))
    }

    @Test fun `no two profiles share an id`() =
        assertEquals(Profiles.ALL.sumOf { it.ids.size }, Profiles.ALL.flatMap { it.ids }.toSet().size)

    @Test fun `a key is of one profile, is not that of no profile, and says something`() {
        Profiles.check(Profiles.ALL)
        Profiles.check(listOf(cts, cts.copy(key = "x", ids = setOf(1))))
        fun refused(vararg all: CarProfile) = assertThrows(IllegalArgumentException::class.java) { Profiles.check(all.toList()) }
        refused(cts, cts.copy(ids = setOf(1)))
        refused(cts, cts.copy(key = "x"))
        for (key in listOf("other", Profiles.OTHER, "", " ", "\t")) refused(cts.copy(key = key))
    }

    @Test fun `what the touch tests look at is never masked at a profile's ids`() {
        for (p in Profiles.ALL) for (id in p.ids) {
            val f = PrivacyFilter().apply { onConnected(); onId(id) }
            for (code in p.touches.map { it.code } + p.stopCodes.keys) assertFalse("$id $code", f.masks(7, code, Int.MAX_VALUE))
        }
    }

    @Test fun `a profile cannot set the CAN id or use code 6`() {
        for (c in listOf(1000, 1001, 6, -1)) assertThrows(IllegalArgumentException::class.java) { cts.copy(command = c) }
    }

    @Test fun `nothing else can be built`() {
        for (n in -1..60) if (n !in cts.ns) assertThrows(IllegalArgumentException::class.java) { GatedCommand(cts, n, 1) }
        assertThrows(IllegalArgumentException::class.java) { GatedCommand(cts, 3, 2) }
    }

    @Test fun `suggested runs expect the right ids`() {
        val run = cts.runs.associateBy { it.key }
        assertTrue(run.getValue("cts_l").expects(1507707))
        assertFalse(run.getValue("cts_l").expects(1573243))
        assertTrue(run.getValue("cts_h").expects(1573243))
        assertFalse(run.getValue("cts_h").expects(1507707))
        for (id in listOf(1573243, 379, 25, 0, -1)) assertFalse(run.getValue("cts_l").expects(id))
        assertTrue(run.getValue("xp").expects(25))
        assertTrue(run.getValue("xp").expects(131097))
        assertTrue(run.getValue("xp").expects(589849))
        assertFalse(run.getValue("xp").expects(1507707))
        assertFalse(run.getValue("xp").expects(26))
    }
}
