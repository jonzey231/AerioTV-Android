package com.aeriotv.android.core.media.emby

import com.aeriotv.android.core.media.server.UserMediaSession
import com.aeriotv.android.core.media.server.ServerPlays
import com.aeriotv.android.core.media.server.ServerKind
import com.aeriotv.android.core.media.server.ServerRoute

/**
 * [UserMediaSession] for an Emby server signed in as [userId]. [serverId] is the server's
 * [ServerKind.tag], which is also the tag of its titles.
 */
class EmbyMediaSession(
    private val client: EmbyClient,
    private val base: String,
    private val token: String,
    private val userId: String,
    override val serverId: String,
    override val libraryKeys: Set<String>?,
    override val route: ServerRoute,
    plays: EmbyPlays = EmbyPlays(),
) : UserMediaSession(plays) {
    override val kind: ServerKind get() = ServerKind.EMBY

    /** Emby has no paid tier for playing away from home. */
    override val serverHasPass: Boolean get() = true

    override suspend fun libraries() = client.libraries(base, token, userId)
    override suspend fun libraryPage(libraryKey: String, start: Int, size: Int) =
        client.libraryPage(base, token, userId, libraryKey, start, size)
    override suspend fun item(ratingKey: String) = client.item(base, token, userId, ratingKey)
    override suspend fun episodes(showKey: String) = client.episodes(base, token, userId, showKey)
    override suspend fun onDeck() = client.onDeck(base, token, userId)
    override suspend fun recentlyAdded(libraryKey: String, movies: Boolean) =
        client.recentlyAdded(base, token, userId, libraryKey, movies)
    override suspend fun introMarker(ratingKey: String) = client.introMarker(base, token, userId, ratingKey)

    override suspend fun sendPlaying(ratingKey: String, play: ServerPlays.Play, positionMs: Long, paused: Boolean) =
        client.playing(base, token, ratingKey, play.id, positionMs, paused, play.transcoding)
    override suspend fun sendProgress(ratingKey: String, play: ServerPlays.Play, positionMs: Long, paused: Boolean) =
        client.progress(base, token, ratingKey, play.id, positionMs, paused, play.transcoding)
    override suspend fun sendStopped(ratingKey: String, play: ServerPlays.Play, positionMs: Long) =
        client.stopped(base, token, ratingKey, play.id, positionMs, play.transcoding)
    override suspend fun sendStopEncoding(play: ServerPlays.Play) = client.stopEncoding(base, token, play.id)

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
        EmbyPlayback.fixFor(errorCode, httpStatus, alreadyTranscoding)
}

typealias EmbyPlays = com.aeriotv.android.core.media.server.ServerPlays
