package com.chrisuthe.carsurvey.core

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
import kotlin.concurrent.thread

class LogThreadTest {
    private val tmp = TemporaryFolder()

    /** Each test runs on a thread of its own, so that a deadlock fails it instead of hanging the build. */
    @get:Rule val rules: RuleChain = RuleChain.outerRule(tmp).around(Timeout.seconds(30))

    private val clock = HandClock()
    private val dir by lazy { File(tmp.root, "log") }
    private val disk = Block()
    private val diskThreads = CopyOnWriteArrayList<Thread>()
    private var made: LogThread? = null

    @After fun tearDown() {
        disk.open()
        made?.close(5_000)
    }

    private fun log(capacity: Int = 20_000, onOpen: () -> Unit = {}): LogThread {
        val free = { diskThreads += Thread.currentThread(); Long.MAX_VALUE }
        val events = EventLog(dir, free, 1L shl 40, 0L) { f ->
            diskThreads += Thread.currentThread()
            onOpen()
            FileOutputStream(f, true)
        }
        return LogThread(events, clock, capacity).also { made = it }
    }

    /** A log whose thread is stuck in the disk with one step, and nothing queued behind it. */
    private fun stuck(capacity: Int): LogThread {
        val l = log(capacity) { disk() }
        l.step("first", StepKind.TAP, "")
        disk.awaitEntered()
        return l
    }

    private fun value(code: Int = 10, v: Int = 1) =
        Record.Value(7, code, intArrayOf(v), null, null, null, clock.elapsedMs())

    private fun raw() = Record.RawFrame(1019, 0x21, 1, intArrayOf(5), true, clock.elapsedMs())
    private fun summary() = Record.RawSummary(emptyMap())
    private fun lines(name: String) = File(dir, name).let { if (it.exists()) it.readLines() else emptyList() }
    private fun stepLines() = lines("steps.jsonl").count { "\"step\":\"problem\"" !in it }
    private fun tooSlow(n: Int, what: String) = "dropped $n $what: storage too slow"

    @Test fun `one daemon thread makes every disk call`() {
        val l = log()
        l.event(value())
        l.event(raw())
        l.step("s", StepKind.TAP, "x")
        l.flush()
        assertTrue(l.close(5_000))
        val t = diskThreads.distinct().single()
        assertTrue(t !== Thread.currentThread())
        assertEquals("survey-log", t.name)
        assertTrue(t.isDaemon)
    }

    @Test fun `lines keep their order and the time they were given at`() {
        val l = stuck(100)
        val t0 = clock.elapsedMs()
        l.step("a", StepKind.TAP, "")
        l.event(summary())
        clock.advance(700)
        clock.wall += 700
        l.step("b", StepKind.TAP, "")
        clock.advance(9_000)
        disk.open()
        assertTrue(l.close(5_000))
        val steps = lines("steps.jsonl")
        assertEquals(listOf("first", "a", "b"), steps.map { it.substringAfter("\"step\":\"").substringBefore('"') })
        assertTrue(steps[1], steps[1].startsWith("{\"t\":$t0,\"w\":${clock.wall - 700},"))
        assertTrue(steps[2], steps[2].startsWith("{\"t\":${t0 + 700},\"w\":${clock.wall},"))
        assertTrue(lines("events.jsonl").single().startsWith("{\"t\":$t0,"))
    }

    @Test fun `newSection takes its place in the order`() {
        val l = log()
        l.event(value())
        l.event(value())
        l.newSection()
        l.event(value())
        assertTrue(l.close(5_000))
        assertEquals(2, lines("events.jsonl").size)
    }

    /** Open, but nothing can be written to it, as on a full disk. */
    private class Full(file: File, private val full: () -> Boolean) : FileOutputStream(file, true) {
        override fun write(b: ByteArray, off: Int, len: Int) {
            if (full()) throw IOException("no space")
            super.write(b, off, len)
        }
    }

    private val freeThreads = CopyOnWriteArrayList<Thread>()
    @Volatile private var full = false
    @Volatile private var free = Long.MAX_VALUE

    private fun fullable(cap: Long = 1L shl 40, min: Long = 0L): LogThread {
        val events = EventLog(dir, { freeThreads += Thread.currentThread(); free }, cap, min) { Full(it) { full } }
        return LogThread(events, clock).also { made = it }
    }

    private fun LogThread.settle() { assertTrue(drained(5_000)) }

    @Test fun `trouble is there while a step or a value cannot be written, and gone once it can`() {
        var n = 0
        for (write in listOf<LogThread.() -> Unit>({ step("s", StepKind.TAP, "") }, { event(value(v = n++)) })) {
            val l = fullable()
            assertEquals(emptySet<Trouble>(), l.trouble)
            l.write(); l.settle()
            assertEquals(emptySet<Trouble>(), l.trouble)
            full = true
            l.write(); l.settle()
            assertEquals(setOf(Trouble.NOT_WRITTEN), l.trouble)
            clock.advance(60_000)
            assertEquals("nothing was written since", setOf(Trouble.NOT_WRITTEN), l.trouble)
            l.settle() // opened again or not, nothing reached the disk
            assertEquals(setOf(Trouble.NOT_WRITTEN), l.trouble)
            l.write(); l.settle()
            assertEquals("still full, though it can be opened", setOf(Trouble.NOT_WRITTEN), l.trouble)
            clock.advance(1_000)
            full = false
            l.write(); l.settle()
            assertEquals(emptySet<Trouble>(), l.trouble)
            full = true
            clock.advance(1_000)
            l.write(); l.settle()
            assertEquals("a second time", setOf(Trouble.NOT_WRITTEN), l.trouble)
            full = false
            clock.advance(1_000)
            l.write(); l.settle()
            assertTrue(l.close(5_000))
        }
    }

    @Test fun `one file that fails is trouble, though the other is written`() {
        val events = EventLog(dir, { Long.MAX_VALUE }, 1L shl 40, 0L) { f -> Full(f) { f.name == "events.jsonl" } }
        val l = LogThread(events, clock).also { made = it }
        l.event(value()); l.settle()
        l.step("s", StepKind.TAP, ""); l.settle()
        assertEquals(setOf(Trouble.NOT_WRITTEN), l.trouble)
    }

    @Test fun `dropped values and steps are trouble for 10 s`() {
        val l = stuck(2)
        repeat(3) { l.event(value(v = it)) }
        assertEquals(setOf(Trouble.NOT_WRITTEN), l.trouble)
        clock.advance(9_999)
        assertEquals(setOf(Trouble.NOT_WRITTEN), l.trouble)
        clock.advance(1)
        assertEquals(emptySet<Trouble>(), l.trouble)
        repeat(3_000) { l.step("s", StepKind.TAP, "") }
        assertEquals(setOf(Trouble.NOT_WRITTEN), l.trouble)
    }

    @Test fun `dropped raw frames are lost details for 10 s`() {
        val l = stuck(5)
        repeat(5) { l.event(raw()) }
        assertEquals(setOf(Trouble.DETAILS_LOST), l.trouble)
        clock.advance(10_000)
        assertEquals(emptySet<Trouble>(), l.trouble)
    }

    @Test fun `raw frames that the limits stop are lost details, as long as they are`() {
        val l = fullable(min = 100)
        l.event(raw()); l.settle()
        assertEquals(emptySet<Trouble>(), l.trouble)
        free = 99
        clock.advance(1_000)
        l.event(raw()); l.settle()
        assertEquals(setOf(Trouble.DETAILS_LOST), l.trouble)
        clock.advance(60_000)
        assertEquals(setOf(Trouble.DETAILS_LOST), l.trouble)
        free = 100
        l.event(raw()); l.settle()
        assertEquals(emptySet<Trouble>(), l.trouble)
        assertTrue(l.close(5_000))
        val m = fullable(cap = 1)
        repeat(2) { m.event(raw()) }
        m.settle()
        clock.advance(60_000)
        assertEquals(setOf(Trouble.DETAILS_LOST), m.trouble)
    }

    @Test fun `low storage goes away without a new raw frame`() {
        val l = fullable(min = 100)
        free = 99
        l.event(raw()); l.settle()
        assertEquals(setOf(Trouble.DETAILS_LOST), l.trouble)
        free = 100
        clock.advance(1_000)
        eventually("looked again, with nothing given") { l.trouble.isEmpty() }
        assertEquals(setOf("survey-log"), freeThreads.map { it.name }.toSet())
    }

    @Test fun `low storage goes away with a flush`() {
        val l = fullable(min = 100)
        free = 99
        l.event(raw()); l.settle()
        free = 100
        clock.advance(1_000)
        l.step("s", StepKind.TAP, ""); l.settle()
        assertEquals(emptySet<Trouble>(), l.trouble)
    }

    @Test fun `and not while it is still low, nor is it asked all the time`() {
        val l = fullable(min = 100)
        free = 99
        l.event(raw()); l.settle()
        val asked = freeThreads.size
        repeat(5) { l.settle() }
        assertEquals("within the same second", asked, freeThreads.size)
        clock.advance(1_000)
        l.settle()
        assertEquals(setOf(Trouble.DETAILS_LOST), l.trouble)
        assertEquals(asked + 1, freeThreads.size)
    }

    @Test fun `with a backlog the free space is not asked for every frame`() {
        val gate = Block()
        free = 99
        val events = EventLog(dir, { gate(); freeThreads += Thread.currentThread(); free }, 1L shl 40, 100) { FileOutputStream(it, true) }
        val l = LogThread(events, clock).also { made = it }
        l.event(raw())
        gate.awaitEntered()
        repeat(200) { l.event(raw()) }
        clock.advance(60_000) // they are from a minute ago when they are written
        gate.open()
        l.settle()
        assertTrue("asked ${freeThreads.size} times", freeThreads.size <= 3)
    }

    @Test fun `trouble is told without waiting for a stuck disk`() {
        val l = stuck(100)
        val done = thread(isDaemon = true) { l.trouble }
        done.join(5_000)
        assertFalse("a caller waited for the disk", done.isAlive)
    }

    @Test fun `no call waits for a stuck disk`() {
        val l = stuck(100)
        val done = thread(isDaemon = true) {
            l.event(value()); l.event(raw()); l.step("s", StepKind.TAP, ""); l.newSection(); l.flush()
            l.problem("p"); l.problems
        }
        done.join(5_000)
        assertFalse("a caller waited for the disk", done.isAlive)
    }

    @Test fun `raw frames are dropped first, then values, and steps last of all`() {
        val l = stuck(10)
        repeat(7) { l.event(value(code = it)) }
        l.event(raw()) // the 8th is the last one under 80%
        l.event(raw())
        assertEquals(listOf(tooSlow(1, "raw frames")), l.problems)
        l.event(value(code = 8))
        l.event(value(code = 9)) // full
        l.event(value(code = 11))
        l.event(raw())
        assertEquals(setOf(tooSlow(2, "raw frames"), tooSlow(1, "values")), l.problems.toSet())
        repeat(2_000) { l.step("s$it", StepKind.TAP, "") }
        assertEquals(2, l.problems.size)
        l.step("too many", StepKind.TAP, "")
        assertEquals(
            setOf(tooSlow(2, "raw frames"), tooSlow(1, "values"), tooSlow(1, "steps")),
            l.problems.toSet(),
        )
        disk.open()
        assertTrue(l.close(5_000))
        assertEquals(10, lines("events.jsonl").size)
        assertEquals(1, lines("events.jsonl").count { "\"raw\"" in it })
        assertEquals(2_001, stepLines())
        assertFalse(lines("steps.jsonl").any { "too many" in it })
    }

    @Test fun `a summary is never dropped`() {
        val l = stuck(2)
        repeat(2) { l.event(value(code = it)) }
        l.event(summary())
        repeat(2_010) { l.step("s", StepKind.TAP, "") }
        l.event(summary())
        assertEquals(setOf(tooSlow(11, "steps")), l.problems.toSet())
        disk.open()
        assertTrue(l.close(5_000))
        assertEquals(2, lines("events.jsonl").count { "\"sum\"" in it })
    }

    @Test fun `a new section is never dropped`() {
        val l = stuck(2)
        l.event(value())
        l.event(value(code = 11))
        repeat(2_001) { l.step("s", StepKind.TAP, "") }
        assertEquals(listOf(tooSlow(1, "steps")), l.problems)
        l.newSection()
        disk.open()
        eventually("drained") { stepLines() == 2_001 }
        l.event(value())
        assertTrue(l.close(5_000))
        assertEquals(3, lines("events.jsonl").size)
    }

    @Test fun `what is new is flushed when 1500 ms have passed, and not before`() {
        val l = log()
        l.event(value())
        clock.advance(1_499)
        l.step("seen", StepKind.TAP, "")
        eventually("the step is written") { lines("steps.jsonl").size == 1 }
        assertEquals(emptyList<String>(), lines("events.jsonl"))
        clock.advance(1_500)
        eventually("flushed") { lines("events.jsonl").size == 1 }
        l.event(value(v = 2))
        l.step("seen", StepKind.TAP, "")
        eventually("the step is written") { lines("steps.jsonl").size == 2 }
        assertEquals(1, lines("events.jsonl").size)
        clock.advance(1_500)
        eventually("flushed again") { lines("events.jsonl").size == 2 }
    }

    @Test fun `flush does not wait for the interval`() {
        val l = log()
        l.event(value())
        l.flush()
        eventually("flushed") { lines("events.jsonl").size == 1 }
    }

    @Test fun `close takes nothing more`() {
        val l = log()
        l.step("a", StepKind.TAP, "")
        assertTrue(l.close(5_000))
        l.step("b", StepKind.TAP, "")
        l.event(value())
        assertTrue(l.close(5_000))
        assertEquals(1, lines("steps.jsonl").size)
        assertEquals(0, lines("events.jsonl").size)
    }

    @Test fun `close gives up on a stuck disk, and what was queued is still written when it comes back`() {
        val l = stuck(100)
        l.step("later", StepKind.TAP, "")
        assertFalse(l.close(50))
        disk.open()
        eventually("drained") { lines("steps.jsonl").size == 2 }
        assertTrue(l.close(5_000))
    }

    @Test fun `drained on a closing log waits for the close`() {
        val l = stuck(100)
        l.step("later", StepKind.TAP, "")
        assertFalse(l.close(50))
        assertFalse(l.drained(50))
        disk.open()
        assertTrue(l.drained(5_000))
        assertEquals(2, lines("steps.jsonl").size)
        assertTrue(l.close(0) || l.close(5_000))
        assertTrue(l.drained(5_000))
    }

    @Test fun `an interrupted close still drains`() {
        val l = stuck(100)
        l.step("later", StepKind.TAP, "")
        var result: Boolean? = null
        var flag = false
        val t = thread(isDaemon = true) { result = l.close(60_000); flag = Thread.currentThread().isInterrupted }
        eventually("waiting") { t.state == Thread.State.TIMED_WAITING }
        t.interrupt()
        disk.open()
        t.join(5_000)
        assertEquals(true, result)
        assertTrue(flag)
        assertEquals(2, lines("steps.jsonl").size)
    }

    // --- problems as lines ------------------------------------------------------------------------

    private val told: MutableSet<String> = java.util.Collections.synchronizedSet(LinkedHashSet())

    private fun telling(capacity: Int = 20_000, onOpen: (File) -> Unit = {}): LogThread {
        val events = EventLog(dir, { free }, 1L shl 40, 0L) { f -> onOpen(f); Full(f) { full } }
        return LogThread(events, clock, capacity, told).also { made = it }
    }

    /** What is found when something is written is told of behind it. */
    private fun LogThread.told() = repeat(2) { settle() }

    /** What is written of problems, as "t text". */
    private fun problemLines() = lines("steps.jsonl").filter { "\"step\":\"problem\"" in it }.map { l ->
        assertTrue(l, "\"kind\":\"SIGNAL\"" in l)
        l.substringAfter("{\"t\":").substringBefore(',') + " " + l.substringAfter("\"text\":\"").substringBefore('"')
    }

    @Test fun `a problem is written once, when it arises, and without anything being recorded`() {
        val l = telling()
        val t0 = clock.elapsedMs()
        l.problem("gps: SecurityException")
        clock.advance(5_000)
        l.problem("gps: SecurityException")
        l.problem("bus: the vendor service refused")
        l.told()
        assertEquals(listOf("$t0 gps: SecurityException", "${t0 + 5_000} bus: the vendor service refused"), problemLines())
        assertEquals(listOf("gps: SecurityException", "bus: the vendor service refused"), l.problems)
        assertEquals(l.problems.toSet(), told.toSet())
        repeat(20) { l.event(value(v = it)) }
        assertTrue(l.close(5_000))
        assertEquals(2, problemLines().size)
    }

    @Test fun `no one who reports a problem waits for the disk`() {
        val l = stuck(100)
        val t = thread(isDaemon = true) { l.problem("gps: SecurityException") }
        t.join(5_000)
        assertFalse(t.isAlive)
        disk.open()
        assertTrue(l.close(5_000))
        assertEquals(1, problemLines().size)
        assertEquals(listOf("survey-log"), diskThreads.map { it.name }.distinct())
    }

    @Test fun `the log's own problems are written too`() {
        val events = EventLog(dir, { Long.MAX_VALUE }, 10, 0L) { FileOutputStream(it, true) }
        val l = LogThread(events, clock).also { made = it }
        l.event(value())
        repeat(5) { l.event(raw()) }
        assertTrue(l.close(5_000))
        assertEquals(listOf("raw frames stopped: size limit"), problemLines().map { it.substringAfter(' ') })
    }

    @Test fun `one file that fails is told of in the other`() {
        val events = EventLog(dir, { Long.MAX_VALUE }, 1L shl 40, 0L) { f -> Full(f) { f.name == "events.jsonl" } }
        val l = LogThread(events, clock).also { made = it }
        l.event(value())
        l.told()
        assertTrue(l.close(5_000))
        assertEquals(listOf("events: IOException"), problemLines().map { it.substringAfter(' ') })
    }

    @Test fun `a problem that cannot be written is no new problem, and is written with the next line that can be`() {
        full = true
        var opens = 0
        val l = telling { opens++ }
        l.problem("gps: SecurityException")
        l.told()
        assertEquals(listOf("gps: SecurityException"), l.problems)
        assertEquals(emptyList<String>(), problemLines())
        val before = opens
        Thread.sleep(300)
        assertEquals("nobody asked for anything", before, opens)
        full = false
        clock.advance(2_000)
        l.step("s", StepKind.TAP, "x")
        l.told()
        assertEquals(listOf("gps: SecurityException"), problemLines().map { it.substringAfter(' ') })
        assertEquals(listOf("gps: SecurityException"), l.problems)
    }

    @Test fun `nothing that can be written ever ends, and costs one try a second`() {
        full = true
        var opens = 0
        val l = telling { opens++ }
        repeat(1_000) { l.step("s", StepKind.TAP, "$it") }
        l.told()
        assertEquals(listOf("steps: IOException"), l.problems)
        assertTrue("$opens", opens <= 2)
        Thread.sleep(200)
        assertTrue("$opens", opens <= 2)
        full = false
        clock.advance(2_000)
        l.step("s", StepKind.TAP, "x")
        assertTrue(l.close(5_000))
        assertEquals(listOf("steps: IOException"), problemLines().map { it.substringAfter(' ') })
    }

    @Test fun `dropped lines are told of once a minute for each kind, with how many there are by then`() {
        var slow: Block? = null
        val events = EventLog(dir, { Long.MAX_VALUE }, 1L shl 40, 0L) { f ->
            object : FileOutputStream(f, true) {
                override fun write(b: ByteArray, off: Int, len: Int) { slow?.invoke(); super.write(b, off, len) }
            }
        }
        val l = LogThread(events, clock, 5).also { made = it }

        /** The disk is stuck in a step while these are given. */
        fun given(values: Int, raws: Int) {
            val b = Block()
            slow = b
            l.step("s", StepKind.TAP, "")
            b.awaitEntered()
            slow = null
            repeat(values) { l.event(value(v = it)) }
            repeat(raws) { l.event(raw()) }
            b.open()
            l.told()
        }

        given(8, 0) // 3 of them too many
        assertEquals(listOf("dropped 3 values: storage too slow"), problemLines().map { it.substringAfter(' ') })
        given(6, 0)
        assertEquals("within the minute", 1, problemLines().size)
        clock.advance(59_000)
        given(6, 0)
        assertEquals(1, problemLines().size)
        given(0, 6)
        assertEquals("another kind", "dropped 2 raw frames: storage too slow", problemLines().last().substringAfter(' '))
        clock.advance(1_000)
        given(6, 0)
        assertEquals("dropped 6 values: storage too slow", problemLines().last().substringAfter(' '))
        clock.advance(120_000)
        given(1, 0)
        assertEquals("no more than before", 3, problemLines().size)
    }

    @Test fun `the next log does not tell again what was told`() {
        val l = telling()
        l.problem("gps: SecurityException")
        assertTrue(l.close(5_000))
        val next = telling()
        next.problem("gps: SecurityException")
        next.problem("tone: IOException")
        assertTrue(next.close(5_000))
        assertEquals(listOf("gps: SecurityException", "tone: IOException"), problemLines().map { it.substringAfter(' ') })
    }

    @Test fun `a problem after the close is kept and not written`() {
        val l = telling()
        assertTrue(l.close(5_000))
        l.problem("tone: IOException")
        assertEquals(listOf("tone: IOException"), l.problems)
        assertEquals(emptyList<String>(), problemLines())
        assertEquals(emptySet<String>(), told)
    }

    @Test fun `a problem line counts as no line that was dropped`() {
        val l = stuck(0)
        repeat(50) { l.problem("p$it") }
        assertEquals(50, l.problems.size)
        disk.open()
        assertTrue(l.close(5_000))
        assertEquals(50, problemLines().size)
    }

    @Test fun `problems are its own and the log's, each once`() {
        val l = log { throw IOException("secret path") }
        l.problem("mine")
        l.problem("mine")
        l.step("s", StepKind.TAP, "")
        eventually("the log's problem") { l.problems.size == 2 }
        assertEquals(listOf("mine", "steps: IOException"), l.problems)
    }
}
