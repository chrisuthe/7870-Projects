package com.chrisuthe.carsurvey.core

import java.util.Collections
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock
import kotlin.math.roundToInt

sealed interface TouchEvent {
    data class Refused(val test: TouchTest, val isUndo: Boolean, val why: Refusal) : TouchEvent
    data class Accepted(val test: TouchTest, val isUndo: Boolean) : TouchEvent

    /** It was accepted, but the press never went to the bus. */
    data class NotSent(val test: TouchTest, val isUndo: Boolean) : TouchEvent
    data class Finished(val test: TouchTest, val isUndo: Boolean, val result: TouchWatch.Result) : TouchEvent
}

/** [values] are the last module 7 values since the connection or the last id change. */
data class EngineState(
    val connected: Boolean,
    val id: Int?,
    val originalId: Int?,
    val profile: CarProfile?,
    val section: SectionId?,
    val open: Boolean,
    val lockedOut: Boolean,
    val stopped: Boolean,
    val undoAllowed: TouchTest?,
    val touching: Boolean,
    val values: Map<Int, Int>,
)

/** Called on the engine thread. It must not wait there, and what it throws is reported and dropped. */
interface EngineObserver {
    fun onState(s: EngineState)
    fun onValue(code: Int, before: Int?, after: Int)
    fun onTouch(e: TouchEvent)
    fun onIdle()
}

/**
 * Decides in what order things happen. Every member but [state] and [shutdown] only posts to the one engine
 * thread, as does every callback of the [bus]; nothing there waits for a disk or the car (but for the journal
 * when an open press is given up). Disks have threads of their own: the log's, the progress', the sender's.
 *
 * It has the one [PressSequencer] of its journal, whose class doc says what the owner owes it: an engine is
 * kept, with its bus, until [shutdown] has returned true.
 */
class Engine(
    private val bus: Bus,
    journal: PressJournal,
    private val log: LogThread,
    private val progress: Progress,
    private val clock: Clock,
    timings: Timings = Timings(),
) {
    private val thread = EngineThread("survey-engine", clock, ::problem)
    private val saver = EngineThread("survey-progress", clock, ::problem)
    internal val vehicle = VehicleState(progress.originalId)
    internal val memory = PressMemory.of(journal)
    private val gate = SendGate(vehicle)
    private val filter = PrivacyFilter()
    internal val touches = Touches(vehicle, gate, bus, memory, thread, log, clock, ::valuesNow, ::emit)
    internal val sequencer = PressSequencer(
        touches.sink, journal, clock::bootCount, touches::recheck, timings, clock::wallMs, touches::sequencerSays,
    ).also { touches.sequencer = it }

    // Only used on the engine thread.
    private val observers = ArrayList<EngineObserver>()
    private val values = HashMap<Int, Int>()
    private var valuesCopy: Map<Int, Int>? = null
    private var section: SectionId? = null
    private var lastTapMs = 0L
    private var started = false

    @Volatile
    private var closing = false
    private val shutdownLock = ReentrantLock()
    private var ended = false // Guarded by shutdownLock.

    @Volatile
    var state: EngineState = snapshot()
        private set

    fun start() = post {
        if (started) return@post
        started = true
        thread.every(TICK_MS) { tickNow() }
        bus.start(listener)
    }

    fun addObserver(o: EngineObserver) = post { if (o !in observers) observers.add(o) }

    fun removeObserver(o: EngineObserver) = post { observers.remove(o) }

    fun startSection(s: SectionId) = post { now ->
        if (closing) return@post
        lastTapMs = now
        leaveSection()
        // Nothing that came before may be written: what the filter held or counted is thrown away.
        val id = vehicle.id
        filter.onConnected()
        if (id != null) filter.onId(id)
        section = s
        touches.onSectionChange()
        log.newSection()
        log.step(s.value, StepKind.START, s.value)
        if (id != null) save { progress.seenId(s, id) }
        bus.registerAll()
    }

    fun endSection() = post { leaveSection() }

    /** The tester did something: the section does not end by itself for another half hour. */
    fun touched() = post { now -> lastTapMs = now }

    /** A tick counts for the id it was given for; taking it back always works. */
    fun setFullRaw(on: Boolean) {
        val epoch = vehicle.epoch
        post {
            val s = section ?: return@post
            if (!on) {
                filter.fullRaw = false
            } else if (vehicle.id != null && vehicle.epoch == epoch) {
                filter.fullRaw = true
                save { progress.rawIncluded = progress.rawIncluded + s }
            }
        }
    }

    fun step(stepId: String, kind: StepKind, text: String) = post { now ->
        lastTapMs = now
        if (section != null) log.step(stepId, kind, text)
    }

    /** Counts for what was known of the car at the time of this call, and from then. */
    fun confirm(items: Set<Confirm>) {
        val epoch = vehicle.epoch
        val given = items.toSet()
        post { now ->
            lastTapMs = now
            if (vehicle.epoch == epoch) gate.confirm(given, now)
        }
    }

    fun touch(test: TouchTest) = post { now ->
        lastTapMs = now
        touches.touch(test, section, closing, now)
    }

    fun undo() = post { now ->
        lastTapMs = now
        touches.undo(section, closing, now)
    }

    /** Written as module -1 code 1: cm/s, and accuracy in 10 cm or -1. Not a tap. */
    fun onGps(speedMps: Float, accuracyM: Float?) = post { now ->
        vehicle.onGps(speedMps, now)
        if (section != null && speedMps.isFinite()) {
            val accuracy = accuracyM?.takeIf { it.isFinite() }?.let { (it * 10).roundToInt() } ?: -1
            val ints = intArrayOf((speedMps * 100).roundToInt(), accuracy)
            log.event(Record.Value(GPS_MODULE, GPS_CODE, ints, null, null, null, now))
        }
    }

    fun testerPowerCycled() = post { sequencer.testerPowerCycled() }

    /**
     * Ends the section, refuses new touches and waits for what is being sent. True once nothing of this can
     * send any more: then everything has ended, and only then may another engine take the journal. False if
     * that took too long: the bus, the ticks and late releases go on, and it is to be called again. Not to
     * be called on the engine thread.
     */
    fun shutdown(): Boolean {
        if (thread.isCurrent) {
            log.problem("engine: shutdown on its own thread")
            return false
        }
        return shutdownLock.withLock {
            if (ended) return true
            closing = true
            // Not waiting for it any longer is safe: closing is set, and the sequencer needs no engine thread.
            thread.postAndWait(WAIT_MS) { leaveSection(); publish() }
            if (!sequencer.shutdown()) return false
            thread.postAndWait(WAIT_MS) {
                thread.guard { sequencer.onDisconnected() }
                thread.guard { bus.stop() }
                vehicle.onDisconnected()
                disconnected()
                publish()
            }
            if (!thread.end(WAIT_MS)) log.problem("engine: still busy after shutdown")
            if (!saver.end(WAIT_MS)) log.problem("progress: not all saved at shutdown")
            if (!log.close(WAIT_MS)) log.problem("log: not all written at shutdown")
            ended = true
            true
        }
    }

    private val listener = object : BusListener {
        override fun onConnected() = post {
            vehicle.onConnected()
            sequencer.onConnected(null)
            forgetValues()
            touches.onAnotherCar()
            record(filter.onConnected())
        }

        override fun onDisconnected() = post {
            vehicle.onDisconnected()
            sequencer.onDisconnected()
            disconnected()
        }

        override fun onEvent(module: Int, code: Int, ints: IntArray?, floats: FloatArray?, strings: Array<String>?) =
            post { now -> event(module, code, ints, floats, strings, now) }
    }

    // On the engine thread.

    private fun disconnected() {
        forgetValues()
        touches.onAnotherCar()
    }

    private fun event(module: Int, code: Int, ints: IntArray?, floats: FloatArray?, strings: Array<String>?, now: Long) {
        if (!vehicle.connected) return
        val first = ints?.firstOrNull()
        val idBefore = vehicle.id
        if (ints != null) vehicle.onValue(module, code, ints)
        val id = vehicle.id
        if (module == MAIN && code == ACC && (first == 0 || first == 1)) sequencer.onAcc(first == 1)
        if (id != null && id != idBefore) newId(id)
        if (section != null) record(filter.onEvent(module, code, ints, floats, strings, now))
        if (module == Registration.CANBUS && first != null) value(code, first, now)
    }

    private fun newId(id: Int) {
        sequencer.onId(id)
        forgetValues()
        touches.onAnotherCar()
        record(filter.onId(id))
        val s = section
        save {
            progress.originalId = id
            if (s != null) progress.seenId(s, id)
        }
        thread.guard { bus.register(Registration.onIdChange()) }
    }

    private fun value(code: Int, value: Int, now: Long) {
        if (code == Registration.CAN_ID && value <= 0) return
        touches.onValue(code, value, now)
        val before = values.put(code, value)
        if (before == value) return
        valuesCopy = null
        publish()
        tell { it.onValue(code, before, value) }
    }

    private fun forgetValues() {
        values.clear()
        valuesCopy = null
    }

    private fun valuesNow(): Map<Int, Int> =
        valuesCopy ?: Collections.unmodifiableMap(HashMap(values)).also { valuesCopy = it }

    private fun record(records: List<Record>) {
        if (section != null) records.forEach { log.event(it) }
    }

    private fun leaveSection() {
        val s = section ?: return
        val summary = filter.rawSummary()
        filter.fullRaw = false
        section = null
        touches.onSectionChange()
        if (summary != null) log.event(summary)
        log.step(s.value, StepKind.END, s.value)
        log.flush()
    }

    private fun tickNow() {
        val now = clock.elapsedMs()
        thread.guard { sequencer.tick(now) }
        thread.guard { touches.tick(now) }
        if (section != null && now - lastTapMs >= IDLE_MS && !sequencer.open) {
            leaveSection()
            publish()
            tell { it.onIdle() }
        }
        publish()
    }

    private fun snapshot(): EngineState {
        val id = vehicle.id
        return EngineState(
            connected = vehicle.connected,
            id = id,
            originalId = vehicle.originalId,
            profile = id?.let(Profiles::forId),
            section = section,
            open = sequencer.open,
            lockedOut = sequencer.lockedOut,
            stopped = touches.stopped(section),
            undoAllowed = touches.undoAllowed,
            touching = touches.touching,
            values = valuesNow(),
        )
    }

    private fun publish() {
        val now = snapshot()
        if (now == state) return
        state = now
        tell { it.onState(now) }
    }

    private fun emit(e: TouchEvent) {
        publish()
        tell { it.onTouch(e) }
    }

    private fun tell(what: (EngineObserver) -> Unit) = observers.toList().forEach { o -> thread.guard { what(o) } }

    // On any thread.

    private fun post(task: (Long) -> Unit) {
        thread.post { now ->
            thread.guard { task(now) }
            publish()
        }
    }

    private fun save(change: () -> Unit) {
        saver.post { change() }
    }

    private fun problem(t: Throwable) = log.problem("engine: ${t.javaClass.simpleName.ifEmpty { "Exception" }}")

    /** For tests: a tick now. */
    internal fun tick() = post { tickNow() }

    /** For tests: waits until everything posted so far is done. */
    internal fun sync(): Boolean = thread.postAndWait(10_000) {}

    private companion object {
        const val TICK_MS = 1_000L
        const val IDLE_MS = 30 * 60_000L
        const val WAIT_MS = 2_000L
        const val MAIN = 0
        const val ACC = 50
        const val GPS_MODULE = -1
        const val GPS_CODE = 1
    }
}
