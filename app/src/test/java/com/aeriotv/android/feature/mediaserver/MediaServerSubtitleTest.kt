package com.aeriotv.android.feature.mediaserver

import org.junit.Assert.assertEquals
import org.junit.Test

class MediaServerSubtitleTest {
    @Test fun plexAlone() = assertEquals("Plex", mediaServerSubtitle(plex = true, seerr = false))
    @Test fun both() = assertEquals("Plex and Seerr", mediaServerSubtitle(plex = true, seerr = true))
    @Test fun nothingConnectedStillSaysPlex() = assertEquals("Plex", mediaServerSubtitle(plex = false, seerr = false))
    @Test fun seerrNeedsPlex() = assertEquals("Plex", mediaServerSubtitle(plex = false, seerr = true))
}
