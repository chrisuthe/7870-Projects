package com.chrisuthe.carsurvey.flow

import java.io.File
import java.io.FileOutputStream
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING

/** usage.jsonl, which is replaced as a whole: until all of it is on the disk, the one before stays. One that fails leaves nothing. */
internal class UsageFile(private val dir: File) {
    private val file = File(dir, NAME)
    private val part = File(dir, "$NAME.tmp")

    fun write(lines: Sequence<String>) = try {
        replace(lines)
    } catch (t: Throwable) {
        clean()
        throw t
    }

    /** Takes away what a write left that did not end. Not while one is under way. */
    fun clean() {
        part.delete()
    }

    private fun replace(lines: Sequence<String>) {
        dir.mkdirs()
        FileOutputStream(part).use { out ->
            val text = out.bufferedWriter()
            for (line in lines) text.append(line).append('\n')
            text.flush()
            out.fd.sync()
        }
        try {
            Files.move(part.toPath(), file.toPath(), ATOMIC_MOVE)
        } catch (_: AtomicMoveNotSupportedException) {
            Files.move(part.toPath(), file.toPath(), REPLACE_EXISTING)
        }
    }

    private companion object {
        const val NAME = "usage.jsonl"
    }
}
