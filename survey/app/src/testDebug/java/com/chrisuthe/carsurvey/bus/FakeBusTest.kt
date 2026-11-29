package com.chrisuthe.carsurvey.bus

import com.chrisuthe.carsurvey.core.BusListener
import com.chrisuthe.carsurvey.core.Clock
import com.chrisuthe.carsurvey.core.Confirm
import com.chrisuthe.carsurvey.core.Engine
import com.chrisuthe.carsurvey.core.EngineObserver
import com.chrisuthe.carsurvey.core.EngineState
import com.chrisuthe.carsurvey.core.EventLog
import com.chrisuthe.carsurvey.core.GatedCommand
import com.chrisuthe.carsurvey.core.LogThread
import com.chrisuthe.carsurvey.core.PressJournal
import com.chrisuthe.carsurvey.core.Profiles
import com.chrisuthe.carsurvey.core.Progress
import com.chrisuthe.carsurvey.core.SectionId
import com.chrisuthe.carsurvey.core.Tap
import com.chrisuthe.carsurvey.core.TouchEvent
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.rules.TemporaryFolder
import org.junit.rules.Timeout
import java.io.File
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

class FakeBusTest {
    private val tmp = TemporaryFolder()
    @get:Rule val rules: RuleChain = RuleChain.outerRule(tmp).around(Timeout.seconds(60))

    private val bus = FakeBus(connectAfterMs = 20).apply { sendMs = 5 }
    private val said = CopyOnWriteArrayList<Any>()
    private val threads = CopyOnWriteArrayList<Thread>()
    private val listener = object : BusListener {
        override fun onConnected() = note("connected")
        override fun onDisconnected() = note("disconnected")
        override fun onEvent(module: Int, code: Int, ints: IntArray?, floats: FloatArray?, strings: Array<String>?) =
            note(Triple(module, code, ints?.toList()))
    }

    private fun note(what: Any) { threads += Thread.currentThread(); said += what }

    @After fun tearDown() = bus.stop()

    private val cts = Profiles.ALL.single()
    private val ids = cts.ids.toList()

    /** Only core can make one; a test may. */
    private fun command(n: Int, value: Int) =
        GatedCommand::class.java.declaredConstructors.first { it.parameterCount == 3 }
            .newInstance(cts, n, value) as GatedCommand

    private fun eventually(what: String, condition: () -> Boolean) {
        val until = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
        while (!condition()) {
            check(System.nanoTime() < until) { "never: $what in $said" }
            Thread.sleep(2)
        }
    }

    private fun values(code: Int, module: Int = 7) =
        said.mapNotNull { it as? Triple<*, *, *> }.filter { it.first == module && it.second == code }
            .map { (it.third as List<*>).first() }

    private fun connected() {
        bus.start(listener)
        eventually("connected") { values(65).isNotEmpty() }
    }

    private fun press(n: Int) {
        bus.send(command(n, 1))
        bus.send(command(n, 0))
    }

    @Test fun `it connects after a while, on its own thread, with the id first`() {
        bus.start(listener)
        assertEquals(0, said.size)
        eventually("connected") { values(65).isNotEmpty() }
        assertEquals("connected", said[0])
        assertEquals(Triple(7, 1000, listOf(1507707)), said[1])
        assertEquals("fake-bus", threads.map { it.name }.distinct().single())
        assertTrue(threads.first().isDaemon)
    }

    @Test fun `register and registerAll answer, and not for the raw codes`() {
        connected()
        bus.setId(2687350) // no frames of its own
        eventually("id") { 2687350 in values(1000) }
        Thread.sleep(100)
        said.clear()
        bus.register(listOf(21, 27, 1019))
        eventually("answered") { values(27).isNotEmpty() && values(21).isNotEmpty() }
        bus.registerAll()
        eventually("all") { values(65).isNotEmpty() }
        assertEquals(1, values(1000).size)
        assertEquals(0, values(1019).size)
    }

    @Test fun `a press acts when its release arrives, as it was told`() {
        connected()
        bus.send(command(3, 1))
        Thread.sleep(60)
        assertEquals(setOf(220), values(27).toSet())
        bus.send(command(3, 0))
        eventually("moved") { values(27).last() == 225 }
        bus.press = FakeBus.Press.WRONG_WAY
        press(3)
        eventually("wrong way") { values(27).last() == 220 }
        bus.press = FakeBus.Press.POWER
        press(23)
        eventually("power") { values(11).last() == 0 && values(10).last() == 0 }
        bus.press = FakeBus.Press.NOTHING
        val n = values(21).size
        press(10)
        Thread.sleep(60)
        assertEquals(n, values(21).size)
        bus.press = FakeBus.Press.MOVES
        bus.send(command(10, 0)) // a release of what is not held
        Thread.sleep(60)
        assertEquals(n, values(21).size)
    }

    @Test fun `send takes its time, throws, and blocks`() {
        connected()
        bus.sendMs = 80
        val start = System.nanoTime()
        bus.send(command(3, 1))
        assertTrue((System.nanoTime() - start) / 1_000_000 >= 75)
        bus.sendMs = 1
        bus.press = FakeBus.Press.THROWS
        assertThrows(IOException::class.java) { bus.send(command(3, 0)) }
        bus.press = FakeBus.Press.BLOCKS
        val sender = thread(isDaemon = true) { bus.send(command(3, 1)) }
        sender.join(100)
        assertTrue(sender.isAlive)
        bus.send(command(3, 0)) // a release gets through
        bus.press = FakeBus.Press.MOVES
        sender.join(5_000)
        assertFalse(sender.isAlive)
    }

    @Test fun `send throws while not connected, and a blocked one when the connection goes`() {
        assertThrows(IOException::class.java) { bus.send(command(3, 1)) }
        connected()
        bus.press = FakeBus.Press.BLOCKS
        var thrown: Throwable? = null
        val sender = thread(isDaemon = true) { thrown = runCatching { bus.send(command(3, 1)) }.exceptionOrNull() }
        Thread.sleep(50)
        bus.disconnect()
        sender.join(5_000)
        assertTrue(thrown is IOException)
        eventually("said") { "disconnected" in said }
        val n = said.size
        Thread.sleep(1_200)
        assertEquals("nothing comes while disconnected", n, said.size)
        bus.reconnect()
        eventually("again") { said.drop(n).firstOrNull() == "connected" && values(65).size > 1 }
        assertEquals(Triple(7, 1000, listOf(1507707)), said.drop(n)[1])
    }

    @Test fun `after stop nothing comes, and calls do nothing`() {
        connected()
        bus.stop()
        val n = said.size
        bus.register(listOf(21))
        bus.registerAll()
        bus.setId(25)
        bus.disconnect()
        bus.reconnect()
        bus.start(listener)
        bus.stop()
        Thread.sleep(150)
        assertEquals(n, said.size)
        assertThrows(IOException::class.java) { bus.send(command(3, 0)) }
    }

    @Test fun `an id change sets what is below 1000 to 0, and then the car reports again`() {
        connected()
        bus.setId(1573243)
        eventually("again") { values(27).takeLast(2) == listOf(0, 220) }
        assertEquals(1573243, values(1000).last())
    }

    @Test fun `the car's own controls move what they should`() {
        connected()
        bus.physical("button:fan_up")
        eventually("fan") { values(21).last() == 4 }
        bus.physical("button:driver_temp_down")
        eventually("colder") { values(27).last() == 215 }
        bus.physical("body:tailgate")
        eventually("opened and closed") { values(164) == listOf(1, 0) }
        bus.physical("no such step")
        bus.move(150); bus.move(150)
        eventually("moved") { values(150) == listOf(1, 2) }
    }

    @Test fun `gone, it stays away until it is told otherwise, and after a blink it comes back`() {
        connected()
        bus.gone = true
        eventually("gone") { "disconnected" in said }
        val n = said.size
        bus.reconnect()
        Thread.sleep(150)
        assertEquals(n, said.size)
        bus.gone = false
        eventually("back") { said.count { it == "connected" } == 2 }
        bus.blink()
        eventually("away") { said.count { it == "disconnected" } == 2 }
        eventually("back by itself") { said.count { it == "connected" } == 3 }
    }

    @Test fun `known ids have frames at 20 Hz, and others none`() {
        connected()
        val before = values(1019).size
        Thread.sleep(1_000)
        assertTrue(values(1019).size - before in 15..25)
        val chunks = said.mapNotNull { it as? Triple<*, *, *> }.filter { it.second == 1019 }.map { it.third as List<*> }
        for (c in chunks) {
            val b = c.map { it as Int }
            assertEquals(listOf(0x2E, 0x21, 8), b.take(3))
            assertEquals((b.subList(1, 11).sum() xor 0xFF) and 0xFF, b[11])
        }
        bus.setId(2687350)
        eventually("id") { 2687350 in values(1000) }
        val n = values(1019).size
        Thread.sleep(200)
        assertEquals(n, values(1019).size)
    }

    @Test fun `with a real engine a press goes all the way`() {
        val clock = object : Clock {
            override fun elapsedMs() = System.nanoTime() / 1_000_000
            override fun wallMs() = System.currentTimeMillis()
            override fun bootCount() = 1
        }
        val log = LogThread(EventLog(tmp.root, { Long.MAX_VALUE }), clock)
        val engine = Engine(bus, PressJournal(File(tmp.root, "press")), log, Progress(File(tmp.root, "progress")).also { it.profileKey = "cts-bnr" }, clock)
        val touches = CopyOnWriteArrayList<TouchEvent>()
        engine.addObserver(object : EngineObserver {
            override fun onState(s: EngineState) = Unit
            override fun onValue(code: Int, before: Int?, after: Int) = Unit
            override fun onTouch(e: TouchEvent) { touches += e }
            override fun onIdle() = Unit
        })
        engine.start()
        eventually("id") { engine.state.id == ids[0] && engine.state.values[65] != null }
        engine.startSection(SectionId.CURRENT)
        Thread.sleep(200)
        val tap = Tap(1, SectionId.CURRENT, 1507707)
        engine.confirm(Confirm.entries.toSet(), tap)
        engine.touch(cts.touches.first { it.key == "temp_up" }, tap)
        eventually("finished") { touches.size == 2 }
        assertTrue(touches[0] is TouchEvent.Accepted)
        val result = (touches[1] as TouchEvent.Finished).result
        assertEquals(220, result.before)
        assertEquals(225, result.after)
        assertNull(result.stop)
        assertTrue(engine.shutdown())
        assertTrue(File(tmp.root, "events.jsonl").readText().contains("\"raw\":1019"))
        assertEquals(emptyList<String>(), log.problems)
    }
}
