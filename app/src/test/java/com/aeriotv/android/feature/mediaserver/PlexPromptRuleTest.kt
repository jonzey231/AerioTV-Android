package com.aeriotv.android.feature.mediaserver

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PlexPromptRuleTest {
    @Test fun aProfileWithNoSignInInAPlexHouseholdIsAsked() {
        assertTrue(PlexPromptRule.show(householdHasPlex = true, signedIn = false, isChild = false, dismissed = false))
    }

    @Test fun nobodyElseIs() {
        assertFalse(PlexPromptRule.show(householdHasPlex = false, signedIn = false, isChild = false, dismissed = false))
        assertFalse(PlexPromptRule.show(householdHasPlex = true, signedIn = true, isChild = false, dismissed = false))
        assertFalse(PlexPromptRule.show(householdHasPlex = true, signedIn = false, isChild = true, dismissed = false))
        assertFalse(PlexPromptRule.show(householdHasPlex = true, signedIn = false, isChild = false, dismissed = true))
    }
}
