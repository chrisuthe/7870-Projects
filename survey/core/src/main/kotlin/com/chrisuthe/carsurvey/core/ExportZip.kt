package com.chrisuthe.carsurvey.core

import java.io.BufferedOutputStream
import java.io.FilterOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.zip.Deflater
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** The tester does not want it any more. */
class Stopped : Exception()

/** The first [size] bytes of what [open] gives. */
class ZipPart(val name: String, val size: Long, val open: () -> InputStream)

object ExportZip {
    private const val BLOCK = 64 * 1024

    /**
     * Writes a whole zip to [out], and leaves it open. What [out] throws is thrown. A part that cannot be read to its end
     * ends there, and the rest goes on: the names of those are given back. But with [whole] that is thrown too.
     */
    fun write(
        out: OutputStream, parts: List<ZipPart>, wallMs: Long, compress: Boolean, whole: Boolean, onBytes: (Int) -> Unit, stopped: () -> Boolean,
    ): List<String> {
        val buffered = BufferedOutputStream(StaysOpen(out), BLOCK)
        val zip = ZipOutputStream(buffered)
        zip.setLevel(if (compress) Deflater.DEFAULT_COMPRESSION else Deflater.NO_COMPRESSION)
        try {
            val early = ArrayList<String>()
            for (p in parts) {
                zip.putNextEntry(ZipEntry(p.name).apply { time = wallMs })
                if (!copy(p, zip, onBytes, stopped)) {
                    if (whole) throw IOException("not whole")
                    early += p.name
                }
                zip.closeEntry()
            }
            zip.finish()
            buffered.flush()
            if (stopped()) throw Stopped()
            return early
        } finally {
            // What it could not write any more is not worth a word: the first failure is.
            runCatching { zip.close() }
        }
    }

    /** False if it ended before its size, or could not be read. */
    private fun copy(p: ZipPart, to: OutputStream, onBytes: (Int) -> Unit, stopped: () -> Boolean): Boolean {
        val from = try { p.open() } catch (_: Exception) { return false }
        try {
            val block = ByteArray(BLOCK)
            var left = p.size
            while (left > 0) {
                if (stopped()) throw Stopped()
                val n = try { from.read(block, 0, minOf(left, BLOCK.toLong()).toInt()) } catch (_: Exception) { -1 }
                if (n <= 0) return false
                to.write(block, 0, n)
                left -= n
                onBytes(n)
            }
            return true
        } finally {
            runCatching { from.close() }
        }
    }

    private class StaysOpen(out: OutputStream) : FilterOutputStream(out) {
        override fun write(b: ByteArray, off: Int, len: Int) = out.write(b, off, len)
        override fun close() = Unit
    }
}
