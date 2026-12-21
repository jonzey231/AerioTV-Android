package com.aeriotv.android.core.data.db

import android.app.Application
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.aeriotv.android.core.data.db.dao.MediaServerDao
import com.aeriotv.android.core.data.db.dao.MediaServerDao.Companion.SERVER_GENERATION
import com.aeriotv.android.core.data.db.dao.ServerRowContent
import com.aeriotv.android.core.data.db.dao.ServerSearchRow
import com.aeriotv.android.core.data.db.dao.VodMatchRow
import com.aeriotv.android.core.data.db.entity.MediaServerItemEntity
import com.aeriotv.android.core.data.db.entity.MediaServerLinkEntity
import com.aeriotv.android.core.data.db.entity.VodTitleEntity
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Every query of [MediaServerDao], against the real schema in an in-memory database. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = Application::class)
class MediaServerDaoTest {
    private lateinit var db: AerioDatabase
    private lateinit var dao: MediaServerDao

    @Before
    fun open() {
        db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), AerioDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        dao = db.mediaServerDao()
    }

    @After
    fun close() = db.close()

    private fun item(
        key: String,
        kind: String = "m",
        title: String = "Title $key",
        tmdb: String? = null,
        duration: Long = 0,
        offset: Long = 0,
        viewedAt: Long = 0,
        year: Int? = 2000,
    ) = MediaServerItemEntity(key, kind, title, year, tmdb, "/thumb/$key", duration, offset, 0, viewedAt)

    private fun row(
        itemKey: String,
        playlist: String = "p1",
        kind: String = "m",
        title: String = "Row $itemKey",
        tmdb: String? = null,
        clean: String = title.lowercase(),
        generation: Long = 1,
        sortKey: String = title.lowercase(),
    ) = VodTitleEntity(
        playlistKey = playlist, kind = kind, itemKey = itemKey, title = title, sortKey = sortKey,
        bucket = title.first().uppercase(), year = 2001, rating = null, ratingValue = null, posterUrl = "/p/$itemKey",
        category = null, tmdbId = tmdb, normTitle = title.lowercase(), cleanTitle = clean, artKey = "a$itemKey",
        payload = "{}", generation = generation,
    )

    @Test
    fun `items are kept by kind, read by key and replaced on a second insert`() = runTest {
        dao.insertItems(listOf(item("1"), item("2", kind = "s"), item("3")))
        assertEquals(setOf("1", "3"), dao.items("m").map { it.ratingKey }.toSet())
        assertEquals(listOf("2"), dao.items("s").map { it.ratingKey })
        assertEquals("Title 1", dao.item("1")?.title)
        assertNull(dao.item("missing"))

        dao.insertItems(listOf(item("1", title = "Renamed")))
        assertEquals("Renamed", dao.item("1")?.title)
        assertEquals(2, dao.items("m").size)

        dao.clearItems()
        assertTrue(dao.items("m").isEmpty())
        assertTrue(dao.items("s").isEmpty())
    }

    @Test
    fun `links are read by playlist and kind, replaced, deleted and cleared`() = runTest {
        dao.insertLinks(
            listOf(
                MediaServerLinkEntity("p1", "m", "a", "r1"),
                MediaServerLinkEntity("p1", "m", "b", "r2"),
                MediaServerLinkEntity("p1", "s", "10", "r3"),
                MediaServerLinkEntity("p2", "m", "a", "r9"),
            ),
        )
        assertEquals("r1", dao.linkedRatingKeys("p1", "m", "a").firstOrNull())
        assertEquals("r9", dao.linkedRatingKeys("p2", "m", "a").firstOrNull())
        assertNull(dao.linkedRatingKeys("p1", "s", "a").firstOrNull())
        assertEquals(setOf("a", "b"), dao.linkedItemKeys("p1", "m").toSet())
        assertEquals(listOf("r3"), dao.links("p1", "s").map { it.ratingKey })

        // Another server's copy of the same playlist title is a second link beside the first; the
        // same copy again replaces itself.
        dao.insertLinks(listOf(MediaServerLinkEntity("p1", "m", "a", "r5"), MediaServerLinkEntity("p1", "m", "a", "r1")))
        assertEquals(setOf("r1", "r5"), dao.linkedRatingKeys("p1", "m", "a").toSet())
        assertEquals("a", dao.linkedItemKey("p1", "m", "r5"))
        assertNull(dao.linkedItemKey("p1", "s", "r5"))
        // Linked in another playlist only: not a title of this one.
        assertNull(dao.linkedItemKey("p1", "m", "r9"))
        assertEquals("a", dao.linkedItemKey("p2", "m", "r9"))

        dao.deleteLinks("p1", "m")
        assertTrue(dao.links("p1", "m").isEmpty())
        assertEquals(1, dao.links("p1", "s").size)
        assertEquals(1, dao.links("p2", "m").size)

        dao.clearLinks()
        assertTrue(dao.links("p1", "s").isEmpty())
        assertTrue(dao.links("p2", "m").isEmpty())
    }

    @Test
    fun `matching lookups read playlist rows only, never the server's own`() = runTest {

        dao.insertServerRow(row("a", tmdb = "100", title = "Alien"))
        dao.insertServerRow(row("b", tmdb = "200", title = "Brazil"))
        dao.insertServerRow(row("c", kind = "s", tmdb = "100", title = "Cheers"))
        dao.insertServerRow(row("d", playlist = "p2", tmdb = "100", title = "Dune"))
        dao.insertServerRow(row("srv:1", tmdb = "100", title = "Alien", generation = SERVER_GENERATION))

        assertEquals(
            listOf(VodMatchRow("a", "100", "alien", 2001)),
            dao.playlistByTmdb("p1", "m", listOf("100", "300")),
        )
        assertEquals(setOf("a", "b"), dao.playlistByTmdb("p1", "m", listOf("100", "200")).map { it.itemKey }.toSet())
        assertTrue(dao.playlistByTmdb("p1", "m", listOf("999")).isEmpty())

        assertEquals(listOf("b"), dao.playlistByTitle("p1", "m", listOf("brazil")).map { it.itemKey })
        assertEquals(listOf("a"), dao.playlistByTitle("p1", "m", listOf("alien")).map { it.itemKey })
        assertEquals(listOf("c"), dao.playlistByTitle("p1", "s", listOf("cheers")).map { it.itemKey })
    }

    @Test
    fun `server rows are kept apart, updated in place, deleted by key and cleared`() = runTest {
        dao.insertServerRow(row("a"))
        assertTrue(dao.insertServerRow(row("srv:1", title = "Old", generation = SERVER_GENERATION)) > 0)
        dao.insertServerRow(row("srv:2", title = "Two", generation = SERVER_GENERATION))
        // A second insert of the same key is ignored, not replaced.
        assertEquals(-1L, dao.insertServerRow(row("srv:1", title = "Ignored", generation = SERVER_GENERATION)))

        assertEquals(setOf("srv:1", "srv:2"), dao.serverRowKeys("p1", "m").toSet())
        assertTrue(dao.serverRowKeys("p1", "s").isEmpty())

        val changed = dao.updateServerRow(
            "p1", "m", "srv:1", title = "New", sortKey = "new", bucket = "N", year = 1999,
            posterUrl = "/n", tmdbId = "42", cleanTitle = "new", normTitle = "new", artKey = "art",
        )
        assertEquals(1, changed)
        assertEquals(0, dao.updateServerRow("p1", "m", "nope", "x", "x", "X", null, null, null, "x", "x", "x"))
        val updated = db.vodCatalogDao().byItemKey("p1", "m", "srv:1")!!
        assertEquals("New", updated.title)
        assertEquals("42", updated.tmdbId)
        assertEquals(1999, updated.year)
        assertEquals(SERVER_GENERATION, updated.generation)

        assertEquals(
            ServerRowContent("srv:1", "New", "new", "N", 1999, "/n", "42", "new", "new", "art"),
            dao.serverRowContents("p1", "m").single { it.itemKey == "srv:1" },
        )

        dao.deleteRows("p1", "m", listOf("srv:2"))
        assertEquals(listOf("srv:1"), dao.serverRowKeys("p1", "m"))

        dao.clearServerRows()
        assertTrue(dao.serverRowKeys("p1", "m").isEmpty())
        // The playlist's own row stays.
        assertEquals("a", db.vodCatalogDao().byItemKey("p1", "m", "a")?.itemKey)
    }

    @Test
    fun `server search matches part of a title, server rows only, sorted and limited`() = runTest {
        dao.insertServerRow(row("a", title = "Star Trek"))
        dao.insertServerRow(row("srv:1", title = "Star Wars", sortKey = "star wars", generation = SERVER_GENERATION))
        dao.insertServerRow(row("srv:2", title = "Lone Star", sortKey = "lone star", generation = SERVER_GENERATION))
        dao.insertServerRow(row("srv:3", title = "100% Star", sortKey = "100 star", generation = SERVER_GENERATION))
        dao.insertServerRow(row("srv:4", title = "Moon", sortKey = "moon", generation = SERVER_GENERATION))

        val hits = dao.searchServerRows("p1", "m", "Star", 10)
        assertEquals(listOf("srv:3", "srv:2", "srv:1"), hits.map { it.itemKey })
        assertEquals(ServerSearchRow("srv:2", "Lone Star", 2001, "/p/srv:2"), hits[1])
        assertEquals(2, dao.searchServerRows("p1", "m", "star", 2).size)
        // An escaped LIKE wildcard matches only the literal character.
        assertEquals(listOf("srv:3"), dao.searchServerRows("p1", "m", "\\%", 10).map { it.itemKey })
        assertTrue(dao.searchServerRows("p1", "s", "Star", 10).isEmpty())
    }

    @Test
    fun `tmdb lookups and the last viewed time read the server's titles`() = runTest {
        dao.insertItems(
            listOf(
                item("1", tmdb = "100", viewedAt = 50),
                item("2", tmdb = "100", viewedAt = 90),
                item("3", kind = "s", tmdb = "300", viewedAt = 10),
                item("4"),
            ),
        )
        assertEquals("100", dao.serverTmdbId("1"))
        assertNull(dao.serverTmdbId("4"))
        assertNull(dao.serverTmdbId("missing"))
        assertEquals(listOf("100" to "1", "100" to "2"), dao.serverCopies("m", listOf("100", "none")).map { it.tmdbId to it.ratingKey })
        assertTrue(dao.serverRatingKeysByTmdb("m", "100").firstOrNull() in setOf("1", "2"))
        assertNull(dao.serverRatingKeysByTmdb("s", "100").firstOrNull())
        assertEquals("3", dao.serverRatingKeysByTmdb("s", "300").firstOrNull())
        assertEquals(listOf("100" to 90L), dao.serverViewedAt("m", listOf("100", "999")).map { it.tmdbId to it.lastViewedAt })
        assertTrue(dao.serverViewedAt("m", listOf("999")).isEmpty())
    }

    @Test
    fun `started titles leave out unwatched and nearly finished ones, newest first, with their link`() = runTest {
        val min = 60_000L
        dao.insertItems(
            listOf(
                item("half", duration = 100 * min, offset = 50 * min, viewedAt = 10),
                item("unwatched", duration = 100 * min, offset = 0, viewedAt = 99),
                item("end", duration = 100 * min, offset = 96 * min, viewedAt = 98),
                item("nolength", duration = 0, offset = 5 * min, viewedAt = 20),
                item("justbefore", duration = 100 * min, offset = 94 * min, viewedAt = 30),
                item("show", kind = "s", duration = 100 * min, offset = 5 * min, viewedAt = 40),
            ),
        )
        dao.insertLinks(listOf(MediaServerLinkEntity("p1", "m", "uuid-half", "half")))
        val started = dao.observeStarted("p1", "m", 10).first()
        assertEquals(listOf("justbefore", "nolength", "half"), started.map { it.ratingKey })
        assertEquals("uuid-half", started.last().linkedItemKey)
        assertNull(started.first().linkedItemKey)
        assertNull(dao.observeStarted("p2", "m", 10).first().last().linkedItemKey)
        assertEquals(50 * min, started.last().viewOffsetMs)
        assertEquals("/thumb/half", started.last().thumb)
        assertEquals(listOf("justbefore"), dao.observeStarted("p1", "m", 1).first().map { it.ratingKey })
        assertEquals(listOf("show"), dao.observeStarted("p1", "s", 10).first().map { it.ratingKey })
    }

    @Test
    fun `the started list and the item count follow writes`() = runTest {
        assertEquals(0, dao.observeItemCount("m").first())
        dao.insertItems(listOf(item("1"), item("2"), item("3", kind = "s")))
        assertEquals(2, dao.observeItemCount("m").first())
        assertEquals(1, dao.observeItemCount("s").first())
        assertTrue(dao.observeStarted("p1", "m", 5).first().isEmpty())
        dao.insertItems(listOf(item("1", duration = 1_000_000, offset = 1_000, viewedAt = 5)))
        assertEquals(listOf("1"), dao.observeStarted("p1", "m", 5).first().map { it.ratingKey })
        dao.clearItems()
        assertEquals(0, dao.observeItemCount("m").first())
    }
}
