package com.chrisuthe.carsurvey.core

import java.util.concurrent.Future
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.ThreadFactory
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

data class Timings(
    val releaseAfterMs: Long = 100,
    val watchdogMs: Long = 1000,
    val retryEveryMs: Long = 100,
    val retryForMs: Long = 2000,
    val recoverWithinMs: Long = 10_000,
)

/**
 * Sends one button press and sees that its release goes out, in this process or the next. A release
 * is only ever sent on the id its press was sent on; when that cannot be done, this locks out.
 *
 * Every member may be called from any thread, and none but [shutdown] waits for the car: sending, the
 * journal, [recheck] and [log] always run without the lock. The owner keeps reporting the connection
 * after [shutdown], because a press that returns late is still released, if the id still matches.
 */
class PressSequencer(
    private val sink: CommandSink,
    private val journal: PressJournal,
    private val bootCount: () -> Int,
    private val recheck: (GateResult.Allowed) -> Boolean,
    private val timings: Timings = Timings(),
    private val wallMs: () -> Long,
    private val log: (String) -> Unit,
) {
    /** A press that may need a release. [release] is null if it cannot be known what to send. */
    private class Press(val id: Int, val release: GatedCommand?, val rebootedSince: Boolean) {
        var returned = false
    }

    private enum class Try { SENT, FAILED, NOT_NOW }

    private val sender = ThreadPoolExecutor(1, 1, 0, TimeUnit.SECONDS, LinkedBlockingQueue(), daemon("press-sender"))
    private val watchdog = ScheduledThreadPoolExecutor(1, daemon("press-watchdog"))

    private val lock = Any()

    // All guarded by lock.
    private var connected = false
    private var currentId: Int? = null
    private var held: Press? = null
    private var isLockedOut = false
    private var jobRunning = false
    private var pressRunning = false
    private var watchdogSending = false
    private var clearing = false
    private var clearWhenJobEnds = false
    private var accWasOff = false
    private var lastSubmitted: GateResult.Allowed? = null
    private var shutDown = false
    private var gaveUp = false
    private var lastTickMs = Long.MIN_VALUE
    private var idleSinceMs: Long? = null
    private var runningSinceMs: Long? = null

    /** True from [submit] until the release has gone out, or it is known that none is needed. */
    val open: Boolean get() = synchronized(lock) { held != null }

    val lockedOut: Boolean get() = synchronized(lock) { isLockedOut }

    init {
        // Started now, so that a press never depends on being able to start one.
        sender.prestartAllCoreThreads()
        watchdog.prestartAllCoreThreads()
        journal.read()?.let(::takeOver)
    }

    private fun takeOver(found: OpenPress) {
        val boot = currentBoot()
        val profile = Profiles.forId(found.id)
        val release = if (profile != null && found.n in profile.ns) GatedCommand(profile, found.n, 0) else null
        val rebooted = boot >= 0 && found.bootCount >= 0 && boot != found.bootCount
        val p = Press(found.id, release, rebooted)
        step { after ->
            held = p
            if (release == null) lockOut(p, "the journal does not say what to release", after)
        }
    }

    /** Sends one press. False if it was refused; true says nothing about whether it will work. */
    fun submit(allowed: GateResult.Allowed): Boolean = step { after ->
        val busy = held != null || isLockedOut || jobRunning || clearing || watchdogSending || shutDown
        if (busy || allowed === lastSubmitted || !matches(allowed)) return@step false
        val p = Press(allowed.id, GatedCommand(allowed.profile, allowed.n, 0), rebootedSince = false)
        val press = GatedCommand(allowed.profile, allowed.n, 1)
        if (!start(p, after) { pressAndRelease(p, press, allowed) }) return@step false
        lastSubmitted = allowed
        held = p
        pressRunning = true
        runningSinceMs = null
        true
    }

    private fun matches(allowed: GateResult.Allowed): Boolean =
        allowed.id == currentId && Profiles.forId(allowed.id) == allowed.profile && allowed.n in allowed.profile.ns

    fun onConnected(id: Int?): Unit = step { after ->
        connected = true
        currentId = id?.takeIf { it > 0 }
        idleSinceMs = null
        recover(retries, after)
    }

    fun onId(id: Int): Unit = step { after ->
        if (!connected || id <= 0) return@step
        currentId = id
        recover(retries, after)
    }

    fun onDisconnected(): Unit = step {
        connected = false
        currentId = null
        idleSinceMs = null
    }

    /** Off and then on again, both while locked out, is a power cycle. */
    fun onAcc(on: Boolean): Unit = step { after ->
        if (!isLockedOut || shutDown) return@step
        if (on && accWasOff) clear(after)
        accWasOff = !on
    }

    fun testerPowerCycled(): Unit = step { after ->
        if (isLockedOut && !shutDown) clear(after)
    }

    fun tick(nowMs: Long): Unit = step { after ->
        if (nowMs < lastTickMs) {
            idleSinceMs = null
            runningSinceMs = null
        }
        lastTickMs = nowMs
        val p = held
        if (p == null || shutDown) return@step
        if (pressRunning) {
            val since = runningSinceMs ?: nowMs.also { runningSinceMs = it }
            if (nowMs - since >= timings.recoverWithinMs) lockOut(p, "the press has not come back", after)
        } else if (connected) {
            val since = idleSinceMs ?: nowMs.also { idleSinceMs = it }
            if (nowMs - since >= timings.recoverWithinMs) lockOut(p, "the release has not gone out", after)
        }
        recover(0, after)
    }

    /**
     * Refuses new presses and waits for the running one, but not for ever. A press call still not
     * back by then keeps its (daemon) thread, and is released when it returns.
     */
    fun shutdown() {
        synchronized(lock) { shutDown = true }
        sender.shutdown()
        val boundMs = timings.watchdogMs + timings.releaseAfterMs + timings.retryForMs + 1000
        val ended = try {
            sender.awaitTermination(boundMs, TimeUnit.MILLISECONDS)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            false
        }
        synchronized(lock) { gaveUp = true }
        watchdog.shutdown() // One already set still goes off.
        if (!ended) say("shutdown did not wait any longer")
    }

    // Jobs, on the sender thread. Each returns whether nothing is open any more.

    private fun pressAndRelease(p: Press, press: GatedCommand, allowed: GateResult.Allowed): Boolean {
        val stillAllowed = attempt("recheck") { recheck(allowed) } ?: false
        if (!stillAllowed || synchronized(lock) { gaveUp }) {
            say("not pressed: refused at the last check")
            return true
        }
        val entry = OpenPress(press.n, p.id, currentBoot(), attempt("wall clock", wallMs) ?: 0)
        val journalled = attempt("journal open") { journal.open(entry) } != null
        val watch = if (journalled) beginPress(p) else null
        if (watch == null) {
            say("not pressed: no journal, another id, or too late")
            closeJournal()
            return true
        }
        attempt("press") { sink.send(press) }
        synchronized(lock) {
            p.returned = true
            clearWhenJobEnds = false // The press may have landed after that power cycle.
        }
        watch.cancel(false)
        pause(timings.releaseAfterMs)
        return release(p, retries)
    }

    /** The last check before the press, and in the same moment its watchdog: no press without one. */
    private fun beginPress(p: Press): Future<*>? = synchronized(lock) {
        if (currentId != p.id || isLockedOut || gaveUp) return null
        try {
            watchdog.schedule({ watch(p) }, timings.watchdogMs, TimeUnit.MILLISECONDS)
        } catch (_: Throwable) {
            null
        }
    }

    private fun release(p: Press, retries: Long): Boolean {
        var left = retries
        while (true) {
            when (tryRelease(p)) {
                Try.SENT -> {
                    closeJournal()
                    return true
                }
                Try.NOT_NOW -> return false
                Try.FAILED -> if (left-- <= 0) return false
            }
            pause(timings.retryEveryMs)
        }
    }

    private fun tryRelease(p: Press): Try {
        val command = p.release ?: return Try.NOT_NOW
        if (!step { after -> mayRelease(p, after) }) return Try.NOT_NOW
        return if (attempt("release") { sink.send(command) } != null) Try.SENT else Try.FAILED
    }

    // On the watchdog thread.

    private fun watch(p: Press) {
        val go = step { after ->
            if (p.returned) return@step false
            watchdogSending = mayRelease(p, after)
            if (!watchdogSending) after += { say("watchdog: nothing sent, the id is unknown or another") }
            watchdogSending
        }
        if (!go) return
        p.release?.let { attempt("watchdog release") { sink.send(it) } }
        synchronized(lock) { watchdogSending = false }
    }

    // With the lock held. What these add to `after` runs once it is not.

    /** The check before every release. Another id is another handler, perhaps another car: never send there. */
    private fun mayRelease(p: Press, after: MutableList<() -> Unit>): Boolean {
        val id = currentId ?: return false
        if (id != p.id) lockOut(p, "the id has changed", after)
        return id == p.id
    }

    /** Tries the release of an open press that nothing is being done about. */
    private fun recover(retries: Long, after: MutableList<() -> Unit>) {
        val p = held ?: return
        if (jobRunning || clearing || shutDown || p.release == null) return
        if (mayRelease(p, after)) start(p, after) { release(p, retries) }
    }

    /** Runs [job] on the sender thread. False if it cannot be started. */
    private fun start(p: Press, after: MutableList<() -> Unit>, job: () -> Boolean): Boolean {
        try {
            sender.execute {
                val done = attempt("job", job) ?: false
                step { later -> endJob(p, done, later) }
            }
        } catch (t: Throwable) {
            after += { say("the sender thread refused: $t") }
            return false
        }
        jobRunning = true
        return true
    }

    private fun endJob(p: Press, done: Boolean, after: MutableList<() -> Unit>) {
        jobRunning = false
        if (pressRunning) {
            pressRunning = false
            idleSinceMs = null
        }
        if (done) {
            forget()
            return
        }
        after += { say("the press on id ${p.id} stays open") }
        if (clearWhenJobEnds) clear(after)
    }

    private fun lockOut(p: Press, why: String, after: MutableList<() -> Unit>) {
        if (held !== p || isLockedOut) return
        if (p.rebootedSince) {
            clear(after) // The unit has been off since, so the button is not held.
            return
        }
        isLockedOut = true
        accWasOff = false
        after += { say("locked out: $why") }
    }

    /**
     * Gives the open press up as released. While a job may still be sending, only once that has
     * ended: until then the journal is all that would bring the release back after a kill.
     */
    private fun clear(after: MutableList<() -> Unit>) {
        if (jobRunning) {
            clearWhenJobEnds = true
            return
        }
        if (clearing) return
        clearing = true
        after += {
            say("the open press is cleared without a release")
            closeJournal()
            synchronized(lock) {
                clearing = false
                forget()
            }
        }
    }

    private fun forget() {
        held = null
        isLockedOut = false
        clearWhenJobEnds = false
    }

    // Helpers

    /** Counted, not timed: nothing here reads a clock. */
    private val retries: Long get() = timings.retryForMs / timings.retryEveryMs

    /** Runs [block] with the lock, and then, without it, what [block] left to do. */
    private fun <T> step(block: (MutableList<() -> Unit>) -> T): T {
        val after = ArrayList<() -> Unit>()
        val result = synchronized(lock) { block(after) }
        after.forEach { it() }
        return result
    }

    /** Null if [block] threw, whatever it threw: nothing may stop the release that has to follow. */
    private fun <T : Any> attempt(what: String, block: () -> T): T? = try {
        block()
    } catch (t: Throwable) {
        say("$what failed: $t")
        null
    }

    private fun say(text: String) {
        try {
            log(text)
        } catch (_: Throwable) {
        }
    }

    private fun currentBoot(): Int = attempt("boot count", bootCount) ?: -1

    /** Once [shutdown] has given up, the file may belong to another sequencer. */
    private fun closeJournal() {
        if (synchronized(lock) { gaveUp }) return
        attempt("journal close") { journal.close() }
    }

    /** Never shorter than asked, even if something left this thread interrupted. */
    private fun pause(ms: Long) {
        while (true) {
            try {
                Thread.sleep(ms)
                return
            } catch (_: InterruptedException) {
            }
        }
    }

    private companion object {
        fun daemon(name: String) = ThreadFactory { run -> Thread(run, name).apply { isDaemon = true } }
    }
}
