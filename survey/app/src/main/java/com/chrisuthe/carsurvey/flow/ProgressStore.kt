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
import java.util.concurrent.FutureTask

/** What the screens know of the saved progress. Never changes. */
internal data class Snap(
    val loaded: Boolean = false,
    val outcomes: Map<SectionId, Map<String, Outcome>> = emptyMap(),
    val answers: Map<SectionId, Map<String, Map<String, String>>> = emptyMap(),
    val originalId: Int? = null,
    val originalLost: Boolean = false,
    val profileKey: String? = null,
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

private fun surveyOf(profileKey: String?, added: List<String>) =
    Survey(Profiles.ALL.firstOrNull { it.key == profileKey }, added)

/**
 * The one [Progress] of the process, which every engine is given too. Everything here happens in order on one
 * thread of its own, so that the main thread never waits for the disk: it only reads [snapshot]. [onChange] is
 * called on that thread.
 *
 * Beside it there is the [LastFile], with the section that RESUME goes to and a second copy of the original id. If
 * the progress cannot be read the id comes from there, before any engine has it. If no id was read there, it is lost:
 * no id that comes later may become it. Whatever else goes wrong there ends in lost too.
 */
internal class ProgressStore(
    private val dir: File,
    private val executor: Executor =
        Executors.newSingleThreadExecutor { Thread(it, "survey-store").apply { isDaemon = true } },
    private val lastFile: LastFile = LastFile(dir),
    private val list: (File) -> Array<String>? = { it.list() },
    private val onChange: () -> Unit = {},
) {
    private val loading = FutureTask { open() }

    // Only used on the thread.
    private val own = LinkedHashSet<String>()
    private var last = LastFile.Content(null, null)
    private var lastWritten: LastFile.Content? = null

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

    private fun open(): Progress {
        dir.mkdirs()
        val names = try {
            list(dir)
        } catch (t: Throwable) {
            problem(t)
            null
        }
        val p = Progress(File(dir, PROGRESS))
        try {
            settleOriginal(p, names)
        } catch (t: Throwable) {
            problem(t)
            p.loseOriginal() // Which does nothing to one that is known.
        }
        return p
    }

    /** No original id yet: only if there is nothing at all, or a progress that can be read and says so. */
    private fun settleOriginal(p: Progress, names: Array<String>?) {
        val read = lastFile.read()
        lastWritten = read.content?.takeIf { read.current }
        last = read.content ?: last
        if (p.originalId != null || p.originalLost) return
        val beside = read.content?.original
        val nothing = names != null && names.none { it.startsWith(PROGRESS) || it.startsWith(LastFile.NAME) }
        val readable = names != null && p.problems.isEmpty() && File(dir, PROGRESS).isFile
        if (beside != null) p.originalId = beside else if (!nothing && !readable) p.loseOriginal()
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
        if (now == snapshot) return
        snapshot = now
        onChange()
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
            outcomes = recorded.associateWith { s -> p.recorded(s).associateWith { checkNotNull(p.outcome(s, it)) } },
            answers = recorded.associateWith { s -> p.recorded(s).associateWith { p.answers(s, it) } },
            originalId = p.originalId,
            originalLost = p.originalLost,
            profileKey = key,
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
    }
}
