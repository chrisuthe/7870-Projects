package com.chrisuthe.carsurvey.ui

import com.chrisuthe.carsurvey.MainActivity
import com.chrisuthe.carsurvey.core.SectionId
import com.chrisuthe.carsurvey.flow.Words

/** Apps and restarts. */
internal class AppsScreen(host: MainActivity) : PageScreen(host) {
    override fun page(): Page {
        val apps = flow.apps
        return Page(
            flow.title(SectionId.APPS),
            warnings() + said(apps.page()),
            ticks = listOf(Tick(Words.ALL_NAMES, apps.showAll, !apps.reading) { apps.tick() }),
            primary = when {
                apps.skipFailed -> listOf(primary("NEXT") { apps.next() })
                apps.skipping -> listOf(btn("NEXT", Look.GREY) {})
                !apps.allowed -> listOf(primary("OPEN USAGE ACCESS") { host.openUsageAccess() })
                apps.reading -> listOf(btn("READ IT NOW", Look.GREY) {})
                else -> listOf(primary("READ IT NOW") { apps.read() })
            },
            others = listOfNotNull(btn("SKIP") { apps.skip() }.takeIf { apps.canSkip && !apps.skipFailed }, btn("BACK") { flow.back() }, btn("HOME") { flow.home() }),
        )
    }
}

/** Notes. */
internal class NotesScreen(host: MainActivity) : PageScreen(host) {
    override fun page() = Page(
        flow.title(SectionId.NOTES),
        warnings() + Para(Words.NOTES) + Para(Words.NO_NAMES),
        fields = listOf(Field("notes", "Type it here", big = true)),
        primary = listOf(primary("SAVE") { flow.notes.leave() }),
        others = listOfNotNull(btn("SKIP") { flow.notes.skip() }.takeIf { flow.notes.canSkip }, btn("BACK") { flow.back() }, btn("HOME") { flow.home() }),
    )
}
