package com.chrisuthe.carsurvey.flow

import java.util.TreeMap
import kotlin.math.abs

/**
 * What one code did in a watch. [first] is null if it had no value before. [mid] is set if it came back to [first],
 * or if it had no value before and then had more than one. Of one that is [masked] nothing is known but that it changed.
 * Of one that [wasMasked] there was a value before, which may not be written.
 */
internal data class Change(
    val code: Int, val first: Int?, val mid: Int?, val last: Int, val masked: Boolean = false, val wasMasked: Boolean = false,
) {
    /** As it is saved: "21:3>4", "21:3>4>3", "21:->4", "21:masked", "21:masked>4". */
    val saved: String
        get() = if (masked) "$code:$MASKED" else "$code:${before("-")}>" + (mid?.let { "$it>" } ?: "") + last

    /** For the tester. */
    val shown: String
        get() = if (masked) "Signal $code: changed" else "Signal $code: ${before("none")} -> " + (mid?.let { "$it -> " } ?: "") + last

    private fun before(none: String) = if (wasMasked) MASKED else first?.toString() ?: none
}

/** What is saved in the place of values that may not be. */
internal const val MASKED = "masked"

/** The codes that changed in a watch, in the order of their numbers, without and with the busy ones. */
internal data class ChangeList(val changes: List<Change>, val busy: List<Change>) {
    /** For the tester. All of them are saved. */
    fun shown(): List<String> =
        changes.take(SHOWN).map { it.shown } +
            listOfNotNull((changes.size - SHOWN).takeIf { it > 0 }?.let { "and $it more" })

    companion object {
        const val SHOWN = 12

        fun saved(list: List<Change>): String = if (list.isEmpty()) "none" else list.joinToString(" ") { it.saved }
    }
}

/** Collects what comes in one watch. */
internal class Changes {
    private class Track(val first: Int?) {
        var last = 0

        /** From the first value; the one that came first if there was none. */
        var farthest: Int? = null
    }

    private val tracks = TreeMap<Int, Track>()
    private val masked = HashSet<Int>()
    private val wasMasked = HashSet<Int>()

    /** Its first value in this watch comes now, and what it was may not be written. */
    fun onUnmasked(code: Int) {
        if (code !in tracks) wasMasked += code
    }

    /** From then on it has no values in this watch, and those that it had are not listed. */
    fun onMasked(code: Int) {
        masked += code
    }

    fun onValue(code: Int, before: Int?, after: Int) {
        val t = tracks.getOrPut(code) { Track(before) }
        t.last = after
        val far = t.farthest
        val first = t.first ?: return run { if (far == null) t.farthest = after }
        if (far == null || abs(after.toLong() - first) > abs(far.toLong() - first)) t.farthest = after
    }

    fun list(busy: Set<Int>): ChangeList {
        val all = tracks.map { (code, t) ->
            Change(code, t.first, t.farthest.takeIf { (t.first == null || t.last == t.first) && it != t.last }, t.last, wasMasked = code in wasMasked)
        }.filter { (it.mid != null || it.first != it.last) && it.code !in masked } + masked.map { Change(it, null, null, 0, masked = true) }
        val (noisy, quiet) = all.sortedBy { it.code }.partition { it.code in busy }
        return ChangeList(quiet, noisy)
    }
}

/** Which codes change all the time, judged by the last 15 s of the snapshot. */
internal class BusyCodes {
    private val times = HashMap<Int, ArrayDeque<Long>>()

    fun onValue(code: Int, atMs: Long) {
        val q = times.getOrPut(code) { ArrayDeque() }
        q.addLast(atMs)
        while (q.first() <= atMs - WINDOW_MS) q.removeFirst()
    }

    fun at(nowMs: Long): Set<Int> =
        times.filterValues { q -> q.count { it > nowMs - WINDOW_MS && it <= nowMs } > MORE_THAN }.keys.toSortedSet()

    companion object {
        const val WINDOW_MS = 15_000L
        const val MORE_THAN = 5

        fun saved(codes: Set<Int>): String = codes.sorted().joinToString(" ")
        fun parse(saved: String?): Set<Int> = saved.orEmpty().split(' ').mapNotNull { it.toIntOrNull() }.toSet()
    }
}
