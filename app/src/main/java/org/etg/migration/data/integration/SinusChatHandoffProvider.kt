package org.etg.migration.data.integration

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import java.io.File
import java.io.FileNotFoundException

class SinusChatHandoffProvider : ContentProvider() {

    override fun onCreate(): Boolean = true

    private fun checkCaller() {
        if (callingPackage != SinusChatBridge.PACKAGE) throw SecurityException("Only SinusChat may read this backup")
    }

    private fun latest(): File? {
        val ctx = context ?: return null
        return SinusChatBridge.restoredBackups(ctx).firstOrNull()
    }

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?
    ): Cursor {
        checkCaller()
        val cursor = MatrixCursor(arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE, COLUMN_MODIFIED))
        latest()?.let { cursor.addRow(arrayOf<Any>(it.name, it.length(), it.lastModified())) }
        return cursor
    }

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        checkCaller()
        if (mode != "r") throw SecurityException("Read only")
        val file = latest() ?: throw FileNotFoundException("No SinusChat backup")
        return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
    }

    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int {
        checkCaller()
        val ctx = context ?: return 0
        val count = SinusChatBridge.restoredBackups(ctx).size
        SinusChatBridge.clearHandoff(ctx)
        return count
    }

    override fun getType(uri: Uri): String = "application/octet-stream"

    override fun insert(uri: Uri, values: ContentValues?): Uri? = throw UnsupportedOperationException()

    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int =
        throw UnsupportedOperationException()

    companion object {
        const val COLUMN_MODIFIED = "last_modified"
    }
}
