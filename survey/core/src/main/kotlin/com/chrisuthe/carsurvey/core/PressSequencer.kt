package com.chrisuthe.carsurvey.core

import java.io.File
import java.util.concurrent.Future
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.ThreadFactory
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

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
 * journal, [recheck] and [log] always run without the lock.
 *
 * The owner's part. A process has one sequencer per journal file, and the constructor throws
 * IllegalStateException if the file is owned. So it is kept in something that lives as long as the
 * process, and not replaced before [shutdown] has returned true; whatever comes and goes (a service)
 * uses that one. Until then it stays bound to the car and keeps getting every callback and [tick]: if
 * the owner lets go of it earlier, nothing in this process can release a press that is still open. A
 * new one built after that takes over an open press from the journal.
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

    private val journalFile = canonical(journal.file)
    private val ownership = own(journalFile) // First: if the file is owned, nothing else is made.

    private val sender = ThreadPoolExecutor(1, 1, 0, TimeUnit.SECONDS, LinkedBlockingQueue(), daemon("press-sender"))
    private val watchdog = ScheduledThreadPoolExecutor(1, daemon("press-watchdog"))

    private val lock = ReentrantLock()
    private val jobDone = lock.newCondition()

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
    private var generation = 0L // Moves on every connect, disconnect and id change.
    private var accWasOn = false
    private var accWasOff = false
    private var shutDown = false // Nothing is pressed any more.
    private var stopped = false // Nothing at all is sent or written any more.
    private var lastTickMs = Long.MIN_VALUE
    private var idleSinceMs: Long? = null
    private var runningSinceMs: Long? = null

    /** True from [submit] until the release has gone out, or it is known that none is needed. */
    val open: Boolean get() = lock.withLock { held != null }

    val lockedOut: Boolean get() = lock.withLock { isLockedOut }

    init {
        // Started now, so that a press never depends on being able to start one.
        try {
            sender.prestartAllCoreThreads()
            watchdog.prestartAllCoreThreads()
            journal.read()?.let(::takeOver)
        } catch (t: Throwable) {
            disown(journalFile, ownership)
            throw t
        }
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
        if (busy || !matches(allowed) || !allowed.consumed.compareAndSet(false, true)) return@step false
        val p = Press(allowed.id, GatedCommand(allowed.profile, allowed.n, 0), rebootedSince = false)
        val press = GatedCommand(allowed.profile, allowed.n, 1)
        val acceptedAt = generation
        if (!start(p, after) { pressAndRelease(p, press, allowed, acceptedAt) }) {
            allowed.consumed.set(false)
            return@step false
        }
        held = p
        pressRunning = true
        runningSinceMs = null
        true
    }

    private fun matches(allowed: GateResult.Allowed): Boolean =
        allowed.id == currentId && Profiles.forId(allowed.id) == allowed.profile && allowed.n in allowed.profile.ns

    fun onConnected(id: Int?): Unit = step { after ->
        newConnection(true)
        currentId = id?.takeIf { it > 0 }
        recover(retries, after)
    }

    fun onId(id: Int): Unit = step { after ->
        if (!connected || id <= 0) return@step
        if (id != currentId) generation++
        currentId = id
        recover(retries, after)
    }

    fun onDisconnected(): Unit = step {
        newConnection(false)
        currentId = null
    }

    private fun newConnection(up: Boolean) {
        connected = up
        generation++
        idleSinceMs = null
        accWasOn = false
        accWasOff = false
    }

    /**
     * On, off and on again on one connection is a power cycle, if the off and the second on came while
     * locked out. An off without an on before it may only be the vendor service starting up.
     */
    fun onAcc(on: Boolean): Unit = step { after ->
        if (!connected || stopped) return@step
        if (on) {
            if (accWasOff && isLockedOut) clear(after)
            accWasOn = true
            accWasOff = false
        } else {
            accWasOff = accWasOn && isLockedOut
        }
    }

    fun testerPowerCycled(): Unit = step { after ->
        if (isLockedOut && !stopped) clear(after)
    }

    fun tick(nowMs: Long): Unit = step { after ->
        if (nowMs < lastTickMs) {
            idleSinceMs = null
            runningSinceMs = null
        }
        lastTickMs = nowMs
        val p = held
        if (p == null || stopped) return@step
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
     * Presses nothing more, not even what was accepted but not sent yet, and waits for what is running.
     * True once nothing of this can send or write any more; only then may another take its place.
     * False if that took too long: everything but [submit] goes on as before, and it can be called again.
     */
    fun shutdown(): Boolean {
        val done = lock.withLock {
            shutDown = true
            awaitStop(timings.watchdogMs + timings.releaseAfterMs + timings.retryForMs + 1000)
        }
        if (!done) say("shutdown did not wait any longer")
        return done
    }

    private fun awaitStop(boundMs: Long): Boolean {
        var leftNs = TimeUnit.MILLISECONDS.toNanos(boundMs)
        var interrupted = false
        while (!stopIfIdle() && leftNs > 0) {
            // In slices: an interrupted wait does not tell how long it was.
            val sliceNs = minOf(leftNs, WAIT_SLICE_NS)
            try {
                leftNs -= sliceNs - jobDone.awaitNanos(sliceNs)
            } catch (_: InterruptedException) {
                interrupted = true
            }
        }
        if (interrupted) Thread.currentThread().interrupt()
        return stopped
    }

    private fun stopIfIdle(): Boolean {
        if (!stopped && !jobRunning && !clearing && !watchdogSending) {
            stopped = true
            sender.shutdown()
            watchdog.shutdown()
            disown(journalFile, ownership)
        }
        return stopped
    }

    /** For tests only, where it stands for the process dying. */
    internal fun dropOwnership() = disown(journalFile, ownership)

    // Jobs, on the sender thread. Each returns whether nothing is open any more.

    private fun pressAndRelease(p: Press, press: GatedCommand, allowed: GateResult.Allowed, acceptedAt: Long): Boolean {
        if (!stillAllowed(allowed) || lock.withLock { shutDown }) {
            say("not pressed: the gate refused, or shut down")
            return true
        }
        val entry = OpenPress(press.n, p.id, currentBoot(), attempt("wall clock", wallMs) ?: 0)
        val journalled = attempt("journal open") { journal.open(entry) } != null
        val watch = if (journalled && stillAllowed(allowed)) beginPress(p, acceptedAt) else null
        if (watch == null) {
            say("not pressed: no journal, the gate refused, the connection or id moved, or too late")
            closeJournal()
            return true
        }
        attempt("press") { sink.send(press) }
        lock.withLock {
            p.returned = true
            clearWhenJobEnds = false // The press may have landed after that power cycle.
        }
        watch.cancel(false)
        pause(timings.releaseAfterMs)
        return release(p, retries)
    }

    private fun stillAllowed(allowed: GateResult.Allowed): Boolean = attempt("recheck") { recheck(allowed) } ?: false

    /** The last check before the press, and in the same moment its watchdog: no press without one. */
    private fun beginPress(p: Press, acceptedAt: Long): Future<*>? = lock.withLock {
        if (generation != acceptedAt || currentId != p.id || isLockedOut || shutDown) return null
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
        lock.withLock {
            watchdogSending = false
            jobDone.signalAll()
        }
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
        if (jobRunning || clearing || stopped || p.release == null) return
        if (mayRelease(p, after)) start(p, after) { release(p, retries) }
    }

    /** Runs [job] on the sender thread. False if it cannot be started. */
    private fun start(p: Press, after: MutableList<() -> Unit>, job: () -> Boolean): Boolean {
        try {
            sender.execute {
                var done = false
                try {
                    done = attempt("job", job) ?: false
                } finally {
                    step { later -> endJob(p, done, later) }
                }
            }
        } catch (t: Throwable) {
            after += { say("the sender thread refused", t) }
            return false
        }
        jobRunning = true
        return true
    }

    private fun endJob(p: Press, done: Boolean, after: MutableList<() -> Unit>) {
        jobRunning = false
        jobDone.signalAll()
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
            lock.withLock {
                clearing = false
                forget()
                jobDone.signalAll()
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
        val result = lock.withLock { block(after) }
        after.forEach { it() }
        return result
    }

    /** Null if [block] threw, whatever it threw: nothing may stop the release that has to follow. */
    private fun <T : Any> attempt(what: String, block: () -> T): T? = try {
        block()
    } catch (t: Throwable) {
        say("$what failed", t)
        null
    }

    /** Of what was [thrown] only the class: what it says of itself is code of somebody else, and can throw too. */
    private fun say(text: String, thrown: Throwable? = null) {
        try {
            log(if (thrown == null) text else "$text: ${thrown.javaClass.name}")
        } catch (_: Throwable) {
        }
    }

    private fun currentBoot(): Int = attempt("boot count", bootCount) ?: -1

    private fun closeJournal() {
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
        const val WAIT_SLICE_NS = 50_000_000L

        /** Who owns each journal file in this process. Guarded by itself. */
        val owners = HashMap<File, Any>()

        fun canonical(file: File): File = try {
            file.canonicalFile
        } catch (_: Exception) {
            file.absoluteFile
        }

        fun own(file: File): Any = synchronized(owners) {
            check(file !in owners) { "another sequencer owns $file" }
            Any().also { owners[file] = it }
        }

        fun disown(file: File, ownership: Any): Unit = synchronized(owners) {
            if (owners[file] === ownership) owners.remove(file)
        }

        fun daemon(name: String) = ThreadFactory { run -> Thread(run, name).apply { isDaemon = true } }
    }
}
