package com.aeriotv.android.core.media.state

import com.aeriotv.android.core.data.db.dao.MediaServerDao.ServerStartedRow
import com.aeriotv.android.core.media.ServerKeys

/** One partly watched movie from the media server, as Continue Watching shows it. */
data class ServerStarted(
    val row: ServerStartedRow,
    /** The movie's id in the app: the playlist copy when there is one, else the server's own. */
    val movieId: String,
    val onlyOnServer: Boolean,
)

/** An entry Continue Watching holds from this app: when it was watched, and the episode for a show. */
data class ListedHere(val watchedAtMs: Long, val season: Int? = null, val episode: Int? = null)

object ServerContinue {
    /** A play here reaches the server moments later, and clocks differ: only this much newer is another play. */
    private const val NEWER_BY_MS = 120_000L

    private fun newer(lastViewedSec: Long, here: ListedHere) = lastViewedSec * 1000 > here.watchedAtMs + NEWER_BY_MS

    /**
     * The server's partly watched movies that Continue Watching does not already hold, or that were
     * watched elsewhere since. The entry returned replaces this app's, by the same id;
     * [alreadyListed] are this app's, by id.
     */
    fun choose(started: List<ServerStartedRow>, alreadyListed: Map<String, ListedHere>): List<ServerStarted> =
        started.mapNotNull { row ->
            val linked = row.linkedItemKey
            val id = linked ?: ServerKeys.movieId(row.ratingKey)
            if (alreadyListed[id]?.let { !newer(row.lastViewedAt, it) } == true) null else ServerStarted(row, id, onlyOnServer = linked == null)
        }.distinctBy { it.movieId }

    /**
     * One entry per show: the episode most recently played. A show also in the playlist that
     * Continue Watching already holds from this app is left out, unless another episode was watched
     * elsewhere since; that one then replaces this app's ([alreadyListed] is by series id).
     */
    fun chooseEpisodes(started: List<ServerStartedEpisode>, alreadyListed: Map<String, ListedHere>): List<ServerStartedEpisode> =
        started.filter {
            val here = alreadyListed[it.seriesId] ?: return@filter true
            (it.season != here.season || it.episode != here.episode) && newer(it.lastViewedAt, here)
        }
            .sortedByDescending { it.lastViewedAt }
            .distinctBy { it.showKey }
}

/** An episode partly watched on the media server. */
data class ServerStartedEpisode(
    val episodeKey: String,
    val showKey: String,
    val showTitle: String,
    val showThumb: String?,
    val season: Int?,
    val episode: Int?,
    val viewOffsetMs: Long,
    val durationMs: Long,
    val lastViewedAt: Long,
    /** The playlist's id for the same show, when it has one. */
    val linkedSeriesKey: String?,
) {
    /** The show's id in the app: the playlist copy when there is one, else the server's own. */
    val seriesId: String get() = linkedSeriesKey ?: ServerKeys.seriesId(showKey)?.toString() ?: showKey
}
