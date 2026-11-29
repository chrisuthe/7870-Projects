package com.chrisuthe.carsurvey.core

private const val RUN = 8

/** Whether [payload] (bytes 0..255) could spell text: 8 consecutive printable bytes or 16-bit units. */
internal fun hasPrintableRun(payload: IntArray): Boolean {
    if (hasRun(payload.size) { payload[it] in 0x20..0x7E }) return true
    for (start in 0..1) {
        val units = (payload.size - start) / 2
        fun first(i: Int) = payload[start + 2 * i]
        fun second(i: Int) = payload[start + 2 * i + 1]
        if (hasRun(units) { isPrintableUnit(first(it) or (second(it) shl 8)) }) return true
        if (hasRun(units) { isPrintableUnit((first(it) shl 8) or second(it)) }) return true
    }
    return false
}

internal fun isPrintableUnit(unit: Int): Boolean =
    unit in 0x20..0x7E || unit in 0xA0..0x17F || unit in 0x400..0x4FF ||
        unit in 0x3040..0x30FF || unit in 0x4E00..0x9FFF || unit in 0xAC00..0xD7A3

private inline fun hasRun(count: Int, printable: (Int) -> Boolean): Boolean {
    var length = 0
    for (i in 0 until count) {
        length = if (printable(i)) length + 1 else 0
        if (length == RUN) return true
    }
    return false
}
