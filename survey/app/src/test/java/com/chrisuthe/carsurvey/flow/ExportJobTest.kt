package com.chrisuthe.carsurvey.flow

import com.chrisuthe.carsurvey.core.DeviceParts
import com.chrisuthe.carsurvey.core.ExportSpace
import com.chrisuthe.carsurvey.core.Lack
import com.chrisuthe.carsurvey.core.Outcome
import com.chrisuthe.carsurvey.core.Part
import com.chrisuthe.carsurvey.core.Recorded
import com.chrisuthe.carsurvey.core.SectionId
import com.chrisuthe.carsurvey.core.Stopped
import com.chrisuthe.carsurvey.core.UsageLines
import com.chrisuthe.carsurvey.core.UsageNamed
import com.chrisuthe.carsurvey.core.VendorPackage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.rules.TemporaryFolder
import org.junit.rules.Timeout
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.zip.ZipFile

/** The export through real files: what a tester would have in hand. */
class ExportJobTest {
    private val tmp = TemporaryFolder()
    @get:Rule val rules: RuleChain = RuleChain.outerRule(tmp).around(Timeout.seconds(90))

    private val dir by lazy { tmp.newFolder("survey") }
    private val out by lazy { tmp.newFolder("downloads") }
    private val apks by lazy { tmp.newFolder("apks") }
    private val original = 1507707
    private val other = 1573243

    private inner class FakeUnit : ExportUnit {
        val said = ArrayList<String>()
        var deviceOf: () -> DeviceReading = { reading() }
        override var idNow: Int? = original
        override var problems: List<String> = listOf("bus: bind SecurityException")
        val told = ArrayList<String>()
        override fun problem(text: String) { told += text }
        var secondOf: (String) -> ExportUnit.Second? = { null }
        override fun second(name: String) = secondOf(name)
        var toldFails = false
        var onTold: () -> Unit = {}
        override var toldProblems: Set<String> = emptySet()
            get() = if (toldFails) throw IllegalStateException("secret") else field.also { onTold() }
        var flushed = true
        override var wallMs = 1_795_961_159_000
        override var freeBytes = Long.MAX_VALUE
        var targetOf: (String) -> Target = { FileTarget(out, it) { n -> "content://x/$n" } }
        var delete: (String) -> Unit = {}
        override fun device(stopped: () -> Boolean) = deviceOf().also { said += "device" }
        override fun flushLog(timeoutMs: Long) = flushed.also { said += "flush $timeoutMs" }
        override fun target(name: String) = targetOf(name).also { said += "target $name" }
        override fun removeLeftovers() { said += "leftovers"; FileTarget.removeLeftovers(out) }
        override fun vendorFiles(name: String) = File(apks, name).listFiles()!!.sorted()
        override fun input(uri: String): InputStream = File(out, uri.substringAfterLast('/')).inputStream()
        override fun output(uri: String): OutputStream = File(tmp.root, uri).outputStream()
        var lengthOf: (String) -> Long? = { File(tmp.root, it).length() }
        override fun length(uri: String): Long? = lengthOf(uri).also { said += "length $uri" }
        override var sharesRemembered = false
        override fun delete(uri: String) { said += "delete $uri"; delete.invoke(uri) }
    }

    private fun reading(vararg packages: VendorPackage) = DeviceReading(
        DeviceParts().apply { part("build") { mapOf("MODEL" to "X") }; part("cameras") { throw SecurityException("com.private.app") } },
        packages.toList(), "Android 13 X", "768x1024",
    )

    private fun vendor(name: String, sha: String? = "ab", vararg files: Pair<String, Int>) = VendorPackage(name, "1", 1, 1, sha, null, 1, 1).also {
        val d = File(apks, name).apply { mkdirs() }
        for ((f, size) in files) File(d, f).writeBytes(ByteArray(size) { i -> (i * i / 7).toByte() })
    }

    private val unit = FakeUnit()
    private var executor: Executor = Executor { it.run() }
    private val store by lazy { ProgressStore(dir, executor).also { it.load() } }
    private val last by lazy { LastExport(dir) }
    private val job by lazy { ExportJob(unit, store, dir, last) }
    private val work = Work()

    private fun put(name: String, text: String) = File(dir, name).writeText(text)
    private fun some() {
        put("steps.jsonl", "{\"step\":\"a\"}\n")
        put("events.jsonl", "{\"t\":1,\"w\":2,\"m\":0,\"c\":34,\"s\":[\"MCU 1\"]}\n{\"t\":1,\"w\":2,\"m\":7,\"c\":1005,\"s\":[\"BOX 1\"]}\n")
    }

    /** What the page said, if nothing has changed since. */
    private fun page(d: DeviceReading, usage: UsageNamed? = Recorded.open(dir).use { it[Part.USAGE]?.usageNamed() }) =
        Contents(emptyList(), emptyList(), usage, emptyList(), d)

    private fun save(vararg vendor: String) = job.save(page(unit.deviceOf()), vendor.toSet(), work)
    private fun saved(vararg vendor: String) = save(*vendor) as SaveResult.Done
    private val main = "carsurvey-${java.time.format.DateTimeFormatter.ofPattern("yyyyMMdd-HHmm").format(java.time.Instant.ofEpochMilli(1_795_961_159_000).atZone(java.time.ZoneId.systemDefault()))}.zip"
    private val vendorName = main.replace("carsurvey-", "carsurvey-vendor-")

    private fun zip(name: String = main): Map<String, String> = ZipFile(File(out, name)).use { z ->
        z.entries().toList().associate { it.name to z.getInputStream(it).readBytes().toString(Charsets.UTF_8) }
    }

    private fun zipped(): Map<String, String> {
        assertNotNull(saved())
        return zip()
    }

    /** One object on one line, as far as these tests make them. */
    private fun parses(line: String): Boolean {
        var i = 0
        fun value(): Boolean {
            when (line.getOrNull(i)) {
                '{', '[' -> {
                    val close = if (line[i] == '{') '}' else ']'
                    val isMap = close == '}'
                    i++
                    if (line.getOrNull(i) == close) { i++; return true }
                    while (true) {
                        if (isMap) { if (line.getOrNull(i) != '"' || !value() || line.getOrNull(i++) != ':') return false }
                        if (!value()) return false
                        when (line.getOrNull(i++)) { ',' -> continue; close -> return true; else -> return false }
                    }
                }
                '"' -> {
                    i++
                    while (true) when (line.getOrNull(i++)) { null -> return false; '\\' -> i++; '"' -> return true; else -> Unit }
                }
                else -> {
                    val m = Regex("-?[0-9.eE+-]+|true|false|null").matchAt(line, i) ?: return false
                    i = m.range.last + 1
                    return true
                }
            }
        }
        return value() && i == line.length
    }

    private fun problems(report: String) = report.substringAfter("== Problems ==\n").substringBefore("\n\n").lines()

    // What earlier processes said of themselves

    private fun told(text: String) = "{\"t\":1,\"w\":2,\"step\":\"problem\",\"kind\":\"SIGNAL\",\"text\":\"$text\"}\n"

    @Test fun `the problems of earlier processes are in the report, behind this one's`() {
        some()
        put("steps.jsonl", told("gps: SecurityException") + "{\"step\":\"a\"}\n" + told("engine: Error") + told("bus: bind SecurityException"))
        unit.toldProblems = setOf("bus: bind SecurityException")
        unit.problems = listOf("bus: bind SecurityException")
        val lines = problems(zipped()["report.txt"]!!)
        assertEquals("bus: bind SecurityException", lines.first())
        assertEquals(listOf("earlier: gps: SecurityException", "earlier: engine: Error"), lines.filter { "earlier" in it })
        assertEquals("and as they are in the steps", 3, zip()["steps.jsonl"]!!.lines().count { "\"problem\"" in it })
    }

    @Test fun `at most 50 of them`() {
        some()
        put("steps.jsonl", (1..80).joinToString("") { told("p$it") })
        val lines = problems(zipped()["report.txt"]!!).filter { "earlier" in it }
        assertEquals((31..80).map { "earlier: p$it" }, lines)
    }

    @Test fun `without any there is nothing of them`() {
        some()
        assertFalse("earlier" in zipped()["report.txt"]!!)
    }

    @Test fun `only what is copied is read`() {
        some()
        put("steps.jsonl", told("a") + told("b").dropLast(1))
        assertEquals(listOf("earlier: a"), problems(zipped()["report.txt"]!!).filter { "earlier" in it })
    }

    @Test fun `what this process told of may fail to be known, and the rest is written`() {
        some()
        put("steps.jsonl", told("a"))
        unit.toldFails = true
        val lines = problems(zipped()["report.txt"]!!)
        assertTrue("$lines", "steps.jsonl: IllegalStateException" in lines)
        assertEquals(listOf("report.txt", "device.json", "steps.jsonl", "events.jsonl"), zip().keys.toList())
    }

    @Test fun `stopped while they are read is stopped`() {
        some()
        put("steps.jsonl", told("a"))
        unit.onTold = { work.stopped = true }
        assertEquals(SaveResult.Stopped, save())
        assertEquals(emptyList<String>(), out.list()!!.toList())
    }

    // What is inside

    @Test fun `the six, in their order, and nothing that lies beside them`() {
        some()
        put("usage.jsonl", "{\"t\":1}\n"); put("crash.txt", "crash: version 1\n")
        for (note in listOf("one", "a note")) store.mark(SectionId.NOTES, "notes", Outcome.DONE, mapOf("note" to note))
        for (n in listOf(
            "usage.jsonl.tmp", "crash.txt.tmp", "press", "press.tmp", "last.tmp", "export", "export.tmp", "progress.tmp", "progress.tmp2", "events.jsonl.bak", "x.txt",
        )) put(n, "SECRET\n")
        assertTrue(File(dir, "progress").isFile && File(dir, "progress.bak").isFile)
        val done = saved()
        assertEquals(listOf("report.txt", "device.json", "steps.jsonl", "events.jsonl", "usage.jsonl", "crash.txt"), zip().keys.toList())
        assertFalse(zip().toString(), "SECRET" in zip().toString())
        assertEquals(SavedFile(main, "content://x/$main", File(out, main).length()), done.main)
        assertEquals(listOf<Any>(emptyList<Lack>(), emptyList<Part>(), VendorResult.NotAsked), listOf(done.lacks, done.early, done.vendor))
        assertEquals(listOf(main), out.list()!!.toList())
        assertEquals("what they are in the zip", File(dir, "events.jsonl").readText(), zip()["events.jsonl"])
        assertTrue(zip()["report.txt"]!!, "note: a note" in zip()["report.txt"]!!)
    }

    @Test fun `torn, empty and missing ones, and every line that is there parses`() {
        put("steps.jsonl", "{\"step\":\"a\",\"t\":1}\n{\"step\":\"b\",\"i\":[1,2]}\n{\"step\":\"c\",\"te")
        put("usage.jsonl", "")
        val done = saved()
        val z = zip()
        assertEquals(listOf("report.txt", "device.json", "steps.jsonl", "usage.jsonl"), z.keys.toList())
        assertEquals("{\"step\":\"a\",\"t\":1}\n{\"step\":\"b\",\"i\":[1,2]}\n", z["steps.jsonl"])
        assertEquals("", z["usage.jsonl"])
        for ((name, text) in z) if (name.endsWith(".jsonl")) for (l in text.lines().filter { it.isNotEmpty() }) assertTrue(l, parses(l))
        assertTrue(z["device.json"]!!, parses(z["device.json"]!!))
        assertFalse("the check itself", parses("{\"a\":1") || parses("{\"a\"}") || parses("{}x"))
        assertEquals(listOf(Lack(Part.EVENTS, null)), done.lacks)
        assertTrue(z["report.txt"]!!, "events.jsonl: missing" in problems(z["report.txt"]!!))
    }

    @Test fun `a line that a kill cut short in the middle is there byte for byte, and those around it parse`() {
        some()
        val all = "{\"a\":1}\n{\"b\":[1,\n{\"c\":3}\n"
        put("events.jsonl", all)
        val lines = zipped()["events.jsonl"]!!
        assertEquals(all, lines)
        assertEquals(listOf(true, false, true), lines.trimEnd().lines().map(::parses))
    }

    /** How much memory this thread ever asked for. The classes are not among those that Android has. */
    private fun allocated(): Long {
        val bean = Class.forName("java.lang.management.ManagementFactory").getMethod("getThreadMXBean").invoke(null)
        return Class.forName("com.sun.management.ThreadMXBean").getMethod("getCurrentThreadAllocatedBytes").invoke(bean) as Long
    }

    @Test fun `30 MB of events are not held in memory`() {
        put("steps.jsonl", "{}\n")
        File(dir, "events.jsonl").outputStream().buffered().use { o ->
            val line = ("{\"t\":1,\"w\":2,\"raw\":1019,\"type\":33,\"len\":8,\"p\":\"" + "0123456789ABCDEF".repeat(8) + "\",\"ch\":true}\n").toByteArray()
            repeat(30 * 1024 * 1024 / line.size + 1) { o.write(line) }
            o.write("{\"torn".toByteArray())
        }
        val whole = File(dir, "events.jsonl").length() - 6
        assertTrue("$whole", whole > 30 * 1024 * 1024)
        saved() // Everything is loaded now.
        val before = allocated()
        saved()
        val asked = allocated() - before
        assertEquals(whole, work.total - zipped().filterKeys { it != "events.jsonl" }.values.sumOf { it.toByteArray().size })
        assertEquals(whole, ZipFile(File(out, main)).use { z -> z.getEntry("events.jsonl").size })
        assertTrue("$asked", asked < 10 * 1024 * 1024)
        assertEquals(whole, work.done - zipped().filterKeys { it != "events.jsonl" }.values.sumOf { it.toByteArray().size })
    }

    @Test fun `the report says what is known, with every problem`() {
        some()
        File(dir, "crash.txt").mkdir()
        unit.deviceOf = { reading(vendor("com.syu.ms", "ab")) }
        unit.flushed = false
        store.mark(SectionId.CURRENT, "snapshot", Outcome.DONE, emptyMap())
        val r = zipped()["report.txt"]!!
        for (s in listOf("Build: Android 13 X", "Display: 768x1024", "MCU: MCU 1", "Box version: BOX 1", "com.syu.ms: version 1, sha256 ab, DIFFERENT from ours")) {
            assertTrue("$s\n$r", s in r)
        }
        val p = problems(r)
        for (s in listOf("bus: bind SecurityException", "device: cameras SecurityException", "log: not all of it was on the disk in time")) assertTrue("$s $p", s in p)
        assertTrue("$p", p.any { it.startsWith("crash.txt: ") })
        assertFalse(r, "com.private" in r)
        assertEquals("once each", p.distinct(), p)
    }

    @Test fun `device_json has the ids of each section, the one now, and what the car's parts say they are`() {
        some()
        store.await().apply { seenId(SectionId.CURRENT, original); seenId(SectionId.CURRENT, 25); seenId(SectionId.run("cts_h"), other); seenId(SectionId.AUDIO, 25) }
        store.setProfile("cts-bnr")
        val d = zipped()["device.json"]!!
        assertTrue(d, d.startsWith("{\"build\":{\"MODEL\":\"X\"},\"cameras\":{\"error\":\"SecurityException\"},"))
        assertTrue(d, "\"ids\":{\"run:current\":[1507707,25],\"run:cts_h\":[1573243],\"audio\":[25]}" in d)
        assertTrue(d, "\"idNow\":1507707" in d && "\"mcu\":\"MCU 1\"" in d && "\"box\":\"BOX 1\"" in d)
        unit.idNow = null
        put("events.jsonl", "")
        assertTrue(zipped()["device.json"]!!, "\"idNow\":null" in zip()["device.json"]!! && "\"mcu\":null,\"box\":null" in zip()["device.json"]!!)
        assertTrue(zip()["report.txt"]!!, "MCU: not reported" in zip()["report.txt"]!!)
    }

    @Test fun `the warning hangs on the id now alone`() {
        some()
        store.await().apply {
            originalId = original
            seenId(SectionId.CURRENT, original)
            seenId(SectionId.run("cts_h"), other)
            mark(SectionId.run("cts_h"), "snapshot", Outcome.DONE, emptyMap())
            setRestored(SectionId.run("cts_h"), com.chrisuthe.carsurvey.core.Restored.VERIFIED)
        }
        unit.idNow = original
        assertFalse(zipped()["report.txt"]!!, "WARNING" in zip()["report.txt"]!!)
        unit.idNow = null
        assertFalse("another id before, and none now, and it was seen to be back", "WARNING" in zipped()["report.txt"]!!)
        unit.idNow = other
        assertTrue("WARNING: the CAN setting is not the original one." in zipped()["report.txt"]!!)
        assertTrue(zip()["report.txt"]!!, "Reported by the box now: 1573243 " in zip()["report.txt"]!! && "1507707, " !in zip()["report.txt"]!!.substringAfter("Reported by").lines().first())
    }

    @Test fun `a stale id does not decide about the warning`() {
        some()
        store.await().apply { originalId = original; seenId(SectionId.CURRENT, original); seenId(SectionId.run("cts_h"), other) }
        store.setProfile("cts-bnr")
        unit.idNow = null
        assertTrue("WARNING: the original CAN setting may not have been put back." in zipped()["report.txt"]!!)
        assertFalse("Reported by the box now" in zip()["report.txt"]!!)
    }

    // What it waits for, and what fails beside it

    @Test fun `the log is flushed before the files are looked at`() {
        some()
        unit.said.clear()
        unit.targetOf = { n -> assertTrue("leftovers first", "leftovers" in unit.said); FileTarget(out, n) { it } }
        saved()
        assertEquals("flush 5000", unit.said.first())
    }

    @Test fun `what is queued at the store comes first`() {
        some()
        val single = Executors.newSingleThreadExecutor()
        try {
            executor = single
            store.await()
            val go = CountDownLatch(1)
            single.execute { go.await() }
            store.mark(SectionId.NOTES, "notes", Outcome.DONE, mapOf("note" to "settled before"))
            Thread { Thread.sleep(200); go.countDown() }.start()
            assertTrue("settled before" in zipped()["report.txt"]!!)
        } finally {
            single.shutdownNow()
        }
    }

    @Test fun `a store that hangs can be given up`() {
        some()
        val single = Executors.newSingleThreadExecutor()
        val go = CountDownLatch(1)
        try {
            executor = single
            store.await()
            single.execute { go.await() }
            Thread { Thread.sleep(200); work.stopped = true }.start()
            assertEquals(SaveResult.Stopped, save())
            assertEquals(emptyList<String>(), out.list()!!.toList())
        } finally {
            go.countDown()
            single.shutdown()
            assertTrue(single.awaitTermination(10, TimeUnit.SECONDS))
        }
    }

    @Test fun `a progress that could not be read gives a report that says so`() {
        some()
        put("progress", "torn")
        val r = zipped()["report.txt"]!!
        assertTrue(r, "progress: could not be read" in problems(r))
        assertTrue(r, "Build: Android 13 X" in r)
    }

    @Test fun `one that could not even be loaded does too`() {
        some()
        val bad = object : File(dir.path) { override fun mkdirs(): Boolean = throw SecurityException("com.private.app") }
        val st = ProgressStore(bad, Executor { it.run() }).also { it.load() }
        assertTrue(ExportJob(unit, st, dir, last).save(page(unit.deviceOf()), emptySet(), work) is SaveResult.Done)
        val r = zip()["report.txt"]!!
        assertTrue(r, "The saved answers could not be read." in problems(r))
        assertTrue(r, "Build: Android 13 X" in r && "MCU: MCU 1" in r)
        assertTrue(zip()["device.json"]!!, "\"ids\":{}" in zip()["device.json"]!!)
        assertFalse(r, "com.private" in r)
        assertEquals("and nothing is written for it", listOf("events.jsonl", "export", "steps.jsonl"), dir.list()!!.sorted())
    }

    @Test fun `one that throws in the middle fails nothing around it`() {
        some()
        val p = store.await()
        for (name in listOf("added", "seen", "problemSet", "entries")) {
            val f = p.javaClass.getDeclaredField(name).apply { isAccessible = true }
            val was = f.get(p)
            f.set(p, null)
            try {
                assertTrue(name, save() is SaveResult.Done)
                val r = zip()["report.txt"]!!
                assertTrue("$name\n$r", "Build: Android 13 X" in r)
                assertTrue("$name\n$r", "NullPointerException" in r)
                assertTrue(name, parses(zip()["device.json"]!!))
            } finally {
                f.set(p, was)
            }
        }
    }

    @Test fun `nor does Android's side that throws`() {
        some()
        val broken = object : ExportUnit by unit {
            override val idNow: Int? get() = throw SecurityException()
            override val problems: List<String> get() = throw SecurityException()
            override fun flushLog(timeoutMs: Long): Boolean = throw SecurityException()
            override fun removeLeftovers(): Unit = throw SecurityException("com.private.app")
        }
        assertTrue(ExportJob(broken, store, dir, last).save(page(reading()), emptySet(), work) is SaveResult.Done)
        assertTrue(problems(zip()["report.txt"]!!).toString(), problems(zip()["report.txt"]!!).any { "SecurityException" in it })
        assertFalse("com.private" in zip()["report.txt"]!!)
    }

    // The list before it

    @Test fun `the list has what is there with its size, and begins nothing`() {
        some()
        put("usage.jsonl", UsageLines(true, "own").apply { event(1, 1, "private.app") }.lines(1, 2, 3, true).joinToString("") { it + "\n" } + "torn")
        unit.deviceOf = { reading(vendor("com.syu.ms", "ab", "base.apk" to 1_000, "split_a.apk" to 500), vendor("com.syu.radio", "x", "base.apk" to 9)) }
        val c = job.list(work)!!
        assertEquals(listOf(Part.REPORT, Part.DEVICE, Part.STEPS, Part.EVENTS, Part.USAGE), c.parts.map { it.first })
        assertEquals(listOf(13L, File(dir, "events.jsonl").length(), File(dir, "usage.jsonl").length() - 4), c.parts.drop(2).map { it.second })
        assertTrue(c.parts.take(2).all { it.second > 10 })
        assertEquals(UsageNamed.ALL, c.usage)
        assertEquals(listOf(Contents.Offer("com.syu.ms", 1_500)), c.offered)
        assertEquals(emptyList<Lack>(), c.lacks)
        assertEquals(emptyList<String>(), out.list()!!.toList())
        assertFalse(unit.said.toString(), unit.said.any { it.startsWith("target") || it == "leftovers" })
        put("usage.jsonl", "{}\n")
        assertEquals(UsageNamed.UNKNOWN, job.list(work)!!.usage)
    }

    private fun used(all: Boolean, n: Int = 2) = UsageLines(all, "own").apply { repeat(n) { event(1L + it, 1, "private.app") } }
        .lines(1, 2, 3, true).joinToString("") { it + "\n" }

    @Test fun `what the page said of the app names must be so of the file that is copied`() {
        some()
        val torn = used(false).dropLast(1) // Its last line is dropped, and with it what it says.
        val versions = listOf(null, used(false), used(true), torn, "{}\n")
        for (before in versions) for (after in versions) {
            fun put(t: String?) { if (t == null) File(dir, "usage.jsonl").delete() else put("usage.jsonl", t) }
            put(before)
            val page = job.list(work)!!
            put(after)
            unit.said.clear()
            val named = Recorded.open(dir).use { it[Part.USAGE]?.usageNamed() }
            val r = job.save(page, emptySet(), work)
            if (page.usage == named) {
                assertEquals("$before $after", named, (r as SaveResult.Done).usage)
                assertEquals(after != null, "usage.jsonl" in zip().keys)
                File(out, main).delete()
                File(dir, "export").delete()
            } else {
                assertEquals("$before\n$after", SaveResult.Changed, r)
                assertEquals(emptyList<String>(), out.list()!!.toList())
                assertFalse(unit.said.toString(), unit.said.any { it.startsWith("target") || it == "leftovers" })
                assertNull(last.read())
            }
        }
    }

    @Test fun `the list says of a file that is not there that there is none`() {
        some()
        assertNull(job.list(work)!!.usage)
        File(dir, "usage.jsonl").mkdir()
        assertNull("nor of one that cannot be read", job.list(work)!!.usage)
    }

    @Test fun `what is put in its place after it was compared is not what is copied`() {
        some()
        put("usage.jsonl", used(false))
        unit.targetOf = { n ->
            put("new", used(true))
            java.nio.file.Files.move(File(dir, "new").toPath(), File(dir, "usage.jsonl").toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING)
            FileTarget(out, n) { it }
        }
        assertEquals(UsageNamed.REPLACED, saved().usage)
        assertFalse("private.app" in zip()["usage.jsonl"]!!)
    }

    @Test fun `no file of a package that could be measured, no offer`() {
        some()
        unit.deviceOf = { reading(vendor("com.syu.ms", "ab", "base.apk" to 5), VendorPackage("com.syu.air", "1", 1, 1, "x", null, 1, 1)) }
        assertEquals("the one whose files are not there", listOf("com.syu.ms"), job.list(work)!!.offered.map { it.name })
    }

    @Test fun `a list that fails or is stopped is none`() {
        some()
        unit.deviceOf = { throw IOException() }
        assertNull(job.list(work))
        unit.deviceOf = { work.stopped = true; reading() }
        assertNull(job.list(work))
    }

    // Space

    @Test fun `too little space, and nothing is begun`() {
        some()
        val needed = ExportSpace.forMain(0)
        unit.freeBytes = needed
        val r = save() as SaveResult.NoSpace
        assertTrue("${r.needed}", r.needed in needed + 1..needed + 10_000)
        assertEquals(needed, r.free)
        assertEquals(emptyList<String>(), out.list()!!.toList())
        assertFalse(unit.said.toString(), unit.said.any { it.startsWith("target") })
        assertNull(last.read())
        unit.freeBytes = r.needed
        assertTrue(save() is SaveResult.Done)
    }

    @Test fun `for both it is asked for before either is begun`() {
        some()
        unit.deviceOf = { reading(vendor("com.syu.ms", "ab", "base.apk" to 3_000_000)) }
        unit.freeBytes = ExportSpace.forMain(10_000) + ExportSpace.forVendor(2_000_000)
        val r = save("com.syu.ms") as SaveResult.NoSpace
        assertTrue("${r.needed}", r.needed > ExportSpace.forMain(0) + ExportSpace.forVendor(3_000_000))
        assertEquals(emptyList<String>(), out.list()!!.toList())
        assertTrue("without it there is enough", save() is SaveResult.Done)
    }

    // The unit maker's files

    @Test fun `the unit maker's files go into a second file, whole, and never into the first`() {
        some()
        unit.deviceOf = { reading(vendor("com.syu.ms", "ab", "base.apk" to 5_000, "split_a.apk" to 300), vendor("com.syu.air", null, "air.apk" to 7)) }
        val done = saved("com.syu.ms", "com.syu.air")
        assertEquals(VendorResult.Saved(SavedFile(vendorName, "content://x/$vendorName", File(out, vendorName).length())), done.vendor)
        ZipFile(File(out, vendorName)).use { z ->
            assertEquals(listOf("com.syu.air/air.apk", "com.syu.ms/base.apk", "com.syu.ms/split_a.apk"), z.entries().toList().map { it.name }.sorted())
            assertEquals(5_000, z.getInputStream(z.getEntry("com.syu.ms/base.apk")).readBytes().size)
        }
        assertTrue("not compressed", File(out, vendorName).length() > 5_300)
        assertTrue(zip().keys.toString(), zip().keys.none { "apk" in it || "syu" in it })
        assertEquals(LastExport.Info(unit.wallMs, main, vendorName), last.read())
    }

    @Test fun `only what is offered, whatever is asked for`() {
        some()
        val ours = "2171900b8fe50b4ce2598e06813d4b15c0f25fc24d9dc1770615fb4e1484d8f1"
        unit.deviceOf = { reading(vendor("com.syu.ms", ours, "base.apk" to 5), vendor("com.syu.radio", "x", "base.apk" to 5), vendor("com.private.app", "x", "base.apk" to 5)) }
        assertEquals(VendorResult.NotAsked, saved("com.syu.ms", "com.syu.radio", "com.private.app", "com.syu.canbus").vendor)
        assertEquals(listOf(main), out.list()!!.toList())
        assertEquals(VendorResult.NotAsked, job.saveVendor(unit.deviceOf(), SavedFile(main, "", 1), setOf("com.private.app"), work))
    }

    @Test fun `if they fail the first file stays, and they can be tried again alone`() {
        some()
        unit.deviceOf = { reading(vendor("com.syu.ms", "ab", "base.apk" to 5_000)) }
        unit.targetOf = { n -> if ("vendor" in n) failing(n) else FileTarget(out, n) { "content://x/$it" } }
        val done = saved("com.syu.ms")
        assertEquals(VendorResult.Failed("IOException"), done.vendor)
        assertEquals(listOf(main), out.list()!!.toList())
        assertEquals(LastExport.Info(unit.wallMs, main, null), last.read())
        val stamp = File(out, main).readBytes().toList()
        unit.targetOf = { FileTarget(out, it) { n -> "content://x/$n" } }
        unit.wallMs += 600_000
        val again = job.saveVendor(unit.deviceOf(), done.main, setOf("com.syu.ms"), work) as VendorResult.Saved
        assertEquals(stamp, File(out, main).readBytes().toList())
        assertEquals("when the first was saved is when it was saved", LastExport.Info(unit.wallMs - 600_000, main, again.file.name), last.read())
        unit.freeBytes = 5
        assertEquals(VendorResult.NoSpace(ExportSpace.forVendor(5_000), 5), job.saveVendor(unit.deviceOf(), done.main, setOf("com.syu.ms"), work))
    }

    @Test fun `one that cannot be read to its end is not saved at all`() {
        some()
        unit.deviceOf = { reading(vendor("com.syu.ms", "ab", "base.apk" to 5_000)) }
        val shorter = object : ExportUnit by unit {
            override fun vendorFiles(name: String) = unit.vendorFiles(name).map { f ->
                object : File(f.path) { override fun length() = 6_000L }
            }
        }
        val r = ExportJob(shorter, store, dir, last).save(page(unit.deviceOf()), setOf("com.syu.ms"), work) as SaveResult.Done
        assertEquals(VendorResult.Failed("IOException"), r.vendor)
        assertEquals(listOf(main), out.list()!!.toList())
    }

    @Test fun `stopped while they are written, the first file stays`() {
        some()
        unit.deviceOf = { reading(vendor("com.syu.ms", "ab", "base.apk" to 5_000)) }
        unit.targetOf = { n -> if ("vendor" in n) work.stopped = true; FileTarget(out, n) { it } }
        assertEquals(VendorResult.Stopped, saved("com.syu.ms").vendor)
        assertEquals(listOf(main), out.list()!!.toList())
    }

    // What fails, and what is stopped

    private fun failing(name: String, at: Int = 50, close: Boolean = false) = object : Target by FileTarget(out, name, { it }) {
        private val real = FileTarget(out, name) { it }
        override fun open(): OutputStream = real.open().let { o ->
            object : OutputStream() {
                var n = 0
                override fun write(b: Int) { if (n++ >= at) throw IOException("full") else o.write(b) }
                override fun close() { o.close(); if (close) throw IOException("full") }
            }
        }
    }

    @Test fun `what fails while it is written leaves nothing, and is not the last export`() {
        some()
        for ((at, close) in listOf(0 to false, 300 to false, Int.MAX_VALUE to true)) {
            unit.targetOf = { failing(it, at, close) }
            assertEquals(SaveResult.Failed("IOException"), save())
            assertEquals(emptyList<String>(), out.list()!!.toList())
            assertNull(last.read())
        }
        unit.targetOf = { throw SecurityException() }
        assertEquals(SaveResult.Failed("SecurityException"), save())
        unit.targetOf = { throw OutOfMemoryError() }
        assertEquals(SaveResult.Failed("OutOfMemoryError"), save())
    }

    @Test fun `a stop at any point leaves nothing`() {
        some()
        work.stopped = true
        assertEquals(SaveResult.Stopped, save())
        work.stopped = false
        unit.targetOf = { n -> work.stopped = true; FileTarget(out, n) { it } }
        assertEquals(SaveResult.Stopped, save())
        work.stopped = false
        val stops = object : ExportUnit by unit {
            override fun flushLog(timeoutMs: Long) = true.also { work.stopped = true }
        }
        assertEquals(SaveResult.Stopped, ExportJob(stops, store, dir, last).save(page(reading()), emptySet(), work))
        assertEquals(emptyList<String>(), out.list()!!.toList())
        assertNull(last.read())
    }

    @Test fun `a file that ends early is named, and the rest is there`() {
        some()
        // What is read of it fails half way, and not where it is opened.
        val events = File(dir, "events.jsonl")
        unit.targetOf = { n -> events.writeText(""); FileTarget(out, n) { it } }
        val done = saved()
        assertEquals(listOf(Part.EVENTS), done.early)
        assertEquals(listOf("report.txt", "device.json", "steps.jsonl", "events.jsonl"), zip().keys.toList())
    }

    @Test fun `what a killed export left goes before the next one`() {
        some()
        File(out, "carsurvey-20200101-0000.zip.tmp").writeText("half")
        File(out, "carsurvey-20200101-0000.zip").writeText("whole")
        saved()
        assertEquals(listOf("carsurvey-20200101-0000.zip", main).sorted(), out.list()!!.sorted())
    }

    @Test fun `it is the last export once it is there, also if that cannot be written down`() {
        some()
        saved()
        assertEquals(LastExport.Info(unit.wallMs, main, null), last.read())
        File(dir, "export").delete()
        File(dir, "export.tmp").mkdir()
        assertTrue(save() is SaveResult.Done)
    }

    @Test fun `what is recorded later is in the next one`() {
        some()
        zipped()
        File(dir, "steps.jsonl").appendText("{\"step\":\"later\"}\n")
        unit.wallMs += 60_000
        assertTrue(save() is SaveResult.Done)
        assertEquals(2, out.list()!!.size)
        assertTrue(zip(last.read()!!.main)["steps.jsonl"]!!.endsWith("{\"step\":\"later\"}\n"))
    }

    // Afterwards

    @Test fun `a copy, and one of a file that is gone`() {
        some()
        val f = saved().main
        assertTrue(job.isThere(f))
        assertEquals(CopyResult.COPIED, job.copy(f, "copy", work))
        assertEquals(File(out, main).readBytes().toList(), File(tmp.root, "copy").readBytes().toList())
        File(tmp.root, "copy").writeText("somebody's")
        File(out, main).delete()
        assertFalse(job.isThere(f))
        assertEquals(CopyResult.GONE, job.copy(f, "copy", work))
        assertFalse("it was not touched", "delete copy" in unit.said)
        assertEquals("somebody's", File(tmp.root, "copy").readText())
    }

    @Test fun `a copy that failed after it was begun is taken away, whatever was there before`() {
        some()
        val f = saved().main
        File(tmp.root, "copy").writeText("somebody's")
        assertEquals(CopyResult.FAILED, job.copy(f.copy(bytes = f.bytes + 1), "copy", work))
        assertTrue("delete copy" in unit.said)
        work.stopped = true
        unit.said.clear()
        assertEquals(CopyResult.STOPPED, job.copy(f, "other", work))
        assertFalse("one that was not begun is not", "delete other" in unit.said)
    }

    @Test fun `a place that nobody waits for goes only if it is known to be empty`() {
        val place = File(tmp.root, "place")
        place.writeText("somebody's")
        job.discard("place")
        assertEquals(listOf("length place"), unit.said)
        place.writeText("")
        job.discard("place")
        assertEquals("asked right before", listOf("length place", "length place", "delete place"), unit.said)
        for (l in listOf<(String) -> Long?>({ null }, { -1 }, { throw SecurityException() })) {
            unit.said.clear()
            unit.lengthOf = l
            job.discard("place")
            assertFalse(unit.said.toString(), "delete place" in unit.said)
        }
        unit.lengthOf = { 0 }
        unit.delete = { throw SecurityException() }
        job.discard("place")
        assertTrue("delete place" in unit.said)
    }

    @Test fun `where sharing needs it written down, and that fails, it cannot be shared`() {
        some()
        unit.deviceOf = { reading(vendor("com.syu.ms", "ab", "base.apk" to 5_000)) }
        fun both() = saved("com.syu.ms").let { listOf(it.main, (it.vendor as VendorResult.Saved).file).map { f -> f.shareable } }
        assertEquals(listOf(true, true), both())
        unit.sharesRemembered = true
        assertEquals(listOf(true, true), both())
        File(dir, "export").delete()
        File(dir, "export.tmp").mkdir()
        assertEquals(listOf(false, false), both())
        unit.sharesRemembered = false
        assertEquals("Downloads do not need it", listOf(true, true), both())
    }

    // The second way out

    private val own by lazy { tmp.newFolder("own") }

    /** A target that throws where it is told to. What it wrote goes when it is asked to. */
    private inner class Throws(name: String, private val at: String, private val what: () -> Throwable = { SecurityException("secret") }) : Target {
        private val real = FileTarget(out, name) { it }
        override fun open(): OutputStream {
            if (at == "insert") throw what()
            val stream = real.open()
            if (at == "open") { stream.close(); throw what() }
            if (at != "write") return stream
            return object : OutputStream() {
                override fun write(b: Int) = throw what()
                override fun close() = stream.close()
            }
        }

        override fun done(): Pair<String, String> { if (at == "publish") throw what(); return real.done() }
        override fun remove() = real.remove()
    }

    private fun second(n: String) = ExportUnit.Second(FileTarget(own, n) { "content://own/$it" }, "the/own/folder")

    @Test fun `if Downloads throws at any of the three points it is saved into the own folder, and that is said`() {
        some()
        for (at in listOf("make", "insert", "open", "publish")) {
            unit.told.clear()
            own.listFiles()!!.forEach { it.delete() }
            unit.targetOf = { n -> if (at == "make") throw SecurityException("secret") else Throws(n, at) }
            unit.secondOf = ::second
            val done = saved()
            assertEquals(at, "the/own/folder", done.main.folder)
            assertEquals(at, "content://own/$main", done.main.uri)
            assertTrue(at, done.main.shareable)
            assertEquals("$at: nothing is left in Downloads", emptyList<String>(), out.list()!!.toList())
            assertEquals(at, listOf(main), own.list()!!.toList())
            assertEquals(at, listOf("report.txt", "device.json", "steps.jsonl", "events.jsonl"), ZipFile(File(own, main)).use { z -> z.entries().toList().map { it.name } })
            assertEquals("$at: it is the last export, so that it may be shared", LastExport.Info(unit.wallMs, main, null), last.read())
            assertEquals(at, listOf("export: SecurityException"), unit.told)
        }
    }

    @Test fun `it goes there once, and if that throws too both are told and it failed`() {
        some()
        var seconds = 0
        unit.targetOf = { Throws(it, "insert") }
        unit.secondOf = { n -> seconds++; ExportUnit.Second(Throws(n, "open") { IllegalStateException("secret") }, "x") }
        assertEquals(SaveResult.Failed("IllegalStateException"), save())
        assertEquals(1, seconds)
        assertEquals(listOf("export: SecurityException", "export: IllegalStateException"), unit.told)
        assertEquals(emptyList<String>(), out.list()!!.toList())
        assertNull(last.read())
        unit.secondOf = { throw IOException("no storage") }
        assertEquals("there is no other place, so what Downloads said counts", SaveResult.Failed("SecurityException"), save())
        assertEquals("the next save tries Downloads first, as ever", 2, unit.said.count { it == "target $main" })
    }

    @Test fun `what fails while it is written does not go there, and neither does a stop`() {
        some()
        unit.secondOf = { throw AssertionError("asked") }
        unit.targetOf = { Throws(it, "write") { IOException("No space left on device") } }
        assertEquals(SaveResult.Failed("IOException"), save())
        assertEquals(listOf("export: IOException"), unit.told)
        unit.targetOf = { n -> object : Target by Throws(n, "none") { override fun done() = throw Stopped() } }
        assertEquals(SaveResult.Stopped, save())
    }

    @Test fun `a cancel between the two is a stop, and nothing is begun there`() {
        some()
        unit.secondOf = { throw AssertionError("asked") }
        for (at in listOf("insert", "open", "publish")) {
            work.stopped = false
            unit.targetOf = { Throws(it, at) { work.stopped = true; SecurityException() } }
            assertEquals(at, SaveResult.Stopped, save())
            assertEquals(at, emptyList<String>(), out.list()!!.toList())
        }
        work.stopped = false
        unit.targetOf = { Throws(it, "insert") }
        unit.secondOf = { n -> work.stopped = true; second(n) }
        assertEquals("while it is begun", SaveResult.Stopped, save())
        assertEquals(emptyList<String>(), own.list()!!.toList())
    }

    @Test fun `where there is no second way it failed, and says with what`() {
        some()
        unit.targetOf = { Throws(it, "insert") }
        assertEquals(SaveResult.Failed("SecurityException"), save())
        assertEquals(listOf("export: SecurityException"), unit.told)
    }

    @Test fun `it counts from the beginning there`() {
        some()
        var phase: Triple<Work.Phase, Long, Long>? = null
        unit.targetOf = { Throws(it, "publish") }
        unit.secondOf = { n -> second(n).let { s -> ExportUnit.Second(object : Target by s.target {
            override fun open() = s.target.open().also { phase = Triple(work.phase, work.total, work.done) }
        }, s.folder) } }
        saved()
        assertEquals(Work.Phase.SAVING, phase!!.first)
        assertTrue(phase.second > 0)
        assertEquals(0L, phase.third)
    }

    @Test fun `the unit maker's file goes the same way, with the first one or alone`() {
        some()
        unit.deviceOf = { reading(vendor("com.syu.ms", "ab", "base.apk" to 5_000)) }
        unit.secondOf = ::second
        for (at in listOf("insert", "open", "publish")) {
            own.listFiles()!!.forEach { it.delete() }
            unit.told.clear()
            unit.targetOf = { n -> if ("vendor" in n) Throws(n, at) else FileTarget(out, n) { "content://x/$it" } }
            val done = saved("com.syu.ms")
            assertNull(done.main.folder)
            assertEquals("the/own/folder", (done.vendor as VendorResult.Saved).file.folder)
            assertEquals(listOf(vendorName), own.list()!!.toList())
            assertEquals(listOf("export: SecurityException"), unit.told)
            assertEquals(LastExport.Info(unit.wallMs, main, vendorName), last.read())
            own.listFiles()!!.forEach { it.delete() }
            val again = job.saveVendor(unit.deviceOf(), done.main, setOf("com.syu.ms"), work) as VendorResult.Saved
            assertEquals("the/own/folder", again.file.folder)
        }
        unit.secondOf = { n -> ExportUnit.Second(Throws(n, "publish"), "x") }
        assertEquals(VendorResult.Failed("SecurityException"), saved("com.syu.ms").vendor)
        unit.targetOf = { n -> if ("vendor" in n) work.stopped = true; Throws(n, "insert") }
        unit.secondOf = ::second
        assertEquals(VendorResult.Stopped, saved("com.syu.ms").vendor)
    }

    @Test fun `there it can only be shared if it was written down`() {
        some()
        unit.deviceOf = { reading(vendor("com.syu.ms", "ab", "base.apk" to 5_000)) }
        File(dir, "export.tmp").mkdir()
        unit.sharesRemembered = false
        unit.targetOf = { n -> if ("vendor" in n) Throws(n, "insert") else FileTarget(out, n) { "content://x/$it" } }
        unit.secondOf = ::second
        val done = saved("com.syu.ms")
        assertTrue("from Downloads without", done.main.shareable)
        assertFalse((done.vendor as VendorResult.Saved).file.shareable)
    }

    @Test fun `each thing that fails is a problem line, the class and nothing else`() {
        some()
        unit.deviceOf = { throw SecurityException("secret") }
        assertNull(job.list(work))
        assertEquals("SecurityException", work.failed)
        assertEquals(listOf("export: SecurityException"), unit.told)
        unit.told.clear()
        unit.deviceOf = { reading() }
        val broken = object : ExportUnit by unit { override val freeBytes: Long get() = throw IOException("secret") }
        val job = ExportJob(broken, store, dir, last)
        assertEquals(SaveResult.Failed("IOException"), job.save(page(reading()), emptySet(), work))
        assertEquals(VendorResult.Failed("IOException"), job.saveVendor(reading(), SavedFile(main, "", 1), setOf("x"), work))
        assertEquals(listOf("export: IOException", "export: IOException"), unit.told)
        unit.told.clear()
        work.stopped = true
        assertNull(job.list(work))
        assertEquals("a stop is none", emptyList<String>(), unit.told)
        val mute = object : ExportUnit by broken { override fun problem(text: String) = throw IllegalStateException() }
        work.stopped = false
        assertEquals(SaveResult.Failed("IOException"), ExportJob(mute, store, dir, last).save(page(reading()), emptySet(), work))
    }

    @Test fun `what it is doing is seen`() {
        some()
        unit.deviceOf = { reading(vendor("com.syu.ms", "ab", "base.apk" to 5_000)) }
        val phases = ArrayList<Pair<Work.Phase, Long>>()
        unit.targetOf = { n ->
            object : Target by FileTarget(out, n, { it }) {
                private val real = FileTarget(out, n) { it }
                override fun open(): OutputStream = real.open().also { phases += work.phase to work.total }
            }
        }
        val flushing = object : ExportUnit by unit {
            override fun flushLog(timeoutMs: Long) = true.also { phases += work.phase to work.total }
        }
        val r = ExportJob(flushing, store, dir, last).save(page(unit.deviceOf()), setOf("com.syu.ms"), work)
        val bytes = zip().values.sumOf { it.toByteArray().size }.toLong()
        assertTrue(r is SaveResult.Done)
        assertEquals(listOf(Work.Phase.PREPARING to 0L, Work.Phase.SAVING to bytes, Work.Phase.SAVING_VENDOR to 5_000L), phases)
    }
}
