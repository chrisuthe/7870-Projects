package com.chrisuthe.carsurvey.core

import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.OutputStream
import java.io.RandomAccessFile

enum class StepKind { START, PROMPT, TAP, ANSWER, SIGNAL, SENT, END }

/**
 * Writes everything captured to `events.jsonl` and `steps.jsonl` in [dir]: one compact JSON object per
 * line, each with "t" (elapsed ms) and "w" (wall ms at that moment). Nothing here throws: a failing disk
 * costs the lines it fails on, adds one entry per file to [problems], and the log retries the file at most
 * once per second. All methods are thread-safe, behind one lock that is held across disk and free-space
 * calls, so a stalled disk stalls every caller: the Recorder calls them only from one dedicated log thread
 * fed by a bounded queue, never from the sender's, the bus' or the UI thread, so that a stalled disk can
 * never delay a button release.
 *
 * Raw frames stop at [rawCapBytes] of events.jsonl, or while [freeBytes] is under [minFreeBytes]. Values
 * and steps are never held back by either. A value equal to the last one written for its module and code
 * is not written again until [newSection]. Raw summaries are counts only and are always written.
 */
class EventLog internal constructor(
    private val dir: File,
    private val freeBytes: () -> Long,
    private val rawCapBytes: Long,
    private val minFreeBytes: Long,
    private val open: (File) -> FileOutputStream,
) {
    constructor(
        dir: File,
        freeBytes: () -> Long,
        rawCapBytes: Long = DEFAULT_LIMIT_BYTES,
        minFreeBytes: Long = DEFAULT_LIMIT_BYTES,
    ) : this(dir, freeBytes, rawCapBytes, minFreeBytes, { FileOutputStream(it, true) })

    private val lock = Any()
    private val problemLines = LinkedHashSet<String>()
    private val events = Sink("events.jsonl", "events")
    private val steps = Sink("steps.jsonl", "steps")
    private val lastValues = HashMap<Long, Record.Value>()
    private var closed = false
    @Volatile private var rawCapped = false
    private var lowStorageReported = false
    @Volatile private var lowStorage = false
    private var lastFreeAskMs: Long? = null

    /** A snapshot: one line per problem, never a path or an exception message. */
    val problems: List<String> get() = synchronized(lock) { problemLines.toList() }

    /** What could not be written since it last could, in either file. Never waits for the disk. */
    internal val failing: Boolean get() = events.failing || steps.failing

    /** Whether the limits stop raw frames. Never waits for the disk. */
    internal val rawStopped: Boolean get() = rawCapped || lowStorage

    internal val storageLow: Boolean get() = lowStorage

    fun event(record: Record, elapsedMs: Long, wallMs: Long) = guarded(events) {
        when (record) {
            is Record.Value -> {
                val key = (record.module.toLong() shl 32) or (record.code.toLong() and 0xFFFFFFFFL)
                val last = lastValues[key]
                if (last != null && last.copy(atMs = record.atMs) == record) return@guarded
                val line = linkedMapOf<String, Any?>("t" to record.atMs, "w" to wall(wallMs, elapsedMs, record.atMs))
                line["m"] = record.module
                line["c"] = record.code
                record.ints?.let { line["i"] = it }
                record.floats?.let { line["f"] = it }
                record.strings?.let { line["s"] = it }
                record.note?.let { line["n"] = it }
                if (events.write(Json.write(line), elapsedMs, flushNow = false)) lastValues[key] = record
            }
            is Record.RawFrame -> {
                if (!rawAllowed(elapsedMs)) return@guarded
                val line = linkedMapOf<String, Any?>("t" to record.atMs, "w" to wall(wallMs, elapsedMs, record.atMs))
                line["raw"] = record.code
                line["type"] = record.type
                line["len"] = record.len
                record.payload?.let { p ->
                    val hex = StringBuilder(p.size * 2)
                    for (v in p) hex.append(HEX[(v shr 4) and 0xF]).append(HEX[v and 0xF])
                    line["p"] = hex.toString()
                }
                line["ch"] = record.changed
                events.write(Json.write(line), elapsedMs, flushNow = false)
            }
            is Record.RawSummary -> {
                val sum = linkedMapOf<String, Any?>()
                for ((code, s) in record.sources) {
                    sum[code.toString()] = linkedMapOf(
                        "chunks" to s.chunks,
                        "bytes" to s.bytes,
                        "shape" to s.shape.name,
                        "unparsed" to s.unparsedBytes,
                        "leading" to s.leadingBytes,
                        "sizes" to s.sizes,
                        "first" to s.firstBytes,
                    )
                }
                val line = linkedMapOf<String, Any?>("t" to elapsedMs, "w" to wallMs, "sum" to sum)
                events.write(Json.write(line), elapsedMs, flushNow = false)
            }
        }
    }

    fun step(stepId: String, kind: StepKind, text: String, elapsedMs: Long, wallMs: Long) = guarded(steps) {
        steps.write(Json.write(stepLine(stepId, kind, text, elapsedMs, wallMs)), elapsedMs, flushNow = true)
    }

    /**
     * One of the app's own problems, among the steps. False if it could not be written now. That is no problem of its
     * own: it would be one more to write.
     */
    internal fun problem(text: String, elapsedMs: Long, wallMs: Long): Boolean = synchronized(lock) {
        !closed && steps.write(Json.write(stepLine("problem", StepKind.SIGNAL, text, elapsedMs, wallMs)), elapsedMs, flushNow = true, quiet = true)
    }

    private fun stepLine(stepId: String, kind: StepKind, text: String, elapsedMs: Long, wallMs: Long) = linkedMapOf<String, Any?>(
        "t" to elapsedMs, "w" to wallMs, "step" to stepId, "kind" to kind.name, "text" to text,
    )

    /** Forgets the last value of every module and code, so the next section starts with a full snapshot. */
    fun newSection() = guarded(events) { lastValues.clear() }

    /** Asks for the free space again, if it was low: it may have been made. */
    internal fun lookAgain(elapsedMs: Long) = guarded(events) {
        if (lowStorage) look(elapsedMs)
    }

    /** Flushes and syncs both files. */
    fun flush(elapsedMs: Long) = guarded(events) {
        events.flush(elapsedMs)
        steps.flush(elapsedMs)
    }

    /** Flushes, syncs and closes both files. Calls after this do nothing. */
    fun close() = guarded(events) {
        closed = true
        events.close()
        steps.close()
    }

    private fun wall(wallMs: Long, elapsedMs: Long, t: Long) = wallMs - (elapsedMs - t)

    private fun rawAllowed(elapsedMs: Long): Boolean {
        if (rawCapped) return false
        if (events.currentSize() >= rawCapBytes) {
            rawCapped = true
            problemLines.add("raw frames stopped: size limit")
            return false
        }
        look(elapsedMs)
        if (lowStorage) {
            if (!lowStorageReported) {
                lowStorageReported = true
                problemLines.add("raw frames stopped: storage low")
            }
            return false
        }
        return true
    }

    /** Asks for the free space, at most once a second. */
    private fun look(elapsedMs: Long) {
        val asked = lastFreeAskMs
        if (asked == null || elapsedMs < asked || elapsedMs - asked >= RETRY_MS) {
            lastFreeAskMs = elapsedMs
            lowStorage = try {
                freeBytes() < minFreeBytes
            } catch (e: Throwable) {
                false
            }
        }
    }

    private inline fun guarded(sink: Sink, block: () -> Unit) {
        synchronized(lock) {
            if (closed) return
            try {
                block()
            } catch (e: Throwable) {
                sink.report(e)
            }
        }
    }

    /** One file: opened lazily, reopened at most once per second after a failure, never throws. */
    private inner class Sink(name: String, private val label: String) {
        private val file = File(dir, name)
        private var fos: FileOutputStream? = null
        private var out: OutputStream? = null
        private var failedAtMs: Long? = null
        private var size = -1L
        private var reported = false
        private var unreported: Throwable? = null

        /** Set by a failure, until something that was written after it is on the disk. */
        @Volatile var failing = false
            private set
        private var unsynced = false

        fun currentSize(): Long {
            if (size < 0) size = file.length()
            return size
        }

        /** With [quiet] a failure is not reported. */
        fun write(line: String, elapsedMs: Long, flushNow: Boolean, quiet: Boolean = false): Boolean {
            val o = out ?: (if (reopen(elapsedMs, quiet)) out else null)
            if (o == null) {
                if (!quiet) unreported?.let(::report) // It is this one's failure too: it was not tried again so soon.
                return false
            }
            val bytes = (line + "\n").toByteArray(Charsets.UTF_8)
            return try {
                o.write(bytes)
                if (flushNow) o.flush()
                size += bytes.size
                unsynced = true
                true
            } catch (e: Throwable) {
                fail(e, elapsedMs, quiet)
                false
            }
        }

        fun flush(elapsedMs: Long) {
            val o = out ?: return
            try {
                o.flush()
                fos?.fd?.sync()
                if (unsynced) failing = false
                unsynced = false
            } catch (e: Throwable) {
                fail(e, elapsedMs)
            }
        }

        fun close() {
            try {
                out?.flush()
                fos?.fd?.sync()
            } catch (e: Throwable) {
                report(e)
            }
            closeQuietly()
        }

        fun report(e: Throwable) {
            if (reported) return
            reported = true
            problemLines.add("$label: ${e.javaClass.simpleName.ifEmpty { "Exception" }}")
        }

        private fun fail(e: Throwable, elapsedMs: Long, quiet: Boolean = false) {
            if (quiet) unreported = e else report(e)
            closeQuietly()
            failing = true
            unsynced = false
            failedAtMs = elapsedMs
            // What was buffered is gone: the size is what the file really holds (0 when it cannot be read).
            size = try {
                file.length()
            } catch (e: Throwable) {
                0L
            }
            // The buffer is lost, and with it values already counted as written: report each again.
            if (this === events) lastValues.clear()
        }

        private fun closeQuietly() {
            try {
                fos?.close()
            } catch (e: Throwable) {
                // already reported; nothing more to learn
            }
            fos = null
            out = null
        }

        private fun reopen(elapsedMs: Long, quiet: Boolean): Boolean {
            val failed = failedAtMs
            if (failed != null && elapsedMs >= failed && elapsedMs - failed < RETRY_MS) return false
            try {
                if (!dir.isDirectory && !dir.mkdirs() && !dir.isDirectory) throw IOException("no directory")
                val needsNewline = endsMidLine()
                val stream = open(file)
                fos = stream
                val buffered = BufferedOutputStream(stream, BUFFER_BYTES)
                out = buffered
                size = file.length()
                if (needsNewline) {
                    buffered.write('\n'.code)
                    size++
                }
                failedAtMs = null
                return true
            } catch (e: Throwable) {
                fail(e, elapsedMs, quiet)
                return false
            }
        }

        /** True when the file has content that does not end in a newline: a line torn by a kill or a failure. */
        private fun endsMidLine(): Boolean {
            if (!file.exists() || file.length() == 0L) return false
            RandomAccessFile(file, "r").use { f ->
                f.seek(f.length() - 1)
                return f.read() != '\n'.code
            }
        }
    }

    companion object {
        private const val HEX = "0123456789ABCDEF"
        const val DEFAULT_LIMIT_BYTES = 500L * 1024 * 1024
        private const val RETRY_MS = 1000L
        private const val BUFFER_BYTES = 32 * 1024
    }
}
