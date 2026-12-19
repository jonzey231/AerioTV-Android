package com.aeriotv.android.core.network

/**
 * When the TMDB art pass yields to playback.
 *
 * The pass walks the whole VOD library at up to 12 lookups a second, and each
 * one parses JSON and allocates. Measured on a Chromecast HD (2026-12-19), a
 * 133k-title library kept it running for 3.5 hours of live TV, with a
 * garbage collection every 10 to 12 seconds. So the library walk waits while
 * anything plays and goes on from the same title after. The priority titles
 * (the rows on screen) still resolve, so browsing with the mini player open
 * keeps filling posters.
 */
internal object TmdbArtPlaybackHold {
    /** How often a held pass checks whether playback has ended. */
    const val POLL_MS = 5_000L

    fun mustWait(isPriority: Boolean, playbackActive: Boolean): Boolean =
        !isPriority && playbackActive

    /**
     * Waits while [mustWait] holds. [onHold] runs once, when the wait starts.
     * Returns true when it waited.
     */
    suspend fun awaitIdle(
        isPriority: Boolean,
        playbackActive: () -> Boolean,
        sleep: suspend (Long) -> Unit,
        onHold: () -> Unit = {},
    ): Boolean {
        if (!mustWait(isPriority, playbackActive())) return false
        onHold()
        while (mustWait(isPriority, playbackActive())) sleep(POLL_MS)
        return true
    }
}
