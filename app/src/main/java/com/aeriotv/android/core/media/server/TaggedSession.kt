package com.aeriotv.android.core.media.server

/**
 * A session as the rest of the app sees it: every title key going in or coming out is a
 * [ServerRef] global key, so callers never mix one server's keys with another's. [inner] only ever
 * sees its own rating keys. For Plex the two are the same, so nothing about Plex changes.
 *
 * Thumbs and part keys stay the server's own: they are only ever handed back to this session
 * ([posterUrl], [playbackUrl]), and a stored poster reference carries [tag] beside its thumb.
 */
class TaggedSession(val inner: MediaServerSession) : MediaServerSession by inner {
    /** The [ServerRef] tag of this server's titles. */
    val tag: String = ServerRef.tag(inner)

    /** The name people see for this server, such as "Plex". */
    val label: String get() = inner.kind.label

    /** Plex keys are already global: its results pass through as they are, with no copies made. */
    private val plex = tag == ServerRef.PLEX_TAG

    /** The global key of one of this server's own rating keys. */
    fun global(ratingKey: String): String = ServerRef.global(tag, ratingKey)

    /** This server's own rating key inside a global key of its own. */
    private fun local(key: String): String {
        require(ServerRef.tagOf(key) == tag) { "a key of another server" }
        return ServerRef.local(key)
    }

    /** Whether [key] is one of this server's titles. */
    fun owns(key: String): Boolean = ServerRef.tagOf(key) == tag

    private fun ServerItem.global(): ServerItem = copy(
        ratingKey = global(ratingKey),
        showKey = showKey?.let { global(it) },
    )

    private fun List<ServerItem>.globalAll(): List<ServerItem> = if (plex) this else map { it.global() }

    override suspend fun libraryPage(libraryKey: String, start: Int, size: Int): ServerPage? =
        inner.libraryPage(libraryKey, start, size)?.let { page -> if (plex) page else page.copy(items = page.items.map { it.global() }) }

    override suspend fun item(ratingKey: String): ServerItem? = inner.item(local(ratingKey))?.let { if (plex) it else it.global() }

    override suspend fun episodes(showKey: String): List<ServerItem>? = inner.episodes(local(showKey))?.globalAll()

    override suspend fun onDeck(): List<ServerItem>? = inner.onDeck()?.globalAll()

    override suspend fun recentlyAdded(libraryKey: String, movies: Boolean): List<ServerItem>? =
        inner.recentlyAdded(libraryKey, movies)?.globalAll()

    override suspend fun introMarker(ratingKey: String): Pair<Long, Long>? = inner.introMarker(local(ratingKey))

    override suspend fun timeline(ratingKey: String, state: String, positionMs: Long, durationMs: Long): Boolean =
        inner.timeline(local(ratingKey), state, positionMs, durationMs)

    override suspend fun markWatched(ratingKey: String, watched: Boolean): Boolean = inner.markWatched(local(ratingKey), watched)

    override suspend fun finished(ratingKey: String, durationMs: Long) = inner.finished(local(ratingKey), durationMs)

    override suspend fun endTranscode(ratingKey: String) = inner.endTranscode(local(ratingKey))

    override fun transcodeUrl(ratingKey: String, maxKbps: Int): String = inner.transcodeUrl(local(ratingKey), maxKbps)

    override suspend fun favorites(): List<ServerItem>? = inner.favorites()?.globalAll()

    override suspend fun setFavorite(ratingKey: String, on: Boolean): Boolean = inner.setFavorite(local(ratingKey), on)
}
