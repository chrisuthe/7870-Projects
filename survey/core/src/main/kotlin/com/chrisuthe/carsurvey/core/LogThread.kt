package com.chrisuthe.carsurvey.core

import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/** What is wrong with the recording now. */
enum class Trouble {
    /** Values or steps do not reach the disk, or did not just now. */
    NOT_WRITTEN,

    /** Raw frames are left out, or were just now. */
    DETAILS_LOST,
}

/**
 * The one thread that touches [log], behind a bounded queue. Only [close] and [drained] wait for anything: the
 * lock is only ever held for moving something in or out of the queue, never across the disk. Lines carry
 * the time at which they were given. Only the engine that has it closes it.
 *
 * Each problem is also written into the steps, once for all that share [told], which has those that were. Of lines
 * that were dropped that is at most once a minute for each kind.
 */
class LogThread(
    private val log: EventLog,
    private val clock: Clock,
    private val capacity: Int = 20_000,
    private val told: MutableSet<String> = HashSet(),
) {
    private enum class Kind(val label: String) { RAW("raw frames"), VALUE("values"), STEP("steps"), ORDER("") }

    private class Item(val elapsedMs: Long, val wallMs: Long, val write: EventLog.(Item) -> Unit)

    private val lock = ReentrantLock()
    private val changed = lock.newCondition()
    private val closed = CountDownLatch(1)

    // Guarded by lock.
    private val queue = ArrayDeque<Item>()
    private val own = LinkedHashSet<String>()
    private val dropped = LinkedHashMap<Kind, Long>()
    private var closing = false

    /** A copy: asking the log itself would wait for its disk. */
    @Volatile
    private var logProblems: List<String> = emptyList()

    @Volatile
    private var droppedMs: Long? = null

    @Volatile
    private var droppedRawMs: Long? = null

    // Only used on the thread.
    private var lastMs = 0L
    private var lastWallMs = 0L
    private var newSinceMs: Long? = null

    /** Of its own problems, those whose turn has come. */
    private val arrived = LinkedHashSet<String>()
    private var untold: List<String> = emptyList()
    private val toldDropped = HashMap<Kind, Pair<Long, Long>>()

    init {
        Thread({ run() }, "survey-log").apply { isDaemon = true }.start()
    }

    /** One line per problem, and one per kind of line that had to be dropped, with how many there were. */
    val problems: List<String>
        get() = lock.withLock {
            own + dropped.map { (kind, n) -> tooSlow(kind, n) } + logProblems
        }.toList()

    private fun tooSlow(kind: Kind, n: Long) = "dropped $n ${kind.label}: storage too slow"

    /** What is wrong now. Waits for nothing. */
    val trouble: Set<Trouble>
        get() {
            val now = clock.elapsedMs()
            fun recent(at: Long?) = at != null && now - at < RECENT_MS
            return setOfNotNull(
                Trouble.NOT_WRITTEN.takeIf { log.failing || recent(droppedMs) },
                Trouble.DETAILS_LOST.takeIf { log.rawStopped || recent(droppedRawMs) },
            )
        }

    fun event(r: Record) {
        val kind = when (r) {
            is Record.RawFrame -> Kind.RAW
            is Record.Value -> Kind.VALUE
            is Record.RawSummary -> Kind.ORDER
        }
        give(kind) { event(r, it.elapsedMs, it.wallMs) }
    }

    fun step(stepId: String, kind: StepKind, text: String) {
        give(Kind.STEP) { step(stepId, kind, text, it.elapsedMs, it.wallMs) }
    }

    fun newSection() {
        give(Kind.ORDER) { newSection() }
    }

    /** Asks for a flush now; without it there is one every [FLUSH_MS] while there is something new. */
    internal fun flush() {
        give(Kind.ORDER) { sync(this) }
    }

    /** Whether everything given so far has been written and flushed in time; when closing, whether it is closed. */
    fun drained(timeoutMs: Long): Boolean {
        val done = CountDownLatch(1)
        val given = give(Kind.ORDER) { sync(this); done.countDown() }
        return (if (given) done else closed).within(timeoutMs)
    }

    fun problem(text: String) {
        lock.withLock { if (own.add(text)) give(Kind.ORDER) { arrived += text } }
    }

    /**
     * Takes nothing more, writes what is queued and closes the log. False if that did not end in time: it
     * goes on, and this can be called again.
     */
    fun close(timeoutMs: Long): Boolean {
        lock.withLock {
            closing = true
            changed.signalAll()
        }
        return waitFully(timeoutMs) { closed.await(it, TimeUnit.MILLISECONDS) }
    }

    /** False if it was not taken. */
    private fun give(kind: Kind, write: EventLog.(Item) -> Unit): Boolean = lock.withLock {
        if (closing) return false
        val room = when (kind) {
            Kind.RAW -> capacity * 4 / 5
            Kind.VALUE -> capacity
            Kind.STEP -> capacity + EXTRA_STEPS
            Kind.ORDER -> Int.MAX_VALUE
        }
        if (queue.size >= room) {
            dropped.merge(kind, 1L, Long::plus)
            if (kind == Kind.RAW) droppedRawMs = clock.elapsedMs() else droppedMs = clock.elapsedMs()
            return false
        }
        queue.addLast(Item(clock.elapsedMs(), clock.wallMs(), write))
        changed.signalAll()
        true
    }

    // On the thread.

    private fun run() {
        while (true) {
            try {
                val item = next()
                if (item != null) {
                    lastMs = item.elapsedMs
                    lastWallMs = item.wallMs
                    if (newSinceMs == null) newSinceMs = clock.elapsedMs()
                    item.write(log, item)
                } else if (lock.withLock { closing && queue.isEmpty() }) {
                    break
                }
                newSinceMs?.let { if (clock.elapsedMs() - it >= FLUSH_MS) sync(log) }
                if (item == null && newSinceMs == null) log.lookAgain(clock.elapsedMs())
                logProblems = log.problems
                tell(isNew = item != null)
            } catch (t: Throwable) {
                problem("log: ${t.javaClass.simpleName}")
            }
        }
        log.close()
        logProblems = log.problems
        closed.countDown()
    }

    /** Null when there is nothing for now: then it may be time for a flush, or to end. */
    private fun next(): Item? = lock.withLock {
        while (queue.isEmpty() && !closing) {
            if (newSinceMs == null && log.storageLow) {
                changed.await(LOOK_MS, TimeUnit.MILLISECONDS)
                break
            } else if (newSinceMs == null) {
                changed.await()
            } else {
                changed.await(POLL_MS, TimeUnit.MILLISECONDS)
                break
            }
        }
        queue.removeFirstOrNull()
    }

    /** With the time of the last line, not now: the log must not see time go back when there is a backlog. */
    private fun sync(log: EventLog) {
        newSinceMs = null
        log.flush(lastMs)
        log.lookAgain(lastMs)
    }

    /** What could not be written is tried again when there [isNew] something else to write, and not by itself. */
    private fun tell(isNew: Boolean) {
        val drops = lock.withLock { dropped.toList() }
        val before = untold
        untold = (arrived + logProblems).filter { it !in told }
        if (!isNew && untold == before) return
        for (text in untold) tell(text)
        val now = clock.elapsedMs()
        for ((kind, n) in drops) {
            val (known, at) = toldDropped[kind] ?: (0L to now - TOLD_EVERY_MS)
            if (n != known && now - at >= TOLD_EVERY_MS && tell(tooSlow(kind, n))) toldDropped[kind] = n to now
        }
    }

    private fun tell(text: String): Boolean = log.problem(text, lastMs, lastWallMs).also { if (it) told += text }

    private companion object {
        const val EXTRA_STEPS = 2_000
        const val TOLD_EVERY_MS = 60_000L

        /** A kill may cost 2 s of what was recorded: this leaves time for the polling and for the disk. */
        const val FLUSH_MS = 1_500L
        const val POLL_MS = 50L

        /** While storage is low and nothing is given, how often it is looked whether it still is. */
        const val LOOK_MS = 1_000L

        /** How long something that was dropped is trouble. */
        const val RECENT_MS = 10_000L
    }
}

/** Waits up to [timeoutMs] in slices, so that an interrupt neither ends the wait nor gets lost. */
internal fun waitFully(timeoutMs: Long, wait: (Long) -> Boolean): Boolean {
    var left = timeoutMs
    var interrupted = false
    var done = false
    while (!done && left > 0) {
        val slice = minOf(left, 50L)
        try {
            done = wait(slice)
            left -= slice
        } catch (_: InterruptedException) {
            interrupted = true
        }
    }
    if (interrupted) Thread.currentThread().interrupt()
    return done
}
