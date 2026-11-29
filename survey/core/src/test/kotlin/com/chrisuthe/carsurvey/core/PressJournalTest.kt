package com.chrisuthe.carsurvey.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.rules.TemporaryFolder
import org.junit.rules.Timeout
import java.io.File
import java.io.IOException
import java.io.SyncFailedException

class PressJournalTest {
    private val tmp = TemporaryFolder()

    /** Each test runs on a thread of its own, so that a deadlock fails it instead of hanging the build. */
    @get:Rule val rules: RuleChain = RuleChain.outerRule(tmp).around(Timeout.seconds(30))
    private lateinit var file: File
    private lateinit var journal: PressJournal
    private val press = OpenPress(n = 3, id = 1507707, bootCount = 41, wallMs = 1_790_000_000_123)

    @Before fun setUp() {
        file = File(tmp.root, "press")
        journal = PressJournal(file)
    }

    private fun assertTorn(what: String) {
        val read = PressJournal(file).read()
        assertEquals("$what: n", -1, read?.n)
        assertEquals("$what: boot count", -1, read?.bootCount)
    }

    @Test fun `reads back what was opened, also from a new object`() {
        journal.open(press)
        assertEquals(press, journal.read()); assertEquals(press, PressJournal(file).read())
    }

    @Test fun `extreme values survive`() {
        for (p in listOf(OpenPress(-5, -1, -1, -1), OpenPress(Int.MAX_VALUE, Int.MIN_VALUE, 0, Long.MIN_VALUE))) {
            journal.open(p)
            assertEquals(p, journal.read())
        }
    }

    @Test fun `missing reads as null and is not created by reading`() {
        assertNull(journal.read()); assertTrue(!file.exists())
    }

    @Test fun `empty reads as null`() {
        file.writeText("")
        assertNull(journal.read())
    }

    @Test fun `close empties the file`() {
        journal.open(press)
        journal.close()
        assertEquals(0L, file.length()); assertNull(journal.read())
    }

    @Test fun `close without a file is fine`() {
        journal.close()
        assertNull(journal.read())
    }

    @Test fun `open replaces a longer line completely`() {
        journal.open(OpenPress(25, 1573243, 1_000_000, Long.MAX_VALUE))
        journal.open(press)
        assertEquals(press, journal.read())
    }

    @Test fun `one short line`() {
        journal.open(press)
        val text = file.readText()
        assertTrue(text, text.endsWith("\n") && text.count { it == '\n' } == 1 && text.length < 100)
    }

    @Test fun `every part of a line is torn`() {
        journal.open(press)
        val whole = file.readBytes()
        for (n in 1 until whole.size) {
            file.writeBytes(whole.copyOf(n))
            assertTorn("first $n bytes")
        }
    }

    @Test fun `every changed byte is torn`() {
        journal.open(press)
        val whole = file.readBytes()
        for (i in whole.indices) for (bit in 0..7) {
            file.writeBytes(whole.copyOf().also { it[i] = (it[i].toInt() xor (1 shl bit)).toByte() })
            assertTorn("byte $i bit $bit")
        }
    }

    @Test fun `anything after the line, and anything else, is torn`() {
        journal.open(press)
        val whole = file.readText()
        for (text in listOf(whole + "x", whole + whole, "\n", " ", "\u0000\u0000\u0000", "3 1507707 41 0\n", "x".repeat(100_000))) {
            file.writeText(text)
            assertTorn(text.take(20))
        }
    }

    @Test fun `an IO error reads as torn and does not throw`() {
        assertTrue(file.mkdir())
        assertTorn("a directory")
    }

    @Test fun `open and close sync, which the null device cannot`() {
        val device = PressJournal(File(if (File.separatorChar == '\\') "NUL" else "/dev/null"))
        assertThrows(SyncFailedException::class.java) { device.open(press) }
        assertThrows(SyncFailedException::class.java) { device.close() }
    }

    @Test fun `open and close report failure`() {
        assertTrue(file.mkdir())
        assertThrows(IOException::class.java) { journal.open(press) }
        assertThrows(IOException::class.java) { journal.close() }
    }
}
