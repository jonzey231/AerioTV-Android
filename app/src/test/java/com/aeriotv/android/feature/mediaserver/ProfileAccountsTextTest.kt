package com.aeriotv.android.feature.mediaserver

import org.junit.Assert.assertEquals
import org.junit.Test

class ProfileAccountsTextTest {
    @Test fun `with Plex alone the words are what they always were`() {
        assertEquals("Separate Plex account for each profile", ProfileAccountsText.title(others = false))
        assertEquals("Each profile signs in to Plex on its own, with its own watch history.", ProfileAccountsText.note(perProfile = true, others = false))
        assertEquals("All profiles use the same Plex sign-in.", ProfileAccountsText.note(perProfile = false, others = false))
    }

    @Test fun `with any other server they cover every media server`() {
        assertEquals("Separate media server account for each profile", ProfileAccountsText.title(others = true))
        assertEquals("Each profile signs in to your media servers on its own, with its own watch history.", ProfileAccountsText.note(perProfile = true, others = true))
        assertEquals("All profiles use the same media server sign-ins.", ProfileAccountsText.note(perProfile = false, others = true))
    }
}
