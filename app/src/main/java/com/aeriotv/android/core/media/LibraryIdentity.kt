package com.aeriotv.android.core.media

import com.aeriotv.android.core.data.db.entity.MediaServerItemEntity

/**
 * A fingerprint of what the server's library holds: which titles, and what they are called. Where
 * someone stopped watching is left out. When it has not changed since the last sync, matching
 * against the playlist would give the same answer, so it is not done again.
 */
object LibraryIdentity {
    fun of(items: List<MediaServerItemEntity>): Long {
        var hash = 1125899906842597L
        for (item in items) {
            hash = 31 * hash + item.ratingKey.hashCode()
            hash = 31 * hash + item.kind.hashCode()
            hash = 31 * hash + item.title.hashCode()
            hash = 31 * hash + (item.year ?: 0)
            hash = 31 * hash + (item.tmdbId?.hashCode() ?: 0)
            hash = 31 * hash + (item.thumb?.hashCode() ?: 0)
        }
        return hash
    }
}
