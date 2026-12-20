package com.aeriotv.android.core.media

import com.aeriotv.android.core.data.db.entity.MediaServerItemEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class LibraryIdentityTest {
    private fun item(key: String, title: String = "Title", offset: Long = 0, tmdb: String? = "1") = MediaServerItemEntity(
        ratingKey = key, kind = "movie", title = title, year = 2020, tmdbId = tmdb, thumb = "/t/$key",
        durationMs = 100, viewOffsetMs = offset, viewCount = 0, lastViewedAt = 0,
    )

    @Test
    fun watchingProgressDoesNotChangeIt() {
        assertEquals(LibraryIdentity.of(listOf(item("1"))), LibraryIdentity.of(listOf(item("1", offset = 5_000))))
    }

    @Test
    fun aNewTitleChangesIt() {
        assertNotEquals(LibraryIdentity.of(listOf(item("1"))), LibraryIdentity.of(listOf(item("1"), item("2"))))
    }

    @Test
    fun aRenamedTitleOrNewMatchIdChangesIt() {
        val base = LibraryIdentity.of(listOf(item("1")))
        assertNotEquals(base, LibraryIdentity.of(listOf(item("1", title = "Other"))))
        assertNotEquals(base, LibraryIdentity.of(listOf(item("1", tmdb = "2"))))
    }
}
