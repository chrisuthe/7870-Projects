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
        st.setProfile("cts-bnr")
        st.setLast(s) // a section, and no id was seen yet
        assertFalse(store().snapshot.originalLost)
        st.await().originalId = 1507707
        assertEquals(1507707, store().snapshot.originalId)
    }

    // K4: whatever goes wrong there, no later id becomes the original one

    private fun locked(what: Throwable = java.io.IOException("locked")) = LastFile(tmp.root) { throw what }

    private fun assertLost(why: String, st: ProgressStore) {
        st.await().originalId = 1573243 // as the engine does with the next id
        st.refresh()
        assertNull(why, st.snapshot.originalId)
        assertTrue(why, st.snapshot.originalLost)
        val next = store()
        next.await().originalId = 25
        assertNull("$why, after a restart", next.await().originalId)
    }

    private fun opened(last: LastFile = LastFile(tmp.root), list: (File) -> Array<String>? = { it.list() }) =
        ProgressStore(tmp.root, Executor { it.run() }, last, list).also { it.load() }

    private fun empty() = tmp.root.listFiles()!!.forEach { it.deleteRecursively() }

    @Test fun `a last file that cannot be read is there and unreadable`() {
        for (t in listOf(java.io.IOException("locked"), SecurityException(), OutOfMemoryError())) {
            empty()
            used()
            breakProgress()
            val st = opened(locked(t))
            file("last").delete()
            assertLost("$t", st)
        }
    }

    @Test fun `with the progress gone and a last file that cannot be read it is lost`() {
        used()
        file("progress").delete(); file("progress.bak").delete()
        val st = opened(locked())
        file("last").delete()
        assertLost("gone", st)
    }

    /** A last file that is right, and says that no id was seen. */
    private fun withoutId() {
        empty()
        store().run { setProfile("cts-bnr"); setLast(s) }
        assertFalse("original" in file("last").readText())
    }

    @Test fun `a progress that cannot be read is lost, though the last file says that no id was seen`() {
        withoutId()
        breakProgress()
        assertLost("both", opened())
        withoutId()
        file("progress.bak").delete()
        file("progress").writeText("rubbish")
        assertLost("no bak", opened())
        withoutId()
        file("progress").delete()
        file("progress.bak").writeText("rubbish")
        assertLost("only a bak", opened())
    }

    @Test fun `a temp file of the progress that cannot be read counts as one`() {
        for (name in listOf("progress.tmp", "progress.tmp2")) {
            empty()
            file(name).writeText("carsurvey-progress 1 abc\nhalf of")
            assertLost(name, opened())
        }
    }

    @Test fun `an older copy of the progress without the id is lost, if the last file has none either`() {
        withoutId()
        file("progress").copyTo(file("progress.bak"), overwrite = true)
        file("progress").writeText("rubbish")
        val st = opened()
        assertEquals(listOf("progress: restored the previous copy"), st.snapshot.problems)
        assertLost("previous", st)
    }

    @Test fun `once lost it stays so, also if the progress goes and the last file stays`() {
        used()
        breakProgress()
        file("last").writeText("rubbish")
        val st = opened()
        st.setLast(s)
        assertTrue(st.snapshot.originalLost)
        file("progress").delete(); file("progress.bak").delete()
        assertLost("gone", opened())
    }

    @Test fun `a directory that cannot be listed ends in lost`() {
        for (list in listOf<(File) -> Array<String>?>({ null }, { throw SecurityException() })) {
            empty()
            assertLost("listing", opened(list = list))
        }
    }

    @Test fun `a progress that is listed and cannot be reached ends in lost`() {
        assertLost("listed", opened(list = { arrayOf("progress") }))
    }

    @Test fun `an id that was read from the last file is used, whatever else is unreadable`() {
        used()
        breakProgress()
        file("last").copyTo(file("last.tmp"))
        val half = LastFile(tmp.root) { if (it.name == "last") throw java.io.IOException() else it.readText() }
        assertEquals(1507707, opened(half).snapshot.originalId)
        breakProgress()
        assertEquals("not listed", 1507707, opened(list = { null }).snapshot.originalId)
    }

    @Test fun `a readable progress is believed, though the last file cannot be read`() {
        used()
        assertEquals(1507707, opened(locked()).snapshot.originalId)
    }

    // K4: what lies beside a readable progress without an id

    private var made = 0

    /** A progress file as it is written, complete. */
    private fun bytes(id: Int?, lost: Boolean = false): ByteArray {
        val f = File(tmp.root.parentFile, "${tmp.root.name}-made-${made++}")
        try {
            val p = Progress(f)
            p.profileKey = "other"
            p.originalId = id
            if (lost) p.loseOriginal()
            return f.readBytes()
        } finally {
            tmp.root.parentFile.listFiles { _, n -> n.startsWith("${tmp.root.name}-made-") }!!.forEach { it.delete() }
        }
    }

    private fun assertKnown(why: String, id: Int, st: ProgressStore = opened()) {
        st.await().originalId = 1573243
        st.refresh()
        assertEquals(why, id, st.snapshot.originalId)
        assertFalse(why, st.snapshot.originalLost)
        assertEquals("$why, after a restart", id, store().await().originalId)
    }

    /** No id was ever seen, and the next one is the original. */
    private fun assertNone(why: String, st: ProgressStore = opened()) {
        assertFalse(why, st.snapshot.originalLost)
        st.await().originalId = 25
        assertEquals(why, 25, st.await().originalId)
    }

    @Test fun `a torn temp file beside a readable progress without an id is lost`() {
        val whole = bytes(1507707)
        for (name in listOf("progress.tmp", "progress.tmp2")) {
            for (n in listOf(0, 1, 20, whole.size / 2, whole.size - 1)) {
                withoutId()
                file(name).writeBytes(whole.copyOf(n))
                assertLost("$name, $n bytes", opened())
            }
        }
    }

    @Test fun `a complete one that was not moved gives the id`() {
        for (name in listOf("progress.tmp", "progress.tmp2", "progress.bak")) {
            withoutId()
            file(name).writeBytes(bytes(1507707))
            assertKnown(name, 1507707)
        }
        withoutId()
        for (name in listOf("progress.tmp", "progress.bak")) file(name).writeBytes(bytes(1507707))
        assertKnown("they agree", 1507707)
        withoutId()
        file("progress.tmp").writeText("torn")
        file("progress.bak").writeBytes(bytes(1507707))
        assertKnown("one is torn, and contradicts nothing", 1507707)
    }

    @Test fun `saves that failed when the id came are seen at the next start`() {
        withoutId()
        val p = Progress(file("progress"))
        @Suppress("UNCHECKED_CAST")
        p.mark(s, "x", Outcome.DONE, mapOf("a" to null) as Map<String, String>) // nothing can be saved from here on
        p.originalId = 1507707
        assertFalse(p.saving)
        assertLost("the progress", opened())
        withoutId()
        file("last.tmp").writeText("carsurvey-last 1 ab")
        assertLost("the last file", opened())
        withoutId()
        file("progress.tmp").writeText("")
        file("last.tmp").writeText("")
        assertLost("both, with nothing written", opened())
    }

    @Test fun `if they contradict each other it is lost`() {
        withoutId()
        file("progress.tmp").writeBytes(bytes(1507707))
        file("progress.tmp2").writeBytes(bytes(1573243))
        assertLost("two ids", opened())
        withoutId()
        file("progress.tmp").writeBytes(bytes(null, lost = true))
        file("progress.bak").writeBytes(bytes(1507707))
        assertLost("one says that it was lost", opened())
        withoutId()
        file("progress.bak").writeBytes(bytes(null, lost = true))
        assertLost("the older one says so", opened())
    }

    @Test fun `a temp file without an id is lost, a bak without one is ordinary`() {
        for (name in listOf("progress.tmp", "progress.tmp2")) {
            withoutId()
            file(name).writeBytes(bytes(null))
            assertLost(name, opened())
        }
        withoutId()
        file("progress.bak").writeBytes(bytes(null))
        assertNone("bak")
        withoutId()
        store().run { setProfile("other"); addRun("One") }
        assertTrue(file("progress.bak").exists())
        assertNone("after some saves")
        withoutId()
        file("progress.bak").writeText("rubbish")
        assertLost("a bak that cannot be read", opened())
    }

    @Test fun `an id in the progress or in the last file still wins`() {
        used()
        file("progress.tmp").writeBytes(bytes(1573243))
        file("progress.tmp2").writeText("torn")
        file("last.tmp").writeText("torn")
        assertKnown("progress", 1507707)
        val last = file("last").readBytes()
        withoutId()
        file("last").writeBytes(last)
        file("progress.tmp").writeBytes(bytes(1573243))
        assertKnown("last", 1507707)
    }

    @Test fun `a last file or its temp file that cannot be read is lost, one that can and has no id is not`() {
        withoutId()
        assertLost("locked", opened(locked()))
        withoutId()
        file("last").writeText("rubbish")
        assertLost("rubbish", opened())
        withoutId()
        val right = file("last").readBytes()
        file("last.tmp").writeBytes(right.copyOf(right.size - 1))
        assertLost("torn", opened())
        withoutId()
        file("last").copyTo(file("last.tmp"))
        assertNone("complete")
        withoutId()
        file("last").delete()
        assertNone("none yet")
    }

    /** What [LastFile] writes for it. */
    private fun lastBytes(id: Int?): ByteArray {
        val d = tmp.newFolder("made${made++}")
        LastFile(d).write(LastFile.Content(s, id))
        return File(d, "last").readBytes()
    }

    @Test fun `a last file without an id does not hide the one in its temp file`() {
        withoutId()
        file("last").writeBytes(lastBytes(null))
        file("last.tmp").writeBytes(lastBytes(1507707))
        assertKnown("not moved", 1507707)
        withoutId()
        file("last").writeBytes(lastBytes(1507707))
        file("last.tmp").writeBytes(lastBytes(1573243))
        assertKnown("the last file itself wins", 1507707)
        withoutId()
        file("last").writeBytes(lastBytes(null))
        file("last.tmp").writeBytes(lastBytes(null))
        assertNone("neither has one")
    }

    @Test fun `a last file that cannot be moved into place leaves its temp file, complete`() {
        val d = tmp.newFolder("blocked")
        assertTrue(File(d, "last/x").mkdirs())
        assertTrue(runCatching { LastFile(d).write(LastFile.Content(s, 1507707)) }.isFailure)
        assertEquals(1507707, LastFile(d).read(listOf("last", "last.tmp")).content?.original)
    }

    @Test fun `a kill at any point of a save does not lose an id that is known`() {
        fun known() { empty(); used(); store().setProfile("other") }
        val next = bytes(1507707)
        for (name in listOf("progress.tmp", "progress.tmp2")) {
            for (n in listOf(0, 1, next.size / 2, next.size - 1, next.size)) {
                known()
                file(name).writeBytes(next.copyOf(n))
                assertKnown("writing $name, $n bytes", 1507707)
                known()
                file("last").delete()
                file(name).writeBytes(next.copyOf(n))
                assertKnown("the same without a last file", 1507707)
            }
            known()
            file("last").delete()
            file("progress.bak").delete()
            file("progress").renameTo(file("progress.bak"))
            file(name).writeBytes(next)
            assertKnown("between the two moves of $name", 1507707)
            known()
            file("last").delete()
            file("progress").writeBytes(next)
            assertKnown("after them", 1507707)
        }
    }

    @Test fun `a kill in the save that brings the id does not lose it once it is complete`() {
        for (name in listOf("progress.tmp", "progress.tmp2")) {
            withoutId()
            file(name).writeBytes(bytes(1507707))
            assertKnown("not moved", 1507707)
            withoutId()
            file("progress").renameTo(file("progress.bak"))
            file(name).writeBytes(bytes(1507707))
            assertKnown("between the moves", 1507707)
        }
    }

    @Test fun `a kill between the moves before any id was seen is ordinary`() {
        for (name in listOf("progress.tmp", "progress.tmp2")) {
            withoutId()
            file("progress").renameTo(file("progress.bak"))
            file(name).writeBytes(bytes(null))
            assertNone(name)
        }
        withoutId()
        file("progress").delete()
        file("progress.tmp").writeBytes(bytes(null))
        assertNone("the first save of all")
    }

    @Test fun `a fresh install is not lost, from the first start to the first id`() {
        assertNone("nothing there")
        empty()
        store()
        assertNone("started once")
        empty()
        store().setProfile("cts-bnr")
        store().run { mark(SectionId.NOTES, "details", Outcome.DONE, emptyMap()); addRun("One"); setLast(s) }
        store()
        assertNone("used without a connection")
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

    @Test fun `each problem is told once, when it is there`() {
        val told = ArrayList<String>()
        file("progress").writeText("rubbish")
        val st = ProgressStore(tmp.root, Executor { it.run() }, onProblem = { told += it }).also { it.load() }
        assertEquals(listOf("progress: could not be read"), told)
        st.refresh(); st.setProfile("cts-bnr"); st.addRun("x")
        assertEquals(1, told.size)
        val bak = file("progress.bak")
        bak.deleteRecursively(); bak.mkdir(); File(bak, "x").writeText("x")
        st.addRun("y"); st.addRun("z")
        assertEquals(st.snapshot.problems, told)
        assertEquals(2, told.size)
    }

    @Test fun `what the engine's saves leave is told with the next look at it`() {
        val told = ArrayList<String>()
        val st = ProgressStore(tmp.root, Executor { it.run() }, onProblem = { told += it }).also { it.load() }
        val bak = file("progress.bak")
        st.setProfile("a")
        bak.deleteRecursively(); bak.mkdir(); File(bak, "x").writeText("x")
        st.await().seenId(s, 5)
        assertEquals(emptyList<String>(), told)
        st.refresh()
        assertEquals(1, told.size)
    }

    @Test fun `what goes wrong around the progress is told too`() {
        val told = ArrayList<String>()
        ProgressStore(tmp.root, Executor { it.run() }, list = { throw OutOfMemoryError("secret") }, onProblem = { told += it }).load()
        assertEquals(listOf("store: OutOfMemoryError"), told)
    }

    @Test fun `whoever is told may throw`() {
        file("progress").writeText("rubbish")
        val st = ProgressStore(tmp.root, Executor { it.run() }, onProblem = { throw IllegalStateException() }).also { it.load() }
        assertTrue(st.snapshot.read)
        st.setProfile("cts-bnr")
        assertEquals("cts-bnr", st.snapshot.profileKey)
    }

    @Test fun `a run is renamed`() {
        val st = store()
        st.addRun("One"); st.addRun("Two")
        st.renameRun(1, "Second"); st.renameRun(5, "x")
        assertEquals(listOf("One", "Second"), st.snapshot.added)
    }
}
