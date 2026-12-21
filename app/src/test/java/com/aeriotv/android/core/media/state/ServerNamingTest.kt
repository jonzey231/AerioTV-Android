package com.aeriotv.android.core.media.state

import com.aeriotv.android.core.media.server.ServerKind
import com.aeriotv.android.feature.detail.DetailCopy
import com.aeriotv.android.feature.mediaserver.PlayLabels
import com.aeriotv.android.feature.mediaserver.SourceBadge
import com.aeriotv.android.feature.mediaserver.mediaServerSubtitle
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * The words the app uses for "the media server": unchanged for Plex alone, the server's name for
 * Emby alone, and "Media Server" (never "both servers") with several.
 */
class ServerNamingTest {
    @Before fun setUp() = ServerNaming.resetForTest()
    @After fun tearDown() = ServerNaming.resetForTest()

    @Test fun `Plex alone and nothing set up read exactly as before`() {
        for (kinds in listOf(emptyList(), listOf(ServerKind.PLEX))) {
            ServerNaming.setUp(kinds)
            assertEquals("Plex", ServerNaming.name)
            assertEquals("On Plex", SourceBadge.SERVER)
            assertEquals("Partly on Plex", SourceBadge.PART_SERVER)
            assertEquals("Plex + Playlist", SourceBadge.BOTH)
            assertEquals("Get on Plex", DetailCopy.GET)
            assertFalse(ServerNaming.several)
        }
    }

    @Test fun `Emby alone is named`() {
        ServerNaming.setUp(listOf(ServerKind.EMBY))
        assertEquals("On Emby", SourceBadge.of(onServer = true, inPlaylist = false))
        assertEquals("Emby + Playlist", SourceBadge.of(onServer = true, inPlaylist = true))
        assertEquals("Get on Emby", DetailCopy.GET)
        assertEquals("Episodes on Emby", PlayLabels.serverEpisodes("Emby"))
    }

    @Test fun `several servers say Media Server and a plain Request`() {
        ServerNaming.setUp(listOf(ServerKind.PLEX, ServerKind.EMBY))
        assertTrue(ServerNaming.several)
        assertEquals("On Media Server", SourceBadge.SERVER)
        assertEquals("Media Server + Playlist", SourceBadge.BOTH)
        assertEquals("Request", DetailCopy.GET)
        assertFalse(SourceBadge.SERVER.contains("both", ignoreCase = true))
    }

    @Test fun `once the request server says where it adds titles, request wording names it`() {
        ServerNaming.setUp(listOf(ServerKind.PLEX, ServerKind.EMBY))
        ServerNaming.requestsGoTo(ServerKind.EMBY)
        assertEquals("Get on Emby", DetailCopy.GET)
        assertEquals("Emby", ServerNaming.requests)
        // Badges still cover every server.
        assertEquals("On Media Server", SourceBadge.SERVER)
    }

    @Test fun `every server label is an available badge`() {
        for (kinds in listOf(listOf(ServerKind.PLEX), listOf(ServerKind.EMBY), listOf(ServerKind.PLEX, ServerKind.EMBY))) {
            ServerNaming.setUp(kinds)
            assertEquals(SourceBadge.SERVER, BadgeKind.AVAILABLE, BadgeKind.of(SourceBadge.SERVER))
            assertEquals(SourceBadge.BOTH, BadgeKind.AVAILABLE, BadgeKind.of(SourceBadge.BOTH))
        }
    }

    @Test fun `the settings subtitle names every server set up`() {
        assertEquals("Emby", mediaServerSubtitle(setOf(ServerKind.EMBY), seerr = false))
        assertEquals("Emby and Seerr", mediaServerSubtitle(setOf(ServerKind.EMBY), seerr = true))
        assertEquals("Plex and Emby", mediaServerSubtitle(setOf(ServerKind.PLEX, ServerKind.EMBY), seerr = false))
        assertEquals("Plex, Emby and Seerr", mediaServerSubtitle(setOf(ServerKind.PLEX, ServerKind.EMBY), seerr = true))
        assertEquals("Plex, Emby or Jellyfin", mediaServerSubtitle(setOf(), seerr = true))
    }
}
