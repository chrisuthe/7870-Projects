package com.chrisuthe.carsurvey.core

import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

internal const val WAIT_S = 10L

internal fun eventually(what: String, condition: () -> Boolean) {
    val until = System.nanoTime() + TimeUnit.SECONDS.toNanos(WAIT_S)
    while (!condition()) {
        if (System.nanoTime() > until) fail("never: $what")
        Thread.sleep(1)
    }
}

/** A tap on a page that shows how it is now. */
internal fun Engine.tap(no: Long = 0) = Tap(no, state.section ?: SectionId.CURRENT, vehicle.id ?: 0)
internal fun Engine.confirm(items: Set<Confirm>) = confirm(items, tap())
internal fun Engine.touch(test: TouchTest) = touch(test, tap())

/** Call it to wait in it until [open]. */
internal class Block : () -> Unit {
    private val entered = CountDownLatch(1)
    private val gate = CountDownLatch(1)

    override fun invoke() { entered.countDown(); gate.await() }
    fun open() = gate.countDown()
    fun awaitEntered() = assertTrue("never entered", entered.await(WAIT_S, TimeUnit.SECONDS))
}

/** A clock that only moves when told to. */
internal class HandClock(start: Long = 1_000_000) : Clock {
    private val now = AtomicLong(start)
    @Volatile var wall = 1_790_000_000_000
    @Volatile var boot = 41
    @Volatile var onWall: () -> Unit = {}
    @Volatile var onElapsed: () -> Unit = {}

    fun advance(ms: Long) { now.addAndGet(ms) }
    override fun elapsedMs(): Long { onElapsed(); return now.get() }
    override fun wallMs(): Long { onWall(); return wall }
    override fun bootCount() = boot
}

/** A car. It delivers its events on a thread of its own, and [on] returns when they were passed on. */
internal class FakeBus : Bus {
    data class Call(val what: String, val thread: Thread)
    class Sent(val n: Int, val value: Int, val thread: Thread)

    val calls = CopyOnWriteArrayList<Call>()
    val registered = CopyOnWriteArrayList<List<Int>>()
    val sends = CopyOnWriteArrayList<Sent>()
    @Volatile var onSend: (GatedCommand) -> Unit = {}
    @Volatile var onRegister: () -> Unit = {}
    @Volatile var onRegisterAll: () -> Unit = {}
    @Volatile var onStop: () -> Unit = {}
    @Volatile var onStart: () -> Unit = {}
    @Volatile private var listener: BusListener? = null
    private val threads: ExecutorService =
        Executors.newSingleThreadExecutor { r -> Thread(r, "fake-bus").apply { isDaemon = true } }

    private fun note(what: String) { calls += Call(what, Thread.currentThread()) }
    fun count(what: String) = calls.count { it.what == what }
    fun sent() = sends.map { it.n to it.value }

    override fun start(listener: BusListener) { note("start"); onStart(); this.listener = listener }
    override fun register(module7Codes: List<Int>) { registered += module7Codes; note("register"); onRegister() }
    override fun registerAll() { note("registerAll"); onRegisterAll() }
    override fun stop() { note("stop"); onStop() }

    override fun send(command: GatedCommand) {
        note("send")
        sends += Sent(command.n, command.value, Thread.currentThread())
        onSend(command)
    }

    /** Delivers without waiting, for a hook that runs on the engine thread or on the sender's. */
    fun later(block: BusListener.() -> Unit) { threads.execute { listener?.block() } }

    fun on(block: BusListener.() -> Unit) {
        val l = listener ?: error("not started")
        threads.submit { l.block() }.get(WAIT_S, TimeUnit.SECONDS)
    }

    fun listener(): BusListener = checkNotNull(listener)
    fun connect() = on { onConnected() }
    fun disconnect() = on { onDisconnected() }
    fun event(module: Int, code: Int, vararg ints: Int) = on { onEvent(module, code, ints, null, null) }
    fun id(id: Int) = event(7, 1000, id)
    fun value(code: Int, v: Int) = event(7, code, v)
}
