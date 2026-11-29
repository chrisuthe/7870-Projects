package com.chrisuthe.carsurvey.core

import java.io.File
import java.io.FileOutputStream
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.util.zip.CRC32

/** The keys other tasks put in a step's answers. Yes/no values are the names of [Answer]; booleans are "true"/"false". */
object AnswerKeys {
    const val CHANGED = "changed"
    const val FOLLOWED = "followed"
    const val NOTE = "note"
    const val SENT = "sent"
    const val BEFORE = "before"
    const val AFTER = "after"
    const val MOVED = "moved"
    const val STOP = "stop"
    const val ANSWER = "answer"
    const val UNDO = "undo"
    const val UNDO_MOVED = "undoMoved"

    /** The bus reported an error for the press: it may not have arrived. */
    const val SEND_FAILED = "sendFailed"

    /** It is not known whether the undo arrived. */
    const val UNDO_MAYBE = "undoMaybe"

    /** Why a step is as it is, in the app's words; more than one is separated by ", ". */
    const val WHY = "why"
    const val HEARD = "heard"
    const val CAMERA = "camera"
}

/** The [AnswerKeys.WHY] with which it is not known whether a press of a touch test arrived. */
object Unseen {
    const val BEING_WATCHED = "being watched"
    const val INTERRUPTED = "interrupted"
    const val NOT_WATCHED = "not watched"
    const val KILLED = "killed in the watch"
    val ALL = setOf(BEING_WATCHED, INTERRUPTED, NOT_WATCHED, KILLED)
}

/** How the tester put a setting back after a run that changed it. */
enum class Restored { VERIFIED, SAID_SO }

/**
 * The tester's saved progress, kept in [file] as text: a header line with a CRC-32 of the rest, then one
 * tab-separated line per fact. Every change writes a temp file, then moves the old file to ".bak" and the
 * temp file into place, so a kill at any point leaves a copy that loads. Nothing here throws: a failed save
 * keeps the change in memory and adds a problem.
 */
class Progress(private val file: File) {
    private class Entry(val outcome: Outcome, val answers: Map<String, String>)

    private val lock = Any()
    private val bak = File(file.path + ".bak")
    private val tmp1 = File(file.path + ".tmp")
    private val tmp2 = File(file.path + ".tmp2")

    /** Where the next save writes; moves off a temp file that may be the only good copy. */
    private var part = tmp1

    private val entries = LinkedHashMap<Pair<String, String>, Entry>()
    private val seen = LinkedHashMap<String, LinkedHashSet<Int>>()
    private val restoredBy = LinkedHashMap<String, Restored>()
    private val problemSet = LinkedHashSet<String>()
    private var original: Int? = null
    private var lost = false
    @Volatile
    private var profile: String? = null
    private var lostCar = false
    private var raw: Set<SectionId> = emptySet()
    private var added: List<String> = emptyList()

    /** Whether the last save worked. Never waits for the disk. */
    @Volatile
    var saving = true
        private set

    init {
        synchronized(lock) {
            try {
                load()
            } catch (t: Throwable) {
                loseCar()
                problemSet.add("progress: ${t.javaClass.simpleName}")
            }
        }
    }

    val problems: List<String> get() = synchronized(lock) { problemSet.toList() }

    fun mark(section: SectionId, stepId: String, outcome: Outcome, answers: Map<String, String>) = changed {
        entries[section.value to stepId] = Entry(outcome, LinkedHashMap(answers))
    }

    fun outcome(section: SectionId, stepId: String): Outcome? =
        synchronized(lock) { entries[section.value to stepId]?.outcome }

    fun answers(section: SectionId, stepId: String): Map<String, String> =
        synchronized(lock) { LinkedHashMap(entries[section.value to stepId]?.answers ?: emptyMap()) }

    /** The ids of every step of [section] that has an outcome, in the order they were first marked. */
    fun recorded(section: SectionId): List<String> =
        synchronized(lock) { entries.keys.filter { it.first == section.value }.map { it.second } }

    /** Every section that has a step with an outcome, in the order they were first marked. */
    fun recordedSections(): List<SectionId> =
        synchronized(lock) { entries.keys.map { it.first }.distinct().map { SectionId(it) } }

    /** The first of [steps] that has no outcome yet, or null when all have one. */
    fun next(section: SectionId, steps: List<Step>): Step? =
        synchronized(lock) { steps.firstOrNull { entries[section.value to it.id] == null } }

    /** There was an original id, and nobody knows it any more. Then no id ever becomes it. */
    val originalLost: Boolean get() = synchronized(lock) { lost }

    /** For good. Does nothing if the original id is known. */
    fun loseOriginal() = synchronized(lock) {
        if (original == null && !lost) { lost = true; save() }
    }

    /** The id first reported, set once; later values and values of 0 or less are ignored, and all of them once it is lost. */
    var originalId: Int?
        get() = synchronized(lock) { original }
        set(value) {
            synchronized(lock) {
                if (original == null && !lost && value != null && value > 0) { original = value; save() }
            }
        }

    /**
     * This was not read from its own file, so that the car in it can be older than the tester's last choice: there is
     * none until they choose again, in this process or a later one.
     */
    val carLost: Boolean get() = synchronized(lock) { lostCar }

    /** The car that the tester chose. Reading it never waits for the disk: the gate of the presses does. */
    var profileKey: String?
        get() = profile
        set(value) = changed {
            profile = value
            if (value != null) lostCar = false
        }

    var rawIncluded: Set<SectionId>
        get() = synchronized(lock) { raw.toSet() }
        set(value) = changed { raw = value.toSet() }

    var addedRuns: List<String>
        get() = synchronized(lock) { added.toList() }
        set(value) = changed { added = value.toList() }

    fun seenId(section: SectionId, id: Int) {
        synchronized(lock) {
            if (id > 0 && seen.getOrPut(section.value) { LinkedHashSet() }.add(id)) save()
        }
    }

    fun idsSeen(section: SectionId): List<Int> = synchronized(lock) { seen[section.value]?.toList() ?: emptyList() }

    fun setRestored(section: SectionId, how: Restored) = changed { restoredBy[section.value] = how }

    /** The section's run is done again: what was said about it before does not count any more. */
    fun clearRestored(section: SectionId) = changed { restoredBy.remove(section.value) }

    fun restored(section: SectionId): Restored? = synchronized(lock) { restoredBy[section.value] }

    private fun changed(change: () -> Unit) {
        synchronized(lock) { change(); save() }
    }

    // ---- writing ----

    private fun save() {
        try {
            val body = serialize().toByteArray(Charsets.UTF_8)
            val crc = CRC32().apply { update(body) }.value
            val bytes = "$MAGIC $VERSION ${crc.toString(16)}\n".toByteArray(Charsets.UTF_8) + body
            FileOutputStream(part).use { it.write(bytes); it.fd.sync() }
            // Only a right file may replace the .bak; a wrong one must not destroy the last good copy.
            try {
                if (readChecked(file) != null) Files.move(file.toPath(), bak.toPath(), REPLACE_EXISTING)
            } catch (t: Throwable) {
                problemSet.add("progress: ${t.javaClass.simpleName}")
            }
            moveIn(part)
            saving = true
            (if (part == tmp1) tmp2 else tmp1).delete() // a leftover that was the only good copy until now
        } catch (t: Throwable) {
            saving = false
            problemSet.add("progress: ${t.javaClass.simpleName}")
            // What it failed at may come before the temp file: it tells the next start that something is missing.
            try { part.createNewFile() } catch (_: Throwable) {}
        }
    }

    private fun moveIn(from: File) {
        try {
            Files.move(from.toPath(), file.toPath(), ATOMIC_MOVE)
        } catch (e: AtomicMoveNotSupportedException) {
            Files.move(from.toPath(), file.toPath(), REPLACE_EXISTING)
        }
    }

    private fun serialize(): String {
        val sb = StringBuilder()
        fun line(vararg fields: String) { sb.append(fields.joinToString("\t") { esc(it) }).append('\n') }
        for ((key, e) in entries) {
            line("m", key.first, key.second, e.outcome.name, *e.answers.flatMap { listOf(it.key, it.value) }.toTypedArray())
        }
        original?.let { line("orig", it.toString()) }
        if (lost) line("lost")
        profile?.let { line("profile", it) }
        if (lostCar) line("carlost")
        raw.forEach { line("raw", it.value) }
        added.forEach { line("added", it) }
        for ((s, ids) in seen) ids.forEach { line("seen", s, it.toString()) }
        for ((s, how) in restoredBy) line("restored", s, how.name)
        return sb.toString()
    }

    // ---- reading ----

    private fun load() {
        val current = readChecked(file)
        if (current != null) return absorb(current)
        // A complete, synced temp file is the newest state when the current file is missing or wrong.
        val temps = listOf(tmp1, tmp2).mapNotNull { f -> readChecked(f)?.let { f to it } }
        val newest = temps.maxWithOrNull(compareBy({ it.first.lastModified() }, { it.first == tmp2 }))
        if (newest != null) {
            if (file.exists()) problemSet.add(RESTORED)
            absorb(newest.second)
            // Put it in place at once so the next save never truncates the only good copy. But not with a car in it: then
            // the next start would take that for the tester's choice. Until what is written here is in place it stays.
            if (loseCar()) {
                part = if (newest.first == tmp1) tmp2 else tmp1
                return save()
            }
            try { moveIn(newest.first) } catch (t: Throwable) {
                problemSet.add("progress: ${t.javaClass.simpleName}")
                part = if (newest.first == tmp1) tmp2 else tmp1
            }
            return
        }
        val previous = readChecked(bak)
        if (previous != null) {
            problemSet.add(RESTORED)
            absorb(previous)
            loseCar()
            return
        }
        if (file.exists() || bak.exists()) {
            loseCar()
            problemSet.add("progress: could not be read")
        }
    }

    /** Whether there was one. */
    private fun loseCar(): Boolean {
        val had = profile != null
        profile = null
        lostCar = true
        return had
    }

    private fun readChecked(f: File): String? =
        try { if (f.exists()) checkedBody(f.readBytes()) else null } catch (t: Throwable) { null }

    /** The text after the header line, or null when the header or checksum is wrong. */
    private fun checkedBody(bytes: ByteArray): String? {
        val nl = bytes.indexOf('\n'.code.toByte())
        if (nl < 0) return null
        val head = String(bytes, 0, nl, Charsets.UTF_8).split(' ')
        if (head.size != 3 || head[0] != MAGIC || head[1].toIntOrNull() == null) return null
        val rest = bytes.copyOfRange(nl + 1, bytes.size)
        if (head[2].toLongOrNull(16) != CRC32().apply { update(rest) }.value) return null
        return String(rest, Charsets.UTF_8)
    }

    private fun absorb(body: String) {
        val rawSet = LinkedHashSet<SectionId>()
        val addedList = ArrayList<String>()
        for (text in body.split('\n')) {
            if (text.isEmpty()) continue
            val f = text.split('\t').map { unesc(it) }
            when (f[0]) {
                "m" -> {
                    val outcome = f.getOrNull(3)?.let { n -> Outcome.entries.firstOrNull { it.name == n } }
                    if (f.size >= 4 && outcome != null && (f.size - 4) % 2 == 0) {
                        val answers = LinkedHashMap<String, String>()
                        for (j in 4 until f.size step 2) answers[f[j]] = f[j + 1]
                        entries[f[1] to f[2]] = Entry(outcome, answers)
                    }
                }
                "orig" -> f.getOrNull(1)?.toIntOrNull()?.takeIf { it > 0 }?.let { original = it }
                "lost" -> lost = true
                "carlost" -> lostCar = true
                "profile" -> f.getOrNull(1)?.let { profile = it }
                "raw" -> f.getOrNull(1)?.let { rawSet.add(SectionId(it)) }
                "added" -> f.getOrNull(1)?.let { addedList.add(it) }
                "seen" -> {
                    val id = f.getOrNull(2)?.toIntOrNull()
                    if (id != null && id > 0) seen.getOrPut(f[1]) { LinkedHashSet() }.add(id)
                }
                "restored" -> {
                    val how = f.getOrNull(2)?.let { n -> Restored.entries.firstOrNull { it.name == n } }
                    if (how != null) restoredBy[f[1]] = how
                }
            }
        }
        raw = rawSet; added = addedList
        if (lostCar) profile = null
    }

    private fun esc(s: String): String {
        val sb = StringBuilder(s.length)
        for (c in s) when (c) {
            '\\' -> sb.append("\\\\")
            '\t' -> sb.append("\\t")
            '\n' -> sb.append("\\n")
            '\r' -> sb.append("\\r")
            else -> sb.append(c)
        }
        return sb.toString()
    }

    private fun unesc(s: String): String {
        if ('\\' !in s) return s
        val sb = StringBuilder(s.length)
        var i = 0
        while (i < s.length) {
            val c = s[i]
            if (c == '\\' && i + 1 < s.length) {
                i++
                sb.append(when (s[i]) { 't' -> '\t'; 'n' -> '\n'; 'r' -> '\r'; else -> s[i] })
            } else sb.append(c)
            i++
        }
        return sb.toString()
    }

    private companion object {
        const val MAGIC = "carsurvey-progress"
        const val VERSION = 1
        const val RESTORED = "progress: restored the previous copy"
    }
}
