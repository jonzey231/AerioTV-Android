package com.aeriotv.android.core.media.server

/** What any media server offers, in the app's own words. Each server type fills these in. */

enum class ServerLibraryType { MOVIE, SHOW }

data class ServerLibrary(val key: String, val title: String, val type: ServerLibraryType)

enum class ServerItemType { MOVIE, SHOW, EPISODE }

/**
 * A movie, show or episode. [ratingKey] is the server's id for it. [partKey] is the server path of
 * the file to play, present on movies and episodes.
 */
data class ServerItem(
    val ratingKey: String,
    val type: ServerItemType,
    val title: String,
    val year: Int?,
    val thumb: String?,
    val summary: String?,
    val partKey: String?,
    val season: Int?,
    val episode: Int?,
    val tmdbId: String? = null,
    val durationMs: Long = 0,
    /** Where this account stopped; 0 when not part way through. */
    val viewOffsetMs: Long = 0,
    val viewCount: Int = 0,
    /** When this account last played it, in seconds. */
    val lastViewedAt: Long = 0,
    /** For an episode: the show it belongs to. */
    val showKey: String? = null,
    val showTitle: String? = null,
    val showThumb: String? = null,
    /** When the server added it, in seconds. */
    val addedAt: Long = 0,
)

data class ServerPage(val items: List<ServerItem>, val totalSize: Int)

/** How the server is being reached. */
enum class ServerRoute { LOCAL, REMOTE, RELAY }

/** What to do when the player cannot play a title straight from the server. */
sealed interface ServerFix {
    /** Ask the server for a stream this device can play. */
    data object UseTranscode : ServerFix

    /** The server said no; [text] tells the person why in plain words. */
    data class Explain(val text: String) : ServerFix
}
