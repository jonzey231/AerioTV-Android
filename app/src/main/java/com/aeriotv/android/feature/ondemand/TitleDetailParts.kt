package com.aeriotv.android.feature.ondemand

import androidx.compose.runtime.Composable
import com.aeriotv.android.feature.detail.DetailAction
import com.aeriotv.android.feature.detail.DetailCopy
import com.aeriotv.android.feature.detail.DetailIcon
import com.aeriotv.android.feature.detail.DetailPlay
import com.aeriotv.android.feature.detail.DetailRequestParts
import com.aeriotv.android.feature.detail.DetailStatus
import com.aeriotv.android.feature.mediaserver.LocalOpenServerRoute
import com.aeriotv.android.feature.mediaserver.PlayLabels
import com.aeriotv.android.feature.mediaserver.SeerrRoutes
import com.aeriotv.android.feature.mediaserver.ServerRoutes
import com.aeriotv.android.feature.mediaserver.rememberRequestOffer
import com.aeriotv.android.feature.mediaserver.rememberServerCopies
import com.aeriotv.android.feature.mediaserver.rememberNextServerEpisodes
import com.aeriotv.android.feature.mediaserver.rememberOtherServerCopies

/** What a playlist title's page offers, the same on the phone and on TV. */
internal class TitleDetailParts(
    val badges: List<String>,
    val plays: List<DetailPlay>,
    val actions: List<DetailAction>,
    val status: DetailStatus?,
)

/** Ways out of the page that only the screen can take. Null hides the action. */
internal class TitleDetailCallbacks(
    val onToggleWatchlist: () -> Unit,
    val onTrailer: (() -> Unit)?,
    val onTmdb: (() -> Unit)?,
    val onVersion: Pair<String, () -> Unit>?,
    val onRemoveContinue: (() -> Unit)?,
)

/**
 * A movie's buttons and badges, for a playlist movie and for one only a media server has alike, so
 * every movie gets the same page. [positionMs] and [durationMs] describe a resume, when [resuming].
 * [serverKey]: the movie's key when only a server has it; Play then plays from that server.
 */
@Composable
internal fun rememberMovieDetailParts(
    uuid: String,
    tmdbId: String?,
    title: String,
    year: Int?,
    resuming: Boolean,
    positionMs: Long,
    durationMs: Long,
    inWatchlist: Boolean,
    onPlay: (fromStart: Boolean) -> Unit,
    callbacks: TitleDetailCallbacks,
    serverKey: String? = null,
): TitleDetailParts {
    val open = LocalOpenServerRoute.current
    val serverOnly = serverKey != null
    // No id is passed for the side not in use, so it reads nothing (and a server movie never links to itself).
    val linked = rememberServerCopies("m", uuid, tmdbId.takeUnless { serverOnly })
    val others = rememberOtherServerCopies("m", tmdbId.takeIf { serverOnly }, serverKey.orEmpty())
    val serverKeys = if (serverOnly) others else linked
    val offer = rememberRequestOffer("m", uuid, tmdbId, title, year).takeUnless { serverOnly }
    val request = DetailRequestParts.of(offer?.action, System.currentTimeMillis()) {
        offer?.let { open(SeerrRoutes.title(it.tmdbId, true)) }
    }
    val plays = listOfNotNull(
        DetailPlay(
            label = if (serverKey != null) PlayLabels.server(resuming, PlayLabels.nameOf(serverKey))
            else PlayLabels.playlist(if (resuming) "Resume" else "Play"),
            detail = if (resuming) DetailCopy.timeLeft(positionMs, durationMs) else null,
            progress = if (resuming) DetailCopy.progress(positionMs, durationMs) else null,
        ) { onPlay(false) },
    ) + serverKeys.map { key -> DetailPlay(PlayLabels.server(resuming = false, PlayLabels.nameOf(key))) { open(ServerRoutes.play(key)) } }
    return TitleDetailParts(
        badges = listOfNotNull(
            DetailCopy.sourceBadge(onServer = serverOnly || linked.isNotEmpty(), inPlaylist = !serverOnly),
            request.badge,
        ),
        plays = plays,
        actions = titleActions(inWatchlist, startOver = if (resuming) ({ onPlay(true) }) else null, request.action, callbacks),
        status = request.status,
    )
}

/** The actions every playlist title page offers, in the order they appear. */
internal fun titleActions(
    inWatchlist: Boolean,
    startOver: (() -> Unit)?,
    request: DetailAction?,
    callbacks: TitleDetailCallbacks,
): List<DetailAction> = listOfNotNull(
    DetailAction(
        label = if (inWatchlist) "On Watchlist" else "Watchlist",
        icon = if (inWatchlist) DetailIcon.WATCHLIST_ON else DetailIcon.WATCHLIST_ADD,
        tvRow = true,
        onClick = callbacks.onToggleWatchlist,
    ),
    request,
    callbacks.onTrailer?.let { DetailAction("Trailer", DetailIcon.TRAILER, onClick = it) },
    startOver?.let { DetailAction("Start Over", DetailIcon.START_OVER, onClick = it) },
    callbacks.onVersion?.let { (label, click) -> DetailAction("Version: $label", DetailIcon.VERSION, onClick = click) },
    callbacks.onTmdb?.let { DetailAction("View on TMDB", DetailIcon.INFO, onClick = it) },
    callbacks.onRemoveContinue?.let { DetailAction("Remove from Continue Watching", DetailIcon.REMOVE, danger = true, onClick = it) },
)

/**
 * A show's buttons and badges, for a playlist show and for one only a media server has alike, so
 * every show gets the same page. [nextLabel] is the next episode ("Resume S2 E4"), null while the
 * episodes load. [serverShowKey]: the show's key when only a server has it; its episodes then play
 * from that server and [nextLabel] names it.
 */
@Composable
internal fun rememberSeriesDetailParts(
    seriesId: String,
    tmdbId: String?,
    title: String,
    year: Int?,
    nextLabel: String?,
    resuming: Boolean,
    inWatchlist: Boolean,
    onPlayNext: (fromStart: Boolean) -> Unit,
    callbacks: TitleDetailCallbacks,
    serverShowKey: String? = null,
    /** The playlist's next episode, so the servers' buttons name the same one. */
    playlistNext: com.aeriotv.android.core.media.plex.ServerNextEpisode.PlaylistNext? = null,
): TitleDetailParts {
    val open = LocalOpenServerRoute.current
    val serverOnly = serverShowKey != null
    // A playlist show: the servers' copies of it. A server's show: the same show on the other servers.
    // No id is passed for the side not in use, so it reads nothing (and a server show never links to itself).
    val linked = rememberServerCopies("s", seriesId, tmdbId.takeUnless { serverOnly })
    val others = rememberOtherServerCopies("s", tmdbId.takeIf { serverOnly }, serverShowKey.orEmpty())
    val serverKeys = if (serverOnly) others else linked
    val serverNext = rememberNextServerEpisodes(serverKeys, playlistNext)
    val offer = rememberRequestOffer("s", seriesId, tmdbId, title, year).takeUnless { serverOnly }
    val request = DetailRequestParts.of(offer?.action, System.currentTimeMillis()) {
        offer?.let { open(SeerrRoutes.title(it.tmdbId, false)) }
    }
    val ownLabel = nextLabel?.let { if (serverShowKey != null) PlayLabels.fromServer(it, PlayLabels.nameOf(serverShowKey)) else PlayLabels.playlist(it) }
    val plays = listOfNotNull(
        ownLabel?.let { DetailPlay(it) { onPlayNext(false) } },
    ) + serverNext.map { (episode, started) ->
        DetailPlay(PlayLabels.serverEpisode(started, episode.season, episode.episode, PlayLabels.nameOf(episode.ratingKey))) { open(ServerRoutes.play(episode.ratingKey)) }
    }
    val episodes = linked.firstOrNull()?.takeUnless { serverOnly }?.let { key ->
        DetailAction(PlayLabels.serverEpisodes(PlayLabels.nameOf(key)), DetailIcon.EPISODES) { open(ServerRoutes.item(key)) }
    }
    return TitleDetailParts(
        badges = listOfNotNull(
            DetailCopy.sourceBadge(onServer = serverOnly || linked.isNotEmpty(), inPlaylist = !serverOnly),
            request.badge,
        ),
        plays = plays,
        actions = titleActions(inWatchlist, startOver = if (resuming) ({ onPlayNext(true) }) else null, request.action, callbacks)
            .let { if (episodes == null) it else it.take(1) + episodes + it.drop(1) },
        status = request.status,
    )
}
