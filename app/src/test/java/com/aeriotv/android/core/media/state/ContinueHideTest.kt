package com.aeriotv.android.core.media.state

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ContinueHideTest {
    @Test fun aTitleNeverHiddenShows() = assertTrue(ContinueHide.visible(100, null))

    @Test fun aHiddenTitleStaysGoneUntilItIsWatchedAgain() {
        assertFalse(ContinueHide.visible(100, 100))
        assertFalse(ContinueHide.visible(90, 100))
        assertTrue(ContinueHide.visible(101, 100))
    }

    @Test fun movesAndShowsDoNotShareKeys() {
        assertEquals("m:7", ContinueHide.movieKey("7"))
        assertEquals("s:7", ContinueHide.showKey("7"))
    }

    @Test fun theListIsCappedAndKeepsTheNewest() {
        var map = emptyMap<String, Long>()
        for (i in 1..250) map = ContinueHide.hide(map, "m:$i", i.toLong())
        assertEquals(200, map.size)
        assertTrue("m:250" in map)
        assertFalse("m:1" in map)
    }
}
