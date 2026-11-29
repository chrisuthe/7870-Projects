package com.chrisuthe.carsurvey.flow

import com.chrisuthe.carsurvey.core.DeviceFacts
import com.chrisuthe.carsurvey.core.Outcome
import com.chrisuthe.carsurvey.core.Report
import com.chrisuthe.carsurvey.core.SectionId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.IOException

/** Apps and restarts, and Notes: they record nothing. */
class AppsNotesTest : FlowRig() {
    private val apps = SectionId.APPS
    private val notes = SectionId.NOTES
    private val a get() = flow.apps
    private fun text() = a.page().joinToString("\n") { it.text }

    private fun inApps() {
        atHome()
        flow.open(apps)
        assertEquals(Place.Apps, flow.place)
    }

    private fun ready() {
        usage.allowed = true
        inApps()
    }

    private val some = UsageResult.Saved(events = 12, cut = false)

    // Apps and restarts

    @Test fun `it says what is read, records nothing and is no RESUME`() {
        inApps()
        assertTrue(text(), "7 days" in text() && "app1, app2" in text())
        assertEquals(emptyList<String>(), car.did)
        assertNull(flow.run)
        assertNull(flow.resumable())
        assertEquals(emptyList<String>(), usage.reads)
        assertTrue(flow.back())
        assertEquals(Place.Home, flow.place)
    }

    @Test fun `the box is off at every visit`() {
        ready()
        assertFalse(a.showAll)
        a.tick()
        assertTrue(a.showAll)
        flow.home()
        flow.open(apps)
        assertFalse(a.showAll)
        a.read()
        assertEquals(listOf("read all names: false"), usage.reads)
        a.tick()
        assertFalse("not while it reads: what is read is what was ticked", a.showAll)
        usage.done!!(some)
        a.tick(); a.read()
        assertEquals("read all names: true", usage.reads.last())
    }

    @Test fun `without access nothing is read, and it is seen on coming back`() {
        inApps()
        assertFalse(a.allowed)
        assertTrue(text(), "OPEN USAGE ACCESS" in text())
        a.read()
        assertEquals(emptyList<String>(), usage.reads)
        flow.shown(false)
        usage.allowed = true
        flow.shown(true)
        assertTrue(a.allowed)
        assertFalse(text(), "OPEN USAGE ACCESS" in text())
        a.read()
        assertEquals(1, usage.reads.size)
    }

    @Test fun `a unit that has no such screen`() {
        inApps()
        a.noScreen()
        assertTrue(text(), "This unit has no such screen. Skip this one." in text())
        flow.home(); flow.open(apps)
        assertFalse(text(), "no such screen" in text())
    }

    @Test fun `it shows that it works, and is done once it is saved`() {
        ready()
        a.read()
        assertTrue(a.reading)
        assertTrue(text(), "Reading" in text())
        a.read(); a.skip()
        assertEquals("once at a time", 1, usage.reads.size)
        assertEquals(Place.Apps, flow.place)
        assertNull(progress.outcome(apps, "apps"))
        usage.done!!(some)
        assertFalse(a.reading)
        assertTrue(text(), "Saved: 12 events." in text())
        assertEquals(Outcome.DONE, progress.outcome(apps, "apps"))
        assertEquals(mapOf("events" to "12", "cut" to "false", "allNames" to "false"), answers("apps", apps))
        assertEquals("✓ all done", Words.progress(flow.count(apps)))
    }

    @Test fun `it says so if it was cut`() {
        ready()
        a.read(); usage.done!!(UsageResult.Saved(200_000, cut = true))
        assertTrue(text(), "There were more than that. The newest 200000 are kept." in text())
        assertEquals("true", answers("apps", apps)["cut"])
    }

    @Test fun `it goes on when the page is left, and nothing is read twice at once`() {
        ready()
        a.tick(); a.read()
        flow.home()
        flow.open(apps)
        assertTrue(a.reading)
        a.read()
        assertEquals(1, usage.reads.size)
        flow.home()
        usage.done!!(some)
        assertEquals(Place.Home, flow.place)
        assertEquals("what was ticked then", "true", answers("apps", apps)["allNames"])
        flow.open(apps)
        assertTrue(text(), "Done before: 12 events. READ IT NOW reads it again." in text())
    }

    @Test fun `if it fails it is not done, and can be tried again`() {
        ready()
        a.read(); usage.done!!(UsageResult.NotSaved)
        assertTrue(text(), "It could not be saved. Storage may be full. Tap READ IT NOW to try again." in text())
        assertFalse(text(), "Nothing could be read." in text())
        assertNull(progress.outcome(apps, "apps"))
        a.read()
        assertFalse(text(), "It could not be saved." in text())
        usage.done!!(some)
        assertEquals(Outcome.DONE, progress.outcome(apps, "apps"))
        a.read(); usage.done!!(UsageResult.NotSaved)
        assertEquals("what there was stays", "12", answers("apps", apps)["events"])
    }

    @Test fun `access that is gone when it reads is not a result`() {
        ready()
        a.read(); usage.done!!(UsageResult.NoAccess)
        assertFalse(a.allowed)
        assertNull(progress.outcome(apps, "apps"))
        assertTrue(text(), "OPEN USAGE ACCESS" in text())
    }

    @Test fun `SKIP writes the own exits, and never instead of what was read`() {
        inApps()
        assertTrue(a.canSkip)
        a.skip()
        assertEquals(listOf("own only"), usage.reads)
        assertEquals("it stays until that is written", Place.Apps, flow.place)
        a.skip(); a.read()
        assertEquals("once", listOf("own only"), usage.reads)
        assertEquals("a kill meanwhile loses nothing", Outcome.SKIPPED, progress.outcome(apps, "apps"))
        usage.done!!(UsageResult.Saved(0, cut = false))
        assertEquals(Place.Home, flow.place)
        assertFalse(a.skipFailed)
        assertEquals("✓ done, 1 skipped", Words.progress(flow.count(apps)))

        usage.allowed = true
        flow.open(apps)
        assertTrue("also after a skip it can be read", a.canSkip)
        a.read(); usage.done!!(some)
        assertFalse(a.canSkip)
        a.skip()
        assertEquals("", listOf("own only", "read all names: false"), usage.reads)
        assertEquals(Place.Apps, flow.place)
    }

    @Test fun `a SKIP whose file fails says so, with NEXT`() {
        inApps()
        a.skip(); usage.done!!(UsageResult.NotSaved)
        assertEquals(Place.Apps, flow.place)
        assertTrue(a.skipFailed)
        assertTrue(text(), "What could be written without it was not saved. Storage may be full." in text())
        assertEquals(Outcome.SKIPPED, progress.outcome(apps, "apps"))
        a.next()
        assertEquals(Place.Home, flow.place)
        flow.open(apps)
        assertFalse("it was of that visit", a.skipFailed)
        a.next()
        assertEquals("NEXT is nowhere else", Place.Apps, flow.place)
    }

    @Test fun `a SKIP that ends after the page was left takes nobody away from where they are`() {
        inApps()
        a.skip()
        flow.home(); flow.open(apps)
        usage.done!!(UsageResult.Saved(0, cut = false))
        assertEquals(Place.Apps, flow.place)
        assertFalse(a.reading)
        a.skip()
        flow.home(); flow.more()
        usage.done!!(UsageResult.NotSaved)
        assertEquals(Place.More, flow.place)
        flow.back(); flow.open(apps)
        assertFalse(a.skipFailed)
    }

    @Test fun `a reading that gave nothing is no result, and has a sentence of its own`() {
        ready()
        a.read(); usage.done!!(UsageResult.Nothing)
        assertTrue(text(), "Nothing could be read. Tap READ IT NOW again, or skip this one." in text())
        assertFalse(text(), "could not be saved" in text())
        assertNull(progress.outcome(apps, "apps"))
        assertTrue("SKIP stays", a.canSkip)
        a.read()
        assertFalse(text(), "Nothing could be read." in text())
        usage.done!!(some)
        a.read(); usage.done!!(UsageResult.Nothing)
        assertEquals("what there was stays", "12", answers("apps", apps)["events"])
        assertFalse(a.canSkip)
        assertTrue(text(), "Nothing could be read. Tap READ IT NOW again. What was saved before is still there." in text())
        assertFalse(text(), "skip this one" in text())
    }

    @Test fun `a reading that was begun on an earlier visit says nothing, and its result stays`() {
        for (r in listOf(some, UsageResult.Nothing, UsageResult.NotSaved, UsageResult.NoAccess)) {
            ready()
            a.read()
            flow.home(); flow.open(apps)
            usage.done!!(r)
            assertFalse(a.reading)
            assertNull("$r", a.result)
            assertNull("$r", a.failed)
            assertTrue("$r", a.allowed)
            assertEquals("what was read is read", "12", answers("apps", apps)["events"])
            flow.home()
        }
        flow.open(apps)
        assertTrue(text(), "Done before: 12 events." in text())
    }

    @Test fun `what a kill left of a write is taken away when the page is opened`() {
        inApps()
        assertEquals(1, usage.cleaned)
        flow.home(); flow.open(apps)
        assertEquals(2, usage.cleaned)
    }

    // What is read, and the file

    private class Source : UsageSource {
        override var allowed = true
        override val wallMs = 1_000L
        override val uptimeMs = 400L
        var all: List<Triple<Long, Int, String?>>? = listOf(Triple(5L, 1, "a.b"))
        var throwing = false
        var exits = true

        override fun events(to: (Long, Int, String?) -> Unit): Boolean {
            all?.forEach { to(it.first, it.second, it.third) }
            if (throwing) throw SecurityException()
            return all != null
        }

        override fun exits(to: (Long, Int, Int, Int) -> Unit) { if (exits) to(7, 3, 9, 100) else throw SecurityException() }
    }

    private val problems = ArrayList<String>()
    private val dir by lazy { tmp.newFolder() }
    private val source = Source()
    private val reader by lazy { UsageReader(source, UsageFile(dir), "own") { problems += it.javaClass.simpleName } }
    private fun written() = File(dir, "usage.jsonl").takeIf { it.exists() }?.readText()

    @Test fun `what is read is written`() {
        assertEquals(UsageResult.Saved(1, cut = false), reader.read(events = true, showAll = false))
        assertEquals(
            listOf(
                """{"t":5,"type":1,"pkg":"app1"}""", """{"t":7,"reason":3,"status":9,"importance":100}""",
                """{"boot":600,"uptime":400,"read":1000,"access":true,"events":1,"cut":false,"allNames":false}""", "",
            ),
            written()!!.split("\n"),
        )
    }

    @Test fun `access is what it is, also at SKIP`() {
        for (access in listOf(true, false)) {
            source.allowed = access
            assertEquals(UsageResult.Saved(0, cut = false), reader.read(events = false, showAll = false))
            assertTrue(written(), "\"access\":$access,\"events\":0" in written()!!)
            assertFalse("no event", "app1" in written()!!)
        }
        assertEquals(UsageResult.NoAccess, reader.read(events = true, showAll = false))
    }

    @Test fun `a reading that fails or gives nothing leaves the old file`() {
        reader.read(events = true, showAll = false)
        val old = written()
        val ways = listOf<Pair<String, () -> Unit>>(
            "null" to { source.all = null }, "empty" to { source.all = emptyList() },
            "only kinds that nobody was told about" to { source.all = listOf(Triple(1L, 5, "x.y")) },
            "it throws" to { source.all = listOf(Triple(1L, 1, "x.y")); source.throwing = true },
        )
        for ((what, way) in ways) {
            way()
            assertEquals(what, UsageResult.Nothing, reader.read(events = true, showAll = false))
            assertEquals(what, old, written())
        }
        assertEquals(listOf("SecurityException"), problems)
    }

    @Test fun `exits that cannot be read take nothing else away`() {
        source.exits = false
        assertEquals(UsageResult.Saved(1, cut = false), reader.read(events = true, showAll = false))
        assertEquals(listOf("SecurityException"), problems)
        assertTrue("app1" in written()!!)
    }

    @Test fun `a file that cannot be written is said so`() {
        File(dir, "usage.jsonl.tmp").mkdir()
        File(dir, "usage.jsonl.tmp/x").writeText("in the way")
        assertEquals(UsageResult.NotSaved, reader.read(events = true, showAll = false))
        assertEquals(UsageResult.NotSaved, reader.read(events = false, showAll = false))
        assertNull(written())
    }

    @Test fun `what a kill left is cleaned away, and the file stays`() {
        reader.read(events = true, showAll = false)
        val old = written()
        File(dir, "usage.jsonl.tmp").writeText("half, with names")
        reader.clean()
        assertEquals(listOf("usage.jsonl"), dir.list()!!.toList())
        assertEquals(old, written())
        reader.clean()
    }

    @Test fun `the file is replaced whole, or stays as it was`() {
        val dir = tmp.newFolder()
        val file = UsageFile(dir)
        file.write(sequenceOf("one", "two"))
        assertEquals("one\ntwo\n", File(dir, "usage.jsonl").readText())
        assertThrows(IOException::class.java) { file.write(sequence { yield("new"); throw IOException() }) }
        assertEquals("one\ntwo\n", File(dir, "usage.jsonl").readText())
        file.write(sequenceOf("three"))
        assertEquals("three\n", File(dir, "usage.jsonl").readText())
        assertEquals("nothing is left beside it", listOf("usage.jsonl"), dir.list()!!.toList())
    }

    @Test fun `its names are none that the progress looks at`() {
        val dir = tmp.newFolder()
        assertThrows(IOException::class.java) { UsageFile(dir).write(sequence { yield("half"); throw IOException() }) }
        assertEquals("nothing is left of it", emptyList<String>(), dir.list()!!.toList())
        File(dir, "usage.jsonl.tmp").writeText("of a kill")
        val store = ProgressStore(dir, { it.run() }).also { it.load() }
        assertFalse("an id that comes may become the first one", store.snapshot.originalLost)
    }

    @Test fun `it makes the directory if there is none yet`() {
        val dir = File(tmp.newFolder(), "survey")
        UsageFile(dir).write(sequenceOf("x"))
        assertEquals("x\n", File(dir, "usage.jsonl").readText())
    }

    // Notes

    private fun inNotes() {
        atHome()
        flow.open(notes)
        assertEquals(Place.Notes, flow.place)
    }

    @Test fun `what is typed is saved as typed, however the page is left, and shown again`() {
        val ways = listOf<Pair<String, () -> Unit>>(
            "SAVE" to { flow.notes.leave() }, "BACK" to { flow.back() }, "HOME" to { flow.home() }, "leaving the app" to { flow.shown(false) },
        )
        atHome()
        for ((what, way) in ways) {
            flow.shown(true)
            if (flow.place != Place.Home) flow.home()
            flow.open(notes)
            val typed = " $what\n  second line \n"
            flow.drafts["notes"] = typed
            way()
            assertEquals(what, mapOf("note" to typed), answers("notes", notes))
            assertEquals(Outcome.DONE, progress.outcome(notes, "notes"))
            flow.drafts["notes"] = "something else"
            flow.shown(true)
            if (flow.place != Place.Notes) flow.open(notes)
            if (what != "leaving the app") assertEquals(what, typed, flow.drafts["notes"])
        }
        assertEquals("nothing is recorded for it", emptyList<String>(), car.did.filter { it.startsWith("start") })
        assertEquals(emptyList<String>(), said)
    }

    @Test fun `leaving the app keeps the page and what is typed`() {
        inNotes()
        flow.drafts["notes"] = "half a"
        flow.shown(false); flow.shown(true)
        assertEquals(Place.Notes, flow.place)
        assertEquals("half a", flow.drafts["notes"])
        assertEquals("half a", answers("notes", notes)["note"])
    }

    @Test fun `nothing typed is not done, and a text that is taken out is gone`() {
        inNotes()
        flow.notes.leave()
        assertNull(progress.outcome(notes, "notes"))
        assertEquals("not started", Words.progress(flow.count(notes)))
        flow.open(notes)
        flow.drafts["notes"] = "x"
        flow.notes.leave()
        assertEquals("✓ all done", Words.progress(flow.count(notes)))
        flow.open(notes)
        flow.drafts["notes"] = ""
        flow.notes.leave()
        assertEquals(emptyMap<String, String>(), answers("notes", notes))
        assertEquals(Outcome.SKIPPED, progress.outcome(notes, "notes"))
    }

    @Test fun `SKIP, which takes nothing away that was typed`() {
        inNotes()
        flow.notes.skip()
        assertEquals(Outcome.SKIPPED, progress.outcome(notes, "notes"))
        assertEquals(Place.Home, flow.place)
        flow.open(notes)
        flow.drafts["notes"] = "y"
        flow.notes.skip()
        assertEquals(Outcome.DONE, progress.outcome(notes, "notes"))
        assertEquals("y", answers("notes", notes)["note"])
    }

    @Test fun `the details of the welcome stay where they are`() {
        inNotes()
        flow.home()
        flow.more(); flow.changeDetails()
        flow.drafts["details.car"] = "A car"
        flow.saveDetails(); flow.back()
        flow.open(notes)
        assertEquals("", flow.drafts["notes"])
        flow.drafts["notes"] = "n"
        flow.back()
        assertEquals(mapOf("car" to "A car"), answers("details", notes))
    }

    @Test fun `notes of another page are not saved here`() {
        atHome()
        flow.drafts["notes"] = "left over"
        flow.shown(false); flow.home()
        assertNull(progress.outcome(notes, "notes"))
    }

    // What both have in common

    @Test fun `neither takes RESUME from a run`() {
        inCurrent()
        flow.home()
        assertEquals(cur, flow.resumable())
        flow.open(notes); flow.drafts["notes"] = "x"; flow.back()
        usage.allowed = true
        flow.open(apps); a.read(); usage.done!!(some); flow.back()
        assertEquals(cur, flow.resumable())
    }

    @Test fun `in the report`() {
        ready()
        a.read(); usage.done!!(some); flow.back()
        flow.open(notes); flow.drafts["notes"] = "one\ntwo"; flow.back()
        val text = Report.text(progress, flow.snap.survey, DeviceFacts("b", "d", null, null, emptyList(), emptyList()), emptyList())
        fun part(title: String) = text.substringAfter("== $title ==\n").substringBefore("\n==").trim().lines().map { it.trim() }
        assertEquals(listOf("Apps and restarts: done", "allNames: false", "cut: false", "events: 12"), part("Apps and restarts"))
        assertEquals(listOf("Notes: done", "note: one", "two"), part("Notes"))
    }
}
