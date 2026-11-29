package com.chrisuthe.carsurvey.core

import java.io.Closeable
import java.io.File
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.file.NoSuchFileException
import java.nio.file.StandardOpenOption.READ

/** What goes into the file that the tester sends back, in this order, and nothing else. */
enum class Part(val file: String) {
    REPORT("report.txt"),
    DEVICE("device.json"),
    STEPS("steps.jsonl"),
    EVENTS("events.jsonl"),
    USAGE("usage.jsonl"),
    CRASH("crash.txt");

    internal val hasLines get() = file.endsWith(".jsonl")

    companion object {
        /** Those that are on the disk. */
        internal val RECORDED = listOf(STEPS, EVENTS, USAGE, CRASH)
        internal val MAY_BE_MISSING = setOf(USAGE, CRASH)
    }
}

/** Something that should be in the file and is not. [why] is null if there is none, and otherwise what was thrown. */
data class Lack(val part: Part, val why: String?) {
    val text: String get() = "${part.file}: ${why ?: "missing"}"
}

/** Whether other apps have their names in usage.jsonl, by what it says itself. */
enum class UsageNamed { REPLACED, ALL, UNKNOWN }

/**
 * One of the recorded files as it is when it is opened: what is written into it, or put in its place, after that is not
 * seen. One of lines is cut back to its last line end: what comes after that was not written to its end.
 */
class RecordedFile private constructor(val part: Part, private val channel: FileChannel, val size: Long) : Closeable {
    fun stream(): InputStream = object : InputStream() {
        private var at = 0L

        override fun read(): Int = ByteArray(1).let { if (read(it, 0, 1) < 0) -1 else it[0].toInt() and 0xFF }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (len == 0) return 0
            if (at >= size) return -1
            val n = channel.read(ByteBuffer.wrap(b, off, minOf(len.toLong(), size - at).toInt()), at)
            if (n > 0) at += n
            return n
        }
    }

    /** Only of usage.jsonl. */
    fun usageNamed(): UsageNamed {
        val end = ByteArray(minOf(size, LAST_MAX).toInt())
        readAll(channel, end, size - end.size)
        val lines = String(end, Charsets.ISO_8859_1).split('\n')
        // After the last line end there is nothing, and what comes before the one that is read must have ended too.
        val last = lines.getOrNull(lines.size - 2)?.takeIf { lines.last().isEmpty() && (lines.size > 2 || end.size.toLong() == size) }
        return when (last?.let { USAGE_LAST.matchEntire(it) }?.groupValues?.get(1)) {
            "true" -> UsageNamed.ALL
            "false" -> UsageNamed.REPLACED
            else -> UsageNamed.UNKNOWN
        }
    }

    override fun close() = channel.close()

    internal companion object {
        private const val BLOCK = 64 * 1024L
        private const val LAST_MAX = 4_096L

        /** As [UsageLines] ends. Android takes no closing brace that is not escaped, though the JVM does. */
        private val USAGE_LAST = Regex(
            """\{"boot":-?[0-9]+,"uptime":-?[0-9]+,"read":-?[0-9]+,"access":(?:true|false),"events":[0-9]+,"cut":(?:true|false),"allNames":(true|false)\}""",
        )

        fun open(dir: File, part: Part): RecordedFile {
            val channel = FileChannel.open(File(dir, part.file).toPath(), READ)
            try {
                val size = channel.size()
                return RecordedFile(part, channel, if (part.hasLines) lastLineEnd(channel, size) else readable(channel, size))
            } catch (t: Throwable) {
                channel.close()
                throw t
            }
        }

        private fun lastLineEnd(channel: FileChannel, size: Long): Long {
            var end = size
            while (end > 0) {
                val block = ByteArray(minOf(end, BLOCK).toInt())
                readAll(channel, block, end - block.size)
                val i = block.lastIndexOf('\n'.code.toByte())
                if (i >= 0) return end - block.size + i + 1
                end -= block.size
            }
            return 0
        }

        private fun readable(channel: FileChannel, size: Long): Long {
            if (size > 0) readAll(channel, ByteArray(1), 0)
            return size
        }

        private fun readAll(channel: FileChannel, to: ByteArray, from: Long) {
            val b = ByteBuffer.wrap(to)
            while (b.hasRemaining()) if (channel.read(b, from + b.position()) < 0) break
        }
    }
}

/** All of them, and what is missing. Files that need not be there are not missed. */
class Recorded private constructor(val files: List<RecordedFile>, val lacks: List<Lack>) : Closeable {
    operator fun get(part: Part): RecordedFile? = files.firstOrNull { it.part == part }

    override fun close() = files.forEach { it.close() }

    companion object {
        fun open(dir: File): Recorded {
            val files = ArrayList<RecordedFile>()
            val lacks = ArrayList<Lack>()
            for (part in Part.RECORDED) try {
                files += RecordedFile.open(dir, part)
            } catch (_: NoSuchFileException) {
                if (part !in Part.MAY_BE_MISSING) lacks += Lack(part, null)
            } catch (t: Throwable) {
                lacks += Lack(part, nameOf(t))
            }
            return Recorded(files, lacks)
        }
    }
}

/** What may be said of what was thrown. */
fun nameOf(t: Throwable): String = t.javaClass.simpleName.ifEmpty { "Exception" }
