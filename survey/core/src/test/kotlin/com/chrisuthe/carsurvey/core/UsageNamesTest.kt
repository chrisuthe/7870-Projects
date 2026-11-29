package com.chrisuthe.carsurvey.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UsageNamesTest {
    @Test fun `unknown packages get stable aliases`() {
        val n = UsageNames(showAll = false)
        assertEquals(listOf("app1", "app2", "app1"), listOf("a.b", "c.d", "a.b").map(n::name))
        for (shown in listOf("com.syu.x", "com.fyt.x", "com.android.x", "com.syu.a.b")) assertEquals(shown, n.name(shown))
        for (hidden in listOf("com.syusomething", "com.fytx", "com.androidx", "com.syu", "com.android", "android", "org.com.syu.x", "Com.syu.x", "")) {
            assertTrue(hidden, n.name(hidden).startsWith("app"))
        }
        assertEquals("app2", n.name("c.d"))
    }

    @Test fun `showAll shows names`() {
        val n = UsageNames(showAll = true)
        assertEquals(listOf("a.b", "com.syu.x", "com.syusomething"), listOf("a.b", "com.syu.x", "com.syusomething").map(n::name))
    }

    // The lines of usage.jsonl

    private val own = "com.chrisuthe.carsurvey"
    private fun lines(showAll: Boolean = false, max: Int = 100) = UsageLines(showAll, own, max)
    private fun UsageLines.text() = lines(bootMs = 10, uptimeMs = 20, readMs = 30, access = true).toList()

    @Test fun `one line per event, with the time, the kind and the name, and nothing else`() {
        val u = lines()
        u.event(5, 1, "a.b"); u.event(6, 2, own); u.event(7, 23, "com.syu.ms"); u.event(8, 15, "android"); u.event(9, 26, null)
        assertEquals(
            listOf(
                """{"t":5,"type":1,"pkg":"app1"}""",
                """{"t":6,"type":2,"pkg":"com.chrisuthe.carsurvey"}""",
                """{"t":7,"type":23,"pkg":"com.syu.ms"}""",
                """{"t":8,"type":15,"pkg":"app2"}""",
                """{"t":9,"type":26}""",
                """{"boot":10,"uptime":20,"read":30,"access":true,"events":5,"cut":false,"allNames":false}""",
            ),
            u.text(),
        )
        assertEquals(5, u.events)
    }

    @Test fun `only the kinds that the tester was told about`() {
        val u = lines()
        for (type in -1..40) u.event(1, type, "x.y")
        assertEquals(
            listOf(1, 2, 15, 16, 17, 18, 23, 26, 27),
            u.text().dropLast(1).map { it.substringAfter("\"type\":").substringBefore(',').toInt() },
        )
    }

    @Test fun `a package that only begins like the own one is hidden too`() {
        val u = lines()
        u.event(1, 1, "com.chrisuthe.carsurvey2"); u.event(1, 1, "private.one"); u.event(2, 1, "com.chrisuthe.carsurvey2")
        val all = u.text().joinToString("\n")
        assertFalse(all, "private" in all || "carsurvey" in all)
        val shown = lines(showAll = true)
        shown.event(1, 1, "private.one")
        assertTrue("\"pkg\":\"private.one\"" in shown.text().first())
        assertTrue(shown.text().last(), shown.text().last().endsWith(",\"allNames\":true}"))
    }

    @Test fun `of too many only the newest, and it says so`() {
        val u = lines(max = 3)
        for (t in 1L..3L) u.event(t, 1, "a$t.b")
        assertFalse(u.cut)
        u.event(4, 1, "a4.b")
        assertTrue(u.cut)
        assertEquals(3, u.events)
        assertEquals(
            listOf(
                """{"t":2,"type":1,"pkg":"app1"}""", """{"t":3,"type":1,"pkg":"app2"}""", """{"t":4,"type":1,"pkg":"app3"}""",
                """{"boot":10,"uptime":20,"read":30,"access":true,"events":3,"cut":true,"allNames":false}""",
            ),
            u.text(),
        )
        assertEquals(200_000, UsageLines.MAX)
    }

    @Test fun `own exits in numbers, also without access`() {
        val u = lines()
        u.exit(5, 3, 9, 100)
        u.exit(6, 10, 0, 400)
        assertEquals(
            listOf(
                """{"t":5,"reason":3,"status":9,"importance":100}""",
                """{"t":6,"reason":10,"status":0,"importance":400}""",
                """{"boot":10,"uptime":20,"read":30,"access":false,"events":0,"cut":false,"allNames":false}""",
            ),
            u.lines(bootMs = 10, uptimeMs = 20, readMs = 30, access = false).toList(),
        )
    }
}
