package com.chrisuthe.carsurvey.core

import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock
import kotlin.math.roundToInt

/**
 * Decides in what order things happen. Every member but [state] and [shutdown] only posts to the one engine
 * thread, as does every callback of the [bus]; nothing there waits for a disk or the car (but for the journal
 * when an open press is given up). Disks have threads of their own: the log's, the progress', the sender's.
 *
 * It has the one [PressSequencer] of its journal, whose class doc says what the owner owes it: an engine is
 * kept, with its bus, until [shutdown] has returned true.
 */
class Engine internal constructor(
    private val bus: Bus,
    journal: PressJournal,
    private val log: LogThread,
    private val progress: Progress,
    private val clock: Clock,
    timings: Timings,
    private val tickEveryMs: Long?,
) {
    constructor(
        bus: Bus, journal: PressJournal, log: LogThread, progress: Progress, clock: Clock, timings: Timings = Timings(),
    ) : this(bus, journal, log, progress, clock, timings, TICK_MS)

    private val thread = EngineThread("survey-engine", clock, ::problem)
    private val saver = EngineThread("survey-progress", clock, ::problem)
    internal val vehicle = VehicleState(progress.originalId, progress.originalLost)
    internal val memory = PressMemory.of(journal).also {
        check(it.owned.compareAndSet(false, true)) { "another engine has the journal" }
    }
    private val gate = SendGate(vehicle) { progress.profileKey }
    internal val filter = PrivacyFilter()
    internal val touches = Touches(vehicle, gate, bus, memory, thread, log, clock, ::valuesNow, { section }, ::emit)
    internal val sequencer = try {
        PressSequencer(
            touches.sink, journal, clock::bootCount, touches::recheck, timings, clock::wallMs, touches::sequencerSays,
        ).also { touches.sequencer = it }
    } catch (t: Throwable) {
        memory.owned.set(false)
        throw t
    }

    // Only used on the engine thread.
    private val observers = ArrayList<EngineObserver>()
    private val values = HashMap<Int, Int>()

    /** Only to see that one changes: what is in here is not given on. No code is in both. */
    private val maskedValues = HashMap<Int, Int>()
    private var valuesCopy: Map<Int, Int>? = null

    /** In this connection. */
    private var lastAcc: Int? = null
    @Volatile // Only read elsewhere, by the sender.
    private var section: SectionId? = null
    private var lastTapMs = 0L
    private var ticking = false
    private var started = false
    private var rawWish = 0 // Moves on with every tick and untick, and at the end of a section.

    private val shutdownLock = ReentrantLock()

    // Guarded by shutdownLock.
    private var sequencerDown = false
    private var teardown: CountDownLatch? = null
    private var ended = false

    @Volatile
    var state: EngineState = snapshot()
        private set

    /** Can be called again if the bus threw. */
    fun start() = post {
        if (started || touches.closing) return@post
        if (tickEveryMs != null && !ticking) thread.every(tickEveryMs) { tickNow() }
        ticking = true
        bus.start(listener)
        started = true
    }

    fun addObserver(o: EngineObserver) = post { if (o !in observers) observers.add(o) }

    fun removeObserver(o: EngineObserver) = post { observers.remove(o) }

    fun startSection(s: SectionId) = post { now ->
        if (touches.closing) return@post
        lastTapMs = now
        leaveSection()
        // Nothing that came before may be written: what the filter held or counted is thrown away.
        val id = vehicle.id
        filter.onConnected()
        if (id != null) filter.onId(id)
        section = s
        touches.onSectionChange()
        thread.guard { log.newSection() }
        thread.guard { log.step(s.value, StepKind.START, s.value) }
        if (id != null) save { progress.seenId(s, id) }
        bus.registerAll()
    }

    fun endSection() = post { leaveSection() }

    /** The tester did something: the section does not end by itself for another half hour. */
    fun touched() = post { now -> lastTapMs = now }

    /**
     * A tick counts for the id it was given for, and only once it is saved that the section has raw data.
     * Taking it back always works, and at once.
     */
    fun setFullRaw(on: Boolean) {
        val epoch = vehicle.epoch
        post {
            val wish = ++rawWish
            val s = section
            if (!on) {
                filter.fullRaw = false
            } else if (s != null && vehicle.id != null && vehicle.epoch == epoch) {
                save {
                    progress.rawIncluded = progress.rawIncluded + s
                    post { if (rawWish == wish && vehicle.epoch == epoch) filter.fullRaw = true }
                }
            }
        }
    }

    fun step(stepId: String, kind: StepKind, text: String) = post { now ->
        lastTapMs = now
        if (section != null) log.step(stepId, kind, text)
    }

    /**
     * Counts for what was known of the car at the time of this call, and from then, if that is still what [tap] says.
     * No [items] take back what was given, whatever it says.
     */
    fun confirm(items: Set<Confirm>, tap: Tap) {
        val epoch = vehicle.epoch
        val given = items.toSet()
        post { now ->
            lastTapMs = now
            val same = vehicle.epoch == epoch && vehicle.id == tap.id && section == tap.section
            if (same || given.isEmpty()) gate.confirm(given, now)
        }
    }

    /** Refused unless the section and the id are still the ones that [tap] says. So is [undo]. */
    fun touch(test: TouchTest, tap: Tap) = post { now ->
        lastTapMs = now
        touches.touch(test, section, tap, now)
    }

    fun undo(test: TouchTest, tap: Tap) = post { now ->
        lastTapMs = now
        touches.undo(test, section, tap, now)
    }

    /** The touch tests of [section] were stopped in an earlier process. It cannot be taken back. */
    fun keepStopped(section: SectionId) = post { memory.stopped.add(section) }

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
     * Refuses new touches, takes back what was not pressed yet, ends the section and lets go of everything.
     * True only when all of it has ended and is on the disk; only then may another engine take the journal.
     * False while a touch is still watched, or if something took too long (a disk, the car, an observer): it
     * is to be called again and goes on from there. Nothing given before is lost by that. Until the sequencer
     * has ended, the bus, the ticks and late releases go on. Not to be called on the engine thread.
     */
    fun shutdown(): Boolean {
        if (thread.isCurrent) {
            log.problem("engine: shutdown on its own thread")
            return false
        }
        touches.close()
        return shutdownLock.withLock {
            if (!ended && mayStop() && stop()) {
                ended = true
                memory.owned.set(false)
            }
            ended
        }
    }

    /**
     * Until this is true everything still works. The disks are waited for here, before the sequencer gives
     * up: once it has, nothing in this process releases a press that is open.
     */
    private fun mayStop(): Boolean {
        if (sequencerDown) return true
        var watching = true
        val asked = thread.postAndWait(WAIT_MS) {
            leaveSection()
            publish()
            watching = touches.touching
        }
        sequencerDown = asked && !watching && saver.postAndWait(WAIT_MS) {} && log.drained(WAIT_MS) && sequencer.shutdown()
        return sequencerDown
    }

    private fun stop(): Boolean {
        val down = teardown ?: thread.postFor {
            thread.guard { sequencer.onDisconnected() }
            thread.guard { bus.stop() }
            vehicle.onDisconnected()
            disconnected()
            publish()
        }.also { teardown = it } ?: return false
        // In this order: what ran before may still have given something to the threads behind it.
        return down.within(WAIT_MS) && thread.end(WAIT_MS) && saver.end(WAIT_MS) && log.close(WAIT_MS)
    }

    private val listener = object : BusListener {
        override fun onConnected() = post {
            vehicle.onConnected()
            lastAcc = null
            thread.guard { sequencer.onConnected(null) }
            disconnected()
            thread.guard { log.newSection() }
            record { filter.onConnected() }
            busLine("connected")
        }

        override fun onDisconnected() = post {
            val was = vehicle.connected
            vehicle.onDisconnected()
            thread.guard { sequencer.onDisconnected() }
            disconnected()
            if (was) busLine("disconnected")
        }

        override fun onEvent(module: Int, code: Int, ints: IntArray?, floats: FloatArray?, strings: Array<String>?) =
            post { now -> event(module, code, ints, floats, strings, now) }
    }

    // On the engine thread.

    /** So that a car that says nothing can be told from a service that is not there. */
    private fun busLine(text: String) {
        if (section != null) thread.guard { log.step("bus", StepKind.SIGNAL, text) }
    }

    /** What was known of the car is not any more. */
    private fun disconnected() {
        values.clear()
        maskedValues.clear()
        valuesCopy = null
        touches.onAnotherCar()
    }

    private fun event(module: Int, code: Int, ints: IntArray?, floats: FloatArray?, strings: Array<String>?, now: Long) {
        if (!vehicle.connected) return
        val first = ints?.firstOrNull()
        val idBefore = vehicle.id
        if (ints != null) vehicle.onValue(module, code, ints)
        val id = vehicle.id
        if (module == MAIN && code == ACC && (first == 0 || first == 1)) accessory(first, now)
        if (id != null && id != idBefore) newId(id)
        val shown = module == Registration.CANBUS && first != null && shows(code, first)
        if (first != null && shown) touches.onValue(code, first, now)
        if (section != null) record { filter.onEvent(module, code, ints, floats, strings, now) }
        if (first != null && shown) if (filter.masks(module, code, ints.size)) masked(code, first) else value(code, first)
    }

    /** When it goes off, what was confirmed of the car need not be so any more. */
    private fun accessory(value: Int, now: Long) {
        if (value == 0 && lastAcc != 0) gate.confirm(emptySet(), now)
        lastAcc = value
        thread.guard { sequencer.onAcc(value == 1) }
    }

    private fun newId(id: Int) {
        thread.guard { sequencer.onId(id) }
        disconnected()
        record { filter.onId(id) }
        thread.guard { log.newSection() }
        val s = section
        save {
            progress.originalId = id
            if (s != null) progress.seenId(s, id)
        }
        thread.guard { bus.register(Registration.onIdChange()) }
    }

    private fun shows(code: Int, value: Int): Boolean =
        code in SHOWN && (code != Registration.CAN_ID || value > 0)

    private fun masked(code: Int, value: Int) {
        val shown = values.remove(code)
        if (shown != null) valuesCopy = null
        if ((maskedValues.put(code, value) ?: shown) == value) return
        publish()
        tell { it.onMasked(code) }
    }

    private fun value(code: Int, value: Int) {
        val wasMasked = maskedValues.remove(code) != null
        val before = values.put(code, value)
        if (before == value) return
        valuesCopy = null
        publish()
        tell { if (wasMasked) it.onUnmasked(code, value) else it.onValue(code, before, value) }
    }

    private fun valuesNow(): Map<Int, Int> =
        valuesCopy ?: Collections.unmodifiableMap(HashMap(values)).also { valuesCopy = it }

    /** The filter always gets to see it; what it gives is written in a section. */
    private fun record(filtered: () -> List<Record>) = thread.guard {
        val records = filtered()
        if (section != null) records.forEach { log.event(it) }
    }

    private fun leaveSection() {
        val s = section ?: return
        section = null
        rawWish++
        touches.onSectionChange()
        thread.guard { filter.rawSummary()?.let { log.event(it) } }
        thread.guard { filter.fullRaw = false }
        thread.guard { log.step(s.value, StepKind.END, s.value) }
        thread.guard { log.flush() }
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
            fullRaw = filter.fullRaw,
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

    /** For tests: waits until everything the progress thread was given so far is done. */
    internal fun syncSaver(): Boolean = saver.postAndWait(10_000) {}

    private companion object {
        const val TICK_MS = 1_000L
        const val IDLE_MS = 30 * 60_000L
        const val WAIT_MS = 2_000L
        const val MAIN = 0
        const val ACC = 50
        const val GPS_MODULE = -1
        const val GPS_CODE = 1

        /** Without the codes that can carry text (115 a phone number, 202 a handler's own) or raw bytes. */
        val SHOWN: Set<Int> =
            Registration.MODULES.getValue(Registration.CANBUS).toSet() - setOf(115, 202) - Registration.RAW_CODES
    }
}
