package com.chrisuthe.carsurvey

import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption.REPLACE_EXISTING

/**
 * Writes a crash to [file] and then lets it take its course. The last [KEEP] are kept. Class names and stack
 * frames only: a message can carry anything, and no filter has seen it.
 */
class CrashLog(
    private val file: File,
    private val version: String,
    private val previous: Thread.UncaughtExceptionHandler?,
    private val wallMs: () -> Long = System::currentTimeMillis,
) : Thread.UncaughtExceptionHandler {

    override fun uncaughtException(t: Thread, e: Throwable) {
        try {
            synchronized(this) { add(entry(e)) }
        } catch (_: Throwable) {
        }
        previous?.uncaughtException(t, e)
    }

    private fun entry(e: Throwable) = buildString {
        append(HEAD).append("version ").append(version).append(", time ").append(wallMs()).append('\n')
        var cause: Throwable? = e
        var depth = 0
        while (cause != null && depth < MAX_CAUSES) {
            if (depth > 0) append("caused by ")
            append(cause.javaClass.name).append('\n')
            val frames = cause.stackTrace
            for (f in frames.take(MAX_FRAMES)) append("  at ").append(f).append('\n')
            if (frames.size > MAX_FRAMES) append("  (").append(frames.size - MAX_FRAMES).append(" more)\n")
            cause = cause.cause
            depth++
        }
    }

    /** Through a second file, so that being killed here costs at most this crash. */
    private fun add(entry: String) {
        file.parentFile?.mkdirs()
        val before = if (file.exists()) file.readText().split(HEAD).filter { it.isNotEmpty() } else emptyList()
        val text = before.takeLast(KEEP - 1).joinToString("") { HEAD + it } + entry
        val part = File(file.path + ".tmp")
        FileOutputStream(part).use {
            it.write(text.toByteArray())
            it.fd.sync()
        }
        Files.move(part.toPath(), file.toPath(), REPLACE_EXISTING)
    }

    private companion object {
        const val KEEP = 5
        const val HEAD = "crash: "
        const val MAX_CAUSES = 8
        const val MAX_FRAMES = 200
    }
}
