package com.aeriotv.android.feature.mediaserver

import com.aeriotv.android.core.media.state.BadgeKind
import org.junit.Assert.assertEquals
import org.junit.Test

class SourceBadgeTest {
    @Test fun theBadgeNamesEveryPlaceATitleCanBePlayedFrom() {
        assertEquals("Plex + Playlist", SourceBadge.of(onServer = true, inPlaylist = true))
        assertEquals("On Plex", SourceBadge.of(onServer = true, inPlaylist = false))
        assertEquals("In Playlist", SourceBadge.of(onServer = false, inPlaylist = true))
        assertEquals(null, SourceBadge.of(onServer = false, inPlaylist = false))
    }

    @Test fun thePlexBadgesAreColoredAsAvailable() {
        listOf(SourceBadge.SERVER, SourceBadge.PART_SERVER, SourceBadge.BOTH).forEach {
            assertEquals(BadgeKind.AVAILABLE, BadgeKind.of(it))
        }
    }
}
