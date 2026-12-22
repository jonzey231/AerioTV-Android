package com.aeriotv.android.perf

import android.app.Application
import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.aeriotv.android.core.data.db.AerioDatabase
import com.aeriotv.android.core.data.vod.CollectionCache
import com.aeriotv.android.core.data.vod.VodCatalogStore
import com.aeriotv.android.core.network.DispatcharrVODMovie
import com.aeriotv.android.feature.movies.MediaSortOrder
import java.util.Random
import kotlinx.coroutines.runBlocking
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Opening, searching and refreshing a large Movies library, held to `perf/baselines/jvm/library.json`.
 * Runs with -Pbench; see docs/Performance.md. The database is a file, as in the app, and its cases
 * have the wider tolerance GuideBenchmarkTest explains.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = Application::class)
class LibraryBenchmarkTest {
    @get:Rule val tmp = TemporaryFolder()

    @Before fun gate() = Bench.requireRun()

    private fun movies(n: Int): List<DispatcharrVODMovie> {
        val rnd = Random(7)
        fun word() = String(CharArray(3 + rnd.nextInt(7)) { 'a' + rnd.nextInt(25) })
        return List(n) { i ->
            DispatcharrVODMovie(
                id = i, uuid = "uuid-" + i.toString().padStart(31, '0'), name = "${word()} ${word()} ${word()}",
                plot = "plot ".repeat(120), year = 1950 + rnd.nextInt(75), rating = (rnd.nextInt(100) / 10.0).toString(),
                tmdbId = i.toString(), categoryName = "Group ${i % 200}",
            )
        }
    }

    @Test
    fun library() {
        val suite = Bench.Suite("library")
        val context: Context = ApplicationProvider.getApplicationContext()
        val open = ArrayList<Pair<String, AerioDatabase>>()
        try {
            for (n in listOf(5_000, 20_000)) {
                val name = "library-bench-$n.db"
                val db = Room.databaseBuilder(context, AerioDatabase::class.java, name).allowMainThreadQueries().build()
                open += name to db
                cases(suite, db, n)
            }
            // The cases run here, so the databases stay open until it is done.
            suite.verify()
        } finally {
            open.forEach { (name, db) -> db.close(); context.deleteDatabase(name) }
        }
    }

    private fun cases(suite: Bench.Suite, db: AerioDatabase, n: Int) {
        val store = VodCatalogStore(db, CollectionCache(tmp.newFolder("c$n")))
        val list = movies(n)
        runBlocking { list.chunked(500).forEach { store.writeMovies("p", 1, it) } }
        val size = "${n / 1000}k"
        fun open(sort: MediaSortOrder) = runBlocking {
            store.buildLibrary(VodCatalogStore.LibraryQuery("p", "m", setOf("Group 3"), setOf("m:" + list[0].uuid), null, "#", sort))
        }
        suite.case("open.az.$size", tolerance = DB) { check(open(MediaSortOrder.TitleAZ).size > n / 2) }
        suite.case("open.year.$size", tolerance = DB) { check(open(MediaSortOrder.YearNewest).size > n / 2) }
        // 'z' is in no title, so the whole library is searched.
        suite.case("search.none.$size", tolerance = DB) { check(runBlocking { store.searchMovies("p", "zz") }.isEmpty()) }
        var generation = 1L
        val page = list.shuffled(Random(3)).take(500)
        suite.case("refresh.unchanged.500of$size", tolerance = DB) {
            generation++
            check(runBlocking { store.writeMovies("p", generation, page) } == page.size)
        }
    }

    private companion object { const val DB = 0.5 }
}
