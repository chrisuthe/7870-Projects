package com.chrisuthe.carsurvey.flow

import com.chrisuthe.carsurvey.core.Confirm
import com.chrisuthe.carsurvey.core.Profiles
import com.chrisuthe.carsurvey.core.Progress
import com.chrisuthe.carsurvey.core.Step
import com.chrisuthe.carsurvey.core.StopReason
import com.chrisuthe.carsurvey.core.TouchEvent
import com.chrisuthe.carsurvey.core.TouchTest
import com.chrisuthe.carsurvey.core.TouchWatch
import org.junit.After
import org.junit.Assert.assertEquals
import java.io.File

/** A [FlowRig] at the touch tests. What the engine would say is said by hand. */
abstract class TouchRig : FlowRig() {
    private val others = ArrayList<Again>()

    @After fun deleteOthers() = others.forEach { it.tmp.delete() }

    internal val t get() = flow.tests
    internal val tests = Profiles.ALL.first().touches.map { "touch:${it.key}" }
    internal val test: TouchTest get() = step(tests[0])
    internal fun step(id: String): TouchTest = Profiles.ALL.first().touches.first { it.key == id.substringAfter(':') }

    /** The number of the last tap. */
    internal val no get() = car.sent.last().second.no
    internal fun text() = t.text().joinToString("\n") { it.text }

    /** Up to the touch tests, which is also the end if there are none. */
    internal fun skipSteps() {
        var n = 0
        while ((flow.place as? Place.AtStep)?.step.let { it != null && it !is Step.Touch }) {
            check(n++ < 100)
            if (flow.canSkip) flow.skip() else flow.next()
        }
    }

    internal fun atTests() {
        inCurrent()
        skipSteps()
        settle()
    }

    /** On the page of the first test, with everything confirmed. */
    internal fun atTest() {
        atTests()
        t.begin()
        confirmed()
        assertEquals(TestPage.TEST, t.page)
    }

    internal fun confirmed() {
        assertEquals(TestPage.CONFIRM, t.page)
        Confirm.entries.forEach { t.tick(it) }
        t.confirm()
    }

    internal fun resume() {
        flow.resume(cur); flow.resumeNow()
        settle()
    }

    internal fun said(e: TouchEvent) = flow.update(listOf(News.Touch(e, now)))
    internal fun accepted(id: String = tests[0], undo: Boolean = false) = said(TouchEvent.Accepted(step(id), undo, no))

    /** A tap on SEND that is accepted. It is 2 s since anything. */
    internal fun press(id: String = tests[0]) {
        later(2_000)
        val before = car.sent.size
        t.send()
        assertEquals("it was asked for", before + 1, car.sent.size)
        accepted(if (':' in id) id else "touch:$id")
    }

    internal fun result(before: Int?, after: Int?, stop: StopReason? = null) =
        TouchWatch.Result(before, after, before != null && after != null && before != after, stop, true)

    internal fun finish(
        before: Int?, after: Int?, stop: StopReason? = null, cut: Boolean = false, undo: Boolean = false, test: String = tests[0],
        failed: Boolean = false,
    ) {
        now += 5_000
        said(TouchEvent.Finished(step(test), undo, result(before, after, stop), cut, failed, no))
    }

    internal fun allowUndo(id: String? = tests[0]) {
        car.state = car.state!!.copy(undoAllowed = id?.let { step(it) })
    }

    internal fun disconnect() {
        car.set(id = null, connected = false)
        flow.update(listOf(News.Break(now)))
    }

    internal fun reconnect() {
        car.set(id = l)
        flow.update(listOf(News.Break(now)))
        settle()
    }

    /** The app as it is after a kill: what is on the disk, and nothing else. */
    internal fun another(change: (Progress) -> Unit = {}): Again {
        val rig = Again()
        others += rig
        rig.disk(this, change)
        return rig
    }

    internal fun onStepOf(rig: TouchRig, id: String) = assertEquals(id, (rig.flow.place as Place.AtStep).step.id)

    /** Not a test class of its own: it reads what another one saved. */
    internal class Again : TouchRig() {
        fun disk(before: TouchRig, change: (Progress) -> Unit, open: Boolean = true) {
            tmp.create()
            before.tmp.root.copyRecursively(tmp.root, overwrite = true)
            change(Progress(File(tmp.root, "progress")))
            now = before.now + 60_000
            store.load()
            car.set(id = l, section = null)
            while (slow && !store.snapshot.loaded) queue.removeFirst().run()
            if (open) flow.isHeadUnit = true
            flow.shown(true)
            flow.update()
            settle()
        }
    }

    /** As if it had never been marked. */
    internal fun Progress.forget(step: String) {
        val entries = Progress::class.java.getDeclaredField("entries").apply { isAccessible = true }.get(this) as MutableMap<*, *>
        entries.keys.removeAll { (it as Pair<*, *>).second == step }
        rawIncluded = rawIncluded // Which saves it.
    }
}
