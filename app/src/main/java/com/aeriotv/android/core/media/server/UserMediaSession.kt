package com.aeriotv.android.core.media.server

/**
 * How a server with its own users is told what is playing. The app reports Plex's way: "playing" or
 * "paused" every few seconds and "stopped" at the end. Emby and Jellyfin want a start, then progress,
 * then a stop, all under one play session id, and a server left without the stop keeps converting the
 * video for nobody. The calls themselves are each server's own.
 */
abstract class UserMediaSession(
    /** Kept by the provider: the app asks for a session per report, and play sessions span them. */
    protected val plays: ServerPlays,
) : MediaServerSession {
    protected abstract suspend fun sendPlaying(ratingKey: String, play: ServerPlays.Play, positionMs: Long, paused: Boolean): Boolean
    protected abstract suspend fun sendProgress(ratingKey: String, play: ServerPlays.Play, positionMs: Long, paused: Boolean): Boolean
    protected abstract suspend fun sendStopped(ratingKey: String, play: ServerPlays.Play, positionMs: Long): Boolean
    protected abstract suspend fun sendStopEncoding(play: ServerPlays.Play): Boolean

    final override suspend fun timeline(ratingKey: String, state: String, positionMs: Long, durationMs: Long): Boolean {
        val paused = state == "paused"
        val play = plays.of(ratingKey)
        if (state == "stopped") {
            // A stop with no start (a report held while the server was away) opens one first, so the
            // server has a play session to close and knows the title was just played.
            if (!play.started) {
                if (!sendPlaying(ratingKey, play, positionMs, paused = true)) return false
                play.started = true
            }
            val ok = sendStopped(ratingKey, play, positionMs)
            if (ok) close(ratingKey, play)
            return ok
        }
        if (play.started) return sendProgress(ratingKey, play, positionMs, paused)
        return sendPlaying(ratingKey, play, positionMs, paused).also { if (it) play.started = true }
    }

    /**
     * Watched to the end. The stop is at the full length, which a server never keeps as a resume point.
     * The play session is let go of whatever the answer: watching again must open a new one.
     */
    final override suspend fun finished(ratingKey: String, durationMs: Long) {
        val play = plays.open(ratingKey) ?: return
        if (play.started) sendStopped(ratingKey, play, durationMs)
        close(ratingKey, play)
    }

    final override suspend fun endTranscode(ratingKey: String) {
        val play = plays.open(ratingKey)?.takeIf { it.transcoding } ?: return
        play.transcoding = false
        sendStopEncoding(play)
    }

    private suspend fun close(ratingKey: String, play: ServerPlays.Play) {
        plays.end(ratingKey)
        if (play.transcoding) sendStopEncoding(play)
    }
}
