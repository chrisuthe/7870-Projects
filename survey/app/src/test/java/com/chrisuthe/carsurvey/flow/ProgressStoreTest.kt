package com.chrisuthe.carsurvey.flow

import com.chrisuthe.carsurvey.core.Outcome
import com.chrisuthe.carsurvey.core.Progress
import com.chrisuthe.carsurvey.core.Restored
import com.chrisuthe.carsurvey.core.SectionId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.rules.TemporaryFolder
import org.junit.rules.Timeout
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class ProgressStoreTest {
    private val tmp = TemporaryFolder()
    @get:Rule val rules: RuleChain = RuleChain.outerRule(tmp).around(Timeout.seconds(30))

    private val s = SectionId.run("cts_h")
    private var changes = 0

    /** Everything at once, on the caller's thread. */
    private fun store() = ProgressStore(tmp.root, Executor { it.run() }) { changes++ }.also { it.load() }

    @Test fun `before it is loaded it says so`() {
        val st = ProgressStore(tmp.root, Executor { })
        assertFalse(st.snapshot.loaded)
        st.load()
        assertFalse(st.snapshot.loaded)
    }

    @Test fun `what is changed is in the snapshot, on the disk, and told once`() {
        val st = store()
        assertTrue(st.snapshot.loaded)
        changes = 0
        st.setProfile("cts-bnr")
        assertEquals(1, changes)
        st.mark(s, "snapshot", Outcome.DONE, mapOf("busy" to "1032"))
        st.addRun("One"); st.addRun("Two")
        st.restored(Restored.SAID_SO)
        st.setLast(s)
        val snap = st.snapshot
        assertEquals("cts-bnr", snap.profileKey)
        assertEquals(Outcome.DONE, snap.saved(s, "snapshot")?.outcome)
        assertEquals(mapOf("busy" to "1032"), snap.saved(s, "snapshot")!!.answers)
        assertEquals(listOf("One", "Two"), snap.added)
        assertEquals("Two", snap.survey.title(SectionId.added(2)))
        assertEquals(Restored.SAID_SO, snap.restored[s])
        assertEquals(s, snap.last)
        assertEquals(snap, store().snapshot)
        changes = 0
        st.refresh(); st.setLast(s); st.setProfile("cts-bnr")
        assertEquals(0, changes)
        st.clearRestored(s)
        assertNull(st.snapshot.restored[s])
    }

    @Test fun `a snapshot does not change behind the reader's back`() {
        val st = store()
        val before = st.snapshot
        val answers = HashMap(mapOf("a" to "1"))
        st.mark(s, "x", Outcome.DONE, answers)
        answers["a"] = "2"
        assertNull(before.saved(s, "x")?.outcome)
        assertEquals("1", st.snapshot.saved(s, "x")!!.answers["a"])
    }

    @Test fun `what the engine writes is seen after a refresh, in the same progress`() {
        val st = store()
        st.setProfile("cts-bnr")
        val p = st.await()
        assertSame(p, st.await())
        p.originalId = 5; p.seenId(s, 6)
        assertNull(st.snapshot.originalId)
        st.refresh()
        assertEquals(5, st.snapshot.originalId)
        assertEquals(mapOf(s to listOf(6)), st.snapshot.idsSeen)
    }

    @Test fun `it is loaded once, on its own thread, and in order, while the caller never waits`() {
        val ex = Executors.newSingleThreadExecutor { Thread(it, "t").apply { isDaemon = true } }
        val hold = CountDownLatch(1)
        ex.execute { hold.await() }
        val threads = HashSet<String>()
        val st = ProgressStore(tmp.root, ex) { threads += Thread.currentThread().name }
        st.load()
        repeat(50) { st.mark(s, "step", Outcome.DONE, mapOf("n" to "$it")) }
        assertFalse(st.snapshot.loaded)
        hold.countDown()
        assertNotNull(st.await())
        val done = CountDownLatch(1)
        ex.execute { done.countDown() }
        assertTrue(done.await(20, TimeUnit.SECONDS))
        assertEquals("49", st.snapshot.saved(s, "step")!!.answers["n"])
        assertEquals(setOf("t"), threads)
        assertEquals("49", Progress(File(tmp.root, "progress")).answers(s, "step")["n"])
    }

    @Test fun `its problems are in the snapshot`() {
        File(tmp.root, "progress").writeText("rubbish")
        assertEquals(listOf("progress: could not be read"), store().snapshot.problems)
    }

    private fun file(name: String) = File(tmp.root, name)

    @Test fun `the last section and the original id are kept beside it, checksummed`() {
        val st = store()
        st.setLast(s)
        assertEquals(s, store().snapshot.last)
        st.await().originalId = 1507707
        st.refresh()
        val text = file("last").readText()
        assertTrue(text, text.startsWith("carsurvey-last 1 "))
        assertTrue(text, "1507707" in text && s.value in text)
        assertFalse(file("last.tmp").exists())
        for (broken in listOf(text.replace("1507707", "1507708"), text.dropLast(3), "carsurvey-last 1 zz\nx", "", "\u0000\u0000")) {
            file("last").writeText(broken)
            assertNull(broken, store().snapshot.last)
        }
    }

    @Test fun `the form of before is still read`() {
        file("progress").delete()
        Progress(file("progress")).originalId = 5
        file("last").writeText("run:cts_h")
        val st = store()
        assertEquals(s, st.snapshot.last)
        assertEquals(5, st.snapshot.originalId)
        assertTrue("and replaced", file("last").readText().startsWith("carsurvey-last 1 "))
        assertEquals(s, store().snapshot.last)
    }

    /** As after some use, then closed. */
    private fun used() = store().run { await().originalId = 1507707; setLast(s); mark(s, "x", Outcome.DONE, emptyMap()) }
    private fun breakProgress() { file("progress").writeText("rubbish"); file("progress.bak").writeText("rubbish") }

    @Test fun `with the progress unreadable the original comes from there, before any engine is built`() {
        used()
        breakProgress()
        val st = store()
        assertEquals(1507707, st.await().originalId)
        assertEquals(1507707, st.snapshot.originalId)
        assertFalse(st.snapshot.originalLost)
        st.await().originalId = 25
        assertEquals(1507707, store().snapshot.originalId)
    }

    @Test fun `with the progress gone it does too`() {
        used()
        file("progress").delete(); file("progress.bak").delete()
        assertEquals(1507707, store().await().originalId)
    }

    @Test fun `with neither readable it is lost, for good`() {
        for (last in listOf<() -> Unit>({ file("last").writeText("rubbish") }, { file("last").delete() }, { file("last").writeText("run:cts_h") })) {
            tmp.root.listFiles()!!.forEach { it.delete() }
            used()
            breakProgress()
            last()
            val st = store()
            assertTrue(st.snapshot.originalLost)
            st.await().originalId = 25
            st.refresh()
            assertNull(st.snapshot.originalId)
            assertTrue(store().snapshot.originalLost)
        }
    }

    @Test fun `with the progress gone and something there it is lost`() {
        for (left in listOf("rubbish", "run:cts_h")) {
            tmp.root.listFiles()!!.forEach { it.delete() }
            file("last").writeText(left)
            assertTrue(left, store().snapshot.originalLost)
        }
    }

    @Test fun `with nothing there it is not lost`() {
        assertFalse(store().snapshot.originalLost)
        assertFalse(store().snapshot.originalLost)
        val st = store()
        st.setLast(s) // a section, and no id was seen yet
        assertFalse(store().snapshot.originalLost)
    }

    @Test fun `a readable progress is believed, whatever is beside it`() {
        used()
        file("last").writeText("rubbish")
        assertEquals(1507707, store().snapshot.originalId)
        assertTrue("and written again", "1507707" in file("last").readText())
    }

    @Test fun `an older copy of the progress, from before the id was seen, gets it from there`() {
        val st = store()
        st.mark(s, "x", Outcome.DONE, emptyMap())
        st.await().originalId = 1507707
        st.refresh()
        file("progress").writeText("rubbish")
        val again = store()
        assertEquals(listOf("progress: restored the previous copy"), again.snapshot.problems)
        assertEquals(1507707, again.snapshot.originalId)
    }

    @Test fun `a complete new one that was not moved yet is read`() {
        used()
        file("last").renameTo(file("last.tmp"))
        breakProgress()
        assertEquals(1507707, store().snapshot.originalId)
    }

    @Test fun `a last section that cannot be saved is still known`() {
        file("last").mkdirs()
        File(tmp.root, "last/x").writeText("x")
        val st = store()
        st.setLast(s)
        assertEquals(s, st.snapshot.last)
        assertTrue(st.snapshot.problems.any { it.startsWith("store: ") })
    }

    @Test fun `it says whether answers are being saved`() {
        val st = store()
        assertTrue(st.snapshot.saving)
        tmp.root.deleteRecursively()
        st.mark(s, "x", Outcome.DONE, emptyMap())
        assertFalse(st.snapshot.saving)
        tmp.root.mkdirs()
        st.mark(s, "y", Outcome.DONE, emptyMap())
        assertTrue(st.snapshot.saving)
    }

    @Test fun `a run is renamed`() {
        val st = store()
        st.addRun("One"); st.addRun("Two")
        st.renameRun(1, "Second"); st.renameRun(5, "x")
        assertEquals(listOf("One", "Second"), st.snapshot.added)
    }
}
