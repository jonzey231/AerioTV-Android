package com.aeriotv.android.feature.mediaserver

/**
 * What a play button says, so a title page always shows where playing it will come from. A server
 * button names the server its title is on ([nameOf]); Plex titles read exactly as they always have.
 */
object PlayLabels {
    /** The name of the server a title key (global key, movie id or player id) belongs to. */
    fun nameOf(key: String?): String {
        val ratingKey = key?.let {
            com.aeriotv.android.core.media.ServerKeys.movieRatingKey(it)
                ?: com.aeriotv.android.core.media.ServerKeys.videoRatingKey(it) ?: it
        }
        return ratingKey?.let { com.aeriotv.android.core.media.server.ServerRef.kindOf(it)?.label }
            ?: com.aeriotv.android.core.media.server.ServerKind.PLEX.label
    }

    fun playlist(plain: String): String = "$plain from Playlist"

    /** [plain] ("Resume S2 E4") from the server [name]: a show only a server has. */
    fun fromServer(plain: String, name: String): String = "$plain from $name"

    fun server(resuming: Boolean, name: String = nameOf(null)): String = if (resuming) "Resume from $name" else "Play from $name"

    /** A show's button on the server's side names the episode, as the playlist's does. */
    fun serverEpisode(resuming: Boolean, season: Int?, episode: Int?, name: String = nameOf(null)): String =
        "${if (resuming) "Resume" else "Play"} S${season ?: 0} E${episode ?: 0} from $name"

    /** Whether a Continue Watching entry is the server's own title (a movie id or a player id). */
    fun isServer(videoId: String): Boolean =
        com.aeriotv.android.core.media.ServerKeys.movieRatingKey(videoId) != null ||
            com.aeriotv.android.core.media.ServerKeys.videoRatingKey(videoId) != null

    /**
     * A Continue Watching entry's play action. With a media server or request server set up
     * ([named]) it says where it plays from; without one there is only the playlist to name.
     */
    fun continueWatching(videoId: String, resuming: Boolean, named: Boolean): String = when {
        isServer(videoId) -> server(resuming, nameOf(videoId))
        named -> playlist(if (resuming) "Resume" else "Play")
        else -> if (resuming) "Resume" else "Play"
    }

    /** Its start-over action, named the same way. */
    fun fromBeginning(videoId: String, named: Boolean): String = when {
        isServer(videoId) -> "Play from Beginning on ${nameOf(videoId)}"
        named -> "Play from Beginning in Playlist"
        else -> "Play from Beginning"
    }

    /** For a show reached from the other source: these open its episodes, they do not start one. */
    const val PLAYLIST_EPISODES = "Episodes in Playlist"
    fun serverEpisodes(name: String = nameOf(null)): String = "Episodes on $name"
}
