package com.chrisuthe.carsurvey.core

/** A tap of the tester, with the section and the CAN id of the page that it was made on. [no] tells taps apart. */
data class Tap(val no: Long, val section: SectionId, val id: Int)

/** [no] is the tap's. Every accepted one ends with one of [NotSent], [Finished] and [NotWatched]. */
sealed interface TouchEvent {
    val test: TouchTest
    val isUndo: Boolean
    val no: Long

    data class Refused(
        override val test: TouchTest, override val isUndo: Boolean, val why: Refusal, override val no: Long,
    ) : TouchEvent {
        /** The live signal because of which it was refused, if it was for one. */
        var signal: LiveSignal? = null
    }

    data class Accepted(override val test: TouchTest, override val isUndo: Boolean, override val no: Long) : TouchEvent

    /** It was accepted, but the press never went to the bus. */
    data class NotSent(override val test: TouchTest, override val isUndo: Boolean, override val no: Long) : TouchEvent

    /**
     * [cut] if the connection or the id changed meanwhile: the [result] is only of what came before. [sendFailed] if
     * the bus threw for the press, or has not come back from it: nobody knows whether the press arrived.
     */
    data class Finished(
        override val test: TouchTest, override val isUndo: Boolean, val result: TouchWatch.Result, val cut: Boolean,
        val sendFailed: Boolean, override val no: Long,
    ) : TouchEvent

    /** It was handed to the bus, but nothing looked at what the car did. That counts as a stop. [sendFailed] as above. */
    data class NotWatched(
        override val test: TouchTest, override val isUndo: Boolean, val sendFailed: Boolean, override val no: Long,
    ) : TouchEvent
}

/**
 * [values] are the last module 7 values since the connection or the last id change, of the codes that an
 * [EngineObserver] gets, and only if they may be written.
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

    /** The value of [code] has changed, and what it is may not be written ([PrivacyFilter.masks]): it is not given on. */
    fun onMasked(code: Int) = Unit

    /** As [onValue], of a code whose value before might not be written. */
    fun onUnmasked(code: Int, after: Int) = onValue(code, null, after)
    fun onTouch(e: TouchEvent)
    fun onIdle()
}
