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
internal class LastFile(dir: File, private val readText: (File) -> String = { it.readText() }) {
    data class Content(val section: SectionId?, val original: Int?)

    /**
     * [current] is whether it is as it is written now, and need not be written again; [unreadable] whether there is
     * something, the temp file included, that cannot be read.
     */
    class Read(val content: Content?, val current: Boolean, val unreadable: Boolean)

    private val file = File(dir, NAME)
    private val part = File(dir, "$NAME.tmp")

    /**
     * The file comes first. What it does not have, and a file that was not moved into place any more has, counts too.
     * [names] is what there is in the directory.
     */
    fun read(names: Collection<String>): Read {
        val there = listOf(file, part).filter { it.name in names || it.exists() }
        val texts = there.mapNotNull { f ->
            try {
                readText(f)
            } catch (_: Throwable) {
                null
            }
        }
        val all = texts.mapNotNull(::parse)
        val first = all.firstOrNull()
        val content = first?.copy(original = all.firstNotNullOfOrNull { it.original })
        val old = texts.firstNotNullOfOrNull { t -> t.trim().takeIf { OLD.matches(it) } }
        return Read(
            content ?: old?.let { Content(SectionId(it), null) },
            current = content != null && content == first,
            unreadable = texts.size < there.size || texts.any { parse(it) == null && !OLD.matches(it.trim()) },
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

    companion object {
        const val NAME = "last"
        private const val MAGIC = "carsurvey-last 1"

        /** As it was first: the section and nothing else. */
        private val OLD = Regex("""run:[a-z0-9_-]+|audio|radio|drive|apps|notes""")
    }
}
