package com.aeriotv.android.core.ui

import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The one flag chip shape. The grid's canvas and the EpgFlagBadge composable
 * both read these numbers, so a Broadcast cell, a Classic cell, the banner and
 * a sheet cannot drift apart again.
 */
class EpgBadgeStyleTest {

    @Test
    fun aChipIsItsLetteringPlusThePaddingOnBothSides() {
        assertEquals(26f, EpgBadgeStyle.chipWidth(textWidth = 20f, padH = 3f), 0f)
        assertEquals(12f, EpgBadgeStyle.chipHeight(textHeight = 10f, padV = 1f), 0f)
    }

    @Test
    fun theCornerIsASmallRadiusNotAPill() {
        // A pill's radius is half the chip's height; the grid's chip is about 12 dp tall.
        assertEquals(3.dp, EpgBadgeStyle.CORNER)
        assertTrue(EpgBadgeStyle.CORNER < 6.dp)
    }

    @Test
    fun theCompactChipIsTighterThanTheRoomyOne() {
        assertTrue(EpgBadgeStyle.COMPACT_PAD_H < EpgBadgeStyle.PAD_H)
        assertTrue(EpgBadgeStyle.GRID_FONT.value < EpgBadgeStyle.COMPACT_FONT.value)
    }
}
