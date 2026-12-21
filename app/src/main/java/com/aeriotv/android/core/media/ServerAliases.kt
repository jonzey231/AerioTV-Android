package com.aeriotv.android.core.media

import com.aeriotv.android.core.data.db.dao.MediaServerDao
import com.aeriotv.android.core.data.db.entity.MediaServerAliasEntity
import java.util.concurrent.ConcurrentHashMap

/**
 * Series ids for server shows whose key is not a small Plex number. The library names a show only
 * the server has by a negative series id; a Plex show keeps "-<ratingKey>" as it always has, and
 * every other show gets "-(BASE + n)", n being its row in `media_server_alias`. Rows are never
 * removed, so an id stays the same show for good (marks and Continue Watching keep pointing at it).
 *
 * The screens need ids without a database read, so the rows are also kept in memory: [load] fills
 * them at start, [register] adds new ones before any row naming them is written.
 */
object ServerAliases {
    /** Above any Plex rating key, so the two ranges never meet. */
    const val BASE = 1_000_000_000

    private val byKey = ConcurrentHashMap<String, Int>()
    private val byId = ConcurrentHashMap<Int, String>()

    fun seriesId(key: String): Int? = byKey[key]

    fun key(seriesId: Int): String? = byId[seriesId]

    fun load(rows: List<MediaServerAliasEntity>) = rows.forEach(::remember)

    /** Gives every key in [keys] an id, stored before it is used. */
    suspend fun register(dao: MediaServerDao, keys: Collection<String>) {
        val missing = keys.filter { !byKey.containsKey(it) }.distinct()
        if (missing.isEmpty()) return
        dao.insertAliases(missing.map { MediaServerAliasEntity(ratingKey = it) })
        // Bound values are capped (999 before Android 11): ask in chunks.
        missing.chunked(500).forEach { load(dao.aliases(it)) }
    }

    private fun remember(row: MediaServerAliasEntity) {
        val id = -(BASE + row.id.toInt())
        byKey[row.ratingKey] = id
        byId[id] = row.ratingKey
    }

    @androidx.annotation.VisibleForTesting
    fun resetForTest() {
        byKey.clear()
        byId.clear()
    }
}
