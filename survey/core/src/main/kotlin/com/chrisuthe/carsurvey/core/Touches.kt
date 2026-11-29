package com.chrisuthe.carsurvey.core

import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

/** What must outlive an engine: it is kept per journal until the process ends. */
internal class PressMemory {
    val stopped: MutableSet<SectionId> = ConcurrentHashMap.newKeySet()

    /** Whether an engine has the journal. Its sequencer gives it up before the engine has ended. */
    val owned = AtomicBoolean()

    @Volatile
    var lastPressAtMs: Long? = null

    companion object {
        private val byJournal = HashMap<File, PressMemory>()

        fun of(journal: PressJournal): PressMemory {
            val file = try {
                journal.file.canonicalFile
            } catch (_: Exception) {
                journal.file.absoluteFile
            }
            return synchronized(byJournal) { byJournal.getOrPut(file) { PressMemory() } }
        }
    }
}

/**
 * The touch tests: from the tap through the gate and the sequencer to what the car did. Everything runs on
 * [thread], except [recheck] and the [sink], which the sequencer's threads call; those take no lock but the
 * one that posting takes, and never wait for [thread].
 */
internal class Touches(
    private val vehicle: VehicleState,
    private val gate: SendGate,
    bus: Bus,
    private val memory: PressMemory,
    private val thread: EngineThread,
    private val log: LogThread,
    private val clock: Clock,
    private val values: () -> Map<Int, Int>,
    private val sectionNow: () -> SectionId?,
    private val emit: (TouchEvent) -> Unit,
) {
    /** One accepted touch. [status] is from before its press, so that the press does not refuse itself. */
    class Pending(
        val allowed: GateResult.Allowed,
        val status: PressStatus,
        val section: SectionId,
        val tap: Tap,
        val tappedMs: Long,
        val submittedMs: Long,
    ) {
        /** Set before the press is handed to the bus, on the sender thread. */
        @Volatile
        var handedOver = false

        /** When that was, set before [handedOver] is. */
        @Volatile
        var sentMs = submittedMs
        var watch: TouchWatch? = null
        var handedOverMs = 0L
        var finishing = false
        var watchCut = false

        /** The bus came back from the press without throwing. Until then nobody knows whether it arrived. */
        @Volatile
        var returned = false
        var undoLost = false

        /** Not to be pressed any more. Means nothing once it has been handed over. */
        @Volatile
        var cancelled = false
        val test get() = allowed.test
        val isUndo get() = allowed.isUndo
    }

    /** There is only one, until it is finished or known not to have been sent. */
    @Volatile
    var pending: Pending? = null
        private set

    /** Set when a shutdown was asked for: nothing is accepted or pressed any more. */
    @Volatile
    var closing = false
        private set

    lateinit var sequencer: PressSequencer

    var undoAllowed: TouchTest? = null
        private set
    val touching: Boolean get() = pending != null

    fun stopped(section: SectionId?): Boolean = section != null && section in memory.stopped

    /** [section] is the active one, or null. [tappedMs] is when the [tap] was made. */
    fun touch(test: TouchTest, section: SectionId?, tap: Tap, tappedMs: Long) =
        ask(test, isUndo = false, section, tap, tappedMs)

    fun undo(test: TouchTest, section: SectionId?, tap: Tap, tappedMs: Long) =
        ask(test, isUndo = true, section, tap, tappedMs)

    private fun ask(test: TouchTest, isUndo: Boolean, section: SectionId?, tap: Tap, tappedMs: Long) {
        val now = clock.elapsedMs()
        fun refuse(why: Refusal, by: LiveSignal? = null) =
            emit(TouchEvent.Refused(test, isUndo, why, tap.no).also { it.signal = by?.let(::sayable) })
        if (closing) return refuse(Refusal.LOCKED_OUT)
        if (section == null || section != tap.section) return refuse(Refusal.NOT_CONFIRMED)
        if (vehicle.connected && vehicle.id != tap.id) return refuse(Refusal.WRONG_ID)
        if (pending != null || now - tappedMs > STALE_TAP_MS) return refuse(Refusal.TOO_SOON)

        val status = PressStatus(
            sequencer.open, sequencer.lockedOut, stopped(section), undoAllowed, memory.lastPressAtMs,
        )
        val allowed = when (val result = askGate(test, isUndo, status, now)) {
            is GateResult.Refused -> return refuse(result.why, result.signal)
            is GateResult.Allowed -> result
        }
        pending = Pending(allowed, status, section, tap, tappedMs, now) // Before the submit: the sender may ask at once.
        if (!sequencer.submit(allowed)) {
            pending = null
            return refuse(if (sequencer.lockedOut) Refusal.LOCKED_OUT else Refusal.PRESS_OPEN)
        }
        memory.lastPressAtMs = now
        undoAllowed = null
        step(test, StepKind.SENT, if (isUndo) "undo accepted" else "accepted")
        emit(TouchEvent.Accepted(test, isUndo, tap.no))
    }

    /** The gate looks at values that may not be written, too: what those are is not said. */
    private fun sayable(s: LiveSignal) = if (values()[s.code] == s.value) s else s.copy(value = null)

    private fun askGate(test: TouchTest, isUndo: Boolean, status: PressStatus, now: Long): GateResult =
        if (isUndo) gate.undo(test, status, now) else gate.press(test, status, now)

    /** Accepts and presses nothing from now on. From any thread; what was handed over goes on as usual. */
    fun close() {
        closing = true
        pending?.cancelled = true
    }

    /** The gate's second answer, on the sender thread. */
    fun recheck(allowed: GateResult.Allowed): Boolean {
        val p = pending ?: return false
        val now = clock.elapsedMs()
        if (p.allowed !== allowed || p.cancelled || closing || now - p.tappedMs > STALE_TAP_MS) return false
        if (vehicle.id != p.tap.id || sectionNow() != p.tap.section) return false
        val again = askGate(allowed.test, allowed.isUndo, p.status, now)
        return again is GateResult.Allowed && again.test == allowed.test && again.isUndo == allowed.isUndo &&
            again.n == allowed.n && again.id == allowed.id
    }

    /** What the sequencer sends through. It throws what the bus throws, and nothing else. */
    val sink = object : CommandSink {
        override fun send(command: GatedCommand) {
            val p = pending.takeIf { command.value == 1 }
            if (command.value == 1) thread.guard { handOver() }
            thread.guard { pressLine("n=${command.n} value=${command.value}") }
            try {
                bus.send(command)
                p?.returned = true
            } catch (t: Throwable) {
                thread.guard { pressLine("n=${command.n} value=${command.value} threw ${t.javaClass.name}") }
                throw t
            }
        }
    }

    /** Posted before the send, so that whatever the car answers comes behind it. */
    private fun handOver() {
        val p = pending ?: return
        try {
            p.sentMs = clock.elapsedMs()
        } finally {
            p.handedOver = true
        }
        thread.post { now ->
            p.handedOverMs = now
            p.watch = TouchWatch(p.allowed.profile, p.test, p.isUndo, values(), now)
        }
    }

    /** What the sequencer has to say. Written without the message of an exception, which no filter has seen. */
    fun sequencerSays(text: String) = pressLine(withoutMessage(text))

    private fun pressLine(text: String) = log.step("press", StepKind.SENT, text)

    private fun step(test: TouchTest, kind: StepKind, text: String) =
        thread.guard { log.step("touch:${test.key}", kind, text) }

    /** A module 7 value that came at [atMs]. */
    fun onValue(code: Int, value: Int, atMs: Long) {
        val p = pending ?: return
        val w = p.watch ?: return
        if (p.watchCut) return
        w.onValue(code, value, atMs)
        w.result(atMs)?.takeIf { it.stop != null }?.let { judge(p, it) }
    }

    private fun judge(p: Pending, r: TouchWatch.Result) {
        if (r.stop != null) memory.stopped.add(p.section)
        undoAllowed = if (r.undoAllowed && !p.isUndo && !p.undoLost) p.test else null
    }

    /** The section changed: what was accepted in the one before is neither pressed nor undone in another. */
    fun onSectionChange() {
        pending?.cancelled = true
        loseUndo()
    }

    private fun loseUndo() {
        undoAllowed = null
        pending?.undoLost = true
    }

    /** A connect, a disconnect or an id change: the values that follow say nothing about the press. */
    fun onAnotherCar() {
        loseUndo()
        pending?.watchCut = true
    }

    fun tick(now: Long) {
        val p = pending ?: return
        if (p.watch != null) {
            if (now - p.handedOverMs < WINDOW_MS || p.finishing) return
            p.finishing = true
            thread.post { finish(p, it) } // Behind the values that came inside the window and still wait.
        } else if (p.handedOver) {
            if (now - p.sentMs >= WINDOW_MS) endUnwatched(p)
        } else if (now - p.submittedMs >= WINDOW_MS && !sequencer.open) {
            pending = null
            step(p.test, StepKind.SIGNAL, if (p.isUndo) "undo not sent" else "not sent")
            emit(TouchEvent.NotSent(p.test, p.isUndo, p.tap.no))
        }
    }

    /** It was sent, but nothing looked at what the car did: that counts as a stop, and is not undone. */
    private fun endUnwatched(p: Pending) {
        pending = null
        memory.stopped.add(p.section)
        undoAllowed = null
        step(p.test, StepKind.SIGNAL, if (p.isUndo) "undo, sent, not watched" else "sent, not watched")
        emit(TouchEvent.NotWatched(p.test, p.isUndo, !p.returned, p.tap.no))
    }

    private fun finish(p: Pending, now: Long) {
        val watched = p.watch?.result(now)
        if (watched == null) { // Only if time went back.
            p.finishing = false
            return
        }
        val r = if (p.watchCut) watched.copy(undoAllowed = false) else watched
        pending = null
        judge(p, r)
        val cut = if (p.watchCut) ", cut short" else ""
        val change = "${r.before ?: "?"} > ${r.after ?: "?"}, stop ${r.stop ?: "none"}$cut"
        step(p.test, StepKind.SIGNAL, if (p.isUndo) "undo, $change" else change)
        emit(TouchEvent.Finished(p.test, p.isUndo, r, p.watchCut, !p.returned, p.tap.no))
    }

    private companion object {
        const val WINDOW_MS = 5_000L
        const val STALE_TAP_MS = 2_000L

        /** "what failed: " and then an exception as text, of which only a qualified class name is kept. */
        val THROWN = Regex("""^(.*? (?:failed|refused): )(.*)$""", RegexOption.DOT_MATCHES_ALL)
        val CLASS_NAME = Regex("""^[\w$]+(?:\.[\w$]+)+(?=$|:)""")

        fun withoutMessage(text: String): String {
            val (what, thrown) = THROWN.find(text)?.destructured ?: return text
            return what + (CLASS_NAME.find(thrown)?.value ?: "?")
        }
    }
}
