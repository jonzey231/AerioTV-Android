package com.aeriotv.android.core.data.db

import android.app.Application
import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.aeriotv.android.core.data.db.entity.MediaServerItemEntity
import com.aeriotv.android.core.data.db.entity.MediaServerLinkEntity
import com.aeriotv.android.core.data.db.entity.VodTitleEntity
import com.aeriotv.android.core.di.DatabaseModule
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The 41 to 42 step that adds the media server tables. The schema is not exported, so a version 41
 * database is made from the current one by taking the two tables out; Room then runs the migration
 * on open and checks the tables it made against the entities, the same check a real upgrade gets.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = Application::class)
class MediaServerMigrationTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val name = "migration-41-42.db"

    @Before
    @After
    fun clean() {
        context.deleteDatabase(name)
    }

    private fun build(vararg migrations: androidx.room.migration.Migration) =
        Room.databaseBuilder(context, AerioDatabase::class.java, name)
            .addMigrations(*migrations)
            .allowMainThreadQueries()
            .build()

    private fun movie(itemKey: String) = VodTitleEntity(
        playlistKey = "p1", kind = "m", itemKey = itemKey, title = "Heat", sortKey = "heat", bucket = "H",
        year = 1995, rating = "8.3", ratingValue = 8.3, posterUrl = null, category = "Crime", tmdbId = "949",
        normTitle = "heat", cleanTitle = "heat", artKey = "heat", payload = "{}", generation = 3,
    )

    /** A version 41 database holding one playlist title. */
    private suspend fun makeVersion41() {
        val db = build()
        db.vodCatalogDao().insertIgnore(movie("uuid-1"))
        db.openHelper.writableDatabase.apply {
            execSQL("DROP TABLE media_server_item")
            execSQL("DROP TABLE media_server_link")
            // Added later, by 42 to 43.
            execSQL("DROP TABLE media_server_alias")
            version = 41
        }
        db.close()
    }

    private fun tables(db: AerioDatabase): Set<String> =
        db.openHelper.readableDatabase.query("SELECT name FROM sqlite_master WHERE type = 'table'").use { c ->
            buildSet { while (c.moveToNext()) add(c.getString(0)) }
        }

    @Test
    fun `upgrading from 41 adds both tables in the shape Room expects and keeps the catalog`() = runTest {
        makeVersion41()
        // Through 42 to today's version: the steps after 41 run in turn.
        val db = build(DatabaseModule.MIGRATION_41_42, DatabaseModule.MIGRATION_42_43)
        // Opening runs the migration and Room's own check of the new tables against the entities.
        assertEquals(43, db.openHelper.readableDatabase.version)
        assertTrue(tables(db).containsAll(setOf("media_server_item", "media_server_link", "vod_title")))
        assertEquals("Heat", db.vodCatalogDao().byItemKey("p1", "m", "uuid-1")?.title)

        val dao = db.mediaServerDao()
        dao.insertItems(listOf(MediaServerItemEntity("r1", "m", "Heat", 1995, "949", null, 1, 0, 0, 0)))
        dao.insertLinks(listOf(MediaServerLinkEntity("p1", "m", "uuid-1", "r1")))
        assertEquals("r1", dao.linkedRatingKeys("p1", "m", "uuid-1").firstOrNull())
        assertEquals("r1", dao.serverRatingKeysByTmdb("m", "949").firstOrNull())
        db.close()
    }

    @Test
    fun `the version 41 database really lacks the tables before the step`() = runTest {
        makeVersion41()
        val raw = androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory().create(
            androidx.sqlite.db.SupportSQLiteOpenHelper.Configuration.builder(context)
                .name(name)
                .callback(object : androidx.sqlite.db.SupportSQLiteOpenHelper.Callback(41) {
                    override fun onCreate(db: androidx.sqlite.db.SupportSQLiteDatabase) = Unit
                    override fun onUpgrade(db: androidx.sqlite.db.SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
                })
                .build(),
        )
        val db = raw.writableDatabase
        fun has(table: String) = db.query("SELECT 1 FROM sqlite_master WHERE name = '$table'").use { it.moveToFirst() }
        assertFalse(has("media_server_item"))
        assertFalse(has("media_server_link"))

        // The SQL itself, run twice: the second run changes nothing.
        DatabaseModule.MIGRATION_41_42_SQL.forEach(db::execSQL)
        DatabaseModule.MIGRATION_41_42_SQL.forEach(db::execSQL)
        assertTrue(has("media_server_item"))
        assertTrue(has("media_server_link"))
        raw.close()
    }

    @Test(expected = IllegalStateException::class)
    fun `without the step a version 41 database does not open`() = runTest {
        makeVersion41()
        val db = build()
        try {
            db.openHelper.readableDatabase
        } finally {
            db.close()
        }
    }
}
