package com.aeriotv.android.feature.mediaserver

import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.MutableStateFlow

/** View models screen tests hand in where a screen asks for them and the test is about something else. */
object ScreenFakes {
    /** Emby not set up and no sign-in under way. */
    fun idleEmby(): EmbyViewModel = mockk(relaxed = true) {
        every { ui } returns MutableStateFlow(EmbyViewModel.Ui())
        every { setup } returns MutableStateFlow(null)
    }

    /** Jellyfin not set up and no sign-in under way. */
    fun idleJellyfin(): JellyfinViewModel = mockk(relaxed = true) {
        every { ui } returns MutableStateFlow(JellyfinViewModel.Ui())
        every { setup } returns MutableStateFlow(null)
    }

    /** One server set up: no title has a copy on another. */
    fun noOtherCopies(): ServerCopyViewModel = mockk(relaxed = true) {
        every { revision } returns MutableStateFlow(0)
        coEvery { otherCopies(any(), any(), any()) } returns emptyList()
        coEvery { ratingKeys(any(), any(), any()) } returns emptyList()
    }
}
