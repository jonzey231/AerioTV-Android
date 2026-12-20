package com.aeriotv.android.core.media

import org.junit.Assert.assertEquals
import org.junit.Test

class MediaScopeTest {
    @Test fun sharedWhenOff() {
        assertEquals("", MediaScope.suffix(perProfile = false, token = "abc"))
        assertEquals("", MediaScope.suffix(perProfile = false, token = ""))
    }

    @Test fun defaultProfileKeepsItsOwnKeys() {
        assertEquals("", MediaScope.suffix(perProfile = true, token = ""))
    }

    @Test fun otherProfilesGetTheirOwn() {
        assertEquals("@prof:abc", MediaScope.suffix(perProfile = true, token = "abc"))
    }
}
