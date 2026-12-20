package com.aeriotv.android.feature.mediaserver

import com.aeriotv.android.core.media.seerr.SeerrList

/**
 * The lists on the Discover tab for one kind, in the order they show, each with its row title.
 * Trending is one list for both kinds; the rows keep only the titles of their own kind.
 */
fun discoverLists(movies: Boolean): List<Pair<String, SeerrList>> = if (movies) {
    listOf(
        "Trending Movies" to SeerrList.TRENDING,
        "Popular Movies" to SeerrList.POPULAR_MOVIES,
        "Upcoming Movies" to SeerrList.UPCOMING_MOVIES,
    )
} else {
    listOf(
        "Trending TV Shows" to SeerrList.TRENDING,
        "Popular TV Shows" to SeerrList.POPULAR_SHOWS,
        "Upcoming TV Shows" to SeerrList.UPCOMING_SHOWS,
    )
}
