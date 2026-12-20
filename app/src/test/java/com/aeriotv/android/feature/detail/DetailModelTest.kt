package com.aeriotv.android.feature.detail

import com.aeriotv.android.core.media.state.TitleAction
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DetailModelTest {
    private fun action(label: String, tvRow: Boolean = false) = DetailAction(label, DetailIcon.INFO, tvRow = tvRow) {}

    @Test
    fun `four or fewer actions all get a round button`() {
        val (round, more) = DetailLayout.phone(listOf(action("a"), action("b"), action("c"), action("d")))
        assertEquals(listOf("a", "b", "c", "d"), round.map { it.label })
        assertTrue(more.isEmpty())
    }

    @Test
    fun `a fifth action moves the last ones behind More`() {
        val (round, more) = DetailLayout.phone(listOf("a", "b", "c", "d", "e").map { action(it) })
        assertEquals(listOf("a", "b", "c"), round.map { it.label })
        assertEquals(listOf("d", "e"), more.map { it.label })
    }

    @Test
    fun `tv keeps only marked actions beside the play buttons`() {
        val (row, more) = DetailLayout.tv(listOf(action("Watchlist", tvRow = true), action("Trailer"), action("Get on Plex", tvRow = true)))
        assertEquals(listOf("Watchlist", "Get on Plex"), row.map { it.label })
        assertEquals(listOf("Trailer"), more.map { it.label })
    }

    @Test
    fun `time left rounds up and switches to hours`() {
        assertEquals("42 min left", DetailCopy.timeLeft(positionMs = 60_000L * 86 + 1_000, durationMs = 60_000L * 128))
        assertEquals("1h 5m left", DetailCopy.timeLeft(positionMs = 60_000L * 10, durationMs = 60_000L * 75))
        assertNull(DetailCopy.timeLeft(positionMs = 0L, durationMs = 60_000L))
        assertNull(DetailCopy.timeLeft(positionMs = 5_000L, durationMs = 0L))
    }

    @Test
    fun `progress is clamped and absent without a length`() {
        assertEquals(0.5f, DetailCopy.progress(50L, 100L)!!, 0.0001f)
        assertNull(DetailCopy.progress(50L, 0L))
    }

    @Test
    fun `request status reads the same on the badge and the card`() {
        val downloading = TitleAction.Downloading(64, finishesAtMs = 1_000L + 25 * 60_000L)
        assertEquals("Downloading 64%", DetailCopy.statusBadge(downloading))
        val card = DetailCopy.statusCard(downloading, nowMs = 1_000L)!!
        assertEquals("Downloading to Plex", card.title)
        assertEquals(64, card.percent)
        assertEquals("About 25 min left", card.detail)
        assertEquals("Requested", DetailCopy.statusBadge(TitleAction.Requested))
        assertNull(DetailCopy.statusBadge(TitleAction.Request))
        assertNull(DetailCopy.statusCard(TitleAction.Request, 0L))
    }

    @Test
    fun `a request offers Get on Plex, then shows where it stands`() {
        var asked = false
        val open = DetailRequestParts.of(TitleAction.Request, 0L) { asked = true }
        assertEquals("Get on Plex", open.action?.label)
        val get = open.action!!
        assertTrue(get.tvRow && get.accent)
        assertNull(open.badge)
        get.onClick()
        assertTrue(asked)

        val waiting = DetailRequestParts.of(TitleAction.Requested, 0L) {}
        assertNull(waiting.action)
        assertEquals("Requested", waiting.badge)
        assertEquals("Requested for Plex", waiting.status?.title)

        assertEquals(DetailRequestParts.NONE, DetailRequestParts.of(null, 0L) {})
    }

    @Test
    fun `source badge says where it plays, or that the server lacks it`() {
        assertEquals("Plex + Playlist", DetailCopy.sourceBadge(onServer = true, inPlaylist = true))
        assertEquals("In Playlist", DetailCopy.sourceBadge(onServer = false, inPlaylist = true))
        assertEquals("On Plex", DetailCopy.sourceBadge(onServer = true, inPlaylist = false))
        assertEquals("Partly on Plex", DetailCopy.sourceBadge(onServer = true, inPlaylist = false, partly = true))
        assertEquals("Not on Plex yet", DetailCopy.sourceBadge(onServer = false, inPlaylist = false))
    }
}
