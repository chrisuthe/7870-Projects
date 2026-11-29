package com.chrisuthe.carsurvey.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class ToneWaveTest {
    private fun left(s: ShortArray) = s.filterIndexed { i, _ -> i % 2 == 0 }.map { it.toInt() }
    private fun right(s: ShortArray) = s.filterIndexed { i, _ -> i % 2 == 1 }.map { it.toInt() }

    @Test fun `left only leaves right silent, and ramps 10 ms in and out`() {
        val s = ToneWave.stereo(400, 2_000, left = true, right = false, gain = 0.5f)
        assertEquals("2 s of two channels", 2 * 96_000, s.size)
        assertTrue(right(s).all { it == 0 })
        val l = left(s)
        assertEquals(0, l.first())
        assertTrue("nothing to hear at the very end", abs(l.last()) < 100)
        // A period is 120 samples, so each of these has a peak in it.
        fun peak(from: Int) = l.subList(from, from + 120).maxOf { abs(it) }
        val full = peak(480)
        assertEquals(16_383.0, full.toDouble(), 20.0)
        for (i in 0 until 4) assertTrue("louder and louder", peak(i * 120) < peak((i + 1) * 120) || i == 3)
        for (i in 0 until 3) assertTrue("and softer again", peak(95_520 + i * 120) > peak(95_520 + (i + 1) * 120))
        assertTrue(peak(0) < full / 2)
        assertTrue(peak(96_000 - 120) < full / 2)
        assertTrue("and in between it stays", (480 until 95_400 step 120).all { abs(peak(it) - full) <= 1 })
        val biggestJump = (1 until l.size).maxOf { abs(l[it] - l[it - 1]) }
        assertTrue("no click: $biggestJump", biggestJump <= 860) // 2 pi 400 / 48000 of the peak
    }

    @Test fun `right only, and both the same`() {
        val r = ToneWave.stereo(400, 50, left = false, right = true, gain = 0.1f)
        assertTrue(left(r).all { it == 0 })
        assertTrue(right(r).any { it != 0 })
        val both = ToneWave.stereo(40, 50, left = true, right = true, gain = 0.1f)
        assertEquals(left(both), right(both))
        assertTrue(left(both).any { it != 0 })
    }

    @Test fun `gain 0_1 peaks at a tenth of full scale`() {
        for (hz in listOf(400, 40)) {
            val s = ToneWave.stereo(hz, 2_000, left = true, right = true, gain = 0.1f)
            assertEquals(3_276.7, s.maxOf { it.toInt() }.toDouble(), 2.0)
            assertEquals(-3_276.7, s.minOf { it.toInt() }.toDouble(), 2.0)
        }
    }

    @Test fun `as many turns as it has hertz`() {
        for (hz in listOf(40, 400)) {
            val l = left(ToneWave.stereo(hz, 1_000, left = true, right = false, gain = 0.5f))
            assertEquals(hz.toDouble(), (1 until l.size).count { l[it - 1] < 0 && l[it] >= 0 }.toDouble(), 1.0)
        }
    }
}
