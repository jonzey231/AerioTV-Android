package com.aeriotv.android.core.media.jellyfin

import com.aeriotv.android.core.media.server.MediaServerSession
import com.aeriotv.android.core.media.server.ServerKind
import com.aeriotv.android.core.media.server.ServerPlayback
import com.aeriotv.android.core.media.server.ServerPlays
import com.aeriotv.android.core.media.server.ServerRoute

/**
 * [MediaServerSession] for a Jellyfin server signed in as [userId]. [serverId] is the server's
 * [ServerKind.tag], which is also the tag of its titles.
 *
 * Progress: the app reports Plex's way, a "playing" or "paused" state every few seconds and
 * "stopped" at the end. Jellyfin wants a start, then progress, then a stop, all under one play
 * session id; this session keeps one per title being played and makes the calls.
 */
class JellyfinMediaSession(
    private val client: JellyfinClient,
    private val base: String,
    private val token: String,
    private val userId: String,
    override val serverId: String,
    override val libraryKeys: Set<String>?,
    override val route: ServerRoute,
    /** Kept by the provider: the app asks for a session per report, and play sessions span them. */
    private val plays: ServerPlays = ServerPlays(),
) : MediaServerSession {
    override val kind: ServerKind get() = ServerKind.JELLYFIN

    /** Jellyfin has no paid tier. */
    override val serverHasPass: Boolean get() = true

    override suspend fun libraries() = client.libraries(base, token, userId)
    override suspend fun libraryPage(libraryKey: String, start: Int, size: Int) =
        client.libraryPage(base, token, userId, libraryKey, start, size)
    override suspend fun item(ratingKey: String) = client.item(base, token, userId, ratingKey)
    override suspend fun episodes(showKey: String) = client.episodes(base, token, userId, showKey)
    override suspend fun onDeck() = client.onDeck(base, token, userId)
    override suspend fun recentlyAdded(libraryKey: String, movies: Boolean) =
        client.recentlyAdded(base, token, userId, libraryKey, movies)
    override suspend fun introMarker(ratingKey: String) = client.introMarker(base, token, ratingKey)

    override suspend fun timeline(ratingKey: String, state: String, positionMs: Long, durationMs: Long): Boolean {
        val paused = state == "paused"
        val play = plays.of(ratingKey)
        if (state == "stopped") {
            // A stop with no start (a report held while the server was away) opens one first: 10.11
            // keeps the position without it, but not that the title was just played.
            if (!play.started) {
                if (!client.playing(base, token, ratingKey, play.id, positionMs, paused = true, play.transcoding)) return false
                play.started = true
            }
            val ok = client.stopped(base, token, ratingKey, play.id, positionMs)
            if (ok) {
                plays.end(ratingKey)
                if (play.transcoding) client.stopEncoding(base, token, play.id)
            }
            return ok
        }
        if (play.started) return client.progress(base, token, ratingKey, play.id, positionMs, paused, play.transcoding)
        return client.playing(base, token, ratingKey, play.id, positionMs, paused, play.transcoding).also { if (it) play.started = true }
    }

    override suspend fun markWatched(ratingKey: String, watched: Boolean) =
        client.markWatched(base, token, userId, ratingKey, watched)

    override suspend fun favorites() = client.favorites(base, token, userId)

    override suspend fun setFavorite(ratingKey: String, on: Boolean) = client.setFavorite(base, token, userId, ratingKey, on)

    override fun playbackUrl(partKey: String) = client.playbackUrl(base, partKey)

    /** The stream's play session is the one the reports use, so stopping ends the transcode too. */
    override fun transcodeUrl(ratingKey: String, maxKbps: Int): String {
        val play = plays.of(ratingKey).also { it.transcoding = true }
        return client.transcodeUrl(base, ratingKey, play.id, maxKbps)
    }

    override fun posterUrl(thumb: String, width: Int) = client.posterUrl(base, thumb, width)
    override fun playbackHeaders() = client.headers(token)
    override fun fixFor(errorCode: Int, httpStatus: Int, alreadyTranscoding: Boolean) =
        ServerPlayback.fixFor(kind, errorCode, httpStatus, alreadyTranscoding)
}
