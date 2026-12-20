package com.aeriotv.android.feature.movies

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class YearInTitleTest {
    @Test
    fun yearComesFromTheTitleWhenTheFieldIsEmpty() {
        assertEquals(2026, yearInTitle("'Tis the Season for Setups (2026)"))
        assertNull(yearInTitle("'Tis the Season for Setups"))
    }

    @Test
    fun theFirstYearInTheNameIsTheYearOnEveryApp() {
        // Apple and Roku read the first "(YYYY)"; Android does the same so all three pair alike.
        assertEquals(1982, yearInTitle("Copper Canyon (1982) (2049)"))
        assertEquals(2019, yearInTitle("Copper Canyon (2019) Extended Cut"))
        assertNull(yearInTitle("Copper Canyon (Director's Cut)"))
        assertNull(yearInTitle("Copper Canyon 2019"))
    }
}
