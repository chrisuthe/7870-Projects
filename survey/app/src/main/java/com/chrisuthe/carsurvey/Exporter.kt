package com.chrisuthe.carsurvey

import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import com.chrisuthe.carsurvey.flow.Contents
import com.chrisuthe.carsurvey.flow.CopyResult
import com.chrisuthe.carsurvey.flow.DeviceReading
import com.chrisuthe.carsurvey.flow.ExportJob
import com.chrisuthe.carsurvey.flow.ExportUnit
import com.chrisuthe.carsurvey.flow.Exports
import com.chrisuthe.carsurvey.flow.FileTarget
import com.chrisuthe.carsurvey.flow.LastExport
import com.chrisuthe.carsurvey.flow.SaveResult
import com.chrisuthe.carsurvey.flow.SavedFile
import com.chrisuthe.carsurvey.flow.SyncedStream
import com.chrisuthe.carsurvey.flow.Target
import com.chrisuthe.carsurvey.flow.VendorResult
import com.chrisuthe.carsurvey.flow.Work
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.Executors

/** Has the export done on a thread of its own, and gives it what it needs of Android. Sends nothing. */
internal class Exporter(private val app: Context) : Exports, ExportUnit {
    private val executor = Executors.newSingleThreadExecutor { Thread(it, "survey-export").apply { isDaemon = true } }
    private val resolver = app.contentResolver
    private val info = DeviceInfo(app)
    private val last = LastExport(Recorder.filesDir(app))
    private val job = ExportJob(this, Recorder.store, Recorder.filesDir(app), last)

    @Volatile
    override var lastMs: Long? = null
        private set

    private val ownFolderName = "Android/data/${app.packageName}/files/Download"

    override val folder: String? = if (hasDownloads) null else ownFolderName

    init {
        executor.execute { look() }
    }

    override fun list(work: Work, onDone: (Contents?) -> Unit) = run(onDone) { job.list(work) }

    override fun save(page: Contents, vendor: Set<String>, work: Work, onDone: (SaveResult) -> Unit) =
        run(onDone) { job.save(page, vendor, work).also { look() } }

    override fun saveVendor(device: DeviceReading, main: SavedFile, names: Set<String>, work: Work, onDone: (VendorResult) -> Unit) =
        run(onDone) { job.saveVendor(device, main, names, work) }

    override fun copy(file: SavedFile, to: String, work: Work, onDone: (CopyResult) -> Unit) = run(onDone) { job.copy(file, to, work) }

    override fun isThere(file: SavedFile, onDone: (Boolean) -> Unit) = run(onDone) { job.isThere(file) }

    override fun discard(uri: String) = executor.execute { job.discard(uri) }

    private fun look() {
        lastMs = last.read()?.wallMs
        Hub.wake()
    }

    private fun <T> run(onDone: (T) -> Unit, what: () -> T) = executor.execute {
        val result = what()
        Recorder.onMain {
            onDone(result)
            Hub.wake()
        }
    }

    // What the job needs, on its thread.

    override fun device(stopped: () -> Boolean): DeviceReading = info.read(stopped)

    override val idNow: Int? get() = Recorder.current?.state?.takeIf { it.connected }?.id

    override val problems: List<String> get() = Recorder.problems

    override val toldProblems: Set<String> get() = Recorder.toldProblems

    override fun flushLog(timeoutMs: Long): Boolean = Recorder.flushLog(timeoutMs)

    override val wallMs: Long get() = System.currentTimeMillis()

    /** Downloads and the own folder are on the same storage. */
    override val freeBytes: Long get() = ownFolder().usableSpace

    override fun target(name: String): Target =
        if (hasDownloads) DownloadsTarget(resolver, name) else FileTarget(ownFolder(), name, ExportProvider::uriOf)

    override fun second(name: String): ExportUnit.Second? =
        if (hasDownloads) ExportUnit.Second(FileTarget(ownFolder(), name, ExportProvider::uriOf), ownFolderName) else null

    override fun problem(text: String) = Recorder.problem(text)

    override fun removeLeftovers() {
        try {
            if (hasDownloads) DownloadsTarget.removeLeftovers(resolver, app.packageName)
        } finally {
            FileTarget.removeLeftovers(ownFolder())
        }
    }

    override fun vendorFiles(name: String): List<File> =
        app.packageManager.getApplicationInfo(name, 0).run { listOf(sourceDir) + splitSourceDirs.orEmpty() }.map { File(it) }

    /** The files in the own folder not through the provider, which may not know them. */
    override fun input(uri: String): InputStream =
        if (!ExportProvider.gives(uri)) resolver.openInputStream(Uri.parse(uri)) ?: throw IOException("no file")
        else File(ownFolder(), Uri.parse(uri).lastPathSegment ?: throw IOException("no name")).inputStream()

    /** On a stick it must be there when it is pulled out. Another app may give a pipe, for which there is no such thing. */
    override fun output(uri: String): OutputStream {
        val file = resolver.openFileDescriptor(Uri.parse(uri), "wt") ?: throw IOException("no file")
        val isFile = file.statSize >= 0
        return ParcelFileDescriptor.AutoCloseOutputStream(file).let { if (isFile) SyncedStream(it) else it }
    }

    /** Asked of the file itself: what its app says of it can be old, or 0 for not known. */
    override fun length(uri: String): Long? = resolver.openFileDescriptor(Uri.parse(uri), "r")?.use { it.statSize }?.takeIf { it >= 0 }

    /** The provider only gives what was written down. Downloads need neither. */
    override val sharesRemembered: Boolean get() = !hasDownloads

    override fun delete(uri: String) {
        DocumentsContract.deleteDocument(resolver, Uri.parse(uri))
    }

    private fun ownFolder(): File = ExportProvider.folder(app) ?: throw IOException("no storage")

    companion object {
        const val TYPE = "application/zip"

        /** Before Android 10 only the app's own folder can be written to without a permission. */
        private val hasDownloads = Build.VERSION.SDK_INT >= 29
    }
}
