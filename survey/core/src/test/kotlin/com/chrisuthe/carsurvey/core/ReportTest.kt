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

    @Test fun `with the original lost, ids that were seen are warned about`() {
        val p = progress()
        p.loseOriginal()
        p.seenId(SectionId.CURRENT, 1507707)
        val d = DeviceFacts("b", "d", null, null, listOf(1507707), emptyList())
        val text = Report.text(p, Survey(null, emptyList()), d, emptyList())
        assertTrue(text, "the original CAN setting may not have been put back" in text)
        assertTrue(text, "Original id: lost" in text)
    }

    @Test fun `with the original lost it warns whether or not an id was seen or is reported`() {
        for (ids in listOf(emptyList(), listOf(1507707))) {
            for (how in listOf(null, Restored.SAID_SO, Restored.VERIFIED)) {
                val p = progress()
                p.loseOriginal()
                how?.let { p.mark(SectionId.run("cts_h"), "x", Outcome.DONE, emptyMap()); p.setRestored(SectionId.run("cts_h"), it) }
                val d = DeviceFacts("b", "d", null, null, ids, emptyList())
                val text = Report.text(p, Survey(null, emptyList()), d, emptyList())
                assertTrue(text, "WARNING: the original CAN setting may not have been put back." in text)
                assertTrue(text, "Original id: lost" in text)
                assertTrue(text, "Original: lost" in text)
            }
        }
    }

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

    private fun touched(outcome: Outcome, vararg extra: Pair<String, String>): String {
        val p = withSeenCts(progress())
        p.mark(cur, "touch:temp_up", outcome, mapOf(AnswerKeys.SENT to "true") + extra)
        return touchLine(p)
    }

    private val moved = arrayOf(AnswerKeys.BEFORE to "270", AnswerKeys.AFTER to "275", AnswerKeys.MOVED to "true")

    @Test fun `a press that may not have arrived is said as that, and is never NOTHING`() {
        val still = arrayOf(AnswerKeys.BEFORE to "270", AnswerKeys.MOVED to "false")
        val sent = "Temperature up | sent, error: may not have arrived"
        assertEquals(
            "UNSURE: $sent | 270 > ? | answered NO | stop none | no undo",
            touched(Outcome.DONE, *still, AnswerKeys.ANSWER to "NO", AnswerKeys.SEND_FAILED to "true"),
        )
        assertEquals(
            "WORKED: $sent | 270 > 275 | answered YES | stop none | no undo",
            touched(Outcome.DONE, *moved, AnswerKeys.ANSWER to "YES", AnswerKeys.SEND_FAILED to "true"),
        )
        assertEquals(
            "UNSURE: $sent | ? > ? | no answer | stop none | no undo why: not answered",
            touched(Outcome.SKIPPED, AnswerKeys.SEND_FAILED to "true", AnswerKeys.WHY to "not answered"),
        )
        assertEquals(
            "NOTHING: Temperature up | sent | 270 > ? | answered NO | stop none | no undo",
            touched(Outcome.DONE, *still, AnswerKeys.ANSWER to "NO", AnswerKeys.SEND_FAILED to "false"),
        )
    }

    @Test fun `what nobody saw may have been sent`() {
        for (why in listOf("interrupted", "not watched", "killed in the watch", "being watched")) {
            assertEquals(
                "UNSURE: Temperature up | may have been sent | ? > ? | no answer | stop none | no undo why: $why",
                touched(Outcome.DONE, AnswerKeys.WHY to why),
            )
            assertEquals(
                "also if it was skipped later",
                "UNSURE: Temperature up | may have been sent | ? > ? | no answer | stop none | no undo why: $why, skipped",
                touched(Outcome.SKIPPED, AnswerKeys.WHY to "$why, skipped"),
            )
            assertTrue(touched(Outcome.DONE, *moved, AnswerKeys.ANSWER to "YES", AnswerKeys.WHY to why).startsWith("UNSURE: "))
            assertTrue(
                "the error says more",
                "sent, error: may not have arrived" in touched(Outcome.DONE, AnswerKeys.WHY to why, AnswerKeys.SEND_FAILED to "true"),
            )
        }
        for (why in listOf("not answered", "skipped", "stopped", "skipped all", "no effect")) {
            assertEquals(
                "UNSURE: Temperature up | sent | ? > ? | no answer | stop none | no undo why: $why",
                touched(Outcome.SKIPPED, AnswerKeys.WHY to why),
            )
        }
    }

    @Test fun `an undo that may have been sent is said as that`() {
        val all = arrayOf(*moved, AnswerKeys.ANSWER to "YES", AnswerKeys.UNDO to "true")
        assertEquals(
            "WORKED: Temperature up | sent | 270 > 275 | answered YES | stop none | undo may have been sent",
            touched(Outcome.DONE, *all, AnswerKeys.UNDO_MAYBE to "true"),
        )
        assertEquals(
            "WORKED: Temperature up | sent | 270 > 275 | answered YES | stop none | undo may have been sent, signal moved",
            touched(Outcome.DONE, *all, AnswerKeys.UNDO_MAYBE to "true", AnswerKeys.UNDO_MOVED to "true"),
        )
        assertTrue(touched(Outcome.DONE, *all, AnswerKeys.UNDO_MAYBE to "false").endsWith("undo sent"))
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
    private val orig = "Original id: 1507707 (base 379, type 23) [Cadillac CTS (BNR)]"
    private val mayNot = "WARNING: the original CAN setting may not have been put back."
    private val saidSo = "WARNING: the tester says the original CAN setting was put back, the app could not check."

    private fun origProgress() = progress().also { it.originalId = 1507707 }
    private fun warning(p: Progress, ids: List<Int> = emptyList()) = report(p, d = device(ids = ids)).lines().let { lines ->
        assertEquals("== Car Survey report ==", lines[0])
        if (lines[1].startsWith("WARNING: ")) lines[1] else null
    }

    @Test fun `a, the original setting is back now, no warning even with runs not restored`() {
        val p = origProgress(); withOutcome(p, l); p.seenId(cur, 1573243)
        assertNull(warning(p, listOf(1573243, 1507707)))
        assertFalse(report(p, d = device(ids = listOf(1573243, 1507707))).contains("WARNING"))
    }

    @Test fun `b, a different setting now is stated first with both ids`() {
        val p = origProgress(); withOutcome(p, l); p.setRestored(l, Restored.VERIFIED)
        val lines = report(p, d = device(ids = listOf(1507707, 1573243))).lines()
        assertEquals("WARNING: the CAN setting is not the original one.", lines[1])
        assertEquals(orig, lines[2])
        assertEquals("Current id: 1573243 (base 379, type 24) [Cadillac CTS (BNR)]", lines[3])
        // the paragraph that says what this is comes after it
        assertTrue(lines.drop(4).any { it.isNotBlank() && !it.startsWith("== ") })
    }

    @Test fun `c, setting now unknown and nothing to warn about`() {
        assertNull(warning(origProgress()))
        val p = origProgress(); p.seenId(cur, 1507707); withOutcome(p, cur) // only the current run, original id only
        assertNull(warning(p))
    }

    @Test fun `c, all runs verified gives no warning`() {
        val p = origProgress()
        withOutcome(p, l); p.setRestored(l, Restored.VERIFIED)
        withOutcome(p, SectionId.added(1)); p.setRestored(SectionId.added(1), Restored.VERIFIED)
        assertNull(warning(p))
    }

    @Test fun `c, verified and said so is the testers word`() {
        val p = origProgress()
        withOutcome(p, l); p.setRestored(l, Restored.VERIFIED)
        withOutcome(p, SectionId.added(1)); p.setRestored(SectionId.added(1), Restored.SAID_SO)
        assertEquals(saidSo, warning(p))
        assertEquals(orig, report(p, d = device(ids = emptyList())).lines()[2])
    }

    @Test fun `c, verified with a run that has nothing recorded may not have been put back`() {
        val p = origProgress()
        withOutcome(p, l); p.setRestored(l, Restored.VERIFIED)
        withOutcome(p, SectionId.added(1))
        assertEquals(mayNot, warning(p))
        assertEquals(orig, report(p, d = device(ids = emptyList())).lines()[2])
        val q = origProgress(); withOutcome(q, l) // nothing at all recorded for the run
        assertEquals(mayNot, warning(q))
    }

    @Test fun `c, a foreign id seen counts even without an outcome, and the current run counts only if recorded`() {
        val p = origProgress(); p.seenId(cur, 1573243)
        assertEquals(mayNot, warning(p))
        p.setRestored(cur, Restored.VERIFIED)
        assertNull(warning(p))
        p.setRestored(cur, Restored.SAID_SO)
        assertEquals(saidSo, warning(p))
        val q = origProgress(); q.seenId(cur, 1573243)
        withOutcome(q, l); q.setRestored(l, Restored.VERIFIED)
        assertEquals(mayNot, warning(q)) // the current run is not restored, whatever the other one says
    }

    @Test fun `d, original unknown warns only when an id was seen`() {
        assertNull(warning(progress()))
        val p = progress(); p.seenId(cur, 1507707)
        assertEquals(mayNot, warning(p))
        assertEquals("Original id: not seen", report(p, d = device(ids = emptyList())).lines()[2])
    }

    @Test fun `the warning does not need the survey's section list`() {
        // sections recorded in progress alone are enough to judge it
        val p = origProgress(); p.mark(SectionId("run:weird"), "units", Outcome.DONE, emptyMap())
        assertEquals(mayNot, warning(p))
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

    // ---- sections Progress holds that the survey does not list ----

    @Test fun `runs and sections the survey does not know are printed after the known ones titled by their id`() {
        val p = progress()
        val weird = SectionId("run:weird"); val other = SectionId("mystery")
        withOutcome(p, cur)
        p.mark(weird, "units", Outcome.DONE, mapOf("k" to "v")); p.seenId(weird, 1573243)
        p.mark(SectionId.NOTES, "n1", Outcome.DONE, emptyMap())
        p.mark(other, "x", Outcome.SKIPPED, emptyMap())
        val text = report(p)
        assertEquals(
            listOf("Car Survey report", "Unit", "CAN settings", "Current setting", "run:weird", "Notes", "mystery",
                "Problems", "Left out for privacy"),
            headings(text),
        )
        assertEquals(listOf("Steps:", "  units: done", "    k: v"), section(text, "run:weird"))
        assertEquals(listOf("  x: skipped"), section(text, "mystery"))
        val can = section(text, "CAN settings")
        val at = can.indexOf("run:weird:")
        assertEquals(listOf("  ids seen:", "    1573243 (base 379, type 24) [Cadillac CTS (BNR)]"), can.subList(at + 1, at + 3))
        assertFalse(can.dropWhile { !it.startsWith("Not done: ") }.joinToString(" ").let { "run:weird" in it || "mystery" in it })
    }

    // ---- answer keys the report does not know ----

    @Test fun `other answer keys are printed under a button row in key order`() {
        val p = progress()
        p.mark(cur, "button:ac", Outcome.DONE, mapOf(
            AnswerKeys.CHANGED to "11:0>1", AnswerKeys.FOLLOWED to "YES", "zeta" to "2", AnswerKeys.NOTE to "light", "alpha" to "1",
        ))
        p.mark(cur, "button:sync", Outcome.SKIPPED, mapOf("why" to "no sync button", AnswerKeys.CHANGED to "7"))
        p.mark(cur, "button:recirc", Outcome.NOT_FITTED, mapOf("b" to "1"))
        val run = section(report(p), "Current setting").map { it.trimEnd() }
        val ac = run.indexOfFirst { "A/C button" in it }
        assertTrue(run[ac], "codes changed: 11:0>1" in run[ac] && "display followed: YES" in run[ac])
        assertEquals(listOf("    alpha: 1", "    note: light", "    zeta: 2"), run.subList(ac + 1, ac + 4))
        assertFalse(run.any { it.trim() == "changed: 11:0>1" || it.trim() == "followed: YES" })
        val sync = run.indexOfFirst { "Sync button" in it }
        assertEquals(listOf("    changed: 7", "    why: no sync button"), run.subList(sync + 1, sync + 3))
        assertEquals("    b: 1", run[run.indexOfFirst { "Recirculation button" in it } + 1])
    }

    @Test fun `other answer keys are printed under a touch line, also when it was not sent`() {
        val p = withSeenCts(progress())
        touch(p, "temp_up", true, true, "YES", extra = mapOf("note" to "slow", "aaa" to "1"))
        p.mark(cur, "touch:fan_up", Outcome.SKIPPED, mapOf("why" to "tester said no", AnswerKeys.ANSWER to "NO"))
        val run = section(report(p), "Current setting").map { it.trimEnd() }
        val t = run.indexOfFirst { it.trim().startsWith("WORKED: Temperature up") }
        assertTrue(run.toString(), "    aaa: 1" in run && "    note: slow" in run)
        assertTrue(run.toString(), run.indexOf("    aaa: 1") < run.indexOf("    note: slow"))
        assertTrue(run.toString(), run.indexOf("    aaa: 1") > t)
        val f = run.indexOfFirst { it.trim().startsWith("NOT SENT: Fan up") }
        assertEquals(listOf("    answer: NO", "    why: tester said no"), run.subList(f + 1, f + 3))
    }

    // ---- what counts as a control character ----

    @Test fun `only control characters, separators, bidi controls and lone surrogates are replaced`() {
        val p = progress()
        val keep = "👨\u200D👩 a\u200Bb é中\uFE0F"
        p.mark(SectionId.NOTES, "n1", Outcome.DONE, mapOf(
            "keep" to keep,
            "sep" to "a\u2028b\u2029c\u0085d",
            "bidi" to "\u202Aa\u202Bb\u202Cc\u202Dd\u202Ee\u2066f\u2067g\u2068h\u2069i",
            "lone" to "x\uD83Dy\uDE00z\uD83D",
        ))
        val s = section(report(p), "Notes").map { it.trim() }
        assertTrue(s.toString(), "keep: $keep" in s)
        assertTrue(s.toString(), "sep: a?b?c?d" in s)
        assertTrue(s.toString(), "bidi: ?a?b?c?d?e?f?g?h?i" in s)
        assertTrue(s.toString(), "lone: x?y?z?" in s)
    }

    // ---- what the tester typed ----

    @Test fun `typed text is shown as text only`() {
        val p = progress()
        p.mark(SectionId.NOTES, "n1", Outcome.DONE, mapOf("note" to "x\u0007y\tz\rq\u202Ew\u0000\u007f"))
        p.addedRuns = listOf("Evil\u001b[31m name\r\n== Problems ==")
        p.mark(SectionId.added(1), "units", Outcome.DONE, emptyMap())
        val text = report(p, Survey(null, p.addedRuns), problems = listOf("a\tb\u0001"))
        assertTrue(text, "note: x?y?z?q?w??" in text)
        assertTrue(text, "a?b?" in text)
        for (c in text) assertTrue("control char ${c.code}", c == '\n' || !(c.isISOControl() || c == '\u202E'))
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
        p.mark(cur, "button:ac", Outcome.DONE, mapOf(AnswerKeys.CHANGED to "11:0>1", AnswerKeys.FOLLOWED to "YES", AnswerKeys.NOTE to "light came on late"))
        p.mark(cur, "button:recirc", Outcome.DONE, mapOf(AnswerKeys.CHANGED to "12:0>1", AnswerKeys.FOLLOWED to "NO"))
        p.mark(cur, "button:fan_up", Outcome.DONE, mapOf(AnswerKeys.CHANGED to "21:3>4 27:200>205", AnswerKeys.FOLLOWED to "YES"))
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
  A/C button                                      codes changed: 11:0>1  display followed: YES
    note: light came on late
  Recirculation button                            codes changed: 12:0>1  display followed: NO
  Fan up button                                   codes changed: 21:3>4 27:200>205  display
    followed: YES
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
