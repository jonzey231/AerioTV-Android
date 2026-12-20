package com.aeriotv.android.core.media.plex

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PlexAccessTest {
    @Test
    fun `home first, then internet, then relay, https before http`() {
        val relay = PlexConnection("https://r", local = false, relay = true)
        val away = PlexConnection("https://a", local = false, relay = false)
        val plainHome = PlexConnection("http://h", local = true, relay = false)
        val home = PlexConnection("https://h", local = true, relay = false)
        assertEquals(listOf(home, plainHome, away, relay), PlexAccess.preferred(listOf(relay, away, plainHome, home)))
    }

    @Test
    fun `away from home note`() {
        assertTrue(PlexAccess.awayFromHomeNote(true, false).contains("this server's Plex Pass"))
        assertTrue(PlexAccess.awayFromHomeNote(false, true).contains("your Plex subscription"))
        assertTrue(PlexAccess.awayFromHomeNote(false, false).contains("Remote Watch Pass"))
    }
}
