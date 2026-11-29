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
    val profileKey: String? = null,
    val added: List<String> = emptyList(),
    val idsSeen: Map<SectionId, List<Int>> = emptyMap(),
    val restored: Map<SectionId, Restored> = emptyMap(),
    val problems: List<String> = emptyList(),
    val last: SectionId? = null,
) {
    val survey: Survey get() = surveyOf(profileKey, added)

    fun outcome(s: SectionId, step: String): Outcome? = outcomes[s]?.get(step)
    fun answers(s: SectionId, step: String): Map<String, String> = answers[s]?.get(step).orEmpty()
}

private fun surveyOf(profileKey: String?, added: List<String>) =
    Survey(Profiles.ALL.firstOrNull { it.key == profileKey }, added)

/**
 * The one [Progress] of the process, which every engine is given too. Everything here happens in order on one
 * thread of its own, so that the main thread never waits for the disk: it only reads [snapshot]. [onChange] is
 * called on that thread.
 */
internal class ProgressStore(
    private val dir: File,
    private val executor: Executor =
        Executors.newSingleThreadExecutor { Thread(it, "survey-store").apply { isDaemon = true } },
    private val onChange: () -> Unit = {},
) {
    private val loading = FutureTask {
        dir.mkdirs()
        Progress(File(dir, "progress"))
    }
    private val lastFile = File(dir, "last")

    // Only used on the thread.
    private val own = LinkedHashSet<String>()
    private var last: SectionId? = null

    @Volatile
    var snapshot = Snap()
        private set

    /** Once, before anything else. */
    fun load() = executor.execute {
        loading.run()
        guard { last = lastFile.takeIf { it.exists() }?.readText()?.trim()?.ifEmpty { null }?.let { SectionId(it) } }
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

    /** The run is done (again). */
    fun clearRestored(section: SectionId) = change { it.clearRestored(section) }

    /** The original setting is back, or the tester says so, which never weakens what was checked. */
    fun restored(how: Restored) = change { p ->
        for (s in Restore.toMark(snapOf(p), how)) p.setRestored(s, how)
    }

    /** The section that RESUME goes to. */
    fun setLast(section: SectionId) = change {
        last = section
        val part = File(dir, "last.tmp")
        part.writeText(section.value)
        if (!part.renameTo(lastFile)) {
            lastFile.writeText(section.value) // Where a rename does not replace.
            part.delete()
        }
    }

    private fun change(what: (Progress) -> Unit) = executor.execute {
        guard { what(loading.get()) }
        publish()
    }

    private fun publish() {
        val now = try {
            snapOf(loading.get())
        } catch (t: Throwable) {
            problem(t)
            snapshot.copy(loaded = true, problems = (snapshot.problems + own).distinct())
        }
        if (now == snapshot) return
        snapshot = now
        onChange()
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
            profileKey = key,
            added = added,
            idsSeen = known.associateWith { p.idsSeen(it) }.filterValues { it.isNotEmpty() },
            restored = known.mapNotNull { s -> p.restored(s)?.let { s to it } }.toMap(),
            problems = (p.problems + own).distinct(),
            last = last,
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
}
