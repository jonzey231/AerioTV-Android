package com.aeriotv.android.core.media.plex

import androidx.media3.common.PlaybackException
import com.aeriotv.android.core.media.server.ServerItem
import com.aeriotv.android.core.media.server.ServerRoute
import com.aeriotv.android.core.media.server.ServerFix

object PlexPlayback {
    /**
     * [errorCode] is the player's, [httpStatus] the server's answer when there was one (else 0).
     * Null means the usual playback error card is right. The transcode is tried once: if it also
     * fails, or the title was already being converted, the usual card shows.
     */
    fun fixFor(errorCode: Int, httpStatus: Int, route: ServerRoute?, alreadyTranscoding: Boolean): ServerFix? = when {
        httpStatus == 401 || httpStatus == 403 -> Explain(route)
        alreadyTranscoding -> null
        errorCode in CANNOT_PLAY_HERE -> ServerFix.UseTranscode
        else -> null
    }

    private fun Explain(route: ServerRoute?): ServerFix.Explain = ServerFix.Explain(
        if (route == ServerRoute.REMOTE || route == ServerRoute.RELAY) {
            "Plex would not play this away from home. It needs a Plex Pass or Remote Watch Pass."
        } else {
            "Plex would not play this title. Check that this account can watch it on this server."
        },
    )

    /** Containers, codecs and formats this device cannot decode. A network failure is not one. */
    private val CANNOT_PLAY_HERE = setOf(
        PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED,
        PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED,
        PlaybackException.ERROR_CODE_DECODER_INIT_FAILED,
        PlaybackException.ERROR_CODE_DECODER_QUERY_FAILED,
        PlaybackException.ERROR_CODE_DECODING_FAILED,
        PlaybackException.ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES,
        PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED,
        PlaybackException.ERROR_CODE_AUDIO_TRACK_INIT_FAILED,
    )
}

/** Which episode a show's Play button starts, so nobody has to scroll for it. */
object ServerNextEpisode {
    /** The result is the episode and whether it continues part way. Null when there are none. */
    fun pick(episodes: List<ServerItem>): Pair<ServerItem, Boolean>? {
        if (episodes.isEmpty()) return null
        val ordered = episodes.sortedWith(compareBy({ it.season ?: 0 }, { it.episode ?: 0 }))
        // Part way through the most recently played one wins.
        ordered.filter { it.viewOffsetMs > 0 && it.viewCount == 0 }.maxByOrNull { it.lastViewedAt }
            ?.let { return it to true }
        // Otherwise the first unwatched one after the last watched; the very first for a new show.
        val lastWatched = ordered.indexOfLast { it.viewCount > 0 }
        val next = ordered.drop(lastWatched + 1).firstOrNull { it.viewCount == 0 }
            ?: ordered.firstOrNull { it.viewCount == 0 }
            ?: ordered.first()
        return next to false
    }
}
