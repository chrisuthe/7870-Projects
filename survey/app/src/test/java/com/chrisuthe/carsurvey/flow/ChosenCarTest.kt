package com.chrisuthe.carsurvey.flow

import com.chrisuthe.carsurvey.core.Answer
import com.chrisuthe.carsurvey.core.Outcome
import com.chrisuthe.carsurvey.core.Progress
import com.chrisuthe.carsurvey.core.Step
import com.chrisuthe.carsurvey.core.StopReason
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** The touch tests are only for the chosen car, and only at an id that is its own. */
class ChosenCarTest : TouchRig() {
    private val cts = "cts-bnr"
    private val other = Flow.OTHER_CAR

    /** In the current setting's run, past the tick if it is asked for. */
    private fun TouchRig.begin() {
        flow.open(cur); flow.proceed()
        pastRaw()
        settle()
    }

    private fun TouchRig.pastRaw() { if (flow.place is Place.Raw) flow.rawDone() }

    /** On MORE, from Home and back. */
    private fun TouchRig.choose(key: String) {
        if (flow.place != Place.Home) flow.home()
        assertEquals(Place.Home, flow.place)
        flow.more(); flow.changeCar(); flow.chooseCar(key)
        assertEquals(Place.More, flow.place)
        flow.back()
        assertEquals(Place.Home, flow.place)
    }

    private fun TouchRig.noTests(at: String) {
        val c = flow.count(cur)
        assertEquals(at, 0, c.tests); assertEquals(at, 0, c.testsDone); assertFalse(at, c.ended)
        assertEquals(at, emptyList<Step>(), t.testsOf(cur))
        assertTrue(at, flow.allOf(cur).none { it is Step.Touch })
        assertFalse(at, "test" in Words.progress(c))
    }

    /** To the end of the run, which comes without any page of the tests. */
    private fun TouchRig.endsWithoutTests(at: String) {
        noTests(at)
        skipSteps()
        assertEquals(at, Place.Finished(cur), flow.place)
        assertNull(at, t.page); assertNull(at, t.visit)
        t.begin(); t.send(); t.takeBack(); t.again(); t.skip()
        assertEquals(at, 0, car.sent.size); assertEquals(at, 0, car.confirmed.size)
        assertFalse(at, said.any { it.startsWith("touch:") || it.startsWith("tests") })
        noTests(at)
    }

    /** One rig for each car and id. */
    private fun each(what: (rig: Again, car: String?, id: Int) -> Unit) {
        for (key in listOf(null, other, cts)) for (id in listOf(l, h, 25, strange)) {
            val rig = Again()
            rig.tmp.create()
            try { what(rig, key, id) } finally { rig.tmp.delete() }
        }
    }

    @Test fun `every chosen car with every id`() = each { rig, key, id ->
        val at = "$key $id"
        rig.run {
            if (key == null) {
                atHome(id)
                store.ask { p, _ -> p!!.profileKey = null }.get()
                store.refresh()
            } else atHome(id, key)
            car.did.clear()
            begin()
            assertEquals("$at: nothing is asked", listOf("start run:current"), car.did)
            onStep("snapshot")
            val own = id == l || id == h
            if (key == cts && own) {
                assertFalse(at, flow.run!!.withoutTests)
                assertEquals(at, 6, flow.count(cur).tests)
                assertEquals(at, mapOf("id" to "$id", "withoutTests" to "false", "starts" to "$id:false"), answers("start"))
                skipSteps()
                assertEquals(at, TestPage.INTRO, t.page)
            } else {
                if (own) {
                    assertTrue(at, flow.run!!.withoutTests)
                    assertEquals(at, mapOf("id" to "$id", "withoutTests" to "true", "starts" to "$id:true", "otherCar" to "true"), answers("start"))
                }
                endsWithoutTests(at)
            }
        }
    }

    @Test fun `the truck, a CTS chosen, has none`() {
        atHome(strange, cts)
        begin()
        endsWithoutTests("truck")
        assertNull("it has no tests to be without", answers("start")["otherCar"])
    }

    @Test fun `a run that had no id yet is asked when the id comes`() {
        atHome(null, other)
        flow.open(cur); carryOn()
        id(l); settle()
        assertTrue(flow.run!!.withoutTests)
        assertEquals("true", answers("start")["otherCar"])
        endsWithoutTests("no id")
    }

    @Test fun `every later start of a run is asked too, at the same id`() {
        atHome(l, cts)
        begin()
        assertEquals(6, flow.count(cur).tests)
        flow.home()
        store.setProfile(other) // Not by a tap here: as a save that a kill cut off leaves it.
        noTests("before it is started again")
        flow.resume(cur); flow.resumeNow(); settle()
        assertTrue(flow.run!!.withoutTests)
        endsWithoutTests("resumed")
        assertEquals("$l:false $l:true", answers("start")["starts"])
    }

    @Test fun `a car that is changed between the start and RESUME ends the tests, and changing it back does not bring them`() {
        atHome(l, cts)
        begin()
        skipSteps()
        assertEquals(TestPage.INTRO, t.page)
        choose(other)
        noTests("changed")
        choose(cts)
        noTests("changed back")
        assertNull("nothing is left to do", flow.resumable())
        assertEquals("what there was is there", "$l:false", answers("start")["starts"])
        val next = another()
        assertEquals("after a kill too", 0, next.flow.count(cur).tests)
        flow.open(cur)
        assertEquals(Place.FinishedRun(cur), flow.place)
        flow.allAgain(); flow.proceed(); settle()
        assertFalse(flow.run!!.withoutTests)
        assertEquals("started again, it has them", 6, flow.count(cur).tests)
        assertNull(answers("start")["otherCar"])
        skipSteps()
        assertEquals(TestPage.INTRO, t.page)
    }

    @Test fun `with steps left, neither RESUME nor CONTINUE brings them back`() {
        atHome(l, cts)
        begin()
        choose(other); choose(cts)
        flow.resume(cur); flow.resumeNow(); settle()
        onStep("snapshot")
        assertTrue(flow.run!!.withoutTests)
        noTests("RESUME")
        flow.home()
        begin()
        assertTrue(flow.run!!.withoutTests)
        endsWithoutTests("CONTINUE")
    }

    @Test fun `with the car that is changed the run goes on without them`() {
        atHome(l, cts)
        begin()
        choose(other)
        flow.resume(cur); flow.resumeNow(); settle()
        onStep("snapshot")
        endsWithoutTests("RESUME")
    }

    @Test fun `what keeps them away for the car does not outlast a start at another id`() {
        atHome(l, other)
        begin()
        choose(cts)
        chosen(h)
        flow.resume(cur); flow.resumeNow()
        assertFalse("nobody asked for it", start().stayWithoutTests)
        flow.proceed()
        assertEquals("nor does it say so", false, (flow.place as Place.Again).withoutTests)
        flow.startAgain(); settle()
        assertFalse(flow.run!!.withoutTests)
        assertEquals(6, flow.count(cur).tests)
    }

    @Test fun `the wrong car at the start, and then CARRY ON, is both`() {
        atHome(null, other)
        flow.open(cur); carryOn()
        id(l); settle()
        choose(cts)
        chosen(h)
        flow.open(cur); flow.proceed()
        flow.startAgain(); settle()
        assertFalse(flow.run!!.withoutTests)
        flow.home()
        choose(other)
        chosen(l)
        flow.open(cur); flow.proceed(); flow.startAgain(); settle()
        assertTrue("again, with the other car", flow.run!!.withoutTests)
        noTests("again")
    }

    @Test fun `a tester who carried on without tests has none because the car was changed and changed back`() {
        for (early in listOf(true, false)) Again().run {
            tmp.create()
            try {
                atHome(null, if (early) other else cts)
                flow.open(cur); carryOn()
                id(l); settle()
                if (!early) choose(other)
                choose(cts)
                chosen(h)
                flow.resume(cur); flow.resumeNow()
                assertTrue("$early", start().stayWithoutTests)
                flow.proceed(); flow.startAgain(); settle()
                assertTrue("$early: as they said", flow.run!!.withoutTests)
                endsWithoutTests("$early")
            } finally {
                tmp.delete()
            }
        }
    }

    @Test fun `what is said of a run's start comes back as it was`() {
        for (asked in listOf(false, true)) for (other in listOf(false, true)) {
            val i = StartInfo.NONE.next(l, asked, again = false, otherCar = other)
            assertEquals(i, StartInfo.of(i.answers()))
            assertEquals("$asked $other", asked || other, i.withoutTests)
            assertEquals("$asked $other", asked, i.carriedOn)
            assertEquals("$asked $other: until it is started again", other, i.next(l, false, again = false, otherCar = false).withoutTests)
            assertFalse("$asked $other", i.next(l, false, again = true, otherCar = false).withoutTests)
        }
    }

    @Test fun `a car that the store has not taken yet counts`() {
        atHome(l, cts)
        slow = true
        choose(other)
        begin()
        assertTrue(flow.run!!.withoutTests)
        endsWithoutTests("slow")
    }

    @Test fun `it is marked before the car is saved, so that no kill leaves one without the other`() {
        atHome(l, cts)
        begin()
        flow.home()
        slow = true
        choose(other)
        while (queue.isNotEmpty()) {
            queue.removeFirst().run()
            if (progress.profileKey == other) assertEquals("true", answers("start")["otherCar"])
        }
        assertEquals(other, progress.profileKey)
    }

    @Test fun `what is saved of earlier tests stays`() {
        atTest()
        press(); finish(220, 225); allowUndo(); t.answer(Answer.YES)
        val before = answers(tests[0])
        val state = answers("tests")
        assertEquals("true", before["sent"])
        choose(other)
        flow.resume(cur); flow.resumeNow(); settle()
        assertEquals(Place.Finished(cur), flow.place)
        assertEquals(before, answers(tests[0])); assertEquals(state, answers("tests"))
        assertEquals(Outcome.DONE, progress.outcome(cur, tests[0]))
        noTests("after")
    }

    @Test fun `a kill in the watch, and another car before it is settled`() {
        atTest()
        press()
        val same = another()
        for (key in listOf(other, "", null)) {
            val next = another { it.profileKey = key }
            for (id in tests + "tests") {
                assertEquals("$key $id", same.progress.outcome(cur, id), next.progress.outcome(cur, id))
                assertEquals("$key $id", same.answers(id), next.answers(id))
            }
        }
        assertEquals("killed in the watch", same.answers("tests")["stopped"])
        assertEquals("stopped", same.answers(tests[1])["why"])
    }

    @Test fun `a kill in the watch after the car was changed in the same process`() {
        atTest()
        press()
        val same = another()
        choose(other)
        val next = another()
        for (id in tests + "tests") assertEquals(id, same.answers(id), next.answers(id))
        assertEquals("killed in the watch", next.answers("tests")["stopped"])
        assertEquals("true", next.answers(tests[0])["sent"])
        assertEquals(0, next.flow.count(cur).tests)
        assertFalse(next.flow.count(cur).ended)
    }

    @Test fun `what the engine says after the car was changed is saved as before`() {
        atTest()
        press()
        choose(other)
        finish(220, 215, StopReason.WRONG_WAY)
        assertEquals("WRONG_WAY", answers("tests")["stopped"])
        assertEquals("true", answers(tests[0])["sent"])
        assertEquals("stopped", answers(tests[1])["why"])
        noTests("after")
    }

    @Test fun `stopped stays stopped when the car is changed and the run is started again`() {
        atTest()
        press(); finish(220, 215, StopReason.WRONG_WAY)
        choose(other); choose(cts)
        assertEquals("WRONG_WAY", answers("tests")["stopped"])
        flow.open(cur)
        assertEquals(Place.FinishedRun(cur), flow.place)
        flow.allAgain(); flow.proceed(); settle()
        skipSteps()
        assertTrue(t.stopped(cur))
        assertEquals(1, car.sent.size)
    }

    @Test fun `the same car chosen again changes nothing`() {
        atHome(l, cts)
        begin()
        val start = answers("start")
        choose(cts)
        assertEquals(start, answers("start"))
        assertEquals(6, flow.count(cur).tests)
    }

    @Test fun `runs of other ids are only marked where they had tests`() {
        atHome(strange, cts)
        begin()
        choose(other)
        assertNull(answers("start")["otherCar"])
        assertEquals("$strange:false", answers("start")["starts"])
    }

    // ---- a progress that was not read from its own file ----

    private val rigs = ArrayList<Again>()

    @After fun deleteRigs() = rigs.forEach { it.tmp.delete() }

    /** The app after a kill, with the progress as [lay] leaves it. */
    private fun TouchRig.damaged(lay: (File) -> Unit = { it.writeText("damaged") }): Again = Again().also { rig ->
        rigs += rig
        rig.tmp.create()
        tmp.root.copyRecursively(rig.tmp.root, overwrite = true)
        lay(File(rig.tmp.root, "progress"))
        rig.now = now + 60_000
        rig.store.load()
        rig.car.set(id = l, section = null)
        rig.flow.isHeadUnit = true
        rig.flow.shown(true)
        rig.flow.update()
        rig.settle()
    }

    @Test fun `an older copy holds an older choice, the car is asked again, and the run goes by the answer`() {
        for (choice in listOf(cts, other)) Again().run {
            rigs += this
            tmp.create()
            atHome(l, cts)
            begin()
            flow.home()
            store.setProfile(other) // The last choice, which is in the file that is damaged and in no other.
            assertEquals("the copy before it", cts, Progress(File(tmp.root, "progress.bak")).profileKey)
            damaged().run {
                assertEquals(Place.WhichCar, flow.place)
                assertTrue(flow.carDamaged)
                assertEquals("The saved answers were damaged, so please say again which car this is.", Words.CAR_LOST)
                assertNull(progress.profileKey)
                assertEquals("nothing of the tests before the answer", emptyList<Step>(), t.testsOf(cur))
                flow.chooseCar(choice)
                assertFalse(flow.carDamaged)
                assertEquals(Place.Details, flow.place)
                flow.skipDetails()
                assertEquals(Place.Home, flow.place)
                assertEquals(choice, progress.profileKey)
                flow.resume(cur); flow.resumeNow(); settle()
                if (choice == cts) {
                    assertFalse(flow.run!!.withoutTests)
                    assertEquals(6, flow.count(cur).tests)
                } else {
                    assertTrue(flow.run!!.withoutTests)
                    endsWithoutTests(choice)
                }
            }
        }
    }

    @Test fun `a kill before the answer does not forget the question`() {
        atHome(l, cts)
        begin()
        flow.home()
        store.addRun("x") // So that the copy has the run.
        val first = damaged()
        assertEquals(Place.WhichCar, first.flow.place)
        val second = first.damaged { }
        assertEquals(Place.WhichCar, second.flow.place)
        assertTrue(second.flow.carDamaged)
        second.store.setLast(cur) // Something is saved, and then it is killed again.
        second.store.addRun("y")
        val third = second.damaged { }
        assertEquals(Place.WhichCar, third.flow.place)
        assertTrue(third.flow.carDamaged)
        third.flow.chooseCar(cts)
        val last = third.damaged { }
        assertEquals(Place.Home, last.flow.place)
        assertFalse(last.flow.carDamaged)
        assertEquals(6, last.flow.count(cur).tests)
    }

    @Test fun `a choice that the store has not taken yet is an answer`() {
        atHome(l, cts)
        damaged().run {
            slow = true
            flow.chooseCar(cts)
            assertFalse(flow.carDamaged)
            assertNull(progress.profileKey)
        }
    }

    @Test fun `there is no way past the question`() {
        atHome(l, cts)
        begin()
        flow.home()
        damaged().run {
            assertTrue(flow.back())
            assertEquals(Place.Welcome, flow.place)
            flow.welcomed()
            assertEquals(Place.WhichCar, flow.place)
            assertTrue(flow.carDamaged)
            flow.update()
            assertEquals(Place.WhichCar, flow.place)
            assertNull(progress.profileKey)
            assertTrue("a run has none without an answer", flow.allOf(cur).none { it is Step.Touch })
        }
    }

    @Test fun `with nothing that can be read it is asked too, and with nothing at all it is the first time`() {
        atHome(l, cts)
        damaged { it.writeText("x"); File(it.path + ".bak").writeText("x") }.run {
            assertEquals(Place.WhichCar, flow.place)
            assertTrue(flow.carDamaged)
        }
        damaged { it.delete(); File(it.path + ".bak").delete() }.run {
            assertEquals(Place.Welcome, flow.place)
            assertFalse(flow.carDamaged)
        }
    }

    @Test fun `a progress that was read from its own file asks nothing`() {
        atHome(l, cts)
        begin()
        damaged { }.run {
            assertEquals(Place.Home, flow.place)
            assertFalse(flow.carDamaged)
            assertEquals(cts, progress.profileKey)
        }
    }

    @Test fun `what a kill in a watch left is settled before the car is asked`() {
        atTest()
        press()
        damaged { it.copyTo(File(it.path + ".bak"), overwrite = true); it.writeText("x") }.run {
            assertEquals(Place.WhichCar, flow.place)
            assertEquals("killed in the watch", answers("tests")["stopped"])
            flow.chooseCar(cts)
            assertTrue(t.stopped(cur))
        }
    }
}
