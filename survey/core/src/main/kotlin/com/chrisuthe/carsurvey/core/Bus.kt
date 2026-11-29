package com.chrisuthe.carsurvey.core

/** What a [Bus] reports. May be called from any thread. */
interface BusListener {
    fun onConnected()
    fun onDisconnected()
    fun onEvent(module: Int, code: Int, ints: IntArray?, floats: FloatArray?, strings: Array<String>?)
}

/**
 * The car. [send] blocks, and throws on failure. A connection's first registration covers the whole of
 * [Registration.MODULES], module 7 code 1000 first.
 */
interface Bus : CommandSink {
    /** Keeps reconnecting by itself until [stop]. */
    fun start(listener: BusListener)

    /** Asks for these module 7 codes again. Never blocks the caller. */
    fun register(module7Codes: List<Int>)

    /**
     * Asks for the whole table again, module 7 code 1000 first, except the raw codes 1019 and 1052:
     * they would answer with bytes that came before. Never blocks the caller.
     */
    fun registerAll()

    fun stop()
}

/** The only source of time. Everything is decided by [elapsedMs]; [wallMs] is only written down. */
interface Clock {
    fun elapsedMs(): Long
    fun wallMs(): Long
    fun bootCount(): Int
}
