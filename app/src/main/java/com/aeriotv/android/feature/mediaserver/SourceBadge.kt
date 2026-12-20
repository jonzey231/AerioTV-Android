package com.aeriotv.android.feature.mediaserver

/** The badge for where a title can be played from, the same wording on every screen. */
object SourceBadge {
    const val PLEX = "On Plex"
    const val PART_PLEX = "Partly on Plex"
    const val PLAYLIST = "In Playlist"
    const val BOTH = "Plex + Playlist"

    /** Null when it can be played from neither. */
    fun of(onPlex: Boolean, inPlaylist: Boolean): String? = when {
        onPlex && inPlaylist -> BOTH
        onPlex -> PLEX
        inPlaylist -> PLAYLIST
        else -> null
    }
}
