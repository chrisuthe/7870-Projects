package com.chrisuthe.carsurvey.flow

import com.chrisuthe.carsurvey.StartOutcome
import com.chrisuthe.carsurvey.core.DeviceParts
import com.chrisuthe.carsurvey.core.Lack
import com.chrisuthe.carsurvey.core.Part
import com.chrisuthe.carsurvey.core.Restored
import com.chrisuthe.carsurvey.core.SectionId
import com.chrisuthe.carsurvey.core.UsageNamed
import com.chrisuthe.carsurvey.flow.ExportFlow.Page
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneId
import java.util.Locale

class ExportFlowTest : FlowRig() {
    private val e get() = flow.export
    private fun text() = e.page().joinToString("\n") { it.text }
    private val mb = 1024L * 1024
    private val unit = DeviceReading(DeviceParts(), emptyList(), "b", "d")
    private val main = SavedFile("carsurvey-20261129-1405.zip", "content://x/1", 5 * mb)
    private val maker = SavedFile("carsurvey-vendor-20261129-1405.zip", "content://x/2", 90 * mb)
    private val ms = Contents.Offer("com.syu.ms", 101 * mb + mb / 5)

    private fun contents(usage: UsageNamed? = UsageNamed.REPLACED, lacks: List<Lack> = emptyList(), vararg offers: Contents.Offer) = Contents(
        listOf(
            Part.REPORT to 2_048L, Part.DEVICE to 900L, Part.STEPS to 40_000L, Part.EVENTS to 12 * mb + 400 * 1024, Part.USAGE to 10_240L,
        ),
        lacks, usage, offers.toList(), unit,
    )

    private fun done(vendor: VendorResult = VendorResult.NotAsked, lacks: List<Lack> = emptyList(), early: List<Part> = emptyList()) =
        SaveResult.Done(main, lacks, early, UsageNamed.REPLACED, vendor)

    private fun atList(c: Contents = contents()) {
        atHome()
        flow.openExport()
        exports.listed!!(c)
        assertEquals(Page.LIST, e.page)
    }

    private fun atDone(r: SaveResult.Done = done()) {
        atList(contents(offers = arrayOf(ms)))
        e.save()
        exports.saved!!(r)
        assertEquals(Page.DONE, e.page)
    }

    // Whether it may be opened

    @Test fun `when it is not for now`() {
        atHome()
        val s = car.state!!
        assertNull(ExportGate.why(s, busy = false, reading = false))
        assertNull("no engine, and it still saves what there is", ExportGate.why(null, busy = false, reading = false))
        assertNull("not connected", ExportGate.why(s.copy(connected = false, id = null), busy = false, reading = false))
        assertEquals(NotNow.HELD, ExportGate.why(s.copy(open = true), busy = false, reading = false))
        assertNull("locked out, and nothing is going on", ExportGate.why(s.copy(lockedOut = true), busy = false, reading = false))
        assertEquals(NotNow.HELD, ExportGate.why(s.copy(open = true, lockedOut = true, touching = true), busy = true, reading = false))
        assertEquals("a press is being made", NotNow.WATCHED, ExportGate.why(s.copy(open = true, touching = true), busy = false, reading = false))
        assertEquals(NotNow.WATCHED, ExportGate.why(s.copy(touching = true), busy = false, reading = false))
        assertEquals("what it waits for first", NotNow.WATCHED, ExportGate.why(s.copy(touching = true), busy = true, reading = false))
        assertEquals(NotNow.ENDING, ExportGate.why(s, busy = true, reading = false))
        assertEquals(NotNow.ENDING, ExportGate.why(null, busy = true, reading = false))
        assertEquals(NotNow.READING, ExportGate.why(s, busy = false, reading = true))
        assertEquals(NotNow.READING, ExportGate.why(null, busy = false, reading = true))
        assertEquals(NotNow.ENDING, ExportGate.why(s, busy = true, reading = true))
        assertEquals(NotNow.WATCHED, ExportGate.why(s.copy(touching = true), busy = false, reading = true))
        assertEquals(NotNow.HELD, ExportGate.why(s.copy(open = true), busy = false, reading = true))
    }

    @Test fun `while a press is open and nothing is being done about it, it may be opened, and nothing else is let past`() {
        atHome()
        val s = car.state!!.copy(open = true)
        val off = s.copy(connected = false, id = null)
        val idle = mapOf("locked out" to s.copy(lockedOut = true), "disconnected" to off, "both" to off.copy(lockedOut = true))
        for ((what, state) in idle) {
            assertNull(what, ExportGate.why(state, busy = false, reading = false))
            assertEquals(what, NotNow.ENDING, ExportGate.why(state, busy = true, reading = false))
            assertEquals(what, NotNow.READING, ExportGate.why(state, busy = false, reading = true))
            car.state = state
            flow.openExport()
            assertEquals(what, Place.Export, flow.place)
            exports.listed!!(contents())
            e.save()
            assertEquals(what, 1, exports.saves.size)
            exports.saved!!(done())
            assertEquals(what, Page.DONE, e.page)
            assertTrue("$what: the notice stays", flow.held)
            flow.back()
            exports.saves.clear()
        }
        val sending = mapOf(
            "it is being let go" to s, "it is being pressed" to s.copy(touching = true), "it is being watched" to s.copy(open = false, touching = true),
            "watched, locked out" to s.copy(touching = true, lockedOut = true), "watched, disconnected" to off.copy(touching = true),
        )
        for ((what, state) in sending) {
            car.state = state
            flow.openExport()
            assertEquals(what, Place.Home, flow.place)
            assertTrue(what, flow.message != null)
        }
    }

    @Test fun `then a tap says why, on Home`() {
        atHome()
        for ((change, words) in listOf<Pair<() -> Unit, String>>(
            { car.set(open = true) } to Words.HELD,
            { car.state = car.state!!.copy(open = false, touching = true) } to "The last press is still being watched. Wait a moment, then tap again.",
            { car.set(section = cur) } to "The recording is still ending. Wait a moment, then tap again.",
        )) {
            change()
            flow.openExport()
            assertEquals(Place.Home, flow.place)
            assertEquals(words, flow.message)
            assertEquals(0, exports.lists)
        }
        car.set(section = null)
        flow.openExport()
        assertEquals(Place.Export, flow.place)
        assertNull(flow.message)
    }

    @Test fun `not while it is read which apps were used`() {
        usage.allowed = true
        atHome()
        flow.open(SectionId.APPS); flow.apps.read(); flow.home()
        flow.openExport()
        assertEquals(Place.Home, flow.place)
        assertEquals("It is still being read which apps were used. Wait a moment, then tap again.", flow.message)
        assertEquals(0, exports.lists)
        usage.done!!(UsageResult.Saved(1, cut = false))
        flow.openExport()
        assertEquals(Place.Export, flow.place)
    }

    @Test fun `after the page that asks for the setting it is asked again`() {
        for (goOn in listOf({ flow.goOnWithout() }, { flow.saidSo() })) {
            atHome()
            chosen(h)
            flow.openExport()
            assertEquals(Place.PutBack, flow.place)
            car.set(open = true)
            val lists = exports.lists
            goOn()
            assertEquals(Place.Home, flow.place)
            assertEquals(Words.HELD, flow.message)
            assertEquals("nothing is begun", lists, exports.lists)
            assertFalse(e.afterPutBack)
            car.set(open = false)
            flow.update()
            id(l)
        }
    }

    @Test fun `and before anything is saved, also when it is tried again`() {
        atList()
        car.set(open = true)
        e.save()
        assertEquals(0, exports.saves.size)
        assertEquals(Page.LIST, e.page)
        assertTrue(text(), Words.HELD in text())
        car.set(open = false)
        e.save()
        assertEquals(1, exports.saves.size)
        exports.saved!!(SaveResult.Failed("IOException"))
        car.state = car.state!!.copy(touching = true)
        e.again()
        assertEquals(1, exports.saves.size)
        assertEquals(Page.FAILED, e.page)
        assertTrue(text(), "The last press is still being watched. Wait a moment, then tap again." in text())
        car.state = car.state!!.copy(touching = false)
        e.again()
        assertEquals(2, exports.saves.size)
        assertFalse(text(), "watched" in text())
        exports.saved!!(SaveResult.Stopped)
        assertFalse("it is said once", "watched" in text())
    }

    // What was shown has changed

    @Test fun `if what the page said of the app names is not so any more, it looks anew`() {
        val shown = contents(UsageNamed.REPLACED, emptyList(), ms)
        atList(shown)
        e.tick("com.syu.ms")
        e.save()
        assertEquals("what they saw is what is compared", listOf(shown), exports.pages)
        exports.saved!!(SaveResult.Changed)
        assertEquals(Page.LOOKING, e.page)
        assertEquals(2, exports.lists)
        assertFalse(exports.work!!.stopped)
        exports.listed!!(contents(UsageNamed.ALL, emptyList(), ms))
        assertEquals(Page.LIST, e.page)
        assertTrue(text(), "Something changed. Look at the list again, then tap SAVE." in text())
        assertTrue(text(), "(with all app names)" in text())
        assertEquals("what they ticked stays", setOf("com.syu.ms"), e.ticked)
        e.save()
        assertEquals(UsageNamed.ALL, exports.pages.last().usage)
        assertFalse(text(), "Something changed" in text())
        exports.saved!!(SaveResult.Stopped)
        assertFalse("it was said", "Something changed" in text())
    }

    @Test fun `a tick for what is not offered any more is gone`() {
        atList(contents(offers = arrayOf(ms)))
        e.tick("com.syu.ms")
        e.save()
        exports.saved!!(SaveResult.Changed)
        exports.listed!!(contents(UsageNamed.ALL))
        assertEquals(emptySet<String>(), e.ticked)
    }

    @Test fun `what was saved says of the app names what is inside`() {
        for ((u, words) in listOf(UsageNamed.ALL to "Which apps were used (with all app names)", UsageNamed.UNKNOWN to "Which apps were used (may have app names)")) {
            atHome(); flow.openExport(); exports.listed!!(contents()); e.save()
            exports.saved!!(done().copy(usage = u))
            assertTrue(text(), "Inside: $words." in text())
            flow.back()
        }
        atHome(); flow.openExport(); exports.listed!!(contents(usage = null)); e.save()
        exports.saved!!(done().copy(usage = null))
        assertFalse(text(), "Which apps" in text())
    }

    @Test fun `not while a section is being started, and from nowhere else`() {
        atHome()
        car.outcome = null
        flow.open(cur); flow.proceed()
        flow.openExport()
        assertTrue(flow.place is Place.Start)
        car.answer(StartOutcome.STARTED)
        flow.openExport()
        onStep("snapshot")
        assertEquals(emptyList<String>(), car.did.filter { it == "end" })
    }

    @Test fun `it ends nothing, records nothing and needs no engine`() {
        atHome()
        car.did.clear()
        car.state = null
        flow.openExport()
        exports.listed!!(contents())
        e.save()
        exports.saved!!(done())
        flow.back()
        assertEquals(Place.Home, flow.place)
        assertEquals(emptyList<String>(), car.did)
        assertEquals(emptyList<String>(), said)
        assertNull(flow.run)
    }

    // The setting first

    @Test fun `the setting is asked for first, and there is a way on for those who cannot`() {
        atHome()
        chosen(h)
        flow.openExport()
        assertEquals(Place.PutBack, flow.place)
        assertTrue(e.afterPutBack)
        assertEquals(0, exports.lists)
        flow.goOnWithout()
        assertEquals(Place.Export, flow.place)
        assertEquals(1, exports.lists)
        assertEquals("nothing is said of it", emptyMap<Any, Any>(), flow.snap.restored)
        assertFalse(e.afterPutBack)
        flow.back(); later(1_000)
        assertEquals("and Home does not ask again", Place.Home, flow.place)
    }

    @Test fun `I PUT IT BACK goes on to it too, and saves what it does now`() {
        atHome()
        progress.seenId(ctsH, h)
        store.refresh()
        chosen(h)
        flow.openExport()
        flow.saidSo()
        assertEquals(Place.Export, flow.place)
        assertEquals(Restored.SAID_SO, flow.snap.restored[ctsH])
    }

    @Test fun `once it is back it goes on from there`() {
        atHome()
        chosen(h)
        flow.openExport()
        id(l)
        assertEquals("not by itself", Place.PutBack, flow.place)
        flow.goOnWithout()
        assertEquals(Place.Export, flow.place)
    }

    @Test fun `HOME and BACK there go home, and the next visit of that page is its own`() {
        for (leave in listOf({ flow.putBackLater() }, { flow.back() })) {
            atHome()
            chosen(h)
            flow.openExport()
            leave()
            assertEquals(Place.Home, flow.place)
            assertFalse(e.afterPutBack)
            flow.putBack()
            flow.saidSo()
            assertEquals(Place.Home, flow.place)
            flow.putBack(); flow.goOnWithout()
            assertEquals(Place.Home, flow.place)
            id(l)
        }
    }

    // The list

    @Test fun `it says what is inside, with the sizes, before anything is saved`() {
        atHome()
        flow.openExport()
        assertEquals(Page.LOOKING, e.page)
        assertTrue(text(), "Looking at what there is..." in text())
        exports.listed!!(contents())
        for (s in listOf(
            "The summary to read, 2 KB", "What kind of unit this is, 1 KB", "What you did and answered, 40 KB", "What the app recorded, 12.4 MB",
            "Which apps were used (other apps as app1, app2 and so on), 10 KB",
            "Upload this to a file-sharing service and send the link privately. Don't attach it to a public GitHub issue.", "Nothing is sent",
        )) assertTrue("$s\n${text()}", s in text())
        assertFalse(text(), "unit maker" in text())
        assertEquals(0, exports.saves.size)
    }

    @Test fun `of usage_jsonl it says what that says`() {
        atList(contents(UsageNamed.ALL))
        assertTrue(text(), "Which apps were used (with all app names), 10 KB" in text())
        flow.back(); flow.openExport()
        exports.listed!!(contents(UsageNamed.UNKNOWN))
        assertTrue(text(), "Which apps were used (may have app names), 10 KB" in text())
    }

    @Test fun `what is missing is said, and the rest can be saved`() {
        atList(contents(lacks = listOf(Lack(Part.EVENTS, null), Lack(Part.CRASH, "IOException"))))
        assertTrue(text(), "What the app recorded is not there: nothing was saved of it yet." in text())
        assertTrue(text(), "Where this app itself failed could not be read, so it is left out." in text())
        e.save()
        assertEquals(1, exports.saves.size)
    }

    @Test fun `a list that fails can be tried again`() {
        atHome()
        flow.openExport()
        exports.listed!!(null)
        assertEquals(Page.FAILED, e.page)
        assertTrue(text(), "That did not work. Tap TRY AGAIN." in text())
        assertFalse(text(), "Storage" in text())
        e.again()
        assertEquals(Page.LOOKING, e.page)
        assertEquals(2, exports.lists)
        exports.listed!!(contents())
        assertEquals(Page.LIST, e.page)
    }

    @Test fun `leaving while it looks stops that, and what ends later says nothing`() {
        atHome()
        flow.openExport()
        val first = exports.listed!!
        val work = exports.work!!
        flow.back()
        assertEquals(Place.Home, flow.place)
        assertTrue(work.stopped)
        flow.openExport()
        first(contents(offers = arrayOf(ms)))
        assertEquals(Page.LOOKING, e.page)
        assertFalse(exports.work!!.stopped)
        exports.listed!!(contents())
        assertEquals(emptyList<Contents.Offer>(), e.contents!!.offered)
        flow.back()
        first(null)
        assertEquals(Place.Home, flow.place)
    }

    @Test fun `the unit maker's files are off, at every visit, and only what is offered can be ticked`() {
        atList(contents(offers = arrayOf(ms)))
        assertEquals(emptySet<String>(), e.ticked)
        for (s in listOf("These are the unit maker's own files. They are only used to compare. Do not post them publicly.")) assertTrue(text(), s in text())
        assertEquals("com.syu.ms, 101.2 MB", Words.vendorTick(ms))
        e.tick("com.private.app")
        assertEquals(emptySet<String>(), e.ticked)
        e.tick("com.syu.ms")
        assertEquals(setOf("com.syu.ms"), e.ticked)
        e.tick("com.syu.ms"); e.tick("com.syu.ms")
        e.save()
        assertEquals(listOf(setOf("com.syu.ms")), exports.saves)
        e.tick("com.syu.ms")
        assertEquals("not while it is saved", setOf("com.syu.ms"), e.ticked)
        exports.saved!!(done())
        flow.back(); flow.openExport()
        exports.listed!!(contents(offers = arrayOf(ms)))
        assertEquals(emptySet<String>(), e.ticked)
    }

    // Saving

    @Test fun `it says how far it is, and nothing else can be tapped`() {
        atList()
        e.save()
        val w = exports.work!!
        assertEquals(Page.WORKING, e.page)
        assertTrue(e.working)
        assertTrue(text(), "Getting ready..." in text())
        w.enter(Work.Phase.READING)
        assertTrue(text(), "Reading what was recorded..." in text())
        w.enter(Work.Phase.SAVING, 120 * mb)
        w.add((34 * mb).toInt())
        assertTrue(text(), "Saving... 34 of 120 MB" in text())
        w.enter(Work.Phase.SAVING_VENDOR, 90 * mb)
        assertTrue(text(), "Saving the unit maker's files... 0 of 90 MB" in text())
        assertTrue(flow.back())
        flow.openExport(); e.save(); e.again(); e.leave()
        assertEquals(Place.Export, flow.place)
        assertEquals(Page.WORKING, e.page)
        assertEquals(1, exports.saves.size)
        assertFalse(w.stopped)
    }

    @Test fun `leaving the app does not stop it`() {
        atList()
        e.save()
        flow.shown(false); later(60_000)
        assertFalse(exports.work!!.stopped)
        exports.saved!!(done())
        flow.shown(true); flow.update()
        assertEquals(Page.DONE, e.page)
        assertEquals(Place.Export, flow.place)
    }

    @Test fun `another setting meanwhile does not take it away`() {
        atList()
        e.save()
        id(h); later(5_000)
        assertEquals(Place.Export, flow.place)
        exports.saved!!(done())
        assertEquals(Page.DONE, e.page)
    }

    @Test fun `CANCEL stops it and goes back to the list`() {
        atList(contents(offers = arrayOf(ms)))
        e.tick("com.syu.ms")
        e.save()
        e.cancel()
        assertTrue(exports.work!!.stopped)
        assertEquals("until it has stopped", Page.WORKING, e.page)
        exports.saved!!(SaveResult.Stopped)
        assertEquals(Page.LIST, e.page)
        assertEquals(setOf("com.syu.ms"), e.ticked)
        e.save()
        assertFalse("the next one is not stopped by that", exports.work!!.stopped)
        e.cancel()
        exports.saved!!(done())
        assertEquals("what was whole by then is there", Page.DONE, e.page)
    }

    @Test fun `too little space is said in MB, and the list stays`() {
        atList(contents(offers = arrayOf(ms)))
        e.save()
        exports.saved!!(SaveResult.NoSpace(needed = 120 * mb + 1, free = 119 * mb + mb / 2))
        assertEquals(Page.LIST, e.page)
        assertTrue(text(), "There is too little space: 121 MB are needed, and 119 MB are free. Nothing was saved." in text())
        e.save()
        assertNull(e.noSpace)
        exports.saved!!(done())
        assertEquals(Page.DONE, e.page)
    }

    @Test fun `a failure says so, with TRY AGAIN and a way back`() {
        atList(contents(offers = arrayOf(ms)))
        e.tick("com.syu.ms")
        e.save()
        exports.saved!!(SaveResult.Failed("SecurityException"))
        assertEquals(Page.FAILED, e.page)
        assertTrue(text(), "It could not be saved. Storage may be full." in text())
        assertTrue(text(), "It could not be saved. Storage may be full. (SecurityException)" in text())
        assertFalse("nothing is claimed of what is left", "left" in text())
        e.again()
        assertEquals(Page.WORKING, e.page)
        assertEquals(listOf(setOf("com.syu.ms"), setOf("com.syu.ms")), exports.saves)
        exports.saved!!(SaveResult.Failed("IOException"))
        assertTrue("the last one", "(IOException)" in text() && "SecurityException" !in text())
        flow.back()
        assertEquals(Place.Home, flow.place)
    }

    // Saved

    @Test fun `it says what it is called, where it is, and what to do with it`() {
        atDone()
        for (s in listOf(
            "Saved: carsurvey-20261129-1405.zip", "It is in the unit's Downloads folder.",
            "Upload this to a file-sharing service and send the link privately. Don't attach it to a public GitHub issue.",
        )) assertTrue("$s\n${text()}", s in text())
        assertFalse(text(), "unit maker" in text())
        assertFalse(e.working)
    }

    @Test fun `where there are no Downloads it names the folder`() {
        exports.folder = "Android/data/com.chrisuthe.carsurvey/files/Download"
        atDone()
        assertTrue(text(), "It is in the folder Android/data/com.chrisuthe.carsurvey/files/Download of the unit's storage." in text())
        assertFalse(text(), "Downloads" in text())
        flow.back(); flow.openExport(); exports.listed!!(contents())
        assertFalse(text(), "Downloads" in text())
    }

    private val elsewhere = "Android/data/com.chrisuthe.carsurvey/files/Download"

    @Test fun `where Downloads did not take it, it says where it is and how it gets out of there`() {
        atDone(done().copy(main = main.copy(folder = elsewhere)))
        assertTrue(
            text(),
            "It could not be put into Downloads, so it is in this app's own folder: $elsewhere. SHARE or SAVE A COPY gets it out of there." in text(),
        )
        assertFalse(text(), "in the unit's Downloads folder" in text())
        e.share(main.copy(folder = elsewhere)) {}
        assertEquals(1, exports.asked)
    }

    @Test fun `there it may only be copied, if it cannot be shared`() {
        atDone(done().copy(main = main.copy(folder = elsewhere, shareable = false)))
        assertTrue(text(), "own folder: $elsewhere. SAVE A COPY gets it out of there." in text())
        assertFalse(text(), "SHARE" in text())
    }

    @Test fun `the unit maker's file says it for itself`() {
        atDone(done(VendorResult.Saved(maker.copy(folder = elsewhere))))
        assertTrue(text(), "It is in the unit's Downloads folder." in text())
        assertTrue(
            text(),
            "The unit maker's file could not be put into Downloads, so it is in this app's own folder: $elsewhere. SHARE or SAVE A COPY gets it out of there." in text(),
        )
        flow.back()
        atDone(done(VendorResult.Saved(maker)).copy(main = main.copy(folder = elsewhere)))
        assertEquals(text(), 1, text().split("own folder").size - 1)
    }

    @Test fun `a list that failed says with what`() {
        atHome()
        flow.openExport()
        exports.work!!.failed = "SecurityException"
        exports.listed!!(null)
        assertTrue(text(), "That did not work. Tap TRY AGAIN. (SecurityException)" in text())
        e.again()
        assertFalse(text(), "SecurityException" in text())
        exports.listed!!(null)
        assertTrue(text(), text().endsWith("That did not work. Tap TRY AGAIN."))
    }

    @Test fun `what ended early or was missing is named`() {
        atDone(done(lacks = listOf(Lack(Part.STEPS, null)), early = listOf(Part.EVENTS)))
        assertTrue(text(), "What the app recorded could not be read to its end." in text())
        assertTrue(text(), "What you did and answered is not there: nothing was saved of it yet." in text())
    }

    @Test fun `the second file has its own name, and its own warning`() {
        atDone(done(VendorResult.Saved(maker)))
        assertTrue(text(), "Saved too: carsurvey-vendor-20261129-1405.zip" in text())
        assertTrue(text(), "Do not post them publicly." in text())
    }

    @Test fun `if the second file fails it alone is tried again`() {
        for ((r, words) in listOf(
            VendorResult.Failed("IOException") to "The unit maker's files could not be saved. Storage may be full. (IOException)",
            VendorResult.Stopped to "The unit maker's files were not saved.",
            VendorResult.NoSpace(200 * mb, 100 * mb) to "The unit maker's files were not saved. There is too little space: 200 MB are needed, and 100 MB are free.",
        )) {
            atHome()
            flow.openExport()
            exports.listed!!(contents(offers = arrayOf(ms)))
            e.tick("com.syu.ms"); e.save()
            exports.saves.clear(); exports.vendors.clear()
            exports.saved!!(done(r))
            assertEquals(Page.DONE, e.page)
            assertTrue("$words\n${text()}", words in text() && "Saved: ${main.name}" in text())
            assertTrue(e.mayTryAgain)
            e.again()
            assertEquals(Page.WORKING, e.page)
            assertEquals(listOf(main to setOf("com.syu.ms")), exports.vendors)
            assertEquals(0, exports.saves.size)
            exports.vendorSaved!!(VendorResult.Saved(maker))
            assertEquals(Page.DONE, e.page)
            assertTrue(text(), "Saved too: ${maker.name}" in text() && "Saved: ${main.name}" in text())
            assertFalse(e.mayTryAgain)
            e.again()
            assertEquals(1, exports.vendors.size)
            flow.back()
        }
    }

    @Test fun `it can be done as often as they like, and looks anew each time`() {
        atDone()
        flow.back()
        flow.openExport()
        assertEquals(Page.LOOKING, e.page)
        assertNull(e.done)
        assertNull(e.contents)
        assertEquals(2, exports.lists)
    }

    // Sharing and copies

    private val shown = ArrayList<SavedFile>()

    @Test fun `SHARE looks whether the file is there`() {
        atDone()
        e.share(main) { shown += it }
        assertEquals(emptyList<SavedFile>(), shown)
        exports.there!!(true)
        assertEquals(listOf(main), shown)
        assertNull(e.note)
        e.share(main) { shown += it }
        assertNull("said until the next thing is done", e.note)
        exports.there!!(true)
        e.noApp()
        assertTrue(text(), "This unit has no app for that." in text())
    }

    private fun saysSaved() = listOf("Saved:", "Downloads folder", "Upload this", "Inside:").filter { it in text() }

    @Test fun `of a file that is not there any more nothing is said but that, and it can be saved again`() {
        atDone(done(lacks = listOf(Lack(Part.STEPS, null))))
        assertEquals(listOf("Saved:", "Downloads folder", "Upload this", "Inside:"), saysSaved())
        assertEquals(emptySet<SavedFile>(), e.gone)
        e.saveAgain()
        assertEquals("not while it is there", Page.DONE, e.page)
        e.share(main) { shown += it }
        exports.there!!(false)
        assertEquals(0, shown.size)
        assertTrue(text(), "That file is not there any more. Save it again." in text())
        assertEquals(emptyList<String>(), saysSaved())
        assertFalse("nor what it lacked", "What you did" in text())
        assertEquals(setOf(main), e.gone)
        e.share(main) { shown += it }; e.copy(main) { shown += it }
        assertEquals("there is nothing to share", 1, exports.asked)
        assertTrue(text(), "That file is not there any more." in text())
        e.saveAgain()
        assertEquals(Page.LOOKING, e.page)
        assertEquals(2, exports.lists)
        assertEquals(emptySet<SavedFile>(), e.gone)
        assertNull(e.done)
        assertEquals(emptySet<String>(), e.ticked)
        exports.listed!!(contents())
        assertEquals(Page.LIST, e.page)
        assertFalse(text(), "not there any more" in text())
    }

    @Test fun `the unit maker's file beside it keeps its own`() {
        atDone(done(VendorResult.Saved(maker)))
        e.copy(main) { shown += it }
        exports.there!!(false)
        assertTrue(text(), "The unit maker's files are still there: ${maker.name}, 90.0 MB" in text())
        assertFalse(text(), main.name in text() || "Saved" in text() || "Downloads" in text())
        assertTrue(text(), "Do not post them publicly." in text())
        e.share(maker) { shown += it }
        exports.there!!(true)
        assertEquals(listOf(maker), shown)
        assertEquals("that the other is gone is still so", setOf(main), e.gone)
        assertTrue(text(), "That file is not there any more." in text())
    }

    @Test fun `and the other way round`() {
        atDone(done(VendorResult.Saved(maker)))
        e.share(maker) { shown += it }
        exports.there!!(false)
        assertTrue(text(), "The unit maker's file is not there any more. Save it again." in text())
        assertTrue(text(), "Saved: ${main.name}" in text() && maker.name !in text())
        e.share(main) { shown += it }
        exports.there!!(true)
        assertEquals(listOf(main), shown)
        e.saveAgain()
        assertEquals(Page.LOOKING, e.page)
    }

    @Test fun `a copy whose file is gone says the same`() {
        atDone()
        e.copy(main) {}
        exports.there!!(true)
        e.placed("content://usb/1")
        exports.copied!!(CopyResult.GONE)
        assertEquals(setOf(main), e.gone)
        assertEquals(emptyList<String>(), saysSaved())
    }

    @Test fun `the unit maker's files that failed are not tried alone without the first file`() {
        atDone(done(VendorResult.Failed("IOException")))
        assertTrue(e.mayTryAgain)
        e.share(main) {}
        exports.there!!(false)
        assertFalse(e.mayTryAgain)
        assertFalse(text(), "could not be saved" in text())
    }

    @Test fun `the answer counts only while that file's page is shown`() {
        atDone(done(VendorResult.Failed("IOException")))
        for (there in listOf(true, false)) {
            e.share(main) { shown += it }
            val late = exports.there!!
            e.again()
            assertEquals(Page.WORKING, e.page)
            late(there)
            assertEquals(0, shown.size)
            assertEquals(Page.WORKING, e.page)
            exports.vendorSaved!!(VendorResult.Failed("IOException"))
            late(there)
            assertEquals("nor after that", 0, shown.size)
            assertEquals(emptySet<SavedFile>(), e.gone)
        }
        e.share(main) { shown += it }
        exports.there!!(true)
        assertEquals("and the next one is asked", listOf(main), shown)
    }

    @Test fun `one that cannot be shared is named with its folder, and can be copied`() {
        exports.folder = "Android/data/com.chrisuthe.carsurvey/files/Download"
        atDone(done().copy(main = main.copy(shareable = false)))
        assertTrue(text(), "Saved: ${main.name}" in text())
        assertTrue(text(), "It is in the folder Android/data/com.chrisuthe.carsurvey/files/Download of the unit's storage. Copy it from there with a file app." in text())
        e.share(main.copy(shareable = false)) { shown += it }
        assertEquals("no SHARE", 0, exports.asked)
        e.copy(main.copy(shareable = false)) { shown += it }
        assertEquals(1, exports.asked)
    }

    @Test fun `an answer that comes after the page was left shows nothing`() {
        atDone()
        e.share(main) { shown += it }
        val late = exports.there!!
        flow.back()
        late(true)
        flow.openExport()
        late(true)
        assertEquals(emptyList<SavedFile>(), shown)
        assertNull(e.note)
        assertEquals(Page.LOOKING, e.page)
    }

    @Test fun `two taps ask once`() {
        atDone()
        e.share(main) { shown += it }; e.share(main) { shown += it }; e.copy(main) { shown += it }
        assertEquals(1, exports.asked)
    }

    @Test fun `SAVE A COPY asks for a place, copies there and says so`() {
        atDone(done(VendorResult.Saved(maker)))
        e.copy(maker) { shown += it }
        exports.there!!(true)
        assertEquals(listOf(maker), shown)
        assertEquals(Page.DONE, e.page)
        e.placed("content://usb/1")
        assertEquals(listOf(maker to "content://usb/1"), exports.copies)
        assertEquals(Page.WORKING, e.page)
        val w = exports.work!!
        w.enter(Work.Phase.COPYING, 90 * mb)
        w.add((3 * mb).toInt())
        assertTrue(text(), "Copying... 3 of 90 MB" in text())
        assertTrue(flow.back())
        assertEquals(Place.Export, flow.place)
        exports.copied!!(CopyResult.COPIED)
        assertEquals(Page.DONE, e.page)
        assertTrue(text(), "The copy is saved." in text())
    }

    @Test fun `what became of a copy is said`() {
        for ((r, words) in listOf(
            CopyResult.FAILED to "The copy could not be saved. The place may be full, or not there any more.",
            CopyResult.GONE to "That file is not there any more. Save it again.",
            CopyResult.STOPPED to null,
        )) {
            atHome(); flow.openExport(); exports.listed!!(contents()); e.save(); exports.saved!!(done())
            e.copy(main) {}
            exports.there!!(true)
            e.placed("content://usb/1")
            if (r == CopyResult.STOPPED) e.cancel()
            assertEquals(r == CopyResult.STOPPED, exports.work!!.stopped)
            exports.copied!!(r)
            assertEquals(Page.DONE, e.page)
            assertEquals(r == CopyResult.GONE, e.gone.isNotEmpty())
            if (words != null) assertTrue("$words\n${text()}", words in text()) else assertNull(e.note)
            flow.back()
        }
    }

    @Test fun `no place, no copy`() {
        atDone()
        e.copy(main) {}
        exports.there!!(true)
        e.placed(null)
        assertEquals(Page.DONE, e.page)
        assertEquals(0, exports.copies.size)
        assertEquals(emptyList<String>(), exports.discarded)
    }

    @Test fun `a place that nobody waits for any more is taken away`() {
        atDone()
        e.placed("content://usb/0")
        e.copy(main) {}
        exports.there!!(true)
        flow.back()
        e.placed("content://usb/1")
        flow.openExport()
        e.placed("content://usb/2")
        assertEquals(listOf("content://usb/0", "content://usb/1", "content://usb/2"), exports.discarded)
        assertEquals(0, exports.copies.size)
    }

    @Test fun `no app to choose a place with`() {
        atDone()
        e.copy(main) { e.noApp() }
        exports.there!!(true)
        assertTrue(text(), "This unit has no app for that." in text())
        e.placed("content://usb/1")
        assertEquals(listOf("content://usb/1"), exports.discarded)
    }

    // Words

    @Test fun `sizes in plain words`() {
        val before = Locale.getDefault()
        Locale.setDefault(Locale.GERMANY)
        try {
            for ((bytes, words) in listOf(
                0L to "0 KB", 1L to "1 KB", 1_024L to "1 KB", 1_025L to "2 KB", 40_000L to "40 KB", mb - 1 to "1.0 MB", mb to "1.0 MB", 12 * mb + 400 * 1024 to "12.4 MB",
                1_500 * mb to "1500.0 MB",
            )) assertEquals(words, Words.size(bytes))
        } finally {
            Locale.setDefault(before)
        }
    }

    @Test fun `the button says when it was last`() {
        val zone = ZoneId.of("America/Chicago")
        val at = 1_795_961_159_000 // 2026-11-29 08:05:59 there.
        assertEquals("EXPORT", Words.exportButton(null, at, zone))
        assertEquals("EXPORT\nlast saved 08:05 today", Words.exportButton(at, at + 3_600_000, zone))
        assertEquals("EXPORT\nlast saved 2026-11-29", Words.exportButton(at, at + 24 * 3_600_000, zone))
        assertEquals("by the day, not by the hours", "EXPORT\nlast saved 2026-11-29", Words.exportButton(at, at + 16 * 3_600_000, zone))
        assertEquals("the unit's clock is not set yet", "EXPORT\nlast saved 2026-11-29", Words.exportButton(at, 0, zone))
        atHome()
        assertNull(e.lastMs)
        exports.lastMs = at
        assertEquals(at, e.lastMs)
    }
}
