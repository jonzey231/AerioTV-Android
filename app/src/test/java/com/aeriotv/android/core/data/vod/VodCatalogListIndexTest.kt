package com.aeriotv.android.core.data.vod

import android.app.Application
import android.content.Context
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.test.core.app.ApplicationProvider
import com.aeriotv.android.core.data.db.AerioDatabase
import com.aeriotv.android.core.di.DatabaseModule
import com.aeriotv.android.core.network.DispatcharrVODMovie
import com.aeriotv.android.feature.movies.MediaSortOrder
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.CopyOnWriteArrayList

/** Opening a library reads only the list index, and a refresh leaves unchanged titles alone. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = Application::class)
class VodCatalogListIndexTest {
    @get:Rule val tmp = TemporaryFolder()

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val name = "migration-41-42.db"
    /** Room reports its own housekeeping from other threads, so a read must not trip over a write. */
    private val seen = CopyOnWriteArrayList<String>()
    private lateinit var db: AerioDatabase
    private lateinit var store: VodCatalogStore

    @Before
    fun open() {
        context.deleteDatabase(name)
        db = Room.inMemoryDatabaseBuilder(context, AerioDatabase::class.java)
            .allowMainThreadQueries()
            .setQueryCallback(RoomDatabase.QueryCallback { sql, _ -> seen += sql }, Runnable::run)
            .build()
        store = VodCatalogStore(db, CollectionCache(tmp.newFolder("collections")))
    }

    @After
    fun close() {
        db.close()
        context.deleteDatabase(name)
    }

    private fun movie(id: Int, title: String, year: Int? = 2000, rating: String? = null, group: String? = null) =
        DispatcharrVODMovie(id = id, uuid = "u$id", name = title, year = year, rating = rating, categoryName = group)

    private val movies = listOf(
        movie(1, "Alpha", 1990, "5.0", "Drama"),
        movie(2, "Bravo", 2010, "9.0", "Comedy"),
        movie(3, "Charlie", null, null, null),
        movie(4, "Delta", 2001, "7.0", "Drama"),
    )

    private fun query(
        sort: MediaSortOrder = MediaSortOrder.TitleAZ,
        hiddenGroups: Set<String> = emptySet(),
        hiddenTitles: Set<String> = emptySet(),
        genre: String? = null,
    ) = VodCatalogStore.LibraryQuery("p1", "m", hiddenGroups, hiddenTitles, genre, "#hidden", sort)

    private suspend fun titles(q: VodCatalogStore.LibraryQuery) = store.buildLibrary(q).map { it.title }

    @Test
    fun `every sort and filter gives the same titles in the same order`() = runTest {
        store.writeMovies("p1", 1, movies)
        assertEquals(listOf("Alpha", "Bravo", "Charlie", "Delta"), titles(query()))
        assertEquals(listOf("Delta", "Charlie", "Bravo", "Alpha"), titles(query(MediaSortOrder.TitleZA)))
        assertEquals(listOf("Bravo", "Delta", "Alpha", "Charlie"), titles(query(MediaSortOrder.YearNewest)))
        assertEquals(listOf("Alpha", "Delta", "Bravo", "Charlie"), titles(query(MediaSortOrder.YearOldest)))
        assertEquals(listOf("Bravo", "Delta", "Alpha", "Charlie"), titles(query(MediaSortOrder.RatingHighest)))
        assertEquals(listOf("Bravo", "Charlie"), titles(query(hiddenGroups = setOf("Drama"))))
        assertEquals(listOf("Alpha", "Delta"), titles(query(genre = "Drama")))
        assertEquals(listOf("Alpha", "Charlie", "Delta"), titles(query(hiddenTitles = setOf("m:u2", "s:1", "m:gone"))))
        assertEquals(listOf("Bravo"), titles(query(hiddenTitles = setOf("m:u2"), genre = "#hidden")))
    }

    @Test
    fun `opening a library never reads the full title rows`() = runTest {
        store.writeMovies("p1", 1, movies)
        for (sort in MediaSortOrder.entries) {
            for (genre in listOf(null, "Drama")) {
                seen.clear()
                store.buildLibrary(query(sort, setOf("News"), setOf("m:u2"), genre))
                val sql = seen.single { it.startsWith("SELECT id, unicode(bucket)") }
                val plan = db.openHelper.readableDatabase
                    .query("EXPLAIN QUERY PLAN $sql", arrayOfNulls<Any>(sql.count { it == '?' }))
                    .use { c -> buildList { while (c.moveToNext()) add(c.getString(c.getColumnIndexOrThrow("detail"))) } }
                val reads = plan.filter { it.startsWith("SEARCH vod_title") || it.startsWith("SCAN vod_title") }
                assertTrue("$sort, $genre: $plan", reads.isNotEmpty() && reads.all { "COVERING INDEX" in it })
            }
        }
    }

    @Test
    fun `search still finds part of a word, in title order`() = runTest {
        store.writeMovies("p1", 1, movies)
        assertEquals(listOf("Charlie"), store.searchMovies("p1", "harl").map { it.displayName })
        assertEquals(listOf("Alpha", "Bravo", "Charlie", "Delta"), store.searchMovies("p1", "a").map { it.displayName })
    }

    @Test
    fun `a refresh rewrites only the titles that changed`() = runTest {
        assertEquals(4, store.writeMovies("p1", 1, movies))
        seen.clear()
        val fresh = movies.map { if (it.id == 4) it.copy(rating = "8.0") else it } + movie(5, "Echo")
        assertEquals(5, store.writeMovies("p1", 2, fresh))
        // Delta changed and Echo is new; the other three are only confirmed.
        assertEquals(2, seen.count { it.startsWith("UPDATE vod_title SET title") })
        assertEquals("8.0", store.movie("p1", "u4")!!.rating)

        // The same title from a second group in one refresh keeps its first group.
        assertEquals(0, store.writeMovies("p1", 2, listOf(movies[0].copy(categoryName = "Other"))))
        assertEquals("Drama", db.vodCatalogDao().byItemKey("p1", "m", "u1")!!.category)

        // Titles the next refresh does not name go, and confirmed ones stay.
        store.beginSweep("p1", "m", emptyList()) { "" }
        store.writeMovies("p1", 3, fresh.take(2))
        assertEquals(3, store.finishSweep("p1", "m", 3))
        assertEquals(listOf("Alpha", "Bravo"), titles(query()))
    }

    @Test
    fun `a library from version 41 keeps its titles and gains the list index`() = runTest {
        fun build(vararg m: androidx.room.migration.Migration) =
            Room.databaseBuilder(context, AerioDatabase::class.java, name).addMigrations(*m).allowMainThreadQueries().build()
        val old = build()
        VodCatalogStore(old, CollectionCache(tmp.newFolder("old"))).writeMovies("p1", 1, movies)
        old.openHelper.writableDatabase.apply {
            val index = query("SELECT name FROM sqlite_master WHERE name LIKE 'index_vod_title%sortKey%'")
                .use { c -> c.moveToFirst(); c.getString(0) }
            execSQL("DROP INDEX `$index`")
            execSQL("CREATE INDEX `index_vod_title_playlistKey_kind_sortKey` ON `vod_title` (`playlistKey`, `kind`, `sortKey`)")
            version = 41
        }
        old.close()

        // Room checks the upgraded table against the entity on open.
        val now = build(DatabaseModule.MIGRATION_41_42)
        assertEquals(42, now.openHelper.readableDatabase.version)
        assertEquals(4, now.vodCatalogDao().count("p1", "m"))
        now.close()
    }
}
