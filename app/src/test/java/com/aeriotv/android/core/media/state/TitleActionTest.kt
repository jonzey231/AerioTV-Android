package com.aeriotv.android.core.media.state

import com.aeriotv.android.core.media.seerr.SeerrDownload
import com.aeriotv.android.core.media.seerr.SeerrStatus
import org.junit.Assert.assertEquals
import org.junit.Test

class TitleActionTest {
    private fun of(status: SeerrStatus?, playable: Boolean = false, download: SeerrDownload? = null) =
        TitleActions.of(playable, status, download)

    @Test fun whatCanBePlayedIsPlayed() {
        assertEquals(TitleAction.Play(false), of(null, playable = true))
        assertEquals(TitleAction.Play(false), of(SeerrStatus.PENDING, playable = true))
        assertEquals(TitleAction.Play(true), of(SeerrStatus.PARTIALLY_AVAILABLE, playable = true))
    }

    @Test fun withoutARequestServerNothingIsOffered() {
        assertEquals(TitleAction.Unavailable, of(null))
    }

    @Test fun requestStates() {
        assertEquals(TitleAction.Request, of(SeerrStatus.UNKNOWN))
        assertEquals(TitleAction.Request, of(SeerrStatus.DELETED))
        assertEquals(TitleAction.Requested, of(SeerrStatus.PENDING))
        assertEquals(TitleAction.Requested, of(SeerrStatus.PROCESSING))
        assertEquals(TitleAction.Downloading(75), of(SeerrStatus.PROCESSING, download = SeerrDownload(100, 25)))
        assertEquals(TitleAction.Unavailable, of(SeerrStatus.BLOCKLISTED))
    }

    @Test
    fun availableOnTheRequestServerButNotInTheLibrary() {
        assertEquals(TitleAction.NotInLibraryYet, TitleActions.of(false, SeerrStatus.AVAILABLE, null))
    }
}
