package com.aeriotv.android.core.data.db.entity

import androidx.room.Entity
import androidx.room.PrimaryKey

/** One movie or show on the connected media server, with this account's watch state. */
@Entity(tableName = "media_server_item")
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
)

/** A playlist title that is also on the media server. */
@Entity(tableName = "media_server_link", primaryKeys = ["playlistKey", "kind", "itemKey"])
data class MediaServerLinkEntity(
    val playlistKey: String,
    val kind: String,
    val itemKey: String,
    val ratingKey: String,
)
