package com.aeriotv.android.feature.ondemand

import com.aeriotv.android.feature.detail.DetailAction
import com.aeriotv.android.feature.detail.DetailIcon
import com.aeriotv.android.feature.detail.DetailLayout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TitleDetailPartsTest {
    private val everything = TitleDetailCallbacks(
        onToggleWatchlist = {},
        onTrailer = {},
        onTmdb = {},
        onVersion = "4K" to {},
        onRemoveContinue = {},
    )

    @Test
    fun `a resumed movie keeps Watchlist, Trailer and Start Over on the phone row`() {
        val actions = titleActions(inWatchlist = false, startOver = {}, request = null, callbacks = everything)
        assertEquals(
            listOf("Watchlist", "Trailer", "Start Over", "Version: 4K", "View on TMDB", "Remove from Continue Watching"),
            actions.map { it.label },
        )
        val (round, more) = DetailLayout.phone(actions)
        assertEquals(listOf("Watchlist", "Trailer", "Start Over"), round.map { it.label })
        assertEquals(3, more.size)
        assertTrue(actions.last().danger)
    }

    @Test
    fun `Get on Plex sits next to Watchlist and stays on the TV row`() {
        val get = DetailAction("Get on Plex", DetailIcon.REQUEST, accent = true, tvRow = true) {}
        val actions = titleActions(
            inWatchlist = true,
            startOver = null,
            request = get,
            callbacks = TitleDetailCallbacks({}, onTrailer = {}, onTmdb = null, onVersion = null, onRemoveContinue = null),
        )
        assertEquals(listOf("On Watchlist", "Get on Plex", "Trailer"), actions.map { it.label })
        assertEquals(listOf("On Watchlist", "Get on Plex"), DetailLayout.tv(actions).first.map { it.label })
    }
}
