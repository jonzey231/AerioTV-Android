package com.aeriotv.android.core.media.requests

import com.aeriotv.android.feature.mediaserver.requestRows
import org.junit.Assert.assertEquals
import org.junit.Test

class RequestRowsTest {
    private fun title(id: Int, movie: Boolean) = RequestedTitle(id, movie, "Title $id")

    @Test fun rowsAreSplitByTabAndEmptyOnesLeftOut() {
        val rows = requestRows(
            ready = listOf(title(1, true)),
            open = listOf(
                OpenRequest(title(1, true), RequestState.SEARCHING),
                OpenRequest(title(2, false), RequestState.DOWNLOADING, 40),
            ),
        )
        assertEquals(listOf("Ready to Watch"), rows.getValue(true).map { it.title })
        assertEquals(listOf("My Requests"), rows.getValue(false).map { it.title })
        assertEquals("Downloading 40%", rows.getValue(false).single().notes[2])
    }
}
