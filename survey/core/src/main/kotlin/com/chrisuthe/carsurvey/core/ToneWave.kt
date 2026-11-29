package com.chrisuthe.carsurvey.core

import kotlin.math.PI
import kotlin.math.sin

/** The sound of the test tones: a sine that comes and goes in 10 ms, so that nothing clicks. */
object ToneWave {
    private const val RAMP_MS = 10

    /** 16 bit, left and right in turn. [gain] is the peak, as a part of full scale. */
    fun stereo(hz: Int, ms: Int, left: Boolean, right: Boolean, gain: Float, rate: Int = 48000): ShortArray {
        val frames = rate / 1000 * ms
        val ramp = rate / 1000 * RAMP_MS
        val out = ShortArray(2 * frames)
        for (i in 0 until frames) {
            val loud = minOf(i, frames - 1 - i, ramp).toDouble() / ramp
            val v = (sin(2 * PI * hz * i / rate) * loud * gain * Short.MAX_VALUE).toInt().toShort()
            if (left) out[2 * i] = v
            if (right) out[2 * i + 1] = v
        }
        return out
    }
}
