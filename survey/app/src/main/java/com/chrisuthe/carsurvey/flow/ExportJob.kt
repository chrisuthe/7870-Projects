package com.chrisuthe.carsurvey.flow

import com.chrisuthe.carsurvey.core.DeviceFacts
import com.chrisuthe.carsurvey.core.DeviceParts
import com.chrisuthe.carsurvey.core.EarlierProblems
import com.chrisuthe.carsurvey.core.ExportNames
import com.chrisuthe.carsurvey.core.ExportSpace
import com.chrisuthe.carsurvey.core.Lack
import com.chrisuthe.carsurvey.core.Part
import com.chrisuthe.carsurvey.core.Profiles
import com.chrisuthe.carsurvey.core.Progress
import com.chrisuthe.carsurvey.core.Recorded
import com.chrisuthe.carsurvey.core.RecordedVersions
import com.chrisuthe.carsurvey.core.Report
import com.chrisuthe.carsurvey.core.SectionId
import com.chrisuthe.carsurvey.core.Stopped
import com.chrisuthe.carsurvey.core.Survey
import com.chrisuthe.carsurvey.core.UsageNamed
import com.chrisuthe.carsurvey.core.VendorPackage
import com.chrisuthe.carsurvey.core.ZipPart
import com.chrisuthe.carsurvey.core.nameOf
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.time.ZoneId
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/** What was found out about the unit. [build] and [display] are for the report. */
internal class DeviceReading(val parts: DeviceParts, val packages: List<VendorPackage>, val build: String, val display: String)

/** What the export needs of Android. All of it may throw, and is only called on the export's thread. */
internal interface ExportUnit {
    fun device(stopped: () -> Boolean): DeviceReading

    /** Reported in the current connection. */
    val idNow: Int?
    val problems: List<String>

    /** Those that this process wrote into the steps. */
    val toldProblems: Set<String>

    /** False if what was recorded is not all on the disk by then. */
    fun flushLog(timeoutMs: Long): Boolean
    val wallMs: Long

    /** Where the files go to. */
    val freeBytes: Long
    fun target(name: String): Target

    /** Another place, and what that folder is called, for where [target] does not work. */
    class Second(val target: Target, val folder: String)

    /** Null if there is none. */
    fun second(name: String): Second?

    /** Something failed. [text] has no message in it. */
    fun problem(text: String)

    /** What a killed export left. */
    fun removeLeftovers()

    /** All the files of one package. */
    fun vendorFiles(name: String): List<File>
    fun input(uri: String): InputStream
    fun output(uri: String): OutputStream

    /** How long what is there is now. Null if that is not known. */
    fun length(uri: String): Long?
    fun delete(uri: String)

    /** Whether a file can only be given to another app if it was written down that it is the last export's. */
    val sharesRemembered: Boolean
}

/** What there is to save. [usage] is null if there is no file of it. */
internal class Contents(
    val parts: List<Pair<Part, Long>>, val lacks: List<Lack>, val usage: UsageNamed?, val offered: List<Offer>, val device: DeviceReading,
) {
    /** A package that the tester may add. */
    data class Offer(val name: String, val bytes: Long)
}

/** What came of saving the unit maker's files. */
internal sealed interface VendorResult {
    data object NotAsked : VendorResult
    data class Saved(val file: SavedFile) : VendorResult
    data class NoSpace(val needed: Long, val free: Long) : VendorResult

    /** [why] is the class of what was thrown. */
    data class Failed(val why: String) : VendorResult
    data object Stopped : VendorResult
}

internal sealed interface SaveResult {
    /** [early] could not be read to their end. [usage] is what the file of it that is inside says. */
    data class Done(
        val main: SavedFile, val lacks: List<Lack>, val early: List<Part>, val usage: UsageNamed?, val vendor: VendorResult,
    ) : SaveResult

    /** What the page said of the app names is not so any more. Nothing was written. */
    data object Changed : SaveResult
    data class NoSpace(val needed: Long, val free: Long) : SaveResult

    /** [why] is the class of what was thrown. */
    data class Failed(val why: String) : SaveResult
    data object Stopped : SaveResult
}

/** The export itself. It waits for disks, so that it has a thread of its own. Nothing here throws. */
internal class ExportJob(private val unit: ExportUnit, private val store: ProgressStore, private val dir: File, private val last: LastExport) {
    /** What is made here, and not recorded. */
    private class Texts(val report: ByteArray, val device: ByteArray) {
        val parts = listOf(Part.REPORT to report, Part.DEVICE to device)
    }

    /** Null if it failed, which [work] then says, or was stopped. */
    fun list(work: Work): Contents? = try {
        val device = unit.device { work.stopped }
        val flushed = flush()
        Recorded.open(dir).use { r ->
            val texts = texts(device, r, RecordedVersions(null, null), flushed, work)
            val parts = texts.parts.map { it.first to it.second.size.toLong() } + r.files.map { it.part to it.size }
            Contents(parts, r.lacks, named(r), offers(device), device).takeIf { !work.stopped }
        }
    } catch (t: Throwable) {
        if (!work.stopped) work.failed = failed(t)
        null
    }

    /** [page] is what the tester saw. */
    fun save(page: Contents, vendor: Set<String>, work: Work): SaveResult = try {
        work.enter(Work.Phase.PREPARING)
        val flushed = flush()
        Recorded.open(dir).use { save(page, it, flushed, offers(page.device).filter { o -> o.name in vendor }, work) }
    } catch (_: Stopped) {
        SaveResult.Stopped
    } catch (t: Throwable) {
        SaveResult.Failed(failed(t))
    }

    /** Only the unit maker's files, where [main] is saved already. */
    fun saveVendor(device: DeviceReading, main: SavedFile, names: Set<String>, work: Work): VendorResult = try {
        work.enter(Work.Phase.PREPARING)
        val wanted = offers(device).filter { it.name in names }
        val needed = ExportSpace.forVendor(wanted.sumOf { it.bytes })
        clean()
        val free = unit.freeBytes
        when {
            wanted.isEmpty() -> VendorResult.NotAsked
            free < needed -> VendorResult.NoSpace(needed, free)
            else -> vendorFile(main, last.read()?.takeIf { it.main == main.name }?.wallMs ?: unit.wallMs, unit.wallMs, wanted, work)
        }
    } catch (t: Throwable) {
        VendorResult.Failed(failed(t))
    }

    fun copy(file: SavedFile, to: String, work: Work): CopyResult {
        work.enter(Work.Phase.COPYING, file.bytes)
        return ExportFiles.copy(file.bytes, { unit.input(file.uri) }, { unit.output(to) }, { unit.delete(to) }, work)
    }

    /** Whether the tester still has it. */
    fun isThere(file: SavedFile): Boolean = try {
        unit.input(file.uri).close()
        true
    } catch (_: Throwable) {
        false
    }

    /** A place for a copy that nobody wants any more. Only an empty one goes: it may have been there before. */
    fun discard(uri: String) {
        runCatching { if (unit.length(uri) == 0L) unit.delete(uri) }
    }

    /** What the file of the used apps that is copied says of their names. */
    private fun named(r: Recorded): UsageNamed? =
        r[Part.USAGE]?.let { f -> runCatching { f.usageNamed() }.getOrDefault(UsageNamed.UNKNOWN) }

    /** What went wrong, if not all that was recorded is on the disk. */
    private fun flush(): String? = try {
        if (unit.flushLog(FLUSH_MS)) null else "log: not all of it was on the disk in time"
    } catch (t: Throwable) {
        "log: ${nameOf(t)}"
    }

    private fun clean() {
        runCatching { unit.removeLeftovers() }
    }

    private fun save(page: Contents, r: Recorded, flushed: String?, wanted: List<Contents.Offer>, work: Work): SaveResult {
        val device = page.device
        val usage = named(r)
        if (usage != page.usage) return SaveResult.Changed
        work.enter(Work.Phase.READING)
        var unread: String? = null
        val versions = try {
            r[Part.EVENTS]?.stream()?.let { RecordedVersions.read(it) { work.stopped } }
        } catch (t: Stopped) {
            throw t
        } catch (t: Throwable) {
            unread = "${Part.EVENTS.file}: ${nameOf(t)}"
            null
        }
        val texts = texts(device, r, versions ?: RecordedVersions(null, null), flushed, work, listOfNotNull(unread) + earlier(r, work))
        val parts = texts.parts.map { (part, bytes) -> ZipPart(part.file, bytes.size.toLong()) { bytes.inputStream() } } +
            r.files.map { f -> ZipPart(f.part.file, f.size) { f.stream() } }
        val bytes = parts.sumOf { it.size }
        clean()
        val needed = ExportSpace.forMain(bytes) + if (wanted.isEmpty()) 0 else ExportSpace.forVendor(wanted.sumOf { it.bytes })
        val free = unit.freeBytes
        if (free < needed) return SaveResult.NoSpace(needed, free)

        val now = unit.wallMs
        val name = ExportNames.main(now, ZoneId.systemDefault())
        val (file, early) = write(name, parts, now, compress = true, whole = false, work) { work.enter(Work.Phase.SAVING, bytes) }
        val main = file.remembered(LastExport.Info(now, file.name, null))
        val vendor = if (wanted.isEmpty()) VendorResult.NotAsked else vendorFile(main, now, now, wanted, work)
        return SaveResult.Done(main, r.lacks, Part.entries.filter { it.file in early }, usage, vendor)
    }

    /** Of the steps as they are copied. What cannot be read of it is a problem of this process. */
    private fun earlier(r: Recorded, work: Work): List<String> = try {
        r[Part.STEPS]?.stream()?.let { s -> EarlierProblems.read(s, unit.toldProblems) { work.stopped } }.orEmpty().map { "earlier: $it" }
    } catch (t: Stopped) {
        throw t
    } catch (t: Throwable) {
        listOf("${Part.STEPS.file}: ${nameOf(t)}")
    }

    private fun vendorFile(main: SavedFile, mainMs: Long, now: Long, wanted: List<Contents.Offer>, work: Work): VendorResult = try {
        val parts = wanted.flatMap { o -> unit.vendorFiles(o.name).map { f -> ZipPart("${o.name}/${f.name}", f.length()) { f.inputStream() } } }
        val bytes = parts.sumOf { it.size }
        if (work.stopped) throw Stopped()
        val name = ExportNames.vendor(now, ZoneId.systemDefault())
        val file = write(name, parts, now, compress = false, whole = true, work) { work.enter(Work.Phase.SAVING_VENDOR, bytes) }.first
        VendorResult.Saved(file.remembered(LastExport.Info(mainMs, main.name, file.name)))
    } catch (_: Stopped) {
        VendorResult.Stopped
    } catch (t: Throwable) {
        VendorResult.Failed(failed(t))
    }

    /** The class of it, which is also told as a problem. */
    private fun failed(t: Throwable): String = nameOf(t).also { name -> runCatching { unit.problem("export: $name") } }

    /** Whether it threw where it is asked for room, or when it was whole, and not for what was written to it. */
    private class Watched(private val real: Target) : Target by real {
        var refused = false
            private set

        override fun open() = refusing { real.open() }
        override fun done() = refusing { real.done() }

        private fun <T> refusing(what: () -> T): T = try {
            what()
        } catch (t: Throwable) {
            refused = t !is Stopped
            throw t
        }
    }

    /** Where files go, or, if they are refused there, once where they go otherwise. [begin] is told of each. */
    private fun write(
        name: String, parts: List<ZipPart>, wallMs: Long, compress: Boolean, whole: Boolean, work: Work, begin: () -> Unit,
    ): Pair<SavedFile, List<String>> {
        begin()
        var usual: Watched? = null
        try {
            usual = Watched(unit.target(name))
            return ExportFiles.write(usual, parts, wallMs, compress, whole, work)
        } catch (t: Throwable) {
            if (t is Stopped || usual?.refused == false) throw t
            if (work.stopped) throw Stopped()
            val other = runCatching { unit.second(name) }.getOrNull() ?: throw t
            failed(t)
            begin()
            val (file, early) = ExportFiles.write(other.target, parts, wallMs, compress, whole, work)
            return file.copy(folder = other.folder) to early
        }
    }

    /** It is saved all the same if this fails, but perhaps it cannot be shared then. */
    private fun SavedFile.remembered(info: LastExport.Info): SavedFile {
        val written = runCatching { last.write(info) }.isSuccess
        return copy(shareable = written || !(unit.sharesRemembered || folder != null))
    }

    /** Those that may be added and whose files are there. */
    private fun offers(device: DeviceReading): List<Contents.Offer> = VendorPackage.offered(device.packages).mapNotNull { p ->
        runCatching { unit.vendorFiles(p.name).sumOf { it.length() } }.getOrNull()?.takeIf { it > 0 }?.let { Contents.Offer(p.name, it) }
    }

    private fun texts(
        device: DeviceReading, r: Recorded, versions: RecordedVersions, flushed: String?, work: Work, read: List<String> = emptyList(),
    ): Texts {
        val parts = device.parts.copy()
        var idNow: Int? = null
        // Read here, and put behind what comes from the progress, so that it fails alone.
        val now = DeviceParts().apply { part("idNow") { unit.idNow.also { idNow = it } } }
        val around = try { unit.problems } catch (t: Throwable) { listOf("unit: ${nameOf(t)}") }

        fun write(p: Progress?, own: List<String>): Texts {
            val late = ArrayList<String>()
            fun <T> part(name: String, otherwise: T, read: () -> T): T = try { read() } catch (t: Throwable) {
                late += "report: $name ${nameOf(t)}"
                otherwise
            }
            // One that is never changed is never written.
            val progress = p ?: Progress(File(dir, "none"))
            val survey = part("survey", Survey(null, emptyList())) { surveyOf(progress.profileKey, progress.addedRuns) }
            val ids = part("ids", emptyMap()) { idsOf(progress, survey) }
            val answers = part("answers", emptyList()) { progress.problems }
            parts.part("ids") { ids }
            parts.part("idNow") { idNow }
            parts.part("mcu") { versions.mcu }
            parts.part("box") { versions.box }
            val facts = DeviceFacts(
                device.build, device.display, versions.mcu, versions.box, listOfNotNull(idNow), device.packages.mapNotNull { it.apk() },
            )
            val lost = listOf(NO_ANSWERS).filter { p == null }
            val problems = lost + around + own + answers + parts.problems + now.problems + r.lacks.map { it.text } + listOfNotNull(flushed) + late + read
            return Texts(Report.text(progress, survey, facts, problems.distinct()).toByteArray(), parts.json().toByteArray())
        }
        return try {
            wait(store.ask(::write), work)
        } catch (t: Stopped) {
            throw t
        } catch (t: Throwable) {
            write(null, listOf("report: ${nameOf(t.cause ?: t)}"))
        }
    }

    private fun <T> wait(f: Future<T>, work: Work): T {
        while (true) {
            if (work.stopped) throw Stopped()
            try {
                return f.get(POLL_MS, TimeUnit.MILLISECONDS)
            } catch (_: TimeoutException) {
                // Once more.
            }
        }
    }

    /** Also of the runs of other cars: the tester may have chosen another one since. */
    private fun idsOf(p: Progress, survey: Survey): Map<String, List<Int>> {
        val others = Profiles.ALL.flatMap { it.runs }.map { SectionId.run(it.key) }
        return (survey.sections() + others + p.recordedSections()).distinct()
            .map { it.value to p.idsSeen(it) }.filter { it.second.isNotEmpty() }.toMap()
    }

    private companion object {
        const val FLUSH_MS = 5_000L
        const val POLL_MS = 50L
        const val NO_ANSWERS = "The saved answers could not be read."
    }
}
