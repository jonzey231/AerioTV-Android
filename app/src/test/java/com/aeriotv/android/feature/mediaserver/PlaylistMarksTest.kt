package com.aeriotv.android.feature.mediaserver

import com.aeriotv.android.core.media.MediaServerLibrary.Copies
import com.aeriotv.android.core.media.seerr.SeerrStatus
import com.aeriotv.android.core.media.seerr.SeerrTitle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PlaylistMarksTest {
    private fun title(id: Int, status: SeerrStatus = SeerrStatus.UNKNOWN) =
        SeerrTitle(tmdbId = id, isMovie = false, title = "T$id", year = 2020, posterPath = null, overview = null, status = status, download = null)

    @Test fun whatTheLibraryHasOpensItsOwnPageAndOnlyPlaylistCopiesAreMarked() {
        val row = DiscoverRow("Trending", listOf(title(1), title(2), title(3, SeerrStatus.AVAILABLE)), mapOf(1 to "Request", 3 to "On Plex"))
        val marked = PlaylistMarks.apply(row, mapOf(1 to Copies("11", emptyList()), 2 to Copies(null, emptyList()), 3 to Copies("33", listOf("k"))))
        assertEquals(mapOf(1 to "In Playlist", 3 to "Plex + Playlist"), marked.notes)
        assertEquals("series_detail/11", marked.routes[1])
        assertNull(marked.routes[2])
        assertEquals("series_detail/33", marked.routes[3])
    }
}
