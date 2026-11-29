package com.chrisuthe.carsurvey.flow

import com.chrisuthe.carsurvey.core.AnswerKeys
import com.chrisuthe.carsurvey.core.Outcome
import com.chrisuthe.carsurvey.core.SectionId
import com.chrisuthe.carsurvey.core.Step

/** What came of reading which apps were used. */
internal sealed interface UsageResult {
    data class Saved(val events: Int, val cut: Boolean) : UsageResult
    data object NoAccess : UsageResult

    /** Android gave nothing. */
    data object Nothing : UsageResult
    data object NotSaved : UsageResult
}

/** Which apps were used, as Android tells it. */
internal interface Usage {
    /** Whether the tester gave this app access to it. */
    val allowed: Boolean

    /**
     * Reads it and writes the file, on a thread of its own. Without [events] only what is known of this app and the
     * unit's start. [onDone] comes later.
     */
    fun read(events: Boolean, showAll: Boolean, onDone: (UsageResult) -> Unit)

    /** Takes away what a write that was killed left, on the same thread. */
    fun clean()
}

/** Apps and restarts. Nothing is recorded for it, and nothing is read without a tap. */
internal class AppsFlow(private val flow: Flow, private val usage: Usage) {
    /** As it was when the page was opened, or when the tester came back to it. */
    var allowed = false
        private set

    /** The second box. */
    var showAll = false
        private set
    var reading = false
        private set

    /** What [read] came to on this visit, if it was not a result. */
    var failed: UsageResult? = null
        private set

    /** SKIP was tapped, and what it writes is not written yet. [reading] is true too. */
    var skipping = false
        private set

    /** What it writes could not be written. */
    var skipFailed = false
        private set

    /** What ends after the page was left says nothing on another visit. */
    private var visit = 0

    /** The unit has no screen on which the access could be given. */
    var screenMissing = false
        private set

    /** What was read on this visit. */
    var result: UsageResult.Saved? = null
        private set

    private val here: Boolean get() = flow.place == Place.Apps
    private val saved: Saved? get() = flow.saved(SectionId.APPS, Step.Apps.id)

    /** Never instead of what was read. */
    val canSkip: Boolean get() = !reading && saved?.outcome != Outcome.DONE

    /** How many events were saved on an earlier visit. */
    val before: String? get() = saved?.takeIf { it.outcome == Outcome.DONE }?.answers?.get(EVENTS)

    fun open() {
        visit++
        showAll = false
        failed = null
        skipFailed = false
        screenMissing = false
        result = null
        usage.clean()
        look()
    }

    /** Whether there is access now. */
    fun look() {
        allowed = usage.allowed
    }

    fun tick() {
        if (here && !reading) showAll = !showAll
    }

    fun noScreen() {
        if (here) screenMissing = true
    }

    /** READ IT NOW. */
    fun read() {
        if (!here || reading || !allowed) return
        val all = showAll
        val mine = visit
        reading = true
        failed = null
        skipFailed = false
        result = null
        usage.read(events = true, showAll = all) { r ->
            reading = false
            val same = mine == visit
            when {
                r is UsageResult.Nothing || r is UsageResult.NotSaved -> if (same) failed = r
                r is UsageResult.NoAccess -> if (same) allowed = false
                r is UsageResult.Saved -> {
                    if (same) result = r
                    val answers = mapOf(EVENTS to r.events.toString(), "cut" to r.cut.toString(), "allNames" to all.toString())
                    flow.mark(SectionId.APPS, Step.Apps.id, Outcome.DONE, answers)
                }
            }
        }
    }

    /** SKIP. What needs no access is written all the same. */
    fun skip() {
        if (!here || !canSkip) return
        flow.mark(SectionId.APPS, Step.Apps.id, Outcome.SKIPPED, emptyMap())
        val mine = visit
        reading = true
        skipping = true
        failed = null
        skipFailed = false
        usage.read(events = false, showAll = false) { r ->
            reading = false
            skipping = false
            if (here && mine == visit) {
                if (r is UsageResult.Saved) flow.home() else skipFailed = true
            }
        }
    }

    /** NEXT, after a SKIP whose file failed. */
    fun next() {
        if (here && skipFailed) flow.home()
    }

    fun page(): List<Said> = Words.apps(this)

    private companion object {
        const val EVENTS = "events"
    }
}

/** Notes: one text, saved as it is typed whenever the page is left. */
internal class NotesFlow(private val flow: Flow) {
    private val saved: Saved? get() = flow.saved(SectionId.NOTES, Step.Notes.id)
    private val text: String get() = saved?.answers?.get(AnswerKeys.NOTE).orEmpty()

    fun open() {
        flow.drafts[DRAFT] = text
    }

    /** The page is left, or the app. */
    fun save() {
        if (flow.place != Place.Notes) return
        val typed = flow.drafts[DRAFT].orEmpty()
        if (typed == text) return
        if (typed.isBlank()) flow.mark(SectionId.NOTES, Step.Notes.id, Outcome.SKIPPED, emptyMap())
        else flow.mark(SectionId.NOTES, Step.Notes.id, Outcome.DONE, mapOf(AnswerKeys.NOTE to typed))
    }

    /** SAVE. */
    fun leave() {
        if (flow.place == Place.Notes) flow.home()
    }

    val canSkip: Boolean get() = saved == null

    fun skip() {
        if (flow.place != Place.Notes) return
        save()
        if (canSkip) flow.mark(SectionId.NOTES, Step.Notes.id, Outcome.SKIPPED, emptyMap())
        flow.home()
    }

    companion object {
        const val DRAFT = "notes"
    }
}
