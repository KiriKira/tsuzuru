package moe.kirikira.tsuzuru.data

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.MatrixCursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import java.io.File

/** Hands exported files to other apps; only files in the export folder, only with a granted address. */
class ShareProvider : ContentProvider() {
    private fun file(uri: Uri): File {
        val name = uri.lastPathSegment!!
        val dir = dir(context!!).canonicalFile
        return File(dir, name).canonicalFile.also { require(it.parentFile == dir) }
    }

    override fun onCreate() = true
    override fun getType(uri: Uri) = when (uri.lastPathSegment!!.substringAfterLast('.')) {
        "png" -> "image/png"
        "jpg" -> "image/jpeg"
        "pdf" -> "application/pdf"
        "zip" -> "application/zip"
        else -> "text/markdown"
    }

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor = ParcelFileDescriptor.open(file(uri), ParcelFileDescriptor.MODE_READ_ONLY)

    override fun query(uri: Uri, p: Array<out String>?, s: String?, a: Array<out String>?, o: String?) =
        MatrixCursor(arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)).apply { file(uri).let { addRow(arrayOf<Any>(it.name, it.length())) } }

    override fun insert(uri: Uri, values: ContentValues?) = null
    override fun delete(uri: Uri, s: String?, a: Array<out String>?) = 0
    override fun update(uri: Uri, v: ContentValues?, s: String?, a: Array<out String>?) = 0

    companion object {
        fun dir(c: Context) = File(c.cacheDir, "export").apply { mkdirs() }
        fun uri(f: File): Uri = Uri.Builder().scheme("content").authority("moe.kirikira.tsuzuru.share").appendPath(f.name).build()
    }
}
