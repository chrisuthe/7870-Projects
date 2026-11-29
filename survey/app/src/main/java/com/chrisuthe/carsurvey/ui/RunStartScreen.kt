package com.chrisuthe.carsurvey.ui

import com.chrisuthe.carsurvey.MainActivity
import com.chrisuthe.carsurvey.flow.Flow
import com.chrisuthe.carsurvey.flow.Place
import com.chrisuthe.carsurvey.flow.RunStart
import com.chrisuthe.carsurvey.flow.StartView
import com.chrisuthe.carsurvey.flow.Words

internal class RunStartScreen(host: MainActivity, private val place: Place.Start) : PageScreen(host) {
    override fun page(): Page {
        val s = place.section
        val kind = RunStart.kind(s)
        val view = flow.startView(place)
        val original = flow.original
        return Page(
            flow.title(s),
            buildList {
                if (flow.run?.section == s && !flow.recording) add(Para(Words.STOPPED, Style.WARN))
                addAll(warnings())
                add(Para(Words.setting(flow.live), Style.STRONG))
                if (!flow.recording) add(Para(Words.BLUETOOTH))
                for (line in Words.start(view, kind, flow.title(s))) add(Para(line))
                if (kind == RunStart.Kind.CURRENT && original != null && flow.live != null && flow.live != original) {
                    add(Para(Words.notOriginal(original), Style.WARN))
                }
            },
            buttons = listOf(btn("HOME") { flow.home() }),
            primary = when (view) {
                StartView.READY, StartView.MATCH -> listOf(primary("CONTINUE") { flow.proceed() })
                StartView.INTRO -> listOf(primary("I'M CHANGING IT NOW") { flow.changing() })
                StartView.INTRO_OR_READY -> listOf(
                    primary("I'M CHANGING IT NOW") { flow.changing() },
                    btn("IT IS CHOSEN ALREADY") { flow.proceed() },
                )
                StartView.NO_ID, StartView.CHANGING, StartView.OTHER ->
                    listOf(btn("CARRY ON WITHOUT TESTS") { flow.carryOn() })
            },
            status = status(s),
        )
    }
}

/** While a section that was asked for does not come. */
internal class StartingScreen(host: MainActivity) : PageScreen(host) {
    override fun page() = Page(
        "Starting…",
        listOf(Para("This takes a moment longer than usual.")),
        primary = listOf(btn("CANCEL") { flow.cancelStart() }),
        status = flow.starting?.let { status(it.section) },
    )
}

/** The tick, before a run's first step and after a resume. It shows what is in force, not what was tapped. */
internal class RawScreen(host: MainActivity, private val place: Place.Raw) : PageScreen(host) {
    override fun page(): Page {
        if (!flow.recording) return stopped(flow, place.section, { status(place.section) }, ::btn)
        val id = flow.live
        val asks = RunStart.asksForRaw(id)
        return Page(
            "Full raw data?",
            buildList {
                addAll(warnings())
                add(Para(Words.setting(id), Style.STRONG))
                add(Para(if (asks || id == null) Words.RAW else "This app knows the messages of this one, so there is nothing to choose."))
            },
            tick = if (asks || id == null) {
                val ready = asks && flow.state?.section == place.section
                Tick(Words.RAW_TICK, flow.state?.fullRaw == true, ready, act { flow.tapped(Words.RAW_TICK); flow.tickRaw(id) })
            } else null,
            buttons = listOf(btn("HOME") { flow.home() }),
            primary = listOf(primary("CONTINUE") { flow.rawDone() }),
            status = status(place.section),
        )
    }
}

/** What every screen of a run becomes when nothing is recorded any more. */
internal fun stopped(
    flow: Flow,
    section: com.chrisuthe.carsurvey.core.SectionId,
    status: () -> String,
    btn: (String, Look, () -> Unit) -> Btn,
) = Page(
    Words.STOPPED.trimEnd('.'),
    listOf(
        Para("${flow.title(section)} is not being recorded now. What you did so far is kept."),
        Para("Tap RESUME to go on where you were."),
    ),
    buttons = listOf(btn("HOME", Look.PLAIN) { flow.home() }),
    primary = listOf(btn("RESUME", Look.PRIMARY) { flow.resumeHere() }),
    status = status(),
)
