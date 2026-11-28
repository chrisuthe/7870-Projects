package com.chrisuthe.carsurvey.core

import java.util.Collections

/** Which module codes the app registers for. Nothing outside this table is ever bound or written. */
object Registration {
    internal const val CANBUS = 7
    internal const val CAN_ID = 1000

    /** The module 7 codes that carry raw bytes. */
    internal val RAW_CODES: Set<Int> = Collections.unmodifiableSet(linkedSetOf(1019, 1052))

    val MODULES: Map<Int, List<Int>> = Collections.unmodifiableMap(
        linkedMapOf(
            0 to codes((1..57) - setOf(28, 35, 37, 49)), // 28 navigation app, 35 MCU serial, 49 song title
            1 to codes(0..60),
            4 to codes((1..120) - setOf(82)), // 0, the spectrum, floods
            CANBUS to codes((0..206) + (1000..1060)),
            8 to codes((0..60) + 500),
            15 to codes(0..60),
        ),
    )

    /** What to register again, with the same callback, when the CAN id changes. */
    fun onIdChange(): List<Int> = MODULES.getValue(CANBUS) - RAW_CODES - CAN_ID

    private fun codes(from: Iterable<Int>): List<Int> = Collections.unmodifiableList(from.toList())
}
