package com.aeriotv.android.feature.movies

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BrowseModelTest {
    @Test fun theHolidayInSeasonIsTheNarrowestOne() {
        assertEquals(SeasonalCollection.Christmas, BrowseModel.seasonal(12))
        assertEquals(SeasonalCollection.Thanksgiving, BrowseModel.seasonal(11))
        assertEquals(SeasonalCollection.Halloween, BrowseModel.seasonal(10))
        assertEquals(SeasonalCollection.Valentines, BrowseModel.seasonal(2))
        assertEquals(SeasonalCollection.Easter, BrowseModel.seasonal(4))
        assertNull(BrowseModel.seasonal(7))
    }

    @Test fun theViewRowEndsWithTheHolidayWhenThereIsOne() {
        val row = BrowseModel.viewChoices(SeasonalCollection.Christmas)
        assertEquals(
            listOf(MediaSubTab.FOR_YOU.name, MediaSubTab.LIBRARY.name, MediaSubTab.BROWSE.name, "season:christmas"),
            row.map { it.key },
        )
        assertEquals(3, BrowseModel.viewChoices(null).size)
    }

    @Test fun browseIsCalledBrowse() {
        assertEquals("Browse", MediaSubTab.BROWSE.label)
    }

    @Test fun theChipNamesThePickAndItsCount() {
        assertEquals("Christmas  48", BrowseModel.chipLabel("Christmas", 48))
        assertEquals("Disney", BrowseModel.chipLabel("Disney", null))
    }

    @Test fun inSeasonFollowsTheMonths() {
        assertTrue(BrowseModel.inSeason(SeasonalCollection.Christmas, 12))
        assertFalse(BrowseModel.inSeason(SeasonalCollection.Easter, 12))
        assertEquals("Networks", BrowseModel.brandsTitle(false))
    }
}
