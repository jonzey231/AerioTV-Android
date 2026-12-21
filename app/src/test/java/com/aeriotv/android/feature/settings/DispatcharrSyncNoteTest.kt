package com.aeriotv.android.feature.settings

import org.junit.Assert.assertEquals
import org.junit.Test

class DispatcharrSyncNoteTest {
    @Test fun `a Plex home reads what it always did`() = assertEquals(
        "Each profile syncs as its own Dispatcharr user. Playlists never sync here. Your Plex sign-in does. Admins on your Dispatcharr server can view synced data.",
        dispatcharrSyncNote(othersConnected = false),
    )

    @Test fun `with Emby signed in the note covers both sign-ins`() = assertEquals(
        "Each profile syncs as its own Dispatcharr user. Playlists never sync here. Your media server sign-ins do. Admins on your Dispatcharr server can view synced data.",
        dispatcharrSyncNote(othersConnected = true),
    )
}
