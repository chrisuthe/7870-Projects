package com.chrisuthe.carsurvey.flow

import com.chrisuthe.carsurvey.core.ExportNames
import com.chrisuthe.carsurvey.core.ExportZip
import com.chrisuthe.carsurvey.core.Stopped
import com.chrisuthe.carsurvey.core.ZipPart
import java.io.File
import java.io.FileNotFoundException
import java.io.FileOutputStream
import java.io.FilterOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.util.concurrent.atomic.AtomicLong

/**
 * A file that the tester has now. One that is not [shareable] cannot be given to another app from here. With [folder] it
 * is not where files go otherwise, but in this folder of the app's own, where a file app may not get at it.
 */
internal data class SavedFile(val name: String, val uri: String, val bytes: Long, val shareable: Boolean = true, val folder: String? = null)

/** Something long that is done on the export's thread, as the screen sees it. */
internal class Work {
    enum class Phase { PREPARING, READING, SAVING, SAVING_VENDOR, COPYING }

    /** The tester does not want it any more. */
    @Volatile
    var stopped = false

    /** The class of what was thrown, where there is no result that could say it. */
    @Volatile
    var failed: String? = null

    @Volatile
    var phase = Phase.PREPARING
        private set

    @Volatile
    var total = 0L
        private set
    private val written = AtomicLong()
    val done: Long get() = written.get()

    fun enter(phase: Phase, total: Long = 0) {
        this.total = total
        written.set(0)
        this.phase = phase
    }

    fun add(bytes: Int) {
        written.addAndGet(bytes.toLong())
    }
}

/** Where one file is written to. Nobody sees it before it is [done]. */
internal interface Target {
    /** What it gives makes sure, when it is closed, that everything is on the disk. */
    fun open(): OutputStream

    /** It is whole. Gives what it is called, and where it is. */
    fun done(): Pair<String, String>

    /** What there is of it goes. */
    fun remove()
}

/** For where there is no MediaStore to write to. */
internal class FileTarget(private val dir: File, private val name: String, private val uri: (String) -> String) : Target {
    private val part = File(dir, name + PART)

    override fun open(): OutputStream {
        dir.mkdirs()
        return SyncedStream(FileOutputStream(part))
    }

    override fun done(): Pair<String, String> {
        Files.move(part.toPath(), File(dir, name).toPath(), REPLACE_EXISTING)
        return name to uri(name)
    }

    override fun remove() {
        part.delete()
    }

    companion object {
        private const val PART = ".tmp"

        /** Takes away what a kill left, and nothing that is not of this app's own names. */
        fun removeLeftovers(dir: File) {
            for (f in dir.listFiles().orEmpty()) if (f.name.endsWith(PART) && ExportNames.isOurs(f.name.removeSuffix(PART))) f.delete()
        }
    }
}

/** Is on the disk when it is closed. */
internal class SyncedStream(private val file: FileOutputStream) : FilterOutputStream(file) {
    override fun write(b: ByteArray, off: Int, len: Int) = file.write(b, off, len)

    override fun close() = file.use { it.fd.sync() }
}

internal object ExportFiles {
    private const val BLOCK = 64 * 1024

    /**
     * Writes a zip. It is there whole, or not at all: whatever is thrown on the way, and it is thrown on, nothing is
     * left. Gives it, and the names of the parts that end early.
     */
    fun write(target: Target, parts: List<ZipPart>, wallMs: Long, compress: Boolean, whole: Boolean, work: Work): Pair<SavedFile, List<String>> {
        try {
            var bytes = 0L
            val early = target.open().use { out ->
                val counted = object : OutputStream() {
                    override fun write(b: Int) = out.write(b).also { bytes++ }
                    override fun write(b: ByteArray, off: Int, len: Int) = out.write(b, off, len).also { bytes += len }
                }
                ExportZip.write(counted, parts, wallMs, compress, whole, work::add) { work.stopped }
            }
            if (work.stopped) throw Stopped()
            val (name, uri) = target.done()
            return SavedFile(name, uri, bytes) to early
        } catch (t: Throwable) {
            runCatching { target.remove() }
            throw t
        }
    }

    /**
     * The same for a copy, whose place the tester chose: it may have been there before, so that [remove] is only asked
     * to take it away once it was begun to be written to.
     */
    fun copy(bytes: Long, from: () -> InputStream, to: () -> OutputStream, remove: () -> Unit, work: Work): CopyResult {
        var begun = false
        val result = try {
            val input = try { from() } catch (_: FileNotFoundException) { null }
            if (input == null) CopyResult.GONE else input.use {
                if (work.stopped) CopyResult.STOPPED else to().also { begun = true }.use { out -> copied(it, out, bytes, work) }
            }
        } catch (_: Throwable) {
            CopyResult.FAILED
        }
        if (begun && result != CopyResult.COPIED) runCatching { remove() }
        return result
    }

    private fun copied(input: InputStream, out: OutputStream, bytes: Long, work: Work): CopyResult {
        val block = ByteArray(BLOCK)
        var n = 0L
        while (true) {
            if (work.stopped) return CopyResult.STOPPED
            val read = input.read(block)
            if (read < 0) break
            out.write(block, 0, read)
            n += read
            work.add(read)
        }
        return if (n == bytes) CopyResult.COPIED else CopyResult.FAILED
    }
}

internal enum class CopyResult { COPIED, GONE, FAILED, STOPPED }

/** When the tester last saved, and what. One small file, replaced as a whole. */
internal class LastExport(private val dir: File) {
    data class Info(val wallMs: Long, val main: String, val vendor: String?)

    /** Null if there is none, or none that can be read. */
    fun read(): Info? = try {
        val lines = File(dir, NAME).readText().split('\n')
        val time = lines[1].toLong()
        val names = lines.drop(2).dropLast(1)
        Info(time, names[0], names.getOrNull(1))
            .takeIf { lines[0] == MAGIC && names.size <= 2 && names.all(ExportNames::isOurs) }
    } catch (_: Exception) {
        null
    }

    fun write(info: Info) {
        dir.mkdirs()
        val part = File(dir, "$NAME.tmp")
        SyncedStream(FileOutputStream(part)).use { it.write((listOfNotNull(MAGIC, info.wallMs, info.main, info.vendor).joinToString("\n") + "\n").toByteArray()) }
        Files.move(part.toPath(), File(dir, NAME).toPath(), REPLACE_EXISTING)
    }

    private companion object {
        const val NAME = "export"
        const val MAGIC = "carsurvey-export 1"
    }
}

/** What another app may read through this app's own provider. */
internal object ExportShare {
    /** The name of the file that [encodedPath] stands for: one of the last export's two, or null. */
    fun name(encodedPath: String?, last: LastExport.Info?): String? =
        listOfNotNull(last?.main, last?.vendor).firstOrNull { ExportNames.isOurs(it) && encodedPath == "/$it" }
}
