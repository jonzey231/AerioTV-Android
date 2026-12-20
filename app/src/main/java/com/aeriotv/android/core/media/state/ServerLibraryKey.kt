package com.aeriotv.android.core.media.state

/**
 * Which catalog a tab reads. The playlist's own when it has one for that kind; otherwise, with a
 * media server connected, the catalog the server's titles are kept in, so the tab looks the same
 * whether the titles come from the playlist, the server, or both. With neither it is null.
 */
object ServerLibraryKey {
    /** Where the server's titles are written: the playlist's catalog when either kind has one. */
    fun writeKey(movieKey: String?, seriesKey: String?, connected: Boolean, standalone: String): String? =
        if (!connected) movieKey ?: seriesKey else movieKey ?: seriesKey ?: standalone

    /** What a tab reads for one kind. */
    fun readKey(ownKey: String?, movieKey: String?, seriesKey: String?, connected: Boolean, standalone: String): String? =
        ownKey ?: if (connected) writeKey(movieKey, seriesKey, true, standalone) else null
}
