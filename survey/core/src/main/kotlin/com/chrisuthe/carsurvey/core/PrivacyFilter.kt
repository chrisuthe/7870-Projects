package com.chrisuthe.carsurvey.core

import java.util.Collections
import java.util.TreeMap

/**
 * Decides what of an event may be written. Only what comes out of here goes to disk, because the
 * files are sent to someone else. Single-threaded.
 *
 * The printable-run rule misses other encodings (most UTF-8 and GBK, BCD), runs under 8 and text split
 * over several frames or events. That is why an unknown id's frames and long arrays are masked by default.
 */
class PrivacyFilter {
    /**
     * The tester's tick: write an unknown handler's frames whole. Forgotten when the id changes.
     * Changing it drops the frames held so far, so it never decides about what came before it.
     */
    var fullRaw: Boolean = false
        set(value) {
            if (value != field) sources.values.forEach { it.dropHeld() }
            field = value
        }

    /** The last id any connection reported. It is only believed while [reported]. */
    private var id: Int? = null

    /** Whether this connection has reported its id. Until then everything is judged as unknown, tick or not. */
    private var reported = false
    private val sources: Map<Int, Source> = Registration.RAW_CODES.associateWith { Source(it) }

    /** A new connection. Returns the summary of what is forgotten, if there was anything. */
    fun onConnected(): List<Record> {
        reported = false
        return reset()
    }

    private fun reset(): List<Record> {
        val summary = rawSummary()
        sources.values.forEach { it.reset() }
        return listOfNotNull(summary)
    }

    /**
     * Code 1000 reported [id]. If that is news to this connection, what came before is forgotten, so
     * this id's rules never decide about it; returns its summary, if there was anything.
     */
    fun onId(id: Int): List<Record> {
        if (id <= 0 || (reported && id == this.id)) return emptyList()
        if (id != this.id) fullRaw = false
        this.id = id
        reported = true
        return reset()
    }

    fun onEvent(
        module: Int,
        code: Int,
        ints: IntArray?,
        floats: FloatArray?,
        strings: Array<out String?>?,
        nowMs: Long,
    ): List<Record> {
        if (Registration.MODULES[module]?.contains(code) != true) return emptyList()
        if (module == Registration.CANBUS) {
            if (code in DROPPED) return emptyList()
            sources[code]?.let { return onRaw(it, ints, nowMs) }
        }
        val notes = ArrayList<String>()
        if (ints != null && masks(module, code, ints.size)) notes += "${ints.size} ints masked"
        if (floats != null && masks(module, code, floats.size)) notes += "${floats.size} floats masked"
        return listOf(
            Record.Value(
                module = module,
                code = code,
                ints = ints?.takeUnless { masks(module, code, it.size) }?.copyOf(),
                floats = floats?.takeUnless { masks(module, code, it.size) }?.copyOf(),
                strings = strings?.map { string(module, code, it) },
                note = if (notes.isEmpty()) null else notes.joinToString(", "),
                atMs = nowMs,
            ),
        )
    }

    /** Counts of what came on the raw codes since the last reset, or null if nothing did. */
    fun rawSummary(): Record.RawSummary? {
        val used = sources.filterValues { it.chunks > 0 }
        if (used.isEmpty()) return null
        return Record.RawSummary(Collections.unmodifiableMap(TreeMap(used.mapValues { it.value.summary() })))
    }

    /** Whether the system property [name] may be read and written. */
    fun property(name: String): Boolean {
        val lower = name.lowercase()
        if (lower != EXACT_PROPERTY && PROPERTY_PREFIXES.none { lower.startsWith(it) }) return false
        return lower.split('.', '_').none { it in PRIVATE_WORDS }
    }

    /** [value] as it may be written: one that can be a person's, a phone's or a car's is masked. */
    fun propertyValue(value: String): String {
        fun mixed(run: MatchResult) = run.value.any { it in '0'..'9' } && run.value.any { it !in '0'..'9' }
        val number = listOf(CAR_CHARACTERS, HEX_ADDRESS).any { it.findAll(value).any(::mixed) }
        return if (number || ADDRESS in value || MANY_DIGITS in value) MASKED else value
    }

    private fun string(module: Int, code: Int, s: String?): String = when {
        s == null -> "<null>"
        (module to code) in KEPT_STRINGS -> s
        else -> "<string ${s.length} chars>"
    }

    /** Whether [size] values of [code] may not be written, as it is judged now. Then none of them may go anywhere else either. */
    internal fun masks(module: Int, code: Int, size: Int): Boolean =
        size > MAX_VALUES && module == Registration.CANBUS && (code >= FIRST_SYSTEM_CODE || handler() == null)

    /** The known handler this connection reported, or null. */
    private fun handler(): KnownHandler? = if (reported) id?.let { KnownHandlers.of(it) } else null

    private fun onRaw(source: Source, ints: IntArray?, nowMs: Long): List<Record> {
        if (ints == null || ints.isEmpty()) return emptyList()
        source.count(ints)
        return source.parser.onChunk(ints, nowMs).map { f ->
            val changed = source.last.put(f.type, f.payload)?.contentEquals(f.payload) != true
            val payload = if (mayWrite(f)) f.payload.copyOf() else null
            Record.RawFrame(source.code, f.type, f.payload.size, payload, changed, f.atMs)
        }
    }

    private fun mayWrite(f: Frame): Boolean {
        if (f.type == PHONE_TYPE) return false
        val handler = handler()
        handler?.whole(f.type)?.let { return it }
        return !hasPrintableRun(f.payload) && (handler != null || (reported && fullRaw))
    }

    /** One raw code: its parser, the last payload of each type, and the counts for the summary. */
    private class Source(val code: Int) {
        val parser = FrameParser()
        val last = HashMap<Int, IntArray>()
        var chunks = 0L
            private set
        private var bytes = 0L
        private val sizes = TreeMap<Int, Int>()
        private var otherSizes = 0
        private val firstBytes = TreeMap<Int, Int>()

        fun count(chunk: IntArray) {
            chunks++
            bytes += chunk.size
            if (chunk.size in sizes || sizes.size < MAX_SIZES) sizes.merge(chunk.size, 1, Int::plus) else otherSizes++
            if (chunk.size >= MIN_FIRST_BYTE_CHUNK) firstBytes.merge(chunk[0] and 0xFF, 1, Int::plus)
        }

        fun summary(): RawSource {
            val allSizes = TreeMap(sizes)
            val enough = chunks >= MIN_HISTOGRAM_CHUNKS
            if (otherSizes > 0) allSizes[OTHER_SIZES] = otherSizes
            return RawSource(
                chunks = chunks,
                bytes = bytes,
                shape = parser.shape,
                unparsedBytes = parser.unparsedBytes,
                leadingBytes = if (enough) Collections.unmodifiableMap(TreeMap(parser.leadingBytes)) else emptyMap(),
                sizes = Collections.unmodifiableMap(allSizes),
                firstBytes = if (enough) Collections.unmodifiableMap(TreeMap(firstBytes)) else emptyMap(),
            )
        }

        fun dropHeld() {
            if (parser.shape == Shape.UNDECIDED) parser.reset()
        }

        fun reset() {
            parser.reset()
            last.clear()
            chunks = 0
            bytes = 0
            sizes.clear()
            otherSizes = 0
            firstBytes.clear()
        }
    }

    private companion object {
        val ADDRESS = Regex("([0-9A-Fa-f]{2}(:|-)){5}[0-9A-Fa-f]{2}")
        val HEX_ADDRESS = Regex("[0-9A-Fa-f]{12,}")
        val MANY_DIGITS = Regex("[0-9]{15}")

        /** What a car's number (VIN) is written with, at least as many as it has. */
        val CAR_CHARACTERS = Regex("[A-HJ-NPR-Za-hj-npr-z0-9]{17,}")

        /** Module 7: a phone number, and a handler's other text. */
        val DROPPED = setOf(115, 202)

        /** The MCU's version and the decoder box's version. */
        val KEPT_STRINGS = setOf(0 to 34, 7 to 1005)
        const val FIRST_SYSTEM_CODE = 1000
        const val MAX_VALUES = 4
        const val PHONE_TYPE = 0x08
        const val MAX_SIZES = 64
        const val MIN_FIRST_BYTE_CHUNK = 3

        /** Fewer chunks than this, and a byte histogram would name their bytes. */
        const val MIN_HISTOGRAM_CHUNKS = 8L
        const val OTHER_SIZES = -1
        const val EXACT_PROPERTY = "ro.boot.verifiedbootstate"
        val PROPERTY_PREFIXES = listOf(
            "ro.build.", "ro.board.", "ro.product.", "ro.fyt.", "persist.fyt.", "persist.syu.", "persist.lsec.", "sys.fyt.",
        )
        val PRIVATE_WORDS = setOf(
            "serial", "serialno", "sn", "imei", "mac", "addr", "address", "pass", "password", "key", "token", "wifi", "bt",
        )
    }
}
