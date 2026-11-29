package com.chrisuthe.carsurvey.flow

import com.chrisuthe.carsurvey.core.ExportSpace.MB
import com.chrisuthe.carsurvey.core.Lack
import com.chrisuthe.carsurvey.core.Part
import com.chrisuthe.carsurvey.core.UsageNamed
import java.time.Instant
import java.time.LocalTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

// What the export says.

private const val SEND =
    "Upload this to a file-sharing service and send the link privately. Don't attach it to a public GitHub issue."
private const val MAKER = "These are the unit maker's own files. They are only used to compare. Do not post them publicly."
private const val FROM_THERE = "Copy it from there with a file app."
private val CLOCK = DateTimeFormatter.ofPattern("HH:mm", Locale.ROOT)
private val DAY = DateTimeFormatter.ofPattern("uuuu-MM-dd", Locale.ROOT)

internal fun Words.size(bytes: Long): String =
    if (bytes <= 1023 * 1024) "${(bytes + 1023) / 1024} KB" else String.format(Locale.ROOT, "%.1f MB", bytes.toDouble() / MB)

internal fun Words.notNow(why: NotNow): String = when (why) {
    NotNow.HELD -> HELD
    NotNow.WATCHED -> "The last press is still being watched. Wait a moment, then tap again."
    NotNow.ENDING -> "The recording is still ending. Wait a moment, then tap again."
    NotNow.READING -> "It is still being read which apps were used. Wait a moment, then tap again."
}

/** The button on Home. */
internal fun Words.exportButton(lastMs: Long?, nowMs: Long, zone: ZoneId): String {
    if (lastMs == null) return "EXPORT"
    val at = Instant.ofEpochMilli(lastMs).atZone(zone)
    val today = at.toLocalDate() == Instant.ofEpochMilli(nowMs).atZone(zone).toLocalDate()
    return "EXPORT\nlast saved " + if (today) "${CLOCK.format(LocalTime.from(at))} today" else DAY.format(at)
}

internal fun Words.vendorTick(o: Contents.Offer): String = "${o.name}, ${size(o.bytes)}"

/** What the page of EXPORT says. */
internal fun Words.export(e: ExportFlow): List<Said> = when (e.page) {
    ExportFlow.Page.LOOKING -> listOf(Said("Looking at what there is...", strong = true))
    ExportFlow.Page.LIST -> e.contents?.let { list(e, it) }.orEmpty()
    ExportFlow.Page.WORKING -> listOf(Said(working(e.work), strong = true), Said("You can leave this app and come back. Do not switch the unit off."))
    ExportFlow.Page.FAILED -> listOfNotNull(
        e.refused?.let { Said(notNow(it), warn = true) },
        Said((if (e.contents == null) "That did not work. Tap TRY AGAIN." else "It could not be saved. Storage may be full.") + why(e.failed), warn = true),
    )
    ExportFlow.Page.DONE -> e.done?.let { saved(e, it) }.orEmpty()
}

private fun list(e: ExportFlow, c: Contents): List<Said> = buildList {
    e.refused?.let { add(Said(Words.notNow(it), warn = true)) }
    if (e.changed) add(Said("Something changed. Look at the list again, then tap SAVE.", warn = true))
    e.noSpace?.let { add(Said(space(it.needed, it.free) + " Nothing was saved.", warn = true)) }
    add(Said("SAVE puts everything that was recorded into one file ${place(e)}. Nothing is sent by this app."))
    add(Said("What is inside:", strong = true))
    add(Said(c.parts.joinToString("\n") { (part, bytes) -> label(part) + (if (part == Part.USAGE) named(c.usage) else "") + ", " + Words.size(bytes) }))
    addAll(lacks(c.lacks))
    add(Said(SEND))
    if (c.offered.isNotEmpty()) {
        add(Said("We do not have this unit's version of the software below. What you tick is saved into a second file. $MAKER"))
    }
}

private fun saved(e: ExportFlow, d: SaveResult.Done): List<Said> = buildList {
    val vendor = (d.vendor as? VendorResult.Saved)?.file
    e.note?.let { add(Said(note(it), strong = it == ExportNote.COPIED, warn = it != ExportNote.COPIED)) }
    if (d.main in e.gone) add(Said("That file is not there any more. Save it again.", warn = true)) else addAll(main(e, d))
    if (vendor != null && vendor in e.gone) {
        add(Said("The unit maker's file is not there any more. Save it again.", warn = true))
    } else if (vendor != null) {
        if (d.main in e.gone) add(Said("The unit maker's files are still there: ${vendor.name}, ${Words.size(vendor.bytes)}", strong = true))
        if (vendor.folder != null) add(Said("The unit maker's file " + elsewhere(vendor, vendor.folder), warn = true))
        else if (!vendor.shareable && d.main.shareable) add(Said("The unit maker's file is ${place(e)}. $FROM_THERE"))
        add(Said(MAKER))
    }
}

/** Of the first file, while it is there. */
private fun main(e: ExportFlow, d: SaveResult.Done): List<Said> = buildList {
    add(Said("Saved: ${d.main.name}, ${Words.size(d.main.bytes)}", strong = true))
    when (val v = d.vendor) {
        VendorResult.NotAsked -> Unit
        is VendorResult.Saved -> if (v.file !in e.gone) add(Said("Saved too: ${v.file.name}, ${Words.size(v.file.bytes)}", strong = true))
        is VendorResult.Failed -> add(Said("The unit maker's files could not be saved. Storage may be full." + why(v.why), warn = true))
        VendorResult.Stopped -> add(Said("The unit maker's files were not saved.", warn = true))
        is VendorResult.NoSpace -> add(Said("The unit maker's files were not saved. " + space(v.needed, v.free), warn = true))
    }
    val folder = d.main.folder
    if (folder != null) add(Said("It " + elsewhere(d.main, folder), warn = true))
    else add(Said("It is ${place(e)}." + if (d.main.shareable) "" else " $FROM_THERE"))
    d.usage?.let { add(Said("Inside: ${label(Part.USAGE)}${named(it)}.")) }
    addAll(d.early.map { Said("${label(it)} could not be read to its end.", warn = true) })
    addAll(lacks(d.lacks))
    add(Said(SEND, strong = true))
}

private fun working(w: Work): String {
    val done = "${w.done / MB} of ${(w.total + MB - 1) / MB} MB"
    return when (w.phase) {
        Work.Phase.PREPARING -> "Getting ready..."
        Work.Phase.READING -> "Reading what was recorded..."
        Work.Phase.SAVING -> "Saving... $done"
        Work.Phase.SAVING_VENDOR -> "Saving the unit maker's files... $done"
        Work.Phase.COPYING -> "Copying... $done"
    }
}

private fun lacks(all: List<Lack>) = all.map {
    Said(label(it.part) + if (it.why == null) " is not there: nothing was saved of it yet." else " could not be read, so it is left out.", warn = true)
}

private fun space(needed: Long, free: Long) =
    "There is too little space: ${(needed + MB - 1) / MB} MB are needed, and ${free / MB} MB are free."

private fun place(e: ExportFlow) =
    e.folder?.let { "in the folder $it of the unit's storage" } ?: "in the unit's Downloads folder"

private fun elsewhere(f: SavedFile, folder: String) = "could not be put into Downloads, so it is in this app's own folder: $folder. " +
    (if (f.shareable) "SHARE or SAVE A COPY" else "SAVE A COPY") + " gets it out of there."

private fun why(thrown: String?) = if (thrown == null) "" else " ($thrown)"

private fun note(n: ExportNote) = when (n) {
    ExportNote.NO_APP -> "This unit has no app for that."
    ExportNote.COPIED -> "The copy is saved."
    ExportNote.COPY_FAILED -> "The copy could not be saved. The place may be full, or not there any more."
}

private fun label(p: Part) = when (p) {
    Part.REPORT -> "The summary to read"
    Part.DEVICE -> "What kind of unit this is"
    Part.STEPS -> "What you did and answered"
    Part.EVENTS -> "What the app recorded"
    Part.USAGE -> "Which apps were used"
    Part.CRASH -> "Where this app itself failed"
}

private fun named(u: UsageNamed?) = when (u) {
    null -> ""
    UsageNamed.REPLACED -> " (other apps as app1, app2 and so on)"
    UsageNamed.ALL -> " (with all app names)"
    UsageNamed.UNKNOWN -> " (may have app names)"
}
