package com.aeriotv.android.feature.livetv.grid

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A focused program cell too narrow for its title is drawn as a readable
 * label tile, inside the strip. Numbers are px on a 1080p TV (2 px per dp):
 * an 80 px text floor, a 440 px cap, a 1620 px strip.
 */
class FocusedSliverTest {

    private val floor = 80f
    private val cap = 440f
    private val strip = 1620f
    private val pad = 10f

    @Test fun onlyAFocusedCellBelowTheTextFloorGetsALabel() {
        assertTrue(FocusedSliver.needsLabel(focused = true, cellWidth = 50f, textFloor = floor))
        assertTrue(FocusedSliver.needsLabel(focused = true, cellWidth = 6f, textFloor = floor))
        // At the floor the cell draws its own title.
        assertFalse(FocusedSliver.needsLabel(focused = true, cellWidth = 80f, textFloor = floor))
        assertFalse(FocusedSliver.needsLabel(focused = true, cellWidth = 300f, textFloor = floor))
        // Every other narrow cell stays as it was: no text.
        assertFalse(FocusedSliver.needsLabel(focused = false, cellWidth = 50f, textFloor = floor))
    }

    @Test fun theTileFitsItsTitle() {
        assertEquals(220f, FocusedSliver.width(titleWidth = 200f, padding = pad, cellWidth = 50f, textFloor = floor, maxWidth = cap, stripWidth = strip), 0f)
    }

    @Test fun aShortTitleStillGetsTheTextFloor() {
        assertEquals(80f, FocusedSliver.width(titleWidth = 20f, padding = pad, cellWidth = 50f, textFloor = floor, maxWidth = cap, stripWidth = strip), 0f)
    }

    @Test fun aLongTitleStopsAtTheCap() {
        assertEquals(cap, FocusedSliver.width(titleWidth = 900f, padding = pad, cellWidth = 50f, textFloor = floor, maxWidth = cap, stripWidth = strip), 0f)
        // And the measure is told so, so the title ends in an ellipsis inside the tile.
        assertEquals(420f, FocusedSliver.maxTitleWidth(pad, cap, strip), 0f)
    }

    @Test fun aNarrowStripCapsTheTile() {
        assertEquals(300f, FocusedSliver.width(titleWidth = 900f, padding = pad, cellWidth = 50f, textFloor = floor, maxWidth = cap, stripWidth = 300f), 0f)
        assertEquals(280f, FocusedSliver.maxTitleWidth(pad, cap, 300f), 0f)
        assertEquals(1f, FocusedSliver.maxTitleWidth(pad, cap, 0f), 0f)
    }

    @Test fun theTileStartsWhereTheProgramDoes() {
        assertEquals(0f, FocusedSliver.left(cellLeft = 0f, width = 220f, stripWidth = strip), 0f)
        assertEquals(600f, FocusedSliver.left(cellLeft = 600f, width = 220f, stripWidth = strip), 0f)
    }

    @Test fun atTheRightEdgeTheTileIsPulledBackInside() {
        assertEquals(1400f, FocusedSliver.left(cellLeft = 1590f, width = 220f, stripWidth = strip), 0f)
        // Never left of the strip, even when the strip is narrower than the tile.
        assertEquals(0f, FocusedSliver.left(cellLeft = 10f, width = 220f, stripWidth = 100f), 0f)
    }
}
