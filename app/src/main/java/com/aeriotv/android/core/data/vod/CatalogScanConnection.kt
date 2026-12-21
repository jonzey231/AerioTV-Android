package com.aeriotv.android.core.data.vod

import android.database.AbstractWindowedCursor
import android.database.Cursor
import android.database.CursorWindow
import android.database.DatabaseErrorHandler
import android.database.sqlite.SQLiteDatabase
import android.os.Build
import android.util.Log
import androidx.room.RoomDatabase
import androidx.sqlite.db.SimpleSQLiteQuery

/**
 * One read-only connection for scans of the whole catalog, apart from Room's
 * pool. The database is in WAL mode, so it reads beside the sweep's writes, and
 * scans queue behind each other here instead of in front of the UI's reads.
 * Falls back to the pool when the file cannot be opened again (in-memory).
 *
 * Results go into a large window. A cursor that outgrows its window (2 MB by
 * default) runs the whole query again, sort included, for each refill, which
 * made one library read of 130,000 movies several.
 */
internal class CatalogScanConnection(private val room: RoomDatabase) {
    private var opened: SQLiteDatabase? = null

    fun query(sql: String, args: List<Any?>): Cursor {
        val own = connection()
            ?: return room.openHelper.readableDatabase.query(SimpleSQLiteQuery(sql, args.toTypedArray())).roomy()
        // rawQuery binds text only; the id columns it is compared with convert it back.
        return own.rawQuery(sql, Array(args.size) { args[it].toString() }).roomy()
    }

    /** Set before the first move, so the query still runs once. Sized windows need API 28. */
    private fun Cursor.roomy(): Cursor = apply {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P && this is AbstractWindowedCursor) {
            window = CursorWindow("catalog-scan", WINDOW_BYTES)
        }
    }

    /** True when scans have a connection of their own. */
    internal val isSeparate: Boolean get() = connection() != null

    @Synchronized
    private fun connection(): SQLiteDatabase? {
        opened?.takeIf { it.isOpen }?.let { return it }
        // Room first: it creates and migrates the file.
        val path = room.openHelper.readableDatabase.path
        if (path.isNullOrEmpty() || path == ":memory:") return null
        // The default handler deletes a database it finds corrupt; that is Room's call, not a reader's.
        val keepFile = DatabaseErrorHandler { Log.e(VodCatalogStore.TAG, "[VOD-DB] scan connection reported corruption") }
        return runCatching { SQLiteDatabase.openDatabase(path, null, SQLiteDatabase.OPEN_READONLY, keepFile) }
            .onFailure { Log.w(VodCatalogStore.TAG, "[VOD-DB] scan connection unavailable: ${it.message}") }
            .getOrNull()
            .also { opened = it }
    }

    internal companion object {
        /** About 36 bytes a row for ids and letters: room for 400,000 titles. Only used pages cost memory. */
        const val WINDOW_BYTES = 16L * 1024 * 1024
    }
}
