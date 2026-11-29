package com.chrisuthe.carsurvey

import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * Has at most one [E], and makes the next one only when [shutdown] of the one before has returned true. The
 * lock is never held across [make] or [shutdown], so [current], [live] and [release] never wait for them.
 */
internal class Keeper<E : Any>(
    private val make: () -> E?,
    private val shutdown: (E) -> Boolean,
    private val pause: () -> Unit,
) {
    enum class Stage { NONE, BUILDING, LIVE, CLOSING }

    private val lock = ReentrantLock()
    private val changed = lock.newCondition()

    // Guarded by lock.
    private var stage = Stage.NONE
    private var held: E? = null

    /** What there is, even if it is being shut down. */
    val current: E? get() = lock.withLock { held }

    /** Both at once. */
    val view: Pair<Stage, E?> get() = lock.withLock { stage to held }

    /** What there is, if it is not being shut down. */
    val live: E? get() = lock.withLock { held.takeIf { stage == Stage.LIVE } }

    /** Makes one if there is none. Waits for [make], and for the one before to have been shut down. */
    fun get(): E? {
        lock.withLock {
            while (stage == Stage.BUILDING || stage == Stage.CLOSING) changed.awaitUninterruptibly()
            if (stage == Stage.LIVE) return held
            stage = Stage.BUILDING
        }
        var made: E? = null
        try {
            made = make()
        } finally {
            lock.withLock {
                held = made
                stage = if (made == null) Stage.NONE else Stage.LIVE
                changed.signalAll()
            }
        }
        return made
    }

    /** Shuts down what there is if it [mayGo], on a thread of its own, however often it takes. */
    fun release(mayGo: (E) -> Boolean) {
        val e = lock.withLock {
            val e = held
            if (stage != Stage.LIVE || e == null || !mayGo(e)) return
            stage = Stage.CLOSING
            e
        }
        Thread({ close(e) }, "survey-shutdown").apply { isDaemon = true }.start()
    }

    private fun close(e: E) {
        while (!isDown(e)) pause()
        lock.withLock {
            held = null
            stage = Stage.NONE
            changed.signalAll()
        }
    }

    private fun isDown(e: E): Boolean = try {
        shutdown(e)
    } catch (_: Throwable) {
        false
    }
}
