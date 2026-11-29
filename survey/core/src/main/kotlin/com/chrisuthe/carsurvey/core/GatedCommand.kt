package com.chrisuthe.carsurvey.core

/**
 * The only thing that may be sent: module 7, the profile's command code, `{n, value}`.
 * Only code in this module can build one, so every send has been through a gate.
 */
class GatedCommand internal constructor(val profile: CarProfile, val n: Int, val value: Int) {
    init {
        require(n in profile.ns) { "n $n is not in profile ${profile.key}" }
        require(value in 0..1) { "value $value is not 0 or 1" }
    }

    companion object {
        const val MODULE = 7
    }
}

/** Sends a gated command. Blocking; throws on failure. */
interface CommandSink {
    fun send(command: GatedCommand)
}
