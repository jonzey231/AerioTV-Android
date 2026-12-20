package com.aeriotv.android.core.media.state

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ServerLibraryKeyTest {
    private val s = "media-server"

    @Test fun neitherPlaylistNorServerReadsNothing() {
        assertNull(ServerLibraryKey.readKey(null, null, null, false, s))
        assertNull(ServerLibraryKey.writeKey(null, null, false, s))
    }

    @Test fun playlistOnlyKeepsItsOwnKey() {
        assertEquals("p", ServerLibraryKey.readKey("p", "p", "p", false, s))
        assertEquals("p", ServerLibraryKey.writeKey("p", "p", false, s))
    }

    @Test fun serverOnlyReadsTheStandaloneCatalog() {
        assertEquals(s, ServerLibraryKey.readKey(null, null, null, true, s))
        assertEquals(s, ServerLibraryKey.writeKey(null, null, true, s))
    }

    @Test fun bothUseThePlaylistCatalog() {
        assertEquals("p", ServerLibraryKey.readKey("p", "p", "p", true, s))
        assertEquals("p", ServerLibraryKey.writeKey("p", "p", true, s))
    }

    @Test fun moviesDeniedButSeriesAllowedReadsTheSeriesCatalogForMovies() {
        assertEquals("p", ServerLibraryKey.readKey(null, null, "p", true, s))
        assertNull(ServerLibraryKey.readKey(null, null, "p", false, s))
    }
}
