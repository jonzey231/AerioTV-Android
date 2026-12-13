package com.aeriotv.android.core.ui

import androidx.compose.ui.graphics.Color
import com.aeriotv.android.core.preferences.GuideColors
import com.aeriotv.android.core.preferences.GuideStyle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class GuideStudioPaletteTest {
    @Test fun autoFollowsTheStyle() {
        assertTrue(guideStudioActive(GuideColors.AUTO, GuideStyle.BROADCAST, isDark = true))
        assertFalse(guideStudioActive(GuideColors.AUTO, GuideStyle.CLASSIC, isDark = true))
    }

    @Test fun studioCanBeChosenOnClassicAndThemeWinsOnBroadcast() {
        assertTrue(guideStudioActive(GuideColors.STUDIO, GuideStyle.CLASSIC, isDark = true))
        assertFalse(guideStudioActive(GuideColors.THEME, GuideStyle.BROADCAST, isDark = true))
    }

    @Test fun lightAppearanceNeverUsesStudio() {
        assertFalse(guideStudioActive(GuideColors.STUDIO, GuideStyle.BROADCAST, isDark = false))
    }

    @Test fun unknownChoiceBehavesAsAuto() {
        assertEquals(GuideColors.AUTO, GuideColors.normalize("neon"))
        assertEquals(GuideColors.AUTO, GuideColors.normalize(null))
        assertTrue(guideStudioActive("neon", GuideStyle.BROADCAST, isDark = true))
    }

    @Test fun layersAreDistinctAndOrderedByBrightness() {
        val p = guideStudioPalette(Color(0xFF0A1628), Color(0xFF1AC4D8))
        val lum = listOf(p.rail, p.cell).map { it.red + it.green + it.blue }
        assertTrue("cell is lighter than the rail", lum[1] > lum[0])
        assertNotEquals(p.cell, p.airing)
        assertNotEquals(p.airing, p.focus)
        assertEquals(1f, p.rail.alpha, 0f)
    }

    @Test fun mixAtThemeBackgroundIsOpaqueEvenForTranslucentInput() {
        val p = guideStudioPalette(Color(0x800A1628), Color(0x801AC4D8))
        listOf(p.rail, p.cell, p.airing).forEach { assertEquals(1f, it.alpha, 0f) }
    }
}
