package com.chrisuthe.carsurvey.ui

import com.chrisuthe.carsurvey.MainActivity
import com.chrisuthe.carsurvey.core.SectionId
import com.chrisuthe.carsurvey.flow.Place
import com.chrisuthe.carsurvey.flow.Words

/** The page for the passenger, and then nothing but STOP. */
internal class DriveScreen(host: MainActivity, place: Place.AtStep) : RunScreen(host, place.section) {
    private val drive get() = flow.drive

    override fun first(): Page? = if (drive.driving) driving() else null

    override fun running() = Page(
        flow.title(section),
        warnings() + said(drive.page()),
        ticks = listOf(Tick(Words.PASSENGER, drive.ticked, true) { drive.tick() }),
        primary = listOf(if (drive.ticked && !drive.blocked) primary("START") { drive.start() } else btn("START", Look.GREY) {}),
        others = listOf(btn("SKIP") { drive.skip() }, btn("BACK") { flow.back() }, btn("HOME") { flow.home() }) + allow(),
        status = status(section),
        slow = true,
    )

    private fun driving() = Page(
        Words.clock(drive.seconds),
        said(drive.page()) + warnings(),
        primary = listOf(primary("STOP") { drive.stop() }),
        status = status(section),
        slow = true,
        stayOn = true,
    )
}

/** What there is of the drive. */
internal class DroveScreen(host: MainActivity, private val place: Place.Drove) : PageScreen(host) {
    override fun page() = Page(
        flow.title(SectionId.DRIVE),
        warnings() + Para(Words.drove(place.seconds), Style.STRONG),
        primary = listOf(primary("NEXT") { flow.next() }),
        status = status(SectionId.DRIVE),
        slow = true,
    )
}
