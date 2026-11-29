package com.chrisuthe.carsurvey.core

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.rules.TemporaryFolder
import org.junit.rules.Timeout
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.util.zip.ZipInputStream

class RecordedTest {
    private val tmp = TemporaryFolder()
    @get:Rule val rules: RuleChain = RuleChain.outerRule(tmp).around(Timeout.seconds(60))

    private fun put(name: String, text: String) = File(tmp.root, name).writeText(text)
    private fun <T> opened(what: (Recorded) -> T): T = Recorded.open(tmp.root).use(what)
    private fun text(part: Part) = opened { it[part]?.stream()?.readBytes()?.toString(Charsets.UTF_8) }

    // What is taken

    @Test fun `the list, and nothing that lies beside it`() {
        val beside = listOf(
            "progress", "progress.bak", "progress.tmp", "progress.tmp2", "last", "last.tmp", "press", "press.tmp", "usage.jsonl.tmp", "crash.txt.tmp",
            "export", "export.tmp", "events.jsonl.bak", "notes.txt", "x.jsonl", "EVENTS.JSONL.old",
        )
        for (n in beside + listOf("report.txt", "device.json")) put(n, "secret\n")
        for (n in listOf("steps.jsonl", "events.jsonl", "usage.jsonl", "crash.txt")) put(n, "{}\n")
        opened { r ->
            assertEquals(listOf(Part.STEPS, Part.EVENTS, Part.USAGE, Part.CRASH), r.files.map { it.part })
            assertEquals(emptyList<Lack>(), r.lacks)
            for (f in r.files) assertEquals("{}\n", f.stream().readBytes().toString(Charsets.UTF_8))
        }
        assertEquals(
            listOf("report.txt", "device.json", "steps.jsonl", "events.jsonl", "usage.jsonl", "crash.txt"), Part.entries.map { it.file },
        )
    }

    @Test fun `what must be there and is not is a lack, what need not is none`() {
        opened {
            assertEquals(listOf(Lack(Part.STEPS, null), Lack(Part.EVENTS, null)), it.lacks)
            assertEquals(emptyList<Part>(), it.files.map { f -> f.part })
        }
        assertEquals("steps.jsonl: missing", Lack(Part.STEPS, null).text)
        assertEquals("events.jsonl: IOException", Lack(Part.EVENTS, "IOException").text)
    }

    @Test fun `what cannot be read is a lack, and the others are there`() {
        for (n in listOf("steps.jsonl", "crash.txt")) File(tmp.root, n).mkdir()
        put("events.jsonl", "{}\n")
        opened { r ->
            assertEquals(listOf(Part.STEPS, Part.CRASH), r.lacks.map { it.part })
            assertTrue(r.lacks.toString(), r.lacks.all { it.why != null && "/" !in it.text && "\\" !in it.text && " " !in it.why })
            assertEquals(listOf(Part.EVENTS), r.files.map { it.part })
        }
    }

    // Where it is cut

    @Test fun `one of lines ends at its last line end`() {
        put("steps.jsonl", "{\"a\":1}\n{\"b\":2}\n{\"c\":")
        put("events.jsonl", "{\"a\":1}\n")
        put("usage.jsonl", "no line end")
        put("crash.txt", "crash: no line end")
        assertEquals("{\"a\":1}\n{\"b\":2}\n", text(Part.STEPS))
        assertEquals("{\"a\":1}\n", text(Part.EVENTS))
        assertEquals("", text(Part.USAGE))
        assertEquals("it has no lines to cut", "crash: no line end", text(Part.CRASH))
        opened { assertEquals(listOf(16L, 8L, 0L, 18L), it.files.map { f -> f.size }) }
        assertEquals("nothing is written", 21L, File(tmp.root, "steps.jsonl").length())
    }

    @Test fun `an empty one is there and empty`() {
        put("events.jsonl", "")
        assertEquals("", text(Part.EVENTS))
        opened { assertEquals(listOf(Lack(Part.STEPS, null)), it.lacks) }
    }

    @Test fun `the line end is found however long the last line is`() {
        for (torn in listOf(1, 8_191, 8_192, 8_193, 65_535, 65_536, 65_537, 300_000)) {
            put("events.jsonl", "{}\n" + "x".repeat(torn))
            assertEquals("$torn", "{}\n", text(Part.EVENTS))
        }
    }

    @Test fun `what a kill cut short in the middle stays as it is, byte for byte`() {
        val all = "{\"a\":1}\n{\"b\":[1,2\n{\"c\":3}\n"
        put("events.jsonl", all)
        assertEquals(all, text(Part.EVENTS))
    }

    @Test fun `what comes after it was opened is not seen`() {
        put("events.jsonl", "{\"a\":1}\n")
        opened { r ->
            File(tmp.root, "events.jsonl").appendText("{\"b\":2}\n")
            val f = r[Part.EVENTS]!!
            assertEquals(8L, f.size)
            assertEquals("{\"a\":1}\n", f.stream().readBytes().toString(Charsets.UTF_8))
            assertEquals("and can be read again", 8, f.stream().readBytes().size)
        }
    }

    @Test fun `one that is put in its place meanwhile is not read at the length of the other`() {
        put("usage.jsonl", "{\"old\":1}\n")
        put("new", "{\"new\":\"private.app\"}\n")
        opened { r ->
            Files.move(File(tmp.root, "new").toPath(), File(tmp.root, "usage.jsonl").toPath(), REPLACE_EXISTING)
            assertEquals("{\"old\":1}\n", r[Part.USAGE]!!.stream().readBytes().toString(Charsets.UTF_8))
        }
    }

    // What usage.jsonl says of its names

    private fun named(text: String): UsageNamed {
        put("usage.jsonl", text)
        return opened { it[Part.USAGE]!!.usageNamed() }
    }

    private fun written(showAll: Boolean, n: Int = 3): String = UsageLines(showAll, "own").also { u ->
        repeat(n) { u.event(it.toLong(), 1, "private.app$it") }
    }.lines(1, 2, 3, true).joinToString("") { it + "\n" }

    @Test fun `whether names are replaced is what the file itself says`() {
        assertEquals(UsageNamed.REPLACED, named(written(false)))
        assertEquals(UsageNamed.ALL, named(written(true)))
        assertEquals(UsageNamed.REPLACED, named(written(false, 0)))
        assertEquals(UsageNamed.ALL, named(written(true, 5_000)))
    }

    @Test fun `and whatever else it says is not known`() {
        val all = written(false)
        for (t in listOf(
            "", "\n", "{}\n", all.dropLast(1), all.dropLast(5), all + "{}\n", all + "\n", all.replace("false}", "0}"), all.replace("false}", "\"false\"}"),
            all.replace(",\"allNames\":false", ""), all.replace("false}", "false }"), all.replace("false}", "FALSE}"),
            "{\"t\":1,\"type\":1,\"pkg\":\"x\",\"allNames\":false}\n", "x".repeat(100_000) + ",\"allNames\":false}\n", "\"allNames\":false}\n",
        )) assertEquals(t.takeLast(80), UsageNamed.UNKNOWN, named(t))
    }

    // The versions in the events

    private fun versions(text: String) = RecordedVersions.read(text.byteInputStream()) { false }.let { it.mcu to it.box }

    /** As [EventLog] writes it. */
    private fun recorded(vararg r: Record): String {
        val dir = tmp.newFolder()
        val log = EventLog(dir, { Long.MAX_VALUE })
        for (x in r) log.event(x, 1_000, 2_000)
        log.close()
        return File(dir, "events.jsonl").readText()
    }

    private fun value(m: Int, c: Int, vararg s: String, ints: IntArray? = null) = Record.Value(m, c, ints, floatArrayOf(1.5f), s.toList(), null, 900)

    @Test fun `the last of each counts, as the log wrote it`() {
        val text = recorded(
            value(0, 34, "MCU old"), value(7, 1005, "box old", ints = intArrayOf(1, 2)), value(7, 21, "no"),
            Record.RawFrame(1019, 0x21, 2, intArrayOf(1, 2), true, 900), value(0, 34, "MCU \"1\" \\ é名\n ", ints = intArrayOf(3)),
            value(7, 1005, "V2.1"), value(0, 35, "no"), value(1, 34, "no"), value(7, 34, "no"), value(0, 1005, "no"), value(7, 10050, "no"),
        )
        assertEquals("MCU \"1\" \\ é名\n " to "V2.1", versions(text))
    }

    @Test fun `none is null`() {
        assertEquals(null to null, versions(""))
        assertEquals(null to null, versions(recorded(value(0, 33, "x"))))
        assertEquals("nothing is said by it", null to null, versions(recorded(value(0, 34, "<null>"), value(7, 1005, ""), value(7, 1005))))
        assertEquals("the first that says something", "M" to null, versions(recorded(value(0, 34, "<null>", "M"))))
    }

    @Test fun `a long one is cut, and not in the middle of a character`() {
        assertEquals("x".repeat(200), versions(recorded(value(0, 34, "x".repeat(500)))).first)
        val cut = versions(recorded(value(0, 34, "x".repeat(199) + "😀" + "y"))).first!!
        assertEquals("x".repeat(199), cut)
        assertEquals("200 as it is", "z".repeat(200), versions(recorded(value(0, 34, "z".repeat(200)))).first)
    }

    @Test fun `only lines that begin as the log begins them, and are whole`() {
        val good = "{\"t\":1,\"w\":2,\"m\":0,\"c\":34,\"s\":[\"M\"]}\n"
        assertEquals("M" to null, versions(good))
        for (bad in listOf(
            "{\"t\":1,\"w\":2,\"m\":0,\"c\":34,\"s\":[\"bad", "{\"t\":1,\"w\":2,\"m\":0,\"c\":34,\"s\":[\"bad\"]", " {\"t\":1,\"w\":2,\"m\":0,\"c\":34,\"s\":[\"bad\"]}",
            "{\"w\":2,\"t\":1,\"m\":0,\"c\":34,\"s\":[\"bad\"]}", "{\"t\":1,\"w\":2,\"c\":34,\"m\":0,\"s\":[\"bad\"]}", "{\"t\":x,\"w\":2,\"m\":0,\"c\":34,\"s\":[\"bad\"]}",
            "{\"t\":1,\"w\":2,\"m\":0,\"c\":34,\"n\":\"\\\"s\\\":[\\\"bad\\\"]\"}", "{\"t\":1,\"w\":2,\"m\":0,\"c\":34,\"s\":[\"bad\\q\"]}", "x".repeat(200_000),
        )) {
            assertEquals(bad.take(80), "M" to null, versions(good + bad + "\n"))
            assertEquals("the torn one at the end", "M" to null, versions(good + bad))
        }
    }

    @Test fun `a number below zero is a time too`() {
        assertEquals("M" to null, versions("{\"t\":-1,\"w\":-2,\"m\":0,\"c\":34,\"s\":[\"M\"]}\n"))
    }

    @Test fun `it stops when it is told to`() {
        val endless = object : InputStream() {
            override fun read(): Int = 'x'.code
            override fun read(b: ByteArray, off: Int, len: Int): Int = len.also { b.fill('x'.code.toByte(), off, off + len) }
        }
        var asked = 0
        assertThrows(Stopped::class.java) { RecordedVersions.read(endless) { ++asked > 20 } }
    }

    // The zip

    private fun part(name: String, bytes: ByteArray, size: Long = bytes.size.toLong()) = ZipPart(name, size) { ByteArrayInputStream(bytes) }
    private fun write(out: OutputStream, vararg parts: ZipPart, whole: Boolean = false, compress: Boolean = true, stopped: () -> Boolean = { false }) =
        ExportZip.write(out, parts.toList(), 1_795_961_159_000, compress, whole, {}, stopped)

    private fun read(zip: ByteArray): Map<String, ByteArray> = ZipInputStream(zip.inputStream()).use { z ->
        generateSequence { z.nextEntry }.associate { it.name to z.readBytes() }
    }

    @Test fun `what goes in comes out, in its order`() {
        val out = ByteArrayOutputStream()
        val big = ByteArray(300_000) { (it * 7).toByte() }
        assertEquals(emptyList<String>(), write(out, part("b", big), part("a", ByteArray(0)), part("c/d", "x".toByteArray())))
        val back = read(out.toByteArray())
        assertEquals(listOf("b", "a", "c/d"), back.keys.toList())
        assertArrayEquals(big, back["b"])
        assertEquals(0, back["a"]!!.size)
    }

    @Test fun `every byte is told, and no more than its size is read`() {
        var n = 0L
        val out = ByteArrayOutputStream()
        ExportZip.write(out, listOf(part("a", ByteArray(200_000)), part("b", ByteArray(50), 20)), 0, true, false, { n += it }, { false })
        assertEquals(200_020L, n)
        assertEquals(20, read(out.toByteArray())["b"]!!.size)
    }

    @Test fun `what is not to be compressed is not`() {
        val text = ByteArray(1_000_000)
        val small = ByteArrayOutputStream().also { write(it, part("a", text)) }
        val large = ByteArrayOutputStream().also { write(it, part("a", text), compress = false) }
        assertTrue("${small.size()}", small.size() < 20_000)
        assertTrue("${large.size()}", large.size() > 1_000_000)
        assertArrayEquals(text, read(large.toByteArray())["a"])
    }

    /** Gives [n] bytes, and then fails. */
    private class Failing(private val n: Int) : InputStream() {
        private var at = 0
        override fun read(): Int = if (at++ < n) 'x'.code else throw IOException("com.private.app")
        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (at >= n) throw IOException("com.private.app")
            val k = minOf(len, n - at)
            b.fill('x'.code.toByte(), off, off + k)
            at += k
            return k
        }
    }

    @Test fun `a part that cannot be read to its end ends there, and the rest goes on`() {
        for (n in listOf(0, 1, 70_000)) {
            val out = ByteArrayOutputStream()
            val early = write(out, ZipPart("a", 100_000) { Failing(n) }, part("b", "b".toByteArray()))
            assertEquals(listOf("a"), early)
            val back = read(out.toByteArray())
            assertEquals(n, back["a"]!!.size)
            assertEquals("b", back["b"]!!.toString(Charsets.UTF_8))
        }
        val out = ByteArrayOutputStream()
        assertEquals("shorter than it was", listOf("a"), write(out, part("a", ByteArray(5), 10), part("b", ByteArray(1))))
        assertEquals("one that cannot be opened", listOf("a"), write(ByteArrayOutputStream(), ZipPart("a", 5) { throw IOException() }))
    }

    @Test fun `where it must be whole, that is a failure`() {
        assertThrows(IOException::class.java) { write(ByteArrayOutputStream(), ZipPart("a", 10) { Failing(5) }, whole = true) }
        assertThrows(IOException::class.java) { write(ByteArrayOutputStream(), part("a", ByteArray(5), 10), whole = true) }
        assertThrows(IOException::class.java) { write(ByteArrayOutputStream(), ZipPart("a", 5) { throw IOException() }, whole = true) }
    }

    @Test fun `what is written to fails at any byte, and that is thrown`() {
        val whole = ByteArrayOutputStream().also { write(it, part("a", ByteArray(3_000) { i -> (i * i).toByte() }), part("b", ByteArray(5))) }.size()
        for (limit in (0 until whole step 97) + (whole - 1)) {
            val out = object : OutputStream() {
                var left = limit
                override fun write(b: Int) { if (left-- <= 0) throw IOException("full") }
            }
            try {
                write(out, part("a", ByteArray(3_000) { i -> (i * i).toByte() }), part("b", ByteArray(5)))
                fail("$limit of $whole")
            } catch (_: IOException) {
            }
        }
    }

    @Test fun `it stops in the middle, and at the end`() {
        for (after in listOf(0, 3, 10)) {
            var asked = 0
            assertThrows("$after", Stopped::class.java) {
                write(ByteArrayOutputStream(), part("a", ByteArray(2_000_000)), part("b", ByteArray(1)), stopped = { asked++ >= after })
            }
        }
    }

    @Test fun `it leaves what it writes to open`() {
        var closed = false
        val out = object : ByteArrayOutputStream() {
            override fun close() { closed = true }
        }
        write(out, part("a", ByteArray(1)))
        assertEquals(false, closed)
        assertNull(null, runCatching { write(out, part("a", ByteArray(1)), stopped = { true }) }.getOrNull())
        assertEquals(false, closed)
    }
}
