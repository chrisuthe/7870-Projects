package com.chrisuthe.carsurvey.core

sealed interface TouchEvent {
    data class Refused(val test: TouchTest, val isUndo: Boolean, val why: Refusal) : TouchEvent
    data class Accepted(val test: TouchTest, val isUndo: Boolean) : TouchEvent

    /** It was accepted, but the press never went to the bus. */
    data class NotSent(val test: TouchTest, val isUndo: Boolean) : TouchEvent
    data class Finished(val test: TouchTest, val isUndo: Boolean, val result: TouchWatch.Result) : TouchEvent
}

/**
 * [values] are the last module 7 values since the connection or the last id change, of the codes that an
 * [EngineObserver] gets.
 */
data class EngineState(
    val connected: Boolean,
    val id: Int?,
    val originalId: Int?,
    val profile: CarProfile?,
    val section: SectionId?,
    val open: Boolean,
    val lockedOut: Boolean,
    val stopped: Boolean,
    val undoAllowed: TouchTest?,
    val touching: Boolean,
    val values: Map<Int, Int>,
    /** Whether the full raw tick is in force now. */
    val fullRaw: Boolean,
)

/**
 * Called on the engine thread. It must not wait there, and what it throws is reported and dropped. It gets
 * numbers only, never text, and nothing of the codes that can carry text or raw bytes (module 7: 115, 202,
 * 1019, 1052) or that are not in [Registration.MODULES].
 */
interface EngineObserver {
    fun onState(s: EngineState)
    fun onValue(code: Int, before: Int?, after: Int)
    fun onTouch(e: TouchEvent)
    fun onIdle()
}
