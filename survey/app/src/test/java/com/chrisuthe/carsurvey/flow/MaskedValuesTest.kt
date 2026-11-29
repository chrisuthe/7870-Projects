package com.chrisuthe.carsurvey.flow

import com.chrisuthe.carsurvey.StartOutcome
import com.chrisuthe.carsurvey.core.AnswerKeys
import com.chrisuthe.carsurvey.core.Bus
import com.chrisuthe.carsurvey.core.BusListener
import com.chrisuthe.carsurvey.core.Clock
import com.chrisuthe.carsurvey.core.Confirm
import com.chrisuthe.carsurvey.core.DeviceParts
import com.chrisuthe.carsurvey.core.Engine
import com.chrisuthe.carsurvey.core.EngineObserver
import com.chrisuthe.carsurvey.core.EngineState
import com.chrisuthe.carsurvey.core.EventLog
import com.chrisuthe.carsurvey.core.GatedCommand
import com.chrisuthe.carsurvey.core.LogThread
import com.chrisuthe.carsurvey.core.PressJournal
import com.chrisuthe.carsurvey.core.SectionId
import com.chrisuthe.carsurvey.core.Step
import com.chrisuthe.carsurvey.core.StepKind
import com.chrisuthe.carsurvey.core.Tap
import com.chrisuthe.carsurvey.core.TouchEvent
import com.chrisuthe.carsurvey.core.TouchTest
import com.chrisuthe.carsurvey.core.Trouble
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.rules.TemporaryFolder
import org.junit.rules.Timeout
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.Executor
import java.util.concurrent.TimeUnit
import java.util.zip.ZipFile

/** What the filter masks, from the car through the engine, the steps and the export into the file that the tester sends. */
class MaskedValuesTest {
    private val tmp = TemporaryFolder()
    @get:Rule val rules: RuleChain = RuleChain.outerRule(tmp).around(Timeout.seconds(60))

    /** Of a step alone. */
    private fun watched(busy: Set<Int> = emptySet(), what: StepRun.() -> Unit): StepRun {
        val s = StepRun(Step.PhysicalButton("ac"), busy) { kind, text -> if (kind == StepKind.SIGNAL) said += text }
        s.begin(0)
        s.go(0, 1)
        s.what()
        s.tick(5_000, steady = true)
        return s
    }

    private val said = ArrayList<String>()

    @Test fun `a step says that it changed, and no more`() {
        val s = watched { onValue(21, 3, 4, 100); onMasked(1234, 200); onMasked(1234, 300); onMasked(50, 400) }
        assertEquals("21:3>4 50:masked 1234:masked", s.answers[AnswerKeys.CHANGED])
        assertEquals(listOf("changed=21:3>4 50:masked 1234:masked"), said)
        assertEquals(listOf("Signal 21: 3 -> 4", "Signal 50: changed", "Signal 1234: changed"), s.seen!!.shown())
        assertEquals(listOf("Signal 21: 3 -> 4", "Signal 50: changed", "Signal 1234: changed"), Words.saved(s.answers))
    }

    @Test fun `one that was masked before the watch, and comes short in it, says so`() {
        val s = watched { onUnmasked(50, 4, 100); onValue(21, null, 3, 100) }
        assertEquals("21:->3 50:masked>4", s.answers[AnswerKeys.CHANGED])
        assertEquals(listOf("changed=21:->3 50:masked>4"), said)
        assertEquals(listOf("Signal 21: none -> 3", "Signal 50: masked -> 4"), s.seen!!.shown())
        assertEquals(s.seen!!.shown(), Words.saved(s.answers))
        assertEquals("50:masked>4>6", watched { onUnmasked(50, 4, 100); onValue(50, 4, 6, 200) }.answers[AnswerKeys.CHANGED])
        assertEquals("50:masked", watched { onUnmasked(50, 4, 100); onMasked(50, 200) }.answers[AnswerKeys.CHANGED])
        assertEquals("only in the watch", "none", watched { onUnmasked(50, 4, 5_001) }.answers[AnswerKeys.CHANGED])
        assertEquals("a busy one stays one", "50:masked>4", watched(setOf(50)) { onUnmasked(50, 4, 100) }.answers[StepRun.BUSY])
    }

    @Test fun `one that was masked once in a watch has no values in it`() {
        for (what in listOf<StepRun.() -> Unit>(
            { onValue(50, 1, 2, 100); onMasked(50, 200) }, { onMasked(50, 100); onValue(50, 1, 2, 200) },
            { onValue(50, 1, 2, 100); onMasked(50, 150); onValue(50, null, 1, 200) },
        )) assertEquals("50:masked", watched(what = what).answers[AnswerKeys.CHANGED])
    }

    @Test fun `it is a busy one if it was in the snapshot, and counts there`() {
        val s = watched(setOf(50)) { onMasked(50, 100); onMasked(51, 100) }
        assertEquals("51:masked", s.answers[AnswerKeys.CHANGED]); assertEquals("50:masked", s.answers[StepRun.BUSY])
        val snapshot = StepRun(Step.Snapshot, emptySet()) { _, _ -> }
        snapshot.begin(0)
        snapshot.tick(0, steady = true, currentId = 1)
        repeat(6) { snapshot.onMasked(50, 10_000L + it) }
        snapshot.tick(20_000, steady = true)
        assertEquals("50", snapshot.answers[StepRun.BUSY])
    }

    @Test fun `only what comes in the watch counts`() {
        assertEquals("none", watched { onMasked(50, -1); onMasked(50, 5_001) }.answers[AnswerKeys.CHANGED])
    }

    /** A car with a real engine, a real log and a real flow. */
    private inner class Rig(private val id: Int) {
        private val dir = File(tmp.root, "survey").apply { mkdirs() }
        private var now = 1_000_000L
        private val news = ConcurrentLinkedQueue<News>()
        private val clock = object : Clock {
            override fun elapsedMs() = now
            override fun wallMs() = 1_790_000_000_000 + now
            override fun bootCount() = 1
        }
        private var listener: BusListener? = null
        private val bus = object : Bus {
            override fun start(listener: BusListener) { this@Rig.listener = listener }
            override fun register(module7Codes: List<Int>) = Unit
            override fun registerAll() = Unit
            override fun stop() = Unit
            override fun send(command: GatedCommand) = Unit
        }
        private val store = ProgressStore(dir, Executor { it.run() }).also { it.load(); it.setProfile(Flow.OTHER_CAR) }
        private val log = LogThread(EventLog(dir, { Long.MAX_VALUE }), clock)
        private val engine = Engine(bus, PressJournal(File(dir, "press")), log, store.await(), clock)
        private val car = object : Car {
            override val state: EngineState get() = engine.state
            override val trouble = emptySet<Trouble>()
            override val logProblems = emptyList<String>()
            override fun start(section: SectionId, onOutcome: (StartOutcome) -> Unit) {
                engine.startSection(section)
                eventually("started") { engine.state.section == section }
                onOutcome(StartOutcome.STARTED)
            }
            override fun cancelStart() = Unit
            override fun end() { engine.endSection(); eventually("ended") { engine.state.section == null } }
            override fun step(stepId: String, kind: StepKind, text: String) = engine.step(stepId, kind, text)
            override fun fullRaw(on: Boolean) = engine.setFullRaw(on)
            override fun touched() = engine.touched()
            override fun powerCycled() = Unit
            override fun confirm(items: Set<Confirm>, tap: Tap) = Unit
            override fun speed(mps: Float, accuracyM: Float?) = Unit
            override fun sendPress(test: TouchTest, tap: Tap) = Unit
            override fun sendUndo(test: TouchTest, tap: Tap) = Unit
            override fun keepStopped(section: SectionId) = Unit
        }
        private val permissions = object : Permissions {
            override val notifications = false
            override val location = false
        }
        private val device = Device(FlowRig.FakeGps(), FlowRig.FakeSpeaker(), FlowRig.FakeUsage(), FlowRig.FakeExports())
        val flow = Flow(car, store, permissions, device) { now }

        fun later(ms: Long) {
            now += ms
            while (true) flow.update(listOf(news.poll() ?: break))
            flow.update()
        }

        private var marker = 0

        /** Told, and everything that the engine says to it has been heard. */
        fun car(code: Int, vararg ints: Int) {
            listener!!.onEvent(7, code, ints, null, null)
            val end = ++marker
            listener!!.onEvent(7, 200, intArrayOf(end), null, null)
            eventually("heard") { engine.state.values[200] == end }
            eventually("told") { news.any { it is News.Value && it.code == 200 && it.after == end } }
            later(1)
        }

        fun begin(raw: Boolean) {
            engine.addObserver(object : EngineObserver {
                override fun onState(s: EngineState) = Unit
                override fun onValue(code: Int, before: Int?, after: Int) { news += News.Value(code, before, after, now) }
                override fun onMasked(code: Int) { news += News.Masked(code, now) }
                override fun onTouch(e: TouchEvent) = Unit
                override fun onIdle() = Unit
            })
            engine.start()
            eventually("bus") { listener != null }
            listener!!.onConnected()
            listener!!.onEvent(7, 1000, intArrayOf(id), null, null)
            eventually("id") { engine.state.id == id }
            flow.isHeadUnit = true
            flow.shown(true)
            later(0); later(Flow.STEADY_MS)
            flow.open(SectionId.CURRENT); flow.proceed()
            if (flow.place is Place.Raw) {
                if (raw) { flow.tickRaw(id); eventually("raw") { engine.state.fullRaw } }
                later(0)
                flow.rawDone()
            }
            later(Flow.STEADY_MS)
            assertEquals("snapshot", (flow.place as Place.AtStep).step.id)
        }

        fun zip(): Map<String, String> {
            flow.home()
            assertTrue(log.drained(10_000))
            val out = File(tmp.root, "out").apply { mkdirs() }
            val reading = DeviceReading(DeviceParts().apply { part("build") { mapOf("MODEL" to "X") } }, emptyList(), "b", "d")
            val unit = object : ExportUnit {
                override fun device(stopped: () -> Boolean) = reading
                override val idNow: Int? get() = engine.state.id
                override val problems get() = log.problems
                override val toldProblems = emptySet<String>()
                override fun problem(text: String) = throw AssertionError(text)
                override fun second(name: String): ExportUnit.Second? = null
                override fun flushLog(timeoutMs: Long) = log.drained(timeoutMs)
                override val wallMs = 1_795_961_159_000
                override val freeBytes = Long.MAX_VALUE
                override fun target(name: String): Target = FileTarget(out, name) { it }
                override fun removeLeftovers() = Unit
                override fun vendorFiles(name: String) = emptyList<File>()
                override fun input(uri: String): InputStream = throw AssertionError()
                override fun output(uri: String): OutputStream = throw AssertionError()
                override fun length(uri: String): Long? = null
                override fun delete(uri: String) = Unit
                override val sharesRemembered = false
            }
            File(dir, "usage.jsonl").writeText("{\"boot\":0,\"uptime\":0,\"read\":0,\"access\":false,\"events\":0,\"cut\":false,\"allNames\":false}\n")
            File(dir, "crash.txt").writeText("crash: version 0\n")
            val job = ExportJob(unit, store, dir, LastExport(dir))
            val done = job.save(assertedList(job), emptySet(), Work()) as SaveResult.Done
            return ZipFile(File(out, done.main.name)).use { z ->
                z.entries().toList().associate { it.name to z.getInputStream(it).readBytes().toString(Charsets.UTF_8) }
            }.also { assertTrue(engine.shutdown()) }
        }

        private fun assertedList(job: ExportJob): Contents = job.list(Work()).also { assertNotNull(it) }!!
    }

    private fun eventually(what: String, condition: () -> Boolean) {
        val until = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
        while (!condition()) {
            check(System.nanoTime() < until) { "never: $what" }
            Thread.sleep(1)
        }
    }

    /** Six digits, and none that a time or an id has. */
    private val secret = 777_001

    @Test fun `no value of a masked array is in any of the six files, and the others are`() {
        data class Case(val id: Int, val code: Int, val size: Int, val masked: Boolean, val raw: Boolean = false)
        for (c in listOf(
            Case(2687350, 50, 6, true), Case(2687350, 50, 6, true, raw = true), Case(2687350, 1010, 6, true), Case(2687350, 50, 4, false), Case(2687350, 1010, 4, false),
            Case(1507707, 50, 6, false), Case(1507707, 1010, 6, true), Case(1507707, 50, 4, false), Case(1507707, 1010, 4, false),
            Case(25, 1010, 6, true), Case(25, 50, 6, false),
        )) {
            tmp.root.listFiles()!!.forEach { it.deleteRecursively() }
            val r = Rig(c.id)
            r.begin(c.raw)
            fun array(first: Int) = IntArray(c.size) { first + 10 * it }
            repeat(7) { r.car(c.code, *array(secret + it)) } // In the snapshot.
            r.later(20_000)
            assertEquals("$c", "button:ac", (r.flow.place as Place.AtStep).step.id)
            r.flow.go()
            r.car(c.code, *array(secret + 8)); r.car(c.code, *array(secret + 9))
            r.later(5_000)
            r.flow.answer("YES")
            r.flow.skip() // recirc
            r.flow.go()
            r.later(5_000)
            val shown = r.flow.step?.seen?.shown().orEmpty()
            val z = r.zip()
            assertEquals("$c", setOf("report.txt", "device.json", "steps.jsonl", "events.jsonl", "usage.jsonl", "crash.txt"), z.keys)
            val hits = z.filterValues { "7770" in it }.keys
            if (c.masked) {
                assertEquals("$c", emptySet<String>(), hits)
                assertTrue("$c", "${c.size} ints masked" in z.getValue("events.jsonl"))
                assertTrue("$c", "${c.code}:masked" in z.getValue("report.txt") && "${c.code}:masked" in z.getValue("steps.jsonl"))
            } else {
                assertTrue("$c: $hits", "events.jsonl" in hits && "report.txt" in hits)
                assertFalse("$c", "${c.code}:masked" in z.values.joinToString())
            }
            assertTrue("$c", shown.none { "7770" in it })
        }
    }

    @Test fun `what is not busy stands in steps and report as changed, without its value`() {
        for (id in listOf(2687350, 1507707)) {
            tmp.root.listFiles()!!.forEach { it.deleteRecursively() }
            val r = Rig(id)
            r.begin(raw = false)
            r.later(20_000)
            r.flow.go()
            r.car(1010, *IntArray(6) { secret }); r.car(30, 5, 5); r.car(1010, *IntArray(6) { secret + 1 })
            r.later(5_000)
            val shown = r.flow.step!!.seen!!.shown()
            assertTrue("$shown", "Signal 1010: changed" in shown && "Signal 30: none -> 5" in shown)
            r.flow.answer("YES")
            val z = r.zip()
            assertTrue(z.getValue("steps.jsonl"), z.getValue("steps.jsonl").lines().any { "button:ac" in it && "changed=30:->5" in it && "1010:masked" in it })
            assertTrue(z.getValue("report.txt"), "1010:masked" in z.getValue("report.txt"))
            for ((name, text) in z) assertFalse("$name at $id", "7770" in text)
        }
    }
}
