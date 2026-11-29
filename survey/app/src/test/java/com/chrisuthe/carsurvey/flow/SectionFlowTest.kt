package com.chrisuthe.carsurvey.flow

import com.chrisuthe.carsurvey.StartOutcome
import com.chrisuthe.carsurvey.core.Balance
import com.chrisuthe.carsurvey.core.Confirm
import com.chrisuthe.carsurvey.core.DeviceFacts
import com.chrisuthe.carsurvey.core.Outcome
import com.chrisuthe.carsurvey.core.Report
import com.chrisuthe.carsurvey.core.SectionId
import com.chrisuthe.carsurvey.core.Step
import com.chrisuthe.carsurvey.core.Tone
import com.chrisuthe.carsurvey.flow.StepRun.Phase
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The sections that are recorded and are not runs: what they have in common, Audio and Radio. */
class SectionFlowTest : FlowRig() {
    private val audio = SectionId.AUDIO
    private val radio = SectionId.RADIO
    private val a get() = flow.audio
    private val s get() = flow.step!!

    /** From Home to the first step. */
    private fun inSection(section: SectionId) {
        flow.open(section)
        assertEquals(Place.Begin(section), flow.place)
        flow.beginSection()
    }

    /** Past the four questions, to the first tone. */
    private fun atTones() {
        atHome()
        inSection(audio)
        repeat(4) { flow.skip() }
        onStep("tone:center:left")
        flow.told()
        assertEquals(Phase.PICKING, s.phase)
    }

    private fun played() { flow.play(); speaker.end!!(null) }

    // Begin, resume, leave, done

    @Test fun `it begins with a page of its own, and records`() {
        atHome()
        flow.open(audio)
        assertEquals(Place.Begin(audio), flow.place)
        assertTrue(Words.begin(audio).toString(), "Park first. Turn the volume down low." in Words.begin(audio).map { it.text })
        assertFalse("nothing is recorded before", car.did.any { it.startsWith("start") })
        flow.beginSection()
        onStep("wiring:amp")
        assertEquals(listOf("start audio"), car.did.filter { it.startsWith("start") })
        assertTrue(flow.recording)
        assertEquals(audio, flow.resumable())
        assertEquals("audio", progress.let { store.snapshot.last!!.value })
        assertTrue("what it said is written", said.any { it.startsWith("start PROMPT") && "volume down" in it })
        assertTrue(said.any { it == "wiring:amp START Amplifier" })
    }

    @Test fun `another CAN setting, or none, is nothing to them`() {
        atHome()
        inSection(radio)
        id(strange); settle()
        assertFalse(flow.moved)
        assertNotNull(flow.step)
        id(null, connected = false)
        flow.answer("CLEAR")
        onStep("radio:am")
        flow.answer("WEAK")
        assertEquals(Place.Finished(radio), flow.place)
        assertNull("and it is not asked to be put back after them", answers("radio:am", radio)["id"])
    }

    @Test fun `the tick is asked for where it is for runs, and turned off by another id`() {
        atHome()
        chosen(strange)
        inSection(radio)
        assertTrue(flow.place is Place.Raw)
        flow.tickRaw(strange)
        flow.rawDone(); flow.update()
        onStep("radio:fm")
        assertTrue(car.state!!.fullRaw)
        id(h)
        assertFalse(car.state!!.fullRaw)
    }

    @Test fun `no touch tests, whatever the id and whatever was saved`() {
        atHome()
        progress.mark(audio, "start", Outcome.DONE, mapOf("id" to "$l"))
        store.refresh()
        assertEquals(emptyList<Step>(), flow.tests.testsOf(audio))
        assertEquals(flow.stepsOf(audio), flow.allOf(audio))
        inSection(audio)
        skipAll()
        assertEquals(Place.Finished(audio), flow.place)
        assertNull(flow.tests.visit)
        Confirm.entries.forEach { flow.tests.tick(it) }
        flow.tests.send()
        assertEquals(0, car.sent.size)
    }

    @Test fun `Home counts them, and it ends without asking for the setting`() {
        atHome()
        assertEquals("not started", Words.progress(flow.count(audio)))
        inSection(radio)
        flow.answer("CLEAR")
        assertEquals("✓ 1 of 2 done", Words.progress(flow.count(radio)))
        flow.skip()
        assertEquals("✓ done, 1 skipped", Words.progress(flow.count(radio)))
        assertEquals(Place.Finished(radio), flow.place)
        assertEquals("the recording has ended", "end", car.did.last())
        flow.back()
        assertEquals(Place.Home, flow.place)
        assertNull(flow.resumable())
    }

    @Test fun `HOME, RESUME, BACK and done before are as in a run`() {
        atHome()
        inSection(audio)
        flow.answer("BOSE")
        onStep("wiring:rca")
        assertTrue(flow.back())
        onStep("wiring:amp")
        assertTrue(flow.doneBefore)
        assertFalse("what was answered is not skipped away", flow.canSkip)
        flow.next()
        onStep("wiring:rca")
        flow.home()
        assertEquals(Place.Home, flow.place)
        assertFalse(flow.recording)
        assertEquals(audio, flow.resumable())
        flow.resume(audio)
        assertEquals(Place.Resume(audio, "wiring:rca"), flow.place)
        flow.resumeNow()
        onStep("wiring:rca")
        assertTrue(flow.recording)
        flow.back(); flow.back()
        assertEquals("BACK of the first step", Place.Home, flow.place)
        flow.open(audio); flow.beginSection()
        onStep("wiring:rca")
    }

    @Test fun `a step that is redone keeps its old answers until it has new ones`() {
        atHome()
        inSection(audio)
        flow.answer("BOSE"); flow.back()
        flow.redo()
        assertEquals("BOSE", answers("wiring:amp", audio)["amp"])
        flow.answer("OTHER")
        assertEquals("OTHER", answers("wiring:amp", audio)["amp"])
    }

    @Test fun `a kill loses nothing that was answered`() {
        atHome()
        inSection(audio)
        flow.answer("BOSE")
        val store2 = ProgressStore(tmp.root, { it.run() }).also { it.load() }
        val car2 = FakeCar().also { it.set(id = l, section = null) }
        val again = Flow(car2, store2, permissions, device) { now }
        again.isHeadUnit = true
        again.shown(true)
        again.update()
        assertEquals(audio, again.resumable())
        again.resume(audio); again.resumeNow()
        assertEquals("wiring:rca", (again.place as Place.AtStep).step.id)
    }

    @Test fun `one that is done can be looked through, and done all again`() {
        atHome()
        inSection(radio)
        flow.answer("CLEAR"); flow.answer("WEAK"); flow.back()
        flow.open(radio)
        assertEquals(Place.FinishedRun(radio), flow.place)
        flow.lookThrough()
        assertEquals("radio:fm", (flow.place as Place.Look).step.id)
        flow.redo()
        assertEquals(Place.Begin(radio, resume = "radio:fm", redo = true), flow.place)
        flow.beginSection()
        onStep("radio:fm")
        assertNotNull("to be done afresh", flow.step)
        flow.answer("NOTHING")
        assertEquals("NOTHING", answers("radio:fm", radio)["reception"])
        flow.home()
        flow.open(radio); flow.allAgain()
        assertEquals(Place.Begin(radio, again = true), flow.place)
        flow.beginSection()
        onStep("radio:fm")
        assertEquals("not started", Words.progress(flow.count(radio)))
        assertEquals("kept until it is done again", "NOTHING", answers("radio:fm", radio)["reception"])
        flow.answer("WEAK"); flow.answer("WEAK")
        assertEquals("✓ all done", Words.progress(flow.count(radio)))
    }

    @Test fun `a recording that stops by itself says so, and goes on at the same step`() {
        atHome()
        inSection(radio)
        flow.answer("CLEAR")
        later(5_000)
        car.set(section = null); flow.update()
        assertFalse(flow.recording)
        onStep("radio:am")
        flow.answer("WEAK")
        assertNull("nothing is answered while nothing is recorded", progress.outcome(radio, "radio:am"))
        flow.resumeNow()
        onStep("radio:am")
        assertTrue(flow.recording)
    }

    @Test fun `a start that fails, or is cancelled`() {
        atHome()
        car.outcome = StartOutcome.NO_ENGINE
        flow.open(radio); flow.beginSection()
        assertEquals(Place.Home, flow.place)
        assertEquals(Words.NO_ENGINE, flow.message)
        car.outcome = null
        flow.open(radio); flow.beginSection()
        assertTrue(flow.back())
        assertEquals(Place.Begin(radio), flow.place)
        flow.back()
        assertEquals(Place.Home, flow.place)
    }

    @Test fun `leaving the app and the car's interruptions change nothing`() {
        atTones()
        played()
        flow.pick("FL")
        val step = flow.step
        flow.shown(false)
        later(20 * 60_000)
        flow.update(listOf(News.Break(now)))
        disconnectAndBack()
        flow.shown(true); flow.update()
        assertTrue("the same page, as it was", step === flow.step)
        assertEquals(Phase.PICKING, s.phase)
        assertEquals(setOf("FL"), s.picked)
        flow.choose()
        assertEquals("FL", answers("tone:center:left", audio)["heard"])
    }

    private fun disconnectAndBack() { id(null, connected = false); later(1_000); id(h); settle(); id(l); settle() }

    // The questions

    @Test fun `the wiring, each with NOT SURE`() {
        atHome()
        inSection(audio)
        assertEquals(listOf("FACTORY BOSE", "OTHER", "NOT SURE"), (s.stage as Stage.Ask).options.map { it.label })
        flow.answer("OTHER")
        val rca = s.stage as Stage.Pick
        assertEquals(listOf("FRONT", "REAR", "SUB", "NONE", "NOT SURE"), rca.options.map { it.label })
        assertTrue(rca.note)
        flow.choose()
        onStep("wiring:rca")
        flow.drafts["step"] = " to the amp in the trunk "
        flow.pick("SUB"); flow.pick("FRONT")
        flow.choose()
        assertEquals(mapOf("rca" to "FRONT SUB", "note" to "to the amp in the trunk"), answers("wiring:rca", audio))
        onStep("wiring:sub_lead")
        assertTrue((s.stage as Stage.Write).notSure)
        assertNull("the text was the other one's", flow.drafts["step"])
        flow.drafts["step"] = "SUB output"
        flow.write()
        assertEquals("SUB output", answers("wiring:sub_lead", audio)["sub_lead"])
        assertEquals(listOf("YES", "NO", "NOT SURE"), (s.stage as Stage.Ask).options.map { it.label })
        flow.answer("NO")
        assertEquals("NO", answers("wiring:sub_source", audio)["sub_source"])
        onStep("tone:center:left")
    }

    @Test fun `NOT SURE is an answer everywhere`() {
        atHome()
        inSection(audio)
        flow.answer("NOT_SURE")
        flow.pick("SUB"); flow.pick("NOT_SURE"); flow.choose()
        flow.drafts["step"] = "half a"
        flow.notSure()
        flow.answer("NOT_SURE")
        onStep("tone:center:left")
        for (w in listOf("amp", "rca", "sub_lead", "sub_source")) {
            assertEquals(w, "NOT_SURE", answers("wiring:$w", audio)[w])
            assertEquals(Outcome.DONE, progress.outcome(audio, "wiring:$w"))
        }
    }

    @Test fun `NONE and NOT SURE exclude the others, both ways`() {
        atTones()
        for (alone in listOf("NONE", "NOT_SURE")) {
            flow.pick("FL"); flow.pick("SUB")
            assertEquals(setOf("FL", "SUB"), s.picked)
            flow.pick(alone)
            assertEquals(setOf(alone), s.picked)
            flow.pick("RR")
            assertEquals(setOf("RR"), s.picked)
            flow.pick("RR")
            assertEquals("a second tap takes it back", emptySet<String>(), s.picked)
        }
    }

    // The tones

    @Test fun `each setting is asked for once, before its first tone`() {
        atHome()
        inSection(audio)
        repeat(4) { flow.skip() }
        for (b in Balance.entries) for ((i, t) in Tone.entries.withIndex()) {
            onStep("tone:${b.key}:${t.key}")
            if (i == 0) {
                assertEquals(Phase.TELLING, s.phase)
                assertTrue(s.stage.text, s.stage.text.startsWith("On the head unit's own sound screen, set "))
                flow.play()
                assertEquals("there is no PLAY yet", emptyList<String>(), speaker.did.filter { it.startsWith("play") })
                flow.told()
            }
            assertEquals(Phase.PICKING, s.phase)
            assertEquals(t, s.tone)
            assertTrue("which setting it is about is on each page", b.label.lowercase() in s.stage.text.lowercase())
            assertEquals(listOf("FL", "FR", "RL", "RR", "SUB", "NONE", "NOT_SURE"), (s.stage as Stage.Pick).options.map { it.value })
            flow.skip()
        }
        assertEquals(Place.Finished(audio), flow.place)
        assertEquals(5, said.filter { " PROMPT On the head unit's own sound screen" in it }.toSet().size)
    }

    private fun tell(b: Balance) {
        assertEquals("the page that asks for it", Phase.TELLING, s.phase)
        assertTrue(s.stage.text, s.stage.text.startsWith("On the head unit's own sound screen, set "))
        assertEquals(b, (s.step as Step.Sound).balance)
    }

    @Test fun `RESUME at a later tone asks for its setting again, also after it stopped by itself`() {
        atTones()
        flow.skip()
        assertEquals("not again within the setting", Phase.PICKING, s.phase)
        flow.home()
        flow.resume(audio); flow.resumeNow()
        onStep("tone:center:right")
        tell(Balance.CENTER)
        flow.told(); flow.skip()
        onStep("tone:center:both")
        assertEquals(Phase.PICKING, s.phase)
        later(5_000); car.set(section = null); flow.update()
        flow.resumeNow()
        onStep("tone:center:both")
        tell(Balance.CENTER)
    }

    @Test fun `SKIP on the page that asks skips one tone, and the next one asks`() {
        atHome()
        inSection(audio)
        repeat(4) { flow.skip() }
        for (t in Tone.entries) {
            onStep("tone:center:${t.key}")
            tell(Balance.CENTER)
            flow.skip()
            assertEquals(Outcome.SKIPPED, progress.outcome(audio, "tone:center:${t.key}"))
        }
        onStep("tone:front:left")
        tell(Balance.FRONT)
        assertNull("only that one tone", progress.outcome(audio, "tone:front:left"))
    }

    @Test fun `redo from looking through, and all again, ask for it`() {
        atTones()
        played(); flow.pick("FL"); flow.choose()
        played(); flow.pick("FR"); flow.choose()
        while (flow.place is Place.AtStep) { if (s.phase == Phase.TELLING) flow.told(); flow.skip() }
        flow.back(); flow.open(audio); flow.lookThrough()
        repeat(5) { flow.next() }
        assertEquals("tone:center:right", (flow.place as Place.Look).step.id)
        flow.redo(); flow.beginSection()
        onStep("tone:center:right")
        tell(Balance.CENTER)
        flow.home(); flow.open(audio); flow.allAgain(); flow.beginSection()
        repeat(4) { flow.skip() }
        tell(Balance.CENTER)
    }

    @Test fun `DO IT AGAIN of one tone asks for it, unless it is still set`() {
        atTones()
        played(); flow.pick("FL"); flow.choose()
        flow.back()
        assertTrue(flow.doneBefore)
        flow.redo()
        assertEquals("it is still set", Phase.PICKING, s.phase)
        flow.home(); flow.resume(audio); flow.resumeNow()
        flow.back()
        onStep("tone:center:left")
        flow.redo()
        tell(Balance.CENTER)
    }

    @Test fun `BACK over a change of setting asks for the earlier one, and then for the later one again`() {
        atTones()
        repeat(4) { played(); flow.pick("FL"); flow.choose() }
        onStep("tone:front:left")
        tell(Balance.FRONT)
        flow.told()
        flow.back()
        onStep("tone:center:low")
        flow.redo()
        tell(Balance.CENTER)
        flow.told()
        played(); flow.pick("FR"); flow.choose()
        onStep("tone:front:left")
        tell(Balance.FRONT)
    }

    /** The four tones of the center answered, or skipped, and IT IS SET tapped for the front. */
    private fun atFront(answered: Boolean) {
        atTones()
        repeat(4) { if (answered) { played(); flow.pick("FL"); flow.choose() } else flow.skip() }
        onStep("tone:front:left")
        tell(Balance.FRONT)
        flow.told()
        assertEquals(Phase.PICKING, s.phase)
    }

    @Test fun `an earlier setting's page that is left by SKIP has the later one asked for again`() {
        atFront(answered = false)
        flow.back()
        onStep("tone:center:low")
        tell(Balance.CENTER)
        flow.skip()
        onStep("tone:front:left")
        tell(Balance.FRONT)
        flow.told(); flow.skip()
        onStep("tone:front:right")
        assertEquals("and then it is known again", Phase.PICKING, s.phase)
    }

    @Test fun `so it has if it is left by BACK, or by NEXT STEP`() {
        atFront(answered = true)
        flow.back()
        onStep("tone:center:low")
        flow.redo()
        tell(Balance.CENTER)
        flow.back()
        onStep("tone:center:both")
        flow.next()
        onStep("tone:center:low")
        assertTrue("nothing is asked on the way", flow.doneBefore)
        flow.next()
        onStep("tone:front:left")
        tell(Balance.FRONT)
        flow.told()
        flow.back(); flow.redo()
        tell(Balance.CENTER)
        flow.next()
        onStep("tone:front:left")
        tell(Balance.FRONT)
    }

    @Test fun `only looking at what was done before forgets nothing`() {
        atFront(answered = true)
        flow.back()
        assertTrue(flow.doneBefore)
        flow.next()
        onStep("tone:front:left")
        assertEquals("no other setting was asked for", Phase.PICKING, s.phase)
    }

    @Test fun `leaving the app and coming back keeps the page and what is set`() {
        atTones()
        flow.shown(false); later(60_000); flow.shown(true); flow.update()
        assertEquals(Phase.PICKING, s.phase)
        flow.skip()
        assertEquals(Phase.PICKING, s.phase)
    }

    @Test fun `in a new process it is asked for again`() {
        atTones()
        flow.skip()
        val store2 = ProgressStore(tmp.root, { it.run() }).also { it.load() }
        val car2 = FakeCar().also { it.set(id = l, section = null) }
        val again = Flow(car2, store2, permissions, device) { now }
        again.isHeadUnit = true; again.shown(true); again.update()
        again.resume(audio); again.resumeNow()
        assertEquals("tone:center:right", (again.place as Place.AtStep).step.id)
        assertEquals(Phase.TELLING, again.step!!.phase)
    }

    @Test fun `NEXT of the subwoofer's lead waits for something that is typed`() {
        atHome()
        inSection(audio)
        repeat(2) { flow.skip() }
        onStep("wiring:sub_lead")
        for (empty in listOf(null, "", " \t ")) {
            if (empty == null) flow.drafts.remove("step") else flow.drafts["step"] = empty
            assertFalse(flow.mayWrite)
            flow.write()
            onStep("wiring:sub_lead")
            assertEquals("what is typed stays", empty, flow.drafts["step"])
        }
        flow.drafts["step"] = " x"
        assertTrue(flow.mayWrite)
        flow.write()
        assertEquals("x", answers("wiring:sub_lead", audio)["sub_lead"])
        flow.home()
        inCurrentRun()
        flow.skip()
        while (flow.step!!.step != Step.ClimateOffOn) flow.skip()
        settle(); flow.go(); later(10_000)
        assertEquals(Phase.WRITING, s.phase)
        assertTrue("the runs' stay as they are", flow.mayWrite)
        flow.write()
        assertEquals(Phase.READY, s.phase)
    }

    @Test fun `SKIP keeps a note that was typed, and no ticks`() {
        atHome()
        inSection(audio)
        flow.skip()
        flow.drafts["step"] = " front goes to the amp "
        flow.pick("FRONT")
        flow.skip()
        assertEquals(Outcome.SKIPPED, progress.outcome(audio, "wiring:rca"))
        assertEquals(mapOf("note" to "front goes to the amp"), answers("wiring:rca", audio))
        assertTrue(said.toString(), "wiring:rca ANSWER note=front goes to the amp" in said)
        flow.back(); flow.skip()
        assertEquals("a second SKIP does not take it away", mapOf("note" to "front goes to the amp"), answers("wiring:rca", audio))
        onStep("wiring:sub_lead")
        flow.drafts["step"] = "half an answer"
        flow.skip()
        assertEquals("that is no note", emptyMap<String, String>(), answers("wiring:sub_lead", audio))
        flow.home()
        inSection(radio)
        flow.drafts["step"] = "no antenna"
        flow.skip()
        assertEquals(mapOf("note" to "no antenna"), answers("radio:fm", radio))
        flow.drafts["step"] = "  "
        flow.skip()
        assertEquals(emptyMap<String, String>(), answers("radio:am", radio))
    }

    @Test fun `a note that was typed at a SKIP is gone once it is deleted`() {
        atHome()
        inSection(radio)
        flow.drafts["step"] = "no antenna"
        flow.skip(); flow.back()
        flow.drafts["step"] = "another"
        flow.drafts["step"] = ""
        flow.skip()
        assertEquals(emptyMap<String, String>(), answers("radio:fm", radio))
    }

    @Test fun `and it is of its own round only`() {
        atHome()
        inSection(radio)
        flow.drafts["step"] = "no antenna"
        flow.skip(); flow.skip(); flow.back()
        flow.open(radio); flow.allAgain(); flow.beginSection()
        onStep("radio:fm")
        flow.skip()
        assertEquals(mapOf("again" to "1"), answers("radio:fm", radio))
        flow.back()
        flow.drafts["step"] = "still none"
        flow.skip(); flow.back(); flow.skip()
        assertEquals("in that round it stays", mapOf("note" to "still none", "again" to "1"), answers("radio:fm", radio))
    }

    @Test fun `a tap on PLAY plays the page's tone, and nothing else does`() {
        atTones()
        flow.update(); later(5_000)
        assertEquals(emptyList<String>(), speaker.did.filter { it.startsWith("play") })
        flow.play()
        assertEquals(listOf("play left 0.1"), speaker.did.filter { it.startsWith("play") })
        assertTrue(a.playing)
        flow.play(); flow.play()
        assertEquals("one at a time", 1, speaker.did.count { it.startsWith("play") })
        speaker.end!!(null)
        assertFalse(a.playing)
        assertNull(a.problem)
        flow.play()
        assertEquals(2, speaker.did.count { it.startsWith("play") })
        assertTrue(said.toString(), "tone:center:left SIGNAL tone: level 0.1" in said)
    }

    @Test fun `an answer only once something was played, or tried`() {
        atTones()
        flow.pick("FL")
        assertFalse(flow.mayChoose)
        flow.choose()
        onStep("tone:center:left")
        flow.play()
        assertTrue(flow.mayChoose)
        flow.pick("FL")
        assertFalse("nothing is ticked", flow.mayChoose)
        flow.choose()
        onStep("tone:center:left")
        flow.pick("RL"); flow.pick("FL")
        flow.choose()
        assertEquals(mapOf("heard" to "FL RL", "level" to "0.1"), answers("tone:center:left", audio))
        onStep("tone:center:right")
        assertFalse("the next one was not played yet", a.tried)
        flow.pick("NONE")
        assertFalse(flow.mayChoose)
        flow.skip()
        assertEquals(Outcome.SKIPPED, progress.outcome(audio, "tone:center:right"))
        assertEquals(emptyMap<String, String>(), answers("tone:center:right", audio))
    }

    @Test fun `the level goes from 0_1 to 0_5, stays from tone to tone, and starts low again with the section`() {
        atTones()
        flow.quieter()
        assertEquals(1, a.level)
        repeat(9) { flow.louder() }
        assertEquals(5, a.level)
        flow.quieter()
        played()
        flow.pick("SUB"); flow.choose()
        assertEquals("0.4", answers("tone:center:left", audio)["level"])
        flow.louder()
        flow.play()
        assertEquals(listOf("play left 0.4", "play right 0.5"), speaker.did.filter { it.startsWith("play") })
        flow.home()
        flow.resume(audio); flow.resumeNow()
        assertEquals(1, a.level)
        flow.told(); flow.louder(); flow.louder()
        assertEquals(3, a.level)
        later(5_000)
        car.set(section = null); flow.update()
        flow.resumeNow()
        assertEquals("also after it stopped by itself", 1, a.level)
        flow.told(); flow.play()
        assertEquals("play right 0.1", speaker.did.last { it.startsWith("play") })
    }

    @Test fun `what is saved is the level at which it was played`() {
        atTones()
        played()
        flow.louder()
        flow.pick("FL"); flow.choose()
        assertEquals("0.1", answers("tone:center:left", audio)["level"])
    }

    @Test fun `it stops at once, however the page is left`() {
        val ways = listOf<Pair<String, () -> Unit>>(
            "leaving the app" to { flow.shown(false) },
            "HOME" to { flow.home() },
            "BACK" to { flow.back() },
            "SKIP" to { flow.skip() },
            "NEXT" to { flow.pick("FL"); flow.choose() },
            "the end of the recording" to { later(5_000); car.set(section = null); flow.update() },
            "no engine any more" to { later(5_000); car.state = null; flow.update() },
        )
        for ((what, way) in ways) {
            if (flow.place != Place.Loading) flow.home() else atHome()
            if (flow.place != Place.Home) flow.home()
            car.set(id = l); flow.shown(true); flow.update()
            flow.open(audio)
            if (flow.place is Place.FinishedRun) flow.allAgain()
            flow.beginSection()
            while ((flow.place as Place.AtStep).step !is Step.Sound) if (flow.canSkip) flow.skip() else flow.next()
            if (s.phase == Phase.TELLING) flow.told()
            flow.play()
            assertNotNull(what, speaker.sounds)
            way()
            assertNull(what, speaker.sounds)
            assertFalse(what, a.playing)
        }
    }

    @Test fun `an end that comes too late says nothing about the next one`() {
        atTones()
        flow.play()
        val old = speaker.end!!
        flow.skip()
        flow.play()
        speaker.sounds.let { now -> old(NoSound.TAKEN); speaker.sounds = now }
        assertTrue(a.playing)
        assertNull(a.problem)
    }

    @Test fun `what went wrong is said, and can still be answered`() {
        atTones()
        for (why in listOf(NoSound.REFUSED, NoSound.FAILED)) {
            speaker.answer = why
            flow.play()
            assertFalse(a.playing)
            assertEquals(why, a.problem)
            assertTrue("$why", Words.noSound(why).endsWith("."))
        }
        assertTrue(said.toString(), said.any { it.startsWith("tone:center:left SIGNAL tone: ") && "FAILED" in it })
        flow.pick("NOT_SURE"); flow.choose()
        assertEquals(mapOf("heard" to "NOT_SURE", "level" to "0.1", "sound" to "failed"), answers("tone:center:left", audio))
        speaker.answer = null
        assertNull("that was the other page's", a.problem)
        flow.play()
        speaker.end!!(NoSound.TAKEN)
        assertFalse(a.playing)
        assertEquals(NoSound.TAKEN, a.problem)
        flow.play()
        assertNull(a.problem)
        speaker.end!!(null)
        flow.pick("FR"); flow.choose()
        assertEquals(mapOf("heard" to "FR", "level" to "0.1"), answers("tone:center:right", audio))
    }

    @Test fun `nothing plays while nothing is recorded, or with the app away`() {
        atTones()
        flow.shown(false)
        flow.play()
        flow.shown(true)
        later(5_000)
        car.set(section = null); flow.update()
        flow.play()
        assertEquals(emptyList<String>(), speaker.did.filter { it.startsWith("play") })
    }

    @Test fun `no tone elsewhere`() {
        atHome()
        flow.play()
        inCurrentRun()
        flow.play()
        assertEquals(emptyList<String>(), speaker.did.filter { it.startsWith("play") })
    }

    private fun inCurrentRun() { flow.open(cur); flow.proceed(); onStep("snapshot") }

    // Radio

    @Test fun `FM and AM, with a note`() {
        atHome()
        inSection(radio)
        val ask = s.stage as Stage.Ask
        assertEquals("Open the unit's own radio, tune to a station you know, let it play for 30 seconds, then come back.", ask.text)
        assertEquals(listOf("CLEAR", "WEAK", "NOTHING"), ask.options.map { it.label })
        assertTrue(ask.note)
        flow.shown(false); later(40_000); flow.shown(true)
        flow.drafts["step"] = " 98.1, hiss "
        flow.answer("WEAK")
        assertEquals(mapOf("reception" to "WEAK", "note" to "98.1, hiss"), answers("radio:fm", radio))
        onStep("radio:am")
        flow.answer("CLEAR")
        assertEquals("the note was the other one's", mapOf("reception" to "CLEAR"), answers("radio:am", radio))
    }

    // What is shown and printed of it

    @Test fun `in plain words`() {
        assertEquals(
            listOf("You heard it: FL, SUB", "Level: 3 of 5"), Words.saved(mapOf("heard" to "FL SUB", "level" to "0.3")),
        )
        assertEquals(listOf("You heard it: NOT SURE", "Level: 1 of 5", "It could not be played"), Words.saved(mapOf("heard" to "NOT_SURE", "level" to "0.1", "sound" to "failed")))
        assertEquals(
            listOf("Amplifier: BOSE", "RCA outputs: FRONT, SUB", "Your note: x", "Subwoofer lead: SUB output", "Subwoofer with another source: NOT SURE", "Reception: WEAK"),
            Words.saved(linkedMapOf("amp" to "BOSE", "rca" to "FRONT SUB", "note" to "x", "sub_lead" to "SUB output", "sub_source" to "NOT_SURE", "reception" to "WEAK")),
        )
    }

    @Test fun `the report says it, step by step`() {
        atTones()
        played(); flow.pick("FL"); flow.pick("SUB"); flow.choose()
        val text = Report.text(progress, flow.snap.survey, DeviceFacts("b", "d", null, null, emptyList(), emptyList()), emptyList())
        val part = text.substringAfter("== Audio ==\n").substringBefore("\n==").lines()
        assertTrue(text, "  Amplifier: skipped" in part)
        assertEquals(listOf("  Center: left only: done", "    heard: FL SUB", "    level: 0.1"), part.dropWhile { "Center" !in it }.filter { it.isNotEmpty() })
    }
}
