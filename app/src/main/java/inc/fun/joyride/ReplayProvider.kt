package inc.`fun`.joyride

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import java.io.FileNotFoundException

/**
 * The recordings for a computer connected over adb, which scripts/replay.py reads. The manifest lets only holders
 * of DUMP use it, which are adb and the system. It only reads: a list, and the content of a recording that was kept.
 */
class ReplayProvider : ContentProvider() {
    private val store get() = Recordings.of(context!!)

    override fun onCreate() = true

    override fun query(uri: Uri, projection: Array<String>?, selection: String?, args: Array<String>?, order: String?): Cursor? {
        if (uri.pathSegments.isNotEmpty()) return null
        val rows = MatrixCursor(arrayOf("name", "json"))
        for ((name, about) in store.list()) rows.addRow(arrayOf(name, about))
        return rows
    }

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        if (mode != "r") throw SecurityException("Recordings can only be read")
        val file = uri.pathSegments.singleOrNull()?.let(store::zip) ?: throw FileNotFoundException("No such recording")
        return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
    }

    override fun getType(uri: Uri): String? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = refuse()
    override fun update(uri: Uri, values: ContentValues?, selection: String?, args: Array<String>?): Int = refuse()
    override fun delete(uri: Uri, selection: String?, args: Array<String>?): Int = refuse()

    private fun refuse(): Nothing = throw UnsupportedOperationException("Recordings can only be read")
}
