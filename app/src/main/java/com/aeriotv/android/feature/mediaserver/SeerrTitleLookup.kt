package com.aeriotv.android.feature.mediaserver

import com.aeriotv.android.core.media.seerr.SeerrRepository
import com.aeriotv.android.feature.movies.MediaItem

/** Finds a title on the request server by name and year, for a playlist title that has no TMDB id. */
internal object SeerrTitleLookup {
    private val TRAILING_YEAR = Regex("""\s*\(\d{4}\)\s*$""")

    suspend fun idFor(repository: SeerrRepository, isMovie: Boolean, title: String, year: Int?): Int? {
        val name = title.replace(TRAILING_YEAR, "").trim()
        if (name.isBlank()) return null
        val wanted = MediaItem(key = "", title = name, year = year, rating = null, posterUrl = null, category = null).sortKey
        return repository.search(name)?.items.orEmpty()
            .filter { it.isMovie == isMovie && year != null && it.year == year }
            .firstOrNull { MediaItem(key = "", title = it.title, year = it.year, rating = null, posterUrl = null, category = null).sortKey == wanted }
            ?.tmdbId
    }
}
