package com.chrisuthe.carsurvey.ui

import android.os.SystemClock
import com.chrisuthe.carsurvey.DebugMenu
import com.chrisuthe.carsurvey.MainActivity
import com.chrisuthe.carsurvey.core.SectionId
import com.chrisuthe.carsurvey.core.Step
import com.chrisuthe.carsurvey.flow.Place
import com.chrisuthe.carsurvey.flow.RunStart
import com.chrisuthe.carsurvey.flow.Stage
import com.chrisuthe.carsurvey.flow.StepRun
import com.chrisuthe.carsurvey.flow.StepRun.Phase
import com.chrisuthe.carsurvey.flow.Words
import com.chrisuthe.carsurvey.flow.secondsLeft

/** One step of a run, whatever it asks for. */
internal class StepScreen(host: MainActivity, private val place: Place.AtStep) : PageScreen(host) {
    override fun page(): Page {
        val run = flow.step
        if (run == null || !flow.recording) return stopped(flow, place.section, { status(place.section) }, ::btn)
        val steps = flow.stepsOf(place.section)
        val step = place.step
        return Page(
            step.label,
            buildList {
                add(Para("Step ${steps.indexOf(step) + 1} of ${steps.size}"))
                addAll(warnings())
                addAll(settingLines())
                addAll(changes(run))
                addAll(asked(run))
            },
            fields = if (run.phase == Phase.WRITING) listOf(Field("step", "Type it here")) else emptyList(),
            buttons = buildList {
                if (step is Step.PhysicalButton) add(btn("NOT FITTED") { flow.notFitted() })
                add(btn("SKIP") { flow.skip() })
                add(btn("BACK") { flow.back() })
                add(btn("HOME") { flow.home() })
                if (step !is Step.Snapshot) DebugMenu.stepButton(step.id)?.let { add(it) }
            },
            primary = primaries(run),
            status = status(place.section),
        )
    }

    private fun settingLines(): List<Para> = buildList {
        val start = flow.run?.startId
        val live = flow.live
        if (start != null && live != null && live != start) add(Para(Words.idMoved(start, live), Style.WARN))
        if (RunStart.asksForRaw(live)) add(Para("Full raw data: " + if (flow.state?.fullRaw == true) "on" else "off"))
    }

    private fun changes(run: StepRun): List<Para> {
        val seen = run.seen?.takeIf { run.phase != Phase.WATCHING && run.phase != Phase.INTERRUPTED } ?: return emptyList()
        val lines = seen.shown()
        return listOf(Para(if (lines.isEmpty()) Words.NOTHING_CHANGED else "What changed:\n" + lines.joinToString("\n")))
    }

    private fun asked(run: StepRun): List<Para> = when (run.phase) {
        Phase.WATCHING -> listOf(
            Para(run.stage.text),
            Para("Watching... ${secondsLeft(run.endsAtMs, SystemClock.elapsedRealtime())}", Style.STRONG),
        )
        Phase.INTERRUPTED -> listOf(Para(Words.INTERRUPTED, Style.WARN))
        Phase.RESULT, Phase.DONE -> emptyList()
        else -> listOf(Para(run.stage.text, Style.STRONG))
    }

    private fun primaries(run: StepRun): List<Btn> = when (run.phase) {
        Phase.READY -> listOf(primary("I'M DOING IT NOW") { flow.go() })
        Phase.INTERRUPTED -> listOf(primary("DO IT AGAIN") { flow.again() })
        Phase.ASKING -> (run.stage as Stage.Ask).options.map { o -> primary(o.label) { flow.answer(o.value) } }
        Phase.WRITING -> listOf(primary("NEXT") { flow.write() })
        Phase.RESULT -> listOf(primary("NEXT") { flow.nextPage() })
        // It holds the place, so that no other button moves to where a finger is.
        Phase.WATCHING, Phase.DONE -> listOf(btn("WATCHING", Look.GREY) {})
    }
}

internal class FinishedScreen(host: MainActivity, private val section: SectionId) : PageScreen(host) {
    override fun page() = Page(
        "${flow.title(section)}: finished",
        buildList {
            add(Para("Thank you. This part is done and saved."))
            if (DebugMenu.ENABLED && flow.state?.profile != null) add(Para("Touch tests come next"))
        },
        primary = listOf(primary("HOME") { flow.back() }),
        status = status(section),
    )
}
