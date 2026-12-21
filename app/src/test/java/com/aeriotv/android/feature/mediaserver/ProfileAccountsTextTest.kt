package com.aeriotv.android.feature.mediaserver

import org.junit.Assert.assertEquals
import org.junit.Test

class ProfileAccountsTextTest {
    @Test fun `without Emby the words are what they always were`() {
        assertEquals("Separate Plex account for each profile", ProfileAccountsText.title(emby = false))
        assertEquals("Each profile signs in to Plex on its own, with its own watch history.", ProfileAccountsText.note(perProfile = true, emby = false))
        assertEquals("All profiles use the same Plex sign-in.", ProfileAccountsText.note(perProfile = false, emby = false))
    }

    @Test fun `with Emby they cover every media server`() {
        assertEquals("Separate media server account for each profile", ProfileAccountsText.title(emby = true))
        assertEquals("Each profile signs in to your media servers on its own, with its own watch history.", ProfileAccountsText.note(perProfile = true, emby = true))
        assertEquals("All profiles use the same media server sign-ins.", ProfileAccountsText.note(perProfile = false, emby = true))
    }
}
