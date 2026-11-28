package com.chrisuthe.carsurvey.core

import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.NoSuchFileException
import java.util.zip.CRC32

/** A press whose release may not have gone out. [wallMs] is for a reader, and decides nothing. */
data class OpenPress(val n: Int, val id: Int, val bootCount: Int, val wallMs: Long)

/**
 * The one press that may still need its release, kept where a dead process cannot lose it. When
 * [open] or [close] has returned, the change is on the disk.
 */
class PressJournal(internal val file: File) {
    fun open(p: OpenPress) = write(encode(p))

    fun close() = write("")

    /** Null if there is none. Anything that is not exactly what [open] writes reads as n = -1. */
    fun read(): OpenPress? = try {
        val text = String(Files.readAllBytes(file.toPath()), Charsets.ISO_8859_1)
        if (text.isEmpty()) null else decode(text) ?: TORN
    } catch (_: NoSuchFileException) {
        null
    } catch (_: Throwable) {
        TORN
    }

    private fun write(text: String) = FileOutputStream(file).use {
        it.write(text.toByteArray(Charsets.ISO_8859_1))
        it.fd.sync()
    }

    private fun encode(p: OpenPress): String {
        val body = "$VERSION ${p.n} ${p.id} ${p.bootCount} ${p.wallMs}"
        val sum = CRC32().apply { update(body.toByteArray(Charsets.ISO_8859_1)) }.value
        return "$body $sum\n"
    }

    private fun decode(text: String): OpenPress? {
        val f = text.split(' ')
        if (f.size != 6) return null
        val p = OpenPress(
            n = f[1].toIntOrNull() ?: return null,
            id = f[2].toIntOrNull() ?: return null,
            bootCount = f[3].toIntOrNull() ?: return null,
            wallMs = f[4].toLongOrNull() ?: return null,
        )
        return p.takeIf { encode(it) == text }
    }

    private companion object {
        const val VERSION = 1
        val TORN = OpenPress(n = -1, id = -1, bootCount = -1, wallMs = 0)
    }
}
