package com.aeriotv.android.core.media.server

/**
 * A media server that answered, ready for requests. This is all the library, playback and watch
 * code knows about a server, so another server type only has to implement it (and its sign-in).
 * Reading calls return null when the server did not answer.
 */
interface MediaServerSession {
    /**
     * The server's own id. A server kind other than Plex starts it with its tag prefix (for example
     * "emby-") and never puts a colon in it: it is also the tag in [ServerRef] keys.
     */
    val serverId: String

    val kind: ServerKind

    /** The libraries the person chose, or null for all of them. */
    val libraryKeys: Set<String>?
    val route: ServerRoute

    /** Whether the server can play away from home without the viewer paying for it. */
    val serverHasPass: Boolean

    suspend fun libraries(): List<ServerLibrary>?
    suspend fun libraryPage(libraryKey: String, start: Int, size: Int): ServerPage?
    suspend fun item(ratingKey: String): ServerItem?
    suspend fun episodes(showKey: String): List<ServerItem>?

    /** What the account is part way through or due to watch next. */
    suspend fun onDeck(): List<ServerItem>?

    /** The latest additions to a library: movies, or for a show library its episodes. */
    suspend fun recentlyAdded(libraryKey: String, movies: Boolean): List<ServerItem>?

    /** Start and end of the intro in milliseconds, when the server has marked one. */
    suspend fun introMarker(ratingKey: String): Pair<Long, Long>?

    suspend fun timeline(ratingKey: String, state: String, positionMs: Long, durationMs: Long): Boolean
    suspend fun markWatched(ratingKey: String, watched: Boolean): Boolean

    /**
     * Playback of a title that was watched to the end has stopped. [markWatched] says it was seen; this
     * closes what the server still holds open for it. Nothing to do where the server keeps nothing.
     */
    suspend fun finished(ratingKey: String, durationMs: Long) = Unit

    /** The player went back to the original file or closed: the server can stop preparing a stream for it. */
    suspend fun endTranscode(ratingKey: String) = Unit

    /**
     * The account's favorite movies and shows, which the app shows as its watchlist; null when this
     * server keeps no watchlist of its own (Plex's lives on plex.tv, see `PlexWatchlist`) or did not
     * answer.
     */
    suspend fun favorites(): List<ServerItem>? = null

    /** Marks a title a favorite, or not. False when it was not done or the server has no favorites. */
    suspend fun setFavorite(ratingKey: String, on: Boolean): Boolean = false

    /** Address of the original file. Send [playbackHeaders] with it. */
    fun playbackUrl(partKey: String): String

    /** A stream the server prepares for this device, at no more than [maxKbps]. */
    fun transcodeUrl(ratingKey: String, maxKbps: Int): String

    /** Address of a poster scaled by the server. */
    fun posterUrl(thumb: String, width: Int): String
    fun playbackHeaders(): Map<String, String>

    /** What to do about a playback error; null leaves it to the usual error card. */
    fun fixFor(errorCode: Int, httpStatus: Int, alreadyTranscoding: Boolean): ServerFix?
}
