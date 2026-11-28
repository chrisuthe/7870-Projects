package com.chrisuthe.carsurvey.core

/**
 * One box frame. [payload] is this frame's own copy; equality compares its contents.
 * [atMs] is when the chunk that completed it arrived; it is not part of equality.
 */
data class Frame(val type: Int, val payload: IntArray, val atMs: Long) {
    override fun equals(other: Any?): Boolean =
        other is Frame && type == other.type && payload.contentEquals(other.payload)

    override fun hashCode(): Int = 31 * type + payload.contentHashCode()

    override fun toString(): String = "Frame(type=$type, payload=${payload.contentToString()}, atMs=$atMs)"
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

    /** First byte of each run of dropped bytes (box) or of each unparsed chunk of 3 bytes or more (type-len). */
    val leadingBytes: Map<Int, Int> get() = winner?.leading?.toMap() ?: emptyMap()

    fun reset() {
        box.reset()
        typeLen.reset()
        boxLane = Lane(box)
        typeLenLane = Lane(typeLen)
        winner = null
        shape = Shape.UNDECIDED
    }

    fun onChunk(ints: IntArray, nowMs: Long): List<Frame> {
        if (ints.isEmpty()) return emptyList()
        val chunk = IntArray(ints.size) { ints[it] and 0xFF }
        winner?.let { w ->
            val out = ArrayList<Frame>()
            w.feed(chunk, out, nowMs)
            return out
        }
        val boxHeld = hold(boxLane, chunk, nowMs)
        val typeLenHeld = hold(typeLenLane, chunk, nowMs)
        when {
            box.frames >= BOX_DECIDE_AFTER -> {
                decide(Shape.BOX_2E, won = box, lost = typeLen)
                return boxHeld
            }
            typeLen.frames >= TYPE_LEN_DECIDE_AFTER -> {
                decide(Shape.TYPE_LEN, won = typeLen, lost = box)
                return typeLenHeld
            }
        }
        return emptyList()
    }

    private fun decide(s: Shape, won: Framer, lost: Framer) {
        shape = s
        winner = won
        lost.reset()
        boxLane = Lane(box)
        typeLenLane = Lane(typeLen)
    }

    private fun hold(lane: Lane, chunk: IntArray, nowMs: Long): List<Frame> {
        val out = ArrayList<Frame>()
        lane.framer.feed(chunk, out, nowMs)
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

        abstract fun feed(chunk: IntArray, out: MutableList<Frame>, nowMs: Long)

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

        override fun feed(chunk: IntArray, out: MutableList<Frame>, nowMs: Long) {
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
                    out.add(Frame(data[pos + 1], data.copyOfRange(pos + 3, pos + 3 + len), nowMs))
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

    /** One chunk is one frame: `type len payload`, accepted only when len is at least 1 and matches. */
    private class TypeLenFramer : Framer() {
        override fun feed(chunk: IntArray, out: MutableList<Frame>, nowMs: Long) {
            if (chunk.size >= MIN_TYPE_LEN && chunk.size - 2 == chunk[1]) {
                out.add(Frame(chunk[0], chunk.copyOfRange(2, chunk.size), nowMs))
                frames++
            } else {
                unparsed += chunk.size
                if (chunk.size >= MIN_TYPE_LEN) leading.merge(chunk[0], 1, Int::plus)
            }
        }
    }

    private companion object {
        const val BOX_DECIDE_AFTER = 3L
        const val TYPE_LEN_DECIDE_AFTER = 8L
        /** `type len` and one payload byte. A shorter chunk would put its bytes in types and counts. */
        const val MIN_TYPE_LEN = 3
        const val MAX_HELD_BYTES = 65_536
    }
}
