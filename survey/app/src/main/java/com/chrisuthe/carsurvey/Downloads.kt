package com.chrisuthe.carsurvey

import android.annotation.TargetApi
import android.content.ContentResolver
import android.content.ContentValues
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import com.chrisuthe.carsurvey.core.ExportNames
import com.chrisuthe.carsurvey.flow.SyncedStream
import com.chrisuthe.carsurvey.flow.Target
import java.io.IOException
import java.io.OutputStream

/** A new file in Downloads. Nobody else sees it before it is done. */
@TargetApi(29)
internal class DownloadsTarget(private val resolver: ContentResolver, private val name: String) : Target {
    private var row: Uri? = null

    override fun open(): OutputStream {
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, Exporter.TYPE)
            put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val uri = resolver.insert(DOWNLOADS, values) ?: throw IOException("no row")
        row = uri
        val file = resolver.openFileDescriptor(uri, "w") ?: throw IOException("no file")
        return SyncedStream(ParcelFileDescriptor.AutoCloseOutputStream(file))
    }

    override fun done(): Pair<String, String> {
        val uri = row ?: throw IOException("no row")
        val changed = resolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
        if (changed != 1) throw IOException("no row")
        return (nameOf(uri) ?: name) to uri.toString()
    }

    override fun remove() {
        row?.let { resolver.delete(it, null, null) }
    }

    /** Android puts a number behind it if there is one already. */
    private fun nameOf(uri: Uri): String? = try {
        resolver.query(uri, arrayOf(MediaStore.MediaColumns.DISPLAY_NAME), null, null, null)?.use { c -> if (c.moveToFirst()) c.getString(0) else null }
    } catch (_: Exception) {
        null
    }

    companion object {
        private val DOWNLOADS: Uri get() = MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)

        /** What a kill left: rows that this app made, with its own names, that are not done. Nothing else is looked at. */
        fun removeLeftovers(resolver: ContentResolver, own: String) {
            for (id in pending(resolver, own)) resolver.delete(Uri.withAppendedPath(DOWNLOADS, id.toString()), null, null)
        }

        @Suppress("DEPRECATION") // What replaces it came with Android 11.
        private fun pending(resolver: ContentResolver, own: String): List<Long> {
            val columns = arrayOf(MediaStore.MediaColumns._ID, MediaStore.MediaColumns.DISPLAY_NAME)
            val which = "${MediaStore.MediaColumns.OWNER_PACKAGE_NAME} = ? AND ${MediaStore.MediaColumns.IS_PENDING} = 1 AND " +
                "${MediaStore.MediaColumns.DISPLAY_NAME} LIKE 'carsurvey-%.zip'"
            val args = arrayOf(own)
            val found = if (Build.VERSION.SDK_INT >= 30) {
                val query = Bundle().apply {
                    putString(ContentResolver.QUERY_ARG_SQL_SELECTION, which)
                    putStringArray(ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS, args)
                    putInt(MediaStore.QUERY_ARG_MATCH_PENDING, MediaStore.MATCH_INCLUDE)
                }
                resolver.query(DOWNLOADS, columns, query, null)
            } else {
                resolver.query(MediaStore.setIncludePending(DOWNLOADS), columns, which, args, null)
            }
            val ids = ArrayList<Long>()
            found?.use { c -> while (c.moveToNext()) if (ExportNames.isOurs(c.getString(1).orEmpty())) ids += c.getLong(0) }
            return ids
        }
    }
}
