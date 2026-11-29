package com.chrisuthe.carsurvey.flow

import com.chrisuthe.carsurvey.core.Stopped
import com.chrisuthe.carsurvey.core.ZipPart
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.rules.TemporaryFolder
import org.junit.rules.Timeout
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.zip.ZipFile

class ExportFilesTest {
    private val tmp = TemporaryFolder()
    @get:Rule val rules: RuleChain = RuleChain.outerRule(tmp).around(Timeout.seconds(30))

    private val name = "carsurvey-20261129-1405.zip"
    private val work = Work()
    private fun files() = tmp.root.list()!!.sorted()
    private fun target() = FileTarget(tmp.root, name) { "content://x/$it" }
    private fun part(name: String, bytes: ByteArray) = ZipPart(name, bytes.size.toLong()) { ByteArrayInputStream(bytes) }
    private val parts = listOf(part("a", kotlin.random.Random(1).nextBytes(100_000)), part("b", "text".toByteArray()))
    private fun write(t: Target, parts: List<ZipPart> = this.parts, whole: Boolean = false) =
        ExportFiles.write(t, parts, 0, compress = true, whole = whole, work)

    // One file

    @Test fun `it is there once it is whole, under its name`() {
        val (file, early) = write(target())
        assertEquals(SavedFile(name, "content://x/$name", File(tmp.root, name).length()), file)
        assertEquals(emptyList<String>(), early)
        assertEquals(listOf(name), files())
        ZipFile(File(tmp.root, name)).use { z ->
            assertEquals(listOf("a", "b"), z.entries().toList().map { it.name })
            assertEquals("text", z.getInputStream(z.getEntry("b")).readBytes().toString(Charsets.UTF_8))
        }
        assertEquals(100_004L, work.done)
    }

    @Test fun `while it is written it has another name`() {
        val seen = ArrayList<List<String>>()
        write(target(), listOf(ZipPart("a", 3) { seen += files(); ByteArrayInputStream(ByteArray(3)) }))
        assertEquals(listOf(listOf("$name.tmp")), seen)
    }

    @Test fun `an older one of the same name is replaced only once the new one is whole`() {
        File(tmp.root, name).writeText("old")
        assertThrows(IOException::class.java) { write(target(), listOf(ZipPart("a", 3) { throw IOException() }), whole = true) }
        assertEquals("old", File(tmp.root, name).readText())
        assertEquals(listOf(name), files())
        write(target())
        assertTrue(File(tmp.root, name).length() > 1_000)
        assertEquals(listOf(name), files())
    }

    /** Fails at byte [at], when it is closed, or when it is to be made known. */
    private inner class Bad(val at: Int = Int.MAX_VALUE, val close: Boolean = false, val done: Boolean = false, val remove: Boolean = false) : Target {
        val real = target()
        var removed = 0
        var closed = 0
        override fun open(): OutputStream {
            if (at < 0) throw IOException("com.private.app")
            val out = real.open()
            return object : OutputStream() {
                var n = 0
                override fun write(b: Int) {
                    if (n++ >= at) throw IOException("full")
                    out.write(b)
                }

                override fun close() {
                    closed++
                    out.close()
                    if (close) throw IOException("full")
                }
            }
        }

        override fun done(): Pair<String, String> = if (done) throw IOException("gone") else real.done()
        override fun remove() {
            removed++
            assertTrue("it is closed first", closed > 0 || at < 0)
            real.remove()
            if (remove) throw IOException("not removed")
        }
    }

    @Test fun `whatever fails, nothing is left`() {
        for (t in listOf(Bad(at = -1), Bad(at = 0), Bad(at = 1), Bad(at = 5_000), Bad(at = 99_000), Bad(close = true), Bad(done = true), Bad(at = 5, close = true))) {
            assertThrows(IOException::class.java) { write(t) }
            assertEquals("${t.at} ${t.close} ${t.done}", emptyList<String>(), files())
            assertEquals(1, t.removed)
        }
    }

    @Test fun `what went wrong first is what is said, also if it cannot be taken away`() {
        val t = Bad(at = 5, close = true, remove = true)
        assertEquals("full", assertThrows(IOException::class.java) { write(t) }.message)
        assertEquals(1, t.removed)
    }

    @Test fun `a stop leaves nothing either`() {
        assertThrows(Stopped::class.java) { write(target(), listOf(ZipPart("a", 3) { work.stopped = true; ByteArrayInputStream(ByteArray(3)) })) }
        assertEquals(emptyList<String>(), files())
        assertThrows("just before it is whole", Stopped::class.java) {
            write(
                object : Target by target() {
                    override fun open(): OutputStream = ByteArrayOutputStream()
                    override fun done() = throw AssertionError("not then")
                },
            )
        }
    }

    @Test fun `an error is no different`() {
        val error = OutOfMemoryError()
        assertSame(error, assertThrows(OutOfMemoryError::class.java) { write(target(), listOf(ZipPart("a", 3) { throw error })) })
        assertEquals(emptyList<String>(), files())
    }

    @Test fun `what a kill left is taken away, and nothing else`() {
        val keep = listOf(name, "x.zip.tmp", "photo.jpg", "carsurvey-notes.zip.tmp", "carsurvey-vendor-20261129-1405.zip", "carsurvey-20261129-1405.zip.tmp.txt")
        for (n in keep + listOf("$name.tmp", "carsurvey-vendor-20261129-1405.zip.tmp")) File(tmp.root, n).writeText("x")
        FileTarget.removeLeftovers(tmp.root)
        assertEquals(keep.sorted(), files())
        FileTarget.removeLeftovers(File(tmp.root, "none"))
    }

    // A copy

    private var removed = 0
    private val content = ByteArray(200_000) { (it * 3).toByte() }
    private fun copy(
        to: OutputStream = ByteArrayOutputStream(), bytes: Long = content.size.toLong(), from: () -> InputStream = { content.inputStream() },
    ) = ExportFiles.copy(bytes, from, { to }, { removed++ }, work)

    @Test fun `a copy is the same, byte for byte`() {
        val out = ByteArrayOutputStream()
        assertEquals(CopyResult.COPIED, copy(out))
        assertArrayEquals(content, out.toByteArray())
        assertEquals(0, removed)
        assertEquals(200_000L, work.done)
    }

    private class Full(val limit: Int, val atClose: Boolean = false) : OutputStream() {
        private var n = 0
        override fun write(b: Int) { if (n++ >= limit) throw IOException("full") }
        override fun close() { if (atClose) throw IOException("full") }
    }

    @Test fun `a copy that fails leaves nothing`() {
        for (out in listOf(Full(0), Full(1), Full(100_000), Full(Int.MAX_VALUE, atClose = true))) {
            removed = 0
            assertEquals(CopyResult.FAILED, copy(out))
            assertEquals(1, removed)
        }
        for (e in listOf(IOException(), FileNotFoundException())) {
            removed = 0
            assertEquals(CopyResult.FAILED, ExportFiles.copy(5, { content.inputStream() }, { throw e }, { removed++ }, work))
            assertEquals("nothing was written to it", 0, removed)
        }
        assertEquals(CopyResult.FAILED, ExportFiles.copy(5, { content.inputStream() }, { Full(0) }, { throw IOException() }, work))
    }

    @Test fun `one that is shorter than the file is no copy`() {
        assertEquals(CopyResult.FAILED, copy(bytes = content.size + 1L))
        assertEquals(1, removed)
        assertEquals("nor one that is longer", CopyResult.FAILED, copy(bytes = content.size - 1L))
    }

    @Test fun `a file that is not there any more`() {
        assertEquals(CopyResult.GONE, copy(from = { throw FileNotFoundException("/private/x") }))
        assertEquals(CopyResult.FAILED, copy(from = { throw IOException() }))
        assertEquals("nothing was written to the place", 0, removed)
    }

    @Test fun `a copy that is stopped leaves nothing`() {
        val stops = object : InputStream() {
            override fun read(): Int = 1.also { work.stopped = true }
        }
        assertEquals(CopyResult.STOPPED, copy(from = { stops }))
        assertEquals(1, removed)
        var opened = 0
        assertEquals(CopyResult.STOPPED, ExportFiles.copy(5, { content.inputStream() }, { opened++; Full(0) }, { removed++ }, work))
        assertEquals("one that was not begun touches nothing", listOf(0, 1), listOf(opened, removed))
    }

    // When it was last saved

    private val last by lazy { LastExport(tmp.root) }

    @Test fun `what was last saved is known again`() {
        assertNull(last.read())
        for (info in listOf(LastExport.Info(1_795_961_159_000, name, null), LastExport.Info(5, name, "carsurvey-vendor-20261129-1405 (1).zip"))) {
            last.write(info)
            assertEquals(info, LastExport(tmp.root).read())
        }
        assertEquals(listOf("export"), files())
        assertTrue("the progress does not look at it", files().none { it.startsWith("progress") || it.startsWith("last") })
    }

    @Test fun `and what cannot be read is nothing`() {
        for (t in listOf("", "x", "carsurvey-export 1", "carsurvey-export 1\nx\na\n", "carsurvey-export 2\n5\n$name\n", "carsurvey-export 1\n5\n../x\n", "carsurvey-export 1\n5\n$name\n../y\n")) {
            File(tmp.root, "export").writeText(t)
            assertNull(t, last.read())
        }
        File(tmp.root, "export").delete()
        File(tmp.root, "export").mkdir()
        assertNull(last.read())
    }

    @Test fun `it makes its directory, and a write that a kill cut short changes nothing`() {
        val dir = File(tmp.root, "new")
        val info = LastExport.Info(5, name, null)
        LastExport(dir).write(info)
        File(dir, "export.tmp").writeText("carsurvey-ex")
        assertEquals(info, LastExport(dir).read())
        LastExport(dir).write(info.copy(wallMs = 6))
        assertEquals(6L, LastExport(dir).read()!!.wallMs)
        assertEquals(listOf("export"), dir.list()!!.toList())
    }

    // What another app may read

    @Test fun `only the two names of the last export`() {
        val vendor = "carsurvey-vendor-20261129-1405.zip"
        val both = LastExport.Info(5, name, vendor)
        assertEquals(name, ExportShare.name("/$name", both))
        assertEquals(vendor, ExportShare.name("/$vendor", both))
        assertNull(ExportShare.name("/$vendor", both.copy(vendor = null)))
        assertNull(ExportShare.name("/$name", null))
        for (p in listOf(
            null, "", "/", name, "//$name", "/$name/", "/./$name", "/../$name", "/..%2F$name", "/%2e%2e/$name", "/x/../$name", "/x%2F$name", "/%2F$name",
            "/$name%00", "/$name\u0000", "/$name.tmp", "/progress", "/events.jsonl", "/..", "/../files/survey/progress", "/%63arsurvey-20261129-1405.zip",
            "/carsurvey-20261129-1406.zip", "/carsurvey-20261128-1405.zip", "/null", "/export", "\\$name", "/..\\$name",
        )) assertNull("$p", ExportShare.name(p, both))
        assertNull("no name, no file", ExportShare.name("/", LastExport.Info(5, "", null)))
        assertFalse(files().contains("export"))
    }
}
