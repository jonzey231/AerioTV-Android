package com.aeriotv.android.core.media.state

/** Which color a status badge on a poster takes, from the words on it. */
enum class BadgeKind {
    /** Can be asked for. */
    REQUEST,
    /** Asked for, waiting. */
    REQUESTED,
    /** Coming in now. */
    DOWNLOADING,
    /** On the server. */
    AVAILABLE,
    /** Playable from the playlist, not from the media server. */
    PLAYLIST,
    OTHER;

    companion object {
        /** The names a badge can give the server a title is on. An array: [of] runs for every poster's badge. */
        private val NAMES = com.aeriotv.android.core.media.server.ServerKind.entries.map { it.label }.plus(ServerNaming.SEVERAL).toTypedArray()

        fun of(note: String): BadgeKind = when {
            note == "Request" -> REQUEST
            note == "Requested" -> REQUESTED
            note == "In Playlist" -> PLAYLIST
            note.startsWith("Downloading") || note.endsWith("%") -> DOWNLOADING
            NAMES.any { it in note } || note.endsWith("Available") || note == "Ready" || note.startsWith("New") -> AVAILABLE
            else -> OTHER
        }
    }
}
