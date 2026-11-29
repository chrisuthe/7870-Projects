package com.chrisuthe.carsurvey.flow

import com.chrisuthe.carsurvey.core.EngineState

/** The export, on a thread of its own. Each tells what came of it later, on the caller's thread. */
internal interface Exports {
    /** When the tester last saved, once that is known. */
    val lastMs: Long?

    /** Where the files go: Downloads, or the folder of this name on the unit's storage. */
    val folder: String?
    fun list(work: Work, onDone: (Contents?) -> Unit)
    fun save(page: Contents, vendor: Set<String>, work: Work, onDone: (SaveResult) -> Unit)
    fun saveVendor(device: DeviceReading, main: SavedFile, names: Set<String>, work: Work, onDone: (VendorResult) -> Unit)
    fun copy(file: SavedFile, to: String, work: Work, onDone: (CopyResult) -> Unit)
    fun isThere(file: SavedFile, onDone: (Boolean) -> Unit)
    fun discard(uri: String)
}

/** Why EXPORT is not for now. */
internal enum class NotNow { HELD, WATCHED, ENDING, READING }

internal object ExportGate {
    /** [busy] is whether a section is recorded, or was until just now; [reading] whether it is being read which apps were used. */
    fun why(s: EngineState?, busy: Boolean, reading: Boolean): NotNow? = when {
        // Open, and nothing is done about it: it may stay so for long, and what there is is to be had all the same.
        s?.run { if (touching) lockedOut else open && connected && !lockedOut } == true -> NotNow.HELD
        s?.touching == true -> NotNow.WATCHED
        busy -> NotNow.ENDING
        reading -> NotNow.READING
        else -> null
    }
}

/** What is to be said of the last thing that was done with a saved file. */
internal enum class ExportNote { NO_APP, COPIED, COPY_FAILED }

/** The page of EXPORT. It ends nothing and records nothing. */
internal class ExportFlow(private val flow: Flow, private val exports: Exports) {
    enum class Page { LOOKING, LIST, WORKING, FAILED, DONE }

    var page = Page.LOOKING
        private set
    var contents: Contents? = null
        private set

    /** The packages whose files are to be added. None at every visit. */
    var ticked: Set<String> = emptySet()
        private set
    var noSpace: SaveResult.NoSpace? = null
        private set
    var done: SaveResult.Done? = null
        private set
    var note: ExportNote? = null
        private set
    var work = Work()
        private set

    /** Why SAVE is not for now. */
    var refused: NotNow? = null
        private set

    /** The class of what was thrown, on the page that says that something failed. */
    var failed: String? = null
        private set

    /** What was shown is not so any more: the list was made anew. */
    var changed = false
        private set

    /** Saved files that are not there any more. */
    var gone: Set<SavedFile> = emptySet()
        private set

    /** It comes after the page that asks for the setting to be put back. */
    var afterPutBack = false

    val lastMs: Long? get() = exports.lastMs
    val folder: String? get() = exports.folder
    val working: Boolean get() = page == Page.WORKING

    /** Whether [again] has something to do on the page of what was saved. */
    val mayTryAgain: Boolean
        get() = page == Page.DONE && done?.main !in gone && when (done?.vendor) {
            is VendorResult.NoSpace, is VendorResult.Failed, VendorResult.Stopped -> true
            else -> false
        }

    /** What ends after the page was left says nothing on another visit. */
    private var visit = 0

    /** Moves on with everything that is begun: an answer to what was asked before that says nothing. */
    private var turn = 0

    /** The turn in which it was asked whether a file is there. */
    private var askedIn: Int? = null

    /** A place for a copy of it is being chosen. */
    private var toCopy: SavedFile? = null

    private val here: Boolean get() = flow.place == Place.Export

    fun open() {
        visit++
        ticked = emptySet()
        noSpace = null
        changed = false
        startAnew()
    }

    private fun startAnew() {
        done = null
        gone = emptySet()
        toCopy = null
        look()
    }

    private fun look() {
        contents = null
        refused = null
        page = Page.LOOKING
        begin { mine ->
            exports.list(work) { c ->
                if (mine == visit) {
                    contents = c
                    ticked = ticked.filter { t -> c?.offered.orEmpty().any { it.name == t } }.toSet()
                    failed = work.failed
                    page = if (c == null) Page.FAILED else Page.LIST
                }
            }
        }
    }

    private inline fun begin(what: (visit: Int) -> Unit) {
        work = Work()
        turn++
        askedIn = null
        note = null
        what(visit)
    }

    /** The way back, if there is one now. */
    fun leave() {
        if (!here || working) return
        visit++
        askedIn = null
        work.stopped = true
        flow.leaveExport()
    }

    fun tick(name: String) {
        if (!here || page != Page.LIST || contents?.offered.orEmpty().none { it.name == name }) return
        ticked = if (name in ticked) ticked - name else ticked + name
    }

    /** SAVE. */
    fun save() {
        val c = contents ?: return
        if (!here || (page != Page.LIST && page != Page.FAILED)) return
        refused = flow.notNow
        if (refused != null) return
        noSpace = null
        changed = false
        page = Page.WORKING
        begin {
            exports.save(c, ticked, work) { r ->
                done = r as? SaveResult.Done
                failed = (r as? SaveResult.Failed)?.why
                noSpace = r as? SaveResult.NoSpace
                changed = r is SaveResult.Changed
                when (r) {
                    is SaveResult.Done -> page = Page.DONE
                    is SaveResult.NoSpace, SaveResult.Stopped -> page = Page.LIST
                    is SaveResult.Failed -> page = Page.FAILED
                    SaveResult.Changed -> look()
                }
            }
        }
    }

    /** TRY AGAIN, for whatever failed. */
    fun again() {
        val saved = done
        when {
            !here -> Unit
            page == Page.FAILED -> if (contents == null) look() else save()
            mayTryAgain && saved != null -> vendorAgain(saved, contents ?: return)
        }
    }

    private fun vendorAgain(saved: SaveResult.Done, c: Contents) {
        page = Page.WORKING
        begin {
            exports.saveVendor(c.device, saved.main, ticked, work) { r ->
                done = saved.copy(vendor = r)
                page = Page.DONE
            }
        }
    }

    /** SAVE AGAIN, for a file that is not there any more. */
    fun saveAgain() {
        if (!here || page != Page.DONE || gone.isEmpty()) return
        ticked = emptySet()
        startAnew()
    }

    /** CANCEL. */
    fun cancel() {
        if (working) work.stopped = true
    }

    /** SHARE: [show] is for a file that is there. */
    fun share(file: SavedFile, show: (SavedFile) -> Unit) {
        if (file.shareable) ifThere(file) { show(file) }
    }

    /** SAVE A COPY: [ask] lets the tester choose a place for a file that is there, and [placed] is told. */
    fun copy(file: SavedFile, ask: (SavedFile) -> Unit) = ifThere(file) {
        toCopy = file
        ask(file)
    }

    private fun ifThere(file: SavedFile, then: () -> Unit) {
        if (!here || page != Page.DONE || file in gone || askedIn != null) return
        note = null
        val mine = ++turn
        askedIn = mine
        exports.isThere(file) { there ->
            if (askedIn == mine && here && page == Page.DONE) {
                askedIn = null
                if (there) then() else gone = gone + file
            }
        }
    }

    /** Null if they chose none. */
    fun placed(uri: String?) {
        val file = toCopy
        toCopy = null
        if (uri == null) return
        if (file == null || !here || page != Page.DONE) return exports.discard(uri)
        page = Page.WORKING
        begin {
            exports.copy(file, uri, work) { r ->
                if (r == CopyResult.GONE) gone = gone + file
                note = when (r) {
                    CopyResult.COPIED -> ExportNote.COPIED
                    CopyResult.GONE -> null // That is said as long as it is so.
                    CopyResult.FAILED -> ExportNote.COPY_FAILED
                    CopyResult.STOPPED -> null
                }
                page = Page.DONE
            }
        }
    }

    /** There is no app for what was asked for. */
    fun noApp() {
        toCopy = null
        note = ExportNote.NO_APP
    }

    fun page(): List<Said> = Words.export(this)
}
