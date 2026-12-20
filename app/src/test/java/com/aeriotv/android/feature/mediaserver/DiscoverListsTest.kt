package com.aeriotv.android.feature.mediaserver

import com.aeriotv.android.core.media.seerr.SeerrList
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DiscoverListsTest {
    @Test
    fun threeRowsPerKindInOrder() {
        assertEquals(
            listOf("Trending Movies", "Popular Movies", "Upcoming Movies"),
            discoverLists(true).map { it.first },
        )
        assertEquals(
            listOf("Trending TV Shows", "Popular TV Shows", "Upcoming TV Shows"),
            discoverLists(false).map { it.first },
        )
    }

    @Test
    fun eachKindAsksForItsOwnLists() {
        assertEquals(
            listOf(SeerrList.TRENDING, SeerrList.POPULAR_MOVIES, SeerrList.UPCOMING_MOVIES),
            discoverLists(true).map { it.second },
        )
        assertEquals(
            listOf(SeerrList.TRENDING, SeerrList.POPULAR_SHOWS, SeerrList.UPCOMING_SHOWS),
            discoverLists(false).map { it.second },
        )
    }

    @Test
    fun titlesAreUniqueAcrossKinds() {
        val titles = (discoverLists(true) + discoverLists(false)).map { it.first }
        assertTrue(titles.size == titles.toSet().size)
    }
}
