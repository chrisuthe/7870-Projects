package com.chrisuthe.carsurvey.ui

import com.chrisuthe.carsurvey.MainActivity
import com.chrisuthe.carsurvey.flow.Place
import com.chrisuthe.carsurvey.flow.RunStart
import com.chrisuthe.carsurvey.flow.StartView
import com.chrisuthe.carsurvey.flow.Words

internal class RunStartScreen(host: MainActivity, private val place: Place.Start) : PageScreen(host) {
    override fun page(): Page {
        val s = place.section
        val id = flow.live
        val view = flow.startView(place, id)
        return Page(
            flow.title(s),
            buildList {
                if (flow.run?.section == s && !flow.recording) add(Para(Words.STOPPED, Style.WARN))
                addAll(warnings())
                add(Para(Words.setting(id), Style.STRONG))
                if (!flow.recording) add(Para(Words.BLUETOOTH, Style.STRONG))
                if (view == StartView.MATCH && flow.unchanged(id)) add(Para(Words.UNCHANGED, Style.WARN))
                for (line in flow.startWords(place, view, id)) add(Para(line))
            },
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
            others = buildList {
                if (flow.run == null && flow.mayRename(s)) add(btn("RENAME") { flow.rename() })
                add(btn("HOME") { flow.home() })
            },
            status = status(s),
            slow = true,
        )
    }
}

internal class SureScreen(host: MainActivity, private val place: Place.Sure) : PageScreen(host) {
    override fun page(): Page {
        val s = place.start.section
        return Page(
            "Carry on without tests?",
            buildList {
                addAll(warnings())
                add(Para(Words.setting(flow.live), Style.STRONG))
                if (!flow.recording) add(Para(Words.BLUETOOTH, Style.STRONG))
                add(Para(Words.sure(flow.stepsOf(s).size), Style.STRONG))
                add(Para("The tests that press buttons are left out."))
            },
            primary = listOf(primary("YES, RECORD THEM") { flow.sure() }, btn("BACK") { flow.back() }),
            others = listOf(btn("HOME") { flow.home() }),
            status = status(s),
            slow = true,
        )
    }
}

/** The run was begun with another setting. */
internal class AgainScreen(host: MainActivity, private val place: Place.Again) : PageScreen(host) {
    override fun page(): Page {
        val s = place.start.section
        return Page(
            flow.title(s),
            buildList {
                addAll(warnings())
                flow.begunWith(s)?.let { add(Para(Words.begunWith(it), Style.WARN)) }
                add(Para(Words.setting(flow.live), Style.STRONG))
                if (!flow.recording) add(Para(Words.BLUETOOTH, Style.STRONG))
                add(Para("To go on with it, tap HOME and choose the one it was begun with. Or start it again from the beginning: what is saved is kept until each step is done again."))
            },
            primary = listOf(primary("START THIS RUN AGAIN") { flow.startAgain() }),
            others = listOf(btn("HOME") { flow.home() }),
            status = status(s),
            slow = true,
        )
    }
}

/** The run was begun with a setting, and the head unit does not say which one is chosen now. */
internal class NoIdScreen(host: MainActivity, private val place: Place.NoId) : PageScreen(host) {
    override fun page(): Page {
        val s = place.start.section
        val waiting = flow.waitingForId
        return Page(
            flow.title(s),
            buildList {
                addAll(warnings())
                if (flow.run?.section == s && !flow.recording) add(Para(Words.STOPPED, Style.WARN))
                flow.begunWith(s)?.let { add(Para(Words.noId(it), Style.STRONG)) }
                if (!flow.recording) add(Para(Words.BLUETOOTH, Style.STRONG))
                add(if (waiting) Para(Words.WAITING, Style.STRONG) else Para("WAIT records, and goes on by itself when it has said so."))
            },
            primary = if (waiting) emptyList() else listOf(primary("WAIT") { flow.waitForId() }),
            others = listOf(btn("HOME") { flow.home() }),
            status = status(s),
            slow = true,
        )
    }
}

/** Before a section that is not a run. */
internal class BeginScreen(host: MainActivity, private val place: Place.Begin) : PageScreen(host) {
    override fun page() = Page(
        flow.title(place.section),
        buildList {
            addAll(warnings())
            addAll(said(Words.begin(place.section)))
            add(Para(Words.BLUETOOTH, Style.STRONG))
        },
        primary = listOf(primary("CONTINUE") { flow.beginSection() }),
        others = listOf(btn("HOME") { flow.home() }),
        status = status(place.section),
        slow = true,
    )
}

/** Before RESUME from Home. */
internal class ResumeScreen(host: MainActivity, private val place: Place.Resume) : PageScreen(host) {
    override fun page() = Page(
        "Go on with ${flow.title(place.section)}",
        buildList {
            addAll(warnings())
            add(Para(Words.BLUETOOTH, Style.STRONG))
            if (place.section.isRun) add(Para(Words.setting(flow.live))) else addAll(said(Words.begin(place.section)))
        },
        primary = listOf(primary("RESUME") { flow.resumeNow() }),
        others = listOf(btn("HOME") { flow.home() }),
        status = status(place.section),
        slow = true,
    )
}

/** While a section that was asked for does not come. */
internal class StartingScreen(host: MainActivity) : PageScreen(host) {
    override fun page() = Page(
        "Starting…",
        listOf(Para("This takes a moment longer than usual.")),
        primary = listOf(btn("CANCEL") { flow.cancelStart() }),
        status = flow.starting?.let { status(it.section) },
        slow = true,
    )
}

/** The tick, before a run's first step and after a resume. It shows what is in force, not what was tapped. */
internal class RawScreen(host: MainActivity, private val place: Place.Raw) : RunScreen(host, place.section) {
    override fun running(): Page {
        val id = flow.live
        val asks = RunStart.asksForRaw(id)
        return Page(
            "Full raw data?",
            buildList {
                addAll(warnings())
                add(Para(Words.setting(id), Style.STRONG))
                add(Para(if (asks || id == null) Words.RAW else "This app knows the messages of this one, so there is nothing to choose."))
                if (flow.rawLeaving) add(Para("One moment...", Style.STRONG))
            },
            ticks = if (asks || id == null) {
                val ready = asks && !flow.rawLeaving && flow.state?.section == place.section
                listOf(Tick(Words.RAW_TICK, flow.state?.fullRaw == true, ready) { flow.tickRaw(id) })
            } else emptyList(),
            primary = if (flow.rawLeaving) listOf(btn("CONTINUE", Look.GREY) {}) else listOf(primary("CONTINUE") { flow.rawDone() }),
            others = listOf(btn("HOME") { flow.home() }),
            status = status(place.section),
        )
    }
}
