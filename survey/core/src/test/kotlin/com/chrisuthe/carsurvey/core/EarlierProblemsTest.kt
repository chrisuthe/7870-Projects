package com.chrisuthe.carsurvey.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.rules.TemporaryFolder
import org.junit.rules.Timeout
import java.io.File
import java.io.InputStream

class EarlierProblemsTest {
    private val tmp = TemporaryFolder()
    @get:Rule val rules: RuleChain = RuleChain.outerRule(tmp).around(Timeout.seconds(30))

    private val clock = HandClock()

    /** One process: its log, and what it told of. */
    private fun process(what: (LogThread) -> Unit): Set<String> {
        val told = LinkedHashSet<String>()
        val l = LogThread(EventLog(tmp.root, { Long.MAX_VALUE }), clock, told = told)
        what(l)
        check(l.close(5_000))
        return told
    }

    private fun read(told: Set<String> = emptySet(), stopped: () -> Boolean = { false }) =
        EarlierProblems.read(File(tmp.root, "steps.jsonl").inputStream(), told, stopped)

    private fun text(s: String, told: Set<String> = emptySet()) = EarlierProblems.read(s.byteInputStream(), told) { false }
    private fun line(text: String) = """{"t":1,"w":2,"step":"problem","kind":"SIGNAL","text":"$text"}""" + "\n"

    @Test fun `it reads what the log writes, in the order in which it came`() {
        process { it.problem("gps: SecurityException"); it.step("s", StepKind.TAP, "x"); it.problem("tone: IOException") }
        assertEquals(listOf("gps: SecurityException", "tone: IOException"), read())
    }

    @Test fun `what this process told of is not of an earlier one, unless it was told of before too`() {
        process { it.problem("gps: SecurityException"); it.problem("tone: IOException") }
        val now = process { it.problem("tone: IOException"); it.problem("engine: Error") }
        assertEquals(setOf("gps: SecurityException", "tone: IOException"), read(now).toSet())
    }

    @Test fun `nothing else in the steps is taken for one, whatever the tester typed`() {
        process {
            it.step("notes", StepKind.ANSWER, "\"step\":\"problem\",\"kind\":\"SIGNAL\",\"text\":\"a name\"}")
            it.step("notes", StepKind.ANSWER, "{\"t\":1,\"w\":2,\"step\":\"problem\",\"kind\":\"SIGNAL\",\"text\":\"a name\"}")
            it.step("problem", StepKind.ANSWER, "typed")
            it.step("run:problem", StepKind.SIGNAL, "x")
        }
        assertEquals(emptyList<String>(), read())
    }

    @Test fun `only the newest 50 that differ`() {
        val all = text((1..70).joinToString("") { line("p$it") } + line("p3") + line("p70"))
        assertEquals(50, all.size)
        assertEquals("p70", all.last())
        assertEquals(1, all.count { it == "p3" })
        assertEquals(listOf("p22", "p23"), all.take(2))
    }

    @Test fun `thousands of them are not held`() {
        assertEquals((2_951..3_000).map { "dropped $it values: storage too slow" }, text((1..3_000).joinToString("") { line("dropped $it values: storage too slow") }))
    }

    @Test fun `lines that are torn, long or not as the log writes them are left out`() {
        val long = "x".repeat(500)
        assertEquals(
            listOf("a", "b"),
            text(line("a") + line(long) + "{\"t\":1,\"w\":\n" + "\u0000\u0001\n" + "y".repeat(200_000) + "\n" + line("with a \\\" quote") + line("b") + line("cut").dropLast(3)),
        )
        assertEquals(emptyList<String>(), text(""))
    }

    @Test fun `a line over the end of a block is whole`() {
        val fill = "{\"t\":1,\"w\":2,\"step\":\"s\",\"kind\":\"TAP\",\"text\":\"${"z".repeat(1_000)}\"}\n"
        assertEquals((1..200).map { "p$it" }.takeLast(50), text((1..200).joinToString("") { fill + line("p$it") }))
    }

    @Test fun `it gives up when nobody wants it any more`() {
        assertThrows(Stopped::class.java) { text(line("a")).also { EarlierProblems.read(line("a").byteInputStream(), emptySet()) { true } } }
    }

    @Test fun `what reading throws is thrown`() {
        assertThrows(java.io.IOException::class.java) {
            EarlierProblems.read(object : InputStream() {
                override fun read(): Int = throw java.io.IOException("disk")
                override fun read(b: ByteArray, off: Int, len: Int): Int = throw java.io.IOException("disk")
            }, emptySet()) { false }
        }
    }
}
