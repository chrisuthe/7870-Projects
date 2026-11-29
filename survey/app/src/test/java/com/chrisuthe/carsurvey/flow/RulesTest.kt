package com.chrisuthe.carsurvey.flow

import com.chrisuthe.carsurvey.core.EngineState
import com.chrisuthe.carsurvey.core.Outcome
import com.chrisuthe.carsurvey.core.Profiles
import com.chrisuthe.carsurvey.core.Refusal
import com.chrisuthe.carsurvey.core.Restored
import com.chrisuthe.carsurvey.core.SectionId
import com.chrisuthe.carsurvey.core.Survey
import com.chrisuthe.carsurvey.flow.RunStart.Kind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.Timeout

/** The change list, the busy codes, and the decisions about runs, putting back and wording. */
class RulesTest {
    @get:Rule val timeout: Timeout = Timeout.seconds(30)

    // Changes

    private fun changes(busy: Set<Int> = emptySet(), vararg v: Triple<Int, Int?, Int>): ChangeList =
        Changes().apply { v.forEach { (c, b, a) -> onValue(c, b, a) } }.list(busy)

    private fun saved(vararg v: Triple<Int, Int?, Int>) = ChangeList.saved(changes(emptySet(), *v).changes)

    @Test fun `first before, last after, in the order of the codes`() {
        assertEquals("21:3>6 27:200>205", saved(Triple(27, 200, 205), Triple(21, 3, 4), Triple(21, 4, 6)))
        assertEquals("none", saved())
    }

    @Test fun `what came back keeps its farthest value`() {
        assertEquals("21:3>4>3", saved(Triple(21, 3, 4), Triple(21, 4, 3)))
        assertEquals("21:3>1>3", saved(Triple(21, 3, 4), Triple(21, 4, 1), Triple(21, 1, 2), Triple(21, 2, 3)))
        assertEquals("21:-2147483648>2147483647>-2147483648", saved(Triple(21, Int.MIN_VALUE, Int.MAX_VALUE), Triple(21, Int.MAX_VALUE, Int.MIN_VALUE)))
    }

    @Test fun `what did not move is left out`() {
        assertEquals("none", saved(Triple(21, 3, 3)))
    }

    @Test fun `no value before`() {
        assertEquals("21:->4", saved(Triple(21, null, 4)))
        assertEquals("what came in between is kept", "160:->1>0", saved(Triple(160, null, 1), Triple(160, 1, 0)))
        assertEquals("21:->4>3", saved(Triple(21, null, 4), Triple(21, 4, 9), Triple(21, 9, 3)))
        assertEquals("21:->4", saved(Triple(21, null, 4), Triple(21, 4, 5), Triple(21, 5, 4)))
        assertEquals("21:->-1", saved(Triple(21, null, -1)))
        assertEquals(listOf("Signal 21: none -> 4"), changes(emptySet(), Triple(21, null, 4)).shown())
        assertEquals(listOf("Signal 160: none -> 1 -> 0"), changes(emptySet(), Triple(160, null, 1), Triple(160, 1, 0)).shown())
    }

    @Test fun `12 are shown, all are saved`() {
        val twelve = changes(emptySet(), *Array(12) { Triple(it, 0, 1) })
        assertEquals(12, twelve.shown().size)
        val many = changes(emptySet(), *Array(17) { Triple(it, 0, 1) })
        assertEquals(13, many.shown().size)
        assertEquals("Signal 0: 0 -> 1", many.shown().first())
        assertEquals("and 5 more", many.shown().last())
        assertEquals(17, ChangeList.saved(many.changes).split(' ').size)
    }

    @Test fun `busy codes are kept apart`() {
        val list = changes(setOf(1032), Triple(1032, 1, 2), Triple(21, 3, 4))
        assertEquals(listOf("Signal 21: 3 -> 4"), list.shown())
        assertEquals("1032:1>2", ChangeList.saved(list.busy))
    }

    @Test fun `busy is more than 5 times in the last 15 s`() {
        val b = BusyCodes()
        repeat(5) { b.onValue(1, 10_000L + it) }
        repeat(6) { b.onValue(2, 10_000L + it) }
        repeat(60) { b.onValue(3, it.toLong()) } // all before
        b.onValue(4, 5_000)
        repeat(5) { b.onValue(4, 19_000L + it) } // the sixth is just too old
        b.onValue(5, 5_001)
        repeat(5) { b.onValue(5, 19_000L + it) }
        assertEquals(setOf(2, 5), b.at(20_000))
        assertEquals("2 5", BusyCodes.saved(setOf(5, 2)))
        assertEquals(setOf(2, 5), BusyCodes.parse("2 5"))
        assertEquals(emptySet<Int>(), BusyCodes.parse(null))
        assertEquals(emptySet<Int>(), BusyCodes.parse(""))
        assertEquals(setOf(5), BusyCodes.parse("x 5 "))
    }

    // The start of a run

    private fun view(kind: Kind, live: Int?, expected: Boolean, recording: Boolean) = RunStart.view(kind, live, expected, recording)

    @Test fun `kinds of runs`() {
        assertEquals(Kind.CURRENT, RunStart.kind(SectionId.CURRENT))
        assertEquals(Kind.SUGGESTED, RunStart.kind(SectionId.run("cts_l")))
        assertEquals(Kind.ADDED, RunStart.kind(SectionId.added(1)))
    }

    @Test fun `before the recording`() {
        assertEquals(StartView.READY, view(Kind.CURRENT, 5, true, false))
        assertEquals(StartView.NO_ID, view(Kind.CURRENT, null, false, false))
        assertEquals(StartView.READY, view(Kind.SUGGESTED, 5, true, false))
        assertEquals(StartView.INTRO, view(Kind.SUGGESTED, 5, false, false))
        assertEquals(StartView.INTRO, view(Kind.SUGGESTED, null, false, false))
        assertEquals(StartView.INTRO_OR_READY, view(Kind.ADDED, 5, true, false))
        assertEquals(StartView.INTRO, view(Kind.ADDED, null, false, false))
    }

    @Test fun `while recording`() {
        for (k in Kind.entries) {
            assertEquals(StartView.MATCH, view(k, 5, true, true))
            assertEquals(StartView.OTHER, view(k, 5, false, true))
            assertEquals(StartView.CHANGING, view(k, null, false, true))
        }
    }

    @Test fun `the tick is asked for only where no handler is known`() {
        assertFalse(RunStart.asksForRaw(null))
        for (id in listOf(1507707, 1573243, 25, 25 + 65536 * 3)) assertFalse(RunStart.asksForRaw(id))
        assertTrue(RunStart.asksForRaw(2687350))
    }

    @Test fun `resume goes straight on only at the id of the latest start`() {
        fun at(live: Int?, expected: Boolean, start: StartInfo?) = RunStart.resumesAt(live, expected, start)
        fun begun(id: Int?, without: Boolean = false) = StartInfo(id, without, listOf(id to without), 0)
        assertTrue(at(5, true, begun(5)))
        assertFalse("another id of the same run", at(6, true, begun(5)))
        assertFalse("killed while it was chosen", at(6, true, null))
        assertFalse(at(5, false, begun(5)))
        assertTrue("carried on with it", at(5, false, begun(5, without = true)))
        assertFalse(at(6, false, begun(5, without = true)))
        assertFalse(at(null, false, begun(null, without = true)))
        assertFalse(at(5, true, begun(null, without = true)))
    }

    @Test fun `what a run says about its starts, and the form before that`() {
        val i = StartInfo(null, true, listOf(5 to false, null to true), 2)
        assertEquals(mapOf("withoutTests" to "true", "starts" to "5:false -:true", "again" to "2"), i.answers())
        assertEquals(i, StartInfo.of(i.answers()))
        val j = StartInfo(5, false, listOf(5 to false), 0)
        assertEquals(mapOf("id" to "5", "withoutTests" to "false", "starts" to "5:false"), j.answers())
        assertEquals(j, StartInfo.of(mapOf("id" to "5", "withoutTests" to "false")))
        assertEquals(listOf(5 to true), StartInfo.of(mapOf("id" to "x", "starts" to "5:true rubbish a:b"))!!.starts)
        assertEquals(null, StartInfo.of(null))
    }

    // Putting back

    @Test fun `whether it is to be put back`() {
        assertTrue(Restore.needed(5, 6, false))
        assertFalse(Restore.needed(5, 6, true))
        assertFalse(Restore.needed(5, 5, false))
        assertFalse(Restore.needed(null, 6, false))
        assertFalse(Restore.needed(5, null, false))
        assertTrue(Restore.matches(5, 5))
        assertFalse(Restore.matches(null, null))
        assertFalse(Restore.matches(5, null))
    }

    @Test fun `which runs it counts for`() {
        val done = mapOf("snapshot" to Outcome.DONE)
        val a = SectionId.run("a"); val b = SectionId.run("b")
        val snap = Snap(
            originalId = 5,
            outcomes = mapOf(SectionId.CURRENT to done, a to done, SectionId.NOTES to done),
            idsSeen = mapOf(SectionId.CURRENT to listOf(5), b to listOf(5, 6)),
        )
        assertEquals(setOf(a, b), Restore.relevant(snap).toSet())
        assertEquals(setOf(SectionId.CURRENT, a, b), Restore.relevant(snap.copy(idsSeen = mapOf(SectionId.CURRENT to listOf(6), b to listOf(6)))).toSet())
        val known = snap.copy(restored = mapOf(a to Restored.SAID_SO, b to Restored.VERIFIED))
        assertEquals(listOf(a), Restore.toMark(known, Restored.VERIFIED))
        assertEquals(emptyList<SectionId>(), Restore.toMark(known, Restored.SAID_SO))
        assertEquals(listOf(a), Restore.toMark(snap.copy(restored = mapOf(b to Restored.VERIFIED)), Restored.SAID_SO))
    }

    // Words

    @Test fun `every refusal has a plain sentence of its own`() {
        val all = Refusal.entries.map { Words.refusal(it) }
        assertEquals(all.size, all.toSet().size)
        val jargon = Regex("""(?i)\b(id|can bus|signal|code|gate|veto|profile|module|engine|section|connected|timeout|error|invalid|failed)\b""")
        for (s in all) {
            assertTrue(s, s.endsWith(".") && s.length in 20..100)
            assertFalse(s, jargon.containsMatchIn(s))
        }
        assertEquals("The last button press may not have been let go. Switch the car off and on before continuing.", Words.refusal(Refusal.LOCKED_OUT))
    }

    @Test fun `only for a setting that the app knows does it say that it sees it`() {
        for (view in listOf(StartView.INTRO, StartView.INTRO_OR_READY)) {
            assertFalse(Words.start(view, Kind.ADDED, "X", "", Note.WRITE).any { "sees by itself" in it })
            assertTrue(Words.start(view, Kind.ADDED, "X", "", Note.WRITE).any { "cannot tell" in it })
        }
        assertTrue(Words.start(StartView.INTRO, Kind.SUGGESTED, "X", "", Note.WRITE).any { "sees by itself" in it })
    }

    @Test fun `a note is asked for, kept, or both`() {
        for (v in listOf(StartView.INTRO, StartView.INTRO_OR_READY)) {
            fun said(n: Note) = Words.start(v, Kind.SUGGESTED, "X", "the hint", n)
            assertTrue(said(Note.WRITE).any { it.startsWith("First write down or photograph") })
            val keep = said(Note.KEEP)
            assertTrue("This is not the one you had at first. Keep your first note or photo; do not replace it." in keep)
            assertFalse(keep.any { "write down" in it })
            assertTrue(said(Note.LOST).any { "no longer knows" in it && "keep it" in it })
            val unknown = said(Note.UNKNOWN)
            assertEquals("If you already have a note or photo of the one you had at first, keep it; do not replace it.", unknown[0])
            assertEquals("If you have none, write down or photograph the CAN setting you have now in your head unit's settings.", unknown[1])
            assertFalse("what is not known is not claimed", unknown.any { "not the one" in it || "no longer knows" in it })
            for (n in Note.entries) assertTrue("the hint" in said(n))
            for (n in Note.entries) assertTrue(Words.FIND in said(n))
        }
        for (v in listOf(StartView.READY, StartView.CHANGING, StartView.OTHER, StartView.MATCH)) {
            for (k in Kind.entries) {
                assertTrue("$v $k", Words.start(v, k, "X", "", Note.KEEP).any { "Keep your first note" in it })
                assertFalse("$v $k", Words.start(v, k, "X", "", Note.WRITE).any { "note" in it })
            }
        }
        assertTrue("the hint" in Words.start(StartView.OTHER, Kind.SUGGESTED, "X", "the hint", Note.WRITE))
        assertTrue(Words.FIND in Words.start(StartView.OTHER, Kind.SUGGESTED, "X", "", Note.WRITE))
        assertFalse("" in Words.start(StartView.OTHER, Kind.ADDED, "X", "", Note.WRITE))
    }

    @Test fun `what is said exactly`() {
        assertEquals("Turn Bluetooth off on your phone first.", Words.BLUETOOTH)
        assertEquals(
            "Usually: Settings > Car settings > CAN or Factory settings. Some units ask for a password; your seller can tell you. " +
                "If you can't find it, tap HOME: nothing is lost.",
            Words.FIND,
        )
        assertEquals("Record 32 steps with the setting you have now?", Words.sure(32))
        assertEquals("This run was begun with another CAN setting (1507707).", Words.begunWith(1507707))
        assertEquals("1507707 (379 / 23)", Words.id(1507707))
        assertEquals("The recording is not being saved. Storage may be full or broken.", Words.NOT_WRITTEN)
        assertEquals("Storage is low: some details are not being saved.", Words.DETAILS_LOST)
        assertEquals("Some of the recording was not saved.", Words.SOME_LOST)
        assertEquals("Please don't include names or addresses.", Words.NO_NAMES)
        assertEquals("Full raw data: on \u2014 TAP TO TURN OFF", Words.RAW_ON)
        assertTrue("the first one you wrote down or photographed" in Words.PUT_BACK)
    }

    @Test fun `every button and door is asked for naturally`() {
        val steps = Survey(null, emptyList()).steps(SectionId.CURRENT, null)
        val asked = steps.filterIsInstance<com.chrisuthe.carsurvey.core.Step.PhysicalButton>().map { Words.script(it).first().text }
        assertTrue("Press the A/C button once, on the car. Use the car's own button, not this screen." in asked)
        assertTrue("Press the button for air to the face once, on the car. Use the car's own button, not this screen." in asked)
        assertTrue("Press the seat heat button of the left seat (left as the driver sits) once, on the car. Use the car's own button, not this screen." in asked)
        assertEquals(asked.size, asked.toSet().size)
        for (t in asked) assertTrue(t, t.startsWith("Press the ") && " once, on the car." in t)
        val bodies = steps.filterIsInstance<com.chrisuthe.carsurvey.core.Step.Body>().associate { it.action to Words.script(it).first() }
        for (a in listOf("door_front_left", "door_front_right", "door_rear_left", "door_rear_right", "tailgate")) {
            assertTrue(a, bodies.getValue(a).text.endsWith("Take your time. Tap DONE when you are back."))
        }
        assertEquals("Foot on the brake. Shift to R, wait 5 seconds, shift back to P, then tap DONE.", bodies.getValue("reverse").text)
        assertTrue(bodies.getValue("rev").text.endsWith("then tap DONE."))
        assertTrue(bodies.getValue("door_rear_left").text.startsWith("Open the rear left door (left as the driver sits), then close it."))
    }

    @Test fun `what was saved is shown in plain words`() {
        val lines = Words.saved(
            mapOf("changed" to "21:3>4 160:->1>0", "busy" to "1032:1>2", "followed" to "NOT_SURE", "id" to "5", "again" to "1",
                "changed2" to "none", "note" to "31 F", "setting" to "C", "camera" to "YES"),
        )
        assertEquals(
            listOf("Signal 21: 3 -> 4", "Signal 160: none -> 1 -> 0", "Display changed to match: NOT SURE", "Then: no signal changed",
                "Your note: 31 F", "Temperature setting: C", "Camera picture: YES"),
            lines,
        )
        assertEquals("and 1 more", Words.saved(mapOf("changed" to (1..13).joinToString(" ") { "$it:0>1" })).last())
        assertEquals(emptyList<String>(), Words.saved(mapOf("busy" to "1032", "id" to "5")))
    }

    /** Everything that the survey asks, of every step. */
    private val texts: List<String> = Survey(Profiles.ALL.first(), emptyList())
        .run { sections().flatMap { steps(it, null) } }.flatMap { Words.script(it) }.map { it.text } +
        listOf(SectionId.AUDIO, SectionId.RADIO, SectionId.DRIVE).flatMap { s -> Words.begin(s).map { it.text } } +
        NoSound.entries.map { Words.noSound(it) } + listOf(Words.NOTES, Words.ALL_NAMES, Words.PASSENGER) +
        StartView.entries.flatMap { v -> Kind.entries.flatMap { Words.start(v, it, "X", "", Note.WRITE) } } +
        Refusal.entries.map { Words.refusal(it) } +
        listOf(Words.RAW, Words.STOPPED, Words.HELD, Words.KEEP_OPEN, Words.BLUETOOTH, Words.NO_ENGINE, Words.INTERRUPTED, Words.LEFT,
            Words.setting(null), Words.setting(5), Words.PUT_BACK, Words.moved(5, 6))

    @Test fun `CAN setting is said only with where it is, and no car is named`() {
        for (t in texts) {
            if ("CAN setting" in t) assertTrue(t, "in your head unit's settings" in t)
            for (p in Profiles.ALL) {
                for (w in p.name.split(' ').filter { it.first() != '(' }) assertFalse(t, w in t)
            }
        }
    }

    @Test fun `every step has something to ask, and what it says is fixed where it must be`() {
        val steps = Survey(null, emptyList()).steps(SectionId.CURRENT, null)
        for (s in steps) assertTrue(s.id, Words.script(s).isNotEmpty())
        val reverse = steps.first { it.id == "body:reverse" }
        assertTrue(Words.script(reverse).first().text.startsWith("Foot on the brake"))
        for (k in Note.entries) assertTrue(Words.start(StartView.READY, Kind.CURRENT, "X", "", k).isNotEmpty())
        assertTrue("in Park" in Words.script(steps.first { it.id == "body:rev" }).first().text)
        assertEquals("Include full raw data for this setting; it could contain phone or media text", Words.RAW_TICK)
    }

    @Test fun `the status line`() {
        val s = EngineState(true, 1507707, null, null, null, false, false, false, null, false, emptyMap(), false)
        assertEquals("Connected  CAN 1507707  Recording: CTS_L", Words.status(s, "CTS_L"))
        assertEquals("Connected  CAN 1507707  Not recording", Words.status(s, null))
        assertEquals("Not connected  CAN not known  Not recording", Words.status(null, null))
    }
}
