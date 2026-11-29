package com.chrisuthe.carsurvey

import com.chrisuthe.carsurvey.Keeper.Stage
import com.chrisuthe.carsurvey.ServicePolicy.EngineView
import com.chrisuthe.carsurvey.StartOutcome.CANCELLED
import com.chrisuthe.carsurvey.StartOutcome.NO_ENGINE
import com.chrisuthe.carsurvey.StartOutcome.STARTED
import com.chrisuthe.carsurvey.StartOutcome.STARTED_WITHOUT_SERVICE
import com.chrisuthe.carsurvey.core.SectionId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ServicePolicyTest {
    private val a = SectionId("run:a")
    private val b = SectionId("run:b")

    private var now = 1_000_000L
    private var view = EngineView(Stage.NONE)
    private var refuse = false
    private val did = ArrayList<String>()
    private val outcomes = ArrayList<StartOutcome>()
    private var wakeIn: Long? = null
    private var nextId = 1
    private var running: Int? = null

    /** What a test sets up is not what it looks at. */
    private val out = object : ServicePolicy.Actions {
        override fun engine() = view
        override fun askEngine() { did += "ask"; if (view.stage == Stage.NONE) view = EngineView(Stage.BUILDING) }
        override fun startService(): Boolean { did += "start"; return !refuse }
        override fun foreground() { did += "foreground" }
        override fun stopSelf(startId: Int) { did += "stop"; assertEquals(running, startId) }
        override fun begin(section: SectionId): Boolean { did += "begin ${section.value}"; return true }
        override fun end() { did += "end" }
        override fun release() { did += "release"; view = EngineView(Stage.CLOSING) }
        override fun wakeIn(ms: Long?) { wakeIn = ms }
    }
    private val policy = ServicePolicy(out) { now }

    private fun did(vararg what: String) {
        assertEquals(what.toList(), did)
        did.clear()
    }

    private fun count(what: String) = did.count { it == what }

    /** Android delivers a start. */
    private fun arrives() { running = nextId++; policy.onStartCommand(running!!) }
    private fun destroyed() { running = null; policy.onServiceDestroyed() }
    private fun answer(engine: EngineView = view.copy(stage = Stage.LIVE)) { view = engine; policy.onAnswer() }
    private fun state(section: SectionId? = null, open: Boolean = false, touching: Boolean = false) {
        view = EngineView(Stage.LIVE, section, open, touching)
        policy.onChange()
    }
    private fun later(ms: Long) { now += ms; policy.onWake() }
    private fun start(s: SectionId = a) = policy.startSection(s) { outcomes += it }

    /** The app is open, its engine is made. */
    private fun opened() {
        policy.onActivityStarted()
        view = EngineView(Stage.BUILDING)
        policy.onAsk()
        answer(EngineView(Stage.LIVE))
        did.clear()
    }

    /** A section runs, with the service. */
    private fun recording(s: SectionId = a) {
        opened()
        start(s)
        state(s)
        arrives()
        answer()
        outcomes.clear()
        did.clear()
    }

    // The usual way

    @Test fun `a section from start to end`() {
        opened()
        start()
        did("start", "begin run:a")
        assertEquals(listOf(STARTED), outcomes)
        arrives()
        did("foreground", "ask")
        state(a)
        answer()
        later(3_600_000)
        did()
        policy.endSection()
        did("end")
        state(null)
        did("stop")
        destroyed()
        did()
    }

    // The app on the screen keeps its engine

    /** Records [s] on the engine that there is, until the service is gone. */
    private fun aSection(s: SectionId) {
        start(s)
        assertEquals(listOf("start", "begin ${s.value}"), did)
        state(s)
        arrives()
        answer()
        later(60_000)
        policy.endSection()
        state(null)
        destroyed()
        assertEquals(listOf("start", "begin ${s.value}", "foreground", "ask", "end", "stop"), did)
        did.clear()
    }

    @Test fun `with the app on the screen, sections follow each other on one engine`() {
        opened()
        aSection(a)
        later(3_600_000)
        did()
        aSection(b)
        later(3_600_000)
        did()
    }

    @Test fun `left after that, it is released 60 s later, not before`() {
        opened()
        aSection(a)
        policy.onActivityStopped()
        assertEquals(60_000L, wakeIn)
        later(59_999)
        did()
        later(1)
        did("release")
    }

    @Test fun `with the app not on the screen, the end of the service releases it at once`() {
        recording()
        policy.onActivityStopped()
        later(1_000)
        policy.endSection()
        state(null)
        later(ServicePolicy.EXPECT_MS)
        did.clear()
        destroyed()
        did("release")
    }

    @Test fun `on the screen, nothing that ends with the service releases it, also later`() {
        for (s in listOf(EngineView(Stage.LIVE, open = true), EngineView(Stage.LIVE, touching = true))) {
            recording()
            view = s
            refuse = true
            destroyed()
            state(null)
            later(3_600_000)
            assertEquals(0, count("release"))
            policy.onActivityStopped()
            later(59_999)
            assertEquals(0, count("release"))
            refuse = false
            did.clear()
        }
    }

    @Test fun `on the screen, a service that goes while the engine is built does not release it`() {
        policy.onActivityStarted()
        arrives()
        destroyed()
        answer(EngineView(Stage.LIVE))
        later(3_600_000)
        assertEquals(0, count("release"))
    }

    @Test fun `the service follows a section that ended by itself`() {
        recording()
        later(60_000)
        state(null)
        did("stop")
    }

    @Test fun `without an engine a section waits for it`() {
        start()
        did("start", "ask")
        assertEquals(0, outcomes.size)
        arrives()
        answer(EngineView(Stage.LIVE))
        assertTrue("begin run:a" in did)
        assertEquals(listOf(STARTED), outcomes)
        answer()
        assertEquals(0, count("stop"))
    }

    // I1: an open press keeps its engine

    @Test fun `destroyed with a press open and idle, the engine is kept and the service asked back`() {
        recording()
        state(null, open = true)
        destroyed()
        did("start")
        later(3_600_000) // Lost on its way.
        assertEquals(0, count("release"))
        assertTrue(count("start") >= 1)
        did.clear()
        arrives()
        answer()
        did("foreground", "ask")
        policy.onActivityStopped()
        state(null)
        did("stop")
        destroyed()
        did("release")
    }

    @Test fun `a refusal to bring it back changes nothing`() {
        recording()
        state(null, open = true)
        refuse = true
        destroyed()
        did("start")
        policy.onActivityStopped()
        later(3_600_000)
        policy.onChange()
        assertEquals(setOf("start"), did.toSet())
        did.clear()
        state(null)
        did("release")
    }

    @Test fun `destroyed while a touch is watched, the engine is kept until it is over`() {
        recording()
        later(ServicePolicy.EXPECT_MS)
        policy.onActivityStopped()
        state(null, touching = true)
        refuse = true
        destroyed()
        assertEquals(0, count("release"))
        state(null, open = true, touching = true)
        state(null, open = true)
        assertEquals(0, count("release"))
        did.clear()
        state(null)
        did("release")
    }

    @Test fun `destroyed in a section, the section goes on and the service is asked back`() {
        recording()
        destroyed()
        did("start")
        arrives()
        answer()
        assertEquals(0, count("release"))
        assertEquals(0, count("stop"))
        assertEquals(0, count("end"))
    }

    @Test fun `an open press found when the engine was made has the service, though nobody started it`() {
        policy.onActivityStarted()
        policy.onAsk()
        answer(EngineView(Stage.LIVE, open = true))
        did("start")
        arrives()
        answer()
        policy.onActivityStopped()
        later(3_600_000)
        did("foreground", "ask")
    }

    @Test fun `after a restart nothing stops before the engine is known, then at once if nothing is open`() {
        arrives()
        did("foreground", "ask")
        later(3_600_000)
        did()
        answer(EngineView(Stage.LIVE))
        did("stop")
        destroyed()
        did("release")
    }

    @Test fun `after a restart an open press is waited for`() {
        arrives()
        answer(EngineView(Stage.LIVE, open = true))
        later(3_600_000)
        did("foreground", "ask")
        state(null, touching = false)
        did("stop")
    }

    @Test fun `after a restart without a head unit it stops`() {
        arrives()
        answer(EngineView(Stage.NONE))
        did("foreground", "ask", "stop")
        destroyed()
        did()
    }

    // M1 and M2: a running section is not ended by a flag

    @Test fun `a section that runs is never ended by the 10 s, even if nobody said that it had begun`() {
        opened()
        start()
        arrives()
        answer()
        did.clear()
        view = EngineView(Stage.LIVE, a) // seen by nobody yet
        later(ServicePolicy.EXPECT_MS)
        later(3_600_000)
        did()
    }

    @Test fun `a section that came after a long wait is not ended by the 10 s`() {
        view = EngineView(Stage.CLOSING)
        start()
        arrives()
        later(3_600_000)
        assertEquals(0, count("stop"))
        answer(EngineView(Stage.LIVE))
        assertEquals(listOf(STARTED), outcomes)
        later(ServicePolicy.EXPECT_MS - 1)
        assertEquals(0, count("stop"))
        state(a)
        answer()
        later(3_600_000)
        assertEquals(0, count("stop"))
    }

    @Test fun `a section that never came stops the service, after 10 s`() {
        opened()
        start()
        arrives()
        answer()
        did.clear()
        assertEquals(ServicePolicy.EXPECT_MS, wakeIn)
        later(ServicePolicy.EXPECT_MS - 1)
        did()
        later(1)
        did("stop")
    }

    @Test fun `an old state seen after a new start stops nothing`() {
        recording(a)
        later(60_000)
        view = EngineView(Stage.LIVE, null) // a ended by itself, the news still on the way
        start(b)
        policy.onChange()
        policy.onChange()
        assertEquals(0, count("stop"))
        assertEquals(0, count("release"))
        state(b)
        later(3_600_000)
        assertEquals(0, count("stop"))
    }

    @Test fun `ended and started again in the same moment, the second one stays`() {
        for (second in listOf(a, b)) {
            recording(a)
            policy.endSection()
            start(second) // the state still says a
            policy.onChange()
            state(null)
            assertEquals(0, count("stop"))
            arrives()
            answer()
            state(second)
            later(3_600_000)
            assertEquals(0, count("stop"))
            assertEquals(0, count("release"))
            policy.endSection()
            state(null)
            destroyed()
            did.clear()
        }
    }

    @Test fun `stop is asked by ending the section, and waits until it has ended`() {
        recording()
        policy.endSection()
        later(3_600_000)
        did("end")
        state(null)
        did("stop")
    }

    @Test fun `a start while the old service is being destroyed keeps the engine`() {
        recording()
        later(60_000)
        state(null)
        did("stop")
        start(b)
        destroyed()
        assertEquals(0, count("release"))
        arrives()
        answer()
        state(b)
        later(3_600_000)
        assertEquals(0, count("release"))
        assertEquals(1, count("begin run:b"))
    }

    @Test fun `a start that got lost does not keep the engine for ever`() {
        opened()
        start()
        policy.endSection()
        did.clear()
        policy.onActivityStopped()
        later(ServicePolicy.COMING_MS - 1)
        did()
        later(ServicePolicy.HIDDEN_MS)
        did("release")
    }

    // M3: what became of it

    @Test fun `a refused service is told, and the section recorded all the same`() {
        opened()
        refuse = true
        start()
        assertEquals(listOf(STARTED_WITHOUT_SERVICE), outcomes)
        assertEquals(1, count("begin run:a"))
        state(a)
        later(3_600_000)
        assertEquals(0, count("release"))
        refuse = false
        policy.onChange() // and is asked for again
        assertEquals("start", did.last())
    }

    @Test fun `a refusal while there is a service is none`() {
        recording(a)
        refuse = true
        start(b)
        assertEquals(listOf(STARTED), outcomes)
    }

    @Test fun `no engine is told, and the service stops`() {
        start()
        arrives()
        answer(EngineView(Stage.NONE))
        assertEquals(0, outcomes.size) // another answer is still to come
        answer(EngineView(Stage.NONE))
        assertEquals(listOf(NO_ENGINE), outcomes)
        assertEquals("stop", did.last())
        assertEquals(0, did.count { it.startsWith("begin") })
    }

    @Test fun `every start has exactly one outcome`() {
        repeat(3) { start() }
        policy.cancelStart()
        policy.cancelStart()
        repeat(3) { answer(EngineView(Stage.LIVE)) }
        assertEquals(listOf(CANCELLED, CANCELLED, CANCELLED), outcomes)
        start()
        assertEquals(STARTED, outcomes.last())
        policy.cancelStart()
        policy.endSection()
        assertEquals(4, outcomes.size)
    }

    @Test fun `an outcome may call back in`() {
        opened()
        policy.startSection(a) { outcomes += it; policy.endSection() }
        assertEquals(listOf(STARTED), outcomes)
        assertEquals("end", did.filter { it != "stop" }.last())
    }

    // Told when it is begun: what the service is then

    @Test fun `stopped from outside while the engine is made, the tester is told that there is no service`() {
        start()
        arrives()
        destroyed()
        answer(EngineView(Stage.LIVE))
        answer()
        assertEquals(listOf(STARTED_WITHOUT_SERVICE), outcomes)
        assertEquals(1, count("begin run:a"))
    }

    @Test fun `a start on its way counts as a service`() {
        start()
        answer(EngineView(Stage.LIVE))
        assertEquals(listOf(STARTED), outcomes)
    }

    @Test fun `one that came although the start was refused counts too`() {
        refuse = true
        start()
        arrives() // Asked for by somebody else before.
        answer(EngineView(Stage.LIVE))
        assertEquals(listOf(STARTED), outcomes)
    }

    @Test fun `a start that got lost on its way does not`() {
        start()
        later(ServicePolicy.COMING_MS)
        answer(EngineView(Stage.LIVE))
        assertEquals(listOf(STARTED_WITHOUT_SERVICE), outcomes)
    }

    @Test fun `waiting, destroyed while building, built - one begin, then one service start once the state shows it`() {
        start()
        arrives()
        view = EngineView(Stage.BUILDING)
        destroyed()
        answer(EngineView(Stage.LIVE))
        answer()
        did("start", "ask", "foreground", "ask", "begin run:a")
        state(a)
        did("start")
        state(a)
        policy.onChange()
        did()
    }

    // M4: a start that waits can be withdrawn

    @Test fun `a withdrawn start never records, and its service stops`() {
        for (withdraw in listOf<ServicePolicy.() -> Unit>({ cancelStart() }, { endSection() })) {
            did.clear(); outcomes.clear()
            view = EngineView(Stage.CLOSING)
            start()
            arrives()
            policy.withdraw()
            assertEquals(listOf(CANCELLED), outcomes)
            answer(EngineView(Stage.LIVE))
            answer()
            later(3_600_000)
            assertEquals(0, did.count { it.startsWith("begin") })
            assertTrue("stop" in did)
            destroyed()
        }
    }

    @Test fun `a newer start takes the place of one that waits`() {
        view = EngineView(Stage.CLOSING)
        start(a)
        start(b)
        assertEquals(listOf(CANCELLED), outcomes)
        answer(EngineView(Stage.LIVE))
        answer()
        assertEquals(listOf(CANCELLED, STARTED), outcomes)
        assertEquals(listOf("begin run:b"), did.filter { it.startsWith("begin") })
    }

    @Test fun `cancelStart does nothing to a section that runs`() {
        recording()
        policy.cancelStart()
        later(3_600_000)
        did()
        assertEquals(0, outcomes.size)
    }

    // M5: release while the engine is being built

    @Test fun `a release asked for while it is built happens once it is built`() {
        arrives()
        view = EngineView(Stage.BUILDING)
        destroyed() // from the settings
        policy.onChange()
        assertEquals(0, count("release"))
        answer(EngineView(Stage.LIVE))
        assertEquals(1, count("release"))
        assertEquals(0, count("stop"))
    }

    @Test fun `but not if a press is open then`() {
        arrives()
        destroyed()
        answer(EngineView(Stage.LIVE, open = true))
        assertEquals(0, count("release"))
        assertEquals("start", did.last())
    }

    @Test fun `nor if it is wanted again by then`() {
        for (again in listOf<() -> Unit>(
            { policy.onActivityStarted() }, { start() }, { policy.onAsk() }, { arrives() },
        )) {
            arrives()
            view = EngineView(Stage.BUILDING)
            destroyed()
            did.clear()
            again()
            answer(EngineView(Stage.LIVE))
            policy.onChange()
            assertEquals(0, count("release"))
            // Back to the beginning.
            repeat(3) { policy.onAnswer() }
            view = EngineView(Stage.NONE)
            policy.endSection()
            destroyed()
            policy.onActivityStopped()
        }
    }

    @Test fun `built by somebody who waits for it himself, it is released when he has it`() {
        arrives()
        answer(EngineView(Stage.BUILDING))
        destroyed()
        assertEquals(0, count("release"))
        state(null)
        assertEquals(1, count("release"))
    }

    // I4: 60 s after the app was left

    @Test fun `60 s after the last activity stopped, the engine is released`() {
        opened()
        policy.onActivityStarted()
        policy.onActivityStopped()
        assertNull(wakeIn)
        policy.onActivityStopped()
        assertEquals(60_000L, wakeIn)
        later(59_999)
        did()
        later(1)
        did("release")
        later(60_000)
        did()
    }

    @Test fun `coming back starts the 60 s again, and opening asks again`() {
        opened()
        policy.onActivityStopped()
        later(59_000)
        policy.onActivityStarted()
        later(3_600_000)
        did()
        policy.onActivityStopped()
        later(59_999)
        did()
        later(1)
        did("release")
        view = EngineView(Stage.NONE)
        policy.onActivityStarted()
        policy.onAsk()
        answer(EngineView(Stage.LIVE))
        later(3_600_000)
        did()
    }

    @Test fun `not while a section is active, a press open, a touch watched or a service there`() {
        val states = listOf(
            EngineView(Stage.LIVE, a), EngineView(Stage.LIVE, open = true), EngineView(Stage.LIVE, touching = true),
        )
        opened()
        policy.onActivityStopped()
        refuse = true
        for (s in states) {
            view = s
            later(3_600_000)
            assertEquals(0, count("release"))
        }
        refuse = false
        state(null, open = true)
        arrives()
        answer()
        later(3_600_000)
        assertEquals(0, count("release"))
        state(null)
        assertEquals("stop", did.last())
        destroyed()
        assertEquals("release", did.last())
        assertEquals(1, count("release"))
    }

    @Test fun `an engine made without any activity goes too`() {
        policy.onAsk()
        answer(EngineView(Stage.LIVE))
        later(60_000)
        did("release")
    }

    @Test fun `nothing is released that is not there`() {
        policy.onActivityStarted()
        policy.onActivityStopped()
        for (stage in listOf(Stage.NONE, Stage.BUILDING, Stage.CLOSING)) {
            view = EngineView(stage)
            later(3_600_000)
        }
        did()
    }
}
