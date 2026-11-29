package com.chrisuthe.carsurvey.core

import java.util.Collections

/** The frame types of one car handler that the filter treats by type. A text type wins over the version type. */
class KnownHandler(textTypes: Set<Int>, private val versionType: Int) {
    private val textTypes: Set<Int> = textTypes.toSet()

    /** Whether a frame of [type] may be written whole, or null if its payload decides. */
    fun whole(type: Int): Boolean? = when (type) {
        in textTypes -> false
        versionType -> true
        else -> null
    }
}

/** The car handlers whose decoder we have read. Adding a base here makes it known. */
object KnownHandlers {
    /** Base: the low 16 bits of the CAN id. */
    private val BY_BASE: Map<Int, KnownHandler> = Collections.unmodifiableMap(
        mapOf(
            379 to KnownHandler(textTypes = setOf(0x08, 0x64), versionType = 0x30),
            25 to KnownHandler(textTypes = setOf(0x08, 0x64), versionType = 0x30),
        ),
    )

    /** The handler behind [id], or null if it is not a known one. */
    fun of(id: Int): KnownHandler? = BY_BASE[id and 0xFFFF]
}
