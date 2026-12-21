package com.aeriotv.android.core.data.db.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * Disk-cached EPG programme. Mirrors iOS `GuideStore`'s SwiftData `EPGProgram`
 * cache: the last-fetched guide is persisted with a [fetchedAt] timestamp so a
 * relaunch can populate now-playing + the guide grid INSTANTLY from cache while
 * a background refresh runs (instead of staring at blank cards for the 10-40s a
 * cold network fetch + parse of 7000+ programmes takes).
 *
 * Rows are scoped by [playlistId] (a [PlaylistEntity.id] UUID string) so each
 * source keeps its own cache; [channelId] is the programme's tvg-id (the same
 * key `PlaylistViewModel.epgByChannel` groups on). The cache is a pure
 * derived-data store, so it is safe to drop / rebuild at any time.
 */
@Entity(
    tableName = "epg_programme",
    indices = [
        Index(value = ["playlistId"]),
        Index(value = ["playlistId", "channelId"]),
        Index(value = ["endMillis"]),
        // The launch guide read (EpgProgrammeDao.forPlaylistInWindow) filters
        // `playlistId = ? AND endMillis > ? AND startMillis < ?`. SQLite uses
        // one index per table reference, so without this composite it seeks on
        // playlistId alone and then visits EVERY row the playlist owns: the
        // Streamer paid 7605 ms for a 2-day window over a 267K-row table
        // (gtvlogs/session7.txt 14:29:17.640). Equality column first, range
        // column second, which is the order SQLite can use for both.
        // 2026-10-27 (schema 38): startMillis appended so the window query's
        // `startMillis < ?` is checked inside the index. With the two-column
        // index every entry with endMillis > from (the whole rest of the
        // Guide Days span) cost a table-row lookup just to be rejected.
        Index(value = ["playlistId", "endMillis", "startMillis"]),
        // Task #137: one row per (source, channel, start slot). With
        // OnConflictStrategy.REPLACE on insertAll, a fresh feed's copy of an
        // already-cached programme replaces it in place instead of
        // duplicating, which lets the history merge keep past rows without a
        // window-delete that erased recently-ended shows the feed no longer
        // carries (the merged-count regression: 257 -> 185 across one
        // refresh).
        Index(value = ["playlistId", "channelId", "startMillis"], unique = true),
        // The launch guide read (EpgProgrammeDao.paintRowsForChannels): a channel's programmes
        // that END after the window opens, with startMillis in the index so rows starting after
        // it closes are dropped without reading them. On the unique index above the same read
        // walked every programme of the channel's whole history (239,354 rows read for 3,557
        // kept on a 30-day, 1.85M-row guide, 2026-12-21). Added by MIGRATION_41_42.
        Index(value = ["playlistId", "channelId", "endMillis", "startMillis"]),
    ],
)
data class EpgProgrammeEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val playlistId: String,
    val channelId: String,
    val title: String,
    val description: String,
    val startMillis: Long,
    val endMillis: Long,
    val category: String,
    val dispatcharrProgramId: Int?,
    /** Wall-clock millis when this row's batch was fetched (freshness check). */
    val fetchedAt: Long,
    // EPG badge metadata (added in schema v22 / MIGRATION_21_22). Nullable
    // columns need no SQL default; the NOT NULL booleans declare
    // defaultValue = "0" so the ALTER's `DEFAULT 0` matches the entity schema
    // (same rule the migration comments call out).
    val subTitle: String? = null,
    val season: Int? = null,
    val episode: Int? = null,
    @ColumnInfo(defaultValue = "0") val isNew: Boolean = false,
    @ColumnInfo(defaultValue = "0") val isLiveBroadcast: Boolean = false,
    @ColumnInfo(defaultValue = "0") val isPremiere: Boolean = false,
    @ColumnInfo(defaultValue = "0") val isFinale: Boolean = false,
    @ColumnInfo(defaultValue = "0") val isRepeat: Boolean = false,
    /** Programme's own artwork URL (XMLTV `<icon src>`), schema v32 /
     *  MIGRATION_31_32. Nullable, so the ALTER needs no default. */
    val iconUrl: String? = null,
    /** Guide rebuild: "grid" | "user_xmltv" | "upstream" | "playlist_xmltv" (GuideSource.name lowercased). */
    @ColumnInfo(defaultValue = "grid") val source: String = "grid",
)
