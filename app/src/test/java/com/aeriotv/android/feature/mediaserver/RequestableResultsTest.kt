package com.aeriotv.android.feature.mediaserver

import com.aeriotv.android.core.media.seerr.SeerrDownload
import com.aeriotv.android.core.media.seerr.SeerrStatus
import com.aeriotv.android.core.media.seerr.SeerrTitle
import com.aeriotv.android.feature.movies.MediaItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RequestableResultsTest {
    private fun owned(title: String, year: Int?) =
        MediaItem(key = "m:$title", title = title, year = year, rating = null, posterUrl = null, category = null)

    private fun found(id: Int, title: String, year: Int?, status: SeerrStatus = SeerrStatus.UNKNOWN, movie: Boolean = true) =
        SeerrTitle(id, movie, title, year, null, null, status, null)

    @Test
    fun `a title you already have is not repeated`() {
        val cards = RequestableResults.extras(
            owned = listOf(owned("Nosferatu", 2024)),
            found = listOf(found(1, "Nosferatu", 2024), found(2, "Nosferatu", 1922)),
        )
        assertEquals(listOf("Nosferatu"), cards.map { it.title })
        assertEquals(1922, cards.single().year)
    }

    @Test
    fun `same title in another year is kept`() {
        val cards = RequestableResults.extras(listOf(owned("Heat", 1995)), listOf(found(3, "Heat", 2013)))
        assertEquals(1, cards.size)
    }

    @Test
    fun `a quality prefix and case do not hide a match`() {
        val cards = RequestableResults.extras(listOf(owned("4K - dune", 2021)), listOf(found(4, "Dune", 2021)))
        assertTrue(cards.isEmpty())
    }

    @Test
    fun `nothing found gives nothing`() {
        assertTrue(RequestableResults.extras(listOf(owned("A", 2000)), emptyList()).isEmpty())
    }

    @Test
    fun `route opens the request page for a movie or a show`() {
        val movie = RequestableResults.extras(emptyList(), listOf(found(10, "M", 2000))).single()
        val show = RequestableResults.extras(emptyList(), listOf(found(11, "S", 2000, movie = false))).single()
        assertEquals(SeerrRoutes.title(10, true), RequestableResults.routeOf(movie.key))
        assertEquals(SeerrRoutes.title(11, false), RequestableResults.routeOf(show.key))
        assertNull(RequestableResults.routeOf("m:123"))
        assertFalse(RequestableResults.isRequestKey("m:123"))
    }

    @Test
    fun `note says what the server is doing`() {
        assertEquals("Request", RequestableResults.noteFor(SeerrStatus.UNKNOWN, null))
        assertEquals("Requested", RequestableResults.noteFor(SeerrStatus.PENDING, null))
        assertEquals("Downloading", RequestableResults.noteFor(SeerrStatus.PROCESSING, SeerrDownload(100, 40)))
    }
}
