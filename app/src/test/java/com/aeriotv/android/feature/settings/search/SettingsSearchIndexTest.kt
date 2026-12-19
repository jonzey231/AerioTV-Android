package com.aeriotv.android.feature.settings.search

import com.aeriotv.android.feature.settings.SettingsRoute
import com.aeriotv.android.feature.settings.SettingsSection
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SettingsSearchIndexTest {

    private fun titles(q: String, isTv: Boolean = false) =
        SettingsSearchIndex.search(q, isTv).map { it.title }

    @Test fun blankQueryReturnsNothing() {
        assertTrue(SettingsSearchIndex.search("   ", isTv = false).isEmpty())
    }

    @Test fun titlePrefixRanksFirstAndIsCaseInsensitive() {
        assertEquals("Buffer Size", titles("BUFF").first())
    }

    @Test fun keywordsFindSettingsByWhatTheyDo() {
        assertTrue("Surround Sound Passthrough" in titles("dolby"))
        assertTrue("Mode" in titles("dark mode"))
    }

    @Test fun everyWordMustMatch() {
        assertTrue(titles("buffer theme").isEmpty())
    }

    @Test fun tvOnlyRowsAreHiddenOnTouchAndTouchOnlyRowsOnTv() {
        assertTrue("Match Frame Rate" !in titles("frame rate", isTv = false))
        assertTrue("Match Frame Rate" in titles("frame rate", isTv = true))
        assertTrue("Edge Slide for Brightness" !in titles("brightness", isTv = true))
    }

    @Test fun aPageRanksAboveItsRowsOnATie() {
        val r = SettingsSearchIndex.search("player", isTv = false)
        assertEquals(SettingsRoute.Section(SettingsSection.Player), r.first().target)
        assertTrue(r.first().isPage)
    }

    @Test fun hiddenPagesAreFilteredOut() {
        val r = SettingsSearchIndex.search(
            "debug",
            isTv = false,
            visible = { it != SettingsRoute.Section(SettingsSection.Developer) },
        )
        assertTrue(r.none { it.target == SettingsRoute.Section(SettingsSection.Developer) })
    }

    @Test fun keysAreUnique() {
        val keys = SettingsSearchIndex.entries.map { it.key }
        assertEquals(keys.size, keys.toSet().size)
    }
}
