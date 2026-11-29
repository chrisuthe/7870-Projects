package com.chrisuthe.carsurvey.flow

import com.chrisuthe.carsurvey.core.Outcome
import com.chrisuthe.carsurvey.core.Profiles
import com.chrisuthe.carsurvey.core.Progress
import com.chrisuthe.carsurvey.core.Restored
import com.chrisuthe.carsurvey.core.SectionId
import com.chrisuthe.carsurvey.core.Survey
import java.io.File
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.FutureTask

/** What the screens know of the saved progress. Never changes. */
internal data class Snap(
    val loaded: Boolean = false,

    /** It is of the progress. A snapshot that could not be made is [loaded] all the same. */
    val read: Boolean = false,
    val outcomes: Map<SectionId, Map<String, Outcome>> = emptyMap(),
    val answers: Map<SectionId, Map<String, Map<String, String>>> = emptyMap(),
    val originalId: Int? = null,
    val originalLost: Boolean = false,
    val profileKey: String? = null,

    /** There was an answer to which car it is, or may have been, and it is not known any more. */
    val carLost: Boolean = false,
    val added: List<String> = emptyList(),
    val idsSeen: Map<SectionId, List<Int>> = emptyMap(),
    val restored: Map<SectionId, Restored> = emptyMap(),
    val problems: List<String> = emptyList(),
    val saving: Boolean = true,
    val last: SectionId? = null,
) {
    val survey: Survey get() = surveyOf(profileKey, added)

    fun saved(s: SectionId, step: String): Saved? =
        outcomes[s]?.get(step)?.let { Saved(it, answers[s]?.get(step).orEmpty()) }
}

/** What there is of one step. */
internal data class Saved(val outcome: Outcome, val answers: Map<String, String>)

internal fun surveyOf(profileKey: String?, added: List<String>) =
    Survey(Profiles.ALL.firstOrNull { it.key == profileKey }, added)

/**
 * The one [Progress] of the process, which every engine is given too. Everything here happens in order on one
 * thread of its own, so that the main thread never waits for the disk: it only reads [snapshot]. [onChange] is
 * called on that thread, and so is [onProblem], once for each thing that goes wrong.
 *
 * Beside it there is the [LastFile], with the section that RESUME goes to and a second copy of the original id. If
 * the progress has no id, or cannot be read, the id comes from there, or from what a save that did not end left,
 * before any engine has it. If anything there cannot be read, or such a save left no id, it is lost: no id that
 * comes later may become it. Whatever else goes wrong there ends in lost too.
 */
internal class ProgressStore(
    private val dir: File,
    private val executor: Executor =
        Executors.newSingleThreadExecutor { Thread(it, "survey-store").apply { isDaemon = true } },
    private val lastFile: LastFile = LastFile(dir),
    private val list: (File) -> Array<String>? = { it.list() },
    private val onProblem: (String) -> Unit = {},
    private val onChange: () -> Unit = {},
) {
    private val loading = FutureTask { open() }

    // Only used on the thread.
    private val own = LinkedHashSet<String>()
    private var last = LastFile.Content(null, null)
    private var lastWritten: LastFile.Content? = null
    private val told = HashSet<String>()

    @Volatile
    var snapshot = Snap()
        private set

    /** Once, before anything else. */
    fun load() = executor.execute {
        loading.run()
        publish()
    }

    /** Waits for the disk: never call it on the main thread. */
    fun await(): Progress = loading.get()

    /** Reads it again: the engine writes into it too. */
    fun refresh() = executor.execute { publish() }

    fun mark(section: SectionId, stepId: String, outcome: Outcome, answers: Map<String, String>) {
        val copy = LinkedHashMap(answers)
        change { it.mark(section, stepId, outcome, copy) }
    }

    fun setProfile(key: String) = change { it.profileKey = key }

    fun addRun(name: String) = change { it.addedRuns = it.addedRuns + name }

    fun renameRun(index: Int, name: String) = change { p ->
        p.addedRuns = p.addedRuns.mapIndexed { i, n -> if (i == index) name else n }
    }

    /** The run is done (again). */
    fun clearRestored(section: SectionId) = change { it.clearRestored(section) }

    /** The original setting is back, or the tester says so, which never weakens what was checked. */
    fun restored(how: Restored) = change { p ->
        for (s in Restore.toMark(snapOf(p), how)) p.setRestored(s, how)
    }

    /** The section that RESUME goes to. */
    fun setLast(section: SectionId) = change { last = last.copy(section = section) }

    /**
     * [what] gets the progress, or null if there is none, and what went wrong here. It comes after all that was given
     * before. Never wait for it on the main thread.
     */
    fun <T> ask(what: (Progress?, List<String>) -> T): Future<T> = FutureTask {
        val p = try {
            loading.get()
        } catch (t: Throwable) {
            problem(t)
            null
        }
        what(p, own.toList())
    }.also { executor.execute(it) }

    private fun open(): Progress {
        dir.mkdirs()
        val p = Progress(File(dir, PROGRESS))
        val names = try {
            list(dir)?.toList() // After it was read: that moves a temp file into place which is the progress.
        } catch (t: Throwable) {
            problem(t)
            null
        }
        try {
            settleOriginal(p, names)
        } catch (t: Throwable) {
            problem(t)
            p.loseOriginal() // Which does nothing to one that is known.
        }
        return p
    }

    /**
     * No original id yet: only if there is nothing at all, or if everything there is can be read and says so. An id
     * that is only in a file beside the progress is the original, unless another file there says otherwise.
     */
    private fun settleOriginal(p: Progress, names: List<String>?) {
        val read = lastFile.read(names.orEmpty())
        lastWritten = read.content?.takeIf { read.current }
        last = read.content ?: last
        if (p.originalId != null || p.originalLost) return
        val beside = names.orEmpty().filter { it.startsWith(PROGRESS) && it != PROGRESS }.associateWith { readable(it) }
        val ids = beside.values.mapNotNull { it?.originalId }.distinct()
        val id = read.content?.original ?: ids.singleOrNull().takeIf { beside.values.none { it?.originalLost == true } }
        if (id != null) {
            p.originalId = id
            return
        }
        val known = names ?: return p.loseOriginal()
        val nothing = known.none { it.startsWith(PROGRESS) || it.startsWith(LastFile.NAME) }
        // Saves that worked leave the progress and its .bak, and no temp file.
        val ordinary = p.problems.isEmpty() && File(dir, PROGRESS).isFile && !read.unreadable && ids.isEmpty() &&
            beside.all { (name, other) -> name == BAK && other != null && !other.originalLost }
        if (!nothing && !ordinary) p.loseOriginal()
    }

    /** Only to look into it: reading a file that is complete changes nothing. Null if it is not complete. */
    private fun readable(name: String): Progress? {
        val f = File(dir, name)
        return Progress(f).takeIf { f.isFile && it.problems.isEmpty() }
    }

    private fun change(what: (Progress) -> Unit) = executor.execute {
        guard { what(loading.get()) }
        publish()
    }

    private fun publish() {
        val now = try {
            val p = loading.get()
            saveLast(p)
            snapOf(p)
        } catch (t: Throwable) {
            problem(t)
            snapshot.copy(loaded = true, problems = (snapshot.problems + own).distinct())
        }
        for (p in now.problems) if (told.add(p)) tell(p)
        if (now == snapshot) return
        snapshot = now
        onChange()
    }

    private fun tell(problem: String) = try {
        onProblem(problem)
    } catch (_: Throwable) { // Nothing more can be done with it, and what was saved is to be seen all the same.
    }

    private fun saveLast(p: Progress) {
        last = last.copy(original = p.originalId)
        if (last == lastWritten || last == LastFile.Content(null, null)) return
        guard {
            lastFile.write(last)
            lastWritten = last
        }
    }

    private fun snapOf(p: Progress): Snap {
        val recorded = p.recordedSections()
        val key = p.profileKey
        val added = p.addedRuns
        val known = (surveyOf(key, added).sections() + recorded).distinct()
        return Snap(
            loaded = true,
            read = true,
            outcomes = recorded.associateWith { s -> p.recorded(s).associateWith { checkNotNull(p.outcome(s, it)) } },
            answers = recorded.associateWith { s -> p.recorded(s).associateWith { p.answers(s, it) } },
            originalId = p.originalId,
            originalLost = p.originalLost,
            profileKey = key,
            carLost = p.carLost,
            added = added,
            idsSeen = known.associateWith { p.idsSeen(it) }.filterValues { it.isNotEmpty() },
            restored = known.mapNotNull { s -> p.restored(s)?.let { s to it } }.toMap(),
            problems = (p.problems + own).distinct(),
            saving = p.saving,
            last = last.section,
        )
    }

    private inline fun guard(what: () -> Unit) {
        try {
            what()
        } catch (t: Throwable) {
            problem(t)
        }
    }

    private fun problem(t: Throwable) {
        own.add("store: ${t.javaClass.simpleName}")
    }

    private companion object {
        const val PROGRESS = "progress"
        const val BAK = "progress.bak"
    }
}
