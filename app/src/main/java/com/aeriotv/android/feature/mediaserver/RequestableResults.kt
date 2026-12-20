package com.aeriotv.android.feature.mediaserver

import androidx.compose.foundation.layout.BoxScope
import androidx.compose.runtime.Composable
import com.aeriotv.android.core.media.seerr.SeerrDownload
import com.aeriotv.android.core.media.seerr.SeerrStatus
import com.aeriotv.android.core.media.seerr.SeerrTitle
import com.aeriotv.android.feature.movies.MediaItem

/**
 * Titles the request server offers, shown in the search results beside what can be played.
 * They are cards in the same grid, after the playable ones, with a small note on the poster.
 * A title that is already in the playlist or the media server is not repeated.
 */
object RequestableResults {
    private const val PREFIX = "request:"

    fun isRequestKey(key: String) = key.startsWith(PREFIX)

    /** The page to open for a request card, or null when [key] is not one. */
    fun routeOf(key: String): String? {
        if (!isRequestKey(key)) return null
        val parts = key.removePrefix(PREFIX).split(':')
        val id = parts.getOrNull(1)?.toIntOrNull() ?: return null
        return SeerrRoutes.title(id, parts[0] == "movie")
    }

    /** Cards to add after [owned] results: [found] minus what [owned] already has (same title and year). */
    fun extras(owned: List<MediaItem>, found: List<SeerrTitle>): List<MediaItem> {
        if (found.isEmpty()) return emptyList()
        val have = HashSet<String>(owned.size * 2)
        for (item in owned) {
            have += "${item.sortKey}|${item.year ?: ""}"
            have += item.sortKey // a title with no year on either side still counts
        }
        return found.mapNotNull { title ->
            val card = title.asCard()
            val same = "${card.sortKey}|${card.year ?: ""}" in have ||
                (card.year == null && card.sortKey in have)
            if (same) null else card
        }
    }

    /** Cards for [titles], for rows that sit beside library titles. */
    fun cards(titles: List<SeerrTitle>): List<MediaItem> = titles.map { it.asCard() }

    private fun SeerrTitle.asCard() = MediaItem(
        key = "$PREFIX${if (isMovie) "movie" else "tv"}:$tmdbId",
        title = title, year = year, rating = rating?.toString(),
        posterUrl = seerrPosterUrl(posterPath), category = null,
        note = noteFor(status, download),
    )

    internal fun noteFor(status: SeerrStatus, download: SeerrDownload?): String =
        DiscoverBadge.of(status, download) ?: "Request"
}

/** The badge on a request card's poster. */
@Composable
fun BoxScope.RequestNote(note: String) = StatusBadge(note)
