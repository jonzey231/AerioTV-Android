package com.aeriotv.android.core.media

import com.aeriotv.android.core.data.db.entity.WatchProgressEntity
import com.aeriotv.android.core.media.server.ServerItem
import com.aeriotv.android.core.network.DispatcharrVODEpisode
import com.aeriotv.android.core.network.DispatcharrVODLogo
import com.aeriotv.android.core.network.DispatcharrVODMovie
import com.aeriotv.android.core.network.DispatcharrVODSeries
import javax.inject.Inject
import javax.inject.Singleton

/**
 * A show or movie only a media server has, in the shapes the title pages use for a playlist title,
 * so every title opens the same page.
 *
 * A show keeps its server series id (negative, see [ServerKeys]); its episodes are named by their
 * player ids ([ServerKeys.videoId]) so they play from the server, and where the server says the
 * account is in them comes back as progress rows. A movie keeps its server movie id
 * ([ServerKeys.movieId]) and plays from the server; its id number is negative, so nothing asks the
 * playlist about it. These rows are only drawn: a server title's watch state stays on the server.
 */
@Singleton
class ServerTitleSource @Inject constructor(
    private val repository: MediaServerRepository,
) {
    /** A show's episodes, and the server's progress through them as the page's progress rows. */
    class Episodes(val episodes: List<DispatcharrVODEpisode>, val progress: List<WatchProgressEntity>)

    /** The show [seriesId] names; null for a playlist id, or when its server does not answer. */
    suspend fun series(seriesId: Int): DispatcharrVODSeries? {
        val key = ServerKeys.seriesRatingKey(seriesId) ?: return null
        val session = repository.sessionFor(key) ?: return null
        val item = session.item(key) ?: return null
        return series(seriesId, item, session.tag)
    }

    /** A movie and the server's position in it; [uuid] a server movie id. Null when its server does not answer. */
    class Movie(val movie: DispatcharrVODMovie, val progress: WatchProgressEntity?)

    suspend fun movie(uuid: String): Movie? {
        val key = ServerKeys.movieRatingKey(uuid) ?: return null
        val session = repository.sessionFor(key) ?: return null
        val item = session.item(key) ?: return null
        return movie(uuid, item, session.tag)
    }

    /** Its episodes; null when its server does not answer. */
    suspend fun episodes(seriesId: Int): Episodes? {
        val key = ServerKeys.seriesRatingKey(seriesId) ?: return null
        val session = repository.sessionFor(key) ?: return null
        val list = session.episodes(key) ?: return null
        return episodes(seriesId, list, session.tag)
    }

    companion object {
        /** The id number a server movie carries: negative, never a playlist's. */
        fun movieNumber(uuid: String): Int = -(uuid.hashCode() and Int.MAX_VALUE).coerceAtLeast(1)

        fun isServerMovieNumber(id: Int): Boolean = id < 0

        fun movie(uuid: String, item: ServerItem, tag: String): Movie {
            val poster = item.thumb?.let { ServerKeys.poster(tag, it) }
            val movie = DispatcharrVODMovie(
                id = movieNumber(uuid),
                uuid = uuid,
                name = item.title,
                title = item.title,
                plot = item.summary,
                year = item.year,
                tmdbId = item.tmdbId,
                durationSecs = (item.durationMs / 1000).toInt().takeIf { it > 0 },
                logo = poster?.let { DispatcharrVODLogo(url = it) },
            )
            val progress = if (item.viewOffsetMs <= 0 && item.viewCount <= 0) null else {
                val finished = item.viewOffsetMs <= 0
                WatchProgressEntity(
                    videoId = uuid,
                    title = item.title,
                    posterUrl = poster,
                    positionMs = if (finished) item.durationMs else item.viewOffsetMs,
                    durationMs = item.durationMs,
                    updatedAt = (item.lastViewedAt * 1000).coerceAtLeast(1),
                    isFinished = finished,
                )
            }
            return Movie(movie, progress)
        }

        fun series(seriesId: Int, show: ServerItem, tag: String) = DispatcharrVODSeries(
            id = seriesId,
            name = show.title,
            plot = show.summary,
            year = show.year,
            tmdbId = show.tmdbId,
            logo = show.thumb?.let { DispatcharrVODLogo(url = ServerKeys.poster(tag, it)) },
        )

        fun episodes(seriesId: Int, list: List<ServerItem>, tag: String): Episodes {
            val episodes = list.map { ep ->
                DispatcharrVODEpisode(
                    id = ep.ratingKey.hashCode(),
                    uuid = ServerKeys.videoId(ep.ratingKey),
                    title = ep.title,
                    seasonNumber = ep.season,
                    episodeNumber = ep.episode,
                    plot = ep.summary,
                    durationSecs = (ep.durationMs / 1000).toInt().takeIf { it > 0 },
                    movieImage = ep.thumb?.let { ServerKeys.poster(tag, it) },
                )
            }
            val progress = list.mapNotNull { ep -> progressRow(seriesId, ep, tag) }
            return Episodes(episodes, progress)
        }

        /** The server's position in one episode as a progress row; null when it was never played. */
        fun progressRow(seriesId: Int, ep: ServerItem, tag: String): WatchProgressEntity? {
            if (ep.viewOffsetMs <= 0 && ep.viewCount <= 0) return null
            // Part way through again after a full watch counts as part way through.
            val finished = ep.viewOffsetMs <= 0
            return WatchProgressEntity(
                videoId = ServerKeys.videoId(ep.ratingKey),
                title = ep.title,
                posterUrl = ep.thumb?.let { ServerKeys.poster(tag, it) },
                positionMs = if (finished) ep.durationMs else ep.viewOffsetMs,
                durationMs = ep.durationMs,
                // A watched episode the server gives no time for still counts, as the oldest.
                updatedAt = (ep.lastViewedAt * 1000).coerceAtLeast(1),
                vodType = "episode",
                seriesId = seriesId.toString(),
                seasonNumber = ep.season ?: 0,
                episodeNumber = ep.episode ?: 0,
                isFinished = finished,
            )
        }

        /** An episode just marked watched on the page, drawn so until the server is read again. */
        fun watchedRow(seriesId: Int, ep: DispatcharrVODEpisode, nowMs: Long): WatchProgressEntity {
            val durationMs = (ep.durationSecs ?: 0) * 1000L
            return WatchProgressEntity(
                videoId = ep.uuid,
                title = ep.displayName,
                posterUrl = ep.stillImageUrl,
                positionMs = durationMs,
                durationMs = durationMs,
                updatedAt = nowMs,
                vodType = "episode",
                seriesId = seriesId.toString(),
                seasonNumber = ep.seasonNumber ?: 0,
                episodeNumber = ep.episodeNumber ?: 0,
                isFinished = true,
            )
        }

        /**
         * This device's rows and the server's, one per episode: the newer one, so a play or a mark
         * here shows at once, and one made on another device shows once the server has it.
         */
        fun merge(local: List<WatchProgressEntity>, server: List<WatchProgressEntity>): List<WatchProgressEntity> {
            if (server.isEmpty()) return local
            val byId = LinkedHashMap<String, WatchProgressEntity>()
            (server + local).forEach { row ->
                val held = byId[row.videoId]
                if (held == null || row.updatedAt >= held.updatedAt) byId[row.videoId] = row
            }
            return byId.values.toList()
        }
    }
}
