package com.chrisuthe.carsurvey

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException

class CrashLogTest {
    @get:Rule val tmp = TemporaryFolder()

    private val file by lazy { File(tmp.root, "survey/crash.txt") }
    private val passedOn = ArrayList<Throwable>()
    private var now = 1_000L
    private var wall: () -> Long = { now++ }
    private fun log(f: File = file) =
        CrashLog(f, "0.1.0", { _, e -> passedOn += e }) { wall() }

    private fun crash(e: Throwable, l: CrashLog = log()) = l.uncaughtException(Thread.currentThread(), e)

    @Test fun `it writes the class, the frames, the time and the version, and passes the crash on`() {
        val e = IllegalStateException("secret", IOException("more secret"))
        crash(e)
        val text = file.readText()
        assertTrue(text, text.startsWith("crash: version 0.1.0, time 1000\njava.lang.IllegalStateException\n  at com.chrisuthe"))
        assertTrue("caused by java.io.IOException\n" in text)
        assertTrue(CrashLogTest::class.java.name in text)
        assertFalse("secret" in text)
        assertEquals(listOf<Throwable>(e), passedOn)
    }

    @Test fun `the last 5 are kept, over several starts`() {
        repeat(7) { crash(RuntimeException()) }
        val times = Regex("time (\\d+)").findAll(file.readText()).map { it.groupValues[1].toInt() }.toList()
        assertEquals((1002..1006).toList(), times)
        assertEquals(5, file.readText().split("crash: ").size - 1)
    }

    @Test fun `an endless stack and a circle of causes are cut`() {
        val a = RuntimeException()
        val b = RuntimeException(a)
        a.initCause(b)
        a.stackTrace = Array(5_000) { StackTraceElement("C", "m", "f", it) }
        crash(a)
        assertTrue(file.readText().lines().size < 2_000)
        assertTrue("(4800 more)" in file.readText())
    }

    @Test fun `it never throws, and always passes the crash on`() {
        val blocked = tmp.newFile("file")
        crash(RuntimeException(), log(File(blocked, "crash.txt")))
        wall = { throw IllegalStateException() }
        crash(RuntimeException())
        crash(object : RuntimeException() {
            override val cause: Throwable get() = throw OutOfMemoryError()
        })
        assertEquals(3, passedOn.size)
    }

    @Test fun `without a previous handler it just writes`() {
        CrashLog(file, "v", null) { 1 }.uncaughtException(Thread.currentThread(), RuntimeException())
        assertTrue(file.exists())
    }
}
