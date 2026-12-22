package com.aeriotv.android.core.media.plex

import androidx.media3.common.PlaybackException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import com.aeriotv.android.core.media.server.ServerItemType
import com.aeriotv.android.core.media.server.ServerItem
import com.aeriotv.android.core.media.server.ServerRoute
import com.aeriotv.android.core.media.server.ServerFix

class PlexPlaybackTest {
    private val cannotDecode = PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED

    @Test fun aFormatThisDeviceCannotPlayAsksPlexForAPlayableCopy() {
        assertEquals(ServerFix.UseTranscode, PlexPlayback.fixFor(cannotDecode, 0, ServerRoute.LOCAL, false))
        assertEquals(
            ServerFix.UseTranscode,
            PlexPlayback.fixFor(PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED, 0, ServerRoute.REMOTE, false),
        )
    }

    @Test fun theCopyIsAskedForOnlyOnce() {
        assertNull(PlexPlayback.fixFor(cannotDecode, 0, ServerRoute.LOCAL, true))
    }

    @Test fun aNetworkFailureIsNotAFormatProblem() {
        assertNull(PlexPlayback.fixFor(PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED, 0, ServerRoute.LOCAL, false))
        assertNull(PlexPlayback.fixFor(PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS, 500, ServerRoute.LOCAL, false))
    }

    @Test fun aRefusalAwayFromHomeNamesThePass() {
        val fix = PlexPlayback.fixFor(PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS, 403, ServerRoute.REMOTE, false) as ServerFix.Explain
        assertTrue(fix.text.contains("Remote Watch Pass"))
        val relay = PlexPlayback.fixFor(PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS, 401, ServerRoute.RELAY, true) as ServerFix.Explain
        assertTrue(relay.text.contains("away from home"))
    }

    @Test fun aRefusalAtHomeDoesNotBlameTheNetwork() {
        val fix = PlexPlayback.fixFor(PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS, 403, ServerRoute.LOCAL, false) as ServerFix.Explain
        assertTrue(!fix.text.contains("away from home"))
    }

    private fun ep(season: Int, number: Int, offset: Long = 0, views: Int = 0, last: Long = 0) = ServerItem(
        ratingKey = "$season$number", type = ServerItemType.EPISODE, title = "t", year = null, thumb = null, summary = null,
        partKey = "/p", season = season, episode = number, viewOffsetMs = offset, viewCount = views, lastViewedAt = last,
    )

    @Test fun aNewShowStartsAtTheFirstEpisode() {
        val (episode, resuming) = ServerNextEpisode.pick(listOf(ep(1, 2), ep(1, 1), ep(2, 1)))!!
        assertEquals("11", episode.ratingKey)
        assertEquals(false, resuming)
    }

    @Test fun aShowContinuesAfterTheLastWatchedEpisode() {
        val (episode, _) = ServerNextEpisode.pick(listOf(ep(1, 1, views = 1), ep(1, 2, views = 1), ep(1, 3), ep(1, 4)))!!
        assertEquals("13", episode.ratingKey)
    }

    @Test fun anEpisodePartWayThroughWinsAndResumes() {
        val (episode, resuming) = ServerNextEpisode.pick(
            listOf(ep(1, 1, views = 1), ep(1, 2, offset = 500, last = 10), ep(1, 3, offset = 900, last = 20)),
        )!!
        assertEquals("13", episode.ratingKey)
        assertEquals(true, resuming)
    }

    /** One Tree Hill: an old episode left part way, others watched since. */
    @Test fun theEpisodePlayedLastDecidesNotAnOlderOnePartWay() {
        val (episode, resuming) = ServerNextEpisode.pick(
            listOf(ep(1, 1), ep(1, 2, offset = 500, last = 10), ep(1, 3), ep(1, 4, views = 1, last = 20), ep(1, 5)),
        )!!
        assertEquals("15", episode.ratingKey)
        assertEquals(false, resuming)
    }

    @Test fun thePlaylistsNextEpisodeIsTheServersTooWhileNothingNewerWasSeenThere() {
        val show = listOf(ep(1, 1, views = 1, last = 10), ep(1, 2), ep(1, 3))
        fun picked(season: Int, seenMs: Long) =
            ServerNextEpisode.pick(show, ServerNextEpisode.PlaylistNext(season, 3, true, seenMs))!!.let { it.first.ratingKey to it.second }
        assertEquals("13" to true, picked(1, 10_000))
        assertEquals("watched on the server since", "12" to false, picked(1, 9_999))
        assertEquals("an episode the server lacks", "12" to false, picked(9, 10_000))
    }

    @Test fun aFinishedShowStartsOverAndNoEpisodesGivesNothing() {
        assertEquals("11", ServerNextEpisode.pick(listOf(ep(1, 1, views = 1), ep(1, 2, views = 1)))!!.first.ratingKey)
        assertNull(ServerNextEpisode.pick(emptyList()))
    }
}
