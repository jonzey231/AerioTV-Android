package com.aeriotv.android.feature.mediaserver

import com.aeriotv.android.core.media.server.ServerKind
import org.junit.Assert.assertEquals
import org.junit.Test

class MediaServerSubtitleTest {
    @Test fun plexAlone() = assertEquals("Plex", mediaServerSubtitle(setOf(ServerKind.PLEX), seerr = false))
    @Test fun both() = assertEquals("Plex and Seerr", mediaServerSubtitle(setOf(ServerKind.PLEX), seerr = true))
    @Test fun jellyfinAlone() = assertEquals("Jellyfin", mediaServerSubtitle(setOf(ServerKind.JELLYFIN), seerr = false))
    @Test fun plexAndJellyfin() =
        assertEquals("Plex and Jellyfin", mediaServerSubtitle(setOf(ServerKind.PLEX, ServerKind.JELLYFIN), seerr = false))
    @Test fun nothingConnectedSaysWhatCanBe() = assertEquals("Plex, Emby or Jellyfin", mediaServerSubtitle(setOf(), seerr = false))
    @Test fun seerrNeedsAServer() = assertEquals("Plex, Emby or Jellyfin", mediaServerSubtitle(setOf(), seerr = true))
}
