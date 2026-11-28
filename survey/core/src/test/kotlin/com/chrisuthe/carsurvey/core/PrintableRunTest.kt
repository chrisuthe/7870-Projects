package com.chrisuthe.carsurvey.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.Timeout
import java.util.concurrent.TimeUnit

class PrintableRunTest {
    @get:Rule val timeout: Timeout = Timeout(30, TimeUnit.SECONDS)

    private fun le(units: IntArray) = units.flatMap { listOf(it and 0xFF, it shr 8) }.toIntArray()
    private fun be(units: IntArray) = units.flatMap { listOf(it shr 8, it and 0xFF) }.toIntArray()

    @Test fun `8 printable bytes are a run and 7 are not`() {
        assertFalse(hasPrintableRun(IntArray(7) { 0x41 }))
        assertTrue(hasPrintableRun(IntArray(8) { 0x41 }))
        assertFalse(hasPrintableRun(IntArray(0)))
    }

    @Test fun `the byte range is 20 to 7E`() {
        assertTrue(hasPrintableRun(IntArray(8) { 0x20 }))
        assertTrue(hasPrintableRun(IntArray(8) { 0x7E }))
        assertFalse(hasPrintableRun(IntArray(8) { 0x1F }))
        assertFalse(hasPrintableRun(IntArray(8) { 0x7F })) // 4 units of 0x7F7F, too short for a unit run
        assertFalse(hasPrintableRun(IntArray(8) { 0x80 }))
    }

    @Test fun `a broken run does not count`() {
        assertFalse(hasPrintableRun(intArrayOf(65, 66, 67, 68, 69, 70, 71, 0, 72, 73, 74, 75, 76, 77, 78)))
        assertTrue(hasPrintableRun(intArrayOf(0, 1, 65, 66, 67, 68, 69, 70, 71, 72, 2)))
    }

    @Test fun `a run of one value counts, padding included`() {
        assertTrue(hasPrintableRun(IntArray(8) { 0x30 }))
        assertTrue(hasPrintableRun(IntArray(10) { 0x20 }))
    }

    @Test fun `16 bit units, both orders, from any byte offset`() {
        val text = "Jane Doe".map { it.code }.toIntArray()
        for (pad in 0..3) {
            val prefix = IntArray(pad) { 0xFF }
            assertTrue("LE at $pad", hasPrintableRun(prefix + le(text)))
            assertTrue("BE at $pad", hasPrintableRun(prefix + be(text)))
            assertFalse("7 LE at $pad", hasPrintableRun(prefix + le(text.copyOf(7))))
            assertFalse("7 BE at $pad", hasPrintableRun(prefix + be(text.copyOf(7))))
        }
        val scripts = listOf("Žižkovič", "Владимир", "ひらがなカタカナ", "北京市朝阳区建国", "대한민국서울시강")
        for (s in scripts) {
            assertEquals(8, s.length)
            val u = s.map { it.code }.toIntArray()
            assertTrue(s, hasPrintableRun(le(u)))
            assertTrue(s, hasPrintableRun(be(u)))
        }
    }

    @Test fun `the unit ranges`() {
        val ranges = listOf(
            0x20..0x7E, 0xA0..0x17F, 0x400..0x4FF, 0x3040..0x30FF, 0x4E00..0x9FFF, 0xAC00..0xD7A3,
        )
        for (u in 0..0xFFFF) {
            assertEquals("unit ${u.toString(16)}", ranges.any { u in it }, isPrintableUnit(u))
        }
    }
}
