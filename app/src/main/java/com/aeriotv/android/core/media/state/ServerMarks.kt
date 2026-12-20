package com.aeriotv.android.core.media.state

import com.aeriotv.android.core.data.db.entity.WatchProgressEntity

/**
 * Draws a playlist title's watched and part-way marks from the media server as well as from this
 * device, so something watched in Plex shows as watched here. Nothing is written: the result is
 * only what the page shows. This device's row stands when it is the newer of the two.
 */
object ServerMarks {
    /** What the server says about one playlist title's copy. [seenSec] is in seconds, as the server sends it. */
    data class Server(
        val positionMs: Long,
        val durationMs: Long,
        val viewCount: Int,
        val seenSec: Long,
        val episode: Episode? = null,
    ) {
        /** Watched through, not part way through a second viewing. */
        val watched: Boolean get() = viewCount > 0 && positionMs == 0L
        val partWay: Boolean get() = positionMs > 0
    }

    class Episode(val seriesId: String, val season: Int, val number: Int)

    fun merge(videoId: String, local: WatchProgressEntity?, server: Server?): WatchProgressEntity? {
        if (server == null || (!server.watched && !server.partWay)) return local
        val seenMs = server.seenSec * 1000
        // A server mark with no time on it still counts when this device has nothing at all.
        if (local != null && seenMs <= local.updatedAt) return local
        if (server.watched) {
            val base = local ?: blank(videoId, server)
            return base.copy(
                positionMs = server.durationMs.takeIf { it > 0 } ?: base.positionMs,
                durationMs = server.durationMs.takeIf { it > 0 } ?: base.durationMs,
                updatedAt = seenMs,
                isFinished = true,
            )
        }
        // A position only means the same moment in a copy of the same length.
        if (local != null && local.durationMs > 0 && !WatchRules.sameLength(local.durationMs, server.durationMs)) return local
        val base = local ?: blank(videoId, server)
        return base.copy(
            positionMs = server.positionMs,
            durationMs = server.durationMs.takeIf { it > 0 } ?: base.durationMs,
            updatedAt = seenMs,
            isFinished = false,
        )
    }

    /** [rows] with the server's marks laid over them, and a row added for an episode only the server has watched. */
    fun mergeAll(rows: List<WatchProgressEntity>, marks: Map<String, Server>): List<WatchProgressEntity> {
        if (marks.isEmpty()) return rows
        val merged = rows.map { merge(it.videoId, it, marks[it.videoId]) ?: it }
        val held = rows.mapTo(HashSet()) { it.videoId }
        val added = marks.mapNotNull { (id, server) -> if (id in held) null else merge(id, null, server) }
        return (merged + added).sortedByDescending { it.updatedAt }
    }

    private fun blank(videoId: String, server: Server) = WatchProgressEntity(
        videoId = videoId, title = "", posterUrl = null, positionMs = 0, durationMs = server.durationMs,
        updatedAt = 0,
        vodType = if (server.episode != null) "episode" else "movie",
        seriesId = server.episode?.seriesId,
        seasonNumber = server.episode?.season ?: 0,
        episodeNumber = server.episode?.number ?: 0,
    )
}
