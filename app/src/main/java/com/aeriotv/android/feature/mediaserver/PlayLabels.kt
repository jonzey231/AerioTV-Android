package com.aeriotv.android.feature.mediaserver

/** What a play button says, so a title page always shows where playing it will come from. */
object PlayLabels {
    fun playlist(plain: String): String = "$plain from Playlist"

    fun server(resuming: Boolean): String = if (resuming) "Resume from Plex" else "Play from Plex"

    /** A show's button on the server's side names the episode, as the playlist's does. */
    fun serverEpisode(resuming: Boolean, season: Int?, episode: Int?): String =
        "${if (resuming) "Resume" else "Play"} S${season ?: 0} E${episode ?: 0} from Plex"

    /** Whether a Continue Watching entry is the server's own title (a movie id or a player id). */
    fun isServer(videoId: String): Boolean =
        com.aeriotv.android.core.media.ServerKeys.movieRatingKey(videoId) != null ||
            com.aeriotv.android.core.media.ServerKeys.videoRatingKey(videoId) != null

    /**
     * A Continue Watching entry's play action. With a media server or request server set up
     * ([named]) it says where it plays from; without one there is only the playlist to name.
     */
    fun continueWatching(videoId: String, resuming: Boolean, named: Boolean): String = when {
        isServer(videoId) -> server(resuming)
        named -> playlist(if (resuming) "Resume" else "Play")
        else -> if (resuming) "Resume" else "Play"
    }

    /** Its start-over action, named the same way. */
    fun fromBeginning(videoId: String, named: Boolean): String = when {
        isServer(videoId) -> "Play from Beginning on Plex"
        named -> "Play from Beginning in Playlist"
        else -> "Play from Beginning"
    }

    /** For a show reached from the other source: these open its episodes, they do not start one. */
    const val PLAYLIST_EPISODES = "Episodes in Playlist"
    const val SERVER_EPISODES = "Episodes on Plex"
}
