package com.aeriotv.android.feature.main

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * The guide's remote hint strip keeps the whole row unless the corner mini
 * player really sits beside it.
 */
class GuideHintStripWidthTest {

    // A 1080p TV is 960 dp wide; the strip's line ends near 76 dp there.
    private val screen = 960f
    private val stripBottom = 76f

    @Test fun noMiniUsesTheWholeRow() {
        assertEquals(912f, GuideHintStripWidth.maxWidthDp(screen, miniActive = false, miniTopDp = null, stripBottomDp = stripBottom), 0f)
        // A stale banner position does not matter without a mini.
        assertEquals(912f, GuideHintStripWidth.maxWidthDp(screen, miniActive = false, miniTopDp = 60f, stripBottomDp = stripBottom), 0f)
    }

    @Test fun aMiniUnderTheStripDoesNotNarrowIt() {
        // Channel Preview: the mini's top is the banner art's top, under the strip.
        assertEquals(912f, GuideHintStripWidth.maxWidthDp(screen, miniActive = true, miniTopDp = 82.5f, stripBottomDp = stripBottom), 0f)
        assertEquals(912f, GuideHintStripWidth.maxWidthDp(screen, miniActive = true, miniTopDp = stripBottom, stripBottomDp = stripBottom), 0f)
    }

    @Test fun aMiniBesideTheStripKeepsItCenteredAndClear() {
        // No banner: the mini rises to the tab bar and shares the band.
        assertEquals(510f, GuideHintStripWidth.maxWidthDp(screen, miniActive = true, miniTopDp = null, stripBottomDp = stripBottom), 0f)
        // A banner whose art starts above the strip's bottom edge.
        assertEquals(510f, GuideHintStripWidth.maxWidthDp(screen, miniActive = true, miniTopDp = 70f, stripBottomDp = stripBottom), 0f)
    }

    @Test fun aNarrowScreenKeepsAMinimum() {
        assertEquals(160f, GuideHintStripWidth.maxWidthDp(400f, miniActive = true, miniTopDp = null, stripBottomDp = stripBottom), 0f)
        assertEquals(160f, GuideHintStripWidth.maxWidthDp(100f, miniActive = false, miniTopDp = null, stripBottomDp = stripBottom), 0f)
    }
}
