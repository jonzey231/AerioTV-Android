package com.aeriotv.android.feature.mediaserver

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ServerSetupRuleTest {

    @Test
    fun aChildOnlyDeviceOrOneSignedInAlreadySkipsTheStep() {
        assertEquals(ServerStepKind.Hidden, ServerSetupRule.kind(childOnly = true, signedInHere = false, householdUsesPlex = true))
        assertEquals(ServerStepKind.Hidden, ServerSetupRule.kind(childOnly = false, signedInHere = true, householdUsesPlex = false))
    }

    @Test
    fun anotherDevicesSetupLeavesOnlyTheSignIn() {
        assertEquals(ServerStepKind.Finish, ServerSetupRule.kind(childOnly = false, signedInHere = false, householdUsesPlex = true))
        assertEquals(ServerStepKind.Offer, ServerSetupRule.kind(childOnly = false, signedInHere = false, householdUsesPlex = false))
    }

    @Test
    fun theAccountQuestionNeedsTwoAdults() {
        assertFalse(ServerSetupRule.asksAboutAccounts(1))
        assertTrue(ServerSetupRule.asksAboutAccounts(2))
    }

    @Test
    fun theFinishLineNamesTheServerWhenKnown() {
        assertEquals("Your home uses Plex on Den. Sign in to finish setting up this device.", ServerSetupCopy.finishBody("Den"))
        assertEquals("Your home uses Plex. Sign in to finish setting up this device.", ServerSetupCopy.finishBody(null))
    }
}
