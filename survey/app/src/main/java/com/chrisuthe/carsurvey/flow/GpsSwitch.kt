package com.chrisuthe.carsurvey.flow

/** What the unit has, as far as a rule here depends on it. */
internal class Device(val speed: SpeedSource, val speaker: Speaker, val usage: Usage, val exports: Exports)

/** Says how fast it goes, and nothing else. */
internal interface SpeedSource {
    /** Whether the tester lets it be used. */
    val allowed: Boolean

    /** Whether it may be used, is there, and is switched on. */
    val ready: Boolean

    /** False if it failed. */
    fun start(onSpeed: (mps: Float, accuracyM: Float?) -> Unit): Boolean
    fun stop()
}

/** What there is of the speed: OFF also if it is not there, NO_SIGNAL if it is on and says nothing. */
internal enum class SpeedState { NOT_ALLOWED, OFF, NO_SIGNAL, SEEN }

/** Decides when the GPS is on: while the app is on the screen and something is recorded. */
internal class GpsSwitch(
    private val source: SpeedSource,
    private val nowMs: () -> Long,
    private val out: (mps: Float, accuracyM: Float?) -> Unit,
) {
    private var on = false

    /** It is not asked again until something has changed. */
    private var failed = false

    /** Moves on with every start: what is still on its way from the one before does not count. */
    private var starts = 0
    private var lastMs: Long? = null

    /** Whether there was a speed that the gate still looks at. */
    val gives: Boolean get() = on && lastMs?.let { nowMs() - it < FRESH_MS } ?: false

    val state: SpeedState
        get() = when {
            gives -> SpeedState.SEEN
            on -> SpeedState.NO_SIGNAL
            !source.allowed -> SpeedState.NOT_ALLOWED
            else -> SpeedState.OFF
        }

    fun update(onScreen: Boolean, section: Boolean) {
        val wanted = onScreen && section && source.ready
        when {
            !wanted -> {
                failed = false
                if (on) source.stop()
                on = false
                lastMs = null
            }
            !on && !failed -> {
                val mine = ++starts
                on = true
                val started = source.start { mps, accuracyM -> if (on && mine == starts) speed(mps, accuracyM) }
                on = started
                failed = !started
            }
        }
    }

    private fun speed(mps: Float, accuracyM: Float?) {
        lastMs = nowMs()
        out(mps, accuracyM)
    }

    private companion object {
        /** As long as the gate looks at one. */
        const val FRESH_MS = 5_000L
    }
}
