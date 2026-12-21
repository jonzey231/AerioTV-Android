package com.aeriotv.android.core.media.state

import com.aeriotv.android.core.data.db.entity.WatchProgressEntity
import com.aeriotv.android.core.media.seerr.SeerrDownload
import com.aeriotv.android.core.media.seerr.SeerrStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** Boundaries and odd inputs of the watch, badge, download and pending report rules. */
class StateRulesEdgeCasesTest {
    @Test
    fun `every badge word has its color`() {
        assertEquals(BadgeKind.PLAYLIST, BadgeKind.of("In Playlist"))
        assertEquals(BadgeKind.DOWNLOADING, BadgeKind.of("Downloading 40%, about 3 min left"))
        assertEquals(BadgeKind.AVAILABLE, BadgeKind.of("On Plex"))
        assertEquals(BadgeKind.AVAILABLE, BadgeKind.of("Ready"))
        assertEquals(BadgeKind.AVAILABLE, BadgeKind.of("New episode"))
        assertEquals(BadgeKind.OTHER, BadgeKind.of(""))
        // Exact words only: case matters for the request words.
        assertEquals(BadgeKind.OTHER, BadgeKind.of("request"))
        assertEquals(BadgeKind.OTHER, BadgeKind.of("Requested soon"))
    }

    @Test
    fun `time left is read only in the server's own form`() {
        assertEquals(3_723L, DownloadEta.parseTimeLeft("1:2:3"))
        assertEquals(2L * 86_400, DownloadEta.parseTimeLeft("2.00:00:00"))
        assertEquals(0L, DownloadEta.parseTimeLeft("00:00:00"))
        assertNull(DownloadEta.parseTimeLeft("-01:00:00"))
        assertNull(DownloadEta.parseTimeLeft("01:00"))
        assertNull(DownloadEta.parseTimeLeft(""))
        assertNull(DownloadEta.parseTimeLeft("1h 2m"))
    }

    @Test
    fun `time left words at their boundaries`() {
        val now = 0L
        assertNull(DownloadEta.left(999, now))
        assertEquals("under 1 min left", DownloadEta.left(59_999, now))
        assertEquals("about 1 min left", DownloadEta.left(60_000, now))
        assertEquals("about 2 min left", DownloadEta.left(61_000, now))
        assertEquals("about 1 h left", DownloadEta.left(3_600_000, now))
        assertEquals("about 1 h 1 min left", DownloadEta.left(3_601_000, now))
        assertEquals("over a day left", DownloadEta.left(86_400_000, now))
        assertEquals("Downloading 0%", DownloadEta.label(0, 0, now))
    }

    @Test
    fun `pending reports keep the newest five hundred`() {
        var list = emptyList<PendingReports.Report>()
        for (i in 1..510) list = PendingReports.add(list, PendingReports.Report("s", "$i", 0, 0, null, i.toLong()))
        assertEquals(500, list.size)
        assertEquals("11", list.first().ratingKey)
        assertEquals("510", list.last().ratingKey)
        // Another server's title with the same key is a different title.
        val two = PendingReports.add(PendingReports.add(emptyList(), PendingReports.Report("a", "1", 0, 0, null, 1)), PendingReports.Report("b", "1", 0, 0, null, 2))
        assertEquals(listOf("a", "b"), two.map { it.serverId })
        assertEquals(listOf("b"), PendingReports.without(two, "a", "1").map { it.serverId })
    }

    @Test
    fun `a report is stale only past thirty days or once the server saw the title later`() {
        val month = 30L * 24 * 60 * 60 * 1000
        val r = PendingReports.Report("s", "1", 0, 0, true, atMs = 10_000)
        assertFalse(PendingReports.isStale(r, serverSeenSec = 10, nowMs = 10_000 + month))
        assertTrue(PendingReports.isStale(r, serverSeenSec = 10, nowMs = 10_001 + month))
        assertTrue(PendingReports.isStale(r, serverSeenSec = 11, nowMs = 10_000))
    }

    @Test
    fun `stored reports with missing parts are dropped or defaulted`() {
        val text = """[
            {"server":"s","key":"1","position":5,"duration":9,"watched":true,"at":3},
            {"server":"s","key":"2","at":4},
            {"server":"s","at":5},
            {"key":"4","at":6},
            {"server":"s","key":"5"},
            {"server":"s","key":"6","position":"x","watched":"maybe","at":7},
            "junk", 7, null
        ]"""
        val list = PendingReports.decode(text)
        assertEquals(listOf("1", "2", "6"), list.map { it.ratingKey })
        assertEquals(PendingReports.Report("s", "1", 5, 9, true, 3), list[0])
        assertEquals(PendingReports.Report("s", "2", 0, 0, null, 4), list[1])
        assertEquals(PendingReports.Report("s", "6", 0, 0, null, 7), list[2])
        assertTrue(PendingReports.decode(null).isEmpty())
        assertTrue(PendingReports.decode("{}").isEmpty())
        assertEquals("[]", PendingReports.encode(emptyList()))
    }

    @Test
    fun `hiding a title again updates its time without adding an entry`() {
        var map = mapOf("m:1" to 1L, "m:2" to 2L)
        map = ContinueHide.hide(map, "m:1", 5)
        assertEquals(2, map.size)
        assertEquals(5L, map["m:1"])
        assertFalse(ContinueHide.visible(5, map["m:1"]))
    }

    @Test
    fun `long films allow five percent difference in length`() {
        val fourHours = 4 * 3_600_000L
        // 5% of four hours is 12 minutes, more than the two minute floor.
        assertTrue(WatchRules.sameLength(fourHours + 12 * 60_000, fourHours))
        assertFalse(WatchRules.sameLength(fourHours + 12 * 60_000 + 1, fourHours))
        // Short episodes get two minutes either way.
        assertTrue(WatchRules.sameLength(20 * 60_000L, 22 * 60_000L))
        assertFalse(WatchRules.sameLength(20 * 60_000L, 22 * 60_000L + 1))
        assertFalse(WatchRules.sameLength(0, 0))
        assertFalse(WatchRules.isWatched(0, -1))
        assertTrue(WatchRules.isWatched(2_000, 1_000))
        // A server time equal to the device's is not newer.
        assertNull(WatchRules.serverResume(5_000, serverSeenSec = 100, localUpdatedMs = 100_000))
    }

    @Test
    fun `a download with a finish time is passed on, and other statuses are open to request`() {
        assertEquals(TitleAction.Downloading(50, 99L), TitleActions.of(false, SeerrStatus.PROCESSING, SeerrDownload(10, 5, 99L)))
        assertEquals(TitleAction.Request, TitleActions.of(false, SeerrStatus.PARTIALLY_AVAILABLE, null))
        assertEquals(TitleAction.Play(false), TitleActions.of(true, SeerrStatus.AVAILABLE, null))
        assertEquals(TitleAction.Play(false), TitleActions.of(true, SeerrStatus.BLOCKLISTED, null))
    }

    @Test
    fun `the write key falls back to the series catalog without a server`() {
        assertEquals("series", ServerLibraryKey.writeKey(null, "series", false, "standalone"))
        assertEquals("movies", ServerLibraryKey.writeKey("movies", "series", true, "standalone"))
        assertEquals("own", ServerLibraryKey.readKey("own", null, null, false, "standalone"))
        assertEquals("movies", ServerLibraryKey.readKey(null, "movies", "series", true, "standalone"))
    }

    private val hour = 3_600_000L

    private fun local(position: Long, updatedMs: Long, duration: Long = hour) =
        WatchProgressEntity("v", "T", null, position, duration, updatedMs, isFinished = false, profileScope = "")

    @Test
    fun `a server watched mark with no length keeps the device's length`() {
        val merged = ServerMarks.merge("v", local(100, 1_000), ServerMarks.Server(0, 0, 1, seenSec = 5))!!
        assertTrue(merged.isFinished)
        assertEquals(100L, merged.positionMs)
        assertEquals(hour, merged.durationMs)
        assertEquals(5_000L, merged.updatedAt)
    }

    @Test
    fun `a part-way mark over a row with no length is taken`() {
        val merged = ServerMarks.merge("v", local(0, 1_000, duration = 0), ServerMarks.Server(500, 0, 0, seenSec = 5))!!
        assertEquals(500L, merged.positionMs)
        assertEquals(0L, merged.durationMs)
        assertFalse(merged.isFinished)
    }

    @Test
    fun `a server mark for a title the device never played makes a movie row`() {
        val made = ServerMarks.merge("v", null, ServerMarks.Server(700, hour, 0, seenSec = 0))!!
        assertEquals("movie", made.vodType)
        assertNull(made.seriesId)
        assertEquals(700L, made.positionMs)
        assertEquals(0L, made.updatedAt)
    }

    @Test
    fun `a mark with neither progress nor a view leaves the row alone`() {
        val row = local(100, 1_000)
        assertSame(row, ServerMarks.merge("v", row, ServerMarks.Server(0, hour, 0, seenSec = 99)))
        // Seen again after being watched, with a position: part way, not watched.
        assertFalse(ServerMarks.Server(10, hour, 2, 1).watched)
        assertTrue(ServerMarks.Server(10, hour, 2, 1).partWay)
    }

    @Test
    fun `merging every row keeps rows without marks and sorts newest first`() {
        val a = local(1, 3_000).copy(videoId = "a")
        val b = local(1, 1_000).copy(videoId = "b")
        val merged = ServerMarks.mergeAll(listOf(b, a), mapOf("b" to ServerMarks.Server(0, hour, 1, seenSec = 9)))
        assertEquals(listOf("b", "a"), merged.map { it.videoId })
        assertTrue(merged[0].isFinished)
    }
}
