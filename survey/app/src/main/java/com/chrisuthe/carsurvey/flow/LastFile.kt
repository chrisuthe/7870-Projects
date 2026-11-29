package com.chrisuthe.carsurvey.flow

import com.chrisuthe.carsurvey.core.SectionId
import java.io.File
import java.io.FileOutputStream
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.util.zip.CRC32

/** The small file beside the progress: a header line with a CRC-32 of the rest, then one line per fact. */
internal class LastFile(dir: File) {
    data class Content(val section: SectionId?, val original: Int?)

    /**
     * [there] is whether there was anything at all, readable or not. Only if it is [complete] does a missing
     * original id mean that none had been seen.
     */
    class Read(val content: Content?, val there: Boolean, val complete: Boolean)

    private val file = File(dir, "last")
    private val part = File(dir, "last.tmp")

    /** A complete file that was not moved into place any more is the newest there is. */
    fun read(): Read {
        val texts = listOf(file, part).filter { it.isFile }.map { it.readText() }
        val content = texts.firstNotNullOfOrNull(::parse)
        val old = texts.firstNotNullOfOrNull { t -> t.trim().takeIf { OLD.matches(it) } }
        return Read(
            content ?: old?.let { Content(SectionId(it), null) },
            there = file.exists() || part.exists(),
            complete = content != null,
        )
    }

    fun write(c: Content) {
        val body = listOfNotNull(c.section?.let { "section ${it.value}" }, c.original?.let { "original $it" }).joinToString("\n")
        FileOutputStream(part).use {
            it.write("$MAGIC ${crc(body)}\n$body".toByteArray())
            it.fd.sync()
        }
        try {
            Files.move(part.toPath(), file.toPath(), ATOMIC_MOVE)
        } catch (_: AtomicMoveNotSupportedException) {
            Files.move(part.toPath(), file.toPath(), REPLACE_EXISTING)
        }
    }

    private fun parse(text: String): Content? {
        val body = text.substringAfter('\n', "")
        if (text.substringBefore('\n') != "$MAGIC ${crc(body)}") return null
        val facts = body.lines().associate { it.substringBefore(' ') to it.substringAfter(' ', "") }
        return Content(facts["section"]?.let { SectionId(it) }, facts["original"]?.toIntOrNull()?.takeIf { it > 0 })
    }

    private fun crc(body: String) = CRC32().apply { update(body.toByteArray()) }.value.toString(16)

    private companion object {
        const val MAGIC = "carsurvey-last 1"

        /** As it was first: the section and nothing else. */
        val OLD = Regex("""run:[a-z0-9_-]+|audio|radio|drive|apps|notes""")
    }
}
