package com.chrisuthe.carsurvey.flow

import com.chrisuthe.carsurvey.core.UsageLines

/** Where the numbers and package names come from. All of it may throw. */
internal interface UsageSource {
    val allowed: Boolean
    val wallMs: Long
    val uptimeMs: Long

    /** False if Android gave nothing at all. */
    fun events(to: (t: Long, type: Int, pkg: String?) -> Unit): Boolean
    fun exits(to: (t: Long, reason: Int, status: Int, importance: Int) -> Unit)
}

/** Reads what usage.jsonl is to say, and writes it. On one thread. */
internal class UsageReader(
    private val source: UsageSource, private val file: UsageFile, private val own: String, private val problem: (Throwable) -> Unit,
) {
    fun read(events: Boolean, showAll: Boolean): UsageResult {
        val access = source.allowed
        if (events && !access) return UsageResult.NoAccess
        val lines = UsageLines(showAll, own)
        if (events && !(given(lines) && lines.events > 0)) return UsageResult.Nothing
        exits(lines)
        try {
            val now = source.wallMs
            val uptime = source.uptimeMs
            file.write(lines.lines(now - uptime, uptime, now, access))
        } catch (t: Throwable) {
            problem(t)
            return UsageResult.NotSaved
        }
        return UsageResult.Saved(lines.events, lines.cut)
    }

    /** What a write that was killed left can hold names. */
    fun clean() = file.clean()

    private fun given(lines: UsageLines): Boolean = try {
        source.events(lines::event)
    } catch (t: Throwable) {
        problem(t)
        false
    }

    private fun exits(lines: UsageLines) = try {
        source.exits(lines::exit)
    } catch (t: Throwable) {
        problem(t)
    }
}
