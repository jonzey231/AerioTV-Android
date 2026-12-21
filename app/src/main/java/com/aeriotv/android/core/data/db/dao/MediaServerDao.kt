package com.aeriotv.android.core.data.db.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.aeriotv.android.core.data.db.entity.MediaServerItemEntity
import com.aeriotv.android.core.data.db.entity.MediaServerLinkEntity
import com.aeriotv.android.core.data.db.entity.VodTitleEntity

/** What matching needs from a playlist row. */
data class VodMatchRow(val itemKey: String, val tmdbId: String?, val cleanTitle: String, val year: Int?)

/**
 * The media server's titles, their links to playlist titles, and the vod_title rows added for
 * titles only the server has. Those rows carry [SERVER_GENERATION], which no playlist sweep
 * reaches, so a sweep never deletes them.
 */
@Dao
interface MediaServerDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertItems(rows: List<MediaServerItemEntity>)

    @Query("SELECT * FROM media_server_item WHERE kind = :kind")
    suspend fun items(kind: String): List<MediaServerItemEntity>

    @Query("SELECT * FROM media_server_item WHERE ratingKey = :ratingKey")
    suspend fun item(ratingKey: String): MediaServerItemEntity?

    @Query("DELETE FROM media_server_item")
    suspend fun clearItems()

    /** One server's titles go; another server's stay. */
    @Query("DELETE FROM media_server_item WHERE server = :server")
    suspend fun clearItems(server: String)

    /** Titles of every server not in [servers]: one signed out while the app was closed. */
    @Query("DELETE FROM media_server_item WHERE server NOT IN (:servers)")
    suspend fun clearItemsExcept(servers: List<String>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertLinks(rows: List<MediaServerLinkEntity>)

    /** Every server copy of a playlist title, one per server. */
    @Query("SELECT ratingKey FROM media_server_link WHERE playlistKey = :playlistKey AND kind = :kind AND itemKey = :itemKey")
    suspend fun linkedRatingKeys(playlistKey: String, kind: String, itemKey: String): List<String>

    @Query("SELECT itemKey FROM media_server_link WHERE playlistKey = :playlistKey AND kind = :kind")
    suspend fun linkedItemKeys(playlistKey: String, kind: String): List<String>

    @Query("SELECT * FROM media_server_link WHERE playlistKey = :playlistKey AND kind = :kind")
    suspend fun links(playlistKey: String, kind: String): List<MediaServerLinkEntity>

    @Query("DELETE FROM media_server_link WHERE playlistKey = :playlistKey AND kind = :kind")
    suspend fun deleteLinks(playlistKey: String, kind: String)

    @Query("DELETE FROM media_server_link")
    suspend fun clearLinks()

    // The indexed lookups matching uses; never a scan of the whole playlist.
    @Query(
        "SELECT itemKey, tmdbId, cleanTitle, year FROM vod_title WHERE playlistKey = :playlistKey " +
            "AND kind = :kind AND tmdbId IN (:tmdbIds) AND generation <> $SERVER_GENERATION"
    )
    suspend fun playlistByTmdb(playlistKey: String, kind: String, tmdbIds: List<String>): List<VodMatchRow>

    @Query(
        "SELECT itemKey, tmdbId, cleanTitle, year FROM vod_title WHERE playlistKey = :playlistKey " +
            "AND kind = :kind AND cleanTitle IN (:titles) AND generation <> $SERVER_GENERATION"
    )
    suspend fun playlistByTitle(playlistKey: String, kind: String, titles: List<String>): List<VodMatchRow>

    @Query(
        "SELECT itemKey FROM vod_title WHERE playlistKey = :playlistKey AND kind = :kind " +
            "AND generation = $SERVER_GENERATION"
    )
    suspend fun serverRowKeys(playlistKey: String, kind: String): List<String>

    /** The stored server-only rows, to write only the ones that changed. */
    @Query(
        "SELECT itemKey, title, sortKey, bucket, year, posterUrl, tmdbId, cleanTitle, normTitle, artKey FROM vod_title " +
            "WHERE playlistKey = :playlistKey AND kind = :kind AND generation = $SERVER_GENERATION"
    )
    suspend fun serverRowContents(playlistKey: String, kind: String): List<ServerRowContent>

    @Query(
        "UPDATE vod_title SET title = :title, sortKey = :sortKey, bucket = :bucket, year = :year, " +
            "posterUrl = :posterUrl, tmdbId = :tmdbId, cleanTitle = :cleanTitle, normTitle = :normTitle, " +
            "artKey = :artKey WHERE playlistKey = :playlistKey AND kind = :kind AND itemKey = :itemKey"
    )
    suspend fun updateServerRow(
        playlistKey: String, kind: String, itemKey: String, title: String, sortKey: String, bucket: String,
        year: Int?, posterUrl: String?, tmdbId: String?, cleanTitle: String, normTitle: String, artKey: String,
    ): Int

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertServerRow(row: VodTitleEntity): Long

    @Query("DELETE FROM vod_title WHERE playlistKey = :playlistKey AND kind = :kind AND itemKey IN (:itemKeys)")
    suspend fun deleteRows(playlistKey: String, kind: String, itemKeys: List<String>)

    @Query("DELETE FROM vod_title WHERE generation = $SERVER_GENERATION")
    suspend fun clearServerRows()

    /** Client-side search over the titles only the server has. */
    @Query(
        "SELECT itemKey, title, year, posterUrl FROM vod_title WHERE playlistKey = :playlistKey " +
            "AND kind = :kind AND generation = $SERVER_GENERATION " +
            "AND title LIKE '%' || :query || '%' ESCAPE '\\' ORDER BY sortKey LIMIT :limit"
    )
    suspend fun searchServerRows(playlistKey: String, kind: String, query: String, limit: Int): List<ServerSearchRow>

    @Query("SELECT tmdbId FROM media_server_item WHERE ratingKey = :ratingKey LIMIT 1")
    suspend fun serverTmdbId(ratingKey: String): String?

    /** Every server's copy of a TMDB title. */
    @Query("SELECT ratingKey FROM media_server_item WHERE kind = :kind AND tmdbId = :tmdbId")
    suspend fun serverRatingKeysByTmdb(kind: String, tmdbId: String): List<String>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertAliases(rows: List<com.aeriotv.android.core.data.db.entity.MediaServerAliasEntity>)

    @Query("SELECT * FROM media_server_alias WHERE ratingKey IN (:keys)")
    suspend fun aliases(keys: List<String>): List<com.aeriotv.android.core.data.db.entity.MediaServerAliasEntity>

    @Query("SELECT * FROM media_server_alias")
    suspend fun allAliases(): List<com.aeriotv.android.core.data.db.entity.MediaServerAliasEntity>

    /**
     * Movies the server has partly watched, newest first, each with the playlist title it matches
     * when there is one. Shown in Continue Watching beside what was started in this app.
     */
    @Query(
        "SELECT i.ratingKey AS ratingKey, i.title AS title, i.year AS year, i.tmdbId AS tmdbId, " +
            "i.thumb AS thumb, i.durationMs AS durationMs, i.viewOffsetMs AS viewOffsetMs, " +
            "i.lastViewedAt AS lastViewedAt, " +
            "(SELECT l.itemKey FROM media_server_link l WHERE l.ratingKey = i.ratingKey AND l.kind = i.kind LIMIT 1) AS linkedItemKey " +
            "FROM media_server_item i WHERE i.kind = :kind AND i.viewOffsetMs > 0 " +
            "AND (i.durationMs <= 0 OR i.viewOffsetMs < i.durationMs - 300000) " +
            "ORDER BY i.lastViewedAt DESC LIMIT :limit",
    )
    fun observeStarted(kind: String, limit: Int): kotlinx.coroutines.flow.Flow<List<ServerStartedRow>>

    /** When the server last saw a title watched, in seconds; null when the server lacks it. */
    @Query("SELECT lastViewedAt FROM media_server_item WHERE kind = :kind AND tmdbId = :tmdbId ORDER BY lastViewedAt DESC LIMIT 1")
    suspend fun serverViewedAt(kind: String, tmdbId: String): Long?

    /** How many titles of a kind the server has, so a tab can show for them alone. */
    @Query("SELECT COUNT(*) FROM media_server_item WHERE kind = :kind")
    fun observeItemCount(kind: String): kotlinx.coroutines.flow.Flow<Int>

    @Query("SELECT itemKey FROM media_server_link WHERE kind = :kind AND ratingKey = :ratingKey LIMIT 1")
    suspend fun linkedItemKey(kind: String, ratingKey: String): String?

    data class ServerStartedRow(
        val ratingKey: String,
        val title: String,
        val year: Int?,
        val tmdbId: String?,
        val thumb: String?,
        val durationMs: Long,
        val viewOffsetMs: Long,
        val lastViewedAt: Long,
        val linkedItemKey: String?,
    )

    companion object {
        /** Long.MAX_VALUE, as a literal SQL can use. */
        const val SERVER_GENERATION = 9223372036854775807L
    }
}

/** Everything a refresh may change in a server-only row. */
data class ServerRowContent(
    val itemKey: String, val title: String, val sortKey: String, val bucket: String, val year: Int?, val posterUrl: String?,
    val tmdbId: String?, val cleanTitle: String, val normTitle: String, val artKey: String,
)

data class ServerSearchRow(val itemKey: String, val title: String, val year: Int?, val posterUrl: String?)
