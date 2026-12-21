package com.aeriotv.android.core.media

import com.aeriotv.android.core.media.server.ServerRef

/**
 * How a title only a server has is named in the library, so the screens that open a movie or a
 * show by id can tell it from a playlist one. Movies are addressed by a text id and shows by a
 * number, hence the two forms. Every function here takes or returns a [ServerRef] global key.
 *
 * A Plex title keeps the forms it always had ("plex:<key>", "plex://<key>", "-<key>",
 * "plex-thumb:<thumb>"), so nothing stored before more servers could be signed in moves. Another
 * server's title uses "ms:<key>", "ms://<key>", an id from [ServerAliases] and
 * "ms-thumb:<tag>:<thumb>". Both forms are read forever.
 */
object ServerKeys {
    private const val MOVIE = "plex:"
    private const val THUMB = "plex-thumb:"
    private const val VIDEO = "plex://"
    private const val OTHER_MOVIE = "ms:"
    private const val OTHER_THUMB = "ms-thumb:"
    private const val OTHER_VIDEO = "ms://"

    private fun isPlex(key: String) = ServerRef.tagOf(key) == ServerRef.PLEX_TAG

    fun movieId(ratingKey: String): String = (if (isPlex(ratingKey)) MOVIE else OTHER_MOVIE) + ratingKey

    /** The player's id for a server title, so its progress stays on the server. */
    fun videoId(ratingKey: String): String = (if (isPlex(ratingKey)) VIDEO else OTHER_VIDEO) + ratingKey

    fun videoRatingKey(videoId: String): String? = when {
        videoId.startsWith(VIDEO) -> videoId.removePrefix(VIDEO)
        videoId.startsWith(OTHER_VIDEO) -> videoId.removePrefix(OTHER_VIDEO)
        else -> null
    }

    /**
     * The series id of a show only the server has. A Plex show is "-<ratingKey>"; any other show
     * (or a Plex key too large or not a number) has the id [ServerAliases] gave it, null until then.
     */
    // Plex rating keys are a server's own sequential ids, far below ServerAliases.BASE (a billion);
    // a Plex show at or above it would have no series id, and is not expected to exist.
    fun seriesId(ratingKey: String): Int? {
        if (isPlex(ratingKey)) {
            ratingKey.toIntOrNull()?.takeIf { it in 1 until ServerAliases.BASE }?.let { return -it }
        }
        return ServerAliases.seriesId(ratingKey)
    }

    fun movieRatingKey(movieId: String): String? = when {
        movieId.startsWith(MOVIE) -> movieId.removePrefix(MOVIE)
        movieId.startsWith(OTHER_MOVIE) -> movieId.removePrefix(OTHER_MOVIE)
        else -> null
    }

    /** The show a server series id names; null for a playlist id, or an alias not loaded yet. */
    fun seriesRatingKey(seriesId: Int): String? {
        if (seriesId >= 0) return null
        val n = -seriesId.toLong()
        return if (n < ServerAliases.BASE) n.toString() else ServerAliases.key(seriesId)
    }

    /** Whether a series id names a server show (every one is negative), with no lookup. */
    fun isServerSeries(seriesId: Int): Boolean = seriesId < 0

    /**
     * True for a watchlist or hidden-title key ("m:<id>" or "s:<id>") that names a title only a
     * server has. Such a title never goes into Dispatcharr Sync or Google Drive rows: an app without
     * the media server feature would show it as a blank tile. It stays on this device, and a
     * watchlisted Plex one also rides the account's Plex watchlist. Decided by form alone, so a key
     * is recognized before any lookup has loaded.
     */
    fun isServerMark(key: String): Boolean = when {
        key.startsWith("m:") -> movieRatingKey(key.substring(2)) != null
        key.startsWith("s:") -> key.substring(2).toIntOrNull()?.let(::isServerSeries) == true
        else -> false
    }

    /** A stored poster reference for [thumb] on the server tagged [tag]. Holds no address or token. */
    fun poster(tag: String, thumb: String): String =
        if (tag == ServerRef.PLEX_TAG) THUMB + thumb else "$OTHER_THUMB$tag:$thumb"

    /** The server tag and thumb inside a poster reference; null for any other image. */
    fun posterRef(model: String): Pair<String, String>? = when {
        model.startsWith(THUMB) -> ServerRef.PLEX_TAG to model.removePrefix(THUMB)
        model.startsWith(OTHER_THUMB) -> model.removePrefix(OTHER_THUMB).let { rest ->
            val tag = rest.substringBefore(':', "")
            if (tag.isEmpty()) null else tag to rest.substringAfter(':')
        }
        else -> null
    }
}
