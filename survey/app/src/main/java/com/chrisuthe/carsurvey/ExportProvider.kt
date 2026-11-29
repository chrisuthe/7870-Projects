package com.chrisuthe.carsurvey

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Environment
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import com.chrisuthe.carsurvey.flow.ExportShare
import com.chrisuthe.carsurvey.flow.LastExport
import java.io.File
import java.io.FileNotFoundException

/**
 * Gives an app that the tester chose the one file that they chose, to read: the files in the app's own folder. That is
 * where they all are before Android 10, and where one is that Downloads did not take. The others MediaStore gives.
 */
class ExportProvider : ContentProvider() {
    override fun onCreate(): Boolean = true

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        val file = fileOf(uri)
        if (mode != "r" || file == null) throw FileNotFoundException()
        return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
    }

    override fun getType(uri: Uri): String? = fileOf(uri)?.let { Exporter.TYPE }

    /** The name and the size of one file, whatever else is asked for. */
    override fun query(uri: Uri, columns: Array<out String>?, where: String?, args: Array<out String>?, order: String?): Cursor? {
        val file = fileOf(uri) ?: return null
        return MatrixCursor(arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), 1).apply { addRow(arrayOf<Any>(file.name, file.length())) }
    }

    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun update(uri: Uri, values: ContentValues?, where: String?, args: Array<out String>?): Int = 0
    override fun delete(uri: Uri, where: String?, args: Array<out String>?): Int = 0

    private fun fileOf(uri: Uri): File? {
        val app = context ?: return null
        val name = ExportShare.name(uri.encodedPath, LastExport(Recorder.filesDir(app)).read()) ?: return null
        return File(folder(app) ?: return null, name).takeIf { it.isFile }
    }

    internal companion object {
        private const val AUTHORITY = "com.chrisuthe.carsurvey.export"

        /** Where the files are that it gives. */
        fun folder(context: Context): File? = context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS)

        fun uriOf(name: String): String = "content://$AUTHORITY/$name"

        fun gives(uri: String): Boolean = uri.startsWith(uriOf(""))
    }
}
