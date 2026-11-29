package com.chrisuthe.carsurvey.flow

import com.chrisuthe.carsurvey.core.EngineState

/** The export, on a thread of its own. Each tells what came of it later, on the caller's thread. */
internal interface Exports {
    /** When the tester last saved, once that is known. */
    val lastMs: Long?

    /** Where the files go: Downloads, or the folder of this name on the unit's storage. */
    val folder: String?
    fun list(work: Work, onDone: (Contents?) -> Unit)
    fun save(device: DeviceReading, vendor: Set<String>, work: Work, onDone: (SaveResult) -> Unit)
    fun saveVendor(device: DeviceReading, main: SavedFile, names: Set<String>, work: Work, onDone: (VendorResult) -> Unit)
    fun copy(file: SavedFile, to: String, work: Work, onDone: (CopyResult) -> Unit)
    fun isThere(file: SavedFile, onDone: (Boolean) -> Unit)
    fun discard(uri: String)
}

/** Why EXPORT is not for now. */
internal enum class NotNow { HELD, WATCHED, ENDING }

internal object ExportGate {
    /** [busy] is whether a section is recorded, or was until just now. */
    fun why(s: EngineState?, busy: Boolean): NotNow? = when {
        s?.lockedOut == true || s?.run { open && !touching } == true -> NotNow.HELD
        s?.touching == true -> NotNow.WATCHED
        busy -> NotNow.ENDING
        else -> null
    }
}

/** What is to be said of the last thing that was done with a saved file. */
internal enum class ExportNote { NO_APP, GONE, COPIED, COPY_FAILED }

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

    /** It comes after the page that asks for the setting to be put back. */
    var afterPutBack = false

    val lastMs: Long? get() = exports.lastMs
    val folder: String? get() = exports.folder
    val working: Boolean get() = page == Page.WORKING

    /** Whether [again] has something to do on the page of what was saved. */
    val mayTryAgain: Boolean
        get() = page == Page.DONE && when (done?.vendor) {
            is VendorResult.NoSpace, VendorResult.Failed, VendorResult.Stopped -> true
            else -> false
        }

    /** What ends after the page was left says nothing on another visit. */
    private var visit = 0

    /** It is being looked whether a file is there. */
    private var asking = false

    /** A place for a copy of it is being chosen. */
    private var toCopy: SavedFile? = null

    private val here: Boolean get() = flow.place == Place.Export

    fun open() {
        visit++
        ticked = emptySet()
        noSpace = null
        done = null
        note = null
        asking = false
        toCopy = null
        look()
    }

    private fun look() {
        contents = null
        page = Page.LOOKING
        begin { mine ->
            exports.list(work) { c ->
                if (mine == visit) {
                    contents = c
                    page = if (c == null) Page.FAILED else Page.LIST
                }
            }
        }
    }

    private inline fun begin(what: (visit: Int) -> Unit) {
        work = Work()
        note = null
        what(visit)
    }

    /** The way back, if there is one now. */
    fun leave() {
        if (!here || working) return
        visit++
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
        noSpace = null
        page = Page.WORKING
        begin {
            exports.save(c.device, ticked, work) { r ->
                done = r as? SaveResult.Done
                noSpace = r as? SaveResult.NoSpace
                page = when (r) {
                    is SaveResult.Done -> Page.DONE
                    is SaveResult.NoSpace, SaveResult.Stopped -> Page.LIST
                    SaveResult.Failed -> Page.FAILED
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

    /** CANCEL. */
    fun cancel() {
        if (working) work.stopped = true
    }

    /** SHARE: [show] is for a file that is there. */
    fun share(file: SavedFile, show: (SavedFile) -> Unit) = ifThere(file) { show(file) }

    /** SAVE A COPY: [ask] lets the tester choose a place for a file that is there, and [placed] is told. */
    fun copy(file: SavedFile, ask: (SavedFile) -> Unit) = ifThere(file) {
        toCopy = file
        ask(file)
    }

    private fun ifThere(file: SavedFile, then: () -> Unit) {
        if (!here || page != Page.DONE || asking) return
        asking = true
        note = null
        val mine = visit
        exports.isThere(file) { there ->
            if (mine == visit) {
                asking = false
                if (there) then() else note = ExportNote.GONE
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
                note = when (r) {
                    CopyResult.COPIED -> ExportNote.COPIED
                    CopyResult.GONE -> ExportNote.GONE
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
