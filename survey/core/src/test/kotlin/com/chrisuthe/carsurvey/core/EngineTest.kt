package com.chrisuthe.carsurvey.core

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.rules.TemporaryFolder
import org.junit.rules.Timeout
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

class EngineTest {
    private val tmp = TemporaryFolder()

    /** Each test runs on a thread of its own, so that a deadlock fails it instead of hanging the build. */
    @get:Rule val rules: RuleChain = RuleChain.outerRule(tmp).around(Timeout.seconds(30))

    private val cts = Profiles.ALL.single()
    private fun test(key: String) = cts.touches.single { it.key == key }
    private val tempUp = test("temp_up")
    private val fanUp = test("fan_up")
    private val press = 3 to 1
    private val release = 3 to 0

    private val clock = HandClock()
    private val rigs = ArrayList<Rig>()
    private val blocks = ArrayList<Block>()

    @After fun tearDown() {
        blocks.forEach { it.open() }
        clock.onWall = {}
        clock.onElapsed = {}
        rigs.forEach { it.bus.onSend = {}; it.bus.onStop = {} }
        rigs.forEach { r ->
            r.engine.tick()
            clock.advance(6_000)
            repeat(2) { r.engine.tick(); r.engine.sync() }
            r.engine.shutdown()
            r.engine.sequencer.dropOwnership()
        }
    }

    private fun block() = Block().also { blocks += it }

    /** Runs [hook] each time something opens it for writing, or asks whether it is there. */
    private class HookFile(path: File) : File(path.path) {
        @Volatile var hook: () -> Unit = {}
        override fun getPath(): String { hook(); return super.getPath() }
        override fun exists(): Boolean { hook(); return super.exists() }
    }

    private inner class Rig(
        timings: Timings = CALM,
        name: String = "a",
        tickEveryMs: Long? = null,
        onDisk: () -> Unit = {},
        private val journalFile: File = File(tmp.root, "press"),
        car: String? = "cts-bnr",
        chooses: Boolean = true,
    ) : EngineObserver {
        val bus = FakeBus()
        val dir = File(tmp.root, name)
        val journal = HookFile(journalFile)
        val progressFile = HookFile(File(tmp.root, "progress"))
        val progress = Progress(progressFile).also { if (chooses) it.profileKey = car }
        val log = LogThread(
            EventLog(dir, { Long.MAX_VALUE }, 1L shl 40, 0L) { onDisk(); FileOutputStream(it, true) }, clock,
        )

        /** Without ticks of its own: they come from [tick] only. */
        val engine = Engine(bus, PressJournal(journal), log, progress, clock, timings, tickEveryMs)
        val touches = LinkedBlockingQueue<TouchEvent>()
        val states = CopyOnWriteArrayList<EngineState>()
        val values = CopyOnWriteArrayList<Triple<Int, Int?, Int>>()
        val masked = CopyOnWriteArrayList<Int>()
        val threads = CopyOnWriteArrayList<Thread>()
        @Volatile var idles = 0
        @Volatile var onValueHook: () -> Unit = {}

        init {
            rigs += this
            engine.addObserver(this)
            engine.start()
            sync()
        }

        override fun onState(s: EngineState) { threads += Thread.currentThread(); states += s }
        override fun onValue(code: Int, before: Int?, after: Int) {
            threads += Thread.currentThread()
            values += Triple(code, before, after)
            onValueHook()
        }
        override fun onMasked(code: Int) { threads += Thread.currentThread(); masked += code }
        override fun onTouch(e: TouchEvent) { threads += Thread.currentThread(); touches += e }
        override fun onIdle() { threads += Thread.currentThread(); idles++ }

        val state get() = engine.state
        fun sync() = assertTrue("the engine thread is stuck", engine.sync())

        /** A tick, and what it leaves to be done behind it. */
        fun tick(advanceMs: Long = 0) { clock.advance(advanceMs); engine.tick(); sync(); sync() }
        fun connect(id: Int? = L) { bus.connect(); if (id != null) bus.id(id); sync() }
        fun value(code: Int, v: Int) { bus.value(code, v); sync() }
        fun confirm() { sync(); engine.confirm(cts.confirms); sync() }
        fun section(s: SectionId = SectionId.CURRENT) { engine.startSection(s); sync() }

        /** Connected on an id, in a section, confirmed, at 22 degrees. */
        fun ready(id: Int = L): Rig {
            connect(id)
            section()
            value(27, 220)
            confirm()
            return this
        }

        fun next(): TouchEvent = touches.poll(WAIT_S, TimeUnit.SECONDS) ?: error("no touch event")
        fun touch(test: TouchTest = tempUp): TouchEvent { engine.touch(test); return next() }
        fun undo(test: TouchTest = tempUp): TouchEvent { engine.undo(test, engine.tap()); return next() }
        fun refused(why: Refusal, test: TouchTest = tempUp, undo: Boolean = false) = TouchEvent.Refused(test, undo, why, 0)
        fun closed() { eventually("closed") { !engine.sequencer.open }; sync() }

        /** A press that is accepted, sent and released. */
        fun pressed(test: TouchTest = tempUp) {
            assertEquals(TouchEvent.Accepted(test, false, 0), touch(test))
            closed()
        }

        fun finish(advanceMs: Long = 5_000): TouchWatch.Result {
            tick(advanceMs)
            return (next() as TouchEvent.Finished).result
        }

        fun file(name: String) = File(dir, name).let { if (it.exists()) it.readText() else "" }

        /** Everything written, as "step kind text". Only complete after [down]. */
        fun steps(): List<String> = file("steps.jsonl").lines().filter { it.isNotEmpty() }.map { l ->
            fun of(key: String) = l.substringAfter("\"$key\":\"").substringBefore('"')
            "${of("step")} ${of("kind")} ${of("text")}"
        }

        fun events() = file("events.jsonl").lines().filter { it.isNotEmpty() }

        /** Shut down; a touch that is still watched is finished first. */
        fun down(): Rig {
            if (state.touching) { closed(); tick(); tick(5_000) }
            assertTrue(engine.shutdown())
            return this
        }

        /** The raw tick, until it has taken effect. */
        fun fullRaw(on: Boolean) { engine.setFullRaw(on); settled() }
        fun settled() { sync(); assertTrue(engine.syncSaver()); sync() }
        fun pending() = checkNotNull(engine.touches.pending)

        /** Keeps the engine thread busy until the block is opened. */
        fun busy(): Block {
            val b = block()
            onValueHook = { onValueHook = {}; b() }
            bus.value(200, values.size + 1)
            b.awaitEntered()
            return b
        }

        /** A press whose release never works, so it stays open. */
        fun openAndIdle() {
            bus.onSend = { if (it.value == 0) throw IOException("no") }
            assertEquals(TouchEvent.Accepted(tempUp, false, 0), touch())
            eventually("gave up") { steps().any { "stays open" in it } }
        }
    }

    private fun box(type: Int, vararg payload: Int): IntArray {
        val sum = type + payload.size + payload.sum()
        return intArrayOf(0x2E, type, payload.size) + payload + ((sum xor 0xFF) and 0xFF)
    }

    private fun Rig.frame(type: Int, vararg payload: Int) = bus.event(7, 1019, *box(type, *payload))

    // What the recording says of itself

    @Test fun `a connection that comes or goes in a section is in the steps, and one outside is not`() {
        val r = Rig()
        r.connect()
        r.bus.disconnect(); r.connect()
        r.section()
        r.bus.disconnect(); r.sync()
        r.bus.disconnect(); r.sync()
        clock.advance(700)
        r.connect()
        r.bus.connect(); r.sync()
        r.engine.endSection(); r.sync()
        r.bus.disconnect(); r.connect()
        r.down()
        assertEquals(listOf("bus SIGNAL disconnected", "bus SIGNAL connected", "bus SIGNAL connected"), r.steps().filter { it.startsWith("bus ") })
        val bus = r.file("steps.jsonl").lines().filter { "\"step\":\"bus\"" in it }
        val at = bus.map { it.substringAfter("\"t\":").substringBefore(',').toLong() }
        assertEquals("with the time of each", 700, at[1] - at[0])
    }

    @Test fun `a section without a connection has no such line, until there is one`() {
        val r = Rig()
        r.section()
        r.bus.disconnect(); r.sync()
        assertTrue(r.steps().none { it.startsWith("bus ") })
        r.connect()
        r.down()
        assertEquals(listOf("bus SIGNAL connected"), r.steps().filter { it.startsWith("bus ") })
    }

    @Test fun `what a broken observer throws is one line in the steps, also without a section`() {
        val r = Rig()
        r.onValueHook = { throw IllegalStateException("secret") }
        r.connect()
        r.value(200, 1); r.value(200, 2)
        r.down()
        assertEquals(listOf("problem SIGNAL engine: IllegalStateException"), r.steps())
    }

    // What a refusal names

    private fun Rig.refusedBy(test: TouchTest = fanUp) = (touch(test) as TouchEvent.Refused).signal

    @Test fun `a refusal by a live signal says which, and what it was for the gate`() {
        val r = Rig().ready()
        r.value(49, 1)
        assertEquals(r.refused(Refusal.VETO_AUTO, fanUp), r.touch(fanUp))
        assertEquals(LiveSignal(49, 1), r.refusedBy())
        r.value(49, 0)
        r.value(1031, 7)
        assertEquals(LiveSignal(1031, 7), r.refusedBy())
        r.value(1031, 0)
        r.value(10, 1); r.value(10, 0)
        assertEquals(LiveSignal(10, 0), r.refusedBy())
        r.engine.confirm(emptySet())
        assertEquals("none of them decided", null, r.refusedBy())
    }

    @Test fun `of one that came in an array that is masked it says that it is not known`() {
        val r = Rig().ready()
        r.bus.event(7, 1031, 70, 1, 2, 3, 4, 5); r.sync()
        val e = r.touch(fanUp)
        assertEquals("the gate looks at it all the same", r.refused(Refusal.MOVING, fanUp), e)
        assertEquals(LiveSignal(1031, null), (e as TouchEvent.Refused).signal)
        r.bus.event(7, 1031, 7); r.sync()
        assertEquals("short again", LiveSignal(1031, 7), r.refusedBy())
    }

    // A value that was masked before

    @Test fun `a code that was masked before and comes short is told as that, and not as one without a value before`() {
        val unmasked = CopyOnWriteArrayList<Pair<Int, Int>>()
        val r = Rig(chooses = true)
        r.engine.addObserver(object : EngineObserver {
            override fun onState(s: EngineState) = Unit
            override fun onValue(code: Int, before: Int?, after: Int) = Unit
            override fun onTouch(e: TouchEvent) = Unit
            override fun onIdle() = Unit
            override fun onUnmasked(code: Int, after: Int) { unmasked += code to after }
        })
        r.connect(2687350)
        r.values.clear()
        r.bus.event(7, 50, 1, 2, 3, 4, 5); r.bus.event(7, 50, 4); r.bus.event(7, 50, 6); r.bus.event(7, 51, 3)
        r.sync()
        assertEquals(listOf(50 to 4), unmasked.toList())
        assertEquals("an observer that does not ask is told as before", listOf(Triple(50, null, 4), Triple(50, 4, 6), Triple(51, null, 3)), r.values.toList())
        r.bus.event(7, 50, 1, 2, 3, 4, 5); r.bus.event(7, 50, 1); r.sync()
        assertEquals("also if its first value is the same", 50 to 1, unmasked.last())
        assertEquals(1, r.state.values[50])
    }

    // Confirmations, and the accessory power

    @Test fun `confirmations end when the accessory power goes off on a connection that survives`() {
        val r = Rig().ready()
        r.bus.event(0, 50, 1); r.sync()
        r.pressed(); r.finish()
        clock.advance(3_000)
        r.bus.event(0, 50, 0); r.sync()
        assertEquals(r.refused(Refusal.NOT_CONFIRMED, fanUp), r.touch(fanUp))
        assertEquals("nor can what there is be undone", r.refused(Refusal.NOT_CONFIRMED, undo = true), r.undo())
        r.bus.event(0, 50, 1); r.sync()
        assertEquals("on again is not a confirmation", r.refused(Refusal.NOT_CONFIRMED, fanUp), r.touch(fanUp))
        r.confirm()
        r.pressed(fanUp)
        assertEquals(listOf(press, release, 10 to 1, 10 to 0), r.bus.sent())
    }

    @Test fun `also if it was never seen on`() {
        val r = Rig().ready()
        r.bus.event(0, 50, 0); r.sync()
        assertEquals(r.refused(Refusal.NOT_CONFIRMED), r.touch())
        r.confirm()
        r.bus.event(0, 50, 0); r.sync()
        r.pressed()
    }

    @Test fun `nothing else of it ends them`() {
        val r = Rig().ready()
        r.bus.event(0, 50, 1); r.bus.event(0, 50, 1); r.bus.event(0, 12, 0); r.bus.event(1, 50, 0); r.bus.event(0, 49, 0)
        r.bus.on { onEvent(0, 50, null, null, null); onEvent(0, 50, intArrayOf(), null, null) }
        r.sync()
        r.pressed()
    }

    @Test fun `an accepted press that has not gone out when it goes off does not go out`() {
        val r = Rig().ready()
        r.bus.event(0, 50, 1); r.sync()
        val b = block()
        r.journal.hook = { if (Thread.currentThread().name == "press-sender") b() }
        assertEquals(TouchEvent.Accepted(tempUp, false, 0), r.touch())
        b.awaitEntered()
        r.bus.event(0, 50, 0); r.sync()
        b.open()
        r.closed()
        r.tick(5_000)
        assertEquals(TouchEvent.NotSent(tempUp, false, 0), r.next())
        assertEquals(0, r.bus.sends.size)
    }

    @Test fun `a press that is out is let go when it goes off`() {
        val r = Rig().ready()
        r.bus.event(0, 50, 1); r.sync()
        r.bus.onSend = { if (it.value == 1) r.bus.later { onEvent(0, 50, intArrayOf(0), null, null) } }
        r.pressed()
        assertEquals(listOf(press, release), r.bus.sent())
    }

    @Test fun `after a new connection it is seen anew`() {
        val r = Rig().ready()
        r.bus.event(0, 50, 0); r.sync()
        r.bus.disconnect(); r.connect()
        r.value(27, 220); r.confirm()
        r.bus.event(0, 50, 0); r.sync()
        assertEquals(r.refused(Refusal.NOT_CONFIRMED), r.touch())
    }

    // Rule 1 and 14: threads and observers

    @Test fun `everything runs on one named daemon thread`() {
        val r = Rig().ready()
        r.pressed()
        r.finish()
        r.tick(THIRTY_MIN)
        eventually("idle") { r.idles == 1 }
        val t = r.threads.distinct().single()
        assertEquals("survey-engine", t.name)
        assertTrue(t.isDaemon)
        assertEquals(setOf(t), r.bus.calls.filter { it.what != "send" }.map { it.thread }.toSet())
        assertTrue(r.bus.calls.none { it.what == "send" && it.thread === t })
    }

    @Test fun `no call waits for the engine thread`() {
        val r = Rig().ready()
        val b = r.busy()
        val caller = thread(isDaemon = true) {
            val e = r.engine
            e.touched(); e.setFullRaw(true); e.step("s", StepKind.TAP, ""); e.confirm(cts.confirms); e.touch(tempUp)
            e.undo(tempUp, r.engine.tap()); e.onGps(0f, null); e.testerPowerCycled(); e.startSection(SectionId.AUDIO); e.endSection()
            e.addObserver(r); e.removeObserver(r); e.start(); e.state
        }
        caller.join(5_000)
        assertFalse("a caller waited", caller.isAlive)
        r.bus.connect() // gives up after 10 s if the callback does not return
        r.bus.id(L)
        r.bus.disconnect()
        b.open()
    }

    @Test fun `an exception becomes a problem and the thread goes on`() {
        val r = Rig()
        r.connect()
        r.bus.onRegisterAll = { throw IllegalStateException("secret") }
        r.section()
        assertEquals(listOf("engine: IllegalStateException"), r.log.problems)
        assertEquals(SectionId.CURRENT, r.state.section)
        r.value(27, 220)
        assertEquals(220, r.state.values[27])
        assertTrue(r.down().steps().first().startsWith("run:current START"))
    }

    @Test fun `a register that throws does not lose the event`() {
        val r = Rig()
        r.bus.onRegister = { throw IllegalStateException() }
        r.bus.connect()
        r.section()
        r.bus.id(L)
        r.sync()
        assertEquals(L, r.state.values[1000])
        r.down()
        assertEquals(1, r.events().count { "\"c\":1000" in it })
    }

    @Test fun `an observer that throws stops neither the others nor the engine`() {
        val r = Rig()
        val bad = object : EngineObserver {
            override fun onState(s: EngineState) = throw IllegalStateException()
            override fun onValue(code: Int, before: Int?, after: Int) = throw IllegalStateException()
            override fun onTouch(e: TouchEvent) = throw IllegalStateException()
            override fun onIdle() = throw IllegalStateException()
        }
        r.engine.removeObserver(r)
        r.engine.addObserver(bad)
        r.engine.addObserver(r)
        r.ready()
        r.pressed()
        assertNotNull(r.finish())
        assertTrue(r.values.contains(Triple(27, null, 220)))
        r.tick(THIRTY_MIN)
        assertEquals(1, r.idles)
        assertEquals(listOf(press, release), r.bus.sent())
        assertEquals(listOf("engine: IllegalStateException"), r.log.problems)
    }

    @Test fun `a removed observer hears nothing more`() {
        val r = Rig()
        r.engine.removeObserver(r)
        r.sync()
        val before = r.states.size
        r.connect()
        assertEquals(before, r.states.size)
    }

    @Test fun `onValue gives changes of module 7 only, in a section or not`() {
        val r = Rig()
        r.connect()
        r.values.clear()
        r.value(27, 220)
        r.value(27, 220)
        r.value(27, 225)
        r.bus.event(0, 12, 1)
        r.bus.event(7, 28)
        r.sync()
        assertEquals(listOf(Triple(27, null, 220), Triple(27, 220, 225)), r.values.toList())
        assertEquals(mapOf(1000 to L, 27 to 225), r.state.values)
    }

    // Rules 2 and 3: connection, ids, order

    @Test fun `the state follows the connection`() {
        val r = Rig()
        assertFalse(r.state.connected)
        r.bus.connect()
        r.sync()
        assertTrue(r.state.connected)
        assertNull(r.state.id)
        r.bus.id(L)
        r.sync()
        assertEquals(L, r.state.id)
        assertEquals(cts, r.state.profile)
        assertEquals(L, r.state.originalId)
        r.bus.disconnect()
        r.sync()
        assertFalse(r.state.connected)
        assertNull(r.state.id)
        assertNull(r.state.profile)
        assertEquals(emptyMap<Int, Int>(), r.state.values)
        assertEquals(L, r.state.originalId)
    }

    @Test fun `an id is asked for again only when it is new to the connection`() {
        val r = Rig()
        r.connect()
        assertEquals(listOf(Registration.onIdChange()), r.bus.registered.toList())
        r.value(27, 220)
        r.bus.id(L)
        r.sync()
        assertEquals(1, r.bus.registered.size)
        assertEquals(220, r.state.values[27])
        r.bus.id(H)
        r.sync()
        assertEquals(2, r.bus.registered.size)
        assertEquals(mapOf(1000 to H), r.state.values)
        r.connect(H)
        assertEquals(3, r.bus.registered.size)
    }

    @Test fun `the register comes after the id is in the state and in the sequencer`() {
        val r = Rig()
        var id: Int? = null
        var inSequencer: Any? = null
        r.bus.onRegister = {
            id = r.engine.vehicle.id
            inSequencer = r.inSequencer("currentId")
        }
        r.connect()
        assertEquals(L, id)
        assertEquals(L, inSequencer)
    }

    private fun Rig.inSequencer(field: String): Any? =
        PressSequencer::class.java.getDeclaredField(field).apply { isAccessible = true }.get(engine.sequencer)

    @Test fun `ids of 0 or less change nothing`() {
        val r = Rig()
        r.connect(null)
        r.bus.id(0)
        r.bus.id(-5)
        r.sync()
        assertNull(r.state.id)
        assertNull(r.state.originalId)
        assertEquals(0, r.bus.registered.size)
        r.ready()
        val registered = r.bus.registered.size
        r.bus.id(0)
        r.bus.id(-5)
        r.sync()
        assertEquals(L, r.state.id)
        assertEquals(L, r.state.values[1000])
        assertEquals(registered, r.bus.registered.size)
        r.pressed()
        assertEquals(listOf(press, release), r.bus.sent())
    }

    @Test fun `a value from before the id is forgotten, and vetoes once it was asked for again`() {
        val r = Rig()
        r.bus.onRegister = { r.bus.later { onEvent(7, 49, intArrayOf(1), null, null) } }
        r.bus.connect()
        r.value(49, 1)
        r.bus.id(L)
        r.section()
        r.bus.on {} // behind what the register asked for
        r.confirm()
        assertEquals(r.refused(Refusal.VETO_AUTO), r.touch())
        assertEquals(0, r.bus.sends.size)
    }

    @Test fun `without the answer it stays forgotten`() {
        val r = Rig()
        r.bus.connect()
        r.value(49, 1)
        r.bus.id(L)
        r.sync()
        assertNull(r.state.values[49])
    }

    @Test fun `events while not connected are ignored`() {
        val r = Rig()
        r.section()
        r.bus.id(L)
        r.value(27, 220)
        assertNull(r.state.id)
        assertEquals(emptyMap<Int, Int>(), r.state.values)
        assertEquals(0, r.down().events().size)
    }

    @Test fun `off and on again while locked out clears the lockout`() {
        val r = Rig().ready()
        r.bus.event(0, 50, 1)
        r.openAndIdle()
        r.tick()
        r.tick(CALM.recoverWithinMs)
        assertTrue(r.state.lockedOut)
        r.bus.event(0, 50, 0)
        r.bus.event(0, 50, 2)
        r.bus.event(7, 50, 1)
        r.sync()
        assertTrue(r.state.lockedOut)
        r.bus.event(0, 50, 1)
        eventually("cleared") { r.engine.sync(); !r.engine.sequencer.open }
        r.tick()
        assertFalse(r.state.lockedOut)
    }

    @Test fun `the tester can clear the lockout`() {
        val r = Rig().ready()
        r.openAndIdle()
        r.tick()
        r.tick(CALM.recoverWithinMs)
        assertTrue(r.state.lockedOut)
        r.engine.testerPowerCycled()
        eventually("cleared") { r.engine.sync(); !r.engine.sequencer.open }
        r.tick()
        assertFalse(r.state.lockedOut)
    }

    @Test fun `a new connection's summary is written`() {
        val r = Rig()
        r.connect()
        r.section()
        r.frame(0x21, 1)
        r.bus.connect()
        r.sync()
        assertEquals(1, r.down().events().count { "\"sum\"" in it })
    }

    // Rule 3: progress

    @Test fun `the ids go to the progress, on its own thread`() {
        val r = Rig()
        val names = CopyOnWriteArrayList<String>()
        r.progressFile.hook = { names += Thread.currentThread().name }
        r.connect()
        eventually("original") { r.progress.originalId == L }
        assertEquals(emptyList<Int>(), r.progress.idsSeen(SectionId.CURRENT))
        r.section() // the id came before the section
        eventually("seen") { r.progress.idsSeen(SectionId.CURRENT) == listOf(L) }
        r.bus.id(H)
        eventually("seen") { r.progress.idsSeen(SectionId.CURRENT) == listOf(L, H) }
        assertEquals(L, r.progress.originalId)
        r.down()
        assertEquals(setOf("survey-progress"), names.toSet())
    }

    @Test fun `the original id of an earlier start is kept`() {
        Progress(File(tmp.root, "progress")).originalId = 25
        val r = Rig()
        assertEquals(25, r.state.originalId)
        r.connect()
        assertEquals(25, r.state.originalId)
    }

    @Test fun `a progress that is slow or cannot save stops nothing`() {
        val r = Rig()
        val b = block()
        r.progressFile.hook = { b() }
        r.ready()
        b.awaitEntered()
        r.pressed()
        assertEquals(listOf(press, release), r.bus.sent())
        assertEquals(L, r.state.id)
        b.open()
        r.settled()
        assertEquals(emptyList<String>(), r.progress.problems)
        assertTrue(File(tmp.root, "progress.tmp").mkdir()) // where the next save has to write
        r.bus.id(H)
        r.settled()
        assertEquals(listOf("progress: FileNotFoundException"), r.progress.problems)
        assertEquals(H, r.state.id)
        r.value(27, 230)
        assertEquals(230, r.state.values[27])
        assertTrue(File(tmp.root, "progress.tmp").delete())
    }

    @Test fun `what is queued for the progress is saved before shutdown returns`() {
        val r = Rig()
        r.connect()
        r.section()
        r.down()
        assertEquals(listOf(L), Progress(File(tmp.root, "progress")).idsSeen(SectionId.CURRENT))
    }

    // Rule 4: recording

    @Test fun `nothing is written without a section`() {
        val r = Rig()
        r.connect()
        r.value(27, 220)
        repeat(4) { r.frame(0x21, 1, 2, 3) }
        r.engine.step("s", StepKind.TAP, "x")
        r.engine.onGps(5f, 1f)
        r.section()
        r.engine.endSection()
        r.sync()
        r.value(28, 230)
        r.engine.step("s", StepKind.TAP, "y")
        r.engine.onGps(6f, 1f)
        r.bus.connect()
        r.down()
        assertEquals(listOf("run:current START", "run:current END"), r.steps().map { it.substringBeforeLast(' ') })
        assertEquals(emptyList<String>(), r.events())
    }

    @Test fun `a section starts with a line and a full snapshot, and ends with the summary, a line and a flush`() {
        val r = Rig()
        r.connect()
        r.section()
        assertEquals(1, r.bus.count("registerAll"))
        r.value(27, 220)
        r.value(27, 220)
        r.frame(0x21, 1)
        r.engine.step("s", StepKind.TAP, "x")
        r.engine.endSection()
        eventually("flushed") { r.events().size == 2 }
        assertTrue(r.events().last(), "\"sum\"" in r.events().last())
        r.section()
        assertEquals(2, r.bus.count("registerAll"))
        r.value(27, 220)
        r.down()
        assertEquals(2, r.events().count { "\"c\":27" in it })
        assertEquals(
            listOf("run:current START", "s TAP", "run:current END", "run:current START", "run:current END"),
            r.steps().map { it.substringBeforeLast(' ') },
        )
    }

    @Test fun `starting a section ends the one before`() {
        val r = Rig()
        r.section(SectionId.AUDIO)
        r.section(SectionId.RADIO)
        assertEquals(SectionId.RADIO, r.state.section)
        r.down()
        assertEquals(
            listOf("audio START", "audio END", "radio START", "radio END"),
            r.steps().map { it.substringBeforeLast(' ') },
        )
    }

    @Test fun `a frame held before a section never appears in it`() {
        val r = Rig()
        r.connect()
        repeat(2) { r.frame(0x21, 0x77, 0x77) } // before any section
        r.section(SectionId.AUDIO)
        repeat(2) { r.frame(0x21, 0x66, 0x66) } // held when the section ends
        r.engine.endSection()
        r.section(SectionId.RADIO)
        repeat(3) { r.frame(0x21, 0x11, 0x11) }
        r.down()
        val frames = r.events().filter { "\"raw\"" in it }
        assertEquals(listOf("1111", "1111", "1111"), frames.map { it.substringAfter("\"p\":\"").substringBefore('"') })
        val sums = r.events().filter { "\"sum\"" in it }
        assertEquals(listOf("2", "3"), sums.map { it.substringAfter("\"chunks\":").substringBefore(',') })
    }

    @Test fun `the full raw tick does not carry over to the next section`() {
        val r = Rig()
        r.connect(OTHER)
        r.section(SectionId.AUDIO)
        r.fullRaw(true)
        repeat(3) { r.frame(0x21, 1) }
        r.section(SectionId.RADIO)
        repeat(3) { r.frame(0x21, 2) }
        eventually("included") { r.progress.rawIncluded == setOf(SectionId.AUDIO) }
        r.down()
        val frames = r.events().filter { "\"raw\"" in it }
        assertEquals(listOf(true, true, true, false, false, false), frames.map { "\"p\"" in it })
    }

    @Test fun `the full raw tick needs a section and an id, and an id change or a tap clears it`() {
        val r = Rig()
        r.connect(OTHER)
        r.engine.setFullRaw(true) // no section
        r.section()
        repeat(3) { r.frame(0x21, 1) }
        r.bus.connect()
        r.sync()
        r.engine.setFullRaw(true) // no id in this connection
        r.bus.id(OTHER)
        repeat(3) { r.frame(0x21, 2) }
        r.sync()
        r.settled()
        assertEquals(emptySet<SectionId>(), r.progress.rawIncluded)
        r.fullRaw(true)
        r.frame(0x21, 3)
        r.fullRaw(false)
        r.frame(0x21, 4)
        r.fullRaw(true)
        r.bus.id(OTHER + 1)
        repeat(3) { r.frame(0x21, 5) }
        r.down()
        val written = r.events().filter { "\"p\"" in it }.map { it.substringAfter("\"p\":\"").substringBefore('"') }
        assertEquals(listOf("03"), written)
    }

    @Test fun `a tick given for another id is ignored`() {
        val r = Rig()
        r.connect(OTHER)
        r.section()
        val b = r.busy()
        r.bus.id(OTHER + 1)
        r.engine.setFullRaw(true) // the screen still showed the id before
        b.open()
        repeat(3) { r.frame(0x21, 5) }
        r.down()
        assertEquals(0, r.events().count { "\"p\"" in it })
        assertEquals(emptySet<SectionId>(), r.progress.rawIncluded)
    }

    @Test fun `with the original lost, no id ever becomes it`() {
        Progress(File(tmp.root, "progress")).loseOriginal()
        val s = Rig()
        s.connect(L)
        s.section()
        s.connect(OTHER)
        s.settled()
        assertNull(s.state.originalId)
        assertNull(s.progress.originalId)
        assertEquals(listOf(L, OTHER), s.progress.idsSeen(SectionId.CURRENT))
        s.down()
    }

    @Test fun `the state says whether the full raw tick is in force`() {
        val r = Rig()
        r.connect(OTHER)
        r.engine.setFullRaw(true) // no section
        r.settled()
        assertFalse(r.state.fullRaw)
        r.section()
        assertFalse(r.state.fullRaw)
        r.fullRaw(true)
        assertTrue(r.state.fullRaw)
        r.fullRaw(false)
        assertFalse("taken back, though it stays saved that there is raw data", r.state.fullRaw)
        assertEquals(setOf(SectionId.CURRENT), r.progress.rawIncluded)
        r.fullRaw(true)
        r.bus.id(OTHER + 1)
        r.sync()
        assertFalse("another id", r.state.fullRaw)
        r.bus.id(OTHER)
        r.sync()
        assertFalse("and back", r.state.fullRaw)
        r.fullRaw(true)
        assertTrue(r.state.fullRaw)
        r.engine.endSection()
        r.sync()
        assertFalse("the section ended", r.state.fullRaw)
        r.section()
        assertFalse("the next one", r.state.fullRaw)
        r.fullRaw(true)
        assertTrue(r.state.fullRaw)
        r.tick(30 * 60_000L)
        assertFalse("ended by itself", r.state.fullRaw)
    }

    @Test fun `unticking works without a connection`() {
        val r = Rig()
        r.connect(OTHER)
        r.section()
        r.fullRaw(true)
        r.bus.disconnect()
        r.engine.setFullRaw(false)
        r.connect(OTHER)
        repeat(3) { r.frame(0x21, 5) }
        r.down()
        assertEquals(0, r.events().count { "\"p\"" in it })
    }

    @Test fun `a fix above 3 mph refuses a press at the tap, a fix of 5 s ago or none refuses nothing`() {
        val r = Rig().ready()
        r.engine.onGps(1.35f, 3f)
        assertEquals(r.refused(Refusal.MOVING), r.touch())
        r.tick(4_999)
        assertEquals("it still counts", r.refused(Refusal.MOVING), r.touch())
        r.tick(1)
        r.pressed()
        assertEquals(listOf(press, release), r.bus.sent())
        r.finish()

        r.engine.onGps(30f, null)
        assertEquals("nor is it undone", r.refused(Refusal.MOVING, undo = true), r.undo())
        r.engine.onGps(1.33f, null)
        assertEquals("the last one counts", TouchEvent.Accepted(tempUp, true, 0), r.undo())
        r.closed()
        assertEquals(listOf(press, release, 2 to 1, 2 to 0), r.bus.sent())
    }

    @Test fun `a fix above 3 mph between the tap and the sender means no press`() {
        val r = Rig().ready()
        val b = r.heldAtTheJournal()
        val allowed = r.pending().allowed
        assertTrue("none refuses nothing", r.engine.touches.recheck(allowed))
        r.engine.onGps(1.33f, 3f)
        r.sync()
        assertTrue(r.engine.touches.recheck(allowed))
        r.engine.onGps(1.35f, 3f)
        r.sync()
        assertFalse(r.engine.touches.recheck(allowed))
        b.open()
        r.closed()
        assertEquals("nothing went to the car", 0, r.bus.sends.size)
        r.tick(5_000)
        assertEquals(TouchEvent.NotSent(tempUp, false, 0), r.next())
    }

    @Test fun `gps is fed to the gate always and written in a section`() {
        val r = Rig()
        r.connect()
        r.engine.onGps(3f, 2f)
        r.section()
        val before = r.state.values
        r.engine.onGps(5.678f, 2.34f)
        r.engine.onGps(5.678f, null)
        r.engine.onGps(5.678f, Float.NaN)
        r.engine.onGps(1.234f, Float.POSITIVE_INFINITY)
        r.engine.onGps(Float.POSITIVE_INFINITY, 1f)
        r.engine.onGps(Float.NaN, 1f)
        r.confirm()
        assertEquals(before, r.state.values)
        assertEquals(r.refused(Refusal.MOVING), r.touch())
        r.down()
        val lines = r.events().filter { "\"m\":-1,\"c\":1," in it }
        assertEquals(
            listOf("568,23", "568,-1", "123,-1"),
            lines.map { it.substringAfter("\"i\":[").substringBefore(']').replace(" ", "") },
        )
        assertTrue(lines.none { "\"f\"" in it || "\"s\"" in it || "\"n\"" in it })
    }

    // Press lines

    @Test fun `a recovered release is written without a section, and nothing else is`() {
        PressJournal(File(tmp.root, "press")).open(OpenPress(3, L, clock.boot, 0))
        val r = Rig()
        assertTrue(r.state.open)
        r.connect()
        r.closed()
        assertEquals(listOf(release), r.bus.sent())
        r.down()
        assertEquals(listOf("press SENT n=3 value=0"), r.steps())
        assertEquals(emptyList<String>(), r.events())
    }

    @Test fun `what a press does is written`() {
        val r = Rig().ready()
        r.pressed()
        r.value(27, 225)
        r.finish()
        r.down()
        val lines = r.steps().filter { it.startsWith("press ") || it.startsWith("touch:") }
        assertEquals(
            setOf("press SENT n=3 value=1", "press SENT n=3 value=0", "touch:temp_up SENT accepted",
                "touch:temp_up SIGNAL 220 > 225, stop none"),
            lines.toSet(),
        )
        assertEquals(4, lines.size)
    }

    @Test fun `an accepted touch that finishes after its section is still written`() {
        val r = Rig().ready()
        r.pressed()
        r.engine.endSection()
        r.value(27, 225)
        r.finish()
        r.down()
        assertTrue("touch:temp_up SIGNAL 220 > 225, stop none" in r.steps())
    }

    @Test fun `no exception message reaches the disk`() {
        class Own : IOException("secret own") {
            override fun toString() = "a secret of its own: secret"
        }
        val r = Rig().ready()
        var calls = 0
        r.bus.onSend = {
            when (calls++) {
                0 -> throw IOException("secret /data/user/0")
                1 -> throw Own()
                2 -> throw RuntimeException("secret\nsecret press failed: secret")
                else -> {}
            }
        }
        r.pressed()
        r.down()
        val all = r.file("steps.jsonl")
        assertTrue(all, "press failed: java.io.IOException\"" in all)
        assertTrue(all, "release failed: java.lang.RuntimeException\"" in all)
        assertTrue(all, "n=3 value=1 threw java.io.IOException\"" in all)
        assertFalse(all, "secret" in all)
        assertFalse(all, "/data" in all)
        assertEquals(listOf(3 to 1, 3 to 0, 3 to 0, 3 to 0), r.bus.sent())
    }

    // Rule 7 and 8: the gate

    @Test fun `one tap is one press and one release, on the sequencer's thread`() {
        val r = Rig().ready()
        r.pressed()
        assertTrue(r.state.touching)
        assertEquals(listOf(press, release), r.bus.sent())
        assertTrue(r.bus.sends.all { it.thread.name == "press-sender" })
    }

    @Test fun `refuses on an id without a profile, and without a connection`() {
        val r = Rig()
        r.section()
        assertEquals(r.refused(Refusal.NOT_CONNECTED), r.touch())
        r.connect(OTHER)
        r.confirm()
        assertEquals(r.refused(Refusal.WRONG_ID), r.touch())
    }

    @Test fun `refuses after an id change until confirmed again`() {
        val r = Rig().ready()
        r.bus.id(H)
        r.sync()
        assertEquals(r.refused(Refusal.NOT_CONFIRMED), r.touch())
        r.confirm()
        r.pressed()
        assertEquals(listOf(press, release), r.bus.sent())
    }

    @Test fun `refuses after a reconnect until confirmed again`() {
        val r = Rig().ready()
        r.bus.disconnect()
        r.connect()
        assertEquals(r.refused(Refusal.NOT_CONFIRMED), r.touch())
        r.confirm()
        r.pressed()
    }

    @Test fun `a confirmation given before the id changed does not count for the new one`() {
        val r = Rig().ready()
        val b = r.busy()
        r.bus.id(H)
        r.engine.confirm(cts.confirms)
        b.open()
        r.sync()
        assertEquals(r.refused(Refusal.NOT_CONFIRMED), r.touch())
    }

    @Test fun `a confirmation's ten minutes start when it was given`() {
        val r = Rig().ready()
        val b = r.busy()
        r.engine.confirm(cts.confirms)
        clock.advance(600_001)
        b.open()
        r.sync()
        assertEquals(r.refused(Refusal.NOT_CONFIRMED), r.touch())
    }

    @Test fun `a tap that had to wait is refused`() {
        val r = Rig().ready()
        val b = r.busy()
        r.engine.touch(tempUp)
        clock.advance(2_001)
        b.open()
        assertEquals(r.refused(Refusal.TOO_SOON), r.next())
        assertEquals(0, r.bus.sends.size)
    }

    @Test fun `refuses without a section`() {
        val r = Rig()
        r.connect()
        r.confirm()
        assertEquals(r.refused(Refusal.NOT_CONFIRMED), r.touch())
        assertEquals(0, r.bus.sends.size)
    }

    @Test fun `two touches at once send one press`() {
        val r = Rig().ready()
        val barrier = CyclicBarrier(2)
        val taps = List(2) { thread(isDaemon = true) { barrier.await(); r.engine.touch(tempUp) } }
        taps.forEach { it.join(5_000) }
        assertEquals(
            setOf(TouchEvent.Accepted(tempUp, false, 0), r.refused(Refusal.TOO_SOON)),
            setOf(r.next(), r.next()),
        )
        r.closed()
        assertEquals(listOf(press, release), r.bus.sent())
    }

    @Test fun `a touch or an undo during the watch is too soon`() {
        val r = Rig().ready()
        r.pressed()
        clock.advance(4_000)
        assertEquals(r.refused(Refusal.TOO_SOON, fanUp), r.touch(fanUp))
        assertEquals(r.refused(Refusal.TOO_SOON, undo = true), r.undo())
        assertEquals(listOf(press, release), r.bus.sent())
    }

    @Test fun `a test that is in no profile is refused`() {
        val r = Rig().ready()
        val own = TouchTest("x", "x", 6, 27, 6, 0)
        assertEquals(r.refused(Refusal.NOT_ON_LIST, own), r.touch(own))
    }

    @Test fun `a press that the sequencer refuses moves nothing`() {
        val r = Rig().ready()
        r.engine.sequencer.shutdown()
        assertEquals(r.refused(Refusal.PRESS_OPEN), r.touch())
        assertFalse(r.state.touching)
        assertNull(r.engine.memory.lastPressAtMs)
        assertEquals(0, r.bus.sends.size)
    }

    @Test fun `open and locked out are told apart`() {
        val r = Rig(CALM.copy(recoverWithinMs = 20_000)).ready()
        r.openAndIdle()
        r.finish()
        assertEquals(r.refused(Refusal.PRESS_OPEN), r.touch())
        r.tick()
        r.tick(20_000)
        assertEquals(r.refused(Refusal.LOCKED_OUT), r.touch())
        assertTrue(r.state.lockedOut)
    }

    @Test fun `every chosen car with every id, press and undo`() {
        for (car in listOf(null, "other", "cts-bnr")) for (id in listOf(L, H, 25, OTHER)) {
            val at = "$car-$id"
            val r = Rig(name = at, journalFile = File(tmp.root, "press-$at"), car = car).ready(id)
            val why = if (id != L && id != H) Refusal.WRONG_ID else if (car != "cts-bnr") Refusal.WRONG_CAR else null
            for (undo in listOf(false, true)) {
                val e = if (undo) r.undo() else r.touch()
                assertEquals(at, if (why == null) TouchEvent.Accepted(tempUp, undo, 0) else r.refused(why, undo = undo), e)
                if (why == null) { r.closed(); r.finish() }
            }
            assertEquals(at, if (why == null) listOf(press, release, 2 to 1, 2 to 0) else emptyList<Pair<Int, Int>>(), r.bus.sent())
            r.down()
        }
    }

    @Test fun `another car that is chosen between the gate's two answers is seen by the second, press and undo`() {
        for (undo in listOf(false, true)) for (car in listOf("other", null)) {
            val r = Rig(name = "$undo-$car", journalFile = File(tmp.root, "press-$undo-$car")).ready()
            if (undo) { r.pressed(); r.finish(); r.bus.sends.clear() }
            val b = block()
            r.journal.hook = { if (Thread.currentThread().name == "press-sender") b() }
            assertEquals(TouchEvent.Accepted(tempUp, undo, 0), if (undo) r.undo() else r.touch())
            b.awaitEntered()
            val allowed = r.pending().allowed
            assertTrue(r.engine.touches.recheck(allowed))
            r.progress.profileKey = car
            assertFalse(r.engine.touches.recheck(allowed))
            b.open()
            r.closed()
            r.tick(5_000)
            assertEquals(TouchEvent.NotSent(tempUp, undo, 0), r.next())
            assertEquals("$undo $car", 0, r.bus.sends.size)
            assertEquals(r.refused(Refusal.WRONG_CAR), r.touch())
            r.progress.profileKey = "cts-bnr"
            r.down()
        }
    }

    @Test fun `a release does not ask for the chosen car, nor does one that a kill left`() {
        val r = Rig().ready()
        r.bus.onSend = { if (it.value == 1) r.progress.profileKey = "other" }
        r.pressed()
        assertEquals(listOf(press, release), r.bus.sent())
        r.down()
        for (car in listOf(null, "other")) {
            val file = File(tmp.root, "left-$car")
            PressJournal(file).open(OpenPress(3, L, clock.boot, 0))
            val next = Rig(name = "left-$car-log", journalFile = file, car = car)
            next.connect()
            next.closed()
            assertEquals("$car", listOf(release), next.bus.sent())
            next.down()
        }
    }

    @Test fun `an older copy of the progress holds an older car, and nothing is pressed for it until one is chosen again`() {
        for ((choice, why) in listOf("cts-bnr" to null, "other" to Refusal.WRONG_CAR)) {
            val file = File(tmp.root, "progress")
            listOf("", ".bak", ".tmp", ".tmp2").forEach { File(file.path + it).delete() }
            Progress(file).run { profileKey = "cts-bnr"; profileKey = "other" } // the last choice is another car
            file.writeText("damaged")
            val r = Rig(name = "older-$choice", journalFile = File(tmp.root, "press-$choice"), chooses = false).ready()
            assertTrue(r.progress.carLost)
            assertEquals(r.refused(Refusal.WRONG_CAR), r.touch())
            r.progress.mark(SectionId.CURRENT, "x", Outcome.DONE, emptyMap())
            assertEquals("after a save", r.refused(Refusal.WRONG_CAR), r.touch())
            assertEquals("after a kill", null, Progress(file).profileKey)
            r.progress.profileKey = choice
            assertEquals(choice, if (why == null) TouchEvent.Accepted(tempUp, false, 0) else r.refused(why), r.touch())
            if (why == null) { r.closed(); r.finish() }
            assertEquals(choice, if (why == null) listOf(press, release) else emptyList(), r.bus.sent())
            r.down()
        }
    }

    @Test fun `what a kill left is let go also while the car is lost`() {
        val file = File(tmp.root, "progress")
        Progress(file).run { profileKey = "cts-bnr"; profileKey = "cts-bnr" }
        file.writeText("damaged")
        PressJournal(File(tmp.root, "left")).open(OpenPress(3, L, clock.boot, 0))
        val r = Rig(journalFile = File(tmp.root, "left"), chooses = false)
        assertTrue(r.progress.carLost)
        r.connect()
        r.closed()
        assertEquals(listOf(release), r.bus.sent())
    }

    @Test fun `neither of the gate's answers waits for the disk that the chosen car is saved on`() {
        val r = Rig().ready()
        r.settled()
        val b = block()
        r.progressFile.hook = { b() }
        val saving = thread(isDaemon = true) { r.progress.addedRuns = listOf("x") }
        b.awaitEntered()
        r.pressed()
        assertEquals(listOf(press, release), r.bus.sent())
        assertTrue(saving.isAlive)
        b.open()
        saving.join(10_000)
    }

    /** Accepted, and held between the gate's two answers in the sender: the journal cannot be opened yet. */
    private fun Rig.heldAtTheJournal(): Block {
        val b = block()
        journal.hook = { if (Thread.currentThread().name == "press-sender") b() }
        assertEquals(TouchEvent.Accepted(tempUp, false, 0), touch())
        b.awaitEntered()
        return b
    }

    @Test fun `the gate is asked again in the sender`() {
        for ((name, change) in listOf<Pair<String, Rig.() -> Unit>>(
            "speed" to { bus.value(1031, 30) },
            "gps" to { engine.onGps(5f, null) },
            "auto" to { bus.value(49, 1) },
            "confirmation" to { engine.confirm(emptySet()) },
            "id" to { bus.id(H) },
            "disconnect" to { bus.disconnect() },
        )) {
            val r = Rig(name = name, journalFile = File(tmp.root, "press-$name")).ready()
            val b = r.heldAtTheJournal()
            r.change()
            r.sync()
            b.open()
            r.closed()
            r.tick(5_000)
            assertEquals(name, TouchEvent.NotSent(tempUp, false, 0), r.next())
            assertEquals(name, 0, r.bus.sends.size)
            r.down()
        }
    }

    @Test fun `the gate's second answer needs no engine thread`() {
        val r = Rig().ready()
        val b = r.heldAtTheJournal()
        val busy = r.busy()
        b.open()
        eventually("released") { r.bus.sent() == listOf(press, release) }
        busy.open()
    }

    @Test fun `only the accepted one passes the second question`() {
        val r = Rig().ready()
        val b = r.heldAtTheJournal()
        val other = GateResult.Allowed(cts, tempUp, false, L)
        assertFalse(r.engine.touches.recheck(other))
        b.open()
        r.closed()
        r.finish()
        assertFalse(r.engine.touches.recheck(other))
    }

    // Rule 9 and 10: what happened to it

    @Test fun `not sent is said after 5 s, once nothing is open`() {
        val r = Rig().ready()
        val b = r.heldAtTheJournal()
        r.bus.value(1031, 30)
        r.tick(6_000)
        assertTrue(r.state.touching)
        assertEquals(0, r.touches.size)
        b.open()
        r.closed()
        r.tick()
        assertEquals(TouchEvent.NotSent(tempUp, false, 0), r.next())
        assertFalse(r.state.touching)
        assertNull(r.state.undoAllowed)
        r.down()
        assertTrue("touch:temp_up SIGNAL not sent" in r.steps())
    }

    @Test fun `not sent is not said before 5 s`() {
        val r = Rig().ready()
        val b = r.heldAtTheJournal()
        r.bus.value(1031, 30)
        r.sync()
        b.open()
        r.closed()
        r.tick(4_999)
        assertTrue(r.state.touching)
        assertEquals(0, r.touches.size)
        r.tick(1)
        assertEquals(TouchEvent.NotSent(tempUp, false, 0), r.next())
    }

    @Test fun `the watch starts with the values from before the press, even when the car answers inside the send`() {
        val r = Rig().ready()
        r.bus.onSend = { c -> if (c.value == 1) r.bus.on { onEvent(7, 27, intArrayOf(225), null, null) } }
        r.pressed()
        assertNull(r.state.undoAllowed)
        assertEquals(TouchWatch.Result(220, 225, true, null, true), r.finish())
        assertEquals(tempUp, r.state.undoAllowed)
        assertFalse(r.state.touching)
    }

    @Test fun `the 5 s count from the moment the press was handed over`() {
        val r = Rig().ready()
        val b = r.heldAtTheJournal()
        r.tick(1_500)
        b.open()
        r.closed()
        r.tick(4_999)
        assertEquals(0, r.touches.size)
        r.tick(1)
        assertTrue(r.next() is TouchEvent.Finished)
    }

    /** Posting the watch fails, in the sender, after the press was counted as handed over. */
    private fun noWatch() {
        clock.onElapsed = {
            val by = Throwable().stackTrace.map { it.methodName }
            val post = by.indexOf("post")
            if (post >= 0 && by[post + 1].contains("handOver")) throw IllegalStateException()
        }
    }

    @Test fun `a press without a watch ends 5 s after it was handed over, as a stop without an undo`() {
        val r = Rig().ready()
        val b = r.heldAtTheJournal()
        noWatch()
        r.tick(1_500)
        b.open()
        r.closed()
        clock.onElapsed = {}
        assertEquals(listOf(press, release), r.bus.sent())
        r.tick(4_999)
        assertTrue(r.state.touching)
        assertFalse(r.state.stopped)
        r.tick(1)
        assertFalse(r.state.touching)
        assertTrue(r.state.stopped)
        assertNull(r.state.undoAllowed)
        assertEquals(TouchEvent.NotWatched(tempUp, false, false, 0), r.touches.poll())
        assertEquals(emptyList<TouchEvent>(), r.touches.toList())
        r.tick(2_000)
        assertEquals(r.refused(Refusal.STOPPED), r.touch())
        assertEquals(r.refused(Refusal.NOT_ON_LIST, undo = true), r.undo())
        r.down()
        assertTrue("touch:temp_up SIGNAL sent, not watched" in r.steps())
    }

    @Test fun `an undo without a watch ends the same way, and a press that still blocks holds nothing up`() {
        val r = Rig().ready()
        r.pressed()
        r.finish()
        val b = block()
        r.bus.onSend = { if (it.value == 1) b() }
        noWatch()
        assertEquals(TouchEvent.Accepted(tempUp, true, 0), r.undo())
        b.awaitEntered()
        clock.onElapsed = {}
        r.engine.endSection()
        r.tick(5_000)
        assertFalse(r.state.touching)
        assertTrue(r.state.open)
        r.section()
        assertTrue(r.state.stopped)
        assertNull(r.state.undoAllowed)
        assertEquals(listOf(TouchEvent.NotWatched(tempUp, true, true, 0)), r.touches.toList())
        b.open()
        r.closed()
        r.down()
        assertTrue("touch:temp_up SIGNAL undo, sent, not watched" in r.steps())
    }

    @Test fun `a value that came inside the 5 s counts, even if it is handled after them`() {
        val r = Rig().ready()
        r.value(10, 1)
        r.pressed()
        val b = r.busy()
        r.engine.tick()
        clock.advance(4_999)
        r.bus.value(10, 0)
        clock.advance(1)
        b.open()
        val done = r.next() as TouchEvent.Finished
        assertEquals(StopReason.POWER, done.result.stop)
        assertNull(r.state.undoAllowed)
    }

    @Test fun `a press that blocks is finished like any other, and is still open`() {
        val r = Rig(QUICK_DOG.copy(recoverWithinMs = 60_000)).ready()
        val b = block()
        r.bus.onSend = { if (it.value == 1) b() }
        assertEquals(TouchEvent.Accepted(tempUp, false, 0), r.touch())
        b.awaitEntered()
        r.value(27, 225)
        assertEquals(225, r.finish().after)
        assertTrue(r.state.open)
        assertEquals(r.refused(Refusal.PRESS_OPEN), r.touch())
        eventually("the watchdog's release") { r.bus.sent() == listOf(press, release) }
        b.open()
        r.closed()
        assertEquals(listOf(press, release, release), r.bus.sent())
    }

    @Test fun `a stop shows at once, with the undo, and Finished comes at 5 s`() {
        val r = Rig().ready()
        r.value(15, 0)
        r.pressed()
        r.value(15, 1)
        assertTrue(r.state.stopped)
        assertEquals(tempUp, r.state.undoAllowed)
        assertEquals(0, r.touches.size)
        assertEquals(StopReason.DEFROST, r.finish().stop)
        assertEquals(r.refused(Refusal.STOPPED, fanUp), r.touch(fanUp))
        assertEquals(TouchEvent.Accepted(tempUp, true, 0), r.undo())
        r.closed()
        assertEquals(listOf(press, release, 2 to 1, 2 to 0), r.bus.sent())
        r.down()
        assertTrue("touch:temp_up SIGNAL 220 > ?, stop DEFROST" in r.steps())
    }

    @Test fun `power gone two seconds after a defrost stop withdraws the undo`() {
        val r = Rig().ready()
        r.value(15, 0)
        r.value(10, 1)
        r.pressed()
        r.value(15, 1)
        assertEquals(tempUp, r.state.undoAllowed)
        clock.advance(2_000)
        r.value(10, 0)
        assertNull(r.state.undoAllowed)
        val result = r.finish(3_000)
        assertEquals(StopReason.DEFROST, result.stop)
        assertFalse(result.undoAllowed)
        assertNull(r.state.undoAllowed)
        assertEquals(r.refused(Refusal.NOT_ON_LIST, undo = true), r.undo())
        assertEquals(listOf(press, release), r.bus.sent())
    }

    @Test fun `stopped belongs to the section`() {
        val r = Rig().ready()
        r.value(15, 0)
        r.pressed()
        r.value(15, 1)
        r.finish()
        r.engine.endSection()
        r.sync()
        assertFalse(r.state.stopped)
        r.section(SectionId.added(1))
        assertFalse(r.state.stopped)
        r.section()
        assertTrue(r.state.stopped)
        assertEquals(r.refused(Refusal.STOPPED), r.touch())
    }

    @Test fun `a stop after the section changed belongs to the section of the tap`() {
        val r = Rig().ready()
        r.value(15, 0)
        r.pressed()
        r.section(SectionId.added(1))
        r.value(15, 1)
        assertFalse(r.state.stopped)
        assertNull(r.state.undoAllowed)
        r.finish()
        assertFalse(r.state.stopped)
        assertNull(r.state.undoAllowed)
        r.section()
        assertTrue(r.state.stopped)
    }

    @Test fun `stopped and the last press outlive the engine`() {
        val r = Rig().ready()
        r.value(15, 0)
        r.pressed()
        val at = clock.elapsedMs()
        r.value(15, 1)
        r.down()
        val again = Rig(name = "b").ready()
        assertTrue(again.state.stopped)
        assertEquals(again.refused(Refusal.STOPPED), again.touch())
        assertEquals(at, again.engine.memory.lastPressAtMs)
        again.section(SectionId.added(1))
        again.pressed()
        assertEquals(listOf(press, release), again.bus.sent())
    }

    @Test fun `an undo sends its own button, and is not itself undone`() {
        val r = Rig().ready()
        r.pressed()
        r.value(27, 225)
        r.finish()
        assertEquals(TouchEvent.Accepted(tempUp, true, 0), r.undo())
        assertNull(r.state.undoAllowed)
        r.closed()
        r.value(27, 220)
        r.tick(5_000)
        assertEquals(
            TouchEvent.Finished(tempUp, true, TouchWatch.Result(225, 220, true, null, true), false, false, 0), r.next(),
        )
        assertNull(r.state.undoAllowed)
        assertEquals(r.refused(Refusal.NOT_ON_LIST, undo = true), r.undo())
        assertEquals(listOf(press, release, 2 to 1, 2 to 0), r.bus.sent())
    }

    @Test fun `an undo with nothing ever touched is refused`() {
        val r = Rig().ready()
        assertEquals(r.refused(Refusal.NOT_ON_LIST, undo = true), r.undo())
        assertEquals(0, r.bus.sends.size)
    }

    @Test fun `a new touch, a section change, an id change or a disconnect takes the undo back`() {
        for ((name, change) in listOf<Pair<String, Rig.() -> Unit>>(
            "touch" to { pressed(fanUp) },
            "start" to { section(SectionId.added(1)) },
            "end" to { engine.endSection() },
            "id" to { bus.id(H) },
            "disconnect" to { bus.disconnect() },
            "connect" to { bus.connect() },
        )) {
            val r = Rig(name = name, journalFile = File(tmp.root, "press-$name")).ready()
            r.pressed()
            r.finish()
            assertEquals(name, tempUp, r.state.undoAllowed)
            r.change()
            r.sync()
            assertNull(name, r.state.undoAllowed)
            r.down()
        }
    }

    @Test fun `a watch that an id change or a connection cut is written as such, and is not a stop`() {
        for ((name, change) in listOf<Pair<String, Rig.() -> Unit>>(
            "id" to { bus.id(H) },
            "reconnect" to { bus.disconnect(); bus.connect(); bus.id(L) },
            "connect" to { bus.connect(); bus.id(L) },
            "disconnect" to { bus.disconnect() },
        )) {
            val r = Rig(name = name, journalFile = File(tmp.root, "press-$name")).ready()
            r.value(10, 1)
            r.pressed() // it has been sent and released: the sequencer has nothing more to say about it
            r.value(27, 225)
            r.change()
            r.value(27, 0)
            r.value(10, 0)
            r.value(10, 1)
            r.value(10, 0)
            assertFalse(name, r.state.stopped)
            assertTrue(name, r.state.touching)
            assertEquals(name, TouchWatch.Result(220, 225, true, null, false), r.finish())
            assertNull(name, r.state.undoAllowed)
            assertFalse(name, r.state.stopped)
            r.down()
            assertTrue(name, "touch:temp_up SIGNAL 220 > 225, stop none, cut short" in r.steps())
        }
    }

    @Test fun `a press on its way when the id changes is cut too`() {
        val r = Rig().ready()
        val b = block()
        r.bus.onSend = { if (it.value == 1) b() }
        assertEquals(TouchEvent.Accepted(tempUp, false, 0), r.touch())
        b.awaitEntered()
        r.bus.id(H)
        r.bus.id(L)
        r.sync()
        b.open()
        r.closed()
        assertFalse(r.finish().undoAllowed)
        r.down()
        assertTrue(r.steps().any { it.endsWith("stop none, cut short") })
    }

    @Test fun `a stop before the cut stays, without the undo`() {
        val r = Rig().ready()
        r.value(15, 0)
        r.pressed()
        r.value(15, 1)
        assertEquals(tempUp, r.state.undoAllowed)
        r.bus.id(H)
        r.sync()
        assertNull(r.state.undoAllowed)
        val result = r.finish()
        assertEquals(StopReason.DEFROST, result.stop)
        assertFalse(result.undoAllowed)
        assertTrue(r.state.stopped)
        assertNull(r.state.undoAllowed)
    }

    // What a tap says is compared with what there is when its turn comes.

    private fun tap(no: Long = 1, section: SectionId = SectionId.CURRENT, id: Int = L) = Tap(no, section, id)

    @Test fun `a tap on a page that showed another id is refused, also if the state was late`() {
        val r = Rig().ready()
        val b = block()
        r.bus.onRegister = { r.bus.onRegister = {}; b() }
        r.bus.later { onEvent(7, 1000, intArrayOf(H), null, null) }
        b.awaitEntered() // Between taking the id in and publishing it.
        assertEquals(L, r.state.id)
        r.engine.confirm(cts.confirms, tap())
        clock.advance(1_500)
        assertEquals(L, r.state.id)
        r.engine.touch(tempUp, tap(2))
        b.open()
        assertEquals(TouchEvent.Refused(tempUp, false, Refusal.WRONG_ID, 2), r.next())
        r.engine.touch(tempUp, tap(3, id = H))
        assertEquals("nor was that confirmed", TouchEvent.Refused(tempUp, false, Refusal.NOT_CONFIRMED, 3), r.next())
        assertEquals(0, r.bus.sends.size)
    }

    @Test fun `a confirmation for another id or section does nothing, and taking it back always works`() {
        val r = Rig()
        r.connect(H)
        r.section()
        r.engine.confirm(cts.confirms, tap(id = L))
        assertEquals(r.refused(Refusal.NOT_CONFIRMED), r.touch())
        r.engine.confirm(cts.confirms, tap(id = H, section = SectionId.added(1)))
        assertEquals(r.refused(Refusal.NOT_CONFIRMED), r.touch())
        r.confirm()
        r.engine.confirm(emptySet(), tap(id = L, section = SectionId.added(1)))
        assertEquals(r.refused(Refusal.NOT_CONFIRMED), r.touch())
        assertEquals(0, r.bus.sends.size)
    }

    @Test fun `a tap on a page of another section is refused`() {
        val r = Rig().ready()
        r.engine.touch(tempUp, tap(1, SectionId.added(1)))
        assertEquals(TouchEvent.Refused(tempUp, false, Refusal.NOT_CONFIRMED, 1), r.next())
        r.pressed()
        r.finish()
        r.engine.undo(tempUp, tap(2, SectionId.added(1)))
        assertEquals(TouchEvent.Refused(tempUp, true, Refusal.NOT_CONFIRMED, 2), r.next())
        r.engine.undo(tempUp, tap(3, id = H))
        assertEquals(TouchEvent.Refused(tempUp, true, Refusal.WRONG_ID, 3), r.next())
        assertEquals(listOf(press, release), r.bus.sent())
        assertEquals(tempUp, r.state.undoAllowed)
    }

    @Test fun `without a connection a tap is refused for that`() {
        val r = Rig().ready()
        r.bus.disconnect()
        r.engine.touch(tempUp, tap())
        assertEquals(TouchEvent.Refused(tempUp, false, Refusal.NOT_CONNECTED, 1), r.next())
    }

    @Test fun `every event says which tap it is for`() {
        val r = Rig().ready()
        val b = r.busy()
        r.engine.touch(tempUp, tap(11))
        r.engine.endSection()
        clock.advance(4_000)
        r.engine.startSection(SectionId.CURRENT)
        r.engine.confirm(cts.confirms, tap(12))
        clock.advance(1_000)
        r.engine.touch(tempUp, tap(13))
        b.open()
        assertEquals(TouchEvent.Refused(tempUp, false, Refusal.TOO_SOON, 11), r.next())
        assertEquals(TouchEvent.Accepted(tempUp, false, 13), r.next())
        r.closed()
        r.tick(5_000)
        assertEquals(13L, (r.next() as TouchEvent.Finished).no)
        r.engine.undo(tempUp, tap(14))
        assertEquals(TouchEvent.Accepted(tempUp, true, 14), r.next())
        r.closed()
        r.tick(5_000)
        assertEquals(14L, (r.next() as TouchEvent.Finished).no)
    }

    @Test fun `what was not sent and what was not watched say it too`() {
        val r = Rig().ready()
        val b = block()
        r.journal.hook = { if (Thread.currentThread().name == "press-sender") b() }
        r.engine.touch(tempUp, tap(21))
        assertEquals(TouchEvent.Accepted(tempUp, false, 21), r.next())
        b.awaitEntered()
        r.bus.value(1031, 30)
        r.sync()
        b.open()
        r.closed()
        r.tick(5_000)
        assertEquals(TouchEvent.NotSent(tempUp, false, 21), r.next())
        r.value(1031, 0)
        noWatch()
        r.engine.touch(tempUp, tap(22))
        assertEquals(TouchEvent.Accepted(tempUp, false, 22), r.next())
        eventually("sent") { r.bus.sent() == listOf(press, release) }
        clock.onElapsed = {}
        r.closed()
        r.tick(5_000)
        assertEquals(TouchEvent.NotWatched(tempUp, false, false, 22), r.next())
        assertTrue(r.state.stopped)
    }

    @Test fun `what is finished says whether it was cut`() {
        for ((name, change) in listOf<Pair<String, Rig.() -> Unit>>(
            "not" to {},
            "id" to { bus.id(H) },
            "reconnect" to { bus.disconnect(); bus.connect(); bus.id(L) },
            "disconnect" to { bus.disconnect() },
        )) {
            val r = Rig(name = name, journalFile = File(tmp.root, "press-$name")).ready()
            r.pressed()
            r.change()
            r.tick(5_000)
            assertEquals(name, name != "not", (r.next() as TouchEvent.Finished).cut)
        }
    }

    @Test fun `what is finished says whether the bus threw for the press`() {
        val r = Rig().ready()
        r.bus.onSend = { if (it.value == 1) throw IOException("no") }
        r.pressed()
        r.tick(5_000)
        assertTrue((r.next() as TouchEvent.Finished).sendFailed)
        r.bus.onSend = {}
        r.pressed()
        r.tick(5_000)
        assertFalse("the next one is another", (r.next() as TouchEvent.Finished).sendFailed)
        r.bus.onSend = { if (it.n == 2 && it.value == 1) throw IllegalStateException() }
        assertEquals(TouchEvent.Accepted(tempUp, true, 0), r.undo())
        r.closed()
        r.tick(5_000)
        assertTrue("an undo says it too", (r.next() as TouchEvent.Finished).sendFailed)
    }

    @Test fun `a release that threw says nothing about the press`() {
        val r = Rig().ready()
        var thrown = false
        r.bus.onSend = { if (it.value == 0 && !thrown) { thrown = true; throw IOException("no") } }
        r.pressed()
        r.tick(5_000)
        assertTrue(thrown)
        assertFalse((r.next() as TouchEvent.Finished).sendFailed)
    }

    @Test fun `a press that has not come back may not have arrived either`() {
        val r = Rig(QUICK_DOG.copy(recoverWithinMs = 60_000)).ready()
        val b = block()
        r.bus.onSend = { if (it.value == 1) b() }
        assertEquals(TouchEvent.Accepted(tempUp, false, 0), r.touch())
        b.awaitEntered()
        r.tick(5_000)
        assertTrue((r.next() as TouchEvent.Finished).sendFailed)
        b.open()
        r.closed()
    }

    @Test fun `a press that threw and was not watched says both`() {
        val r = Rig().ready()
        noWatch()
        r.bus.onSend = { if (it.value == 1) throw IOException("no") }
        assertEquals(TouchEvent.Accepted(tempUp, false, 0), r.touch())
        eventually("released") { r.bus.sent() == listOf(press, release) }
        clock.onElapsed = {}
        r.closed()
        r.tick(5_000)
        assertEquals(TouchEvent.NotWatched(tempUp, false, true, 0), r.next())
    }

    @Test fun `an undo is refused if it names another test than the one that may be undone`() {
        val r = Rig().ready()
        r.pressed()
        r.finish()
        assertEquals(r.refused(Refusal.NOT_ON_LIST, fanUp, undo = true), r.undo(fanUp))
        assertEquals(listOf(press, release), r.bus.sent())
        assertEquals(tempUp, r.state.undoAllowed)
        assertEquals(TouchEvent.Accepted(tempUp, true, 0), r.undo())
    }

    @Test fun `a section that is known to be stopped stays so, and no other one`() {
        val r = Rig().ready()
        r.engine.keepStopped(SectionId.added(1))
        r.sync()
        assertFalse(r.state.stopped)
        r.engine.keepStopped(SectionId.CURRENT)
        r.sync()
        assertTrue(r.state.stopped)
        assertEquals(r.refused(Refusal.STOPPED), r.touch())
        r.section()
        r.confirm()
        assertEquals(r.refused(Refusal.STOPPED), r.touch())
        assertEquals(0, r.bus.sends.size)
    }

    private fun set(o: Any, field: String, value: Any?) =
        o.javaClass.getDeclaredField(field).apply { isAccessible = true }.set(o, value)

    @Test fun `the second question compares the tap's section and id again`() {
        val r = Rig().ready()
        val b = r.heldAtTheJournal()
        val allowed = r.pending().allowed
        assertTrue(r.engine.touches.recheck(allowed))
        for (other in listOf(SectionId.added(1), null)) {
            set(r.engine, "section", other)
            assertFalse("$other", r.engine.touches.recheck(allowed))
        }
        set(r.engine, "section", SectionId.CURRENT)
        assertTrue(r.engine.touches.recheck(allowed))
        set(r.pending(), "tap", tap(id = H))
        assertFalse(r.engine.touches.recheck(allowed))
        b.open()
        r.closed()
        assertEquals(0, r.bus.sends.size)
    }

    @Test fun `the second question is no on another id, even when that one was confirmed`() {
        val r = Rig().ready()
        val b = r.heldAtTheJournal()
        val allowed = r.pending().allowed
        assertTrue(r.engine.touches.recheck(allowed))
        r.bus.id(H)
        r.confirm()
        assertFalse(r.engine.touches.recheck(allowed)) // asked here, so that only the gate's answer counts
        b.open()
    }

    @Test fun `the second question is no on another connection with the same id`() {
        val r = Rig().ready()
        val b = r.heldAtTheJournal()
        val allowed = r.pending().allowed
        r.bus.disconnect()
        r.connect()
        assertFalse(r.engine.touches.recheck(allowed))
        b.open()
    }

    // Rules 5 and 6: idle and ticks

    @Test fun `half an hour without a tap ends the section`() {
        val r = Rig()
        r.connect()
        r.section()
        r.tick(THIRTY_MIN - 1)
        assertEquals(SectionId.CURRENT, r.state.section)
        r.value(27, 220)
        r.engine.onGps(0f, null)
        r.sync()
        r.tick(1)
        assertNull(r.state.section)
        assertEquals(1, r.idles)
        r.tick(THIRTY_MIN)
        assertEquals(1, r.idles)
        r.down()
        assertEquals(1, r.steps().count { it.startsWith("run:current END") })
    }

    @Test fun `every kind of tap starts the half hour again`() {
        val r = Rig()
        r.connect()
        r.section()
        for (tap in listOf<Engine.() -> Unit>(
            { touched() }, { step("s", StepKind.TAP, "") }, { touch(tempUp) }, { undo(tempUp, this.tap()) },
            { confirm(cts.confirms) }, { startSection(SectionId.CURRENT) },
        )) {
            r.tick(THIRTY_MIN - 1)
            r.engine.tap()
            r.sync()
        }
        r.tick(THIRTY_MIN - 1)
        assertEquals(0, r.idles)
        assertNotNull(r.state.section)
    }

    @Test fun `an open press keeps the section`() {
        val r = Rig().ready()
        val b = block()
        r.bus.onSend = { if (it.value == 1) b() }
        assertEquals(TouchEvent.Accepted(tempUp, false, 0), r.touch())
        b.awaitEntered()
        r.tick(THIRTY_MIN)
        assertEquals(SectionId.CURRENT, r.state.section)
        assertEquals(0, r.idles)
        b.open()
        r.closed()
        r.tick()
        assertNull(r.state.section)
        assertEquals(1, r.idles)
    }

    @Test fun `the engine ticks by itself`() {
        val r = Rig(tickEveryMs = 1_000)
        r.section()
        clock.advance(THIRTY_MIN)
        eventually("idle") { r.idles == 1 }
    }

    @Test fun `the wall clock decides nothing`() {
        val r = Rig().ready()
        clock.wall += 10 * THIRTY_MIN
        r.tick()
        assertEquals(SectionId.CURRENT, r.state.section)
        r.pressed()
        clock.wall -= 20 * THIRTY_MIN
        r.tick()
        assertEquals(0, r.touches.size)
        assertTrue(r.state.touching)
    }

    // Rule 11: shutdown

    @Test fun `a send that blocks holds up nothing else, and shutdown is true once the release went out`() {
        val r = Rig(QUICK_DOG.copy(recoverWithinMs = 10_000)).ready()
        val b = block()
        r.bus.onSend = { if (it.value == 1) b() }
        assertEquals(TouchEvent.Accepted(tempUp, false, 0), r.touch())
        b.awaitEntered()
        r.value(28, 230)
        assertEquals(230, r.state.values[28])
        r.finish(6_000)
        assertFalse(r.engine.shutdown())
        assertEquals(0, r.bus.count("stop"))
        assertTrue(r.state.connected)
        assertNull(r.state.section)
        r.value(28, 235)
        assertEquals(235, r.state.values[28])
        r.tick(10_000)
        assertTrue(r.state.lockedOut) // ticks go on
        assertEquals(r.refused(Refusal.LOCKED_OUT), r.touch())
        eventually("written") { r.steps().filter { "wait any" in it } == listOf("press SENT shutdown did not wait any longer") }
        b.open()
        eventually("released") { !r.engine.sequencer.open }
        r.down()
        assertEquals(release, r.bus.sent().last())
        assertEquals(1, r.bus.count("stop"))
    }

    @Test fun `after a shutdown that gave up, a reconnect with the same id still releases`() {
        val r = Rig(QUICK_DOG).ready()
        val b = block()
        r.bus.onSend = { if (it.value == 1) b() else throw IOException() }
        assertEquals(TouchEvent.Accepted(tempUp, false, 0), r.touch())
        b.awaitEntered()
        r.finish()
        assertFalse(r.engine.shutdown())
        r.bus.disconnect()
        r.sync()
        b.open()
        eventually("given up") { r.steps().any { "stays open" in it } }
        r.bus.onSend = {}
        val before = r.bus.sends.size
        r.bus.connect()
        r.sync()
        assertEquals(before, r.bus.sends.size)
        r.bus.id(L)
        eventually("released") { r.bus.sent().drop(before) == listOf(release) }
        r.closed()
        r.down()
    }

    @Test fun `after a shutdown that gave up, nothing is started or pressed`() {
        val r = Rig(QUICK_DOG).ready()
        val b = block()
        r.bus.onSend = { if (it.value == 1) b() }
        r.touch()
        b.awaitEntered()
        r.finish()
        assertFalse(r.engine.shutdown())
        r.section()
        assertNull(r.state.section)
        assertEquals(r.refused(Refusal.LOCKED_OUT), r.touch())
        b.open()
        r.closed()
        eventually("idle") { r.inSequencer("jobRunning") == false && r.inSequencer("watchdogSending") == false }
        val before = r.bus.sends.size
        assertFalse("the sequencer took a press", r.engine.sequencer.submit(GateResult.Allowed(cts, tempUp, false, L)))
        r.down()
        assertEquals(before, r.bus.sends.size)
    }

    @Test fun `shutdown takes back a press that was accepted and not sent`() {
        val r = Rig().ready()
        val b = r.heldAtTheJournal()
        val engine = r.busy()
        val t = thread(isDaemon = true) { r.engine.shutdown() }
        eventually("cancelled, though the engine thread is busy") { r.pending().cancelled }
        b.open()
        eventually("closed") { !r.engine.sequencer.open }
        assertEquals(0, r.bus.sends.size)
        engine.open()
        t.join(WAIT_S * 1000)
        r.sync()
        assertFalse(r.engine.shutdown()) // what became of it is not known yet
        r.tick(6_000)
        assertEquals(TouchEvent.NotSent(tempUp, false, 0), r.next())
        assertTrue(r.engine.shutdown())
        assertTrue("touch:temp_up SIGNAL not sent" in r.steps())
        assertEquals(0, r.bus.sends.size)
    }

    @Test fun `a section change takes back a press that was accepted and not sent`() {
        for ((name, change) in listOf<Pair<String, Rig.() -> Unit>>(
            "end" to { engine.endSection() },
            "other" to { engine.startSection(SectionId.added(1)) },
            "again" to { engine.startSection(SectionId.CURRENT) },
        )) {
            val r = Rig(name = name, journalFile = File(tmp.root, "press-$name")).ready()
            val b = r.heldAtTheJournal()
            r.change()
            r.sync()
            b.open()
            r.closed()
            r.tick(6_000)
            assertEquals(name, TouchEvent.NotSent(tempUp, false, 0), r.next())
            assertEquals(name, 0, r.bus.sends.size)
            r.down()
        }
    }

    @Test fun `a press that could not go out within 2 s of the tap does not`() {
        val r = Rig().ready()
        var b = r.heldAtTheJournal()
        r.tick(2_001)
        b.open()
        r.closed()
        r.tick(6_000)
        assertEquals(TouchEvent.NotSent(tempUp, false, 0), r.next())
        assertEquals(0, r.bus.sends.size)
        b = r.heldAtTheJournal()
        r.tick(2_000)
        b.open()
        r.closed()
        assertEquals(listOf(press, release), r.bus.sent())
    }

    @Test fun `the 2 s count from the tap, not from when its turn came`() {
        val r = Rig().ready()
        val busy = r.busy()
        val b = block()
        r.journal.hook = { if (Thread.currentThread().name == "press-sender") b() }
        r.engine.touch(tempUp)
        clock.advance(1_500)
        busy.open()
        assertEquals(TouchEvent.Accepted(tempUp, false, 0), r.next())
        b.awaitEntered()
        clock.advance(501)
        b.open()
        r.closed()
        assertEquals(0, r.bus.sends.size)
    }

    @Test fun `a press that is on its way when the section ends or shutdown is called is released`() {
        for ((name, change) in listOf<Pair<String, Rig.() -> Unit>>(
            "end" to { engine.endSection() },
            "shutdown" to { assertFalse(engine.shutdown()) },
            "late" to { clock.advance(2_500) },
        )) {
            val r = Rig(name = name, journalFile = File(tmp.root, "press-$name")).ready()
            val b = block()
            r.bus.onSend = { if (it.value == 1) b() }
            assertEquals(TouchEvent.Accepted(tempUp, false, 0), r.touch())
            b.awaitEntered()
            r.change()
            r.sync()
            b.open()
            r.closed()
            assertEquals(name, listOf(press, release), r.bus.sent())
            r.tick(6_000)
            assertTrue(name, r.next() is TouchEvent.Finished)
            r.down()
        }
    }

    @Test fun `shutdown waits for what a press did, and the stop is remembered`() {
        val r = Rig().ready()
        r.value(15, 0)
        r.pressed()
        assertFalse(r.engine.shutdown())
        assertNull(r.state.section)
        assertTrue(r.state.connected)
        assertEquals(0, r.bus.count("stop"))
        assertEquals(r.refused(Refusal.LOCKED_OUT), r.touch())
        r.value(15, 1)
        assertFalse(r.engine.shutdown())
        assertEquals(StopReason.DEFROST, r.finish(6_000).stop)
        assertTrue(r.engine.shutdown())
        assertTrue("touch:temp_up SIGNAL 220 > ?, stop DEFROST" in r.steps())
        assertTrue(Rig(name = "b").ready().state.stopped)
    }

    @Test fun `a second engine on the journal throws until shutdown returned true`() {
        val r = Rig(QUICK_DOG).ready()
        val b = block()
        r.bus.onSend = { if (it.value == 1) b() }
        r.touch()
        b.awaitEntered()
        fun another() = Engine(FakeBus(), PressJournal(File(tmp.root, "press")), r.log, r.progress, clock)
        assertThrows(IllegalStateException::class.java) { another() }
        assertFalse(r.engine.shutdown())
        assertThrows(IllegalStateException::class.java) { another() }
        b.open()
        r.closed()
        r.finish()
        val stop = block()
        r.bus.onStop = { stop() }
        assertFalse(r.engine.shutdown()) // by now the sequencer has given the journal up
        assertThrows(IllegalStateException::class.java) { another() }
        stop.open()
        eventually("shut down") { r.engine.shutdown() }
        Rig(name = "b")
    }

    @Test fun `an engine that could not be built leaves the journal free`() {
        val journal = PressJournal(File(tmp.root, "press"))
        val seq = PressSequencer(FakeBus(), journal, { 1 }, { true }, CALM, { 0 }, {})
        val log = LogThread(EventLog(File(tmp.root, "log"), { Long.MAX_VALUE }), clock)
        val progress = Progress(File(tmp.root, "progress"))
        assertThrows(IllegalStateException::class.java) { Engine(FakeBus(), journal, log, progress, clock) }
        assertTrue(seq.shutdown())
        assertTrue(Engine(FakeBus(), journal, log, progress, clock).shutdown())
    }

    @Test fun `shutdown ends everything, in order`() {
        val r = Rig().ready()
        val engineThread = r.threads.first()
        var atStop: EngineState? = null
        var stopOn: Thread? = null
        var sequencerConnected: Any? = null
        r.bus.onStop = {
            atStop = r.state
            stopOn = Thread.currentThread()
            sequencerConnected = r.inSequencer("connected")
        }
        assertEquals(true, r.inSequencer("connected"))
        r.down()
        val s = checkNotNull(atStop)
        assertNull(s.section)
        assertTrue(s.connected) // the state hears of it after the bus has stopped
        assertEquals(false, sequencerConnected)
        assertFalse(r.state.connected)
        assertTrue(stopOn === engineThread)
        eventually("the thread ended") { !engineThread.isAlive }
        assertTrue(r.steps().any { it.startsWith("run:current END") })
        assertTrue(r.engine.shutdown())
        assertEquals(1, r.bus.count("stop"))
        r.engine.touch(tempUp) // nothing to run it on
        r.engine.touched()
        assertEquals(0, r.bus.sends.size)
    }

    @Test fun `a bus that does not stop makes shutdown false, and it goes on from there`() {
        val r = Rig().ready()
        val stop = block()
        r.bus.onStop = { stop() }
        assertFalse(r.engine.shutdown())
        assertFalse(r.engine.shutdown())
        assertTrue(r.state.connected)
        stop.open()
        eventually("shut down") { r.engine.shutdown() }
        assertEquals(1, r.bus.count("stop"))
        assertFalse(r.state.connected)
    }

    @Test fun `a bus whose stop throws is stopped once, and shutdown goes on`() {
        val r = Rig().ready()
        r.bus.onStop = { throw IllegalStateException() }
        r.down()
        assertEquals(1, r.bus.count("stop"))
        assertEquals(listOf("engine: IllegalStateException"), r.log.problems)
    }

    @Test fun `a progress that does not save makes shutdown false, with the car still connected`() {
        val r = Rig()
        val b = block()
        r.progressFile.hook = { b() }
        r.connect()
        b.awaitEntered()
        assertFalse(r.engine.shutdown())
        assertEquals(0, r.bus.count("stop"))
        assertTrue(r.state.connected)
        b.open()
        assertTrue(r.engine.shutdown())
        assertEquals(L, Progress(File(tmp.root, "progress")).originalId)
    }

    @Test fun `a disk that is stuck at shutdown does not keep an open press from its release`() {
        val disk = block()
        val r = Rig(onDisk = { disk() }).ready()
        disk.awaitEntered()
        val held = block()
        r.bus.onSend = { if (it.value == 1) held() else throw IOException() }
        assertEquals(TouchEvent.Accepted(tempUp, false, 0), r.touch())
        held.awaitEntered()
        held.open()
        eventually("gave up") { r.bus.sends.size > 5 && r.inSequencer("jobRunning") == false }
        r.finish()
        assertFalse(r.engine.shutdown())
        r.bus.disconnect()
        r.bus.onSend = {}
        r.connect()
        r.closed()
        assertEquals(release, r.bus.sent().last())
        disk.open()
        assertTrue(r.engine.shutdown())
        assertTrue(r.steps().any { "stays open" in it })
    }

    @Test fun `shutdown on the engine thread is refused`() {
        val r = Rig()
        var result: Boolean? = null
        r.connect()
        r.onValueHook = { r.onValueHook = {}; result = r.engine.shutdown() }
        r.value(27, 220)
        assertEquals(false, result)
        assertEquals(listOf("engine: shutdown on its own thread"), r.log.problems)
        r.value(27, 225)
        assertEquals(225, r.state.values[27])
    }

    @Test fun `shutdown is bounded and false when the engine thread is stuck, and nothing queued is lost`() {
        val r = Rig().ready()
        val b = r.busy()
        r.bus.value(28, 230)
        r.engine.step("s", StepKind.TAP, "queued")
        var result: Boolean? = null
        val t = thread(isDaemon = true) { result = r.engine.shutdown() }
        t.join(20_000)
        assertFalse("shutdown waited for the engine thread", t.isAlive)
        assertEquals(false, result)
        assertEquals(0, r.bus.count("stop"))
        b.open()
        assertTrue(r.engine.shutdown())
        assertEquals(1, r.bus.count("stop"))
        assertTrue("s TAP queued" in r.steps())
        assertEquals(1, r.events().count { "\"c\":28" in it })
    }

    @Test fun `an engine that was never started shuts down`() {
        val log = LogThread(EventLog(File(tmp.root, "log"), { Long.MAX_VALUE }), clock)
        val e = Engine(FakeBus(), PressJournal(File(tmp.root, "press")), log, Progress(File(tmp.root, "progress")), clock, CALM)
        assertTrue(e.shutdown())
    }

    // Rule 12: the disk

    @Test fun `a log whose disk blocks delays no release and no state change, and shutdown until it is back`() {
        val disk = block()
        val r = Rig(onDisk = { disk() })
        r.connect()
        r.section()
        disk.awaitEntered()
        r.value(27, 220)
        r.confirm()
        r.pressed()
        assertEquals(listOf(press, release), r.bus.sent())
        r.value(27, 225)
        assertEquals(225, r.state.values[27])
        assertEquals(225, r.finish().after)
        assertFalse(r.engine.shutdown())
        assertEquals(0, r.bus.count("stop"))
        disk.open()
        assertTrue(r.engine.shutdown())
        assertTrue("touch:temp_up SIGNAL 220 > 225, stop none" in r.steps())
        assertTrue("run:current END run:current" in r.steps())
    }

    // Found in review

    @Test fun `codes that may carry text or bytes never reach an observer`() {
        val r = Rig()
        r.connect()
        r.section()
        r.values.clear()
        for (code in listOf(115, 202, 1019, 1052, 207, 999, 1061, -1)) r.bus.event(7, code, 1, 2, 3)
        r.bus.on { onEvent(7, 1005, intArrayOf(1), null, arrayOf("text")) }
        r.value(206, 5)
        assertEquals(listOf(Triple(1005, null, 1), Triple(206, null, 5)), r.values.toList())
        assertEquals(mapOf(1000 to L, 1005 to 1, 206 to 5), r.state.values)
    }

    @Test fun `a connection and an id change write the snapshot again`() {
        val r = Rig()
        r.connect()
        r.section()
        r.value(27, 220)
        r.value(27, 220)
        r.bus.connect()
        r.value(27, 220)
        r.bus.id(H)
        r.value(27, 220)
        r.down()
        assertEquals(3, r.events().count { "\"c\":27" in it })
    }

    @Test fun `the raw tick takes effect only when its section has been saved`() {
        val r = Rig()
        r.connect(OTHER)
        r.section()
        r.settled()
        val b = block()
        r.progressFile.hook = { b() }
        r.engine.setFullRaw(true)
        b.awaitEntered()
        r.sync()
        repeat(3) { r.frame(0x21, 1) }
        r.sync()
        assertFalse(r.engine.filter.fullRaw)
        b.open()
        r.settled()
        assertTrue(r.engine.filter.fullRaw)
        r.frame(0x21, 2)
        r.down()
        val written = r.events().filter { "\"p\"" in it }.map { it.substringAfter("\"p\":\"").substringBefore('"') }
        assertEquals(listOf("02"), written)
    }

    @Test fun `a raw tick is forgotten if anything changed while it was saved`() {
        for ((name, change) in listOf<Pair<String, Rig.() -> Unit>>(
            "untick" to { engine.setFullRaw(false) },
            "end" to { engine.endSection() },
            "same section again" to { engine.endSection(); engine.startSection(SectionId.CURRENT) },
            "other section" to { engine.startSection(SectionId.AUDIO) },
            "id" to { bus.id(OTHER + 1) },
            "reconnect" to { bus.disconnect(); bus.connect(); bus.id(OTHER) },
        )) {
            val r = Rig(name = name, journalFile = File(tmp.root, "press-$name"))
            r.connect(OTHER)
            r.section()
            r.settled()
            val b = block()
            r.progressFile.hook = { b() }
            r.engine.setFullRaw(true)
            b.awaitEntered()
            r.change()
            r.sync()
            b.open()
            r.settled()
            assertFalse(name, r.engine.filter.fullRaw)
            r.down()
        }
    }

    @Test fun `ticked, unticked and ticked again is ticked, and a second untick works at once`() {
        val r = Rig()
        r.connect(OTHER)
        r.section()
        r.engine.setFullRaw(true)
        r.engine.setFullRaw(false)
        r.fullRaw(true)
        assertTrue(r.engine.filter.fullRaw)
        r.engine.setFullRaw(false)
        r.sync()
        assertFalse(r.engine.filter.fullRaw)
    }

    @Test fun `start can be called again if the bus threw`() {
        val bus = FakeBus()
        bus.onStart = { throw IllegalStateException() }
        val log = LogThread(EventLog(File(tmp.root, "log"), { Long.MAX_VALUE }), clock)
        val progress = Progress(File(tmp.root, "progress"))
        val e = Engine(bus, PressJournal(File(tmp.root, "press")), log, progress, clock, CALM, tickEveryMs = null)
        e.start()
        assertTrue(e.sync())
        assertEquals(listOf("engine: IllegalStateException"), log.problems)
        bus.onStart = {}
        e.start()
        e.start()
        assertTrue(e.sync())
        assertEquals(2, bus.count("start"))
        bus.connect()
        assertTrue(e.sync())
        assertTrue(e.state.connected)
        assertTrue(e.shutdown())
    }

    /** From now on the filter throws on everything that looks at its raw codes. */
    private fun Rig.poisonFilter() {
        sync()
        val bad = object : AbstractMap<Int, Any>() {
            override val entries: Set<Map.Entry<Int, Any>> get() = throw IllegalStateException("filter")
        }
        PrivacyFilter::class.java.getDeclaredField("sources").apply { isAccessible = true }.set(engine.filter, bad)
    }

    @Test fun `a filter that throws skips neither the gate, the sequencer, the watch nor the observers`() {
        val r = Rig().ready()
        r.value(15, 0)
        r.pressed()
        r.poisonFilter()
        r.value(15, 1)
        assertTrue(r.state.stopped)
        assertEquals(Triple(15, 0, 1), r.values.last())
        r.bus.id(H)
        r.sync()
        assertEquals(H, r.state.id)
        assertEquals(H, r.inSequencer("currentId"))
        assertEquals(H, r.state.values[1000])
        assertEquals(2, r.bus.registered.size)
        r.settled()
        assertEquals(listOf(L, H), r.progress.idsSeen(SectionId.CURRENT))
        r.bus.connect()
        r.sync()
        assertNull(r.state.id)
        assertNull(r.inSequencer("currentId"))
        assertTrue("engine: IllegalStateException" in r.log.problems)
    }

    @Test fun `a filter that throws keeps no section open`() {
        val r = Rig().ready()
        r.poisonFilter()
        r.engine.endSection()
        r.sync()
        assertNull(r.state.section)
        r.down()
        assertTrue(r.steps().any { it.startsWith("run:current END") })
    }

    @Test fun `a filter that could not be reset starts no section`() {
        val r = Rig()
        r.connect()
        r.poisonFilter()
        r.section()
        assertNull(r.state.section)
    }

    @Test fun `a log that throws skips neither the press events, the stop nor the register`() {
        val r = Rig()
        r.connect()
        r.section()
        r.value(27, 220)
        r.value(15, 0)
        r.confirm()
        clock.onWall = { if (Thread.currentThread().name == "survey-engine") throw IllegalStateException("log") }
        r.pressed()
        r.value(15, 1)
        assertTrue(r.state.stopped)
        r.bus.id(H)
        r.sync()
        assertEquals(2, r.bus.registered.size)
        assertEquals(StopReason.DEFROST, r.finish().stop)
        r.section(SectionId.added(1))
        assertEquals(SectionId.added(1), r.state.section)
        assertEquals(2, r.bus.count("registerAll"))
        r.settled()
        assertEquals(listOf(H), r.progress.idsSeen(SectionId.added(1)))
        r.engine.endSection()
        r.sync()
        assertNull(r.state.section)
    }

    @Test fun `events from several bus threads each keep their order, on the one engine thread`() {
        val r = Rig()
        r.connect()
        r.values.clear()
        val listener = r.bus.listener()
        val barrier = CyclicBarrier(4)
        val senders = (20..23).map { code ->
            thread(isDaemon = true) {
                barrier.await()
                for (v in 1..200) listener.onEvent(7, code, intArrayOf(v), null, null)
            }
        }
        senders.forEach { it.join(10_000) }
        r.sync()
        for (code in 20..23) {
            assertEquals((1..200).toList(), r.values.filter { it.first == code }.map { it.third })
            assertEquals(200, r.state.values[code])
        }
        assertEquals(1, r.threads.distinct().size)
    }

    // What the filter masks

    private fun Rig.long(code: Int, first: Int, size: Int = 5) { bus.event(7, code, *(intArrayOf(first) + IntArray(size - 1) { first })); sync() }
    private fun Rig.short(code: Int, first: Int) { bus.event(7, code, first, first, first, first); sync() }

    @Test fun `of a value that the filter masks only that it changed is given on`() {
        for ((id, code, masks) in listOf(
            Triple(OTHER, 50, true), Triple(OTHER, 1010, true), Triple(L, 1010, true), Triple(H, 1010, true), Triple(25, 1010, true),
            Triple(L, 50, false), Triple(H, 50, false), Triple(25, 50, false),
        )) {
            val at = "$id $code"
            val r = Rig(name = at, journalFile = File(tmp.root, "press-$at"))
            r.connect(id)
            r.section()
            r.values.clear()
            r.long(code, 111)
            r.long(code, 222)
            assertEquals(at, if (masks) emptyList<Triple<Int, Int?, Int>>() else listOf(Triple(code, null, 111), Triple(code, 111, 222)), r.values)
            assertEquals(at, if (masks) listOf(code, code) else emptyList<Int>(), r.masked)
            assertEquals(at, if (masks) null else 222, r.state.values[code])
            r.long(code, 222)
            assertEquals("$at: nothing new", if (masks) 2 else 0, r.masked.size)
            assertTrue(at, r.states.none { if (masks) 111 in it.values.values || 222 in it.values.values else false })
            r.values.clear(); r.masked.clear()
            r.short(51.takeIf { code < 1000 } ?: 1011, 333)
            r.short(51.takeIf { code < 1000 } ?: 1011, 444)
            assertEquals("$at: a short one", listOf(null to 333, 333 to 444), r.values.map { it.second to it.third })
            assertEquals(at, emptyList<Int>(), r.masked)
            r.down()
            assertEquals(at, masks, "111" !in r.file("events.jsonl").replace(Regex("\"[tw]\":[0-9]+"), ""))
        }
    }

    @Test fun `a masked value is not what another one was before`() {
        val r = Rig()
        r.connect(OTHER)
        r.section()
        r.values.clear()
        r.short(50, 1); r.long(50, 2); r.short(50, 3); r.long(50, 4); r.short(50, 5)
        assertEquals(listOf(Triple(50, null, 1), Triple(50, null, 3), Triple(50, null, 5)), r.values)
        assertEquals(listOf(50, 50), r.masked)
        assertEquals(5, r.state.values[50])
        r.long(50, 5)
        assertNull(r.state.values[50])
        assertEquals("as with any other, what is compared is the first", listOf(50, 50), r.masked)
    }

    @Test fun `what was masked is forgotten with the connection and the id`() {
        val r = Rig()
        r.connect(OTHER)
        r.long(50, 7); r.long(50, 7)
        assertEquals(1, r.masked.size)
        r.bus.id(OTHER + 1); r.sync()
        r.long(50, 7)
        assertEquals(2, r.masked.size)
        r.bus.disconnect(); r.connect(OTHER + 1)
        r.long(50, 7)
        assertEquals(3, r.masked.size)
        r.bus.disconnect(); r.connect(null)
        r.long(50, 7)
        assertEquals("until the id is reported it is judged as unknown", 4, r.masked.size)
    }

    @Test fun `what the touch tests look at is never masked at their ids, however long it is`() {
        for (id in listOf(L, H)) {
            val r = Rig(name = "t$id", journalFile = File(tmp.root, "press-t$id"))
            r.connect(id)
            r.section()
            r.long(27, 220); r.long(15, 0)
            r.confirm()
            r.pressed()
            r.long(27, 225); r.long(15, 1)
            assertTrue(r.state.stopped)
            val result = r.finish()
            assertEquals(220, result.before); assertEquals(225, result.after); assertEquals(StopReason.DEFROST, result.stop)
            assertEquals(emptyList<Int>(), r.masked)
            r.down()
        }
    }

    @Test fun `a long speed still vetoes`() {
        val r = Rig().ready()
        r.long(1031, 30)
        assertEquals(listOf(1031), r.masked)
        assertEquals(r.refused(Refusal.MOVING), r.touch())
    }

    private companion object {
        const val L = 1507707
        const val H = 1573243
        const val OTHER = 2687350
        const val THIRTY_MIN = 30 * 60_000L
        val QUICK_DOG = Timings(releaseAfterMs = 10, watchdogMs = 50, retryEveryMs = 5, retryForMs = 100, recoverWithinMs = 200)

        /** The same with a watchdog that a slow machine cannot set off. */
        val CALM = QUICK_DOG.copy(watchdogMs = 20_000)
    }
}
