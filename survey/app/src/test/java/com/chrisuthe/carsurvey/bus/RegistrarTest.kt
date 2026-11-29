package com.chrisuthe.carsurvey.bus

import com.chrisuthe.carsurvey.core.Registration
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.Timeout
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class RegistrarTest {
    @get:Rule val timeout: Timeout = Timeout.seconds(30)

    private val log = CopyOnWriteArrayList<Any>()
    private val problems = CopyOnWriteArrayList<String>()
    private val threads = CopyOnWriteArrayList<Thread>()
    @Volatile private var live = "a"
    @Volatile private var onAsk: (Pair<Int, Int>) -> Unit = {}

    private val registrar = Registrar<String>(
        { _, module, code -> threads += Thread.currentThread(); log += module to code; onAsk(module to code) },
        { it == live },
        { problems += it },
        { log += "pause" },
    )

    private fun end(with: String = live) {
        val done = CountDownLatch(1)
        onAsk = onAsk.let { before -> { if (it == LAST) done.countDown() else before(it) } }
        registrar.register(with, listOf(LAST.second))
        assertTrue(done.await(10, TimeUnit.SECONDS))
        registrar.end()
    }

    private val asked get() = log.filterIsInstance<Pair<Int, Int>>() - LAST
    private val table = Registration.MODULES.flatMap { (m, codes) -> codes.map { m to it } }
    private val raw = setOf(7 to 1019, 7 to 1052)

    @Test fun `a connection gets the whole table once, the id first`() {
        registrar.connected("a")
        end()
        assertEquals(7 to 1000, asked.first())
        assertEquals(table.size, asked.size)
        assertEquals(table.toSet(), asked.toSet())
        assertEquals(emptyList<String>(), problems)
        assertEquals("survey-registration", threads.distinct().single().name)
    }

    @Test fun `registerAll is the table without the raw codes, the id first`() {
        registrar.registerAll("a")
        end()
        assertEquals(7 to 1000, asked.first())
        assertEquals(table.size - 2, asked.size)
        assertEquals(table.toSet() - raw, asked.toSet())
    }

    @Test fun `there is a pause after every 100 codes, and none before`() {
        registrar.connected("a")
        registrar.register("a", (1..150).toList())
        end()
        val runs = log.joinToString(",") { if (it == "pause") "|" else "x" }.split(",|,").map { it.split(",").size }
        assertTrue(runs.toString(), runs.dropLast(1).all { it == 100 })
        assertTrue(runs.last() <= 100)
    }

    @Test fun `register asks for module 7, behind what is queued`() {
        registrar.connected("a")
        registrar.register("a", listOf(21, 27))
        end()
        assertEquals(listOf(7 to 21, 7 to 27), asked.takeLast(2))
        assertEquals(table.size + 2, asked.size)
    }

    @Test fun `a newer registerAll replaces one that waits, and no call waits`() {
        val gate = CountDownLatch(1)
        onAsk = { gate.await() }
        registrar.register("a", listOf(1))
        repeat(5) { registrar.registerAll("a") }
        registrar.register("a", listOf(2))
        registrar.registerAll("a")
        gate.countDown()
        end()
        assertEquals(listOf(7 to 1, 7 to 2, 7 to 1000), asked.take(3))
        assertEquals(2 + table.size - 2, asked.size)
    }

    @Test fun `a registerAll that runs is not cut short by a newer one`() {
        val entered = CountDownLatch(1)
        val gate = CountDownLatch(1)
        onAsk = { entered.countDown(); gate.await() }
        registrar.registerAll("a")
        entered.await()
        registrar.registerAll("a")
        gate.countDown()
        end()
        assertEquals(2 * (table.size - 2), asked.size)
    }

    @Test fun `a failure stops nothing, and is reported once per connection`() {
        onAsk = { if (it.first == 8 || it == 7 to 1000) throw IllegalStateException("secret") }
        registrar.connected("a")
        registrar.registerAll("a")
        end()
        assertEquals(2 * table.size - 2, asked.size)
        assertEquals(listOf("bus: 63 of ${table.size} registrations failed"), problems)
    }

    @Test fun `failures of another connection are reported again`() {
        onAsk = { if (it == 7 to 21) throw Error() }
        registrar.register("a", listOf(21))
        registrar.register("a", listOf(21, 22, 23))
        val done = CountDownLatch(1)
        onAsk = { if (it == 7 to 99) done.countDown() else if (it == 7 to 21) throw Error() }
        registrar.register("a", listOf(99))
        done.await()
        live = "b"
        registrar.register("b", listOf(21, 22))
        end()
        assertEquals(listOf("bus: 1 of 1 registrations failed", "bus: 1 of 2 registrations failed"), problems)
    }

    @Test fun `what is queued for a connection that is gone is left out, also in the middle`() {
        onAsk = { if (it == 7 to 1000) live = "b" }
        registrar.connected("a")
        registrar.registerAll("a")
        registrar.register("a", listOf(21))
        registrar.register("b", listOf(22))
        end("b")
        assertEquals(listOf(7 to 1000, 7 to 22), asked)
        assertFalse(problems.any { it.isNotEmpty() })
    }

    @Test fun `by default it takes 100 ms for each 100 codes`() {
        val done = CountDownLatch(1)
        val real = Registrar<String>({ _, _, code -> if (code == LAST.second) done.countDown() }, { true }, {})
        val start = System.nanoTime()
        real.connected("a")
        real.register("a", listOf(LAST.second))
        assertTrue(done.await(10, TimeUnit.SECONDS))
        val ms = (System.nanoTime() - start) / 1_000_000
        assertTrue("$ms ms", ms >= (table.size - 1) / 100 * 100 - 20)
        real.end()
    }

    // Taking it back

    private val undone = CopyOnWriteArrayList<Any>()
    private val undoThreads = CopyOnWriteArrayList<Thread>()

    private fun undo(modules: Set<Int> = Registration.MODULES.keys, then: (Pair<Int, Int>) -> Unit = {}) =
        registrar.undo(modules) { module, code ->
            undoThreads += Thread.currentThread()
            undone += module to code
            then(module to code)
        }

    private fun undoneAll() {
        while (undoThreads.isEmpty()) Thread.sleep(1)
        undoThreads.first().join(10_000)
    }

    @Test fun `all of it is taken back, the raw codes first, paced, on a thread that then ends`() {
        registrar.end()
        undo()
        undoneAll()
        assertEquals(raw, undone.take(2).toSet())
        assertEquals(table.toSet(), undone.toSet())
        assertEquals(table.size, undone.size)
        assertEquals((table.size - 1) / 100, log.count { it == "pause" })
        val t = undoThreads.distinct().single()
        assertEquals("survey-unregister", t.name)
        assertTrue(t.isDaemon && !t.isAlive)
    }

    @Test fun `only of the modules it is asked for`() {
        registrar.end()
        undo(setOf(8))
        undoneAll()
        assertEquals(Registration.MODULES.getValue(8).map { 8 to it }, undone)
    }

    @Test fun `it waits for what is being asked, the caller does not, and what is queued is left out`() {
        val entered = CountDownLatch(1)
        val gate = CountDownLatch(1)
        onAsk = { entered.countDown(); gate.await(); live = "gone" }
        registrar.connected("a")
        registrar.register("gone", listOf(21))
        entered.await()
        registrar.end()
        undo()
        Thread.sleep(50)
        assertEquals(0, undone.size)
        gate.countDown()
        undoneAll()
        assertEquals(table.size, undone.size)
        assertEquals(listOf(7 to 1000), asked)
    }

    @Test fun `a failure ends it`() {
        registrar.end()
        undo { if (it == 7 to 1052) throw IllegalStateException() }
        undoneAll()
        assertTrue(undone.size <= 2)
        assertTrue(!undoThreads.first().isAlive)
    }

    private companion object {
        /** Not in the table: tells that all before it has been asked. */
        val LAST = 7 to 5_000
    }
}
