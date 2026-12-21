package com.aeriotv.android.core.data.vod

import android.app.Application
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.aeriotv.android.core.data.db.AerioDatabase
import com.aeriotv.android.core.data.db.entity.VodTitleEntity
import com.aeriotv.android.feature.movies.MediaSortOrder
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The catalog reads the media server features use: collections, rows by key, and top rated by group. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = Application::class)
class VodCatalogStoreServerTest {
    @get:Rule val tmp = TemporaryFolder()

    private lateinit var db: AerioDatabase
    private lateinit var cache: CollectionCache
    private lateinit var store: VodCatalogStore

    @Before
    fun open() {
        db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), AerioDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        cache = CollectionCache(tmp.newFolder("collections"))
        store = VodCatalogStore(db, cache)
    }

    @After
    fun close() = db.close()

    private suspend fun add(
        itemKey: String,
        title: String,
        kind: String = "m",
        year: Int? = 2000,
        rating: Double? = null,
        category: String? = null,
        tmdb: String? = null,
        playlist: String = "p1",
    ) {
        db.vodCatalogDao().insertIgnore(
            VodTitleEntity(
                playlistKey = playlist, kind = kind, itemKey = itemKey, title = title, sortKey = title.lowercase(),
                bucket = title.first().uppercase(), year = year, rating = rating?.toString(), ratingValue = rating,
                posterUrl = "/p/$itemKey", category = category, tmdbId = tmdb, normTitle = title.lowercase(),
                cleanTitle = title.lowercase(), artKey = title.lowercase(), payload = "{}", generation = 1,
            ),
        )
    }

    private fun query(
        titleWords: List<String> = emptyList(),
        categoryWords: List<String> = emptyList(),
        tmdbIds: Set<String> = emptySet(),
        strongWords: List<String> = emptyList(),
        hiddenGroups: Set<String> = emptySet(),
        hiddenTitleKeys: Set<String> = emptySet(),
        sort: MediaSortOrder = MediaSortOrder.TitleAZ,
        words: Boolean = true,
    ) = VodCatalogStore.CollectionQuery(
        "p1", "m", titleWords, categoryWords, hiddenGroups, hiddenTitleKeys, sort, tmdbIds, strongWords, words,
    )

    private suspend fun seed() {
        add("1", "A Christmas Story", year = 1983, rating = 8.0, category = "Comedy")
        add("2", "Christmastime Blues", year = 2001, category = "Drama")
        add("3", "Elf", year = 2003, rating = 7.0, category = "Holiday Movies", tmdb = "10719")
        add("4", "Die Hard", year = 1988, rating = 8.2, category = "Action", tmdb = "562")
        add("5", "The Christmas Chronicles", year = null, category = "Family")
        add("6", "Hidden Christmas", year = 2010, category = "Kids")
        add("7", "Christmas Show", kind = "s", category = "Holiday Movies")
    }

    @Test
    fun `a collection matches whole title words or group words, in the asked order`() = runTest {
        seed()
        val list = store.buildCollection(query(titleWords = listOf("christmas"), categoryWords = listOf("holiday")))
        // "Christmastime" is not the whole word; Elf is in a holiday group; the show is another kind.
        assertEquals(listOf("m:1", "m:3", "m:6", "m:5"), list.map { it.key })
        assertEquals("A Christmas Story", list[0].title)
        assertEquals("1", list[0].movieUuid)
        assertEquals(0, list.indexOfLetter('A'))

        val newest = store.buildCollection(query(titleWords = listOf("christmas"), sort = MediaSortOrder.YearNewest))
        assertEquals(listOf("m:6", "m:1", "m:5"), newest.map { it.key })
        val rated = store.buildCollection(query(titleWords = listOf("christmas"), sort = MediaSortOrder.RatingHighest))
        assertEquals("m:1", rated.first().key)
    }

    @Test
    fun `hidden groups and hidden titles are left out`() = runTest {
        seed()
        val list = store.buildCollection(
            query(titleWords = listOf("christmas"), hiddenGroups = setOf("Kids"), hiddenTitleKeys = setOf("m:5", "s:7")),
        )
        assertEquals(listOf("m:1"), list.map { it.key })
    }

    @Test
    fun `no words means an empty collection without a query`() = runTest {
        seed()
        assertTrue(store.buildCollection(query()).isEmpty())
    }

    @Test
    fun `with TMDB tags the collection is the tagged titles plus strong title words and groups, and is kept`() = runTest {
        seed()
        val q = query(
            titleWords = listOf("christmas"), categoryWords = listOf("holiday"),
            tmdbIds = setOf("562", "", "999"), strongWords = listOf("christmas"), hiddenTitleKeys = setOf("m:6"),
        )
        val list = store.buildCollection(q)
        assertEquals(listOf("m:1", "m:4", "m:3", "m:5"), list.map { it.key })
        assertEquals('D', list.bucketsArray()[1])

        // Built once, then read from the cache until the catalog changes.
        val again = store.buildCollection(q)
        assertEquals(list.map { it.key }, again.map { it.key })
        add("8", "Christmas Vacation", year = 1989)
        val grown = store.buildCollection(q)
        assertEquals(5, grown.size)

        // Without the slow group pass, only the tags and title words count.
        val quick = store.buildCollection(q.copy(words = false))
        assertTrue(quick.none { it.key == "m:3" })

        val oldest = store.buildCollection(q.copy(sort = MediaSortOrder.YearOldest))
        assertEquals("m:1", oldest.first().key)
        assertEquals("m:5", oldest.last().key)
        val za = store.buildCollection(q.copy(sort = MediaSortOrder.TitleZA))
        assertEquals("m:5", za.first().key)
        val newest = store.buildCollection(q.copy(sort = MediaSortOrder.YearNewest))
        assertEquals("m:3", newest.first().key)
        val rated = store.buildCollection(q.copy(sort = MediaSortOrder.RatingHighest))
        assertEquals("m:4", rated.first().key)
    }

    @Test
    fun `rows by key come back for the asked kind, blanks and repeats ignored`() = runTest {
        seed()
        val items = store.itemsByKeys("p1", "m", listOf("4", "4", "", "7", "missing", "1"))
        assertEquals(setOf("m:4", "m:1"), items.map { it.key }.toSet())
        assertEquals(setOf("s:7"), store.itemsByKeys("p1", "s", listOf("7")).map { it.key }.toSet())
        assertEquals("8.2", items.first { it.key == "m:4" }.rating)
        assertTrue(store.itemsByKeys("p2", "m", listOf("1")).isEmpty())
        // More keys than one query may bind are read in chunks.
        assertEquals(2, store.itemsByKeys("p1", "m", (0..2000).map { "x$it" } + listOf("1", "4")).size)
    }

    @Test
    fun `top rated in groups orders by rating, then newest, and keeps to the limit`() = runTest {
        seed()
        add("9", "Unrated New", year = 2020, category = "Comedy")
        add("10", "Unrated Old", year = 1950, category = "Comedy")
        add("11", "Unrated No Year", year = null, category = "Comedy")
        val top = store.topRatedInCategories("p1", "m", listOf("Comedy", "Action", "", "Comedy"), 10)
        assertEquals(listOf("m:4", "m:1", "m:9", "m:10", "m:11"), top.map { it.key })
        assertEquals(2, store.topRatedInCategories("p1", "m", listOf("Comedy", "Action"), 2).size)
        assertTrue(store.topRatedInCategories("p1", "m", listOf("", " "), 10).isEmpty())
        assertTrue(store.topRatedInCategories("p1", "m", emptyList(), 10).isEmpty())
    }

    @Test
    fun `the collection cache keeps lists in memory and on disk, keyed exactly`() = runTest {
        val dir = tmp.newFolder("cache")
        val first = CollectionCache(dir)
        assertNull(first.get("k"))
        first.put("k", CollectionCache.Built(longArrayOf(3, 1, 2), charArrayOf('C', 'A', 'B')))
        assertArrayEquals(longArrayOf(3, 1, 2), first.get("k")!!.ids)

        // A new instance reads the file back.
        val second = CollectionCache(dir)
        val read = second.get("k")
        assertNotNull(read)
        assertArrayEquals(longArrayOf(3, 1, 2), read!!.ids)
        assertArrayEquals(charArrayOf('C', 'A', 'B'), read.buckets)
        assertNull(second.get("other"))

        // Many keys: the memory map is reset and the oldest files pruned, but the newest still read.
        repeat(30) { first.put("key$it", CollectionCache.Built(longArrayOf(it.toLong()), charArrayOf('X'))) }
        assertTrue(dir.listFiles()!!.count { it.name.endsWith(".bin") } <= 24)
        assertArrayEquals(longArrayOf(29), first.get("key29")!!.ids)

        // A damaged file reads as a miss.
        val other = tmp.newFolder("damaged")
        CollectionCache(other).put("z", CollectionCache.Built(longArrayOf(1), charArrayOf('Z')))
        other.listFiles()!!.filter { it.name.endsWith(".bin") }.forEach { it.writeText("junk") }
        assertNull(CollectionCache(other).get("z"))
    }

    @Test
    fun `the prune leaves the server's own catalog only while it is on screen`() = runTest {
        add("a", "Alpha", playlist = "media-server")
        store.pruneIdentities(setOf("x"), "v2|x|url|me", keepKey = "media-server")
        assertEquals(1, store.count("media-server", "m"))
        store.pruneIdentities(setOf("x"), "v2|x|url|me")
        assertEquals(0, store.count("media-server", "m"))
    }
}
