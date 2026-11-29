package com.chrisuthe.carsurvey

import com.chrisuthe.carsurvey.core.SectionId

/** What became of a startSection. */
enum class StartOutcome {
    STARTED,

    /** It is recorded, but Android refused the service: the process may be killed and not come back. */
    STARTED_WITHOUT_SERVICE,

    /** There is no head unit, or the engine could not be made. */
    NO_ENGINE,

    /** It was withdrawn before there was an engine for it. Nothing was recorded. */
    CANCELLED,
}

/**
 * Every decision about the service and about how long the engine is kept. Events come in on one thread, and
 * [out] is told what to do. What the engine says is read first at each event, and goes before everything that
 * is remembered here: while it has a section, an open press or a watched touch, the service is not stopped
 * (and is asked for if there is none), and the engine is not released.
 */
internal class ServicePolicy(private val out: Actions, private val nowMs: () -> Long) {
    data class EngineView(
        val stage: Keeper.Stage,
        val section: SectionId? = null,
        val open: Boolean = false,
        val touching: Boolean = false,
    )

    interface Actions {
        fun engine(): EngineView

        /** Has the engine made. Answered by [onAnswer], whatever became of it. */
        fun askEngine()

        /** False if Android refuses. Otherwise [onStartCommand] follows, unless the service is stopped first. */
        fun startService(): Boolean
        fun foreground()
        fun stopSelf(startId: Int)

        /** False if there is no engine that takes it. */
        fun begin(section: SectionId): Boolean
        fun end()
        fun release()

        /** Calls [onWake] then, instead of when it was asked before; null is never. */
        fun wakeIn(ms: Long?)
    }

    private class Waiting(val section: SectionId, val withService: Boolean, val onOutcome: (StartOutcome) -> Unit)

    private var waiting: Waiting? = null

    /** A section was given to the engine, and may not be in its state yet. */
    private var expectUntilMs = Long.MIN_VALUE

    /** How many times the engine was asked for and did not come yet. */
    private var asks = 0

    /** The last start id of the service that there is. */
    private var service: Int? = null

    /** How many starts were accepted and have not arrived; an accepted one can also get lost. */
    private var coming = 0
    private var comingUntilMs = 0L

    /** The service is gone and so is the app: the engine goes as soon as nothing else needs it. */
    private var releaseWanted = false
    private var visible = 0
    private var hiddenSinceMs = nowMs()
    private val outcomes = ArrayDeque<() -> Unit>()

    /** Records [section] as soon as there is an engine. Takes the place of one that still waits. */
    fun startSection(section: SectionId, onOutcome: (StartOutcome) -> Unit) = event {
        withdraw()
        releaseWanted = false
        val accepted = start()
        waiting = Waiting(section, accepted || service != null, onOutcome)
        if (out.engine().stage != Keeper.Stage.LIVE) ask()
    }

    /** Withdraws a startSection that still waits. Does nothing to a section that runs. */
    fun cancelStart() = event { withdraw() }

    /** Ends the section that runs, and withdraws one that waits. */
    fun endSection() = event {
        withdraw()
        expectUntilMs = Long.MIN_VALUE
        out.end()
    }

    /** The service alone: whoever asks starts the section. */
    fun startService() = event {
        releaseWanted = false
        start()
        expect()
    }

    fun onStartCommand(startId: Int) = event {
        out.foreground() // Each start wants its own.
        if (coming > 0) coming--
        service = startId
        releaseWanted = false
        ask() // Also after a restart: there may be something to release.
    }

    fun onServiceDestroyed() = event {
        service = null
        releaseWanted = visible == 0 // On the screen the next section uses it.
    }

    /** Somebody else asked for the engine; [onAnswer] follows. */
    fun onAsk() = event {
        asks++
        releaseWanted = false
    }

    fun onAnswer() = event { asks-- }

    /** Something about the engine changed. */
    fun onChange() = event {}

    fun onActivityStarted() = event {
        visible++
        releaseWanted = false
    }

    fun onActivityStopped() = event {
        visible--
        hiddenSinceMs = nowMs()
    }

    fun onWake() = event {}

    private inline fun event(what: () -> Unit) {
        what()
        evaluate()
        while (true) (outcomes.removeFirstOrNull() ?: break)() // Last: they may call this again.
    }

    private fun evaluate() {
        val e = out.engine()
        val now = nowMs()
        if (now >= comingUntilMs) coming = 0
        begin(e)

        val busy = e.section != null || e.open || e.touching
        val needed = busy || waiting != null || asks > 0 || now < expectUntilMs
        val s = service
        if (s != null) {
            if (!needed) out.stopSelf(s)
        } else if (coming == 0) {
            if (busy) start() else if (!needed) letGo(e, now)
        }
        out.wakeIn(nextWake(e, now)?.let { it - now })
    }

    private fun begin(e: EngineView) {
        val w = waiting ?: return
        if (e.stage == Keeper.Stage.LIVE && out.begin(w.section)) {
            expect()
            waiting = null
            report(w, if (w.withService) StartOutcome.STARTED else StartOutcome.STARTED_WITHOUT_SERVICE)
        } else if (asks == 0) {
            waiting = null
            report(w, StartOutcome.NO_ENGINE)
        }
    }

    private fun letGo(e: EngineView, now: Long) {
        when (e.stage) {
            Keeper.Stage.BUILDING -> Unit // Once it is made, if that is still wanted then.
            Keeper.Stage.NONE, Keeper.Stage.CLOSING -> releaseWanted = false
            Keeper.Stage.LIVE -> if (releaseWanted || (visible == 0 && now - hiddenSinceMs >= HIDDEN_MS)) {
                releaseWanted = false
                out.release()
            }
        }
    }

    private fun nextWake(e: EngineView, now: Long): Long? = listOfNotNull(
        expectUntilMs,
        comingUntilMs.takeIf { coming > 0 },
        (hiddenSinceMs + HIDDEN_MS).takeIf { visible == 0 && e.stage != Keeper.Stage.NONE },
    ).filter { it > now }.minOrNull()

    private fun ask() {
        asks++
        out.askEngine()
    }

    private fun start(): Boolean {
        if (!out.startService()) return false
        coming++
        comingUntilMs = nowMs() + COMING_MS
        return true
    }

    private fun expect() {
        expectUntilMs = nowMs() + EXPECT_MS
    }

    private fun withdraw() {
        val w = waiting ?: return
        waiting = null
        report(w, StartOutcome.CANCELLED)
    }

    private fun report(w: Waiting, outcome: StartOutcome) {
        outcomes.addLast { w.onOutcome(outcome) }
    }

    companion object {
        /** A service whose section did not come in this time may stop. It decides nothing once there is a section. */
        const val EXPECT_MS = 10_000L
        const val COMING_MS = 10_000L

        /** The engine goes that long after the app was last seen: ordinary driving has no registrations. */
        const val HIDDEN_MS = 60_000L
    }
}
