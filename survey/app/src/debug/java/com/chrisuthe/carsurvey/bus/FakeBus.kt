package com.chrisuthe.carsurvey.bus

import com.chrisuthe.carsurvey.core.Bus
import com.chrisuthe.carsurvey.core.BusListener
import com.chrisuthe.carsurvey.core.GatedCommand
import com.chrisuthe.carsurvey.core.KnownHandlers
import com.chrisuthe.carsurvey.core.Profiles
import java.io.IOException
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit

/**
 * A car for where there is none. It keeps to what [SyuBus] does: its events come on a thread of its own, [send]
 * blocks and throws, and calls and events after [stop] do nothing, but that [send] throws.
 */
class FakeBus(private val connectAfterMs: Long = 500) : Bus {
    /** What a press does, once its release arrives. [THROWS] and [BLOCKS] happen in [send]. */
    enum class Press { MOVES, NOTHING, WRONG_WAY, POWER, THROWS, BLOCKS }

    @Volatile var press = Press.MOVES
    @Volatile var sendMs = 20L

    /** Whether the vendor service is gone, until it is told otherwise. */
    @Volatile var gone = false
        set(value) {
            field = value
            if (value) disconnect() else reconnect()
        }

    private val executor = ScheduledThreadPoolExecutor(1) { Thread(it, "fake-bus").apply { isDaemon = true } }
    private val lock = Any()

    // Guarded by lock.
    private var listener: BusListener? = null
    private var stopped = false

    /** Set with the lock. */
    @Volatile private var connected = false

    // Only used on the thread.
    private var id = IDS.first()
    private val values = LinkedHashMap(atRest())
    private var held: Int? = null
    private var frames = 0

    override fun start(listener: BusListener): Unit = synchronized(lock) {
        if (stopped || this.listener != null) return
        this.listener = listener
        executor.scheduleAtFixedRate({ frame() }, FRAME_MS, FRAME_MS, TimeUnit.MILLISECONDS)
        executor.scheduleWithFixedDelay({ drive() }, SLOW_MS, SLOW_MS, TimeUnit.MILLISECONDS)
        post(connectAfterMs) { connect() }
    }

    override fun register(module7Codes: List<Int>) = post { module7Codes.forEach(::answer) }

    override fun registerAll() = post { answerAll() }

    override fun stop(): Unit = synchronized(lock) {
        stopped = true
        connected = false
        executor.shutdownNow()
    }

    override fun send(command: GatedCommand) {
        if (!connected) throw IOException("not connected")
        if (press == Press.THROWS) throw IOException("the car does not answer")
        while (command.value == 1 && press == Press.BLOCKS && connected) Thread.sleep(10)
        Thread.sleep(sendMs)
        if (!connected) throw IOException("the connection was lost")
        post { onCommand(command.n, command.value) }
    }

    // For the debug menu.

    fun setId(newId: Int) = post {
        id = newId
        held = null
        // As the vendor service does it: everything below 1000 becomes 0, and then the car reports again.
        values.replaceAll { code, v -> if (code < 1000) 0 else v }
        answerAll()
        values.putAll(atRest())
        post(connectAfterMs) { answerAll() }
    }

    fun disconnect() = post {
        held = null
        synchronized(lock) {
            if (!connected || stopped) return@post
            connected = false
            listener?.onDisconnected()
        }
    }

    fun reconnect() = post { connect() }

    /** Away, and back by itself. */
    fun blink() {
        disconnect()
        post(BLINK_MS) { connect() }
    }

    /** Moves one code by one. */
    fun move(code: Int) = post { change(code, (values[code] ?: 0) + 1) }

    /** Does in the car what the step [stepId] asks for, if it is something that the car reports. */
    fun physical(stepId: String) = post {
        val (code, act) = PHYSICAL[stepId] ?: return@post
        val v = values[code] ?: 0
        when (act) {
            Act.TOGGLE -> change(code, 1 - v)
            Act.UP -> change(code, v + 1)
            Act.DOWN -> change(code, v - 1)
            Act.WARMER -> change(code, v + 5)
            Act.COLDER -> change(code, v - 5)
            Act.ON -> change(code, 1)
            Act.OFF -> change(code, 0)
            Act.PULSE -> {
                change(code, 1)
                post(PULSE_MS) { change(code, 0) }
            }
        }
    }

    // On the thread.

    private fun connect() {
        synchronized(lock) {
            if (connected || stopped || gone) return
            connected = true
            listener?.onConnected()
        }
        answerAll()
    }

    private fun answerAll() {
        answer(CAN_ID)
        event(GatedCommand.MODULE, BOX_VERSION, null, arrayOf("FAKE BOX 1.0"))
        event(MAIN, MCU_VERSION, null, arrayOf("FAKE MCU 1.0"))
        event(MAIN, ACC, intArrayOf(1))
        values.keys.toList().forEach(::answer)
    }

    private fun answer(code: Int) {
        val v = if (code == CAN_ID) id else values[code] ?: return
        event(GatedCommand.MODULE, code, intArrayOf(v))
    }

    private fun change(code: Int, value: Int) {
        values[code] = value
        answer(code)
    }

    private fun onCommand(n: Int, value: Int) {
        val pressed = held == n
        held = if (value == 1) n else null
        if (value != 0 || !pressed || press == Press.NOTHING) return
        val test = Profiles.forId(id)?.touches?.firstOrNull { it.n == n } ?: return
        val before = values[test.code] ?: 0
        val way = if (press == Press.WRONG_WAY) -test.direction else test.direction
        val step = if (test.code == LEFT_TEMP) 5 else 1
        change(test.code, if (way == 0) 1 - before else before + way * step)
        if (press == Press.POWER) change(POWER, 0)
    }

    private fun frame() {
        if (KnownHandlers.of(id) == null) return
        val chunk = FRAME.copyOf()
        chunk[4] = (frames++ / 20) and 0x0F // Something in it moves, once a second.
        chunk[chunk.size - 1] = (chunk.slice(1 until chunk.size - 1).sum() xor 0xFF) and 0xFF
        event(GatedCommand.MODULE, RAW, chunk)
    }

    private fun drive() {
        val t = (System.nanoTime() / 1_000_000_000L).toInt() and 0xFFFF
        change(SPEED, (t / 5) % 3)
        change(RPM, 700 + (t % 10) * 10)
    }

    /** With the lock, so that nothing comes after [stop]. */
    private fun event(module: Int, code: Int, ints: IntArray?, strings: Array<String>? = null) {
        synchronized(lock) { if (connected) listener?.onEvent(module, code, ints, null, strings) }
    }

    private fun post(afterMs: Long = 0, task: () -> Unit) {
        try {
            executor.schedule({ task() }, afterMs, TimeUnit.MILLISECONDS)
        } catch (_: RejectedExecutionException) { // stopped
        }
    }

    companion object {
        /** The ids it can report, the first to begin with: touch tests, read-only, touch tests, another car. */
        val IDS = listOf(1507707, 25, 1573243, 2687350)

        /** The one that was made last, for the debug menu; null on a real head unit. */
        @Volatile var latest: FakeBus? = null

        /** How long the next one takes to be made. */
        @Volatile var slowMs = 0L

        private const val MAIN = 0
        private const val MCU_VERSION = 34
        private const val ACC = 50
        private const val POWER = 10
        private const val LEFT_TEMP = 27
        private const val CAN_ID = 1000
        private const val BOX_VERSION = 1005
        private const val RAW = 1019
        private const val SPEED = 1031
        private const val RPM = 1032
        private const val FRAME_MS = 50L
        private const val SLOW_MS = 1_000L

        private const val BLINK_MS = 3_000L
        private const val PULSE_MS = 400L

        private enum class Act { TOGGLE, UP, DOWN, WARMER, COLDER, ON, OFF, PULSE }

        /** Which code the car's own controls move. Those from 150 on are made up. */
        private val PHYSICAL = mapOf(
            "button:ac" to (11 to Act.TOGGLE), "button:recirc" to (12 to Act.TOGGLE), "button:auto" to (49 to Act.TOGGLE),
            "button:fan_up" to (21 to Act.UP), "button:fan_down" to (21 to Act.DOWN),
            "button:driver_temp_up" to (LEFT_TEMP to Act.WARMER), "button:driver_temp_down" to (LEFT_TEMP to Act.COLDER),
            "button:passenger_temp_up" to (28 to Act.WARMER), "button:passenger_temp_down" to (28 to Act.COLDER),
            "button:air_face" to (150 to Act.TOGGLE), "button:air_face_feet" to (151 to Act.TOGGLE),
            "button:air_feet" to (152 to Act.TOGGLE), "button:air_feet_glass" to (153 to Act.TOGGLE),
            "button:front_defrost" to (65 to Act.TOGGLE), "button:rear_defrost" to (16 to Act.TOGGLE),
            "button:sync" to (154 to Act.TOGGLE), "button:seat_heat_left" to (155 to Act.UP),
            "button:seat_heat_right" to (156 to Act.UP), "units" to (157 to Act.TOGGLE), "climate_off_on" to (POWER to Act.TOGGLE),
            "body:door_front_left" to (160 to Act.PULSE), "body:door_front_right" to (161 to Act.PULSE),
            "body:door_rear_left" to (162 to Act.PULSE), "body:door_rear_right" to (163 to Act.PULSE),
            "body:tailgate" to (164 to Act.PULSE), "body:headlights_on" to (165 to Act.ON),
            "body:headlights_off" to (165 to Act.OFF), "body:reverse" to (166 to Act.PULSE),
        )

        /** A 0x21 frame as seen on a WK2. */
        private val FRAME = intArrayOf(0x2E, 0x21, 0x08, 0xCC, 0x0F, 0x45, 0x44, 0x01, 0x00, 0x00, 0x00, 0x71)

        /** Climate on, AUTO off, the fan and the temperature in the middle. */
        private fun atRest() = mapOf(
            POWER to 1, 11 to 1, 12 to 0, 15 to 0, 16 to 0, 21 to 3, LEFT_TEMP to 220, 28 to 220, 49 to 0, 65 to 0,
            138 to 33, 139 to 33, 140 to 32, 141 to 32,
        )
    }
}
