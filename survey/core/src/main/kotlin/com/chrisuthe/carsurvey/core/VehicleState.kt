package com.chrisuthe.carsurvey.core

/**
 * What the app currently knows about the car. Driven from one thread, read from others; every
 * member takes the same lock. Anything it does not know is null, never a guess.
 *
 * A value is "live" once it has changed, or arrived non-zero, since the last id change or
 * connection, and stays live until the next one. A zero straight after an id change is the vendor
 * service zeroing its values, not the car reporting, so it is not live.
 */
class VehicleState(originalId: Int? = null, private val originalLost: Boolean = false) {
    private val lock = Any()
    private var _connected = false
    private var _id: Int? = null
    private var _originalId: Int? = originalId?.takeIf { it > 0 }
    private var _epoch = 0
    private var _gpsSpeedMps: Float? = null
    private var _gpsAtMs = 0L
    private val values = HashMap<Int, Int>()
    private val liveCodes = HashSet<Int>()

    val connected: Boolean get() = synchronized(lock) { _connected }
    val id: Int? get() = synchronized(lock) { _id }
    val originalId: Int? get() = synchronized(lock) { _originalId }
    val gpsSpeedMps: Float? get() = synchronized(lock) { _gpsSpeedMps }
    val gpsAtMs: Long get() = synchronized(lock) { _gpsAtMs }

    /** Moves on every connect, disconnect and id change. */
    val epoch: Int get() = synchronized(lock) { _epoch }

    fun onConnected() = synchronized(lock) {
        _connected = true
        _id = null
        forgetAll()
        _epoch++
    }

    fun onDisconnected() = synchronized(lock) {
        _connected = false
        _id = null
        forgetAll()
        _epoch++
    }

    fun onValue(module: Int, code: Int, ints: IntArray) = synchronized(lock) {
        if (!_connected || module != MODULE || ints.isEmpty()) return@synchronized
        val v = ints[0]
        if (code == ID_CODE) {
            if (v <= 0) return@synchronized
            if (v != _id) {
                _id = v
                if (_originalId == null && !originalLost) _originalId = v
                forgetAll()
                _epoch++
            }
            values[code] = v
            return@synchronized
        }
        val previous = values[code]
        if (if (previous == null) v != 0 else v != previous) liveCodes.add(code)
        values[code] = v
    }

    fun onGps(speedMps: Float, nowMs: Long) = synchronized(lock) {
        _gpsSpeedMps = speedMps
        _gpsAtMs = nowMs
    }

    /** Last module-7 value of [code], or null if none since the last id change or connection. */
    fun value(code: Int): Int? = synchronized(lock) { values[code] }

    /** Like [value], but only if it is live. */
    fun live(code: Int): Int? = synchronized(lock) { if (code in liveCodes) values[code] else null }

    private fun forgetAll() {
        values.clear()
        liveCodes.clear()
    }

    private companion object {
        const val MODULE = 7
        const val ID_CODE = 1000
    }
}
