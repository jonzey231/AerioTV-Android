package com.aeriotv.android.feature.watchprogress

import com.aeriotv.android.core.data.db.entity.WatchProgressEntity

/** A playlist title's saved identity: what its progress row is kept under. [queue] is what follows an episode. */
internal class PlaylistEpisode(
    val videoId: String,
    val title: String,
    val posterUrl: String?,
    /** Null for a movie. */
    val seriesId: String?,
    val season: Int,
    val episode: Int,
    val queue: String?,
) {
    companion object {
        /** An episode of [seriesId] by its number, from the show's saved [rows] and the episodes queued after them. */
        fun find(rows: List<WatchProgressEntity>, seriesId: String, season: Int, episode: Int): PlaylistEpisode? {
            val row = rows.firstOrNull { it.seasonNumber == season && it.episodeNumber == episode }
            if (row?.upNextQueue != null) {
                return PlaylistEpisode(row.videoId, row.title, row.posterUrl, seriesId, season, episode, row.upNextQueue)
            }
            rows.forEach { other ->
                val queue = other.upNextQueue?.let { runCatching { WatchProgressViewModel.decodeQueue(it) }.getOrNull() }.orEmpty()
                val at = queue.indexOfFirst { it.seasonNumber == season && it.episodeNumber == episode }
                val entry = queue.getOrNull(at) ?: return@forEach
                return PlaylistEpisode(
                    entry.vodId, entry.title, entry.posterUrl, seriesId, season, episode,
                    WatchProgressViewModel.encodeQueue(queue.drop(at + 1)),
                )
            }
            return row?.let { PlaylistEpisode(it.videoId, it.title, it.posterUrl, seriesId, season, episode, null) }
        }
    }
}
