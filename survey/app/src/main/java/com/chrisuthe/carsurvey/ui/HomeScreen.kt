package com.chrisuthe.carsurvey.ui

import com.chrisuthe.carsurvey.MainActivity
import com.chrisuthe.carsurvey.core.SectionId
import com.chrisuthe.carsurvey.flow.Place
import com.chrisuthe.carsurvey.flow.Restore
import com.chrisuthe.carsurvey.flow.Words
import com.chrisuthe.carsurvey.flow.exportButton
import java.time.ZoneId

internal class HomeScreen(host: MainActivity) : PageScreen(host) {
    override fun page(): Page {
        val survey = flow.snap.survey
        val sections = survey.sections()
        val (runs, others) = sections.partition { it.isRun }
        val open = sections.filter { r -> flow.count(r).let { it.done < it.all || it.testsDone < it.tests } }
        val resume = flow.resumable()
        val notBack = Restore.needed(flow.original, flow.live, flow.state?.section != null)
        return Page(
            "Car Survey",
            buildList {
                flow.message?.let { add(Para(it, Style.WARN)) }
                addAll(lines(flow.troubles(home = true)))
                if (notBack) add(Para("The CAN setting in your head unit's settings is not the one you had at first (${flow.original}).", Style.WARN))
                if (flow.originalLost) add(Para("The app no longer knows which CAN setting you had at first in your head unit's settings.", Style.WARN))
                add(Para("Do these in any order. You can stop at any time and go on later."))
            },
            list = buildList {
                if (notBack || flow.originalLost) add(btn("PUT IT BACK") { flow.putBack() })
                for (s in runs) add(btn(flow.title(s) + "\n" + Words.progress(flow.count(s))) { flow.open(s) })
                add(btn("ADD ANOTHER CAN SETTING") { flow.addRun() })
                for (s in others) add(btn(flow.title(s) + "\n" + Words.progress(flow.count(s))) { flow.open(s) })
                val label = Words.exportButton(flow.export.lastMs, System.currentTimeMillis(), ZoneId.systemDefault())
                add(btn(label, if (flow.notNow == null) Look.PLAIN else Look.GREY) { flow.openExport() })
                add(btn("MORE") { flow.more() })
            },
            primary = when {
                resume != null -> listOf(primary("RESUME: ${survey.title(resume)}") { flow.resume(resume) })
                open.isNotEmpty() -> listOf(primary("START: ${survey.title(open.first())}") { flow.open(open.first()) })
                else -> emptyList()
            },
        )
    }
}

internal class MoreScreen(host: MainActivity) : PageScreen(host) {
    override fun page() = Page(
        "More",
        listOf(Para("What you recorded so far is kept, whatever you change here.")),
        list = listOf(btn("CHANGE THE CAR") { flow.changeCar() }, btn("CHANGE THE DETAILS") { flow.changeDetails() }),
        primary = listOf(primary("HOME") { flow.back() }),
    )
}

/** A new run, or another name for one. */
internal class NameScreen(host: MainActivity, private val place: Place) : PageScreen(host) {
    override fun page() = Page(
        if (place is Place.Rename) "Rename \"${flow.title(place.section)}\"" else "Add another CAN setting",
        buildList {
            if (flow.nameMissing) add(Para(Words.NAME_MISSING, Style.WARN))
            add(Para("Type its name as it is shown in your head unit's settings. ${Words.NO_NAMES}"))
        },
        fields = listOf(Field("run", "Name")),
        primary = listOf(primary(if (place is Place.Rename) "SAVE" else "ADD") { flow.saveRun() }),
        others = listOf(btn("BACK") { flow.back() }),
    )
}

/** For what a later version will have. */
internal class NotYetScreen(host: MainActivity, private val title: String) : PageScreen(host) {
    override fun page() = Page(
        title,
        listOf(Para(Words.NOT_YET)),
        primary = listOf(primary("HOME") { flow.back() }),
    )
}

/** A run in which nothing is left to do. */
internal class FinishedRunScreen(host: MainActivity, private val section: SectionId) : PageScreen(host) {
    override fun page() = Page(
        flow.title(section),
        listOf(
            Para("This one is done already."),
            Para("LOOK THROUGH IT shows what is saved and records nothing. DO IT ALL AGAIN keeps what is saved until each step is done again."),
        ),
        primary = listOf(primary("LOOK THROUGH IT") { flow.lookThrough() }, btn("DO IT ALL AGAIN") { flow.allAgain() }),
        others = listOf(btn("HOME") { flow.home() }),
    )
}
