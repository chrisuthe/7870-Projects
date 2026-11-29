package com.chrisuthe.carsurvey.core

import java.util.concurrent.atomic.AtomicBoolean

enum class Refusal {
    NOT_CONNECTED, WRONG_ID, NOT_CONFIRMED, MOVING, TOO_SOON, PRESS_OPEN, LOCKED_OUT,
    VETO_AUTO, VETO_FAN, VETO_TEMP, VETO_POWER, STOPPED, NOT_ON_LIST, WRONG_CAR,
}

/** Where pressing stands. [undoAllowed] is the one test that may be undone now, if any. */
data class PressStatus(
    val open: Boolean,
    val lockedOut: Boolean,
    val stopped: Boolean,
    val undoAllowed: TouchTest?,
    val lastPressAtMs: Long?,
)

sealed interface GateResult {
    /** Not a data class: a copy would be a result no gate gave. */
    class Allowed internal constructor(
        val profile: CarProfile,
        val test: TouchTest,
        val isUndo: Boolean,
        val id: Int,
    ) : GateResult {
        val n: Int get() = if (isUndo) test.undoN else test.n

        /** Set when a press has been accepted for this: one Allowed is good for one press. */
        internal val consumed = AtomicBoolean()
    }

    data class Refused(val why: Refusal) : GateResult
}

/**
 * Decides whether one button press may be sent now. Anything it cannot be sure of is refused, and a
 * time that has gone backwards counts against the press. May be called from any thread. [chosenCar] gives the key of
 * the profile that the tester chose, or something else if they chose none. It is asked each time, and may not wait.
 */
class SendGate(private val state: VehicleState, private val chosenCar: () -> String?) {
    private class Confirmation(val items: Set<Confirm>, val atMs: Long, val epoch: Int)

    @Volatile
    private var confirmation: Confirmation? = null

    /** Replaces any earlier confirmation. Good for ten minutes, until the next connection or id change. */
    fun confirm(items: Set<Confirm>, nowMs: Long) {
        confirmation = if (items.isEmpty()) null else Confirmation(items.toSet(), nowMs, state.epoch)
    }

    fun press(test: TouchTest, status: PressStatus, nowMs: Long): GateResult = check(test, status, nowMs, isUndo = false)

    /** The undo of [of]: allowed while stopped, and past the fan and temperature limits [of] may have crossed. */
    fun undo(of: TouchTest, status: PressStatus, nowMs: Long): GateResult = check(of, status, nowMs, isUndo = true)

    private fun check(test: TouchTest, status: PressStatus, nowMs: Long, isUndo: Boolean): GateResult {
        val epoch = state.epoch
        val result = decide(epoch, test, status, nowMs, isUndo)
        // The reads in decide are separate, so if the state moved they may describe two different cars.
        return if (state.epoch == epoch) result else GateResult.Refused(Refusal.NOT_CONFIRMED)
    }

    private fun decide(epoch: Int, test: TouchTest, status: PressStatus, nowMs: Long, isUndo: Boolean): GateResult {
        val connected = state.connected
        val id = state.id
        // Speed before its time: a fix landing between the two can only make an old speed look fresh,
        // never a moving one look stale.
        val gpsSpeed = state.gpsSpeedMps
        val gpsAtMs = state.gpsAtMs

        if (!connected) return GateResult.Refused(Refusal.NOT_CONNECTED)
        val profile = id?.let(Profiles::forId) ?: return GateResult.Refused(Refusal.WRONG_ID)
        val why = when {
            chosenCar() != profile.key -> Refusal.WRONG_CAR
            test !in profile.touches || (isUndo && status.undoAllowed != test) -> Refusal.NOT_ON_LIST
            status.lockedOut -> Refusal.LOCKED_OUT
            status.open -> Refusal.PRESS_OPEN
            status.stopped && !isUndo -> Refusal.STOPPED
            !confirmed(profile, epoch, nowMs) -> Refusal.NOT_CONFIRMED
            tooSoon(status.lastPressAtMs, nowMs) -> Refusal.TOO_SOON
            movingByGps(gpsSpeed, gpsAtMs, nowMs) || movingByBus(profile) -> Refusal.MOVING
            else -> veto(profile, isUndo)
        }
        return if (why == null) GateResult.Allowed(profile, test, isUndo, id) else GateResult.Refused(why)
    }

    private fun confirmed(profile: CarProfile, epoch: Int, nowMs: Long): Boolean {
        val c = confirmation ?: return false
        return c.epoch == epoch && nowMs - c.atMs in 0..CONFIRMED_FOR_MS && c.items.containsAll(profile.confirms)
    }

    private fun tooSoon(lastPressAtMs: Long?, nowMs: Long): Boolean =
        lastPressAtMs != null && nowMs - lastPressAtMs < SPACING_MS

    private fun movingByGps(speedMps: Float?, atMs: Long, nowMs: Long): Boolean {
        if (speedMps == null || nowMs - atMs >= GPS_FRESH_MS) return false
        return !(speedMps >= 0f && speedMps < GPS_LIMIT_MPS) // so that NaN is moving
    }

    private fun movingByBus(profile: CarProfile): Boolean {
        val speed = state.live(profile.speedCode) ?: return false
        return speed >= profile.speedLimit || speed < 0
    }

    private fun veto(profile: CarProfile, isUndo: Boolean): Refusal? {
        val broken = profile.limits.firstOrNull { limit ->
            val skipped = isUndo && (limit.veto == Veto.FAN || limit.veto == Veto.TEMP)
            !skipped && state.live(limit.code)?.let { limit.refuses(it, profile.sentinels) } == true
        }
        return when (broken?.veto) {
            null -> null
            Veto.AUTO -> Refusal.VETO_AUTO
            Veto.FAN -> Refusal.VETO_FAN
            Veto.TEMP -> Refusal.VETO_TEMP
            Veto.POWER -> Refusal.VETO_POWER
        }
    }

    private companion object {
        const val CONFIRMED_FOR_MS = 600_000L
        const val SPACING_MS = 2_000L
        const val GPS_FRESH_MS = 5_000L
        const val GPS_LIMIT_MPS = 1.34f // 3 mph
    }
}

/** Whether a live [value] breaks this limit. A sentinel is outside every range. */
internal fun Limit.refuses(value: Int, sentinels: Set<Int>): Boolean = value !in allowed || value in sentinels
