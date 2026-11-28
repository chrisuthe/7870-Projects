package com.chrisuthe.carsurvey.core

import java.util.Collections

/** The car handlers whose frames we have read the decoder for. Adding a base here makes it known. */
object KnownHandlers {
    /** Base (low 16 bits of the CAN id) to the frame types that carry text. */
    val TEXT_TYPES: Map<Int, Set<Int>> = Collections.unmodifiableMap(
        mapOf(
            379 to Collections.unmodifiableSet(setOf(0x08, 0x64)),
            25 to Collections.unmodifiableSet(setOf(0x08, 0x64)),
        ),
    )

    /** The text types of the handler behind [id], or null if it is not a known one. */
    fun textTypes(id: Int): Set<Int>? = TEXT_TYPES[id and 0xFFFF]
}
