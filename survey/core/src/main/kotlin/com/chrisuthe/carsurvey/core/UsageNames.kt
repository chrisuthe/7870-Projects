package com.chrisuthe.carsurvey.core

/** What other apps are called in what is written: app1, app2 and so on, in the order in which they come. */
class UsageNames(private val showAll: Boolean) {
    private val aliases = HashMap<String, String>()

    fun name(pkg: String): String =
        if (showAll || SHOWN.any { pkg.startsWith(it) }) pkg else aliases.getOrPut(pkg) { "app${aliases.size + 1}" }

    private companion object {
        val SHOWN = listOf("com.syu.", "com.fyt.", "com.android.")
    }
}

/** What usage.jsonl says. It gets numbers and package names only, and keeps the [max] newest events. */
class UsageLines(private val showAll: Boolean, private val own: String, private val max: Int = MAX) {
    private class Event(val t: Long, val type: Int, val pkg: String?)

    private val names = UsageNames(showAll)
    private val kept = ArrayDeque<Event>()
    private val exits = ArrayList<Map<String, Any?>>()

    val events: Int get() = kept.size

    /** There were more. */
    var cut = false
        private set

    /** In the order in which they happened. */
    fun event(t: Long, type: Int, pkg: String?) {
        if (type !in TYPES) return
        if (kept.size == max) {
            kept.removeFirst()
            cut = true
        }
        kept.addLast(Event(t, type, pkg))
    }

    fun exit(t: Long, reason: Int, status: Int, importance: Int) {
        exits += linkedMapOf("t" to t, "reason" to reason, "status" to status, "importance" to importance)
    }

    fun lines(bootMs: Long, uptimeMs: Long, readMs: Long, access: Boolean): Sequence<String> =
        kept.asSequence().map { e ->
            val line = linkedMapOf<String, Any?>("t" to e.t, "type" to e.type)
            e.pkg?.let { line["pkg"] = if (it == own) it else names.name(it) }
            Json.write(line)
        } + exits.asSequence().map { Json.write(it) } + sequenceOf(
            Json.write(
                linkedMapOf(
                    "boot" to bootMs, "uptime" to uptimeMs, "read" to readMs, "access" to access, "events" to events, "cut" to cut,
                    "allNames" to showAll,
                ),
            ),
        )

    companion object {
        const val MAX = 200_000

        /**
         * As UsageEvents.Event has them: activity resumed, paused and stopped; screen on and off; keyguard shown and
         * hidden; shutdown and startup.
         */
        private val TYPES = setOf(1, 2, 23, 15, 16, 17, 18, 26, 27)
    }
}
