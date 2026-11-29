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
        assertEquals(Outcome.DONE, snap.outcome(s, "snapshot"))
        assertEquals(mapOf("busy" to "1032"), snap.answers(s, "snapshot"))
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
        assertNull(before.outcome(s, "x"))
        assertEquals("1", st.snapshot.answers(s, "x")["a"])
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
        assertEquals("49", st.snapshot.answers(s, "step")["n"])
        assertEquals(setOf("t"), threads)
        assertEquals("49", Progress(File(tmp.root, "progress")).answers(s, "step")["n"])
    }

    @Test fun `its problems are in the snapshot`() {
        File(tmp.root, "progress").writeText("rubbish")
        assertEquals(listOf("progress: could not be read"), store().snapshot.problems)
    }

    @Test fun `a last section that cannot be saved is a problem, and is still known`() {
        File(tmp.root, "last").mkdirs()
        File(tmp.root, "last/x").writeText("x")
        val st = store()
        assertEquals("not readable as one", listOf("store: FileNotFoundException"), st.snapshot.problems)
        st.setLast(s)
        assertEquals(s, st.snapshot.last)
        assertTrue(st.snapshot.problems.any { it.startsWith("store: ") })
    }
}
