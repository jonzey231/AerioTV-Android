package com.aeriotv.android.core.data.repository

import org.junit.Assert.assertEquals
import org.junit.Test

class CatchupHistoryLimitTest {
    @Test
    fun allKeepsWhatTheServerOffers() {
        assertEquals(14, cappedCatchupDays(channelDays = 14, limitDays = 0))
    }

    @Test
    fun aLimitShortensButNeverExtends() {
        assertEquals(3, cappedCatchupDays(channelDays = 14, limitDays = 3))
        assertEquals(2, cappedCatchupDays(channelDays = 2, limitDays = 7))
    }

    @Test
    fun aChannelWithoutCatchupStaysWithout() {
        assertEquals(0, cappedCatchupDays(channelDays = 0, limitDays = 7))
    }

    @Test
    fun theWindowDropsRowsOlderThanTheLimit() {
        val now = 100 * EpgHistoryWindow.DAY_MS
        val window = EpgHistoryWindow(mapOf("a" to cappedCatchupDays(14, 3)), now)
        assertEquals(true, window.keeps("a", now - 2 * EpgHistoryWindow.DAY_MS))
        assertEquals(false, window.keeps("a", now - 4 * EpgHistoryWindow.DAY_MS))
    }
}
