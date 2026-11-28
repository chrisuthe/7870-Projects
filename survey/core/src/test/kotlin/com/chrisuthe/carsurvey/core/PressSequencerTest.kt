package com.chrisuthe.carsurvey.core

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.rules.TemporaryFolder
import org.junit.rules.Timeout
import java.io.File
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

class PressSequencerTest {
    private val tmp = TemporaryFolder()

    /** Each test runs on a thread of its own, so that a deadlock fails it instead of hanging the build. */
    @get:Rule val rules: RuleChain = RuleChain.outerRule(tmp).around(Timeout.seconds(30))

    private val cts = Profiles.ALL.single()
    private val tempUp = cts.touches.single { it.key == "temp_up" }
    private val fanUp = cts.touches.single { it.key == "fan_up" }
    private fun allowed(id: Int = L, test: TouchTest = tempUp, profile: CarProfile = cts, undo: Boolean = false) =
        GateResult.Allowed(profile, test, undo, id)

    private val press = 3 to 1
    private val release = 3 to 0
    private val none = emptyList<Pair<Int, Int>>()

    private val rigs = ArrayList<Rig>()
    private val blocks = CopyOnWriteArrayList<Block>()

    @After fun tearDown() {
        blocks.forEach { it.open() }
        rigs.forEach { it.seq.shutdown() }
    }

    /** Call it to wait in it until [open]. */
    private inner class Block : () -> Unit {
        private val entered = CountDownLatch(1)
        private val gate = CountDownLatch(1)

        init { blocks += this }

        override fun invoke() { entered.countDown(); gate.await() }
        fun open() = gate.countDown()
        fun awaitEntered() = assertTrue("never entered", entered.await(WAIT_S, TimeUnit.SECONDS))
    }

    private class Sent(val what: Pair<Int, Int>, val thread: Thread, val startNs: Long) {
        @Volatile var endNs = 0L
    }

    private class FakeSink : CommandSink {
        val calls = CopyOnWriteArrayList<Sent>()
        @Volatile var onPress: () -> Unit = {}
        @Volatile var onRelease: () -> Unit = {}
        fun sent() = calls.map { it.what }

        override fun send(command: GatedCommand) {
            val call = Sent(command.n to command.value, Thread.currentThread(), System.nanoTime())
            calls += call
            try {
                if (command.value == 1) onPress() else onRelease()
            } finally {
                call.endNs = System.nanoTime()
            }
        }
    }

    /** A file that runs [onWrite] each time something opens it for writing. Reading does not trigger it. */
    private class HookFile(path: String) : File(path) {
        @Volatile var onWrite: () -> Unit = {}
        override fun getPath(): String { onWrite(); return super.getPath() }
    }

    /** Connected on [id] unless it is null. Starts from whatever the journal at [path] holds. */
    private inner class Rig(
        id: Int? = L,
        timings: Timings = CALM,
        boot: () -> Int = { BOOT },
        wall: () -> Long = { WALL },
        private val path: File = File(tmp.root, "press"),
    ) {
        val sink = FakeSink()
        val logs = CopyOnWriteArrayList<String>()
        @Volatile var recheck: (GateResult.Allowed) -> Boolean = { true }
        @Volatile var onLog: (String) -> Unit = {}
        val file = HookFile(path.path)
        val seq = PressSequencer(sink, PressJournal(file), boot, { recheck(it) }, timings, wall) { logs += it; onLog(it) }

        init {
            rigs += this
            if (id != null) seq.onConnected(id)
        }

        fun sent() = sink.sent()
        fun journal() = PressJournal(path).read()
        fun submit(a: GateResult.Allowed = allowed()) = seq.submit(a)
        fun awaitClosed() = eventually("closed") { !seq.open }
        fun awaitSent(count: Int) = eventually("$count sent") { sink.calls.size >= count }

        /** Waits until a job has ended with the press still open, for the [times]th time. */
        fun awaitStillOpen(times: Int = 1) =
            eventually("still open, $times times") { logs.count { "stays open" in it } >= times }

        /** Shutdown waits for the sender's queue, so afterwards what has been sent is all there will be. */
        fun allSent(): List<Pair<Int, Int>> { seq.shutdown(); return sent() }

        /** A press blocked in its send, after [onEntered] has run there. */
        fun stuckPress(onEntered: () -> Unit = {}): Block {
            val b = Block()
            sink.onPress = { onEntered(); b() }
            assertTrue(submit())
            b.awaitEntered()
            return b
        }

        /** A press that went out and whose every release failed, so it is open and not in flight. */
        fun openAndIdle(times: Int = 1) {
            sink.onRelease = { throw IOException("no") }
            assertTrue(submit())
            awaitStillOpen(times)
            sink.onRelease = {}
        }

        fun lockOutByTicks() { seq.tick(1_000); seq.tick(1_200); assertTrue(seq.lockedOut) }
    }

    private val pressFile get() = File(tmp.root, "press")

    /** What a process that died with a press open leaves behind. */
    private fun leftOpen(n: Int = 3, id: Int = L, boot: Int = BOOT) =
        PressJournal(pressFile).open(OpenPress(n, id, boot, WALL))

    private fun leftTorn() = pressFile.writeText("1 3 15077")

    private fun eventually(what: String, condition: () -> Boolean) {
        val until = System.nanoTime() + TimeUnit.SECONDS.toNanos(WAIT_S)
        while (!condition()) {
            if (System.nanoTime() > until) fail("never: $what; " + rigs.map { "${it.sent()} ${it.logs}" })
            Thread.sleep(1)
        }
    }

    /** Fails if [block] does not come back, as it would not while another thread keeps the lock. */
    private fun comesBack(block: () -> Unit) {
        var thrown: Throwable? = null
        val t = thread(isDaemon = true) { try { block() } catch (e: Throwable) { thrown = e } }
        t.join(TimeUnit.SECONDS.toMillis(WAIT_S))
        assertFalse("still waiting at ${t.stackTrace.toList()}", t.isAlive)
        thrown?.let { throw it }
    }

    private fun assertCallbacksComeBack(rig: Rig) = comesBack {
        val s = rig.seq
        assertTrue(s.open); s.lockedOut
        assertFalse(s.submit(allowed()))
        s.onId(L); s.tick(5); s.onAcc(false); s.onDisconnected(); s.onConnected(null); s.onConnected(L)
    }

    private fun msBetween(fromNs: Long, toNs: Long) = (toNs - fromNs) / 1e6

    private val powerCycles = listOf<(PressSequencer) -> Unit>(
        { it.onAcc(false); it.onAcc(true) },
        { it.testerPowerCycled() },
    )

    // Press and release

    @Test fun `press then release`() {
        val r = Rig()
        assertTrue(r.submit())
        r.awaitClosed()
        assertEquals(listOf(press, release), r.sent())
        assertFalse(r.seq.lockedOut); assertNull(r.journal())
    }

    @Test fun `an undo sends its own n`() {
        val r = Rig()
        assertTrue(r.submit(allowed(undo = true)))
        r.awaitClosed()
        assertEquals(listOf(2 to 1, 2 to 0), r.sent())
    }

    @Test fun `press and release come from one named daemon thread, not the caller's`() {
        val r = Rig()
        r.submit(); r.awaitClosed()
        val (a, b) = r.sink.calls.map { it.thread }
        assertSame(a, b)
        assertNotSame(Thread.currentThread(), a)
        assertTrue(a.isDaemon); assertEquals("press-sender", a.name)
    }

    @Test fun `release is at least releaseAfterMs after the press returns`() {
        val r = Rig(timings = CALM.copy(releaseAfterMs = 120))
        r.submit(); r.awaitClosed()
        val (p, rel) = r.sink.calls
        assertTrue(msBetween(p.endNs, rel.startNs) >= 119)
    }

    @Test fun `press that throws is still released`() {
        for (t in listOf(IOException("binder"), OutOfMemoryError("binder"), InterruptedException())) {
            val r = Rig(timings = CALM.copy(releaseAfterMs = 60))
            r.sink.onPress = { throw t }
            assertTrue(r.submit()); r.awaitClosed()
            assertEquals(listOf(press, release), r.sent())
            val (p, rel) = r.sink.calls
            assertTrue(msBetween(p.endNs, rel.startNs) >= 59)
            assertNull(r.journal())
        }
    }

    @Test fun `a sink that leaves the thread interrupted cannot cut the hold short`() {
        val r = Rig(timings = CALM.copy(releaseAfterMs = 120))
        r.sink.onPress = { Thread.currentThread().interrupt() }
        r.submit(); r.awaitClosed()
        val (p, rel) = r.sink.calls
        assertTrue(msBetween(p.endNs, rel.startNs) >= 119)
    }

    @Test fun `release is retried until it goes out`() {
        val r = Rig(timings = CALM.copy(retryEveryMs = 20))
        val left = AtomicInteger(3)
        r.sink.onRelease = { if (left.getAndDecrement() > 0) throw IOException("no") }
        r.submit(); r.awaitClosed()
        assertEquals(listOf(press, release, release, release, release), r.sent())
        assertNull(r.journal())
        r.sink.calls.drop(1).zipWithNext { a, b -> assertTrue(msBetween(a.endNs, b.startNs) >= 19) }
    }

    @Test fun `the journal stays open until a release has gone out`() {
        val r = Rig()
        val seen = CopyOnWriteArrayList<OpenPress?>()
        r.sink.onRelease = { seen += r.journal(); if (seen.size < 3) throw IOException("no") }
        r.submit(); r.awaitClosed()
        assertEquals(List(3) { OpenPress(3, L, BOOT, WALL) }, seen.toList())
    }

    @Test fun `retries run out, press stays open, submit refuses`() {
        val r = Rig()
        r.openAndIdle()
        assertEquals(listOf(press) + List(1 + 20) { release }, r.sent()) // 100 ms / 5 ms
        assertTrue(r.seq.open); assertFalse(r.seq.lockedOut); assertFalse(r.submit())
        assertEquals(OpenPress(3, L, BOOT, WALL), r.journal())
    }

    @Test fun `journal close failing after the release leaves nothing open in memory`() {
        val r = Rig()
        r.sink.onRelease = { r.file.onWrite = { throw IOException("disk") } }
        r.submit(); r.awaitClosed()
        assertEquals(listOf(press, release), r.allSent())
        assertFalse(r.seq.lockedOut)
        assertTrue(r.logs.toString(), r.logs.any { "journal" in it })
        assertEquals(3, r.journal()?.n)
    }

    @Test fun `a log that throws changes nothing`() {
        val r = Rig()
        r.onLog = { throw IllegalStateException("log") }
        r.sink.onPress = { throw IOException("no") }
        val left = AtomicInteger(1)
        r.sink.onRelease = { if (left.getAndDecrement() > 0) throw IOException("no") }
        assertTrue(r.submit()); r.awaitClosed()
        assertEquals(listOf(press, release, release), r.sent())
        r.openAndIdle()
        r.seq.onId(OTHER); assertTrue(r.seq.lockedOut)
        r.seq.testerPowerCycled(); assertFalse(r.seq.open)
    }

    // Submit

    @Test fun `double submit sends one press`() {
        repeat(30) {
            val r = Rig()
            val b = Block()
            r.sink.onPress = b
            val barrier = CyclicBarrier(2)
            val yes = AtomicInteger()
            val threads = List(2) { thread(isDaemon = true) { barrier.await(); if (r.submit(allowed())) yes.incrementAndGet() } }
            threads.forEach { it.join() }
            b.open()
            r.awaitClosed()
            assertEquals(1, yes.get())
            assertEquals(listOf(press, release), r.allSent())
        }
    }

    @Test fun `a submit inside the recheck of another is refused`() {
        val r = Rig()
        var second: Boolean? = null
        r.recheck = { second = r.submit(allowed()); true }
        assertTrue(r.submit()); r.awaitClosed()
        assertEquals(false, second)
        assertEquals(listOf(press, release), r.allSent())
    }

    @Test fun `the same Allowed is good for one press`() {
        val r = Rig()
        val a = allowed()
        assertTrue(r.submit(a)); r.awaitClosed()
        assertFalse(r.submit(a)); assertFalse(r.seq.open)
        assertTrue(r.submit(allowed())); r.awaitClosed()
        assertEquals(listOf(press, release, press, release), r.allSent())
    }

    @Test fun `an Allowed the recheck refused is used up too`() {
        val r = Rig()
        val a = allowed()
        r.recheck = { false }
        assertTrue(r.submit(a)); r.awaitClosed()
        r.recheck = { true }
        assertFalse(r.submit(a))
        assertEquals(none, r.allSent())
    }

    @Test fun `a refused Allowed is not used up`() {
        val r = Rig(id = null)
        val a = allowed()
        assertFalse(r.submit(a))
        r.seq.onConnected(L)
        assertTrue(r.submit(a)); r.awaitClosed()
    }

    @Test fun `submit needs the id of the Allowed to be the current one`() {
        val r = Rig(id = null)
        fun refused(what: String) { assertFalse(what, r.submit()); assertFalse(r.seq.open) }
        refused("never connected")
        r.seq.onId(L); refused("an id before a connection")
        r.seq.onConnected(null); refused("no id yet")
        r.seq.onId(H); refused("the profile's other id")
        r.seq.onId(OTHER); refused("another id")
        r.seq.onId(L); r.seq.onDisconnected(); refused("disconnected")
        r.seq.onId(L); refused("a late id after a disconnect")
        assertEquals(none, r.sent()); assertNull(r.journal())
        r.seq.onConnected(L)
        assertTrue(r.submit()); r.awaitClosed()
        assertEquals(listOf(press, release), r.allSent())
    }

    @Test fun `an id of zero or less is no report`() {
        val r = Rig()
        r.seq.onId(0); r.seq.onId(-1)
        assertTrue(r.submit()); r.awaitClosed()
        val q = Rig(id = 0)
        assertFalse(q.submit())
        q.seq.onId(L)
        assertTrue(q.submit()); q.awaitClosed()
    }

    @Test fun `a connection with an id of zero does not lock an open press out`() {
        leftOpen()
        val r = Rig(id = 0)
        assertFalse(r.seq.lockedOut); assertTrue(r.seq.open)
        assertEquals(none, r.allSent())
    }

    @Test fun `submit needs the compiled-in profile of that id`() {
        val r = Rig()
        assertFalse(r.submit(allowed(profile = cts.copy(command = 11))))
        r.seq.onId(OTHER)
        assertFalse(r.submit(allowed(id = OTHER)))
        assertFalse(r.seq.open); assertEquals(none, r.allSent())
    }

    @Test fun `an n that is not the profile's is refused`() {
        val r = Rig()
        assertFalse(r.submit(allowed(test = tempUp.copy(n = 4))))
        assertFalse(r.seq.open); assertEquals(none, r.allSent())
    }

    @Test fun `submit is refused while locked out and after shutdown`() {
        val r = Rig()
        r.openAndIdle()
        r.seq.onId(OTHER)
        assertTrue(r.seq.lockedOut); assertFalse(r.submit()); assertFalse(r.submit(allowed(OTHER)))
        val q = Rig(path = File(tmp.root, "q"))
        q.seq.shutdown()
        assertFalse(q.submit()); assertFalse(q.seq.open)
    }

    // Before the press

    @Test fun `recheck false sends nothing and leaves no journal`() {
        val r = Rig()
        val writes = AtomicInteger()
        r.file.onWrite = { writes.incrementAndGet() }
        r.recheck = { false }
        assertTrue(r.submit()); r.awaitClosed()
        assertEquals(none, r.allSent())
        assertEquals("the journal was written", 0, writes.get())
        assertFalse(r.seq.lockedOut)
    }

    @Test fun `recheck throwing sends nothing and leaves no journal`() {
        for (t in listOf(IllegalStateException("gate"), StackOverflowError())) {
            val r = Rig()
            val writes = AtomicInteger()
            r.file.onWrite = { writes.incrementAndGet() }
            r.recheck = { throw t }
            assertTrue(r.submit()); r.awaitClosed()
            assertEquals(none, r.allSent()); assertEquals(0, writes.get())
        }
    }

    @Test fun `recheck gets the Allowed on the sender thread, before the press and the journal`() {
        val r = Rig()
        val a = allowed()
        val seen = CopyOnWriteArrayList<Any?>()
        r.recheck = { seen.addAll(listOf(it, Thread.currentThread(), r.sent(), r.journal())); true }
        r.submit(a); r.awaitClosed()
        assertEquals(listOf(a, r.sink.calls[0].thread, none, null), seen.toList())
    }

    @Test fun `journal is on disk before the press`() {
        val r = Rig()
        var seen: OpenPress? = null
        r.sink.onPress = { seen = r.journal() }
        r.submit(); r.awaitClosed()
        assertEquals(OpenPress(3, L, BOOT, WALL), seen)
    }

    @Test fun `the press is not sent while the journal is being written`() {
        val r = Rig()
        val b = Block()
        r.file.onWrite = b
        r.submit(); b.awaitEntered()
        assertEquals(none, r.sent()); assertTrue(r.seq.open)
        b.open(); r.awaitClosed()
        assertEquals(listOf(press, release), r.sent())
    }

    @Test fun `journal open failing sends nothing`() {
        val r = Rig()
        r.file.onWrite = { throw IOException("disk full") }
        assertTrue(r.submit()); r.awaitClosed()
        assertEquals(none, r.allSent())
        assertTrue(r.logs.any { "journal" in it }); assertFalse(r.seq.lockedOut)
    }

    @Test fun `journal open failing half way does not leave a torn line`() {
        val r = Rig()
        val writes = AtomicInteger()
        r.file.onWrite = { if (writes.getAndIncrement() == 0) { leftTorn(); throw IOException("disk full") } }
        assertTrue(r.submit()); r.awaitClosed()
        assertNull(r.journal()); assertEquals(none, r.allSent())
    }

    @Test fun `id changes between recheck and press`() {
        val changes = listOf<(PressSequencer) -> Unit>(
            { it.onId(OTHER) }, { it.onId(H) }, { it.onDisconnected() }, { it.onConnected(null) },
        )
        for (change in changes) {
            val r = Rig()
            r.recheck = { change(r.seq); true }
            assertTrue(r.submit()); r.awaitClosed()
            assertFalse(r.seq.lockedOut); assertNull(r.journal())
            assertEquals(none, r.allSent())
        }
    }

    @Test fun `id changes while the journal is being written`() {
        val r = Rig()
        val writes = AtomicInteger()
        r.file.onWrite = { if (writes.getAndIncrement() == 0) r.seq.onId(OTHER) }
        assertTrue(r.submit()); r.awaitClosed()
        assertTrue(r.file.exists()); assertNull(r.journal())
        assertEquals(none, r.allSent()); assertFalse(r.seq.lockedOut)
    }

    @Test fun `boot count and wall clock that throw do not stop a press`() {
        val r = Rig(boot = { error("settings") }, wall = { error("clock") })
        var seen: OpenPress? = null
        r.sink.onPress = { seen = r.journal() }
        r.submit(); r.awaitClosed()
        assertEquals(OpenPress(3, L, -1, 0), seen)
        assertEquals(listOf(press, release), r.sent())
    }

    @Test fun `a recheck that hangs into a lockout sends nothing when it comes back`() {
        val r = Rig()
        val b = Block()
        r.recheck = { b(); true }
        r.submit(); b.awaitEntered()
        r.lockOutByTicks()
        b.open(); r.awaitClosed()
        assertFalse(r.seq.lockedOut); assertNull(r.journal())
        assertEquals(none, r.allSent())
    }

    @Test fun `a journal that hangs into a lockout sends nothing when it comes back`() {
        val r = Rig()
        val b = Block()
        r.file.onWrite = b
        r.submit(); b.awaitEntered()
        r.lockOutByTicks()
        b.open(); r.awaitClosed()
        assertFalse(r.seq.lockedOut); assertNull(r.journal())
        assertEquals(none, r.allSent())
    }

    // The id, before every release

    @Test fun `service death between press and release recovers on reconnect`() {
        val r = Rig()
        r.sink.onPress = { r.seq.onDisconnected(); throw IOException("dead") }
        r.submit(); r.awaitStillOpen()
        assertEquals(listOf(press), r.sent())
        assertTrue(r.seq.open); assertFalse(r.seq.lockedOut); assertEquals(3, r.journal()?.n)
        r.seq.onConnected(null); r.seq.tick(1)
        assertEquals(listOf(press), r.sent())
        r.seq.onId(L); r.awaitClosed()
        assertEquals(listOf(press, release), r.allSent()); assertNull(r.journal())
    }

    @Test fun `id change between press and release never sends to the new handler`() {
        for (other in listOf(OTHER, H)) {
            val r = Rig()
            r.sink.onPress = { r.seq.onId(other) }
            r.submit(); r.awaitStillOpen()
            assertTrue(r.seq.lockedOut); assertTrue(r.seq.open); assertEquals(3, r.journal()?.n)
            r.seq.tick(1); r.seq.onId(other)
            assertEquals(listOf(press), r.allSent())
            PressJournal(pressFile).close()
        }
    }

    @Test fun `id change between retries stops them`() {
        val r = Rig()
        r.sink.onRelease = { if (r.sink.calls.size == 3) r.seq.onId(OTHER); throw IOException("no") }
        r.submit(); r.awaitStillOpen()
        assertTrue(r.seq.lockedOut)
        assertEquals(listOf(press, release, release), r.allSent())
    }

    @Test fun `disconnect between retries stops them without a lockout`() {
        val r = Rig()
        r.sink.onRelease = { if (r.sink.calls.size == 3) r.seq.onDisconnected(); throw IOException("no") }
        r.submit(); r.awaitStillOpen()
        assertFalse(r.seq.lockedOut); assertTrue(r.seq.open)
        assertEquals(listOf(press, release, release), r.allSent())
    }

    @Test fun `id change between a recovery's retries stops them`() {
        leftOpen()
        val r = Rig(id = null)
        r.sink.onRelease = { if (r.sink.calls.size == 2) r.seq.onId(OTHER); throw IOException("no") }
        r.seq.onConnected(L); r.awaitStillOpen()
        assertTrue(r.seq.lockedOut)
        assertEquals(listOf(release, release), r.allSent())
    }

    // Watchdog

    @Test fun `blocked press gets a watchdog release, then its own`() {
        val r = Rig(timings = QUICK_DOG)
        val before = System.nanoTime()
        val b = r.stuckPress()
        r.awaitSent(2)
        assertTrue(msBetween(before, r.sink.calls[1].startNs) >= 49)
        assertTrue(r.seq.open); assertEquals(3, r.journal()?.n)
        b.open(); r.awaitClosed()
        assertEquals(listOf(press, release, release), r.allSent())
        val (p, dog, own) = r.sink.calls
        assertNotSame(p.thread, dog.thread); assertSame(p.thread, own.thread)
        assertTrue(dog.thread.isDaemon); assertEquals("press-watchdog", dog.thread.name)
        assertTrue(msBetween(p.endNs, own.startNs) >= 9)
        assertNull(r.journal())
    }

    @Test fun `no watchdog release for a press that returned`() {
        val r = Rig(timings = Timings(releaseAfterMs = 1500, watchdogMs = 700))
        r.submit(); r.awaitClosed()
        assertEquals(listOf(press, release), r.allSent())
    }

    @Test fun `watchdog with a changed id sends nothing and locks out`() {
        val r = Rig(timings = QUICK_DOG)
        val b = r.stuckPress(onEntered = { r.seq.onId(OTHER) })
        eventually("locked out") { r.seq.lockedOut }
        assertEquals(listOf(press), r.sent())
        b.open(); r.awaitStillOpen()
        assertEquals(listOf(press), r.allSent()); assertEquals(3, r.journal()?.n)
    }

    @Test fun `watchdog with an unknown id sends nothing and does not lock out`() {
        val r = Rig(timings = QUICK_DOG)
        val b = r.stuckPress(onEntered = { r.seq.onDisconnected() })
        eventually("the watchdog looked") { r.logs.any { "watchdog" in it } }
        assertEquals(listOf(press), r.sent()); assertFalse(r.seq.lockedOut)
        b.open(); r.awaitStillOpen()
        assertEquals(listOf(press), r.allSent())
    }

    @Test fun `a watchdog release that throws is logged and the sender's own follows`() {
        val r = Rig(timings = QUICK_DOG)
        val releases = AtomicInteger()
        r.sink.onRelease = { if (releases.getAndIncrement() == 0) throw OutOfMemoryError("dog bite") }
        val b = r.stuckPress()
        eventually("logged") { r.logs.any { "watchdog" in it && "dog bite" in it } }
        assertTrue(r.seq.open); assertFalse(r.seq.lockedOut)
        b.open(); r.awaitClosed()
        assertEquals(listOf(press, release, release), r.allSent())
    }

    @Test fun `the watchdog works again for the next press, also after a release that threw`() {
        val r = Rig(timings = QUICK_DOG)
        val releases = AtomicInteger()
        r.sink.onRelease = { if (releases.getAndIncrement() == 0) throw OutOfMemoryError("dog") }
        repeat(2) { i ->
            val b = Block()
            r.sink.onPress = b
            eventually("submit accepted") { r.submit() }
            r.awaitSent(3 * i + 2)
            b.open(); r.awaitClosed()
        }
        assertEquals(List(2) { listOf(press, release, release) }.flatten(), r.allSent())
    }

    @Test fun `submit refuses while a watchdog release is still going out`() {
        val r = Rig(timings = QUICK_DOG)
        val dog = Block()
        val releases = AtomicInteger()
        r.sink.onRelease = { if (releases.getAndIncrement() == 0) dog() }
        val b = r.stuckPress()
        dog.awaitEntered()
        b.open(); r.awaitClosed()
        assertFalse(r.submit())
        assertEquals(listOf(press, release, release), r.sent())
        dog.open()
        val p = Block()
        r.sink.onPress = p
        eventually("submit accepted") { r.submit() }
        p.open(); r.awaitClosed()
        assertEquals(press, r.allSent()[3])
    }

    // Recovery

    @Test fun `new process with an open press sends one release, same n`() {
        for (n in cts.ns) for (id in listOf(L, H)) {
            leftOpen(n = n, id = id)
            val r = Rig(id = null)
            assertTrue(r.seq.open); assertFalse(r.seq.lockedOut); assertFalse(r.submit())
            r.seq.onConnected(id); r.awaitClosed()
            r.seq.tick(1); r.seq.onId(id)
            assertEquals(listOf(n to 0), r.allSent()); assertNull(r.journal())
        }
    }

    @Test fun `nothing is sent until an id is known`() {
        leftOpen()
        val r = Rig(id = null)
        r.seq.tick(1); r.seq.onId(L); r.seq.tick(2); r.seq.onConnected(null); r.seq.tick(3); r.seq.onId(0)
        assertEquals(none, r.allSent())
        assertTrue(r.seq.open); assertEquals(3, r.journal()?.n)
    }

    @Test fun `an id after the connection recovers`() {
        leftOpen()
        val r = Rig(id = null)
        r.seq.onConnected(null); r.seq.onId(L); r.awaitClosed()
        assertEquals(listOf(release), r.allSent())
    }

    @Test fun `a recovery from a connection or an id report is retried`() {
        for (start in listOf<(PressSequencer) -> Unit>({ it.onConnected(L) }, { it.onConnected(null); it.onId(L) })) {
            leftOpen()
            val r = Rig(id = null)
            r.sink.onRelease = { throw IOException("no") }
            start(r.seq); r.awaitStillOpen()
            assertEquals(List(1 + 20) { release }, r.sent())
            assertEquals(3, r.journal()?.n)
        }
    }

    @Test fun `a tick makes a single attempt`() {
        val r = Rig()
        r.openAndIdle()
        val before = r.sink.calls.size
        r.sink.onRelease = { throw IOException("no") }
        r.seq.tick(1); r.awaitStillOpen(2)
        assertEquals(before + 1, r.sink.calls.size)
        r.seq.tick(2); r.awaitStillOpen(3)
        assertEquals(before + 2, r.sink.calls.size)
        r.sink.onRelease = {}
        r.seq.tick(3); r.awaitClosed()
        assertEquals(before + 3, r.allSent().size); assertNull(r.journal())
    }

    @Test fun `one sequence at a time`() {
        leftOpen()
        val r = Rig(id = null)
        val b = Block()
        r.sink.onRelease = b
        r.seq.onConnected(L); b.awaitEntered()
        r.seq.tick(1); r.seq.onId(L); r.seq.onConnected(L); r.seq.tick(2)
        b.open(); r.awaitClosed()
        assertEquals(listOf(release), r.allSent())
    }

    @Test fun `a press in flight is not recovered as well`() {
        val r = Rig()
        val b = r.stuckPress()
        r.seq.tick(1); r.seq.onId(L); r.seq.onDisconnected(); r.seq.onConnected(L); r.seq.tick(2)
        b.open(); r.awaitClosed()
        assertEquals(listOf(press, release), r.allSent())
    }

    @Test fun `an id that comes back before the release does not lock out`() {
        val r = Rig()
        val b = r.stuckPress()
        r.seq.onId(OTHER); r.seq.tick(1)
        assertFalse(r.seq.lockedOut)
        r.seq.onId(L)
        b.open(); r.awaitClosed()
        assertEquals(listOf(press, release), r.allSent())
    }

    @Test fun `a new press works after a recovery`() {
        leftOpen()
        val r = Rig(id = null)
        r.seq.onConnected(L); r.awaitClosed()
        assertTrue(r.submit(allowed(test = fanUp))); r.awaitClosed()
        assertEquals(listOf(release, 10 to 1, 10 to 0), r.allSent())
    }

    // Lockout

    @Test fun `different id locks out and sends nothing`() {
        for (other in listOf(OTHER, H)) {
            for (start in listOf<(PressSequencer) -> Unit>({ it.onConnected(other) }, { it.onConnected(null); it.onId(other) })) {
                leftOpen()
                val r = Rig(id = null)
                start(r.seq)
                assertTrue(r.seq.lockedOut); assertTrue(r.seq.open)
                r.seq.tick(1); r.seq.tick(100_000)
                assertFalse(r.submit(allowed(other)))
                assertEquals(none, r.allSent()); assertEquals(3, r.journal()?.n)
            }
        }
    }

    @Test fun `locked out then a matching id clears`() {
        for (back in listOf<(PressSequencer) -> Unit>({ it.onId(L) }, { it.onDisconnected(); it.onConnected(L) })) {
            leftOpen()
            val r = Rig(id = OTHER)
            assertTrue(r.seq.lockedOut)
            back(r.seq); r.awaitClosed()
            assertFalse(r.seq.lockedOut); assertNull(r.journal())
            assertTrue(r.submit()); r.awaitClosed()
            assertEquals(listOf(release, press, release), r.allSent())
        }
    }

    @Test fun `locked out by time on a matching id still tries at every tick`() {
        val r = Rig()
        r.openAndIdle()
        r.sink.onRelease = { throw IOException("no") }
        r.seq.tick(1000); r.awaitStillOpen(2)
        r.seq.tick(1200); r.awaitStillOpen(3)
        assertTrue(r.seq.lockedOut)
        r.sink.onRelease = {}
        r.seq.tick(1300); r.awaitClosed()
        assertFalse(r.seq.lockedOut); assertNull(r.journal())
    }

    @Test fun `id unknown for recoverWithinMs locks out`() {
        leftOpen()
        val r = Rig(id = null)
        r.seq.onConnected(null)
        r.seq.tick(5_000); r.seq.tick(5_199)
        assertFalse(r.seq.lockedOut)
        r.seq.tick(5_200)
        assertTrue(r.seq.lockedOut)
        assertEquals(none, r.allSent()); assertEquals(3, r.journal()?.n)
    }

    @Test fun `the lockout timer runs only while connected, and starts again with each connection`() {
        leftOpen()
        val r = Rig(id = null)
        r.seq.tick(0); r.seq.tick(10_000)
        assertFalse("never connected", r.seq.lockedOut)
        r.seq.onConnected(null); r.seq.tick(10_000); r.seq.tick(10_199)
        r.seq.onDisconnected(); r.seq.tick(20_000); r.seq.tick(30_000)
        assertFalse("disconnected", r.seq.lockedOut)
        r.seq.onConnected(null); r.seq.tick(30_000); r.seq.tick(30_199)
        assertFalse("not from the earlier connection", r.seq.lockedOut)
        r.seq.onConnected(null); r.seq.tick(30_200)
        assertFalse("not from the connection before a reconnect", r.seq.lockedOut)
        r.seq.tick(30_400)
        assertTrue(r.seq.lockedOut)
    }

    @Test fun `the timer restarts when nowMs goes backwards`() {
        leftOpen()
        val r = Rig(id = null)
        r.seq.onConnected(null)
        r.seq.tick(1_000); r.seq.tick(1_150)
        r.seq.tick(1_100); r.seq.tick(1_299)
        assertFalse(r.seq.lockedOut)
        r.seq.tick(5); r.seq.tick(204)
        assertFalse(r.seq.lockedOut)
        r.seq.tick(205)
        assertTrue(r.seq.lockedOut)
    }

    @Test fun `the timer starts once the press is open and idle`() {
        val r = Rig()
        r.seq.tick(0)
        r.openAndIdle()
        r.sink.onRelease = { throw IOException("no") }
        r.seq.tick(10_000); r.awaitStillOpen(2)
        assertFalse(r.seq.lockedOut)
        r.seq.tick(10_199); r.awaitStillOpen(3)
        assertFalse(r.seq.lockedOut)
        r.seq.tick(10_200)
        assertTrue(r.seq.lockedOut)
    }

    @Test fun `a recovery that hangs does not stop the timer`() {
        leftOpen()
        val r = Rig(id = null)
        val b = Block()
        r.sink.onRelease = b
        r.seq.onConnected(L); b.awaitEntered()
        r.lockOutByTicks()
        b.open(); r.awaitClosed()
        assertFalse(r.seq.lockedOut); assertEquals(listOf(release), r.allSent())
    }

    @Test fun `a press in flight longer than recoverWithinMs locks out, and its release unlocks`() {
        val r = Rig()
        val b = r.stuckPress()
        r.seq.tick(1_000); r.seq.tick(1_199)
        assertFalse(r.seq.lockedOut)
        r.seq.tick(1_100); r.seq.tick(1_299)
        assertFalse("went backwards", r.seq.lockedOut)
        r.seq.onDisconnected(); r.seq.onConnected(L)
        r.seq.tick(1_300)
        assertTrue(r.seq.lockedOut); assertFalse(r.submit()); assertEquals(3, r.journal()?.n)
        b.open(); r.awaitClosed()
        assertFalse(r.seq.lockedOut); assertNull(r.journal())
        assertEquals(listOf(press, release), r.allSent())
    }

    @Test fun `the in-flight timer starts again with each press`() {
        val r = Rig()
        val first = r.stuckPress()
        r.seq.tick(1_000)
        first.open(); r.awaitClosed()
        val second = r.stuckPress()
        r.seq.tick(1_200)
        assertFalse(r.seq.lockedOut)
        second.open(); r.awaitClosed()
    }

    // What clears a lockout

    @Test fun `boot count, ACC 0 to 1, tester tap each clear lockout`() {
        for (clear in powerCycles) {
            leftOpen()
            val r = Rig(id = OTHER)
            assertTrue(r.seq.lockedOut)
            clear(r.seq)
            assertFalse(r.seq.lockedOut); assertFalse(r.seq.open); assertNull(r.journal())
            r.seq.onId(L)
            assertTrue(r.submit()); r.awaitClosed()
            assertEquals(listOf(press, release), r.allSent())
        }
        leftOpen()
        assertTrue(Rig(id = OTHER, boot = { BOOT }).seq.lockedOut)
        val rebooted = Rig(id = OTHER, boot = { BOOT + 1 })
        assertFalse(rebooted.seq.lockedOut); assertFalse(rebooted.seq.open); assertNull(rebooted.journal())
    }

    @Test fun `ACC 1 without a 0 first does not clear`() {
        leftOpen()
        val r = Rig(id = OTHER)
        r.seq.onAcc(true); r.seq.onAcc(true)
        assertTrue(r.seq.lockedOut)
        r.seq.onAcc(false)
        assertTrue("a 0 alone", r.seq.lockedOut); assertEquals(3, r.journal()?.n)
        r.seq.onAcc(true)
        assertFalse(r.seq.lockedOut)
    }

    @Test fun `ACC changes and taps while not locked out do nothing`() {
        leftOpen()
        val r = Rig(id = null)
        r.seq.onAcc(false); r.seq.onAcc(true); r.seq.testerPowerCycled()
        assertTrue(r.seq.open); assertEquals(3, r.journal()?.n)
        r.seq.onAcc(false)
        r.seq.onConnected(OTHER)
        r.seq.onAcc(true)
        assertTrue("the 0 was before the lockout", r.seq.lockedOut)
    }

    @Test fun `a 0 from one lockout does not count for the next`() {
        val r = Rig()
        r.openAndIdle()
        r.seq.onId(OTHER); r.seq.onAcc(false)
        r.seq.onId(L); r.awaitClosed()
        r.openAndIdle(times = 2)
        r.seq.onId(OTHER); r.seq.onAcc(true)
        assertTrue(r.seq.lockedOut)
    }

    @Test fun `journal close failing while clearing is logged and clears in memory`() {
        leftOpen()
        val r = Rig(id = OTHER)
        r.file.onWrite = { throw IOException("disk") }
        r.seq.testerPowerCycled()
        assertFalse(r.seq.lockedOut); assertFalse(r.seq.open)
        assertTrue(r.logs.any { "journal" in it })
    }

    @Test fun `submit and recovery wait for a clear that is still running`() {
        leftOpen()
        val r = Rig(id = OTHER)
        val b = Block()
        r.file.onWrite = b
        val t = thread(isDaemon = true) { r.seq.testerPowerCycled() }
        b.awaitEntered()
        comesBack { r.seq.onId(L); r.seq.tick(1); assertFalse(r.submit()); assertTrue(r.seq.open) }
        b.open(); t.join()
        assertFalse(r.seq.open)
        assertTrue(r.submit()); r.awaitClosed()
        assertEquals("no release while clearing", listOf(press, release), r.allSent())
    }

    @Test fun `stuck press, lockout, power cycle, then the press returns`() {
        for (signal in powerCycles) {
            val r = Rig()
            val b = r.stuckPress()
            r.lockOutByTicks()
            signal(r.seq)
            assertTrue(r.seq.lockedOut); assertTrue(r.seq.open); assertFalse(r.submit()); assertEquals(3, r.journal()?.n)
            b.open(); r.awaitClosed()
            assertFalse(r.seq.lockedOut); assertNull(r.journal())
            assertEquals(listOf(press, release), r.allSent())
        }
    }

    private val releaseBlockers = listOf<(PressSequencer) -> Unit>({ it.onDisconnected() }, { it.onId(OTHER) })

    @Test fun `a power cycle before a stuck press lands does not clear it`() {
        for (signal in powerCycles) for (block in releaseBlockers) for (throws in listOf(false, true)) {
            val r = Rig()
            val b = Block()
            r.sink.onPress = { b(); if (throws) throw IOException("dead") }
            assertTrue(r.submit())
            b.awaitEntered()
            r.lockOutByTicks()
            signal(r.seq)
            block(r.seq)
            b.open(); r.awaitStillOpen()
            assertTrue(r.seq.lockedOut); assertTrue(r.seq.open); assertFalse(r.submit())
            assertEquals(3, r.journal()?.n); assertEquals(listOf(press), r.sent())

            r.seq.onAcc(true)
            assertTrue("the 0 went with the dropped signal", r.seq.lockedOut)
            signal(r.seq)
            assertFalse(r.seq.lockedOut); assertFalse(r.seq.open); assertNull(r.journal())
            assertEquals(listOf(press), r.allSent())
        }
    }

    @Test fun `a press that lands after the power cycle is still released when its id is back`() {
        val r = Rig()
        val b = r.stuckPress()
        r.lockOutByTicks()
        r.seq.testerPowerCycled()
        r.seq.onDisconnected()
        b.open(); r.awaitStillOpen()
        r.seq.onConnected(L); r.awaitClosed()
        assertFalse(r.seq.lockedOut); assertNull(r.journal())
        assertEquals(listOf(press, release), r.allSent())
    }

    @Test fun `a second off and on that ends after the press landed clears`() {
        val r = Rig()
        val b = r.stuckPress()
        r.lockOutByTicks()
        r.seq.onAcc(false); r.seq.onAcc(true); r.seq.onAcc(false)
        r.seq.onDisconnected()
        b.open(); r.awaitStillOpen()
        assertTrue(r.seq.lockedOut)
        r.seq.onAcc(true)
        assertFalse(r.seq.lockedOut); assertFalse(r.seq.open); assertNull(r.journal())
    }

    @Test fun `a power cycle after the press returned applies when the job ends without a release`() {
        for (signal in powerCycles) for (block in releaseBlockers) {
            val r = Rig()
            val b = Block()
            r.sink.onRelease = { b(); throw IOException("no") }
            assertTrue(r.submit())
            b.awaitEntered()
            r.lockOutByTicks()
            signal(r.seq)
            assertTrue(r.seq.lockedOut); assertEquals(3, r.journal()?.n)
            block(r.seq)
            b.open(); r.awaitClosed()
            assertFalse(r.seq.lockedOut); assertNull(r.journal())
            assertEquals(listOf(press, release), r.allSent())
        }
    }

    @Test fun `a power cycle while the recheck hangs changes nothing, as nothing is sent`() {
        for (signal in powerCycles) {
            val r = Rig()
            val b = Block()
            r.recheck = { b(); true }
            r.submit(); b.awaitEntered()
            r.lockOutByTicks()
            signal(r.seq)
            assertTrue(r.seq.lockedOut)
            b.open(); r.awaitClosed()
            assertFalse(r.seq.lockedOut); assertNull(r.journal())
            assertEquals(none, r.allSent())
        }
    }

    @Test fun `a power cycle during a recovery waits for it too`() {
        leftOpen()
        val r = Rig(id = null)
        val b = Block()
        r.sink.onRelease = { b(); throw IOException("no") }
        r.seq.onConnected(L); b.awaitEntered()
        r.lockOutByTicks()
        r.seq.testerPowerCycled()
        assertTrue(r.seq.lockedOut); assertEquals(3, r.journal()?.n)
        b.open(); r.awaitClosed()
        assertFalse(r.seq.lockedOut); assertNull(r.journal())
    }

    @Test fun `a power cycle during one job does not clear a later press`() {
        val r = Rig()
        val b = r.stuckPress()
        r.lockOutByTicks()
        r.seq.testerPowerCycled()
        b.open(); r.awaitClosed()
        r.openAndIdle()
        r.seq.onId(OTHER)
        assertTrue(r.seq.lockedOut); assertTrue(r.seq.open); assertEquals(3, r.journal()?.n)
    }

    // A different boot count

    @Test fun `after a reboot the release is still tried`() {
        leftOpen(boot = BOOT - 1)
        val r = Rig(id = null)
        assertTrue(r.seq.open); assertFalse(r.seq.lockedOut)
        r.seq.onConnected(L); r.awaitClosed()
        assertEquals(listOf(release), r.allSent()); assertNull(r.journal())
    }

    @Test fun `boot count differs and id never matches closes without lockout`() {
        leftOpen(boot = BOOT - 1)
        val r = Rig(id = OTHER)
        assertFalse(r.seq.open); assertFalse(r.seq.lockedOut); assertNull(r.journal())
        assertEquals(none, r.allSent())
    }

    @Test fun `boot count differs and the id stays unknown closes without lockout`() {
        leftOpen(boot = BOOT - 1)
        val r = Rig(id = null)
        r.seq.onConnected(null); r.seq.tick(1_000); r.seq.tick(1_199)
        assertTrue(r.seq.open)
        r.seq.tick(1_200)
        assertFalse(r.seq.open); assertFalse(r.seq.lockedOut); assertNull(r.journal())
        r.seq.onId(L)
        assertEquals(none, r.allSent())
    }

    @Test fun `boot count differs and the id changes between retries closes without lockout`() {
        leftOpen(boot = BOOT - 1)
        val r = Rig(id = null)
        r.sink.onRelease = { r.seq.onId(OTHER); throw IOException("no") }
        r.seq.onConnected(L); r.awaitClosed()
        assertFalse(r.seq.lockedOut); assertNull(r.journal())
        assertEquals(listOf(release), r.allSent())
    }

    @Test fun `boot count differs and a recovery hangs past the time closes when it ends`() {
        leftOpen(boot = BOOT - 1)
        val r = Rig(id = null)
        val b = Block()
        r.sink.onRelease = { b(); throw IOException("no") }
        r.seq.onConnected(L); b.awaitEntered()
        r.seq.tick(1_000); r.seq.tick(1_200)
        assertFalse(r.seq.lockedOut); assertTrue(r.seq.open); assertEquals(3, r.journal()?.n)
        b.open(); r.awaitClosed()
        assertFalse(r.seq.lockedOut); assertNull(r.journal())
    }

    @Test fun `a boot count that cannot be read is not a different one`() {
        val cases = listOf<Pair<Int, () -> Int>>(
            -1 to { BOOT }, BOOT to { -1 }, BOOT to { error("settings") }, -1 to { -1 },
        )
        for ((then, now) in cases) {
            leftOpen(boot = then)
            val r = Rig(id = OTHER, boot = now)
            assertTrue(r.seq.lockedOut); assertEquals(3, r.journal()?.n)
        }
    }

    // A journal that cannot be acted on

    @Test fun `a torn journal locks out rather than guessing n`() {
        leftTorn()
        for (boot in listOf(BOOT, BOOT + 1, -1)) {
            val r = Rig(id = null, boot = { boot })
            assertTrue(r.seq.lockedOut); assertTrue(r.seq.open)
            r.seq.onConnected(L); r.seq.tick(1); r.seq.tick(100_000); r.seq.onId(H); r.seq.onId(L)
            assertFalse(r.submit())
            assertTrue(r.seq.lockedOut)
            assertEquals(none, r.allSent())
            assertEquals(-1, r.journal()?.n)
        }
    }

    @Test fun `an id with no profile, or an n that is not its own, locks out and sends nothing`() {
        for ((n, id) in listOf(3 to OTHER, 4 to L, 0 to L, -1 to L)) {
            leftOpen(n = n, id = id)
            val r = Rig(id = null)
            assertTrue("$n on $id", r.seq.lockedOut)
            r.seq.onConnected(id); r.seq.onId(L); r.seq.tick(1); r.seq.tick(100_000)
            assertTrue(r.seq.lockedOut); assertFalse(r.submit())
            assertEquals(none, r.allSent())
            assertEquals(n, r.journal()?.n)
        }
    }

    @Test fun `a power cycle clears a torn journal`() {
        for (signal in powerCycles) {
            leftTorn()
            val r = Rig()
            assertTrue(r.seq.lockedOut)
            signal(r.seq)
            assertFalse(r.seq.lockedOut); assertFalse(r.seq.open); assertNull(r.journal())
            assertTrue(r.submit()); r.awaitClosed()
            assertEquals(listOf(press, release), r.allSent())
        }
    }

    @Test fun `a different boot count clears a journal that can be read but not acted on`() {
        leftOpen(n = 4, boot = BOOT - 1)
        val r = Rig()
        assertFalse(r.seq.lockedOut); assertFalse(r.seq.open); assertNull(r.journal())
        assertEquals(none, r.allSent())
    }

    @Test fun `no journal, nothing open`() {
        val r = Rig(id = null)
        assertFalse(r.seq.open); assertFalse(r.seq.lockedOut)
        r.seq.onConnected(L); r.seq.tick(1)
        assertEquals(none, r.allSent())
    }

    // The lock is not held while anything slow runs

    @Test fun `a blocked press does not block the callbacks`() {
        val r = Rig()
        val b = r.stuckPress()
        assertCallbacksComeBack(r)
        b.open(); r.awaitClosed()
    }

    @Test fun `a blocked release does not block the callbacks`() {
        val r = Rig()
        val b = Block()
        r.sink.onRelease = b
        r.submit(); b.awaitEntered()
        assertCallbacksComeBack(r)
        b.open(); r.awaitClosed()
    }

    @Test fun `a blocked watchdog release does not block the callbacks`() {
        val r = Rig(timings = QUICK_DOG)
        val dog = Block()
        r.sink.onRelease = dog
        val b = r.stuckPress()
        dog.awaitEntered()
        assertCallbacksComeBack(r)
        dog.open(); b.open(); r.awaitClosed()
    }

    @Test fun `a blocked recheck does not block the callbacks`() {
        val r = Rig()
        val b = Block()
        r.recheck = { b(); true }
        r.submit(); b.awaitEntered()
        assertCallbacksComeBack(r)
        b.open(); r.awaitClosed()
    }

    @Test fun `a blocked journal open does not block the callbacks`() {
        val r = Rig()
        val b = Block()
        r.file.onWrite = b
        r.submit(); b.awaitEntered()
        assertCallbacksComeBack(r)
        b.open(); r.awaitClosed()
    }

    @Test fun `a blocked journal close does not block the callbacks`() {
        val r = Rig()
        val b = Block()
        r.sink.onRelease = { r.file.onWrite = b }
        r.submit(); b.awaitEntered()
        assertCallbacksComeBack(r)
        b.open(); r.awaitClosed()
    }

    @Test fun `a blocked clear does not block the callbacks`() {
        leftOpen()
        val r = Rig(id = OTHER)
        val b = Block()
        r.file.onWrite = b
        val t = thread(isDaemon = true) { r.seq.testerPowerCycled() }
        b.awaitEntered()
        assertCallbacksComeBack(r)
        b.open(); t.join()
        assertFalse(r.seq.open)
    }

    @Test fun `a blocked log does not block the callbacks`() {
        leftOpen()
        val r = Rig(id = null)
        val b = Block()
        r.onLog = { if ("locked out" in it) b() }
        val t = thread(isDaemon = true) { r.seq.onConnected(OTHER) }
        b.awaitEntered()
        assertCallbacksComeBack(r)
        b.open(); t.join()
    }

    // Shutdown

    @Test fun `shutdown mid-press waits for the release`() {
        val r = Rig()
        val b = r.stuckPress()
        val t = thread(isDaemon = true) { r.seq.shutdown() }
        eventually("waiting in shutdown") { t.state == Thread.State.TIMED_WAITING }
        assertEquals(listOf(press), r.sent())
        b.open()
        t.join(TimeUnit.SECONDS.toMillis(WAIT_S))
        assertFalse(t.isAlive)
        assertEquals(listOf(press, release), r.sent())
        assertFalse(r.seq.open); assertNull(r.journal())
    }

    @Test fun `shutdown straight after submit waits for both`() {
        repeat(20) {
            val r = Rig()
            assertTrue(r.submit())
            r.seq.shutdown()
            assertEquals(listOf(press, release), r.sent())
            assertFalse(r.seq.open); assertNull(r.journal())
        }
    }

    @Test fun `shutdown waits for the retries`() {
        val r = Rig()
        val left = AtomicInteger(15)
        r.sink.onRelease = { if (left.getAndDecrement() > 0) throw IOException("no") }
        r.submit(); r.seq.shutdown()
        assertEquals(1 + 16, r.sent().size)
        assertFalse(r.seq.open); assertNull(r.journal())
    }

    @Test fun `the bound is watchdog, releaseAfter, retryFor and a second`() {
        val r = Rig(timings = QUICK_DOG)
        r.stuckPress()
        val before = System.nanoTime()
        comesBack { r.seq.shutdown() }
        assertTrue(msBetween(before, System.nanoTime()) >= 50 + 10 + 100 + 1000 - 1)
    }

    @Test fun `a press that never returns does not hang shutdown, and has had its watchdog release`() {
        val r = Rig(timings = QUICK_DOG)
        r.stuckPress()
        comesBack { r.seq.shutdown() }
        assertEquals(listOf(press, release), r.sent())
        assertTrue(r.seq.open); assertEquals(3, r.journal()?.n)
    }

    @Test fun `a press that returns after shutdown gave up is released, and the journal is left alone`() {
        val r = Rig(timings = QUICK_DOG)
        val b = r.stuckPress()
        comesBack { r.seq.shutdown() }
        PressJournal(pressFile).open(OpenPress(10, L, BOOT, 7)) // as a new sequencer would
        b.open(); r.awaitClosed()
        assertEquals(listOf(press, release, release), r.sent())
        assertEquals(OpenPress(10, L, BOOT, 7), r.journal())
    }

    @Test fun `a press that returns after shutdown and a disconnect or id change is not released`() {
        for (change in listOf<(PressSequencer) -> Unit>({ it.onDisconnected() }, { it.onId(OTHER) })) {
            val r = Rig(timings = QUICK_DOG)
            val b = r.stuckPress()
            comesBack { r.seq.shutdown() }
            change(r.seq)
            b.open(); r.awaitStillOpen()
            assertEquals(listOf(press, release), r.sent()); assertEquals(3, r.journal()?.n)
            PressJournal(pressFile).close()
        }
    }

    @Test fun `no journal and no press start after shutdown gave up in the recheck`() {
        val r = Rig(timings = QUICK_DOG)
        val b = Block()
        r.recheck = { b(); true }
        r.submit(); b.awaitEntered()
        comesBack { r.seq.shutdown() }
        PressJournal(pressFile).open(OpenPress(10, L, BOOT, 7)) // as a new sequencer would
        b.open(); r.awaitClosed()
        assertEquals(none, r.sent()); assertEquals(OpenPress(10, L, BOOT, 7), r.journal())
    }

    @Test fun `no press starts after shutdown gave up in the journal`() {
        val r = Rig(timings = QUICK_DOG)
        val b = Block()
        r.file.onWrite = b
        r.submit(); b.awaitEntered()
        comesBack { r.seq.shutdown() }
        b.open(); r.awaitClosed()
        assertEquals(none, r.sent())
    }

    @Test fun `shutdown stops the threads`() {
        val r = Rig(timings = QUICK_DOG)
        val b = r.stuckPress()
        r.awaitSent(2)
        b.open(); r.awaitClosed()
        r.seq.shutdown()
        eventually("threads ended") { r.sink.calls.none { it.thread.isAlive } }
    }

    @Test fun `callbacks after shutdown send nothing, clear nothing and do not throw`() {
        leftOpen()
        val r = Rig(id = null)
        r.seq.shutdown()
        r.seq.onConnected(L); r.seq.onId(L); r.seq.tick(1); r.seq.onId(OTHER); r.seq.tick(100_000)
        r.seq.testerPowerCycled(); r.seq.onAcc(false); r.seq.onAcc(true); r.seq.onDisconnected(); r.seq.shutdown()
        assertEquals(none, r.sent()); assertEquals(3, r.journal()?.n)
    }

    @Test fun `after shutdown a submit and a recovery are not even tried`() {
        leftOpen()
        val r = Rig(id = null)
        r.seq.shutdown()
        r.seq.onConnected(OTHER); r.seq.onId(OTHER)
        assertFalse("locked out by a recovery", r.seq.lockedOut)
        r.seq.onId(L)
        val q = Rig(path = File(tmp.root, "q"))
        q.seq.shutdown()
        assertFalse(q.submit())
        assertEquals(none, r.sent() + q.sent())
        assertEquals(emptyList<String>(), r.logs + q.logs)
    }

    @Test fun `a power cycle after shutdown clears nothing`() {
        for (signal in powerCycles) {
            leftOpen()
            val r = Rig(id = OTHER)
            r.seq.shutdown()
            signal(r.seq)
            assertTrue(r.seq.lockedOut); assertTrue(r.seq.open); assertEquals(3, r.journal()?.n)
        }
    }

    private companion object {
        const val L = 1507707
        const val H = 1573243
        const val OTHER = 2687350
        const val BOOT = 41
        const val WALL = 1_790_000_000_123
        const val WAIT_S = 10L

        val QUICK_DOG = Timings(releaseAfterMs = 10, watchdogMs = 50, retryEveryMs = 5, retryForMs = 100, recoverWithinMs = 200)

        /** The same with a watchdog that a slow machine cannot set off. */
        val CALM = QUICK_DOG.copy(watchdogMs = 60_000)
    }
}
