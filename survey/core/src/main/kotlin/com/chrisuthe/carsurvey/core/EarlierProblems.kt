package com.chrisuthe.carsurvey.core

import java.io.InputStream

/** The app's own problems that processes before this one wrote into the steps ([LogThread]). */
object EarlierProblems {
    const val MAX = 50
    private const val HELD = 500

    /** No longer than the lines are that can be meant. */
    private const val LINE_MAX = 400
    private const val BLOCK = 64 * 1024

    /** As [EventLog] writes one. A text has nothing in it that would be escaped. */
    private val LINE = Regex("""^\{"t":-?[0-9]+,"w":-?[0-9]+,"step":"problem","kind":"SIGNAL","text":"([^"\\]+)"\}$""")

    /**
     * The newest that differ, the oldest of them first. Of those in [told], which this process wrote, one line each is
     * its own. Reads [steps] to its end, without holding it. Asks [stopped] from time to time, and then throws [Stopped].
     */
    fun read(steps: InputStream, told: Set<String>, stopped: () -> Boolean): List<String> {
        val found = LinkedHashMap<String, Int>()
        val block = ByteArray(BLOCK)
        val line = ByteArray(LINE_MAX)
        var length = 0 // Of the line so far, also of what is not held of it.
        while (true) {
            if (stopped()) throw Stopped()
            val n = steps.read(block)
            if (n < 0) break
            for (i in 0 until n) {
                val b = block[i]
                if (b != '\n'.code.toByte()) {
                    if (length < LINE_MAX) line[length] = b
                    length++
                    continue
                }
                val text = if (length <= LINE_MAX) LINE.find(String(line, 0, length, Charsets.UTF_8))?.groupValues?.get(1) else null
                if (text != null) {
                    found[text] = (found.remove(text) ?: 0) + 1
                    if (found.size > HELD) found.remove(found.keys.first())
                }
                length = 0
            }
        }
        return found.filter { (text, times) -> times > if (text in told) 1 else 0 }.keys.toList().takeLast(MAX)
    }
}
