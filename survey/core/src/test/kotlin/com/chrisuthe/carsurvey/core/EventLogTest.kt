package com.chrisuthe.carsurvey.core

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
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

class EventLogTest {
    private val tmp = TemporaryFolder()

    /** Each test runs on a thread of its own, so that a deadlock fails it instead of hanging the build. */
    @get:Rule val rules: RuleChain = RuleChain.outerRule(tmp).around(Timeout.seconds(30))

    private val dir by lazy { File(tmp.root, "log") }
    private val plenty = { Long.MAX_VALUE }

    private fun log(free: () -> Long = plenty, cap: Long = 1L shl 40, min: Long = 0L) = EventLog(dir, free, cap, min)

    private fun value(
        module: Int = 7,
        code: Int = 10,
        ints: IntArray? = intArrayOf(1),
        floats: FloatArray? = null,
        strings: List<String>? = null,
        note: String? = null,
        at: Long = 0,
    ) = Record.Value(module, code, ints, floats, strings, note, at)

    private fun raw(at: Long = 0, payload: IntArray? = intArrayOf(1, 2, 3)) =
        Record.RawFrame(code = 10, type = 1, len = 3, payload = payload, changed = true, atMs = at)

    private fun text(name: String) = File(dir, name).readText(Charsets.UTF_8)

    private fun lines(name: String): List<String> {
        val t = text(name)
        if (t.isEmpty()) return emptyList()
        assertTrue("$name must end with a newline", t.endsWith("\n"))
        return t.dropLast(1).split("\n")
    }

    @Suppress("UNCHECKED_CAST")
    private fun objects(name: String): List<Map<String, Any?>> = lines(name).map { StrictJson.parse(it) as Map<String, Any?> }

    // --- format -----------------------------------------------------------------------------------

    @Test fun `lines are valid JSON with both clocks`() {
        val nasty = "quote\" back\\slash new\nline nul\u0001 sep\u2028\u2029 lone\ud800 pair😀 end"
        val l = log()
        l.event(value(strings = listOf(nasty, "plain"), note = nasty, at = 500), elapsedMs = 700, wallMs = 1_000_000)
        l.step("s\"1", StepKind.TAP, nasty, elapsedMs = 800, wallMs = 1_000_100)
        l.close()

        val ev = objects("events.jsonl").single()
        assertEquals(500L, ev["t"])
        assertEquals(999_800L, ev["w"])
        assertEquals(listOf(nasty, "plain"), ev["s"])
        assertEquals(nasty, ev["n"])
        val st = objects("steps.jsonl").single()
        assertEquals(800L, st["t"])
        assertEquals(1_000_100L, st["w"])
        assertEquals("s\"1", st["step"])
        assertEquals(nasty, st["text"])

        for (name in listOf("events.jsonl", "steps.jsonl")) {
            val body = text(name).dropLast(1)
            assertFalse(name, body.contains('\n'))
            assertFalse(name, body.contains('\u2028') || body.contains('\u2029'))
            assertFalse(name, body.any { it < ' ' })
            assertFalse(name, body.contains('�'))
            assertFalse("lone surrogate must be escaped in $name", body.contains('\ud800'))
        }
    }

    @Test fun `value lines have the exact documented shape`() {
        val l = log()
        l.event(value(module = 7, code = 10, ints = intArrayOf(1, 2), floats = floatArrayOf(1.5f), strings = listOf("a"), note = "x", at = 5), 5, 105)
        l.event(value(module = 3, code = 4, ints = null, at = 6), 6, 106)
        l.close()
        assertEquals(
            listOf(
                """{"t":5,"w":105,"m":7,"c":10,"i":[1,2],"f":[1.5],"s":["a"],"n":"x"}""",
                """{"t":6,"w":106,"m":3,"c":4}""",
            ),
            lines("events.jsonl"),
        )
    }

    @Test fun `raw frame lines carry upper case hex and leave out an absent payload`() {
        val l = log()
        l.event(raw(at = 9, payload = intArrayOf(0x0a, 0xff, 0x00)), 9, 109)
        l.event(raw(at = 10, payload = null), 10, 110)
        l.close()
        assertEquals(
            listOf(
                """{"t":9,"w":109,"raw":10,"type":1,"len":3,"p":"0AFF00","ch":true}""",
                """{"t":10,"w":110,"raw":10,"type":1,"len":3,"ch":true}""",
            ),
            lines("events.jsonl"),
        )
    }

    @Test fun `a raw summary is written with string keys and every field`() {
        val source = RawSource(
            chunks = 3, bytes = 9, shape = Shape.BOX_2E, unparsedBytes = 1,
            leadingBytes = mapOf(46 to 2), sizes = mapOf(3 to 3), firstBytes = mapOf(1 to 3),
        )
        val empty = RawSource(0, 0, Shape.UNDECIDED, 0, emptyMap(), emptyMap(), emptyMap())
        val l = log()
        l.event(Record.RawSummary(mapOf(10 to source, 11 to empty)), elapsedMs = 900, wallMs = 5000)
        l.close()
        val expected = """{"t":900,"w":5000,"sum":{"10":{"chunks":3,"bytes":9,"shape":"BOX_2E","unparsed":1,""" +
            """"leading":{"46":2},"sizes":{"3":3},"first":{"1":3}},""" +
            """"11":{"chunks":0,"bytes":0,"shape":"UNDECIDED","unparsed":0,"leading":{},"sizes":{},"first":{}}}}"""
        assertEquals(listOf(expected), lines("events.jsonl"))
    }

    @Test fun `a step line has the documented shape`() {
        val l = log()
        l.step("s1", StepKind.SENT, "hi", elapsedMs = 1, wallMs = 2)
        l.close()
        assertEquals(listOf("""{"t":1,"w":2,"step":"s1","kind":"SENT","text":"hi"}"""), lines("steps.jsonl"))
    }

    @Test fun `NaN and infinite floats are written as strings`() {
        val l = log()
        l.event(value(ints = null, floats = floatArrayOf(Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY, 1.5f)), 0, 0)
        l.close()
        assertEquals(listOf("NaN", "Infinity", "-Infinity", 1.5), objects("events.jsonl").single()["f"])
    }

    @Test fun `a wall clock that goes backwards does not reorder t`() {
        val l = log()
        l.event(value(ints = intArrayOf(1), at = 1000), elapsedMs = 1000, wallMs = 5000)
        l.event(value(ints = intArrayOf(2), at = 2000), elapsedMs = 2000, wallMs = 3000)
        l.event(value(ints = intArrayOf(3), at = 3000), elapsedMs = 3000, wallMs = 3500)
        l.close()
        val rows = objects("events.jsonl")
        assertEquals(listOf(1000L, 2000L, 3000L), rows.map { it["t"] })
        assertEquals(listOf(5000L, 3000L, 3500L), rows.map { it["w"] })
    }

    // --- files ------------------------------------------------------------------------------------

    @Test fun `appends across instances`() {
        val a = log()
        a.event(value(ints = intArrayOf(1)), 0, 0)
        a.step("s", StepKind.START, "one", 0, 0)
        a.close()
        val b = log()
        b.event(value(ints = intArrayOf(1)), 5, 5)
        b.step("s", StepKind.END, "two", 5, 5)
        b.close()
        assertEquals(2, objects("events.jsonl").size)
        assertEquals(listOf("one", "two"), objects("steps.jsonl").map { it["text"] })
    }

    @Test fun `a torn last line from a kill is repaired on open`() {
        dir.mkdirs()
        File(dir, "events.jsonl").writeText("""{"t":1,"w":1,"m":1,"c":1}""" + "\n" + """{"t":2,"w":2,"m""")
        File(dir, "steps.jsonl").writeText("""{"t":1,"w":1,"step":"a","kind":"TAP","te""")
        val l = log()
        l.event(value(at = 9), 9, 9)
        l.step("b", StepKind.TAP, "after", 9, 9)
        l.close()
        val ev = lines("events.jsonl")
        assertEquals(3, ev.size)
        assertEquals(9L, (StrictJson.parse(ev[2]) as Map<*, *>)["t"])
        assertThrows(IllegalArgumentException::class.java) { StrictJson.parse(ev[1]) }
        val st = lines("steps.jsonl")
        assertEquals(2, st.size)
        assertEquals("after", (StrictJson.parse(st[1]) as Map<*, *>)["text"])
    }

    @Test fun `a file that ends cleanly gets no extra blank line`() {
        val a = log()
        a.step("s", StepKind.START, "one", 0, 0)
        a.close()
        val b = log()
        b.step("s", StepKind.END, "two", 1, 1)
        b.close()
        assertEquals(2, lines("steps.jsonl").size)
        assertFalse(text("steps.jsonl").contains("\n\n"))
    }

    @Test fun `the directory is created when missing`() {
        val deep = File(tmp.root, "a/b/c")
        val l = EventLog(deep, plenty)
        l.step("s", StepKind.START, "x", 0, 0)
        l.close()
        assertTrue(File(deep, "steps.jsonl").isFile)
        assertTrue(l.problems.isEmpty())
    }

    @Test fun `a directory that is a file never throws and is reported without its path`() {
        val blocked = File(tmp.root, "blocked").apply { writeText("not a dir") }
        val l = EventLog(blocked, plenty)
        l.event(value(), 0, 0)
        l.step("s", StepKind.START, "x", 0, 0)
        l.event(raw(), 10, 10)
        l.flush(20)
        l.close()
        assertEquals(listOf("events: IOException", "steps: IOException"), l.problems)
        assertTrue(l.problems.none { it.contains("blocked") || it.contains(tmp.root.name) })
        assertEquals("not a dir", blocked.readText())
    }

    // --- raw limits -------------------------------------------------------------------------------

    @Test fun `raw stops at the cap, values and steps go on`() {
        val cap = 250L
        val l = log(cap = cap)
        for (i in 0 until 40) l.event(raw(at = i * 10L), i * 10L, 0)
        l.event(value(ints = intArrayOf(5), at = 999), 999, 0)
        l.step("s", StepKind.TAP, "still", 999, 0)
        l.event(raw(at = 1000), 1000, 0)
        l.close()

        val all = lines("events.jsonl")
        val rawLines = all.filter { it.contains("\"raw\"") }
        assertTrue(rawLines.isNotEmpty() && rawLines.size < 40)
        val bytes = rawLines.map { it.toByteArray().size + 1L }
        assertTrue("the last raw line is the one that reached the cap", bytes.sum() >= cap && bytes.dropLast(1).sum() < cap)
        assertEquals(1, all.count { it.contains("\"m\":7") })
        assertEquals(1, lines("steps.jsonl").size)
        assertEquals(listOf("raw frames stopped: size limit"), l.problems)
    }

    @Test fun `the cap counts what earlier instances wrote`() {
        dir.mkdirs()
        File(dir, "events.jsonl").writeText("""{"pad":"${"x".repeat(400)}"}""" + "\n")
        val l = log(cap = 300)
        l.event(raw(), 0, 0)
        l.event(value(at = 1), 1, 1)
        l.close()
        assertEquals(0, lines("events.jsonl").count { it.contains("\"raw\"") })
        assertEquals(1, lines("events.jsonl").count { it.contains("\"m\":7") })
        assertEquals(listOf("raw frames stopped: size limit"), l.problems)
    }

    @Test fun `a file exactly at the cap already stops raw`() {
        dir.mkdirs()
        val existing = """{"pad":"${"x".repeat(100)}"}""" + "\n"
        File(dir, "events.jsonl").writeText(existing)
        val l = log(cap = existing.length.toLong())
        l.event(raw(), 0, 0)
        l.close()
        assertEquals(1, lines("events.jsonl").size)
        assertEquals(listOf("raw frames stopped: size limit"), l.problems)
    }

    @Test fun `raw stops when free space is low and recovers when there is room`() {
        var free = 100L
        val l = log(free = { free }, min = 500)
        l.event(raw(at = 0), 0, 0)
        l.event(raw(at = 1), 1, 0)
        l.event(value(at = 2), 2, 0)
        assertEquals(listOf("raw frames stopped: storage low"), l.problems)

        free = 1000
        l.event(raw(at = 500), 500, 0) // not asked again yet: still stopped
        l.event(raw(at = 1500), 1500, 0)
        free = 100
        l.event(raw(at = 3000), 3000, 0) // low again, reported only once
        l.close()

        val rows = objects("events.jsonl")
        assertEquals(listOf(1500L), rows.filter { it.containsKey("raw") }.map { it["t"] })
        assertEquals(1, rows.count { it.containsKey("m") })
        assertEquals(listOf("raw frames stopped: storage low"), l.problems)
    }

    @Test fun `free space is asked at most once per second of elapsed time`() {
        val asked = AtomicInteger()
        val l = log(free = { asked.incrementAndGet(); Long.MAX_VALUE })
        l.event(raw(), 0, 0)
        assertEquals(1, asked.get())
        l.event(raw(), 500, 0)
        l.event(raw(), 999, 0)
        assertEquals(1, asked.get())
        l.event(raw(), 1000, 0)
        assertEquals(2, asked.get())
        l.event(raw(), 1500, 0)
        assertEquals(2, asked.get())
        l.event(raw(), 100, 0) // time went backwards
        assertEquals(3, asked.get())
        l.close()
    }

    @Test fun `free space that cannot be read counts as enough`() {
        val l = log(free = { throw IOException("no statfs") }, min = 1)
        l.event(raw(), 0, 0)
        l.close()
        assertEquals(1, lines("events.jsonl").size)
        assertTrue(l.problems.isEmpty())
    }

    @Test fun `both limits default to 500 MB`() {
        val mb = 1024L * 1024
        val low = EventLog(dir, { 499 * mb })
        low.event(raw(), 0, 0)
        low.close()
        assertEquals("", if (File(dir, "events.jsonl").exists()) text("events.jsonl") else "")
        val dir2 = File(tmp.root, "log2")
        val ok = EventLog(dir2, { 500 * mb })
        ok.event(raw(), 0, 0)
        ok.close()
        assertEquals(1, File(dir2, "events.jsonl").readLines().size)
    }

    // --- repeats ----------------------------------------------------------------------------------

    @Test fun `unchanged values are written once`() {
        val l = log()
        l.event(value(ints = intArrayOf(1), floats = floatArrayOf(2f), strings = listOf("a"), note = "n", at = 1), 1, 1)
        l.event(value(ints = intArrayOf(1), floats = floatArrayOf(2f), strings = listOf("a"), note = "n", at = 2), 2, 2)
        l.event(value(module = 8, ints = intArrayOf(1), floats = floatArrayOf(2f), strings = listOf("a"), note = "n", at = 3), 3, 3)
        l.event(value(code = 11, ints = intArrayOf(1), floats = floatArrayOf(2f), strings = listOf("a"), note = "n", at = 3), 3, 3)
        l.event(value(ints = intArrayOf(2), floats = floatArrayOf(2f), strings = listOf("a"), note = "n", at = 4), 4, 4)
        l.event(value(ints = intArrayOf(2), floats = floatArrayOf(3f), strings = listOf("a"), note = "n", at = 5), 5, 5)
        l.event(value(ints = intArrayOf(2), floats = floatArrayOf(3f), strings = listOf("b"), note = "n", at = 6), 6, 6)
        l.event(value(ints = intArrayOf(2), floats = floatArrayOf(3f), strings = listOf("b"), note = "m", at = 7), 7, 7)
        l.event(value(ints = intArrayOf(2), floats = floatArrayOf(3f), strings = listOf("b"), note = "m", at = 8), 8, 8)
        l.close()
        assertEquals(listOf(1L, 3L, 3L, 4L, 5L, 6L, 7L), objects("events.jsonl").map { it["t"] })
    }

    @Test fun `a value is compared with the last one written for its own module and code`() {
        val l = log()
        l.event(value(code = 1, ints = intArrayOf(1), at = 1), 1, 1)
        l.event(value(code = 2, ints = intArrayOf(1), at = 2), 2, 2)
        l.event(value(code = 1, ints = intArrayOf(1), at = 3), 3, 3) // same as the last for code 1
        l.event(value(code = 1, ints = intArrayOf(2), at = 4), 4, 4)
        l.event(value(code = 1, ints = intArrayOf(1), at = 5), 5, 5) // differs from the last for code 1
        l.close()
        assertEquals(listOf(1L, 2L, 4L, 5L), objects("events.jsonl").map { it["t"] })
    }

    @Test fun `a new section writes the values again`() {
        val l = log()
        l.event(value(at = 1), 1, 1)
        l.newSection()
        l.event(value(at = 2), 2, 2)
        l.event(value(at = 3), 3, 3)
        l.close()
        assertEquals(listOf(1L, 2L), objects("events.jsonl").map { it["t"] })
    }

    @Test fun `a value whose write failed is not remembered as written`() {
        val fail = AtomicBoolean(true)
        val l = EventLog(dir, plenty, 1L shl 40, 0) { f -> if (fail.get()) throw IOException("x") else FileOutputStream(f, true) }
        l.event(value(at = 1), 1, 1)
        fail.set(false)
        l.event(value(at = 1500), 1500, 1500)
        l.close()
        assertEquals(listOf(1500L), objects("events.jsonl").map { it["t"] })
    }

    // --- failing disks ----------------------------------------------------------------------------

    @Test fun `a failing disk never throws and is reported once without path or message`() {
        val opens = AtomicInteger()
        val secret = File(dir, "secret-name").path
        val l = EventLog(dir, plenty, 1L shl 40, 0) { _ -> opens.incrementAndGet(); throw IOException("cannot open $secret") }
        for (i in 0 until 10) {
            val t = i * 1000L
            l.event(value(ints = intArrayOf(i), at = t), t, t)
            l.event(raw(at = t), t, t)
            l.step("s", StepKind.TAP, "x", t, t)
            l.flush(t)
        }
        l.close()
        l.close()
        assertEquals(listOf("events: IOException", "steps: IOException"), l.problems)
        assertTrue(l.problems.none { it.contains("secret") || it.contains(dir.name) })
    }

    @Test fun `the exception class name is reported`() {
        val l = EventLog(dir, plenty, 1L shl 40, 0) { _ -> throw SecurityException("denied") }
        l.step("s", StepKind.TAP, "x", 0, 0)
        assertEquals(listOf("steps: SecurityException"), l.problems)
    }

    @Test fun `a reopen is tried at most once per second of elapsed time`() {
        val opens = AtomicInteger()
        val l = EventLog(dir, plenty, 1L shl 40, 0) { _ -> opens.incrementAndGet(); throw IOException() }
        for (t in listOf(0L, 500L, 999L)) l.step("s", StepKind.TAP, "x", t, t)
        assertEquals(1, opens.get())
        l.step("s", StepKind.TAP, "x", 1000, 1000)
        assertEquals(2, opens.get())
        l.step("s", StepKind.TAP, "x", 1500, 1500)
        assertEquals(2, opens.get())
        l.step("s", StepKind.TAP, "x", 50, 50) // time went backwards
        assertEquals(3, opens.get())
    }

    /** Stream that, once [broken] is set, writes half of what it is given and then fails, like a full disk. */
    private class Flaky(file: File, private val broken: AtomicBoolean) : FileOutputStream(file, true) {
        override fun write(b: ByteArray, off: Int, len: Int) {
            if (broken.get()) {
                super.write(b, off, len / 2)
                throw IOException("disk full")
            }
            super.write(b, off, len)
        }
    }

    @Test fun `a file made unwritable mid-run is reopened later and the torn line does not spoil the next`() {
        val broken = AtomicBoolean(false)
        val opens = AtomicInteger()
        val l = EventLog(dir, plenty, 1L shl 40, 0) { f -> opens.incrementAndGet(); Flaky(f, broken) }

        l.step("s", StepKind.TAP, "first", 0, 0)
        assertEquals(1, opens.get())
        broken.set(true)
        l.step("s", StepKind.TAP, "torn", 100, 100)
        assertEquals(listOf("steps: IOException"), l.problems)
        broken.set(false)
        l.step("s", StepKind.TAP, "dropped", 1099, 1099) // too soon to reopen
        assertEquals(1, opens.get())
        l.step("s", StepKind.TAP, "last", 1100, 1100)
        assertEquals(2, opens.get())
        l.close()

        val all = lines("steps.jsonl")
        assertEquals(3, all.size)
        assertEquals("first", (StrictJson.parse(all[0]) as Map<*, *>)["text"])
        assertThrows(IllegalArgumentException::class.java) { StrictJson.parse(all[1]) }
        assertEquals("last", (StrictJson.parse(all[2]) as Map<*, *>)["text"])
        assertEquals(1, l.problems.size)
    }

    /** Stream that fails every write with an Error and counts its close. */
    private class ErrorStream(file: File) : FileOutputStream(file, true) {
        val closes = AtomicInteger()
        private var closing = false
        override fun write(b: ByteArray, off: Int, len: Int) = throw OutOfMemoryError()
        override fun close() {
            // the JDK calls close() again on itself through the file descriptor; count the first call only
            if (!closing) closes.incrementAndGet()
            closing = true
            super.close()
        }
    }

    @Test fun `an Error from the stream is reported, leaves nothing open and retries stay throttled`() {
        val opened = ArrayList<ErrorStream>()
        val l = EventLog(dir, plenty, 1L shl 40, 0) { f -> ErrorStream(f).also { opened.add(it) } }
        for (t in listOf(0L, 500L, 1000L, 1500L, 2000L, 3000L)) l.step("s", StepKind.TAP, "x", t, t)
        l.close()
        assertEquals(4, opened.size)
        assertEquals(List(4) { 1 }, opened.map { it.closes.get() })
        assertEquals(listOf("steps: OutOfMemoryError"), l.problems)
    }

    @Test fun `an Error while building a line or asking for free space does not escape`() {
        val boom = object : AbstractList<String>() {
            override val size: Int get() = 1
            override fun get(index: Int): String = throw OutOfMemoryError()
        }
        val l = log(free = { throw StackOverflowError() }, min = 1)
        l.event(value(ints = null, strings = boom), 0, 0)
        l.event(raw(at = 5), 5, 5)
        l.close()
        assertEquals(listOf("events: OutOfMemoryError"), l.problems)
        assertEquals(1, lines("events.jsonl").size) // the raw frame: free space that cannot be read counts as enough
    }

    @Test fun `bytes lost in a failed buffer do not count towards the cap`() {
        val broken = AtomicBoolean(false)
        val l = EventLog(dir, plenty, 300, 0) { f -> Silent(f, broken) }
        for (i in 0 until 10) l.event(value(ints = intArrayOf(i), at = i.toLong()), i.toLong(), i.toLong())
        broken.set(true)
        l.flush(20) // the whole buffer, more than the cap, is lost
        broken.set(false)
        l.event(raw(at = 30), 30, 30) // too soon to reopen, but must not latch the size limit
        l.event(raw(at = 2000), 2000, 2000)
        l.close()
        assertEquals(listOf("events: IOException"), l.problems)
        assertEquals(listOf(2000L), objects("events.jsonl").map { it["t"] as Long })
    }

    /** Stream that, once [broken] is set, fails without writing anything. */
    private class Silent(file: File, private val broken: AtomicBoolean) : FileOutputStream(file, true) {
        override fun write(b: ByteArray, off: Int, len: Int) {
            if (broken.get()) throw IOException("gone")
            super.write(b, off, len)
        }
    }

    @Test fun `a failing flush is reported and the events file recovers`() {
        val broken = AtomicBoolean(false)
        val l = EventLog(dir, plenty, 1L shl 40, 0) { f -> Flaky(f, broken) }
        l.event(value(ints = intArrayOf(1), at = 1), 1, 1)
        broken.set(true)
        l.flush(10)
        assertEquals(listOf("events: IOException"), l.problems)
        broken.set(false)
        l.event(value(ints = intArrayOf(2), at = 2000), 2000, 2000)
        l.close()
        val rows = lines("events.jsonl").mapNotNull { runCatching { StrictJson.parse(it) as Map<*, *> }.getOrNull() }
        assertEquals(listOf(2000L), rows.map { it["t"] })
    }

    @Test fun `values lost to a failed flush are written again`() {
        val broken = AtomicBoolean(false)
        val l = EventLog(dir, plenty, 1L shl 40, 0) { f -> Flaky(f, broken) }
        l.event(value(code = 1, at = 1), 1, 1)
        l.event(value(code = 2, at = 2), 2, 2)
        broken.set(true)
        l.flush(10)
        broken.set(false)
        l.event(value(code = 1, at = 2000), 2000, 2000) // same value as the lost one
        l.event(value(code = 2, at = 2001), 2001, 2001)
        l.event(value(code = 2, at = 2002), 2002, 2002) // a true repeat is still suppressed
        l.close()
        val rows = lines("events.jsonl").mapNotNull { runCatching { StrictJson.parse(it) as Map<*, *> }.getOrNull() }
        // the failed flush may have let part of the buffer through; what counts is what came after it
        assertEquals(listOf(2000L, 2001L), rows.map { it["t"] as Long }.filter { it >= 2000 })
    }

    // --- flushing, closing, threads ---------------------------------------------------------------

    @Test fun `steps reach the file on every line and events on flush`() {
        val l = log()
        l.step("s", StepKind.START, "now", 0, 0)
        assertEquals(1, lines("steps.jsonl").size)
        l.event(value(), 0, 0)
        l.flush(5)
        assertEquals(1, lines("events.jsonl").size)
        l.close()
    }

    @Test fun `close writes what is buffered and later calls do nothing`() {
        val l = log()
        l.event(value(ints = intArrayOf(1), at = 1), 1, 1)
        l.close()
        assertEquals(1, lines("events.jsonl").size)
        l.close()
        l.event(value(ints = intArrayOf(2), at = 2), 2, 2)
        l.event(raw(), 3, 3)
        l.step("s", StepKind.TAP, "late", 3, 3)
        l.newSection()
        l.flush(4)
        assertEquals(1, lines("events.jsonl").size)
        assertFalse(File(dir, "steps.jsonl").exists())
        assertTrue(l.problems.isEmpty())
    }

    @Test fun `problems is a snapshot`() {
        val l = EventLog(dir, plenty, 1L shl 40, 0) { _ -> throw IOException() }
        l.step("s", StepKind.TAP, "x", 0, 0)
        val before = l.problems
        l.event(value(), 5000, 5000)
        assertEquals(listOf("steps: IOException"), before)
        assertEquals(2, l.problems.size)
    }

    @Test fun `step from two threads at once writes whole lines`() {
        val l = log()
        val start = CountDownLatch(1)
        val each = 500
        val threads = (0 until 2).map { n ->
            Thread {
                start.await()
                for (i in 0 until each) l.step("t$n-$i", StepKind.TAP, "text \"$n\" $i\n\u2028", i.toLong(), i.toLong())
            }
        }
        threads.forEach { it.start() }
        start.countDown()
        threads.forEach { it.join(20_000) }
        l.close()
        val ids = objects("steps.jsonl").map { it["step"] }
        assertEquals(2 * each, ids.size)
        assertEquals(2 * each, ids.toSet().size)
        assertNotNull(ids.firstOrNull { it == "t1-499" })
        assertNull(ids.firstOrNull { it == "t2-0" })
    }
}

/** A strict RFC 8259 parser, to check every line the log writes. Throws IllegalArgumentException when invalid. */
private class StrictJson private constructor(private val s: String) {
    private var i = 0

    companion object {
        private val NUMBER = Regex("-?(0|[1-9][0-9]*)(\\.[0-9]+)?([eE][+-]?[0-9]+)?")

        fun parse(text: String): Any? {
            val p = StrictJson(text)
            val v = p.value()
            p.ws()
            p.require(p.i == text.length) { "trailing content" }
            return v
        }
    }

    private fun require(ok: Boolean, msg: () -> String) {
        if (!ok) throw IllegalArgumentException("${msg()} at $i in $s")
    }

    private fun ws() {
        while (i < s.length && (s[i] == ' ' || s[i] == '\t' || s[i] == '\n' || s[i] == '\r')) i++
    }

    private fun value(): Any? {
        ws()
        require(i < s.length) { "unexpected end" }
        return when (s[i]) {
            '{' -> obj()
            '[' -> arr()
            '"' -> str()
            't' -> literal("true", true)
            'f' -> literal("false", false)
            'n' -> literal("null", null)
            else -> num()
        }
    }

    private fun literal(word: String, v: Any?): Any? {
        require(s.startsWith(word, i)) { "bad literal" }
        i += word.length
        return v
    }

    private fun num(): Any {
        val m = NUMBER.matchAt(s, i)
        require(m != null) { "bad number" }
        i += m!!.value.length
        return if (m.groupValues[2].isEmpty() && m.groupValues[3].isEmpty()) m.value.toLong() else m.value.toDouble()
    }

    private fun obj(): Map<String, Any?> {
        val out = LinkedHashMap<String, Any?>()
        i++
        ws()
        if (i < s.length && s[i] == '}') { i++; return out }
        while (true) {
            ws()
            require(i < s.length && s[i] == '"') { "key expected" }
            val k = str()
            require(!out.containsKey(k)) { "duplicate key" }
            ws()
            require(i < s.length && s[i] == ':') { "colon expected" }
            i++
            out[k] = value()
            ws()
            require(i < s.length) { "unexpected end" }
            if (s[i] == ',') { i++; continue }
            require(s[i] == '}') { "comma or brace expected" }
            i++
            return out
        }
    }

    private fun arr(): List<Any?> {
        val out = ArrayList<Any?>()
        i++
        ws()
        if (i < s.length && s[i] == ']') { i++; return out }
        while (true) {
            out.add(value())
            ws()
            require(i < s.length) { "unexpected end" }
            if (s[i] == ',') { i++; continue }
            require(s[i] == ']') { "comma or bracket expected" }
            i++
            return out
        }
    }

    private fun str(): String {
        val sb = StringBuilder()
        i++
        while (true) {
            require(i < s.length) { "unterminated string" }
            val c = s[i++]
            when {
                c == '"' -> return sb.toString()
                c < ' ' -> throw IllegalArgumentException("raw control character at $i in $s")
                c == '\\' -> {
                    require(i < s.length) { "unterminated escape" }
                    when (val e = s[i++]) {
                        '"', '\\', '/' -> sb.append(e)
                        'b' -> sb.append('\b')
                        'f' -> sb.append('\u000C')
                        'n' -> sb.append('\n')
                        'r' -> sb.append('\r')
                        't' -> sb.append('\t')
                        'u' -> {
                            require(i + 4 <= s.length && s.substring(i, i + 4).all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }) { "bad \\u escape" }
                            sb.append(s.substring(i, i + 4).toInt(16).toChar())
                            i += 4
                        }
                        else -> throw IllegalArgumentException("bad escape at $i in $s")
                    }
                }
                else -> sb.append(c)
            }
        }
    }
}
