package com.chrisuthe.carsurvey.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.Timeout
import java.lang.reflect.Modifier
import java.util.IdentityHashMap
import java.util.concurrent.TimeUnit
import kotlin.random.Random

class FramesTest {
    @get:Rule val timeout: Timeout = Timeout(30, TimeUnit.SECONDS)

    private val AC = intArrayOf(0x2E, 0x21, 0x08, 0xCC, 0x0F, 0x45, 0x44, 0x01, 0x00, 0x00, 0x00, 0x71) // live WK2 frame
    private val acPayload = intArrayOf(0xCC, 0x0F, 0x45, 0x44, 0x01, 0x00, 0x00, 0x00)
    private val tl = intArrayOf(0x0B, 2, -1, 16)

    private fun box(type: Int, payload: IntArray): IntArray {
        val sum = type + payload.size + payload.sum()
        return intArrayOf(0x2E, type, payload.size) + payload + ((sum xor 0xFF) and 0xFF)
    }

    private fun feed(p: FrameParser, vararg chunks: IntArray): List<Frame> = chunks.flatMap { p.onChunk(it, 0) }

    private fun frame(type: Int, payload: IntArray) = Frame(type, payload, 0)

    private fun repeat(chunk: IntArray, n: Int) = Array(n) { chunk }

    @Test fun `whole frames decode`() {
        val p = FrameParser()
        val early = feed(p, *repeat(AC, 2))
        assertTrue(early.isEmpty())
        assertEquals(Shape.UNDECIDED, p.shape)
        val frames = p.onChunk(AC, 0)
        assertEquals(3, frames.size)
        assertEquals(Shape.BOX_2E, p.shape)
        frames.forEach {
            assertEquals(0x21, it.type)
            assertEquals(8, it.payload.size)
            assertEquals(acPayload.toList(), it.payload.toList())
        }
        assertEquals(0L, p.unparsedBytes)
    }

    @Test fun `a frame split across chunks is joined`() {
        val p = FrameParser()
        val got = feed(p, AC.copyOfRange(0, 5), AC.copyOfRange(5, 12), *repeat(AC, 19))
        assertEquals(20, got.size)
        assertEquals(frame(0x21, acPayload), got.first())
        assertEquals(0L, p.unparsedBytes)
    }

    @Test fun `a bad checksum is skipped and the next frame survives`() {
        val p = FrameParser()
        val bad = AC.copyOf().also { it[11] = 0x72 }
        val got = feed(p, bad, *repeat(AC, 20))
        assertEquals(20, got.size)
        got.forEach { assertEquals(frame(0x21, acPayload), it) }
        assertEquals(12L, p.unparsedBytes)
        assertEquals(mapOf(0x2E to 1), p.leadingBytes)
    }

    @Test fun `2E inside a payload does not break framing`() {
        val f = box(0x30, intArrayOf(0x2E, 0x01, 0x2E, 0x2E, 0x05))
        val p = FrameParser()
        val got = feed(p, *repeat(f, 20))
        assertEquals(20, got.size)
        got.forEach { assertEquals(frame(0x30, intArrayOf(0x2E, 0x01, 0x2E, 0x2E, 0x05)), it) }
        assertEquals(0L, p.unparsedBytes)
    }

    @Test fun `type-len chunks decode, signed`() {
        val p = FrameParser()
        val got = feed(p, *repeat(tl, 20))
        assertEquals(Shape.TYPE_LEN, p.shape)
        assertEquals(20, got.size)
        got.forEach {
            assertEquals(0x0B, it.type)
            assertEquals(listOf(255, 16), it.payload.toList())
        }
    }

    @Test fun `wrong length is counted, not guessed`() {
        val p = FrameParser()
        feed(p, *repeat(tl, 20))
        val got = p.onChunk(intArrayOf(0x0B, 3, 1, 2), 0)
        assertTrue(got.isEmpty())
        assertEquals(4L, p.unparsedBytes)
        assertEquals(mapOf(0x0B to 1), p.leadingBytes)
    }

    @Test fun `undecided holds at most the cap and keeps the newest frames`() {
        val p = FrameParser(maxHeldBytes = 100)
        for (i in 0 until 7) assertTrue(p.onChunk(intArrayOf(i, 20) + IntArray(20), 0).isEmpty())
        val got = p.onChunk(intArrayOf(7, 20) + IntArray(20), 0)
        assertEquals((3..7).toList(), got.map { it.type }) // 5 x 20 = 100; a 6th would be 120
        assertEquals(Shape.TYPE_LEN, p.shape)
    }

    @Test fun `an undecided box lane holds at most the cap and keeps the newest frames`() {
        val p = FrameParser(maxHeldBytes = 100)
        for (i in 0 until 2) assertTrue(p.onChunk(box(i, IntArray(40)), 0).isEmpty())
        val got = p.onChunk(box(2, IntArray(40)), 0)
        assertEquals(listOf(1, 2), got.map { it.type }) // 2 x 40 = 80; a 3rd would be 120
        assertEquals(Shape.BOX_2E, p.shape)
    }

    @Test fun `TYPE_LEN is decided at the eighth exact chunk and not before`() {
        val p = FrameParser()
        assertTrue(feed(p, *repeat(tl, 7)).isEmpty())
        assertEquals(Shape.UNDECIDED, p.shape)
        assertEquals(8, p.onChunk(tl, 0).size)
        assertEquals(Shape.TYPE_LEN, p.shape)
    }

    @Test fun `box wins when both framers reach their threshold on the same chunk`() {
        // 2E 21 <31 payload bytes> ck: a box frame, and also a valid type 0x2E, len 0x21 chunk
        val both = box(0x21, IntArray(31) { it })
        assertEquals(35, both.size)
        val p = FrameParser()
        assertTrue(feed(p, *repeat(tl, 5), *repeat(both, 2)).isEmpty())
        assertEquals(Shape.UNDECIDED, p.shape)
        val got = p.onChunk(both, 0) // the eighth type-len frame and the third box frame
        assertEquals(Shape.BOX_2E, p.shape)
        assertEquals(3, got.size)
        got.forEach { assertEquals(0x21, it.type); assertEquals(31, it.payload.size) }
    }

    @Test fun `the first framer to its threshold wins and returns only its own frames`() {
        val p = FrameParser()
        assertTrue(feed(p, *repeat(AC, 2)).isEmpty())
        val got = feed(p, *repeat(tl, 8))
        assertEquals(Shape.TYPE_LEN, p.shape)
        assertEquals(8, got.size)
        got.forEach { assertEquals(0x0B, it.type) }
    }

    @Test fun `a win drops the loser and everything held`() {
        val p = FrameParser()
        feed(p, *repeat(tl, 7), AC.copyOfRange(0, 5)) // seven type-len frames held, half a frame buffered
        assertTrue(reachable(p) > 0)
        feed(p, tl)
        assertEquals(Shape.TYPE_LEN, p.shape)
        assertEquals(0, reachable(p))

        val q = FrameParser()
        feed(q, *repeat(tl, 7), *repeat(AC, 2))
        assertTrue(reachable(q) > 0)
        feed(q, AC)
        assertEquals(Shape.BOX_2E, q.shape)
        assertEquals(0, reachable(q))
    }

    /** Frames, plus bytes of buffered chunk, that the parser still points at. */
    private fun reachable(root: Any): Int {
        val seen = IdentityHashMap<Any, Boolean>()
        fun walk(o: Any?): Int {
            if (o == null || seen.put(o, true) != null) return 0
            val ours = o.javaClass.name.startsWith("com.chrisuthe.")
            return when {
                o is Frame -> 1
                o is IntArray -> o.size
                o is Collection<*> -> o.sumOf { walk(it) }
                ours && o !is Enum<*> -> generateSequence<Class<*>>(o.javaClass) { it.superclass }
                    .takeWhile { it.name.startsWith("com.chrisuthe.") }
                    .flatMap { it.declaredFields.asSequence() }
                    .filter { !Modifier.isStatic(it.modifiers) && !it.type.isPrimitive }
                    .sumOf { it.isAccessible = true; walk(it.get(o)) }
                else -> 0
            }
        }
        return walk(root)
    }

    @Test fun `a frame carries the time of the chunk that completed it, also when held`() {
        val p = FrameParser()
        assertTrue(p.onChunk(AC, 100).isEmpty())
        assertTrue(p.onChunk(AC.copyOfRange(0, 5), 200).isEmpty())
        assertTrue(p.onChunk(AC.copyOfRange(5, 12), 300).isEmpty())
        assertEquals(listOf(100L, 300L, 400L), p.onChunk(AC, 400).map { it.atMs })
        assertEquals(listOf(500L), p.onChunk(AC, 500).map { it.atMs })

        val q = FrameParser()
        val got = (1L..8L).flatMap { q.onChunk(tl, it * 10) }
        assertEquals((1L..8L).map { it * 10 }, got.map { it.atMs })
        assertEquals(listOf(90L), q.onChunk(tl, 90).map { it.atMs })
    }

    @Test fun `arrival time is not part of equality`() {
        val a = Frame(1, intArrayOf(1, 2), 10)
        val b = Frame(1, intArrayOf(1, 2), 99)
        assertEquals(a, b)
        assertEquals(a.hashCode(), b.hashCode())
        assertEquals(10L, a.atMs)
    }

    @Test fun `public counts are zero while undecided and drop the losing framer`() {
        val p = FrameParser()
        feed(p, intArrayOf(1, 2, 3), *repeat(AC, 2))
        assertEquals(Shape.UNDECIDED, p.shape)
        assertEquals(0L, p.unparsedBytes)
        assertTrue(p.leadingBytes.isEmpty())
        p.onChunk(AC, 0)
        // the winner's three noise bytes; the type-len framer's rejected chunks are not counted
        assertEquals(3L, p.unparsedBytes)
        assertEquals(mapOf(1 to 1), p.leadingBytes)
    }

    @Test fun `box leading byte is the first of each run, across chunks`() {
        val p = FrameParser()
        feed(p, *repeat(AC, 20))
        p.onChunk(intArrayOf(9), 0)
        p.onChunk(intArrayOf(9, 7), 0)
        p.onChunk(AC, 0)
        p.onChunk(intArrayOf(4, 4), 0)
        p.onChunk(AC, 0)
        assertEquals(5L, p.unparsedBytes)
        assertEquals(mapOf(9 to 1, 4 to 1), p.leadingBytes)
    }

    @Test fun `a wrong long length does not swallow the frames behind it`() {
        val p = FrameParser()
        // 2E 21 FF wants 259 bytes; 22 frames (264 bytes) pass that point, the checksum rejects it
        val got = feed(p, intArrayOf(0x2E, 0x21, 0xFF), *repeat(AC, 22))
        assertEquals(22, got.size)
        assertEquals(3L, p.unparsedBytes)
    }

    @Test fun `leadingBytes never has more than 256 keys`() {
        val p = FrameParser()
        feed(p, *repeat(tl, 20))
        for (i in 0 until 1000) p.onChunk(intArrayOf(i, 200, 1), 0)
        assertEquals(256, p.leadingBytes.size)
    }

    @Test fun `a TYPE_LEN chunk without payload is unparsed and does not count towards deciding`() {
        val p = FrameParser()
        feed(p, *repeat(intArrayOf(5, 0), 20))
        assertEquals(Shape.UNDECIDED, p.shape)
        assertTrue(feed(p, *repeat(tl, 7)).isEmpty())
        assertEquals(Shape.UNDECIDED, p.shape)
        assertEquals(8, p.onChunk(tl, 0).size)
        val before = p.unparsedBytes
        assertTrue(p.onChunk(intArrayOf(5, 0), 0).isEmpty())
        assertEquals(before + 2, p.unparsedBytes)
    }

    @Test fun `a box frame without payload is still a frame`() {
        val p = FrameParser()
        assertEquals(listOf(frame(0x40, IntArray(0))), feed(p, *repeat(box(0x40, IntArray(0)), 3)).distinct())
        assertEquals(1, p.onChunk(box(0x40, IntArray(0)), 0).size)
    }

    @Test fun `short chunks of a decided TYPE_LEN stream count as unparsed but not as leading bytes`() {
        val p = FrameParser()
        feed(p, *repeat(tl, 8))
        for (c in listOf(intArrayOf(5), intArrayOf(6, 9), intArrayOf(7, 0))) assertTrue(p.onChunk(c, 0).isEmpty())
        assertEquals(5L, p.unparsedBytes)
        assertTrue(p.leadingBytes.isEmpty())
        p.onChunk(intArrayOf(8, 9, 9), 0)
        assertEquals(8L, p.unparsedBytes)
        assertEquals(mapOf(8 to 1), p.leadingBytes)
    }

    @Test fun `empty chunks are ignored`() {
        val p = FrameParser()
        feed(p, *repeat(AC, 2))
        assertTrue(p.onChunk(IntArray(0), 0).isEmpty())
        assertEquals(3, p.onChunk(AC, 0).size)
        assertEquals(Shape.BOX_2E, p.shape)
        assertTrue(p.onChunk(IntArray(0), 0).isEmpty())
        assertEquals(0L, p.unparsedBytes)
    }

    @Test fun `ints are masked with FF`() {
        val p = FrameParser()
        val signed = AC.map { if (it >= 0x80) it - 256 else it + 256 }.toIntArray()
        val got = feed(p, *repeat(signed, 20))
        assertEquals(20, got.size)
        assertEquals(frame(0x21, acPayload), got[0])
    }

    @Test fun `reset returns to the starting state`() {
        val p = FrameParser()
        feed(p, *repeat(AC, 20))
        p.onChunk(intArrayOf(5, 5), 0)
        p.onChunk(AC.copyOfRange(0, 5), 0) // half a frame left in the buffer
        p.reset()
        assertEquals(Shape.UNDECIDED, p.shape)
        assertEquals(0L, p.unparsedBytes)
        assertTrue(p.leadingBytes.isEmpty())
        // the stale half frame is gone: 20 clean frames decode with nothing unparsed
        val got = feed(p, *repeat(AC, 20))
        assertEquals(20, got.size)
        assertEquals(0L, p.unparsedBytes)
    }

    @Test fun `frames own their payload and compare by contents`() {
        val chunk = intArrayOf(0x0B, 2, 1, 2)
        val p = FrameParser()
        val got = feed(p, *repeat(chunk, 7)) + p.onChunk(chunk, 0)
        chunk[2] = 99
        assertEquals(listOf(1, 2), got[0].payload.toList())
        assertEquals(frame(1, intArrayOf(1, 2)), frame(1, intArrayOf(1, 2)))
        assertEquals(frame(1, intArrayOf(1, 2)).hashCode(), frame(1, intArrayOf(1, 2)).hashCode())
        assertNotEquals(frame(1, intArrayOf(1, 2)), frame(1, intArrayOf(1, 3)))
        assertNotEquals(frame(1, intArrayOf(1, 2)), frame(2, intArrayOf(1, 2)))
    }

    @Test fun `500 random frames cut at random points all come back in order`() {
        val rnd = Random(20261128)
        val frames = List(500) {
            val payload = IntArray(rnd.nextInt(0, 256)) { if (rnd.nextInt(4) == 0) 0x2E else rnd.nextInt(256) }
            frame(rnd.nextInt(256), payload)
        }
        val stream = frames.flatMap { box(it.type, it.payload).toList() }.toIntArray()
        val p = FrameParser()
        val got = ArrayList<Frame>()
        var pos = 0
        while (pos < stream.size) {
            val end = minOf(stream.size, pos + rnd.nextInt(1, 301))
            got += p.onChunk(stream.copyOfRange(pos, end), 0)
            pos = end
        }
        assertEquals(frames, got)
        assertEquals(Shape.BOX_2E, p.shape)
        assertEquals(0L, p.unparsedBytes)
    }
}
