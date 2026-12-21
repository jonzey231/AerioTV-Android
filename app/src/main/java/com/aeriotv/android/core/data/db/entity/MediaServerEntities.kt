package com.aeriotv.android.core.data.db.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * One movie or show on a signed-in media server, with this account's watch state. [ratingKey] is
 * the title's global key (see `ServerRef`), unique across servers; [server] is the tag of the server
 * it came from, so one server's titles can be replaced or removed without touching another's.
 */
@Entity(
    tableName = "media_server_item",
    // (kind, tmdbId): the library read, TMDB lookups and counts never scan the table.
    indices = [Index(value = ["kind", "tmdbId"])],
)
data class MediaServerItemEntity(
    @PrimaryKey val ratingKey: String,
    /** "m" or "s", as in vod_title. */
    val kind: String,
    val title: String,
    val year: Int?,
    val tmdbId: String?,
    val thumb: String?,
    val durationMs: Long,
    val viewOffsetMs: Long,
    val viewCount: Int,
    val lastViewedAt: Long,
    /** Rows from before a second server could be signed in are all Plex's. */
    @ColumnInfo(defaultValue = "plex") val server: String = "plex",
)

/**
 * A playlist title that is also on a media server. A title on several servers has one row for each,
 * [ratingKey] being that server's copy (a global key).
 */
@Entity(
    tableName = "media_server_link",
    primaryKeys = ["playlistKey", "kind", "itemKey", "ratingKey"],
    // From a server title to its playlist title (Continue Watching, new arrivals) without a scan.
    indices = [Index(value = ["kind", "ratingKey"])],
)
data class MediaServerLinkEntity(
    val playlistKey: String,
    val kind: String,
    val itemKey: String,
    val ratingKey: String,
)

/** The number behind a server show's series id; see `ServerAliases`. Rows are never removed. */
@Entity(tableName = "media_server_alias", indices = [Index(value = ["ratingKey"], unique = true)])
data class MediaServerAliasEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val ratingKey: String,
)
