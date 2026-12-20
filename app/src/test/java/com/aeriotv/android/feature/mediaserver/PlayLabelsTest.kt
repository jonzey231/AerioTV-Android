package com.aeriotv.android.feature.mediaserver

import org.junit.Assert.assertEquals
import org.junit.Test

class PlayLabelsTest {
    @Test fun thePlaylistButtonAlwaysNamesItsSource() {
        assertEquals("Play from Playlist", PlayLabels.playlist("Play"))
        assertEquals("Resume S2 E3 from Playlist", PlayLabels.playlist("Resume S2 E3"))
    }

    @Test fun theServerButtonReadsTheSameWay() {
        assertEquals("Play from Plex", PlayLabels.server(resuming = false))
        assertEquals("Resume from Plex", PlayLabels.server(resuming = true))
    }

    @Test fun continueWatchingNamesWhereItPlaysFrom() {
        assertEquals("Resume from Plex", PlayLabels.continueWatching("plex:42", resuming = true, named = true))
        assertEquals("Play from Plex", PlayLabels.continueWatching("plex://7", resuming = false, named = false))
        assertEquals("Resume from Playlist", PlayLabels.continueWatching("1234", resuming = true, named = true))
        assertEquals("Play", PlayLabels.continueWatching("1234", resuming = false, named = false))
    }

    @Test fun startingOverIsNamedTheSameWay() {
        assertEquals("Play from Beginning on Plex", PlayLabels.fromBeginning("plex:42", named = true))
        assertEquals("Play from Beginning in Playlist", PlayLabels.fromBeginning("1234", named = true))
        assertEquals("Play from Beginning", PlayLabels.fromBeginning("1234", named = false))
    }
}
