package com.chrisuthe.carsurvey.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.rules.TemporaryFolder
import org.junit.rules.Timeout
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

class ProgressTest {
    private val tmp = TemporaryFolder()
    @get:Rule val rules: RuleChain = RuleChain.outerRule(tmp).around(Timeout.seconds(30))

    private val run = SectionId.CURRENT
    private val file get() = File(tmp.root, "progress.txt")
    private val bak get() = File(tmp.root, "progress.txt.bak")
    private val part get() = File(tmp.root, "progress.txt.tmp")

    private fun step(vararg ids: String) = ids.map { Step.PhysicalButton(it) }

    /** Bytes of the saved file after marking the given step ids done, one at a time. */
    private fun versions(vararg ids: String): List<ByteArray> {
        val dir = tmp.newFolder()
        val f = File(dir, "p")
        val p = Progress(f)
        return ids.map { p.mark(run, "button:$it", Outcome.DONE, mapOf("k" to it)); f.readBytes() }
    }

    private fun loaded() = Progress(file)
    private fun done(p: Progress) = step("a", "b").filter { p.outcome(run, it.id) != null }.map { it.name }

    @Test fun `progress survives a new instance`() {
        val p = Progress(file)
        p.mark(run, "snapshot", Outcome.DONE, mapOf(AnswerKeys.NOTE to "hi"))
        p.mark(SectionId.AUDIO, "x", Outcome.NOT_FITTED, emptyMap())
        p.originalId = 1507707; p.profileKey = "cts-bnr"
        p.rawIncluded = setOf(run, SectionId.run("xp")); p.addedRuns = listOf("Second car", "Third")
        p.seenId(run, 5); p.seenId(run, 7); p.seenId(run, 5); p.seenId(run, 0); p.seenId(run, -3)
        p.setRestored(run, Restored.VERIFIED)
        val q = loaded()
        assertEquals(Outcome.DONE, q.outcome(run, "snapshot"))
        assertEquals(mapOf("note" to "hi"), q.answers(run, "snapshot"))
        assertEquals(Outcome.NOT_FITTED, q.outcome(SectionId.AUDIO, "x"))
        assertEquals(1507707, q.originalId); assertEquals("cts-bnr", q.profileKey)
        assertEquals(setOf(run, SectionId.run("xp")), q.rawIncluded)
        assertEquals(listOf("Second car", "Third"), q.addedRuns)
        assertEquals(listOf(5, 7), q.idsSeen(run)); assertEquals(emptyList<Int>(), q.idsSeen(SectionId.AUDIO))
        assertEquals(Restored.VERIFIED, q.restored(run)); assertNull(q.restored(SectionId.AUDIO))
        assertEquals(emptyList<String>(), q.problems)
    }

    @Test fun `saving says whether the last save worked`() {
        val dir = File(tmp.root, "later")
        val p = Progress(File(dir, "progress"))
        assertTrue(p.saving)
        p.mark(run, "a", Outcome.DONE, emptyMap())
        assertFalse(p.saving)
        dir.mkdirs()
        assertFalse("nothing was saved yet", p.saving)
        p.mark(run, "b", Outcome.DONE, emptyMap())
        assertTrue(p.saving)
        assertEquals(1, p.problems.size)
        dir.deleteRecursively()
        p.seenId(run, 5)
        assertFalse("a second time", p.saving)
        dir.mkdirs()
        p.originalId = 5
        assertTrue(p.saving)
    }

    @Test fun `a save that fails leaves its temp file, whatever it failed at`() {
        val tmpFile = File(file.path + ".tmp")
        val p = Progress(file)
        p.profileKey = "a"
        assertFalse(tmpFile.exists())
        assertTrue(file.delete() && file.mkdirs() && File(file, "x").createNewFile()) // it cannot be moved there
        p.originalId = 5
        assertFalse(p.saving)
        assertTrue("the move", tmpFile.exists())
        assertTrue("complete", "orig\t5" in tmpFile.readText())

        val other = File(tmp.newFolder(), "p")
        val q = Progress(other)
        q.profileKey = "a"
        @Suppress("UNCHECKED_CAST")
        q.mark(run, "x", Outcome.DONE, mapOf("a" to null) as Map<String, String>)
        assertFalse(q.saving)
        assertTrue("before anything was written", File(other.path + ".tmp").exists())
        assertEquals("what there was is still there", "a", Progress(other).profileKey)
    }

    @Test fun `a save that fails before it writes does not touch a temp file that is there`() {
        val p = Progress(file)
        p.profileKey = "a"
        File(file.path + ".tmp").writeText("something")
        @Suppress("UNCHECKED_CAST")
        p.mark(run, "x", Outcome.DONE, mapOf("a" to null) as Map<String, String>)
        assertEquals("something", File(file.path + ".tmp").readText())
    }

    @Test fun `a save that works leaves no temp file`() {
        val p = Progress(file)
        File(file.path + ".tmp2").writeText("left over")
        p.profileKey = "a"
        assertEquals(listOf(file.name), file.parentFile.list()!!.filter { it.startsWith(file.name) })
        p.profileKey = "b"
        assertEquals(setOf(file.name, file.name + ".bak"), file.parentFile.list()!!.filter { it.startsWith(file.name) }.toSet())
    }

    @Test fun `a lost original is never replaced, also on disk`() {
        val p = Progress(file)
        assertFalse(p.originalLost)
        p.loseOriginal()
        p.originalId = 1573243
        for (q in listOf(p, loaded())) {
            assertTrue(q.originalLost)
            q.originalId = 25
            assertNull(q.originalId)
        }
        p.mark(run, "x", Outcome.DONE, emptyMap())
        assertTrue(loaded().originalLost)
    }

    @Test fun `an original that is known is not lost`() {
        val p = Progress(file)
        p.originalId = 1507707
        p.loseOriginal()
        for (q in listOf(p, loaded())) {
            assertFalse(q.originalLost)
            assertEquals(1507707, q.originalId)
        }
    }

    @Test fun `clearRestored forgets one section, also on disk`() {
        val p = Progress(file)
        p.setRestored(run, Restored.VERIFIED); p.setRestored(SectionId.run("xp"), Restored.SAID_SO)
        p.clearRestored(run)
        for (q in listOf(p, loaded())) {
            assertNull(q.restored(run)); assertEquals(Restored.SAID_SO, q.restored(SectionId.run("xp")))
        }
        p.clearRestored(run)
        p.setRestored(run, Restored.SAID_SO)
        assertEquals(Restored.SAID_SO, loaded().restored(run))
    }

    @Test fun `a fresh start has nothing and no problem`() {
        val p = Progress(file)
        assertNull(p.outcome(run, "snapshot")); assertEquals(emptyMap<String, String>(), p.answers(run, "snapshot"))
        assertNull(p.originalId); assertNull(p.profileKey)
        assertEquals(emptySet<SectionId>(), p.rawIncluded); assertEquals(emptyList<String>(), p.addedRuns)
        assertEquals(emptyList<String>(), p.problems)
    }

    @Test fun `next skips done, skipped and not fitted`() {
        val p = Progress(file)
        val steps = step("a", "b", "c", "d")
        assertEquals(steps[0], p.next(run, steps))
        p.mark(run, "button:a", Outcome.DONE, emptyMap())
        p.mark(run, "button:b", Outcome.SKIPPED, emptyMap())
        p.mark(run, "button:c", Outcome.NOT_FITTED, emptyMap())
        assertEquals(steps[3], p.next(run, steps))
        p.mark(run, "button:d", Outcome.DONE, emptyMap())
        assertNull(p.next(run, steps))
        assertEquals(steps[0], p.next(SectionId.AUDIO, steps))
    }

    @Test fun `marking a step again replaces its outcome and answers`() {
        val p = Progress(file)
        p.mark(run, "s", Outcome.DONE, mapOf("a" to "1", "b" to "2"))
        p.mark(run, "s", Outcome.SKIPPED, mapOf("c" to "3"))
        val q = loaded()
        assertEquals(Outcome.SKIPPED, q.outcome(run, "s")); assertEquals(mapOf("c" to "3"), q.answers(run, "s"))
    }

    @Test fun `answers with newlines, equals, tabs, backslashes and non-ASCII round trip`() {
        val nasty = mapOf(
            "changed" to "21:3>4\n27:200>205\r\n\ttab",
            "a=b" to "x=y=z",
            "back\\slash" to "C:\\dir\\n not a newline \\t either \\\\",
            "note" to "caf\u00e9 \u2603 \uD83D\uDE97 \u00b0F",
            "" to "",
            "empty" to "",
        )
        Progress(file).mark(run, "s", Outcome.DONE, nasty)
        assertEquals(nasty, loaded().answers(run, "s"))
    }

    @Test fun `added run names with odd characters round trip`() {
        val names = listOf("a\tb", "line\none", "\\n", "caf\u00e9", "")
        Progress(file).apply { addedRuns = names }
        assertEquals(names, loaded().addedRuns)
    }

    @Test fun `originalId is set once and ignores zero and negatives`() {
        val p = Progress(file)
        p.originalId = 0; assertNull(p.originalId)
        p.originalId = -4; assertNull(p.originalId)
        p.originalId = null; assertNull(p.originalId)
        p.originalId = 1507707
        p.originalId = 1573243; assertEquals(1507707, p.originalId)
        p.originalId = null; assertEquals(1507707, p.originalId)
        assertEquals(1507707, loaded().originalId)
    }

    @Test fun `profileKey can be set and changed`() {
        val p = Progress(file)
        p.profileKey = "other"; p.profileKey = "cts-bnr"
        assertEquals("cts-bnr", loaded().profileKey)
    }

    @Test fun `getters return copies`() {
        val p = Progress(file)
        p.mark(run, "s", Outcome.DONE, mapOf("a" to "1"))
        p.seenId(run, 3)
        val ans = p.answers(run, "s"); val ids = p.idsSeen(run)
        p.mark(run, "s", Outcome.DONE, mapOf("z" to "9")); p.seenId(run, 4)
        assertEquals(mapOf("a" to "1"), ans); assertEquals(listOf(3), ids)
        val given = mutableMapOf("a" to "1")
        p.mark(run, "t", Outcome.DONE, given); given["b"] = "2"
        assertEquals(mapOf("a" to "1"), p.answers(run, "t"))
    }

    // ---- the file moves: every place a kill can land ----

    @Test fun `a save leaves the new file and keeps the previous one as bak`() {
        val (v1, v2) = versions("a", "b")
        val p = Progress(file)
        p.mark(run, "button:a", Outcome.DONE, mapOf("k" to "a"))
        p.mark(run, "button:b", Outcome.DONE, mapOf("k" to "b"))
        assertTrue(v1.isNotEmpty()); assertEquals(v2.toList(), file.readBytes().toList())
        assertEquals(v1.toList(), bak.readBytes().toList()); assertFalse(part.exists())
    }

    @Test fun `killed while the temp file is being written leaves the current file in charge`() {
        val (v1, v2) = versions("a", "b")
        file.writeBytes(v1); part.writeBytes(v2.copyOf(v2.size / 2))
        val q = loaded()
        assertEquals(listOf("a"), done(q)); assertEquals(emptyList<String>(), q.problems)
    }

    @Test fun `killed after the temp file is complete but before any move`() {
        val (v1, v2) = versions("a", "b")
        file.writeBytes(v1); part.writeBytes(v2)
        val q = loaded()
        assertEquals(listOf("a"), done(q)); assertEquals(emptyList<String>(), q.problems)
    }

    @Test fun `killed after the current file moved to bak and before the temp moved in loses nothing`() {
        val (v1, v2) = versions("a", "b")
        bak.writeBytes(v1); part.writeBytes(v2)
        val q = loaded()
        assertEquals(listOf("a", "b"), done(q)); assertEquals(emptyList<String>(), q.problems)
    }

    @Test fun `a wrong file with a good temp file uses the temp and says so`() {
        val (v1, v2) = versions("a", "b")
        file.writeBytes(v1.copyOf(6)); part.writeBytes(v2)
        val q = loaded()
        assertEquals(listOf("a", "b"), done(q)); assertEquals(listOf("progress: restored the previous copy"), q.problems)
    }

    @Test fun `a wrong file is never moved over a good bak`() {
        val (v1, _) = versions("a", "b")
        bak.writeBytes(v1); file.writeBytes(v1.copyOf(6))
        val q = loaded()
        q.mark(run, "button:c", Outcome.DONE, emptyMap())
        assertEquals(v1.toList(), bak.readBytes().toList())
        assertEquals(listOf("a", "c"), listOf("a", "c").filter { q.outcome(run, "button:$it") != null })
    }

    @Test fun `from a wrong file and a good bak, a save and then a kill before the last move still loads`() {
        val (v1, _) = versions("a", "b")
        bak.writeBytes(v1); file.writeBytes(v1.copyOf(6))
        val q = loaded()
        q.mark(run, "button:c", Outcome.DONE, emptyMap())
        val saved = file.readBytes()
        // undo the last move: temp file complete, file wrong again
        part.writeBytes(saved); file.writeBytes(saved.copyOf(6))
        val r = loaded()
        assertEquals(Outcome.DONE, r.outcome(run, "button:c")); assertEquals(Outcome.DONE, r.outcome(run, "button:a"))
        // and a kill while the temp is half written falls back to the untouched bak
        file.writeBytes(saved.copyOf(6)); part.writeBytes(saved.copyOf(saved.size / 2))
        val s = loaded()
        assertEquals(Outcome.DONE, s.outcome(run, "button:a")); assertNull(s.outcome(run, "button:c"))
    }

    @Test fun `killed in that gap with the temp file half written`() {
        val (v1, v2) = versions("a", "b")
        bak.writeBytes(v1); part.writeBytes(v2.copyOf(v2.size / 2))
        val q = loaded()
        assertEquals(listOf("a"), done(q)); assertEquals(listOf("progress: restored the previous copy"), q.problems)
    }

    @Test fun `killed during the very first save leaves only a half temp file and a fresh start`() {
        val (_, v2) = versions("a", "b")
        part.writeBytes(v2.copyOf(v2.size / 2))
        val q = loaded()
        assertEquals(emptyList<String>(), done(q)); assertEquals(emptyList<String>(), q.problems)
    }

    @Test fun `killed after the last move`() {
        val (v1, v2) = versions("a", "b")
        bak.writeBytes(v1); file.writeBytes(v2)
        val q = loaded()
        assertEquals(listOf("a", "b"), done(q)); assertEquals(emptyList<String>(), q.problems)
    }

    @Test fun `a half-written file falls back to the previous one`() {
        val (v1, v2) = versions("a", "b")
        bak.writeBytes(v1); file.writeBytes(v2.copyOf(v2.size / 2))
        val q = loaded()
        assertEquals(listOf("a"), done(q)); assertEquals(listOf("progress: restored the previous copy"), q.problems)
    }

    @Test fun `a file with a wrong checksum is not trusted`() {
        val (v1, v2) = versions("a", "b")
        val bad = String(v2, Charsets.UTF_8).replace("button:b", "button:c").toByteArray()
        bak.writeBytes(v1); file.writeBytes(bad)
        val q = loaded()
        assertEquals(listOf("a"), done(q)); assertNull(q.outcome(run, "button:c"))
        assertEquals(listOf("progress: restored the previous copy"), q.problems)
    }

    @Test fun `with a bad file and a bad bak a right temp file is used`() {
        val (v1, v2) = versions("a", "b")
        file.writeBytes(v1.copyOf(5)); bak.writeBytes(v1.copyOf(9)); part.writeBytes(v2)
        val q = loaded()
        assertEquals(listOf("a", "b"), done(q)); assertEquals(listOf("progress: restored the previous copy"), q.problems)
    }

    @Test fun `with nothing readable it starts empty and says so`() {
        val (v1, _) = versions("a", "b")
        file.writeBytes(v1.copyOf(7)); bak.writeBytes(byteArrayOf(1, 2, 3))
        val q = loaded()
        assertEquals(emptyList<String>(), done(q)); assertEquals(listOf("progress: could not be read"), q.problems)
        q.mark(run, "button:a", Outcome.DONE, emptyMap())
        assertEquals(Outcome.DONE, loaded().outcome(run, "button:a"))
    }

    @Test fun `a header that is not ours is not trusted`() {
        file.writeText("hello\nworld\n")
        assertEquals(listOf("progress: could not be read"), loaded().problems)
        file.writeText("")
        assertEquals(listOf("progress: could not be read"), loaded().problems)
    }

    @Test fun `unknown line kinds and a newer version are ignored but the rest loads`() {
        val body = "future\tx\ty\nm\trun:current\tsnapshot\tDONE\n\ngarbage\nm\trun:current\tbad\tMAYBE\nm\ttoo-short\n" +
            "orig\tnotanumber\nseen\taudio\tx\nrestored\taudio\tNOPE\norig\t42\nfuture2\n"
        val crc = java.util.zip.CRC32().apply { update(body.toByteArray(Charsets.UTF_8)) }.value
        file.writeText("carsurvey-progress 2 ${crc.toString(16)}\n$body")
        val q = loaded()
        assertEquals(Outcome.DONE, q.outcome(run, "snapshot")); assertNull(q.outcome(run, "bad"))
        assertEquals(42, q.originalId); assertEquals(emptyList<Int>(), q.idsSeen(SectionId.AUDIO))
        assertNull(q.restored(SectionId.AUDIO)); assertEquals(emptyList<String>(), q.problems)
    }

    @Test fun `the file is plain text with the checksum on the first line`() {
        Progress(file).mark(run, "s", Outcome.DONE, mapOf("k" to "a\tb"))
        val text = file.readText(Charsets.UTF_8)
        val (head, rest) = text.split("\n", limit = 2)
        val crc = java.util.zip.CRC32().apply { update(rest.toByteArray(Charsets.UTF_8)) }.value
        assertEquals("carsurvey-progress 1 ${crc.toString(16)}", head)
        assertTrue(rest.contains("a\\tb"))
    }

    // ---- recovery from the temp file ----

    private val tmp2 get() = File(tmp.root, "progress.txt.tmp2")

    @Test fun `a recovered temp file is promoted to the file at once`() {
        val (v1, v2) = versions("a", "b")
        bak.writeBytes(v1); part.writeBytes(v2)
        loaded()
        assertEquals(v2.toList(), file.readBytes().toList()); assertFalse(part.exists())
        assertEquals(v1.toList(), bak.readBytes().toList())
    }

    @Test fun `every kill point of the first save after a recovery from the temp file keeps the acknowledged answers`() {
        val (v1, v2) = versions("a", "b")
        for (fileWrong in listOf(false, true)) {
            file.delete(); bak.delete(); part.delete()
            bak.writeBytes(v1); part.writeBytes(v2); if (fileWrong) file.writeBytes(v2.copyOf(5))
            val q = loaded()
            q.mark(run, "button:c", Outcome.DONE, emptyMap())
            val v3 = file.readBytes(); val old = bak.readBytes()
            // a kill while the temp is being written
            file.writeBytes(v2); bak.writeBytes(old); part.writeBytes(v3.copyOf(v3.size / 2))
            assertEquals(listOf("a", "b"), done(loaded()))
            // a kill with the temp complete and no move made
            file.writeBytes(v2); bak.writeBytes(old); part.writeBytes(v3)
            assertEquals(listOf("a", "b"), done(loaded()))
            // a kill between the moves: the new state survives, and so does a second kill straight after
            file.delete(); bak.writeBytes(v2); part.writeBytes(v3)
            val r = loaded()
            assertEquals(Outcome.DONE, r.outcome(run, "button:c")); assertEquals(Outcome.DONE, r.outcome(run, "button:b"))
            file.delete(); part.writeBytes(v3.copyOf(v3.size / 2)); bak.writeBytes(v2)
            assertEquals(listOf("a", "b"), done(loaded())) // temp half written again: the older good copy, nothing worse
        }
    }

    @Test fun `when the promotion fails the temp file is not written over and the other name is used`() {
        val (v1, v2) = versions("a", "b")
        bak.writeBytes(v1); part.writeBytes(v2)
        file.mkdir(); File(file, "x").writeText("x") // a file name nothing can be moved onto
        val q = loaded()
        assertTrue(q.problems.toString(), q.problems.any { it.startsWith("progress: ") && it != "progress: restored the previous copy" })
        assertEquals(listOf("a", "b"), done(q))
        q.mark(run, "button:c", Outcome.DONE, emptyMap())
        assertEquals(v2.toList(), part.readBytes().toList())
        assertTrue(tmp2.exists())
        // the obstacle goes away: both temp files are right, the later one wins, a tie goes to tmp2
        File(file, "x").delete(); file.delete()
        part.setLastModified(5_000_000_000L); tmp2.setLastModified(1_000_000_000L)
        assertEquals(listOf("a", "b"), done(loaded()))
        assertNull(loaded().outcome(run, "button:c"))
    }

    @Test fun `of two right temp files the later wins and a tie goes to tmp2, and a good save removes the leftover`() {
        val (_, v2) = versions("a", "b")
        val v3 = versions("a", "b", "c")[2]
        for ((t1, t2, want) in listOf(Triple(9_000L, 1_000L, "b"), Triple(1_000L, 9_000L, "c"), Triple(5_000L, 5_000L, "c"))) {
            file.delete(); bak.delete(); part.delete(); tmp2.delete()
            part.writeBytes(v2); tmp2.writeBytes(v3)
            part.setLastModified(t1); tmp2.setLastModified(t2)
            val q = loaded()
            assertEquals(Outcome.DONE, q.outcome(run, "button:$want"))
            assertEquals(want == "c", q.outcome(run, "button:c") != null)
        }
        // promoted, then a save: nothing is left over
        q2(v2).mark(run, "button:z", Outcome.DONE, emptyMap())
        assertFalse(part.exists()); assertFalse(tmp2.exists())
    }

    private fun q2(v: ByteArray): Progress { file.delete(); bak.delete(); tmp2.delete(); part.writeBytes(v); return loaded() }

    @Test fun `a failing move to bak is reported and does not stop the save`() {
        val p = Progress(file)
        p.mark(run, "button:a", Outcome.DONE, emptyMap())
        bak.delete(); bak.mkdir(); File(bak, "x").writeText("x")
        p.mark(run, "button:b", Outcome.DONE, emptyMap())
        assertEquals(listOf("a", "b"), done(loaded()))
        assertEquals(1, p.problems.size); assertTrue(p.problems[0].startsWith("progress: "))
    }

    @Test fun `construction never throws even when looking at the file does`() {
        val hostile = object : File(file.path) { override fun exists(): Boolean = throw IllegalStateException("boom") }
        val p = Progress(hostile)
        assertTrue(p.problems.toString(), p.problems.contains("progress: IllegalStateException"))
        p.mark(run, "button:a", Outcome.DONE, emptyMap())
        assertEquals(Outcome.DONE, p.outcome(run, "button:a"))
    }

    // ---- never throws ----

    @Test fun `a save that cannot be written keeps the change and adds one problem`() {
        part.mkdir() // the temp file's name is taken by a directory
        val p = Progress(file)
        p.mark(run, "s", Outcome.DONE, mapOf("k" to "v"))
        p.mark(run, "t", Outcome.DONE, emptyMap())
        assertEquals(Outcome.DONE, p.outcome(run, "s")); assertEquals(Outcome.DONE, p.outcome(run, "t"))
        assertEquals(p.problems.toString(), 1, p.problems.size)
        assertTrue(p.problems[0], p.problems[0].matches(Regex("progress: \\w+")))
        assertFalse(p.problems[0].contains(tmp.root.name))
    }

    @Test fun `the progress path being a directory does not throw`() {
        file.mkdir(); File(file, "x").writeText("x")
        val p = Progress(file)
        p.mark(run, "s", Outcome.DONE, emptyMap()); p.originalId = 5
        assertEquals(Outcome.DONE, p.outcome(run, "s")); assertEquals(5, p.originalId)
        assertTrue(p.problems.isNotEmpty())
        assertTrue(p.problems.all { it.startsWith("progress: ") && !it.contains(tmp.root.name) })
        assertEquals(p.problems.size, p.problems.toSet().size)
    }

    @Test fun `problems is a copy`() {
        val p = Progress(file)
        (p.problems as? MutableList<String>)?.add("x")
        assertEquals(emptyList<String>(), p.problems)
    }

    // ---- threads ----

    @Test fun `two threads marking at once lose nothing and leave a readable file`() {
        val p = Progress(file)
        val go = CountDownLatch(1)
        val errors = java.util.concurrent.ConcurrentLinkedQueue<Throwable>()
        val ts = (0 until 2).map { t ->
            thread {
                try { go.await(); for (i in 0 until 40) p.mark(run, "t$t-$i", Outcome.DONE, mapOf("i" to "$i")) }
                catch (e: Throwable) { errors.add(e) }
            }
        }
        go.countDown(); ts.forEach { it.join(20_000) }
        assertEquals(emptyList<Throwable>(), errors.toList())
        val q = loaded()
        for (t in 0 until 2) for (i in 0 until 40) assertEquals("t$t-$i", Outcome.DONE, q.outcome(run, "t$t-$i"))
        assertEquals(emptyList<String>(), q.problems); assertEquals(emptyList<String>(), p.problems)
    }

    @Test fun `recorded lists a section's step ids in order of first marking`() {
        val p = Progress(file)
        p.mark(SectionId.AUDIO, "b", Outcome.DONE, emptyMap())
        p.mark(SectionId.NOTES, "z", Outcome.DONE, emptyMap())
        p.mark(SectionId.AUDIO, "a", Outcome.SKIPPED, emptyMap())
        p.mark(SectionId.AUDIO, "b", Outcome.NOT_FITTED, mapOf("k" to "v"))
        assertEquals(listOf("b", "a"), p.recorded(SectionId.AUDIO))
        assertEquals(listOf("z"), p.recorded(SectionId.NOTES))
        assertEquals(emptyList<String>(), p.recorded(SectionId.DRIVE))
        assertEquals(listOf("b", "a"), loaded().recorded(SectionId.AUDIO))
    }

    @Test fun `recordedSections lists every section with an outcome in order of first marking`() {
        val p = Progress(file)
        assertEquals(emptyList<SectionId>(), p.recordedSections())
        p.mark(SectionId.NOTES, "z", Outcome.DONE, emptyMap())
        p.mark(SectionId("run:weird"), "a", Outcome.DONE, emptyMap())
        p.mark(SectionId.NOTES, "y", Outcome.SKIPPED, emptyMap())
        p.seenId(SectionId.AUDIO, 5) // an id seen is not an outcome
        assertEquals(listOf(SectionId.NOTES, SectionId("run:weird")), p.recordedSections())
        assertEquals(listOf(SectionId.NOTES, SectionId("run:weird")), loaded().recordedSections())
    }

    // ---- the car that was chosen, in a copy that may be older than the choice ----

    /** As saved with this car chosen, and nothing lost. */
    private fun saved(car: String?): ByteArray {
        val f = File(tmp.newFolder(), "p")
        Progress(f).run { profileKey = car; mark(run, "button:a", Outcome.DONE, emptyMap()) }
        return f.readBytes()
    }

    private fun wipe() = listOf(file, bak, part, tmp2).forEach { it.deleteRecursively() }

    /** Every way in which a progress with a car comes from somewhere else than its own file. */
    private fun otherWays(): Map<String, () -> Unit> {
        val v = saved("cts-bnr")
        val torn = v.copyOf(9)
        return linkedMapOf(
            "bak, file torn" to { file.writeBytes(torn); bak.writeBytes(v) },
            "bak, file empty" to { file.writeBytes(ByteArray(0)); bak.writeBytes(v) },
            "bak, no file" to { bak.writeBytes(v) },
            "bak, no file, temp torn" to { bak.writeBytes(v); part.writeBytes(torn) },
            "temp, file torn" to { file.writeBytes(torn); bak.writeBytes(v); part.writeBytes(v) },
            "temp, no file" to { bak.writeBytes(v); part.writeBytes(v) },
            "temp alone" to { part.writeBytes(v) },
            "tmp2, file torn" to { file.writeBytes(torn); tmp2.writeBytes(v) },
            "tmp2 alone" to { tmp2.writeBytes(v) },
            "both temps" to { part.writeBytes(v); tmp2.writeBytes(v) },
            "both temps, file torn" to { file.writeBytes(torn); part.writeBytes(v); tmp2.writeBytes(v); tmp2.setLastModified(9_000_000) },
        )
    }

    private fun body(text: String) {
        val crc = java.util.zip.CRC32().apply { update(text.toByteArray()) }.value
        file.writeText("carsurvey-progress 1 ${crc.toString(16)}\n$text")
    }

    @Test fun `from its own file it has the car, and nothing is lost of it`() {
        val v = saved("cts-bnr")
        for (beside in listOf<() -> Unit>({ }, { bak.writeBytes(v) }, { part.writeBytes(v) }, { part.writeBytes(v.copyOf(9)) }, { bak.writeBytes(v.copyOf(9)) })) {
            wipe()
            file.writeBytes(v)
            beside()
            assertEquals("cts-bnr", loaded().profileKey)
            assertFalse(loaded().carLost)
        }
    }

    @Test fun `without any file no car was lost`() {
        assertFalse(loaded().carLost)
        assertNull(loaded().profileKey)
    }

    @Test fun `from anywhere else it has no car until one is chosen, however often it is loaded`() {
        for ((way, lay) in otherWays()) {
            wipe(); lay()
            repeat(3) {
                val p = loaded()
                assertNull("$way, load $it", p.profileKey)
                assertTrue("$way, load $it", p.carLost)
                assertEquals("$way: the rest is kept", Outcome.DONE, p.outcome(run, "button:a"))
                assertTrue("$way: it can be saved", p.saving)
            }
        }
    }

    @Test fun `with nothing that can be read it has none either, and says so`() {
        for (lay in listOf<() -> Unit>({ file.writeText("rubbish") }, { bak.writeText("rubbish") }, { file.writeText("x"); bak.writeText("x"); part.writeText("x") })) {
            wipe(); lay()
            val p = loaded()
            assertTrue(p.carLost)
            assertNull(p.profileKey)
            p.mark(run, "x", Outcome.DONE, emptyMap())
            assertTrue("after a save and a kill", loaded().carLost)
        }
    }

    @Test fun `what is saved before the choice does not bring the car back, nor does what is loaded after that`() {
        for ((way, lay) in otherWays()) {
            wipe(); lay()
            loaded().run { mark(run, "x", Outcome.DONE, emptyMap()); mark(run, "y", Outcome.DONE, emptyMap()) }
            assertTrue(way, loaded().carLost)
            assertNull(way, loaded().profileKey)
            file.writeText("rubbish") // once more, from what is the copy of it by now
            assertTrue(way, loaded().carLost)
            assertNull(way, loaded().profileKey)
        }
    }

    @Test fun `once it is chosen it stays, in this process and the next`() {
        for ((way, lay) in otherWays()) for (car in listOf("cts-bnr", "other")) {
            wipe(); lay()
            val p = loaded()
            p.profileKey = car
            assertEquals(way, car, p.profileKey); assertFalse(way, p.carLost)
            assertEquals(way, car, loaded().profileKey); assertFalse(way, loaded().carLost)
            p.mark(run, "x", Outcome.DONE, emptyMap())
            assertEquals(way, car, loaded().profileKey); assertFalse(way, loaded().carLost)
        }
    }

    @Test fun `a choice that could not be saved counts now, and is asked for again`() {
        otherWays().values.first()()
        val p = loaded()
        part.mkdir(); File(part, "x").writeText("x") // nothing can be written there
        p.profileKey = "cts-bnr"
        assertFalse(p.saving)
        assertEquals("cts-bnr", p.profileKey)
        part.deleteRecursively()
        assertTrue(loaded().carLost)
        assertNull(loaded().profileKey)
    }

    @Test fun `taking the car away is no choice`() {
        otherWays().values.first()()
        val p = loaded()
        p.profileKey = null
        assertTrue(p.carLost)
        assertTrue(loaded().carLost)
    }

    @Test fun `a kill anywhere in what loading writes leaves no file with the car in its place`() {
        val v = saved("cts-bnr")
        part.writeBytes(v)
        loaded()
        val written = file.readBytes()
        assertFalse("the car is not in it", "cts-bnr" in String(written))
        assertFalse("nothing is left over", part.exists() || tmp2.exists())
        for (n in listOf(0, 9, written.size / 2, written.size)) {
            wipe()
            part.writeBytes(v); tmp2.writeBytes(written.copyOf(n))
            val p = loaded()
            assertTrue("$n", p.carLost); assertNull("$n", p.profileKey)
            assertEquals("$n", Outcome.DONE, p.outcome(run, "button:a"))
        }
        wipe()
        file.writeBytes(written); part.writeBytes(v) // killed before the old one was taken away
        assertTrue(loaded().carLost); assertNull(loaded().profileKey)
    }

    @Test fun `if what loading writes cannot be written, there is no car and the only good copy stays`() {
        val v = saved("cts-bnr")
        part.writeBytes(v)
        tmp2.mkdir(); File(tmp2, "x").writeText("x")
        val p = loaded()
        assertTrue(p.carLost); assertNull(p.profileKey); assertFalse(p.saving)
        assertEquals(v.toList(), part.readBytes().toList())
        assertTrue(loaded().carLost)
    }

    @Test fun `a file that names a car and says that it is lost has none`() {
        body("profile\tcts-bnr\ncarlost\n")
        assertTrue(loaded().carLost); assertNull(loaded().profileKey)
    }

    @Test fun `if loading itself fails there is no car`() {
        val p = Progress(object : File(file.path) { override fun exists(): Boolean = throw IllegalStateException("boom") })
        assertTrue(p.carLost); assertNull(p.profileKey)
    }

    @Test fun `with the car lost it is still known which runs were added, and the original id`() {
        val f = File(tmp.newFolder(), "p")
        Progress(f).run { profileKey = "cts-bnr"; originalId = 5; addedRuns = listOf("One") }
        part.writeBytes(f.readBytes())
        val p = loaded()
        assertTrue(p.carLost)
        assertEquals(5, p.originalId); assertEquals(listOf("One"), p.addedRuns); assertFalse(p.originalLost)
        assertEquals(listOf("One"), loaded().addedRuns)
    }

    @Test fun `answer keys are the agreed strings`() {
        assertEquals(
            listOf("changed", "followed", "note", "sent", "before", "after", "moved", "stop", "answer", "undo", "undoMoved", "heard", "camera"),
            with(AnswerKeys) { listOf(CHANGED, FOLLOWED, NOTE, SENT, BEFORE, AFTER, MOVED, STOP, ANSWER, UNDO, UNDO_MOVED, HEARD, CAMERA) },
        )
    }
}
