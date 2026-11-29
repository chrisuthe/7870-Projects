package com.chrisuthe.carsurvey.core

/** What the privacy filter lets through. Records own their arrays and compare by content. */
sealed interface Record {
    data class Value(
        val module: Int,
        val code: Int,
        val ints: IntArray?,
        val floats: FloatArray?,
        val strings: List<String>?,
        val note: String?,
        val atMs: Long,
    ) : Record {
        override fun equals(other: Any?): Boolean =
            other is Value && module == other.module && code == other.code &&
                ints.contentEquals(other.ints) && floats.contentEquals(other.floats) &&
                strings == other.strings && note == other.note && atMs == other.atMs

        override fun hashCode(): Int {
            var h = 31 * module + code
            h = 31 * h + ints.contentHashCode()
            h = 31 * h + floats.contentHashCode()
            h = 31 * h + (strings?.hashCode() ?: 0)
            h = 31 * h + (note?.hashCode() ?: 0)
            return 31 * h + atMs.hashCode()
        }
    }

    /** One frame from [code]. [payload] is null when it may not be written; [len] is its real length. */
    data class RawFrame(
        val code: Int,
        val type: Int,
        val len: Int,
        val payload: IntArray?,
        val changed: Boolean,
        val atMs: Long,
    ) : Record {
        override fun equals(other: Any?): Boolean =
            other is RawFrame && code == other.code && type == other.type && len == other.len &&
                payload.contentEquals(other.payload) && changed == other.changed && atMs == other.atMs

        override fun hashCode(): Int {
            var h = 31 * code + type
            h = 31 * h + len
            h = 31 * h + payload.contentHashCode()
            h = 31 * h + changed.hashCode()
            return 31 * h + atMs.hashCode()
        }
    }

    /** What came on the raw codes since the last reset, in counts only: one entry per code that got any. */
    data class RawSummary(val sources: Map<Int, RawSource>) : Record
}

/**
 * Every map is sorted by its key, so it does not show the order in which bytes arrived. The two byte
 * histograms are empty when there were fewer than 8 chunks.
 */
data class RawSource(
    val chunks: Long,
    val bytes: Long,
    val shape: Shape,
    val unparsedBytes: Long,
    val leadingBytes: Map<Int, Int>,
    /** Chunk size to count; every size past the first 64 distinct ones is counted under -1. */
    val sizes: Map<Int, Int>,
    /** First byte to count, of chunks of 3 bytes or more. */
    val firstBytes: Map<Int, Int>,
)
