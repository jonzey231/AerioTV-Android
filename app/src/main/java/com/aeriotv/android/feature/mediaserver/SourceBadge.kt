package com.aeriotv.android.feature.mediaserver

import com.aeriotv.android.core.media.state.ServerNaming

/**
 * The badge for where a title can be played from, the same wording on every screen. It names the
 * media server ("On Plex", "On Emby"), or "On Media Server" when several are set up.
 */
object SourceBadge {
    val SERVER: String get() = "On ${ServerNaming.name}"
    val PART_SERVER: String get() = "Partly on ${ServerNaming.name}"
    const val PLAYLIST = "In Playlist"
    val BOTH: String get() = "${ServerNaming.name} + Playlist"

    /** Null when it can be played from neither. */
    fun of(onServer: Boolean, inPlaylist: Boolean): String? = when {
        onServer && inPlaylist -> BOTH
        onServer -> SERVER
        inPlaylist -> PLAYLIST
        else -> null
    }
}
