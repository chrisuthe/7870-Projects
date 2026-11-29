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

    private val some = UsageResult(events = 12, cut = false, access = true)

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
        a.read(); usage.done!!(UsageResult(200_000, cut = true, access = true))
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
        a.read(); usage.done!!(null)
        assertTrue(text(), "It could not be saved." in text())
        assertNull(progress.outcome(apps, "apps"))
        a.read()
        assertFalse(text(), "It could not be saved." in text())
        usage.done!!(some)
        assertEquals(Outcome.DONE, progress.outcome(apps, "apps"))
        a.read(); usage.done!!(null)
        assertEquals("what there was stays", "12", answers("apps", apps)["events"])
    }

    @Test fun `access that is gone when it reads is not a result`() {
        ready()
        a.read(); usage.done!!(UsageResult(0, cut = false, access = false))
        assertFalse(a.allowed)
        assertNull(progress.outcome(apps, "apps"))
        assertTrue(text(), "OPEN USAGE ACCESS" in text())
    }

    @Test fun `SKIP writes the own exits, and never instead of what was read`() {
        inApps()
        assertTrue(a.canSkip)
        a.skip()
        assertEquals(listOf("own only"), usage.reads)
        assertEquals(Outcome.SKIPPED, progress.outcome(apps, "apps"))
        assertEquals(Place.Home, flow.place)
        assertEquals("✓ done, 1 skipped", Words.progress(flow.count(apps)))
        usage.done!!(UsageResult(0, cut = false, access = false))
        assertEquals("nothing changes when it is written", Outcome.SKIPPED, progress.outcome(apps, "apps"))

        usage.allowed = true
        flow.open(apps)
        assertTrue("also after a skip it can be read", a.canSkip)
        a.read(); usage.done!!(some)
        assertFalse(a.canSkip)
        a.skip()
        assertEquals("", listOf("own only", "read all names: false"), usage.reads)
        assertEquals(Place.Apps, flow.place)
    }

    // The file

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
        assertEquals(listOf("usage.jsonl.tmp"), dir.list()!!.toList())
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
