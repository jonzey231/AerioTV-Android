package com.aeriotv.android.feature.mediaserver

import com.aeriotv.android.core.media.requests.OpenRequest
import com.aeriotv.android.core.media.requests.RequestState
import com.aeriotv.android.core.media.requests.RequestedTitle
import com.aeriotv.android.feature.movies.MediaItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DownloadTagTest {
    private val downloading = listOf(
        OpenRequest(RequestedTitle(10, true, "A Baby Reindeer's First Christmas", 2020), RequestState.DOWNLOADING, 31),
    )

    private fun card(key: String, year: Int? = 2020, title: String = "A Baby Reindeer's First Christmas") =
        MediaItem(key = key, title = title, year = year, rating = null, posterUrl = null, category = null)

    @Test fun thePlaylistCardAndTheRequestCardSayHowFarItIs() {
        assertEquals("Downloading 31%", DownloadTag.of(card("m:uuid"), downloading))
        assertEquals("Downloading 31%", DownloadTag.of(card("request:movie:10"), downloading))
    }

    @Test fun anotherYearOrAShowOfTheSameNameIsLeftAlone() {
        assertNull(DownloadTag.of(card("m:uuid", year = 1990), downloading))
        assertNull(DownloadTag.of(card("s:4"), downloading))
        assertNull(DownloadTag.of(card("request:movie:11"), downloading))
    }
}
