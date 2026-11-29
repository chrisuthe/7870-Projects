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

    @Test fun `resume goes straight on only if it is the run's own setting`() {
        fun at(kind: Kind, live: Int?, expected: Boolean, startId: Int?, without: Boolean = false) =
            RunStart.resumesAt(kind, live, expected, startId, without)
        assertTrue(at(Kind.SUGGESTED, 5, true, 5))
        assertTrue("another id of the same run", at(Kind.SUGGESTED, 6, true, 5))
        assertTrue("killed while it was chosen", at(Kind.SUGGESTED, 6, true, null))
        assertFalse(at(Kind.SUGGESTED, 5, false, 6))
        assertTrue("carried on with it", at(Kind.SUGGESTED, 5, false, 5, without = true))
        assertFalse("carried on with another", at(Kind.SUGGESTED, 5, false, 6, without = true))
        assertTrue(at(Kind.CURRENT, 5, true, 5))
        assertFalse("every id is expected there", at(Kind.CURRENT, 6, true, 5))
        assertFalse(at(Kind.CURRENT, 6, true, null))
        assertFalse(at(Kind.ADDED, 6, true, 5))
        for (k in Kind.entries) assertFalse(at(k, null, false, null, without = true))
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
            assertFalse(Words.start(view, Kind.ADDED, "X").any { "sees by itself" in it })
            assertTrue(Words.start(view, Kind.ADDED, "X").any { "cannot tell" in it })
        }
        assertTrue(Words.start(StartView.INTRO, Kind.SUGGESTED, "X").any { "sees by itself" in it })
    }

    /** Everything that the survey asks, of every step. */
    private val texts: List<String> = Survey(Profiles.ALL.first(), emptyList()).steps(SectionId.CURRENT, null)
        .flatMap { Words.script(it) }.map { it.text } +
        StartView.entries.flatMap { v -> Kind.entries.flatMap { Words.start(v, it, "X") } } +
        Refusal.entries.map { Words.refusal(it) } +
        listOf(Words.RAW, Words.STOPPED, Words.HELD, Words.KEEP_OPEN, Words.BLUETOOTH, Words.NO_ENGINE, Words.INTERRUPTED,
            Words.setting(null), Words.setting(5), Words.notOriginal(5), Words.idMoved(5, 6))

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
