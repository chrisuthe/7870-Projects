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

    private fun end() {
        val done = CountDownLatch(1)
        registrar.end { done.countDown() }
        assertTrue(done.await(10, TimeUnit.SECONDS))
    }

    private val asked get() = log.filterIsInstance<Pair<Int, Int>>()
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
        end()
        assertEquals(listOf(7 to 1000, 7 to 22), asked)
        assertFalse(problems.any { it.isNotEmpty() })
    }

    @Test fun `by default it takes 100 ms for each 100 codes`() {
        val done = CountDownLatch(1)
        val real = Registrar<String>({ _, _, _ -> }, { true }, {})
        val start = System.nanoTime()
        real.connected("a")
        real.end { done.countDown() }
        assertTrue(done.await(10, TimeUnit.SECONDS))
        val ms = (System.nanoTime() - start) / 1_000_000
        assertTrue("$ms ms", ms >= (table.size - 1) / 100 * 100 - 20)
    }
}
