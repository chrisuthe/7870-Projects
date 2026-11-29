package com.chrisuthe.carsurvey.bus

import com.chrisuthe.carsurvey.core.GatedCommand
import com.chrisuthe.carsurvey.core.Registration
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

/**
 * Asks the car for what is in [Registration.MODULES], on one thread and paced. What is asked of a connection
 * that is not live any more is left out. No call waits for the car.
 */
internal class Registrar<C : Any>(
    private val ask: (c: C, module: Int, code: Int) -> Unit,
    private val isLive: (C) -> Boolean,
    private val problem: (String) -> Unit,
    private val pause: () -> Unit = { Thread.sleep(PAUSE_MS) },
) {
    private val executor = ThreadPoolExecutor(1, 1, 0, TimeUnit.SECONDS, LinkedBlockingQueue()) {
        Thread(it, "survey-registration").apply { isDaemon = true }
    }

    /** The last registerAll. Guarded by this. */
    private var all: Runnable? = null

    // Only used on the thread.
    private var asked = 0
    private var reportedFor: C? = null

    /** A new connection: the whole table, the id before anything else. */
    fun connected(c: C) = executor.execute { run(c, WHOLE_TABLE) }

    fun register(c: C, module7Codes: List<Int>) =
        executor.execute { run(c, module7Codes.map { GatedCommand.MODULE to it }) }

    /** Takes the place of one that is still waiting. */
    @Synchronized
    fun registerAll(c: C) {
        all?.let(executor::remove)
        all = Runnable { run(c, WITHOUT_RAW) }.also(executor::execute)
    }

    /** Takes nothing more, and leaves out what is queued. Does not wait for what is running. */
    fun end() {
        executor.queue.clear()
        executor.shutdown()
    }

    /**
     * For after [end]: takes back what was asked of [modules], the raw codes first, paced, on a thread of its own
     * that then ends. It begins once nothing is being asked any more, and the first failure ends it.
     */
    fun undo(modules: Set<Int>, undo: (module: Int, code: Int) -> Unit) {
        val work = Runnable {
            try {
                if (!executor.awaitTermination(UNDO_WITHIN_MS, TimeUnit.MILLISECONDS)) return@Runnable
                RAW_FIRST.filter { it.first in modules }.forEachIndexed { i, (module, code) ->
                    if (i > 0 && i % BATCH == 0) pause()
                    undo(module, code)
                }
            } catch (_: Throwable) {
            }
        }
        Thread(work, "survey-unregister").apply { isDaemon = true }.start()
    }

    private fun run(c: C, codes: List<Pair<Int, Int>>) {
        var failed = 0
        for ((module, code) in codes) {
            if (asked > 0 && asked % BATCH == 0) pause()
            if (!isLive(c)) return
            asked++
            try {
                ask(c, module, code)
            } catch (_: Throwable) {
                failed++
            }
        }
        if (failed > 0 && reportedFor !== c && isLive(c)) {
            reportedFor = c
            problem("bus: $failed of ${codes.size} registrations failed")
        }
    }

    companion object {
        private const val BATCH = 100
        private const val PAUSE_MS = 100L
        private const val UNDO_WITHIN_MS = 30_000L
        private val ID = GatedCommand.MODULE to 1000

        /** Everything, as module and code, the id first. */
        val WHOLE_TABLE: List<Pair<Int, Int>> =
            listOf(ID) + (Registration.MODULES.flatMap { (m, codes) -> codes.map { m to it } } - ID)

        /** Without the module 7 codes that carry raw bytes: those that are not asked for again after an id change. */
        val WITHOUT_RAW: List<Pair<Int, Int>> = Registration.onIdChange().toSet().let { again ->
            WHOLE_TABLE.filter { it == ID || it.first != GatedCommand.MODULE || it.second in again }
        }

        val RAW_FIRST: List<Pair<Int, Int>> = (WHOLE_TABLE - WITHOUT_RAW.toSet()) + WITHOUT_RAW
    }
}
