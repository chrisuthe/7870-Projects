package com.chrisuthe.carsurvey.core

import java.util.concurrent.CountDownLatch
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit

/** One daemon thread that runs what is posted, in order. Nothing a task throws ends it. */
internal class EngineThread(name: String, private val clock: Clock, private val problem: (Throwable) -> Unit) {
    @Volatile
    private var thread: Thread? = null
    private val lock = Any()
    private val executor =
        ScheduledThreadPoolExecutor(1) { run -> Thread(run, name).apply { isDaemon = true }.also { thread = it } }

    val isCurrent: Boolean get() = Thread.currentThread() === thread

    /**
     * Runs [task] with the time of this call. The lock is held for reading the clock and queueing only, so
     * that the order of the times is the order in which they run. False if the thread has ended.
     */
    fun post(task: (Long) -> Unit): Boolean = synchronized(lock) {
        val now = clock.elapsedMs()
        try {
            executor.execute { guard { task(now) } }
            true
        } catch (_: RejectedExecutionException) {
            false
        }
    }

    /** Posts [task] and waits until it has run. False if it has not in time; it may still run. */
    fun postAndWait(timeoutMs: Long, task: (Long) -> Unit): Boolean =
        postFor(task)?.within(timeoutMs) ?: false

    /** Posts [task]. What is returned opens when it has run; null if the thread has ended. */
    fun postFor(task: (Long) -> Unit): CountDownLatch? {
        val done = CountDownLatch(1)
        return done.takeIf { post { now -> try { task(now) } finally { done.countDown() } } }
    }

    fun every(ms: Long, task: () -> Unit) {
        executor.scheduleWithFixedDelay({ guard(task) }, ms, ms, TimeUnit.MILLISECONDS)
    }

    inline fun guard(task: () -> Unit) {
        try {
            task()
        } catch (t: Throwable) {
            reported(t)
        }
    }

    /** Takes nothing more. False if what was posted before has not all run in time; it still will. */
    fun end(timeoutMs: Long): Boolean {
        executor.shutdown()
        return waitFully(timeoutMs) { executor.awaitTermination(it, TimeUnit.MILLISECONDS) }
    }

    fun reported(t: Throwable) {
        try {
            problem(t)
        } catch (_: Throwable) {
        }
    }
}

internal fun CountDownLatch.within(timeoutMs: Long): Boolean =
    waitFully(timeoutMs) { await(it, TimeUnit.MILLISECONDS) }
