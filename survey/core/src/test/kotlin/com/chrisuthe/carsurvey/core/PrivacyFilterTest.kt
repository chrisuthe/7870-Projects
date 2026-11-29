package com.chrisuthe.carsurvey.core

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.Timeout
import java.util.concurrent.TimeUnit

class PrivacyFilterTest {
    @get:Rule val timeout: Timeout = Timeout(30, TimeUnit.SECONDS)

    private val cts = 1507707 // base 379
    private val xp = 25
    private val unknown = 2687350
    private val TEXT = "Jane Doe 5551234567"

    /** Values that form no printable run. */
    private val plain = intArrayOf(1, 2, 3, 4, 5, 6, 7, 8, 9, 10)

    private fun bytes(s: String) = IntArray(s.length) { s[it].code }
    private fun utf16le(s: String) = s.flatMap { listOf(it.code and 0xFF, it.code shr 8) }.toIntArray()
    private fun utf16be(s: String) = s.flatMap { listOf(it.code shr 8, it.code and 0xFF) }.toIntArray()

    private fun box(type: Int, payload: IntArray): IntArray {
        val sum = type + payload.size + payload.sum()
        return intArrayOf(0x2E, type, payload.size) + payload + ((sum xor 0xFF) and 0xFF)
    }

    private fun tl(type: Int, payload: IntArray) = intArrayOf(type, payload.size) + payload

    private fun PrivacyFilter.raw(chunk: IntArray, code: Int = 1019, now: Long = 0) =
        onEvent(7, code, chunk, null, null, now)

    private fun PrivacyFilter.value(code: Int, ints: IntArray?, floats: FloatArray? = null, module: Int = 7) =
        onEvent(module, code, ints, floats, null, 0).single() as Record.Value

    /** A filter on [id] whose 1019 and 1052 already have a decided box shape. */
    private fun decided(id: Int?, fullRaw: Boolean = false): PrivacyFilter {
        val f = PrivacyFilter()
        id?.let { f.onId(it) }
        f.fullRaw = fullRaw
        for (code in listOf(1019, 1052)) repeat(3) { f.raw(box(0x7F, intArrayOf(0)), code) }
        return f
    }

    private fun PrivacyFilter.frame(type: Int, payload: IntArray, code: Int = 1019) =
        raw(box(type, payload), code).single() as Record.RawFrame

    // --- which events are kept -----------------------------------------------------------------

    @Test fun `events outside the table are dropped`() {
        val f = PrivacyFilter()
        for ((m, c) in listOf(2 to 1, 0 to 28, 0 to 35, 0 to 37, 0 to 49, 0 to 58, 4 to 0, 4 to 82, 7 to 207, 7 to 999, 7 to 1061, 8 to 61, 99 to 0)) {
            assertEquals("$m/$c", emptyList<Record>(), f.onEvent(m, c, intArrayOf(1), floatArrayOf(1f), arrayOf("x"), 0))
        }
        assertEquals(1, f.onEvent(0, 12, intArrayOf(1), null, null, 0).size)
    }

    @Test fun `phone number and text codes are dropped`() {
        for (id in listOf(null, unknown, cts, xp)) {
            val f = PrivacyFilter()
            id?.let { f.onId(it) }
            f.fullRaw = true
            for (code in listOf(115, 202)) {
                assertTrue(f.onEvent(7, code, intArrayOf(5, 5, 5), null, null, 0).isEmpty())
                assertTrue(f.onEvent(7, code, null, floatArrayOf(5f), null, 0).isEmpty())
                assertTrue(f.onEvent(7, code, null, null, arrayOf("5551234567"), 0).isEmpty())
                assertTrue(f.onEvent(7, code, null, null, null, 0).isEmpty())
            }
        }
        // the same numbers on another module are nothing special
        assertEquals(1, PrivacyFilter().onEvent(4, 115, intArrayOf(1), null, null, 0).size)
    }

    // --- strings -------------------------------------------------------------------------------

    @Test fun `module 7 strings become a length, 1005 survives`() {
        val f = PrivacyFilter()
        fun strings(code: Int, vararg s: String?) = (f.onEvent(7, code, null, null, s, 0).single() as Record.Value).strings
        assertEquals(listOf("<string 11 chars>"), strings(50, "hello world"))
        assertEquals(listOf("<string 11 chars>"), strings(1010, "hello world"))
        assertEquals(listOf("<string 5 chars>"), strings(1000, "18DRG"))
        assertEquals(listOf("18DRG"), strings(1005, "18DRG"))
        assertEquals(listOf("<string 0 chars>", "<null>", "<string 1 chars>"), strings(50, "", null, "x"))
        assertEquals(listOf("18DRG", "<null>"), strings(1005, "18DRG", null))
    }

    @Test fun `only MAIN 34 keeps its string on the other modules`() {
        val f = PrivacyFilter()
        fun strings(m: Int, c: Int) = (f.onEvent(m, c, null, null, arrayOf("V1.2 beta"), 0).single() as Record.Value).strings
        assertEquals(listOf("V1.2 beta"), strings(0, 34))
        for ((m, c) in listOf(0 to 33, 0 to 12, 1 to 34, 4 to 34, 8 to 34, 15 to 34, 7 to 34)) {
            assertEquals("$m/$c", listOf("<string 9 chars>"), strings(m, c))
        }
    }

    @Test fun `radio text becomes a length`() {
        val r = PrivacyFilter().onEvent(1, 20, intArrayOf(3), null, arrayOf("Jane's Radio", null), 7)
        assertEquals(listOf(Record.Value(1, 20, intArrayOf(3), null, listOf("<string 12 chars>", "<null>"), null, 7)), r)
    }

    // --- arrays --------------------------------------------------------------------------------

    @Test fun `unknown ids mask long value arrays`() {
        for (id in listOf(null, unknown)) {
            val f = PrivacyFilter()
            id?.let { f.onId(it) }
            f.fullRaw = true
            val masked = f.value(50, intArrayOf(1, 2, 3, 4, 5))
            assertNull(masked.ints)
            assertEquals("5 ints masked", masked.note)
            val kept = f.value(50, intArrayOf(1, 2, 3, 4))
            assertArrayEquals(intArrayOf(1, 2, 3, 4), kept.ints)
            assertNull(kept.note)
            val floats = f.value(50, null, FloatArray(5))
            assertNull(floats.floats)
            assertEquals("5 floats masked", floats.note)
            assertEquals(4, f.value(50, null, FloatArray(4)).floats!!.size)
        }
    }

    @Test fun `each array is masked on its own`() {
        val f = PrivacyFilter()
        val a = f.value(50, IntArray(6), FloatArray(4) { 2f })
        assertNull(a.ints)
        assertArrayEquals(FloatArray(4) { 2f }, a.floats, 0f)
        assertEquals("6 ints masked", a.note)
        val b = f.value(50, IntArray(6), FloatArray(7))
        assertNull(b.ints)
        assertNull(b.floats)
        assertEquals("6 ints masked, 7 floats masked", b.note)
    }

    @Test fun `known bases keep long arrays below 1000`() {
        for (id in listOf(cts, 1573243, xp, (77 shl 16) or 25)) {
            val f = PrivacyFilter().also { it.onId(id) }
            assertArrayEquals(IntArray(20) { it }, f.value(50, IntArray(20) { it }).ints)
            assertArrayEquals(FloatArray(9), f.value(50, null, FloatArray(9)).floats, 0f)
        }
        // the base must match, not the whole id or its high half
        val other = PrivacyFilter().also { it.onId((379 shl 16) or 1) }
        assertNull(other.value(50, IntArray(5)).ints)
    }

    @Test fun `codes of 1000 and up mask long arrays on every id`() {
        for (id in listOf(null, unknown, cts, xp)) {
            val f = PrivacyFilter()
            id?.let { f.onId(it) }
            f.fullRaw = true
            for (code in listOf(1000, 1005, 1031, 1018, 1020, 1051, 1053, 1060)) {
                val masked = f.value(code, IntArray(5), FloatArray(5))
                assertNull(masked.ints)
                assertNull(masked.floats)
                assertEquals("5 ints masked, 5 floats masked", masked.note)
                assertArrayEquals(IntArray(4), f.value(code, IntArray(4)).ints)
            }
        }
    }

    @Test fun `other modules keep their arrays`() {
        val f = PrivacyFilter().also { it.onId(unknown) }
        for ((m, c) in listOf(0 to 12, 1 to 3, 4 to 5, 8 to 500, 15 to 1)) {
            val v = f.value(c, IntArray(40) { it }, FloatArray(40), module = m)
            assertArrayEquals(IntArray(40) { it }, v.ints)
            assertEquals(40, v.floats!!.size)
            assertNull(v.note)
        }
    }

    @Test fun `a value carries what came and when`() {
        assertEquals(
            listOf(Record.Value(7, 27, intArrayOf(200), floatArrayOf(1.5f), null, null, 1234)),
            PrivacyFilter().onEvent(7, 27, intArrayOf(200), floatArrayOf(1.5f), null, 1234),
        )
    }

    @Test fun `records own copies of their arrays`() {
        val f = PrivacyFilter().also { it.onId(cts) }
        val ints = intArrayOf(1, 2)
        val floats = floatArrayOf(1f)
        val strings = arrayOf("x")
        val v = f.onEvent(7, 27, ints, floats, strings, 0).single() as Record.Value
        ints[0] = 99
        floats[0] = 99f
        strings[0] = "long enough to show"
        assertEquals(listOf(1, 2), v.ints!!.toList())
        assertEquals(listOf(1f), v.floats!!.toList())
        assertEquals(listOf("<string 1 chars>"), v.strings)

        val g = decided(cts)
        val chunk = box(0x40, intArrayOf(1, 2))
        val r = g.raw(chunk).single() as Record.RawFrame
        chunk[3] = 99
        assertEquals(listOf(1, 2), r.payload!!.toList())
        r.payload[0] = 77 // a careless reader must not disturb what `changed` compares with
        assertFalse((g.raw(box(0x40, intArrayOf(1, 2))).single() as Record.RawFrame).changed)
    }

    @Test fun `records compare by content`() {
        fun v() = Record.Value(7, 1, intArrayOf(1), floatArrayOf(2f), listOf("a"), "n", 5)
        assertEquals(v(), v())
        assertEquals(v().hashCode(), v().hashCode())
        for (other in listOf(
            v().copy(module = 8), v().copy(code = 2), v().copy(ints = intArrayOf(2)), v().copy(ints = null),
            v().copy(floats = floatArrayOf(3f)), v().copy(floats = null), v().copy(strings = null), v().copy(note = null), v().copy(atMs = 6),
        )) assertNotEquals(v(), other)

        fun r() = Record.RawFrame(1019, 0x40, 1, intArrayOf(1), true, 5)
        assertEquals(r(), r())
        assertEquals(r().hashCode(), r().hashCode())
        for (other in listOf(
            r().copy(code = 1052), r().copy(type = 1), r().copy(len = 2), r().copy(payload = intArrayOf(2)), r().copy(payload = null), r().copy(changed = false), r().copy(atMs = 6),
        )) assertNotEquals(r(), other)
    }

    // --- raw frames ----------------------------------------------------------------------------

    @Test fun `raw bytes never appear as a Value`() {
        for (id in listOf(null, unknown, cts, xp)) for (code in listOf(1019, 1052)) {
            val f = PrivacyFilter()
            id?.let { f.onId(it) }
            f.fullRaw = true
            val rnd = kotlin.random.Random(7)
            repeat(300) {
                val noise = IntArray(rnd.nextInt(0, 40)) { rnd.nextInt(-128, 256) }
                val got = f.onEvent(7, code, noise, floatArrayOf(5f, 6f), arrayOf("Jane Doe"), 0)
                assertTrue(got.none { it is Record.Value })
            }
            assertTrue(f.onEvent(7, code, null, floatArrayOf(5f), arrayOf("Jane Doe"), 0).isEmpty())
        }
    }

    @Test fun `floats and strings beside raw frames are ignored`() {
        val f = decided(cts)
        val got = f.onEvent(7, 1019, box(0x40, plain), floatArrayOf(5f), arrayOf("Jane Doe"), 9)
        assertEquals(listOf(Record.RawFrame(1019, 0x40, 10, plain, true, 9)), got)
    }

    @Test fun `a frame keeps the time it arrived, also when it was held`() {
        val f = PrivacyFilter().also { it.onId(cts) }
        assertTrue(f.raw(box(1, plain), now = 10).isEmpty())
        assertTrue(f.raw(box(2, plain), now = 20).isEmpty())
        assertEquals(listOf(10L, 20L, 30L), f.raw(box(3, plain), now = 30).map { (it as Record.RawFrame).atMs })
    }

    @Test fun `type 08 and 64 keep only type and length on known bases`() {
        for (id in listOf(cts, xp)) for (fullRaw in listOf(false, true)) {
            val f = decided(id, fullRaw)
            for (type in listOf(0x08, 0x64)) {
                assertEquals(Record.RawFrame(1019, type, 10, null, true, 0), f.frame(type, plain))
            }
            assertEquals(Record.RawFrame(1019, 0x65, 10, plain, true, 0), f.frame(0x65, plain))
        }
    }

    @Test fun `type 30 is kept whole on known bases only`() {
        val version = bytes("18DRG-20230901-V2")
        for (id in listOf(cts, 1573243, xp)) for (fullRaw in listOf(false, true)) {
            val f = decided(id, fullRaw)
            assertEquals(Record.RawFrame(1019, 0x30, version.size, version, true, 0), f.frame(0x30, version))
        }
        for (id in listOf(null, unknown)) {
            val f = decided(id)
            assertEquals(Record.RawFrame(1019, 0x30, version.size, null, true, 0), f.frame(0x30, version))
            assertEquals(Record.RawFrame(1019, 0x30, 10, null, true, 0), f.frame(0x30, plain))
        }
        val full = decided(unknown, fullRaw = true)
        assertEquals(Record.RawFrame(1019, 0x30, version.size, null, true, 0), full.frame(0x30, version))
        assertEquals(Record.RawFrame(1019, 0x30, 10, plain, true, 0), full.frame(0x30, plain))
    }

    @Test fun `a frame says which code it came on`() {
        val f = decided(cts)
        for (code in listOf(1019, 1052)) assertEquals(code, f.frame(0x40, plain, code).code)
    }

    @Test fun `unknown ids keep only type, length and changed`() {
        for (id in listOf(null, unknown)) {
            val f = decided(id)
            assertEquals(Record.RawFrame(1019, 0x40, 10, null, true, 0), f.frame(0x40, plain))
            assertEquals(Record.RawFrame(1019, 0x40, 10, null, false, 0), f.frame(0x40, plain))
        }
    }

    @Test fun `known bases write frames whole`() {
        for (id in listOf(cts, 1573243, xp)) {
            val f = decided(id)
            assertEquals(Record.RawFrame(1019, 0x40, 10, plain, true, 0), f.frame(0x40, plain))
        }
    }

    @Test fun `fullRaw writes frames whole except 08`() {
        val f = decided(unknown, fullRaw = true)
        assertEquals(Record.RawFrame(1019, 0x40, 10, plain, true, 0), f.frame(0x40, plain))
        assertEquals(Record.RawFrame(1019, 0x64, 10, plain, true, 0), f.frame(0x64, plain))
        assertEquals(Record.RawFrame(1019, 0x08, 10, null, true, 0), f.frame(0x08, plain))
        f.fullRaw = false
        assertNull(f.frame(0x40, plain).payload)
    }

    @Test fun `changed compares the real payload per type and per code`() {
        for (id in listOf(cts, unknown)) {
            val f = decided(id)
            fun changed(type: Int, vararg p: Int, code: Int = 1019) = f.frame(type, p, code).changed
            assertTrue(changed(0x40, 1))
            assertFalse(changed(0x40, 1))
            assertTrue(changed(0x41, 1)) // another type has its own memory
            assertFalse(changed(0x40, 1))
            assertTrue(changed(0x40, 2))
            assertTrue(changed(0x40, 1))
            assertTrue(changed(0x40, 1, code = 1052)) // and so does the other code
            assertFalse(changed(0x40, 1, code = 1052))
            assertFalse(changed(0x40, 1))
            assertTrue(changed(0x08, 1)) // masked payloads are compared too
            assertFalse(changed(0x08, 1))
            assertTrue(changed(0x08, 2))
            assertTrue(changed(0x40)) // an empty payload differs from a full one
            assertFalse(changed(0x40))
        }
    }

    @Test fun `eight printable ASCII or UTF-16 characters mask the payload everywhere`() {
        val seven = "Jane Do"
        val eight = "Jane Doe"
        for ((id, fullRaw) in listOf(cts to false, xp to false, unknown to true)) {
            val f = decided(id, fullRaw)
            for (bytes in listOf(bytes(seven), utf16le(seven), utf16be(seven), intArrayOf(0) + bytes(seven) + 0)) {
                assertArrayEquals(bytes, f.frame(0x40, bytes).payload)
            }
            for (bytes in listOf(bytes(eight), utf16le(eight), utf16be(eight), intArrayOf(1, 2, 3) + bytes(eight) + 0, intArrayOf(1) + utf16le(eight))) {
                val r = f.frame(0x40, bytes)
                assertNull(r.payload)
                assertEquals(bytes.size, r.len)
                val version = f.frame(0x30, bytes).payload
                if (id == cts || id == xp) assertArrayEquals("type 30 is exempt", bytes, version) else assertNull(version)
            }
        }
    }

    @Test fun `1019 and 1052 do not share a parser`() {
        val f = decided(cts)
        val b = box(0x40, plain)
        assertTrue(f.raw(b.copyOfRange(0, 6), 1019).isEmpty())
        assertTrue(f.raw(b.copyOfRange(6, b.size), 1052).isEmpty())
        assertEquals(1, f.raw(b.copyOfRange(6, b.size), 1019).size)

        val g = PrivacyFilter().also { it.onId(cts) }
        repeat(2) { assertTrue(g.raw(b, 1019).isEmpty()) }
        repeat(2) { assertTrue(g.raw(b, 1052).isEmpty()) }
        assertEquals(3, g.raw(b, 1052).size)
        assertEquals(3, g.raw(b, 1019).size)
    }

    @Test fun `both raw shapes decode`() {
        val f = PrivacyFilter().also { it.onId(cts) }
        repeat(7) { assertTrue(f.raw(tl(0x40, plain)).isEmpty()) }
        assertEquals(8, f.raw(tl(0x40, plain)).size)
        val v = f.raw(intArrayOf(0x41, 2, -1, 16)).single()
        assertEquals(Record.RawFrame(1019, 0x41, 2, intArrayOf(255, 16), true, 0), v)
    }

    // --- ids and connections -------------------------------------------------------------------

    @Test fun `a changed id forgets fullRaw`() {
        val f = decided(unknown, fullRaw = true)
        assertEquals(10, f.frame(0x40, plain).payload!!.size)
        f.onId(25 or (3 shl 16))
        assertFalse(f.fullRaw)
        f.fullRaw = true
        f.onId(unknown)
        assertFalse(f.fullRaw)
        repeat(2) { f.raw(box(0x40, plain)) }
        val after = f.raw(box(0x40, plain)).map { it as Record.RawFrame }
        assertEquals(3, after.size)
        assertTrue(after.all { it.payload == null })
    }

    @Test fun `the first id counts as a change and forgets fullRaw`() {
        val f = PrivacyFilter()
        f.fullRaw = true
        f.onId(unknown)
        assertFalse(f.fullRaw)
    }

    @Test fun `changing fullRaw drops what an undecided parser holds`() {
        for (code in listOf(1019, 1052)) for (before in listOf(false, true)) {
            val f = PrivacyFilter().also { it.onId(unknown) }
            f.fullRaw = before
            repeat(2) { f.raw(box(0x40, plain), code) }
            f.raw(box(0x40, plain).copyOfRange(0, 6), code) // and half a frame
            f.fullRaw = !before
            assertTrue(f.raw(box(0x41, plain), code).isEmpty())
            assertTrue(f.raw(box(0x42, plain), code).isEmpty())
            val got = f.raw(box(0x43, plain), code).map { it as Record.RawFrame }
            assertEquals(listOf(0x41, 0x42, 0x43), got.map { it.type })
            assertTrue(got.all { (it.payload != null) == !before })
            assertEquals("the counts stay", 6L, f.rawSummary()!!.sources.getValue(code).chunks)
        }
    }

    @Test fun `setting fullRaw to what it is changes nothing`() {
        for (value in listOf(false, true)) {
            val f = PrivacyFilter().also { it.onId(unknown) }
            f.fullRaw = value
            repeat(2) { f.raw(box(0x40, plain)) }
            f.fullRaw = value
            assertEquals(3, f.raw(box(0x40, plain)).size)
        }
    }

    @Test fun `changing fullRaw leaves a decided parser alone`() {
        val f = decided(unknown)
        assertTrue(f.frame(0x40, plain).changed)
        val b = box(0x40, plain)
        f.raw(b.copyOfRange(0, 6))
        f.fullRaw = true
        assertEquals(listOf(Record.RawFrame(1019, 0x40, 10, plain, false, 0)), f.raw(b.copyOfRange(6, b.size)))
        assertEquals(Shape.BOX_2E, f.rawSummary()!!.sources.getValue(1019).shape)
    }

    @Test fun `changing fullRaw resets only the undecided one of the two parsers`() {
        val f = PrivacyFilter().also { it.onId(unknown) }
        repeat(3) { f.raw(box(0x40, plain), 1019) }
        repeat(2) { f.raw(box(0x40, plain), 1052) }
        f.fullRaw = true
        assertEquals(1, f.raw(box(0x40, plain), 1019).size)
        assertTrue(f.raw(box(0x40, plain), 1052).isEmpty())
    }

    @Test fun `the same id again changes nothing`() {
        val f = decided(unknown, fullRaw = true)
        assertTrue(f.frame(0x40, plain).changed)
        val before = f.rawSummary()
        assertTrue(f.onId(unknown).isEmpty())
        assertTrue(f.fullRaw)
        assertEquals(before, f.rawSummary())
        assertFalse(f.frame(0x40, plain).changed)
    }

    @Test fun `ids of zero or below are ignored`() {
        val f = decided(cts)
        f.fullRaw = true
        for (id in listOf(0, -1, Int.MIN_VALUE)) assertTrue(f.onId(id).isEmpty())
        assertTrue(f.fullRaw)
        assertArrayEquals(plain, f.frame(0x40, plain).payload) // still on the known id
        assertTrue(f.onId(cts).isEmpty())
    }

    @Test fun `a changed id resets parser, changed memory and summary, and returns the old summary`() {
        val f = decided(cts)
        f.frame(0x40, plain)
        val before = f.rawSummary()
        assertEquals(listOf(before), f.onId(unknown))
        assertNull(f.rawSummary())
        assertTrue(f.raw(box(0x40, plain)).isEmpty()) // undecided again
        f.raw(box(0x41, plain))
        val got = f.raw(box(0x42, plain)).map { it as Record.RawFrame }
        assertEquals(listOf(true, true, true), got.map { it.changed })
        assertTrue(got.all { it.payload == null })
    }

    @Test fun `onConnected resets and returns the summary, and fullRaw keeps its value`() {
        for (code in listOf(1019, 1052)) for (full in listOf(false, true)) {
            val f = PrivacyFilter().also { it.onId(unknown) }
            f.fullRaw = full
            repeat(3) { f.raw(box(0x40, plain), code) }
            val before = f.rawSummary()
            assertEquals(listOf(before), f.onConnected())
            assertEquals(full, f.fullRaw)
            assertNull(f.rawSummary())
            assertTrue(f.onConnected().isEmpty())
            val got = (1..3).flatMap { f.raw(box(0x40, plain), code) }.map { it as Record.RawFrame }
            assertEquals(listOf(true, false, false), got.map { it.changed })
        }
    }

    /** What [f] writes of a long value, a frame and a version frame while no id counts: nothing whole. */
    private fun assertJudgedUnknown(f: PrivacyFilter) {
        assertNull(f.value(50, IntArray(20)).ints)
        assertNull(f.value(50, null, FloatArray(20)).floats)
        for (code in listOf(1019, 1052)) {
            val frames = listOf(box(0x40, plain), box(0x30, plain), box(0x41, plain), box(0x40, plain)).flatMap { f.raw(it, code) }
            assertEquals(4, frames.size)
            assertTrue(frames.toString(), frames.all { (it as Record.RawFrame).payload == null })
        }
    }

    private fun assertFramesWhole(f: PrivacyFilter) {
        for (code in listOf(1019, 1052)) {
            assertTrue(f.raw(box(0x40, plain), code).isEmpty())
            assertTrue(f.raw(box(0x40, plain), code).isEmpty())
            val got = f.raw(box(0x40, plain), code).map { it as Record.RawFrame }
            assertEquals(3, got.size)
            assertEquals(listOf(true, false, false), got.map { it.changed })
            got.forEach { assertArrayEquals(plain, it.payload) }
        }
    }

    @Test fun `after a reconnect a known id counts for nothing until it is reported`() {
        for (id in listOf(cts, xp)) {
            val f = decided(id)
            f.onConnected()
            assertJudgedUnknown(f)
            f.onId(id)
            assertEquals(20, f.value(50, IntArray(20)).ints!!.size)
            assertFramesWhole(f)
        }
    }

    @Test fun `after a reconnect the tick counts for nothing until the id is reported`() {
        val f = decided(unknown, fullRaw = true)
        f.onConnected()
        assertJudgedUnknown(f)
        f.onId(unknown)
        assertTrue(f.fullRaw)
        assertFramesWhole(f)
    }

    @Test fun `the tick counts for nothing before the first id`() {
        val f = PrivacyFilter()
        f.fullRaw = true
        assertJudgedUnknown(f)
    }

    @Test fun `an id report of 0 after a reconnect confirms nothing`() {
        for ((id, full) in listOf(cts to false, unknown to true)) {
            val f = decided(id, full)
            f.onConnected()
            for (bad in listOf(0, -1)) assertTrue(f.onId(bad).isEmpty())
            assertJudgedUnknown(f)
            f.onId(id)
            assertFramesWhole(f)
        }
    }

    @Test fun `a different id after a reconnect brings its own rules and no tick`() {
        val f = decided(unknown, fullRaw = true)
        f.onConnected()
        f.onId(unknown + (1 shl 16))
        assertFalse(f.fullRaw)
        assertJudgedUnknown(f)

        val g = decided(cts)
        g.onConnected()
        g.onId(unknown)
        assertJudgedUnknown(g)

        val h = decided(unknown)
        h.onConnected()
        assertJudgedUnknown(h)
        h.onId(xp)
        assertFramesWhole(h)
    }

    @Test fun `confirming the same id drops held frames, half frames and the decided shape`() {
        for ((id, full) in listOf(cts to false, unknown to true)) {
            val b = box(0x40, plain)
            val held = decided(id, full)
            held.onConnected()
            repeat(2) { held.raw(b) }
            held.onId(id)
            assertFramesWhole(held)

            val half = decided(id, full)
            half.onConnected()
            repeat(3) { half.raw(b) } // decided
            half.raw(b.copyOfRange(0, 6))
            half.onId(id)
            assertTrue(half.raw(b.copyOfRange(6, b.size)).isEmpty())
            assertFramesWhole(half)
        }
    }

    @Test fun `confirming the same id returns what it forgets, or nothing, and only once`() {
        val f = decided(cts)
        f.onConnected()
        assertTrue(f.onId(cts).isEmpty())
        f.onConnected()
        f.raw(box(0x40, plain))
        val before = f.rawSummary()
        assertEquals(listOf(before), f.onId(cts))
        assertNull(f.rawSummary())
        f.raw(box(0x40, plain))
        assertTrue(f.onId(cts).isEmpty())
        assertEquals(1L, f.rawSummary()!!.sources.getValue(1019).chunks)
    }

    @Test fun `frames from before the first id never come back whole`() {
        val f = PrivacyFilter()
        for (t in 1..2) assertTrue(f.raw(box(t, plain)).isEmpty())
        val got = f.onId(cts) + (3..5).flatMap { f.raw(box(it, plain)) }
        assertEquals(listOf(3, 4, 5), got.filterIsInstance<Record.RawFrame>().map { it.type })
        assertTrue(got.filterIsInstance<Record.RawFrame>().all { it.payload.contentEquals(plain) })
    }

    @Test fun `a text type wins over the version type`() {
        assertEquals(false, KnownHandler(setOf(0x30), 0x30).whole(0x30))
        val h = KnownHandler(setOf(0x08, 0x64), 0x30)
        assertEquals(true, h.whole(0x30))
        assertEquals(false, h.whole(0x64))
        assertNull(h.whole(0x40))
    }

    @Test fun `the summary's leading bytes ignore short chunks of a decided type-len stream`() {
        val f = PrivacyFilter()
        repeat(8) { f.raw(tl(0x0B, intArrayOf(1))) }
        for (b in utf16le(TEXT).toList().chunked(2)) f.raw(b.toIntArray())
        for (c in TEXT) f.raw(intArrayOf(c.code))
        val s = f.rawSummary()!!.sources.getValue(1019)
        assertEquals(Shape.TYPE_LEN, s.shape)
        assertEquals(57L, s.unparsedBytes)
        assertEquals(emptyMap<Int, Int>(), s.leadingBytes)
    }

    @Test fun `a half frame does not survive a reset`() {
        val f = decided(cts)
        val b = box(0x40, plain)
        f.raw(b.copyOfRange(0, 6))
        f.onConnected()
        val got = listOf(b.copyOfRange(6, b.size), b, b, b).flatMap { f.raw(it) }
        assertEquals(3, got.size)
    }

    @Test fun `nothing is lost when there is no summary to return`() {
        val f = PrivacyFilter()
        assertTrue(f.onConnected().isEmpty())
        assertTrue(f.onId(cts).isEmpty())
        assertTrue(f.onId(unknown).isEmpty())
    }

    // --- the raw summary -----------------------------------------------------------------------

    @Test fun `the summary counts each code's chunks`() {
        val f = PrivacyFilter()
        assertNull(f.rawSummary())
        f.onEvent(7, 1019, IntArray(0), null, null, 0)
        f.onEvent(7, 1019, null, null, null, 0)
        f.onEvent(7, 1010, intArrayOf(1), null, null, 0)
        assertNull(f.rawSummary())

        f.raw(intArrayOf(-1, 200, 3))
        val one = RawSource(1, 3, Shape.UNDECIDED, 0, emptyMap(), mapOf(3 to 1), emptyMap())
        assertEquals(Record.RawSummary(mapOf(1019 to one)), f.rawSummary())
        repeat(8) { f.raw(tl(0x0B, intArrayOf(1, 2))) }
        f.raw(intArrayOf(0x0C, 9, 1))
        f.raw(box(0x40, intArrayOf(7)), 1052)
        val a = RawSource(
            chunks = 10, bytes = 3 + 8 * 4 + 3, shape = Shape.TYPE_LEN, unparsedBytes = 6,
            leadingBytes = mapOf(255 to 1, 0x0C to 1), sizes = mapOf(3 to 2, 4 to 8),
            firstBytes = mapOf(255 to 1, 0x0B to 8, 0x0C to 1),
        )
        val b = RawSource(1, 5, Shape.UNDECIDED, 0, emptyMap(), mapOf(5 to 1), emptyMap())
        val want = Record.RawSummary(mapOf(1019 to a, 1052 to b))
        assertEquals(want, f.rawSummary())
        assertEquals("reading it does not reset it", want, f.rawSummary())
    }

    @Test fun `the summary of a code alone is only that code`() {
        val f = PrivacyFilter()
        f.raw(intArrayOf(1), 1052)
        assertEquals(setOf(1052), f.rawSummary()!!.sources.keys)
    }

    @Test fun `a taken summary does not change afterwards`() {
        val f = PrivacyFilter()
        f.raw(intArrayOf(1))
        val s = f.rawSummary()!!
        val copy = s.toString()
        repeat(10) { f.raw(intArrayOf(2, 0)) }
        f.onConnected()
        assertEquals(copy, s.toString())
    }

    @Test fun `the summary holds at most 64 sizes and the rest under -1`() {
        val f = PrivacyFilter()
        for (n in 1..70) f.raw(IntArray(n) { 9 })
        f.raw(IntArray(5) { 9 })
        f.raw(IntArray(70) { 9 })
        val sizes = f.rawSummary()!!.sources.getValue(1019).sizes
        assertEquals((1..64).toSet() + -1, sizes.keys)
        assertEquals(2, sizes[5])
        assertEquals(7, sizes[-1])
        val g = PrivacyFilter()
        for (n in 1..64) g.raw(IntArray(n) { 9 })
        assertEquals((1..64).toSet(), g.rawSummary()!!.sources.getValue(1019).sizes.keys)
    }

    @Test fun `the summary shows no order of arrival`() {
        val f = PrivacyFilter()
        for (c in TEXT) f.raw(intArrayOf(c.code, 0, 0))
        val s = f.rawSummary()!!.sources.getValue(1019)
        assertEquals(s.firstBytes.keys.sorted(), s.firstBytes.keys.toList())
        val g = PrivacyFilter()
        repeat(8) { g.raw(tl(0x0B, intArrayOf(1))) }
        for (b in listOf(20, 5, 250, 4, 100)) g.raw(IntArray(b / 4 + 3) { 0 }.also { it[0] = b })
        val t = g.rawSummary()!!.sources.getValue(1019)
        assertEquals(Shape.TYPE_LEN, t.shape)
        for (keys in listOf(t.leadingBytes.keys, t.sizes.keys, t.firstBytes.keys)) assertEquals(keys.sorted(), keys.toList())
        assertEquals(listOf(4, 5, 20, 100, 250), t.leadingBytes.keys.toList())
    }

    @Test fun `a code with fewer than 8 chunks has no byte histograms`() {
        for (code in listOf(1019, 1052)) {
            val other = if (code == 1019) 1052 else 1019
            val f = PrivacyFilter()
            fun of(c: Int) = f.rawSummary()!!.sources.getValue(c)
            repeat(3) { f.raw(box(0x40, plain), code) }
            repeat(4) { f.raw(intArrayOf(9, 9, 9), code) }
            repeat(20) { f.raw(intArrayOf(5, 5, 5), other) } // the other code's chunks do not count here
            val seven = of(code)
            assertEquals(emptyMap<Int, Int>(), seven.firstBytes)
            assertEquals(emptyMap<Int, Int>(), seven.leadingBytes)
            assertEquals(mapOf(5 to 20), of(other).firstBytes)
            assertEquals(7L, seven.chunks)
            assertEquals(3L * 14 + 12, seven.bytes)
            assertEquals(mapOf(3 to 4, 14 to 3), seven.sizes)
            assertEquals(Shape.BOX_2E, seven.shape)
            assertEquals(12L, seven.unparsedBytes)

            f.raw(box(0x40, plain), code)
            val eight = of(code)
            assertEquals(mapOf(0x2E to 4, 9 to 4), eight.firstBytes)
            assertEquals(mapOf(9 to 1), eight.leadingBytes)
        }
    }

    @Test fun `a confirmation's summary of one or two chunks names no byte`() {
        for (n in 1..2) {
            val f = decided(cts)
            f.onConnected()
            repeat(n) { f.raw(intArrayOf(9, 9, 9)) }
            val s = (f.onId(cts).single() as Record.RawSummary).sources.getValue(1019)
            assertEquals(n.toLong(), s.chunks)
            assertEquals(emptyMap<Int, Int>(), s.firstBytes)
            assertEquals(emptyMap<Int, Int>(), s.leadingBytes)
        }
    }

    @Test fun `first bytes ignore chunks of fewer than 3 bytes`() {
        val f = PrivacyFilter()
        for (c in TEXT) f.raw(intArrayOf(c.code))
        for (c in TEXT) f.raw(intArrayOf(c.code, 9))
        val short = f.rawSummary()!!.sources.getValue(1019)
        assertEquals(38L, short.chunks)
        assertEquals(57L, short.bytes)
        assertEquals(mapOf(1 to 19, 2 to 19), short.sizes)
        assertEquals(emptyMap<Int, Int>(), short.firstBytes)
        f.raw(intArrayOf(7, 9, 9))
        assertEquals(mapOf(7 to 1), f.rawSummary()!!.sources.getValue(1019).firstBytes)
    }

    @Test fun `the summary carries no byte but the first of a chunk`() {
        val f = PrivacyFilter()
        for (code in listOf(1019, 1052)) repeat(20) { f.raw(intArrayOf(1, 171, 172, 173, 174), code) }
        repeat(8) { f.raw(tl(0x0B, intArrayOf(171, 172))) }
        repeat(20) { f.raw(intArrayOf(1, 171, 172, 173, 174)) }
        val text = f.rawSummary().toString()
        for (secret in 171..174) assertFalse(text, Regex("(?<!\\d)$secret(?!\\d)").containsMatchIn(text))
    }

    // --- properties ----------------------------------------------------------------------------

    @Test fun `properties`() {
        val f = PrivacyFilter()
        for (name in listOf(
            "ro.fyt.canbus_id", "persist.syu.isshowouttemp", "persist.fyt.keyboard", "ro.build.id", "ro.board.platform",
            "ro.product.model", "ro.boot.verifiedbootstate", "RO.Boot.VerifiedBootState", "RO.BUILD.ID",
            "persist.lsec.x", "sys.fyt.x", "persist.syu.sns", "ro.fyt.btx", "ro.fyt.wifidirect",
        )) assertTrue(name, f.property(name))
        for (name in listOf(
            "ro.fyt.serialno", "persist.syu.bt.name", "ro.product.mac_addr", "gsm.sim.state", "persist.fyt.wifi",
            "ro.fyt.SerialNo", "PERSIST.SYU.BT.NAME", "", "ro", "ro.build", "ro.buildx.id", "xro.build.id", "ro.serialno",
            "ro.boot.verifiedbootstate.x", "ro.boot.verifiedbootstate2", "ro.boot.serialno", "ro.boot.other",
            "net.hostname", "persist.sys.fyt.x",
        )) assertFalse(name, f.property(name))
        for (word in listOf("serial", "serialno", "sn", "imei", "mac", "addr", "address", "pass", "password", "key", "token", "wifi", "bt")) {
            for (name in listOf("ro.fyt.$word", "ro.fyt.x.$word.y", "ro.fyt.x_$word", "ro.fyt.${word}_x", "ro.fyt.${word.uppercase()}")) {
                assertFalse(name, f.property(name))
            }
            assertTrue(f.property("ro.fyt.x${word}x"))
        }
    }

    // --- the sweep -----------------------------------------------------------------------------

    /** Fails if [n], read as bytes, UTF-16 bytes or code units, holds 8 consecutive characters of [TEXT]. */
    private fun assertNoText(what: String, n: List<Int>) {
        val texts = ArrayList<String>()
        texts += String(CharArray(n.size) { n[it].toChar() })
        for (start in 0..1) {
            val pairs = n.drop(start).chunked(2).filter { it.size == 2 }
            texts += String(CharArray(pairs.size) { (pairs[it][0] or (pairs[it][1] shl 8)).toChar() })
            texts += String(CharArray(pairs.size) { ((pairs[it][0] shl 8) or pairs[it][1]).toChar() })
        }
        assertNoWindow(what, texts)
    }

    private fun assertNoWindow(what: String, texts: List<String>) {
        for (window in TEXT.windowed(8)) for (t in texts) assertFalse("$what leaks \"$window\" in $t", window in t)
    }

    private fun assertNoLeak(what: String, r: Record) {
        assertNoWindow(what, listOf(r.toString()))
        when (r) {
            is Record.Value -> listOfNotNull(r.ints?.toList(), r.floats?.map { it.toInt() })
            is Record.RawFrame -> listOfNotNull(r.payload?.toList())
            is Record.RawSummary -> r.sources.values.flatMap { s ->
                listOf(s.leadingBytes, s.sizes, s.firstBytes).flatMap { listOf(it.keys.toList(), it.values.toList()) }
            }
        }.forEach { assertNoText(what, it) }
    }

    /** Also looks across [all] in order: text spread over the types, lengths and payloads of many records. */
    private fun assertNoLeakInOrder(what: String, all: List<Record>) {
        all.forEach { assertNoLeak(what, it) }
        val frames = all.filterIsInstance<Record.RawFrame>()
        val values = all.filterIsInstance<Record.Value>()
        fun payload(f: Record.RawFrame) = f.payload?.toList().orEmpty()
        listOf(
            frames.map { it.type },
            frames.map { it.len },
            frames.flatMap { listOf(it.type, it.len) },
            frames.flatMap { payload(it) },
            frames.flatMap { listOf(it.type) + payload(it) },
            frames.flatMap { listOf(it.type, it.len) + payload(it) },
            values.flatMap { it.ints?.toList().orEmpty() },
            values.flatMap { v -> v.floats?.map { it.toInt() }.orEmpty() },
        ).forEach { assertNoText(what, it) }
    }

    @Test fun `the leak check finds a leak in every form`() {
        fun leaks(check: () -> Unit) = runCatching(check).exceptionOrNull() is AssertionError
        fun one(r: Record) = leaks { assertNoLeak("x", r) }
        fun frame(p: IntArray, type: Int = 0x40) = Record.RawFrame(1019, type, p.size, p, true, 0)
        val part = TEXT.substring(5, 13)
        assertTrue(one(frame(bytes(part))))
        assertTrue(one(frame(intArrayOf(1) + utf16le(part))))
        assertTrue(one(frame(utf16be(part))))
        assertTrue(one(Record.Value(7, 1, bytes(TEXT), null, null, null, 0)))
        assertTrue(one(Record.Value(7, 1, null, FloatArray(TEXT.length) { TEXT[it].code.toFloat() }, null, null, 0)))
        assertTrue(one(Record.Value(7, 1, null, null, listOf(TEXT), null, 0)))
        assertTrue(one(Record.Value(7, 1, null, null, null, TEXT, 0)))
        assertFalse(one(frame(plain)))

        fun all(r: List<Record>) = leaks { assertNoLeakInOrder("x", r) }
        assertTrue(all(TEXT.map { frame(IntArray(0), it.code) }))
        assertTrue(all(TEXT.map { Record.RawFrame(1019, 1, it.code, null, true, 0) }))
        assertTrue(all(TEXT.map { frame(intArrayOf(it.code)) }))
        assertTrue(all(TEXT.map { Record.Value(7, 1, intArrayOf(it.code), null, null, null, 0) }))
        assertFalse(all(List(30) { frame(plain) }))
    }

    /** [confirmed] is false when a new connection has not reported the id yet. */
    private data class State(val id: Int?, val fullRaw: Boolean, val confirmed: Boolean)

    private val states = listOf(null, unknown, cts, xp).flatMap { id ->
        listOf(false, true).flatMap { full -> listOf(false, true).map { State(id, full, it) } }
    }.filter { it.id != null || !it.confirmed }

    private fun State.filter() = PrivacyFilter().also { f ->
        id?.let { f.onId(it) }
        f.fullRaw = fullRaw
        if (!confirmed) f.onConnected()
    }

    private val State.known get() = confirmed && (id == cts || id == xp)

    @Test fun `nobody's name or number leaves the filter as a string`() {
        for (state in states) for ((module, codes) in Registration.MODULES) for (code in codes) {
            val what = "$module/$code $state"
            val got = state.filter().onEvent(module, code, null, null, arrayOf(TEXT, null), 0)
            when {
                module == 0 && code == 34 || module == 7 && code == 1005 ->
                    assertEquals(what, listOf(TEXT, "<null>"), (got.single() as Record.Value).strings)
                module == 7 && code in setOf(115, 202, 1019, 1052) -> assertTrue(what, got.isEmpty())
                else -> {
                    assertEquals(what, listOf("<string 19 chars>", "<null>"), (got.single() as Record.Value).strings)
                    assertNoLeakInOrder(what, got)
                }
            }
        }
    }

    @Test fun `nobody's name or number leaves the filter as ints or floats`() {
        val ints = bytes(TEXT)
        val floats = FloatArray(ints.size) { ints[it].toFloat() }
        for (state in states) for ((module, codes) in Registration.MODULES) for (code in codes) {
            val what = "$module/$code $state"
            val never = module == 7 && code in setOf(115, 202, 1019, 1052)
            fun PrivacyFilter.feed(i: IntArray, f: FloatArray) = listOf(
                onEvent(module, code, i, null, null, 0), onEvent(module, code, null, f, null, 0), onEvent(module, code, i, f, null, 0),
            ).flatten()

            val whole = state.filter().feed(ints, floats)
            if (never) assertTrue(what, whole.none { it is Record.Value })
            // accepted: the other modules, and a known handler's codes below 1000, keep long arrays
            if (never || module == 7 && (code >= 1000 || !state.known)) assertNoLeakInOrder(what, whole)

            val f = state.filter()
            val split = ints.toList().chunked(4).flatMap { p ->
                f.feed(p.toIntArray(), FloatArray(p.size) { p[it].toFloat() })
            }
            // accepted: up to 4 values pass on every code that is written at all
            if (never) assertNoLeakInOrder(what, split) else split.forEach { assertNoLeak(what, it) }
        }
    }

    @Test fun `nobody's name or number leaves the filter in raw frames`() {
        for (state in states) for (code in listOf(1019, 1052)) for (payload in listOf(bytes(TEXT), utf16le(TEXT), utf16be(TEXT))) {
            for (type in listOf(0x40, 0x08, 0x64, 0x30)) {
                // accepted: a known handler's version frame is text and is kept
                val kept = state.known && type == 0x30
                // whole chunks in both shapes, and the box shape one byte at a time
                val shapes = mapOf(
                    "type-len" to List(9) { tl(type, payload) },
                    "box" to List(4) { box(type, payload) },
                    "box, byte by byte" to List(4) { box(type, payload) }.flatMap { c -> c.map { intArrayOf(it) } },
                )
                for ((shape, chunks) in shapes) {
                    val what = "7/$code $state type=$type $shape"
                    val f = state.filter()
                    val got = chunks.flatMap { f.raw(it, code) } + listOfNotNull(f.rawSummary()) + f.onConnected()
                    val frames = got.filterIsInstance<Record.RawFrame>()
                    assertEquals(what, if (shape == "type-len") 9 else 4, frames.size)
                    assertTrue(what, frames.all { it.code == code && it.type == type && it.len == payload.size && (kept || it.payload == null) })
                    assertEquals(what, 2, got.filterIsInstance<Record.RawSummary>().size)
                    assertNoLeakInOrder(what, if (kept) got.filterNot { it is Record.RawFrame } else got)
                }
            }
        }
    }

    @Test fun `nobody's name or number leaves the filter in two-byte chunks`() {
        val preludes = mapOf(
            "undecided" to emptyList(),
            "type-len" to List(8) { tl(1, intArrayOf(0)) },
            "box" to List(3) { box(1, intArrayOf(0)) },
        )
        for (state in states) for (code in listOf(1019, 1052)) for (payload in listOf(bytes(TEXT), utf16le(TEXT), utf16be(TEXT))) {
            for ((shape, prelude) in preludes) {
                val f = state.filter()
                val chunks = prelude + List(3) { payload.toList().chunked(2).map { it.toIntArray() } }.flatten()
                val got = chunks.flatMap { f.raw(it, code) } + listOfNotNull(f.rawSummary()) + f.onConnected()
                assertNoLeakInOrder("7/$code $state after $shape", got)
            }
        }
    }
}
