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
import java.util.Locale

class ReportTest {
    private val tmp = TemporaryFolder()
    @get:Rule val rules: RuleChain = RuleChain.outerRule(tmp).around(Timeout.seconds(30))

    private val ours = "2171900b8fe5" // first 12 of our com.syu.ms hash
    private val msHash = "2171900b8fe50b4ce2598e06813d4b15c0f25fc24d9dc1770615fb4e1484d8f1"
    private val canbusHash = "f4effc8672a23f18653c5167c27228ed693cf677aea2702c05f9eeccd7e87b63"
    private val cur = SectionId.CURRENT
    private val l = SectionId.run("cts_l")

    private fun progress() = Progress(File(tmp.root, "p-${System.nanoTime()}"))
    private fun survey(added: List<String> = emptyList()) = Survey(Profiles.forId(1507707), added)

    private fun device(
        mcu: String? = "AYI_53_L7870_N32P48F64_3G_E60_V1.0",
        box: String? = "V2.1",
        ids: List<Int> = listOf(1507707),
        vendor: List<VendorApk> = emptyList(),
    ) = DeviceFacts("Android 13 build X", "768x1024 portrait", mcu, box, ids, vendor)

    private fun report(
        p: Progress, s: Survey = survey(), d: DeviceFacts = device(), problems: List<String> = emptyList(),
    ) = Report.text(p, s, d, problems)

    private fun headings(text: String) = text.lines().filter { it.startsWith("== ") && it.endsWith(" ==") }
        .map { it.removePrefix("== ").removeSuffix(" ==") }

    /** The lines of one section, without its heading and the blank line after it. */
    private fun section(text: String, title: String): List<String> {
        val lines = text.lines()
        val at = lines.indexOf("== $title ==")
        assertTrue("no section $title in:\n$text", at >= 0)
        return lines.drop(at + 1).takeWhile { !it.startsWith("== ") }.dropLastWhile { it.isEmpty() }
    }

    private fun touch(
        p: Progress, key: String, sent: Boolean, moved: Boolean?, answer: String?,
        before: String? = "270", after: String? = "275", extra: Map<String, String> = emptyMap(),
    ) {
        val a = LinkedHashMap<String, String>()
        a[AnswerKeys.SENT] = sent.toString()
        before?.let { a[AnswerKeys.BEFORE] = it }
        after?.let { a[AnswerKeys.AFTER] = it }
        moved?.let { a[AnswerKeys.MOVED] = it.toString() }
        answer?.let { a[AnswerKeys.ANSWER] = it }
        a.putAll(extra)
        p.mark(cur, "touch:$key", Outcome.DONE, a)
    }

    /** The touch line for Temperature up, with the lines it wrapped onto joined back in. */
    private fun touchLine(p: Progress): String {
        val lines = section(report(p), "Current setting")
        val at = lines.indexOfFirst { "Temperature up" in it }
        return (listOf(lines[at]) + lines.drop(at + 1).takeWhile { it.startsWith("    ") }).joinToString(" ") { it.trim() }
    }

    private fun withSeenCts(p: Progress): Progress { p.seenId(cur, 1507707); return p }

    // ---- hashes ----

    @Test fun `hash comparison`() {
        assertEquals(true, VendorHashes.same("com.syu.ms", msHash))
        assertEquals(true, VendorHashes.same("com.syu.canbus", canbusHash))
        assertEquals(false, VendorHashes.same("com.syu.ms", canbusHash))
        assertEquals(false, VendorHashes.same("com.syu.canbus", msHash))
        assertEquals(false, VendorHashes.same("com.syu.ms", ""))
        assertNull(VendorHashes.same("com.syu.air", msHash))
        assertNull(VendorHashes.same("com.syu.air", ""))
        assertNull(VendorHashes.same("com.example.other", msHash))
    }

    @Test fun `hash comparison ignores case`() {
        assertEquals(true, VendorHashes.same("com.syu.ms", msHash.uppercase()))
        assertEquals(true, VendorHashes.same("com.syu.canbus", canbusHash.uppercase()))
    }

    // ---- touch table ----

    @Test fun `touch table shows echo without movement`() {
        val p = withSeenCts(progress())
        touch(p, "temp_up", sent = true, moved = true, answer = "NO")
        val line = touchLine(p)
        assertTrue(line, line.trim().startsWith("SIGNAL ONLY"))
        assertTrue(line, "signal moved, car did not" in line)
        assertTrue(line, "270 > 275" in line)
        assertTrue(line, "Temperature up" in line)
    }

    @Test fun `every verdict`() {
        fun verdict(sent: Boolean, moved: Boolean?, answer: String?): String {
            val p = withSeenCts(progress())
            touch(p, "temp_up", sent, moved, answer)
            return touchLine(p).trim()
        }
        assertTrue(verdict(true, true, "YES").startsWith("WORKED"))
        assertTrue(verdict(true, true, "NO").startsWith("SIGNAL ONLY"))
        val carOnly = verdict(true, false, "YES")
        assertTrue(carOnly, carOnly.startsWith("CAR ONLY") && "car moved, no signal" in carOnly)
        assertTrue(verdict(true, false, "NO").startsWith("NOTHING"))
        assertTrue(verdict(true, true, "NOT_SURE").startsWith("UNSURE"))
        assertTrue(verdict(true, false, "NOT_SURE").startsWith("UNSURE"))
        assertTrue(verdict(true, null, "YES").startsWith("UNSURE"))
        assertTrue(verdict(true, true, null).startsWith("UNSURE"))
        assertTrue(verdict(false, null, null).startsWith("NOT SENT"))
        assertTrue(verdict(false, true, "YES").startsWith("NOT SENT"))
    }

    @Test fun `a touch line carries the stop reason and the undo`() {
        val p = withSeenCts(progress())
        touch(p, "temp_up", true, true, "YES", extra = mapOf(
            AnswerKeys.STOP to "WRONG_WAY", AnswerKeys.UNDO to "true", AnswerKeys.UNDO_MOVED to "true",
        ))
        val line = touchLine(p)
        assertTrue(line, "stop WRONG_WAY" in line)
        assertTrue(line, "undo sent, signal moved" in line)
        val q = withSeenCts(progress())
        touch(q, "temp_up", true, true, "YES")
        val plain = touchLine(q)
        assertTrue(plain, "stop none" in plain && "no undo" in plain)
        val r = withSeenCts(progress())
        touch(r, "temp_up", true, true, "YES", before = null, after = null,
            extra = mapOf(AnswerKeys.UNDO to "true", AnswerKeys.UNDO_MOVED to "false"))
        val unknown = touchLine(r)
        assertTrue(unknown, "? > ?" in unknown && "undo sent, signal did not move" in unknown)
    }

    @Test fun `touch tests are those of the profile of an id seen in the run`() {
        val p = progress()
        touch(p, "temp_up", true, true, "YES")
        touch(p, "fan_up", true, true, "YES", "3", "4")
        val without = section(report(p), "Current setting")
        // no id seen in the run: the tests are not known to be the CTS's, so they print as unknown steps
        assertFalse(without.any { it.trim().startsWith("WORKED") })
        assertTrue(without.any { "touch:temp_up" in it })
        p.seenId(cur, 1507707)
        val with = section(report(p), "Current setting")
        assertTrue(with.any { it.trim().startsWith("WORKED: Temperature up") })
        assertTrue(with.any { it.trim().startsWith("WORKED: Fan up") })
        assertFalse(with.any { "touch:" in it })
        // only steps with an outcome
        assertFalse(with.any { "Fan down" in it })
    }

    // ---- first section and the warning ----

    private fun withOutcome(p: Progress, s: SectionId) = p.mark(s, "units", Outcome.DONE, emptyMap())

    @Test fun `original setting not restored is stated first`() {
        val p = progress(); p.originalId = 1507707
        withOutcome(p, cur)
        val lines = report(p).lines()
        assertEquals("== Car Survey report ==", lines[0])
        assertTrue(lines[1], lines[1].startsWith("WARNING: "))
        assertTrue(lines[1], "the original CAN setting may not have been put back" in lines[1])
        assertEquals("Original id: 1507707 (base 379, type 23) [Cadillac CTS (BNR)]", lines[2])
        // the paragraph that says what this is comes after it
        assertTrue(lines.drop(3).any { it.isNotBlank() && !it.startsWith("== ") })
    }

    @Test fun `a tester's word that it was put back is shown as such`() {
        val p = progress(); p.originalId = 1507707
        withOutcome(p, l); p.setRestored(l, Restored.SAID_SO)
        val lines = report(p).lines()
        assertTrue(lines[1], lines[1].startsWith("WARNING: the tester says the original CAN setting was put back, the app could not check"))
        assertTrue(lines[2], "1507707" in lines[2])
    }

    @Test fun `a verified restore in a run with outcomes removes the warning`() {
        val p = progress(); p.originalId = 1507707
        withOutcome(p, l); p.setRestored(l, Restored.VERIFIED)
        assertFalse(report(p).contains("WARNING"))
        // verified in one run beats said-so in another
        val q = progress(); q.originalId = 1507707
        withOutcome(q, l); q.setRestored(l, Restored.SAID_SO)
        withOutcome(q, SectionId.added(1)); q.setRestored(SectionId.added(1), Restored.VERIFIED)
        assertFalse(report(q, survey(listOf("Mine"))).contains("WARNING"))
    }

    @Test fun `a restore only counts in a run other than the current one that has outcomes`() {
        val a = progress(); a.originalId = 1507707
        withOutcome(a, cur); a.setRestored(cur, Restored.VERIFIED)
        assertTrue(report(a).lines()[1].startsWith("WARNING: "))
        val b = progress(); b.originalId = 1507707
        withOutcome(b, cur); b.setRestored(l, Restored.VERIFIED) // the run has no outcome
        assertTrue(report(b).lines()[1].startsWith("WARNING: "))
    }

    @Test fun `the warning is given even when the original id was never seen`() {
        val text = report(progress())
        assertTrue(text.lines()[1].startsWith("WARNING: "))
        assertEquals("Original id: not seen", text.lines()[2])
    }

    // ---- sections ----

    @Test fun `an empty survey still reports`() {
        val text = report(progress())
        assertEquals(listOf("Car Survey report", "Unit", "CAN settings", "Problems", "Left out for privacy"), headings(text))
        assertEquals(listOf("none"), section(text, "Problems"))
        val can = section(text, "CAN settings")
        assertTrue(can.toString(), "Original: not seen" in can)
        val notDone = can.dropWhile { !it.startsWith("Not done: ") }.joinToString(" ")
        assertTrue(notDone, "Current setting" in notDone && "CTS_L (BNR)" in notDone && "Notes" in notDone && "Apps and restarts" in notDone)
    }

    @Test fun `problems are listed`() {
        val text = report(progress(), problems = listOf("progress: IOException", "events: disk full"))
        assertEquals(listOf("progress: IOException", "events: disk full"), section(text, "Problems").map { it.trim() })
    }

    @Test fun `sections come in the agreed order`() {
        val p = withSeenCts(progress())
        withOutcome(p, cur); withOutcome(p, l); withOutcome(p, SectionId.added(1))
        for (s in listOf(SectionId.AUDIO, SectionId.RADIO, SectionId.DRIVE, SectionId.APPS, SectionId.NOTES)) withOutcome(p, s)
        assertEquals(
            listOf("Car Survey report", "Unit", "CAN settings", "Current setting", "CTS_L (BNR)", "Second car",
                "Audio", "Radio", "Drive", "Apps and restarts", "Notes", "Problems", "Left out for privacy"),
            headings(report(p, survey(listOf("Second car")))),
        )
    }

    @Test fun `the unit section`() {
        val vendor = listOf(
            VendorApk("com.syu.ms", "3.1.0", msHash.uppercase()),
            VendorApk("com.syu.canbus", "9.9", "0".repeat(64)),
            VendorApk("com.syu.air", "1.0", "ab".repeat(32)),
        )
        val unit = section(report(progress(), d = device(vendor = vendor)), "Unit")
        assertTrue(unit.toString(), "Build: Android 13 build X" in unit)
        assertTrue("Display: 768x1024 portrait" in unit)
        assertTrue("MCU: AYI_53_L7870_N32P48F64_3G_E60_V1.0" in unit)
        assertTrue("Box version: V2.1" in unit)
        assertTrue(unit.toString(), unit.any { "com.syu.ms" in it && "3.1.0" in it && ours in it && it.endsWith("same as ours") })
        assertTrue(unit.toString(), unit.any { "com.syu.canbus" in it && "000000000000" in it && it.endsWith("DIFFERENT from ours") })
        assertTrue(unit.toString(), unit.any { "com.syu.air" in it && "abababababab" in it && it.endsWith("we hold no copy") })
        assertFalse(unit.any { "0".repeat(13) in it }) // only the first 12 hex
        val bare = section(report(progress(), d = device(mcu = null, box = null)), "Unit")
        assertTrue(bare.toString(), "Box version: not reported" in bare)
        assertTrue(bare.toString(), "MCU: not reported" in bare)
    }

    @Test fun `the CAN settings section`() {
        val p = progress(); p.originalId = 1507707
        p.seenId(cur, 1507707); p.seenId(cur, 1573243); p.seenId(l, 1507707); p.seenId(l, 77)
        p.mark(SectionId.added(1), "units", Outcome.DONE, emptyMap())
        p.rawIncluded = setOf(l)
        val can = section(report(p, survey(listOf("Second car")), device(ids = listOf(1573243))), "CAN settings")
        assertTrue(can.toString(), "Original: 1507707 (base 379, type 23) [Cadillac CTS (BNR)]" in can)
        val at = can.indexOf("Current setting:")
        assertEquals(
            listOf("  ids seen:", "    1507707 (base 379, type 23) [Cadillac CTS (BNR)]", "    1573243 (base 379, type 24) [Cadillac CTS (BNR)]"),
            can.subList(at + 1, at + 4),
        )
        assertTrue(can.toString(), "    77 (base 77, type 0)" in can) // no profile knows it: no name
        assertTrue(can.toString(), "  ids seen: none" in can)
        assertTrue(can.toString(), "CTS_L (BNR):" in can && "Second car:" in can && "Current setting:" in can)
        assertEquals(listOf("  full raw data: not included", "  full raw data: included", "  full raw data: not included"),
            can.filter { "full raw data" in it })
        assertTrue(can.toString(), can.any { it.startsWith("Reported by the box now: 1573243 (base 379, type 24)") })
    }

    @Test fun `physical buttons are a table of codes and whether the display followed`() {
        val p = progress()
        p.mark(cur, "button:ac", Outcome.DONE, mapOf(AnswerKeys.CHANGED to "11,12", AnswerKeys.FOLLOWED to "YES"))
        p.mark(cur, "button:fan_up", Outcome.DONE, mapOf(AnswerKeys.CHANGED to "21"))
        p.mark(cur, "button:sync", Outcome.SKIPPED, emptyMap())
        p.mark(cur, "button:seat_heat_left", Outcome.NOT_FITTED, emptyMap())
        val run = section(report(p), "Current setting")
        val ac = run.single { "A/C button" in it }
        assertTrue(ac, "codes changed: 11,12" in ac && "display followed: YES" in ac)
        val fan = run.single { "Fan up button" in it }
        assertTrue(fan, "codes changed: 21" in fan && "display followed: -" in fan)
        assertTrue(run.single { "Sync button" in it }.endsWith("skipped"))
        assertTrue(run.single { "Seat heat, left seat" in it }.endsWith("not fitted"))
        assertFalse(run.any { "Recirculation" in it })
        // the label column lines up
        val col = ac.indexOf("codes changed")
        assertEquals(col, fan.indexOf("codes changed"))
        assertEquals(col, run.single { "Sync button" in it }.indexOf("skipped"))
        assertEquals(col, run.single { "Seat heat, left seat" in it }.indexOf("not fitted"))
    }

    @Test fun `units climate and body steps print their answers in key order`() {
        val p = progress()
        p.mark(cur, "units", Outcome.DONE, mapOf("z" to "last", "a" to "first"))
        p.mark(cur, "climate_off_on", Outcome.DONE, mapOf(AnswerKeys.NOTE to "went off"))
        p.mark(cur, "body:tailgate", Outcome.SKIPPED, emptyMap())
        val run = section(report(p), "Current setting").map { it.trimEnd() }
        val u = run.indexOf("  Temperature units: done")
        assertTrue(run.toString(), u >= 0)
        assertEquals(listOf("    a: first", "    z: last"), run.subList(u + 1, u + 3))
        assertTrue(run.toString(), "  Climate off and on: done" in run && "    note: went off" in run)
        assertTrue(run.toString(), "  Tailgate or trunk: skipped" in run)
    }

    @Test fun `audio radio drive apps and notes list every recorded step including ones the survey does not know`() {
        val p = progress()
        p.mark(SectionId.AUDIO, "front_left", Outcome.DONE, mapOf("heard" to "front left", "balance" to "0"))
        p.mark(SectionId.RADIO, "scan", Outcome.NOT_FITTED, emptyMap())
        p.mark(SectionId.DRIVE, "speed", Outcome.DONE, mapOf("b" to "2", "a" to "1"))
        p.mark(SectionId.APPS, "restart", Outcome.SKIPPED, emptyMap())
        p.mark(SectionId.NOTES, "n1", Outcome.DONE, mapOf("note" to "hello"))
        val text = report(p)
        assertEquals(listOf("  front_left: done", "    balance: 0", "    heard: front left"), section(text, "Audio").map { it.trimEnd() })
        assertEquals(listOf("  scan: not fitted"), section(text, "Radio"))
        assertEquals(listOf("  speed: done", "    a: 1", "    b: 2"), section(text, "Drive"))
        assertEquals(listOf("  restart: skipped"), section(text, "Apps and restarts"))
        assertEquals(listOf("  n1: done", "    note: hello"), section(text, "Notes"))
        val notDone = section(text, "CAN settings").dropWhile { !it.startsWith("Not done: ") }.joinToString(" ")
        assertTrue(notDone, "Current setting" in notDone)
        for (t in listOf("Audio", "Radio", "Drive", "Apps and restarts", "Notes")) assertFalse(t, t in notDone)
    }

    @Test fun `a step id the survey does not know in a run is shown by its id`() {
        val p = progress()
        p.mark(cur, "body:sunroof", Outcome.DONE, mapOf("k" to "v"))
        p.mark(cur, "snapshot", Outcome.DONE, emptyMap())
        val run = section(report(p), "Current setting").map { it.trimEnd() }
        assertTrue(run.toString(), "  body:sunroof: done" in run && "    k: v" in run)
        assertTrue(run.toString(), "  Device snapshot: done" in run)
    }

    @Test fun `the privacy paragraph names what is left out`() {
        val text = section(report(progress()), "Left out for privacy").joinToString(" ").replace(Regex(" +"), " ")
        for (w in listOf("phone", "media", "Bluetooth", "contacts", "location", "speed", "serial numbers", "other apps", "unknown boxes")) {
            assertTrue("$w in: $text", w in text)
        }
    }

    // ---- what the tester typed ----

    @Test fun `typed text is shown as text only`() {
        val p = progress()
        p.mark(SectionId.NOTES, "n1", Outcome.DONE, mapOf("note" to "x\u0007y\tz\rq‮w\u0000\u007f"))
        p.addedRuns = listOf("Evil\u001b[31m name\r\n== Problems ==")
        p.mark(SectionId.added(1), "units", Outcome.DONE, emptyMap())
        val text = report(p, Survey(null, p.addedRuns), problems = listOf("a\tb\u0001"))
        assertTrue(text, "note: x?y?z?q?w??" in text)
        assertTrue(text, "a?b?" in text)
        for (c in text) assertTrue("control char ${c.code}", c == '\n' || !(c.isISOControl() || c == '‮'))
        assertFalse(text.contains('\t')); assertFalse(text.contains('\r'))
        // the added name cannot fake a heading of its own
        assertEquals(1, text.lines().count { it == "== Problems ==" })
    }

    @Test fun `a newline in an answer wraps with the indent`() {
        val p = progress()
        p.mark(SectionId.NOTES, "n1", Outcome.DONE, mapOf("note" to "line one\nline two\n\nline four"))
        val s = section(report(p), "Notes")
        assertEquals(listOf("  n1: done", "    note: line one", "      line two", "", "      line four"), s)
    }

    @Test fun `no line is over 100 characters and long answers wrap with the indent`() {
        val p = progress()
        p.mark(SectionId.NOTES, "n1", Outcome.DONE, mapOf(
            "note" to "words ".repeat(80), "blob" to "x".repeat(450), "emoji" to "😀".repeat(120),
        ))
        p.addedRuns = listOf("t".repeat(300))
        p.mark(SectionId.added(1), "button:ac", Outcome.DONE, mapOf(AnswerKeys.CHANGED to "9,".repeat(120)))
        val text = report(p, Survey(null, p.addedRuns), problems = listOf("problem ".repeat(40)))
        for (line in text.lines()) assertTrue("${line.length}: $line", line.length <= 100)
        assertTrue(headings(text).any { it.startsWith("tttt") && it.length <= 100 })
        val notes = section(text, "Notes")
        assertTrue(notes.toString(), notes.drop(1).all { it.isEmpty() || it.startsWith("    ") })
        // nothing lost: all x's and words are still there
        assertEquals(450, notes.sumOf { l -> l.count { it == 'x' } })
        assertEquals(80, notes.sumOf { l -> Regex("words").findAll(l).count() })
        assertEquals(120, notes.sumOf { l -> l.count { it == '\uD83D' } })
        for (l in text.lines()) assertFalse("split pair: $l", l.isNotEmpty() && l.last().isHighSurrogate())
        assertFalse(text.lines().any { it.isNotEmpty() && it.last() == ' ' })
    }

    // ---- never throws, locale ----

    private class Boom : AbstractList<String>() {
        override val size get() = 1
        override fun get(index: Int): String = throw IllegalStateException("boom")
    }

    @Test fun `a failing section says so and the rest is written`() {
        val p = progress(); p.mark(SectionId.NOTES, "n1", Outcome.DONE, emptyMap())
        val text = report(p, problems = Boom())
        assertEquals(listOf("(this part could not be written: IllegalStateException)"), section(text, "Problems"))
        assertEquals(listOf("  n1: done"), section(text, "Notes"))
        assertTrue(section(text, "Left out for privacy").isNotEmpty())
        val unitBoom = report(p, d = device(vendor = object : AbstractList<VendorApk>() {
            override val size get() = 1
            override fun get(index: Int): VendorApk = throw UnsupportedOperationException()
        }))
        assertEquals(listOf("(this part could not be written: UnsupportedOperationException)"), section(unitBoom, "Unit"))
        assertEquals(listOf("none"), section(unitBoom, "Problems"))
    }

    @Test fun `the text is the same in any default locale`() {
        val p = withSeenCts(progress()); p.originalId = 1507707
        touch(p, "temp_up", true, true, "YES", "1234567", "-7")
        p.mark(cur, "button:ac", Outcome.DONE, mapOf(AnswerKeys.CHANGED to "11", AnswerKeys.FOLLOWED to "YES"))
        val saved = Locale.getDefault()
        try {
            Locale.setDefault(Locale.ROOT)
            val base = report(p)
            for (tag in listOf("tr", "ar-EG", "hi-IN", "fa")) {
                Locale.setDefault(Locale.forLanguageTag(tag))
                assertEquals(tag, base, report(p))
            }
        } finally {
            Locale.setDefault(saved)
        }
    }

    @Test fun `plain text with newline line ends and no tabs`() {
        val p = withSeenCts(progress()); touch(p, "temp_up", true, true, "YES")
        val text = report(p)
        assertFalse(text.contains('\r')); assertFalse(text.contains('\t'))
        assertTrue(text.endsWith("\n"))
    }

    @Test fun `a full example, a CTS run with mixed outcomes`() {
        val p = progress()
        p.originalId = 1507707
        p.seenId(cur, 1507707); p.seenId(l, 1507707); p.seenId(l, 1573243)
        p.rawIncluded = setOf(cur)
        p.mark(cur, "snapshot", Outcome.DONE, emptyMap())
        p.mark(cur, "button:ac", Outcome.DONE, mapOf(AnswerKeys.CHANGED to "11", AnswerKeys.FOLLOWED to "YES"))
        p.mark(cur, "button:recirc", Outcome.DONE, mapOf(AnswerKeys.CHANGED to "12", AnswerKeys.FOLLOWED to "NO"))
        p.mark(cur, "button:fan_up", Outcome.DONE, mapOf(AnswerKeys.CHANGED to "21", AnswerKeys.FOLLOWED to "YES"))
        p.mark(cur, "button:seat_heat_left", Outcome.NOT_FITTED, emptyMap())
        p.mark(cur, "button:sync", Outcome.SKIPPED, emptyMap())
        p.mark(cur, "units", Outcome.DONE, mapOf(AnswerKeys.NOTE to "shows F on the screen\nand C on the dash"))
        p.mark(cur, "body:tailgate", Outcome.DONE, mapOf(AnswerKeys.CHANGED to "none"))
        touch(p, "temp_up", true, true, "YES", "215", "220", mapOf(AnswerKeys.UNDO to "true", AnswerKeys.UNDO_MOVED to "true"))
        touch(p, "temp_down", true, true, "NO", "220", "215")
        touch(p, "fan_up", true, false, "YES", "3", "3")
        touch(p, "fan_down", true, false, "NO", "3", "3")
        touch(p, "ac", true, true, "NOT_SURE", "0", "1", mapOf(AnswerKeys.STOP to "POWER"))
        p.mark(cur, "touch:recirc", Outcome.SKIPPED, emptyMap())
        p.mark(SectionId.NOTES, "n1", Outcome.DONE, mapOf(AnswerKeys.NOTE to "The A/C light stays on after the screen says off."))
        val vendor = listOf(
            VendorApk("com.syu.ms", "3.2.1", msHash),
            VendorApk("com.syu.canbus", "9.0.4", "c0ffee" + "0".repeat(58)),
            VendorApk("com.syu.air", "1.7", "ab".repeat(32)),
        )
        assertEquals(EXAMPLE.replace("\r\n", "\n"), report(p, d = device(ids = listOf(1507707), vendor = vendor), problems = listOf("progress: restored the previous copy")))
    }

    private companion object {
        val EXAMPLE = """== Car Survey report ==
WARNING: the original CAN setting may not have been put back.
Original id: 1507707 (base 379, type 23) [Cadillac CTS (BNR)]

This report was written by the Car Survey app on the tester's unit. It lists the unit, the CAN
settings the box reported, which physical buttons changed which signals, what the touch buttons did
to the car, and what the tester answered, so that it can be compared with ours.

== Unit ==
Build: Android 13 build X
Display: 768x1024 portrait
MCU: AYI_53_L7870_N32P48F64_3G_E60_V1.0
Box version: V2.1
Vendor software:
  com.syu.ms: version 3.2.1, sha256 2171900b8fe5, same as ours
  com.syu.canbus: version 9.0.4, sha256 c0ffee000000, DIFFERENT from ours
  com.syu.air: version 1.7, sha256 abababababab, we hold no copy

== CAN settings ==
Original: 1507707 (base 379, type 23) [Cadillac CTS (BNR)]
Reported by the box now: 1507707 (base 379, type 23) [Cadillac CTS (BNR)]
Current setting:
  ids seen:
    1507707 (base 379, type 23) [Cadillac CTS (BNR)]
  full raw data: included
CTS_L (BNR):
  ids seen:
    1507707 (base 379, type 23) [Cadillac CTS (BNR)]
    1573243 (base 379, type 24) [Cadillac CTS (BNR)]
  full raw data: not included

Not done: CTS_L (BNR), CTS_H (BNR), XP, Audio, Radio, Drive, Apps and restarts

== Current setting ==
Physical buttons:
  A/C button                                      codes changed: 11  display followed: YES
  Recirculation button                            codes changed: 12  display followed: NO
  Fan up button                                   codes changed: 21  display followed: YES
  Sync button                                     skipped
  Seat heat, left seat (left as the driver sits)  not fitted
Steps:
  Device snapshot: done
  Temperature units: done
    note: shows F on the screen
      and C on the dash
  Tailgate or trunk: done
    changed: none
Touch tests:
  WORKED: Temperature up | sent | 215 > 220 | answered YES | stop none | undo sent, signal moved
  SIGNAL ONLY (signal moved, car did not): Temperature down | sent | 220 > 215 | answered NO | stop
    none | no undo
  CAR ONLY (car moved, no signal): Fan up | sent | 3 > 3 | answered YES | stop none | no undo
  NOTHING: Fan down | sent | 3 > 3 | answered NO | stop none | no undo
  UNSURE: A/C | sent | 0 > 1 | answered NOT_SURE | stop POWER | no undo
  NOT SENT: Recirculation | skipped

== Notes ==
  n1: done
    note: The A/C light stays on after the screen says off.

== Problems ==
progress: restored the previous copy

== Left out for privacy ==
The report holds no phone or media text (calls, numbers, titles), no Bluetooth devices, no contacts,
no location (only the speed is used), no serial numbers, no names of other apps unless the tester
ticked them, and no raw data of unknown boxes unless the tester ticked it.
"""
    }
}
