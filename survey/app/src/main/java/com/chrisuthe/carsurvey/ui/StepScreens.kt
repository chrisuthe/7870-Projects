package com.chrisuthe.carsurvey.ui

import android.os.SystemClock
import com.chrisuthe.carsurvey.DebugMenu
import com.chrisuthe.carsurvey.MainActivity
import com.chrisuthe.carsurvey.core.Outcome
import com.chrisuthe.carsurvey.core.SectionId
import com.chrisuthe.carsurvey.core.Step
import com.chrisuthe.carsurvey.flow.AudioFlow
import com.chrisuthe.carsurvey.flow.Place
import com.chrisuthe.carsurvey.flow.RunStart
import com.chrisuthe.carsurvey.flow.Saved
import com.chrisuthe.carsurvey.flow.Stage
import com.chrisuthe.carsurvey.flow.StepRun
import com.chrisuthe.carsurvey.flow.StepRun.Phase
import com.chrisuthe.carsurvey.flow.Words
import com.chrisuthe.carsurvey.flow.secondsLeft

/** A screen within a run. It gives way while nothing is recorded, or while the setting is not the run's. */
internal abstract class RunScreen(host: MainActivity, protected val section: SectionId) : PageScreen(host) {
    protected abstract fun running(): Page

    /** What goes before everything else. */
    protected open fun first(): Page? = null

    final override fun page(): Page = first() ?: when {
        !flow.recording -> stopped()
        flow.moved -> moved()
        else -> running()
    }

    private fun stopped() = Page(
        Words.STOPPED.trimEnd('.'),
        buildList {
            addAll(warnings())
            add(Para("${flow.title(section)} is not being recorded now. What you did so far is kept."))
            add(Para(Words.BLUETOOTH, Style.STRONG))
            add(Para("Then tap RESUME to go on where you were."))
        },
        primary = listOf(primary("RESUME") { flow.resumeNow() }),
        others = listOf(btn("HOME") { flow.home() }),
        status = status(section),
        slow = true,
    )

    private fun moved(): Page {
        val start = flow.run?.startId
        return Page(
            "The CAN setting changed",
            buildList {
                addAll(warnings())
                if (start != null) add(Para(Words.moved(start, flow.live), Style.STRONG))
                add(Para("Nothing is recorded into this run's steps until it is put back."))
                if (flow.movedWaiting && start != null) add(Para("Waiting until it is ${Words.id(start)} again…", Style.STRONG))
            },
            primary = if (flow.movedWaiting) emptyList() else listOf(primary("PUT IT BACK AND GO ON") { flow.goOn() }),
            others = listOf(btn("HOME") { flow.home() }),
            status = status(section),
            slow = true,
        )
    }

    protected fun savedLines(saved: Saved?): List<Para> = when (saved?.outcome) {
        null -> listOf(Para("Not done yet.", Style.STRONG))
        Outcome.SKIPPED -> listOf(Para("Skipped.", Style.STRONG))
        Outcome.NOT_FITTED -> listOf(Para("Not fitted.", Style.STRONG))
        Outcome.DONE -> listOf(Para("Done before.", Style.STRONG)) +
            Words.saved(saved.answers).takeIf { it.isNotEmpty() }?.let { listOf(Para(it.joinToString("\n"))) }.orEmpty()
    }

    protected fun number(step: Step) = flow.stepsOf(section).let { Para("Step ${it.indexOf(step) + 1} of ${it.size}") }
}

/** One step of a run, whatever it asks for. */
internal open class StepScreen(host: MainActivity, place: Place.AtStep) : RunScreen(host, place.section) {
    protected val step = place.step

    override fun running(): Page {
        val run = flow.step ?: return doneBefore()
        val waiting = !flow.mayWatch && (run.phase == Phase.READY || run.phase == Phase.INTERRUPTED)
        return Page(
            step.label,
            buildList {
                add(number(step))
                addAll(warnings())
                if (waiting) {
                    if (run.phase == Phase.INTERRUPTED) add(Para(run.interruption, Style.WARN))
                    add(Para(Words.WAITING, Style.STRONG))
                } else {
                    // The question first: on a low screen the list may be under it.
                    addAll(asked(run))
                    addAll(changes(run))
                }
            },
            fields = if (writes(run)) listOf(Field("step", "Type it here")) else emptyList(),
            ticks = ticks(run),
            shortTicks = true,
            primary = if (waiting) emptyList() else primaries(run),
            others = mine(run) + others(waiting),
            status = status(section),
        )
    }

    private fun doneBefore() = Page(
        step.label,
        listOf(number(step)) + warnings() + savedLines(flow.saved(section, step.id)),
        primary = listOf(primary("NEXT") { flow.next() }, btn("DO IT AGAIN") { flow.redo() }),
        others = listOf(btn("BACK") { flow.back() }, btn("HOME") { flow.home() }) + raw(),
        status = status(section),
    )

    private fun others(waiting: Boolean): List<Btn> = buildList {
        if (flow.canSkip) {
            if (step is Step.PhysicalButton && !waiting) add(btn("NOT FITTED") { flow.notFitted() })
            add(btn("SKIP") { flow.skip() })
        } else if (!waiting) {
            add(btn("NEXT STEP") { flow.next() })
        }
        if (!waiting) add(btn("BACK") { flow.back() })
        add(btn("HOME") { flow.home() })
        addAll(raw())
        if (section.isRun && step !is Step.Snapshot && !waiting) DebugMenu.stepButton(step.id)?.let { add(it) }
    }

    private fun raw(): List<Btn> = when {
        flow.state?.fullRaw == true -> listOf(btn(Words.RAW_ON) { flow.turnOffRaw() })
        RunStart.asksForRaw(flow.live) -> listOf(btn("Full raw data: off", Look.GREY) {})
        else -> emptyList()
    }

    private fun changes(run: StepRun): List<Para> {
        val seen = run.seen?.takeIf { run.phase != Phase.WATCHING && run.phase != Phase.INTERRUPTED } ?: return emptyList()
        val lines = seen.shown()
        return listOf(Para(if (lines.isEmpty()) Words.NOTHING_CHANGED else "What changed:\n" + lines.joinToString("\n")))
    }

    private fun writes(run: StepRun): Boolean = when (val s = run.stage) {
        is Stage.Write -> run.phase == Phase.WRITING
        is Stage.Ask -> run.phase == Phase.ASKING && s.note
        is Stage.Pick -> run.phase == Phase.PICKING && s.note
        else -> false
    }

    private fun ticks(run: StepRun): List<Tick> = (run.stage as? Stage.Pick)?.takeIf { run.phase == Phase.PICKING }?.options.orEmpty()
        .map { o -> Tick(o.label, o.value in run.picked, true) { flow.pick(o.value) } }

    /** The buttons of this step alone, beside those that every step has. */
    private fun mine(run: StepRun): List<Btn> =
        listOfNotNull(btn("NOT SURE") { flow.notSure() }.takeIf { run.phase == Phase.WRITING && (run.stage as? Stage.Write)?.notSure == true })

    protected open fun asked(run: StepRun): List<Para> = when (run.phase) {
        Phase.WATCHING -> listOf(
            Para(run.stage.text),
            Para("Watching... ${secondsLeft(run.endsAtMs, SystemClock.elapsedRealtime())}", Style.STRONG),
        )
        Phase.INTERRUPTED -> listOf(Para(run.interruption, Style.WARN))
        Phase.WRITING -> listOf(Para(run.stage.text, Style.STRONG), Para(Words.NO_NAMES))
        Phase.RESULT, Phase.DONE -> emptyList()
        else -> listOf(Para(run.stage.text, Style.STRONG)) + listOfNotNull(Para(Words.NO_NAMES).takeIf { writes(run) })
    }

    protected open fun primaries(run: StepRun): List<Btn> = when (run.phase) {
        Phase.READY -> if (run.stage is Stage.Wait) listOf(watching()) else listOf(primary("I'M DOING IT NOW") { flow.go() })
        Phase.INTERRUPTED -> listOf(primary("DO IT AGAIN") { flow.again() })
        Phase.ASKING -> (run.stage as Stage.Ask).options.map { o -> primary(o.label) { flow.answer(o.value) } }
        Phase.WRITING -> listOf(primary("NEXT") { flow.write() })
        Phase.RESULT -> listOf(primary("NEXT") { flow.nextPage() })
        Phase.WATCHING -> when {
            (run.stage as? Stage.Do)?.byHand != true -> listOf(watching())
            flow.mayBeDone -> listOf(primary("DONE") { flow.done() })
            else -> listOf(btn("DONE", Look.GREY) {})
        }
        Phase.TELLING -> listOf(primary("IT IS SET") { flow.told() })
        Phase.PICKING -> listOf(choose())
        Phase.DONE -> listOf(watching())
    }

    protected fun choose() = if (flow.mayChoose) primary("NEXT") { flow.choose() } else btn("NEXT", Look.GREY) {}

    /** It holds the place, so that no other button moves to where a finger is. */
    private fun watching() = btn("WATCHING", Look.GREY) {}
}

/** One tone: PLAY, the level, and where it is heard. */
internal class SoundScreen(host: MainActivity, place: Place.AtStep) : StepScreen(host, place) {
    override fun asked(run: StepRun): List<Para> {
        val audio = flow.audio
        if (run.tone == null) return super.asked(run)
        return super.asked(run) + listOfNotNull(
            audio.problem?.let { Para(Words.noSound(it), Style.WARN) },
            Para(Words.level(audio.level, audio.playing)),
        )
    }

    override fun primaries(run: StepRun): List<Btn> {
        val audio = flow.audio
        if (run.tone == null) return super.primaries(run)
        fun look(on: Boolean) = if (on) Look.PLAIN else Look.GREY
        return listOf(
            btn("QUIETER", look(audio.level > 1)) { flow.quieter() },
            btn("LOUDER", look(audio.level < AudioFlow.MAX_LEVEL)) { flow.louder() },
            primary("PLAY") { flow.play() }, // It looks the same while it plays: another look would not take a tap for a moment.
            choose(),
        )
    }
}

/** What was saved of one step, without recording anything. */
internal class LookScreen(host: MainActivity, private val place: Place.Look) : PageScreen(host) {
    override fun page(): Page {
        val steps = flow.allOf(place.section)
        val saved = flow.saved(place.section, place.step.id)
        return Page(
            place.step.label,
            buildList {
                add(Para("Step ${steps.indexOf(place.step) + 1} of ${steps.size}"))
                add(
                    Para(
                        when (saved?.outcome) {
                            null -> "Not done yet."
                            Outcome.SKIPPED -> "Skipped."
                            Outcome.NOT_FITTED -> "Not fitted."
                            Outcome.DONE -> "Done before."
                        },
                        Style.STRONG,
                    ),
                )
                saved?.let { Words.saved(it.answers) }?.takeIf { it.isNotEmpty() }?.let { add(Para(it.joinToString("\n"))) }
            },
            primary = listOf(primary("NEXT") { flow.next() }, btn("DO IT AGAIN") { flow.redo() }),
            others = listOf(btn("BACK") { flow.back() }, btn("HOME") { flow.home() }),
        )
    }
}

internal class FinishedScreen(host: MainActivity, private val section: SectionId) : PageScreen(host) {
    override fun page() = Page(
        "${flow.title(section)}: finished",
        buildList {
            addAll(warnings())
            add(Para("Thank you. This part is done."))
        },
        primary = listOf(primary("HOME") { flow.back() }),
        status = status(section),
    )
}
