package com.aeriotv.android.core.data.vod

import android.app.Application
import android.content.Context
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.test.core.app.ApplicationProvider
import com.aeriotv.android.core.data.db.AerioDatabase
import com.aeriotv.android.core.data.db.entity.VodTitleEntity
import com.aeriotv.android.feature.movies.MediaSortOrder
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLog

/** The library grid must not read the database on the main thread, on a file database like the app's. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = Application::class)
class VodCatalogMainThreadTest {
    @get:Rule val tmp = TemporaryFolder()

    private lateinit var db: AerioDatabase
    private lateinit var store: VodCatalogStore

    @Before
    fun open() {
        db = Room.databaseBuilder(ApplicationProvider.getApplicationContext<Context>(), AerioDatabase::class.java, "scan-test.db")
            .setJournalMode(RoomDatabase.JournalMode.WRITE_AHEAD_LOGGING)
            .allowMainThreadQueries()
            .build()
        store = VodCatalogStore(db, CollectionCache(tmp.newFolder("collections")))
        runBlocking { db.withRows(0 until ROWS) }
        ShadowLog.clear()
    }

    @After
    fun close() = db.close()

    private suspend fun AerioDatabase.withRows(range: IntRange) = vodCatalogDao().insertIgnore(range.map(::row))

    private suspend fun com.aeriotv.android.core.data.db.dao.VodCatalogDao.insertIgnore(rows: List<VodTitleEntity>) =
        rows.forEach { insertIgnore(it) }

    private fun row(i: Int): VodTitleEntity {
        val title = "Title %04d".format(i)
        return VodTitleEntity(
            playlistKey = "p1", kind = "m", itemKey = "k$i", title = title, sortKey = title.lowercase(),
            bucket = "T", year = 2000, rating = null, ratingValue = null, posterUrl = null, category = "Drama",
            tmdbId = "$i", normTitle = title.lowercase(), cleanTitle = title.lowercase(), artKey = title.lowercase(),
            payload = "{}", generation = 1,
        )
    }

    private val query = VodCatalogStore.LibraryQuery("p1", "m", emptySet(), emptySet(), null, "hidden", MediaSortOrder.TitleAZ)

    private fun library() = runBlocking { store.buildLibrary(query) }

    private fun mainReads() = ShadowLog.getLogsForTag(VodCatalogStore.TAG).count { "main-thread row read" in it.msg }

    @Test
    fun `a new list has every key the grid asks for first`() {
        val list = library()
        assertEquals(ROWS, list.size)
        for (i in 0 until VodCatalogStore.GRID_KEY_REACH) assertEquals("m:k$i", list[i].key)
        assertEquals(0, mainReads())
    }

    @Test
    fun `a far row reads on main unless it was read around first`() {
        val list = library()
        runBlocking { list.readAround(1_200) }
        for (i in 1_200 - VodCatalogStore.GRID_KEY_REACH until 1_200 + VodCatalogStore.GRID_KEY_REACH) list[i]
        assertEquals(0, mainReads())
        list[1_900]
        assertEquals(1, mainReads())
    }

    @Test
    fun `clearing the cache keeps the grid's rows until they are read again`() {
        val list = library()
        db.openHelper.writableDatabase.execSQL("UPDATE vod_title SET title = 'Renamed' WHERE itemKey = 'k5'")
        store.clearRowCache()
        assertEquals("Title 0005", list[5].title)
        assertEquals(0, mainReads())
        runBlocking { list.readAround(0) }
        assertEquals("Renamed", list[5].title)
    }

    @Test
    fun `scans have their own connection and see committed writes`() {
        assertTrue(CatalogScanConnection(db).isSeparate)
        assertEquals(ROWS, library().size)
        runBlocking { db.withRows(ROWS until ROWS + 5) }
        assertEquals(ROWS + 5, library().size)
        assertFalse(db.inTransaction())
    }

    @Test
    fun `the last order is there for the next start, for the same settings only`() = runBlocking {
        assertNull(store.savedLibrary(query))
        val built = library()
        val next = VodCatalogStore(db, CollectionCache(java.io.File(tmp.root, "collections")))
        val saved = next.savedLibrary(query)!!
        assertEquals(built.ids.toList(), saved.ids.toList())
        assertEquals(built.letters, saved.letters)
        assertEquals("m:k7", saved[7].key)
        assertEquals(0, mainReads())
        assertNull(next.savedLibrary(query.copy(sort = MediaSortOrder.YearNewest)))
        assertNull(next.savedLibrary(query.copy(hiddenGroups = setOf("Drama"))))
        assertNull(next.savedLibrary(query.copy(playlistKey = "p2")))
        assertNull(next.savedLibrary(query.copy(genre = "Drama")))
    }

    @Test
    fun `an order saved for a catalog since emptied is not shown`() = runBlocking {
        library()
        db.openHelper.writableDatabase.execSQL("DELETE FROM vod_title")
        val next = VodCatalogStore(db, CollectionCache(java.io.File(tmp.root, "collections")))
        assertNull(next.savedLibrary(query))
    }

    @Test
    fun `a deleted row is looked up once`() {
        val list = library()
        db.openHelper.writableDatabase.execSQL("DELETE FROM vod_title WHERE itemKey = 'k1500'")
        repeat(20) { assertTrue(list[1_500].key.startsWith("gone:")) }
        assertEquals(1, mainReads())
        assertEquals("m:k1501", list[1_501].key)
    }

    @Test
    fun `a scan gets one window big enough for a large library`() {
        CatalogScanConnection(db).query("SELECT id, unicode(bucket) FROM vod_title", emptyList()).use { c ->
            val window = (c as android.database.AbstractWindowedCursor).window
            assertTrue(c.moveToLast())
            assertTrue(c.moveToFirst())
            assertTrue("the cursor replaced its window", window === c.window)
        }
    }

    private companion object {
        const val ROWS = 2_000
    }
}
