package com.chrisuthe.carsurvey

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.Timeout
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

class KeeperTest {
    @get:Rule val timeout: Timeout = Timeout.seconds(30)

    private val made = AtomicInteger()
    private val shutdowns = CopyOnWriteArrayList<Thread>()
    private val pauses = AtomicInteger()
    private val tries = Semaphore(0)
    @Volatile private var make: () -> String? = { "e${made.incrementAndGet()}" }
    @Volatile private var down: () -> Boolean = { true }
    private val keeper = Keeper(
        { make() },
        { shutdowns += Thread.currentThread(); down() },
        { pauses.incrementAndGet(); tries.acquire() },
    )

    private fun eventually(what: String, condition: () -> Boolean) {
        val until = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
        while (!condition()) {
            check(System.nanoTime() < until) { "never: $what" }
            Thread.sleep(1)
        }
    }

    @Test fun `it is made once, however many ask at once`() {
        val gate = CountDownLatch(1)
        make = { gate.await(); "e${made.incrementAndGet()}" }
        val got = CopyOnWriteArrayList<String>()
        val askers = List(8) { thread(isDaemon = true) { got += keeper.get()!! } }
        Thread.sleep(50)
        assertNull(keeper.current) // neither waits for the one that is being made
        assertNull(keeper.live)
        keeper.release { true }
        gate.countDown()
        askers.forEach { it.join() }
        assertEquals(setOf("e1"), got.toSet())
        assertEquals("e1", keeper.live)
        assertEquals(0, shutdowns.size)
    }

    @Test fun `nothing made is tried again, and so is a make that threw`() {
        make = { null }
        assertNull(keeper.get())
        make = { throw IllegalStateException() }
        assertThrows(IllegalStateException::class.java) { keeper.get() }
        assertNull(keeper.current)
        make = { "x" }
        assertEquals("x", keeper.get())
    }

    @Test fun `another one is made only when the shutdown was true, which is tried until then`() {
        keeper.get()
        down = { false }
        keeper.release { true }
        eventually("first try") { pauses.get() == 1 }
        assertEquals("e1", keeper.current) // it is still there
        assertNull(keeper.live) // but not for anything new
        val second = CopyOnWriteArrayList<String>()
        val asker = thread(isDaemon = true) { second += keeper.get()!! }
        down = { throw IllegalStateException() }
        tries.release()
        eventually("second try") { pauses.get() == 2 }
        Thread.sleep(50)
        assertEquals(emptyList<String>(), second.toList())
        assertEquals(1, made.get())
        down = { true }
        tries.release()
        asker.join()
        assertEquals(listOf("e2"), second.toList())
        assertEquals(3, shutdowns.size)
        assertEquals("e2", keeper.live)
    }

    @Test fun `release never shuts down on the caller's thread, and only once`() {
        keeper.get()
        val gate = CountDownLatch(1)
        down = { gate.await(); true }
        repeat(3) { keeper.release { true } }
        eventually("started") { shutdowns.size == 1 }
        gate.countDown()
        eventually("gone") { keeper.current == null }
        assertTrue(shutdowns.single() !== Thread.currentThread())
    }

    @Test fun `what may not go stays, and can go later`() {
        keeper.get()
        keeper.release { assertEquals("e1", it); false }
        assertEquals(Keeper.Stage.LIVE to "e1", keeper.view)
        Thread.sleep(50)
        assertEquals(0, shutdowns.size)
        keeper.release { true }
        eventually("gone") { keeper.view == Keeper.Stage.NONE to null }
    }

    @Test fun `release without anything does nothing`() {
        keeper.release { true }
        assertEquals(0, shutdowns.size)
        assertSame(keeper.get(), keeper.get())
    }

    @Test fun `an interrupt does not end the wait`() {
        keeper.get()
        val gate = CountDownLatch(1)
        down = { gate.await(); true }
        keeper.release { true }
        val got = CopyOnWriteArrayList<String>()
        val asker = thread(isDaemon = true) { got += keeper.get()!! }
        Thread.sleep(20)
        asker.interrupt()
        Thread.sleep(20)
        assertEquals(0, got.size)
        gate.countDown()
        asker.join()
        assertEquals(listOf("e2"), got.toList())
    }
}
