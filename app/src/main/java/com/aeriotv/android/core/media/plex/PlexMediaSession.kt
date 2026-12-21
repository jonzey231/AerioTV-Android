package com.aeriotv.android.core.media.plex

import com.aeriotv.android.core.media.server.MediaServerSession
import com.aeriotv.android.core.media.server.ServerKind
import com.aeriotv.android.core.media.server.ServerRoute

/** [MediaServerSession] for a Plex server. [token] is the one for this server, not the account's. */
class PlexMediaSession(
    private val client: PlexClient,
    private val link: PlexLink,
    private val token: String,
    override val serverId: String,
    override val libraryKeys: Set<String>?,
) : MediaServerSession {
    override val kind: ServerKind get() = ServerKind.PLEX
    override val route: ServerRoute get() = PlexAccess.route(link.connection)
    override val serverHasPass: Boolean get() = link.serverHasPass

    override suspend fun libraries() = client.libraries(link, token)
    override suspend fun libraryPage(libraryKey: String, start: Int, size: Int) =
        client.libraryPage(link, token, libraryKey, start, size)
    override suspend fun item(ratingKey: String) = client.item(link, token, ratingKey)
    override suspend fun episodes(showKey: String) = client.episodes(link, token, showKey)
    override suspend fun onDeck() = client.onDeck(link, token)
    override suspend fun recentlyAdded(libraryKey: String, movies: Boolean) =
        client.recentlyAdded(link, token, libraryKey, movies)
    override suspend fun introMarker(ratingKey: String) = client.introMarker(link, token, ratingKey)

    override suspend fun timeline(ratingKey: String, state: String, positionMs: Long, durationMs: Long) =
        client.timeline(link, token, ratingKey, state, positionMs, durationMs)
    override suspend fun markWatched(ratingKey: String, watched: Boolean) =
        client.markWatched(link, token, ratingKey, watched)

    override fun playbackUrl(partKey: String) = client.playbackUrl(link, partKey)
    override fun transcodeUrl(ratingKey: String, maxKbps: Int) =
        client.transcodeUrl(link, ratingKey, java.util.UUID.randomUUID().toString(), maxKbps)
    override fun posterUrl(thumb: String, width: Int) = client.posterUrl(link, thumb, width)
    override fun playbackHeaders() = client.playbackHeaders(token)
    override fun fixFor(errorCode: Int, httpStatus: Int, alreadyTranscoding: Boolean) =
        PlexPlayback.fixFor(errorCode, httpStatus, route, alreadyTranscoding)
}
