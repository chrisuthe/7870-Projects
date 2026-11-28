package com.chrisuthe.carsurvey.core

enum class Answer { YES, NO, NOT_SURE }

/**
 * Judges what one test press did to the car in the [WINDOW_MS] after it. Feed it module-7 values on one
 * thread; [before] holds the values known at the press. Everything car-specific comes from [profile].
 */
class TouchWatch(
    private val profile: CarProfile,
    private val test: TouchTest,
    private val isUndo: Boolean,
    before: Map<Int, Int>,
    private val startMs: Long,
) {
    data class Result(val before: Int?, val after: Int?, val moved: Boolean, val stop: StopReason?, val undoAllowed: Boolean)

    private val pressBefore = before[test.code]
    private val last = before.toMutableMap()
    private var after: Int? = null
    private var moved = false
    private var stop: StopReason? = null
    private var powerChanged = false
    private var settled: Result? = null

    fun onValue(code: Int, value: Int, nowMs: Long) {
        if (settled != null || nowMs - startMs !in 0..WINDOW_MS) return
        val prev = last[code]
        val changed = prev != null && prev != value
        val reason = profile.stopCodes[code]
        if (reason != null && changed) {
            if (stop == null) stop = reason
            if (reason == StopReason.POWER) powerChanged = true
        }
        if (code == test.code) {
            after = value
            if (changed) moved = true
            val way = if (isUndo) -test.direction else test.direction
            if (way != 0 && prev != null && prev !in profile.sentinels && value !in profile.sentinels &&
                (value - prev) * way < 0 && stop == null
            ) stop = StopReason.WRONG_WAY
        }
        last[code] = value
    }

    /** Null until the window has run out, or a stop was seen; after that, always the same answer. */
    fun result(nowMs: Long): Result? {
        settled?.let { return it }
        if (stop == null && nowMs - startMs < WINDOW_MS) return null
        val undoAllowed = stop != StopReason.POWER && !powerChanged
        return Result(pressBefore, after, moved, stop, undoAllowed).also { settled = it }
    }

    private companion object {
        const val WINDOW_MS = 5000L
    }
}

/** Counts tests that did nothing and were answered NO, so the tester can be offered a stop. */
class DeadStreak {
    private var streak = 0

    fun record(moved: Boolean, answer: Answer): Boolean {
        streak = if (!moved && answer == Answer.NO) streak + 1 else 0
        return streak >= 2
    }
}
