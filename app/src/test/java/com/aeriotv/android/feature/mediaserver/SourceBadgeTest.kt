package com.aeriotv.android.feature.mediaserver

import com.aeriotv.android.core.media.state.BadgeKind
import org.junit.Assert.assertEquals
import org.junit.Test

class SourceBadgeTest {
    @Test fun theBadgeNamesEveryPlaceATitleCanBePlayedFrom() {
        assertEquals("Plex + Playlist", SourceBadge.of(onPlex = true, inPlaylist = true))
        assertEquals("On Plex", SourceBadge.of(onPlex = true, inPlaylist = false))
        assertEquals("In Playlist", SourceBadge.of(onPlex = false, inPlaylist = true))
        assertEquals(null, SourceBadge.of(onPlex = false, inPlaylist = false))
    }

    @Test fun thePlexBadgesAreColoredAsAvailable() {
        listOf(SourceBadge.PLEX, SourceBadge.PART_PLEX, SourceBadge.BOTH).forEach {
            assertEquals(BadgeKind.AVAILABLE, BadgeKind.of(it))
        }
    }
}
