package com.chrisuthe.carsurvey.ui

import com.chrisuthe.carsurvey.DebugMenu
import com.chrisuthe.carsurvey.MainActivity
import com.chrisuthe.carsurvey.core.SectionId
import com.chrisuthe.carsurvey.flow.Restore
import com.chrisuthe.carsurvey.flow.Words

internal class HomeScreen(host: MainActivity) : PageScreen(host) {
    override fun page(): Page {
        val survey = flow.snap.survey
        val (runs, rest) = survey.sections().partition { flow.stepsOf(it).isNotEmpty() }
        val open = runs.filter { flow.done(it) < flow.stepsOf(it).size }
        val resume = flow.resumable()
        val notBack = Restore.needed(flow.original, flow.live, flow.state?.section != null)
        return Page(
            "Car Survey",
            buildList {
                flow.message?.let { add(Para(it, Style.WARN)) }
                if (notBack) add(Para("The CAN setting in your head unit's settings is not the one you had at first (${flow.original}).", Style.WARN))
                flow.snap.problems.forEach { add(Para(Words.problem(it), Style.WARN)) }
                add(Para("Do these in any order. You can stop at any time and go on later."))
            },
            buttons = buildList {
                if (notBack) add(btn("PUT IT BACK") { flow.putBack() })
                for (s in runs) add(btn(label(s)) { flow.open(s) })
                add(btn("ADD ANOTHER CAN SETTING") { flow.addRun() })
                for (s in rest) add(btn(survey.title(s), Look.GREY) { flow.open(s) })
                add(btn("EXPORT", Look.GREY) { flow.notYet("Export") })
            },
            primary = when {
                resume != null -> listOf(primary("RESUME: ${survey.title(resume)}") { flow.resume(resume) })
                open.isNotEmpty() -> listOf(primary("START: ${survey.title(open.first())}") { flow.open(open.first()) })
                else -> emptyList()
            },
            onTitleHeld = { DebugMenu.open(host) }.takeIf { DebugMenu.ENABLED },
        )
    }

    private fun label(s: SectionId): String {
        val done = flow.done(s)
        val all = flow.stepsOf(s).size
        val state = when (done) {
            0 -> "not started"
            all -> "✓ all done"
            else -> "✓ $done of $all done"
        }
        return flow.title(s) + "\n" + state
    }
}

internal class AddRunScreen(host: MainActivity) : PageScreen(host) {
    override fun page() = Page(
        "Add another CAN setting",
        listOf(Para("Type its name as it is shown in your head unit's settings.")),
        fields = listOf(Field("run", "Name")),
        buttons = listOf(btn("BACK") { flow.back() }),
        primary = listOf(primary("ADD") { flow.saveRun() }),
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
