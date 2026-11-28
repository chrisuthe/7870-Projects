package com.chrisuthe.carsurvey.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.Timeout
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

    private fun feed(p: FrameParser, vararg chunks: IntArray): List<Frame> = chunks.flatMap { p.onChunk(it) }

    private fun repeat(chunk: IntArray, n: Int) = Array(n) { chunk }

    @Test fun `whole frames decode`() {
        val p = FrameParser()
        val early = feed(p, *repeat(AC, 19))
        assertTrue(early.isEmpty())
        val frames = p.onChunk(AC)
        assertEquals(20, frames.size)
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
        assertEquals(Frame(0x21, acPayload), got.first())
        assertEquals(0L, p.unparsedBytes)
    }

    @Test fun `a bad checksum is skipped and the next frame survives`() {
        val p = FrameParser()
        val bad = AC.copyOf().also { it[11] = 0x72 }
        val got = feed(p, bad, *repeat(AC, 20))
        assertEquals(20, got.size)
        got.forEach { assertEquals(Frame(0x21, acPayload), it) }
        assertEquals(12L, p.unparsedBytes)
        assertEquals(mapOf(0x2E to 1), p.leadingBytes)
    }

    @Test fun `2E inside a payload does not break framing`() {
        val f = box(0x30, intArrayOf(0x2E, 0x01, 0x2E, 0x2E, 0x05))
        val p = FrameParser()
        val got = feed(p, *repeat(f, 20))
        assertEquals(20, got.size)
        got.forEach { assertEquals(Frame(0x30, intArrayOf(0x2E, 0x01, 0x2E, 0x2E, 0x05)), it) }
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
        val got = p.onChunk(intArrayOf(0x0B, 3, 1, 2))
        assertTrue(got.isEmpty())
        assertEquals(4L, p.unparsedBytes)
        assertEquals(mapOf(0x0B to 1), p.leadingBytes)
    }

    @Test fun `undecided holds at most the cap and keeps the newest frames`() {
        val p = FrameParser(maxHeldBytes = 100)
        for (i in 0 until 19) assertTrue(p.onChunk(box(i, acPayload)).isEmpty())
        val got = p.onChunk(box(19, acPayload))
        assertEquals((8..19).toList(), got.map { it.type }) // 12 x 8 = 96 <= 100; a 13th would be 104
        assertEquals(Shape.BOX_2E, p.shape)
    }

    @Test fun `noise never yields a frame in TYPE_LEN by luck of one`() {
        val p = FrameParser()
        assertTrue(feed(p, *repeat(tl, 19)).isEmpty())
        assertEquals(Shape.UNDECIDED, p.shape)
        assertEquals(20, p.onChunk(tl).size)
        assertEquals(Shape.TYPE_LEN, p.shape)
    }

    @Test fun `box wins when both framers reach 20 on the same chunk`() {
        // 2E 21 <31 payload bytes> ck: a box frame, and also a valid type 0x2E, len 0x21 chunk
        val both = box(0x21, IntArray(31) { it })
        assertEquals(35, both.size)
        val p = FrameParser()
        assertTrue(feed(p, *repeat(both, 19)).isEmpty())
        val got = p.onChunk(both)
        assertEquals(Shape.BOX_2E, p.shape)
        assertEquals(20, got.size)
        got.forEach { assertEquals(0x21, it.type); assertEquals(31, it.payload.size) }
    }

    @Test fun `the first framer to 20 wins and returns only its own frames`() {
        val p = FrameParser()
        assertTrue(feed(p, *repeat(AC, 10)).isEmpty())
        val got = feed(p, *repeat(tl, 20))
        assertEquals(Shape.TYPE_LEN, p.shape)
        assertEquals(20, got.size)
        got.forEach { assertEquals(0x0B, it.type) }
    }

    @Test fun `public counts are zero while undecided and drop the losing framer`() {
        val p = FrameParser()
        feed(p, intArrayOf(1, 2, 3), *repeat(AC, 19))
        assertEquals(Shape.UNDECIDED, p.shape)
        assertEquals(0L, p.unparsedBytes)
        assertTrue(p.leadingBytes.isEmpty())
        p.onChunk(AC)
        // the winner's three noise bytes; the type-len framer's rejected chunks are not counted
        assertEquals(3L, p.unparsedBytes)
        assertEquals(mapOf(1 to 1), p.leadingBytes)
    }

    @Test fun `box leading byte is the first of each run, across chunks`() {
        val p = FrameParser()
        feed(p, *repeat(AC, 20))
        p.onChunk(intArrayOf(9))
        p.onChunk(intArrayOf(9, 7))
        p.onChunk(AC)
        p.onChunk(intArrayOf(4, 4))
        p.onChunk(AC)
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
        for (i in 0 until 1000) p.onChunk(intArrayOf(i, 200, 1))
        assertEquals(256, p.leadingBytes.size)
    }

    @Test fun `empty chunks are ignored`() {
        val p = FrameParser()
        feed(p, *repeat(AC, 19))
        assertTrue(p.onChunk(IntArray(0)).isEmpty())
        assertEquals(20, p.onChunk(AC).size)
        assertEquals(Shape.BOX_2E, p.shape)
        assertTrue(p.onChunk(IntArray(0)).isEmpty())
        assertEquals(0L, p.unparsedBytes)
    }

    @Test fun `ints are masked with FF`() {
        val p = FrameParser()
        val signed = AC.map { if (it >= 0x80) it - 256 else it + 256 }.toIntArray()
        val got = feed(p, *repeat(signed, 20))
        assertEquals(20, got.size)
        assertEquals(Frame(0x21, acPayload), got[0])
    }

    @Test fun `reset returns to the starting state`() {
        val p = FrameParser()
        feed(p, *repeat(AC, 20))
        p.onChunk(intArrayOf(5, 5))
        p.onChunk(AC.copyOfRange(0, 5)) // half a frame left in the buffer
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
        val got = feed(p, *repeat(chunk, 19)) + p.onChunk(chunk)
        chunk[2] = 99
        assertEquals(listOf(1, 2), got[0].payload.toList())
        assertEquals(Frame(1, intArrayOf(1, 2)), Frame(1, intArrayOf(1, 2)))
        assertEquals(Frame(1, intArrayOf(1, 2)).hashCode(), Frame(1, intArrayOf(1, 2)).hashCode())
        assertNotEquals(Frame(1, intArrayOf(1, 2)), Frame(1, intArrayOf(1, 3)))
        assertNotEquals(Frame(1, intArrayOf(1, 2)), Frame(2, intArrayOf(1, 2)))
    }

    @Test fun `500 random frames cut at random points all come back in order`() {
        val rnd = Random(20261128)
        val frames = List(500) {
            val payload = IntArray(rnd.nextInt(0, 251)) { if (rnd.nextInt(4) == 0) 0x2E else rnd.nextInt(256) }
            Frame(rnd.nextInt(256), payload)
        }
        val stream = frames.flatMap { box(it.type, it.payload).toList() }.toIntArray()
        val p = FrameParser()
        val got = ArrayList<Frame>()
        var pos = 0
        while (pos < stream.size) {
            val end = minOf(stream.size, pos + rnd.nextInt(1, 301))
            got += p.onChunk(stream.copyOfRange(pos, end))
            pos = end
        }
        assertEquals(frames, got)
        assertEquals(Shape.BOX_2E, p.shape)
        assertEquals(0L, p.unparsedBytes)
    }
}
