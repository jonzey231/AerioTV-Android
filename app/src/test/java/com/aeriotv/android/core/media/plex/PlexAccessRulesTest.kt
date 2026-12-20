package com.aeriotv.android.core.media.plex

import androidx.media3.common.PlaybackException
import com.aeriotv.android.core.media.server.ServerFix
import com.aeriotv.android.core.media.server.ServerItem
import com.aeriotv.android.core.media.server.ServerItemType
import com.aeriotv.android.core.media.server.ServerRoute
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Route labels and the edge cases of the playback fix and next episode rules. */
class PlexAccessRulesTest {
    @Test
    fun `a relay address is a relay even when marked local`() {
        assertEquals(ServerRoute.RELAY, PlexAccess.route(PlexConnection("https://r", local = true, relay = true)))
        assertEquals(ServerRoute.LOCAL, PlexAccess.route(PlexConnection("http://h", local = true, relay = false)))
        assertEquals(ServerRoute.REMOTE, PlexAccess.route(PlexConnection("https://a", local = false, relay = false)))
    }

    @Test
    fun `every route has a label`() {
        assertEquals("Home network", PlexAccess.routeLabel(ServerRoute.LOCAL))
        assertEquals("Over the internet", PlexAccess.routeLabel(ServerRoute.REMOTE))
        assertEquals("Plex relay (lower quality)", PlexAccess.routeLabel(ServerRoute.RELAY))
    }

    @Test
    fun `ordering keeps the given order among equals and handles none`() {
        val a = PlexConnection("https://a", local = false, relay = false)
        val b = PlexConnection("https://b", local = false, relay = false)
        assertEquals(listOf(a, b), PlexAccess.preferred(listOf(a, b)))
        assertEquals(listOf(b, a), PlexAccess.preferred(listOf(b, a)))
        assertEquals(emptyList<PlexConnection>(), PlexAccess.preferred(emptyList()))
    }

    @Test
    fun `server pass is mentioned before the account's own`() {
        assertTrue(PlexAccess.awayFromHomeNote(serverHasPass = true, accountHasPass = true).contains("this server's Plex Pass"))
    }

    @Test
    fun `a refusal is explained even while already converting, and with no known route`() {
        val atHome = PlexPlayback.fixFor(0, 401, null, alreadyTranscoding = true) as ServerFix.Explain
        assertTrue(atHome.text.contains("Check that this account can watch it"))
    }

    @Test
    fun `every format problem asks for a playable copy`() {
        val codes = listOf(
            PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED,
            PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED,
            PlaybackException.ERROR_CODE_DECODER_INIT_FAILED,
            PlaybackException.ERROR_CODE_DECODER_QUERY_FAILED,
            PlaybackException.ERROR_CODE_DECODING_FAILED,
            PlaybackException.ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES,
            PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED,
            PlaybackException.ERROR_CODE_AUDIO_TRACK_INIT_FAILED,
        )
        for (code in codes) assertEquals("$code", ServerFix.UseTranscode, PlexPlayback.fixFor(code, 0, ServerRoute.RELAY, false))
        assertNull(PlexPlayback.fixFor(PlaybackException.ERROR_CODE_UNSPECIFIED, 0, ServerRoute.LOCAL, false))
        assertNull(PlexPlayback.fixFor(PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND, 404, ServerRoute.LOCAL, false))
    }

    private fun ep(key: String, season: Int?, number: Int?, offset: Long = 0, views: Int = 0, last: Long = 0) = ServerItem(
        ratingKey = key, type = ServerItemType.EPISODE, title = "t", year = null, thumb = null, summary = null,
        partKey = "/p", season = season, episode = number, viewOffsetMs = offset, viewCount = views, lastViewedAt = last,
    )

    @Test
    fun `a part-watched episode that was finished before is not a resume`() {
        // Watched once and then started again: Plex keeps both the count and the offset.
        val (picked, resuming) = ServerNextEpisode.pick(listOf(ep("a", 1, 1, offset = 500, views = 1, last = 9), ep("b", 1, 2)))!!
        assertEquals("b", picked.ratingKey)
        assertEquals(false, resuming)
    }

    @Test
    fun `an unwatched gap before the last watched episode is used when nothing follows`() {
        val picked = ServerNextEpisode.pick(listOf(ep("a", 1, 1), ep("b", 1, 2, views = 1), ep("c", 1, 3, views = 1)))!!
        assertEquals("a", picked.first.ratingKey)
    }

    @Test
    fun `episodes without numbers sort first and a single episode is picked`() {
        assertEquals("x", ServerNextEpisode.pick(listOf(ep("y", 1, 1), ep("x", null, null)))!!.first.ratingKey)
        assertEquals("only" to false, ServerNextEpisode.pick(listOf(ep("only", 1, 1))).let { it!!.first.ratingKey to it.second })
    }
}
