package com.chrisuthe.carsurvey.core

/** One box frame. [payload] is this frame's own copy; equality compares its contents. */
data class Frame(val type: Int, val payload: IntArray) {
    override fun equals(other: Any?): Boolean =
        other is Frame && type == other.type && payload.contentEquals(other.payload)

    override fun hashCode(): Int = 31 * type + payload.contentHashCode()

    override fun toString(): String = "Frame(type=$type, payload=${payload.contentToString()})"
}

enum class Shape { UNDECIDED, BOX_2E, TYPE_LEN }

/**
 * Turns the raw chunks a decoder box delivers into frames. Bytes that do not form a frame are
 * never returned, only counted. Single-threaded.
 */
class FrameParser(private val maxHeldBytes: Int = MAX_HELD_BYTES) {
    private val box = Box2eFramer()
    private val typeLen = TypeLenFramer()
    private var boxLane = Lane(box)
    private var typeLenLane = Lane(typeLen)
    private var winner: Framer? = null

    var shape: Shape = Shape.UNDECIDED
        private set

    /** Bytes that fit no frame. Counts nothing until the shape is decided. */
    val unparsedBytes: Long get() = winner?.unparsed ?: 0L

    /** First byte of each run of dropped bytes (box) or of each unparsed chunk (type-len). */
    val leadingBytes: Map<Int, Int> get() = winner?.leading?.toMap() ?: emptyMap()

    fun reset() {
        box.reset()
        typeLen.reset()
        boxLane = Lane(box)
        typeLenLane = Lane(typeLen)
        winner = null
        shape = Shape.UNDECIDED
    }

    fun onChunk(ints: IntArray): List<Frame> {
        if (ints.isEmpty()) return emptyList()
        val chunk = IntArray(ints.size) { ints[it] and 0xFF }
        winner?.let { w ->
            val out = ArrayList<Frame>()
            w.feed(chunk, out)
            return out
        }
        val boxHeld = hold(boxLane, chunk)
        val typeLenHeld = hold(typeLenLane, chunk)
        when {
            box.frames >= DECIDE_AFTER -> {
                winner = box
                shape = Shape.BOX_2E
                return boxHeld
            }
            typeLen.frames >= DECIDE_AFTER -> {
                winner = typeLen
                shape = Shape.TYPE_LEN
                return typeLenHeld
            }
        }
        return emptyList()
    }

    private fun hold(lane: Lane, chunk: IntArray): List<Frame> {
        val out = ArrayList<Frame>()
        lane.framer.feed(chunk, out)
        for (f in out) {
            lane.held.addLast(f)
            lane.heldBytes += f.payload.size
        }
        while (lane.held.isNotEmpty() && lane.heldBytes + lane.framer.bufferedBytes > maxHeldBytes) {
            lane.heldBytes -= lane.held.removeFirst().payload.size
        }
        return lane.held.toList()
    }

    private class Lane(val framer: Framer) {
        val held = ArrayDeque<Frame>()
        var heldBytes = 0
    }

    private abstract class Framer {
        var unparsed = 0L
        var frames = 0L
        val leading = HashMap<Int, Int>()
        open val bufferedBytes: Int get() = 0

        abstract fun feed(chunk: IntArray, out: MutableList<Frame>)

        open fun reset() {
            unparsed = 0
            frames = 0
            leading.clear()
        }
    }

    /** `2E type len payload ck`, reassembled across chunks. */
    private class Box2eFramer : Framer() {
        private var buf = IntArray(0)
        private var inRun = false
        override val bufferedBytes: Int get() = buf.size

        override fun reset() {
            super.reset()
            buf = IntArray(0)
            inRun = false
        }

        override fun feed(chunk: IntArray, out: MutableList<Frame>) {
            val data = buf + chunk
            var pos = 0
            while (pos < data.size) {
                if (data[pos] != 0x2E) {
                    drop(data[pos])
                    pos++
                    continue
                }
                if (data.size - pos < 3) break
                val len = data[pos + 2]
                val total = len + 4
                if (data.size - pos < total) break
                var sum = data[pos + 1] + len
                for (i in 0 until len) sum += data[pos + 3 + i]
                if (((sum xor 0xFF) and 0xFF) == data[pos + 3 + len]) {
                    out.add(Frame(data[pos + 1], data.copyOfRange(pos + 3, pos + 3 + len)))
                    frames++
                    inRun = false
                    pos += total
                } else {
                    drop(data[pos])
                    pos++
                }
            }
            buf = data.copyOfRange(pos, data.size)
        }

        private fun drop(b: Int) {
            unparsed++
            if (!inRun) leading.merge(b, 1, Int::plus)
            inRun = true
        }
    }

    /** One chunk is one frame: `type len payload`, accepted only when len matches. */
    private class TypeLenFramer : Framer() {
        override fun feed(chunk: IntArray, out: MutableList<Frame>) {
            if (chunk.size >= 2 && chunk.size - 2 == chunk[1]) {
                out.add(Frame(chunk[0], chunk.copyOfRange(2, chunk.size)))
                frames++
            } else {
                unparsed += chunk.size
                leading.merge(chunk[0], 1, Int::plus)
            }
        }
    }

    private companion object {
        const val DECIDE_AFTER = 20L
        const val MAX_HELD_BYTES = 65_536
    }
}
