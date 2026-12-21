package com.aeriotv.android.core.data.db

import android.app.Application
import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.aeriotv.android.core.data.db.entity.MediaServerAliasEntity
import com.aeriotv.android.core.data.db.entity.MediaServerItemEntity
import com.aeriotv.android.core.data.db.entity.MediaServerLinkEntity
import com.aeriotv.android.core.di.DatabaseModule
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The 42 to 43 step that lets several media servers be signed in. A version 42 database holding
 * Plex titles and links upgrades with every row kept and marked as Plex's, so nothing reloads or
 * moves after the update; Room checks the changed tables against the entities on open.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = Application::class)
class MediaServerMigration43Test {
    private val M_KIND = "m"
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val name = "migration-42-43.db"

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

    /** A version 42 database: the media server tables as 41 to 42 made them, with a Plex title and link. */
    private fun makeVersion42() {
        val db = build()
        db.openHelper.writableDatabase.apply {
            execSQL("DROP TABLE media_server_item")
            execSQL("DROP TABLE media_server_link")
            execSQL("DROP TABLE media_server_alias")
            DatabaseModule.MIGRATION_41_42_SQL.forEach(::execSQL)
            execSQL(
                "INSERT INTO media_server_item (ratingKey, kind, title, year, tmdbId, thumb, durationMs, viewOffsetMs, viewCount, lastViewedAt) " +
                    "VALUES ('101', 'm', 'Heat', 1995, '949', '/t/101', 6000, 1200, 0, 1700000000)",
            )
            execSQL("INSERT INTO media_server_link (playlistKey, kind, itemKey, ratingKey) VALUES ('p1', 'm', 'uuid-1', '101')")
            version = 42
        }
        db.close()
    }

    private fun indexes(db: AerioDatabase, table: String): Set<String> =
        db.openHelper.readableDatabase.query("SELECT name FROM sqlite_master WHERE type = 'index' AND tbl_name = '$table'").use { c ->
            buildSet { while (c.moveToNext()) add(c.getString(0)) }
        }

    @Test
    fun `a Plex library from 42 is kept, marked as Plex's, and gains the new tables and indexes`() = runTest {
        makeVersion42()
        val db = build(DatabaseModule.MIGRATION_42_43)
        assertEquals(43, db.openHelper.readableDatabase.version)
        val dao = db.mediaServerDao()

        val item = dao.item("101")!!
        assertEquals("plex", item.server)
        assertEquals(1200, item.viewOffsetMs)
        assertEquals(listOf("101"), dao.linkedRatingKeys("p1", "m", "uuid-1"))
        assertEquals(setOf("plex"), dao.items(M_KIND).map { it.server }.toSet())

        assertTrue(indexes(db, "media_server_item").contains("index_media_server_item_kind_tmdbId"))
        assertTrue("index_media_server_link_kind_ratingKey" in indexes(db, "media_server_link"))

        // A second server's copy of the same playlist title links beside Plex's.
        dao.insertItems(listOf(MediaServerItemEntity("emby-s1:7", "m", "Heat", 1995, "949", null, 6000, 0, 0, 0, server = "emby-s1")))
        dao.insertLinks(listOf(MediaServerLinkEntity("p1", "m", "uuid-1", "emby-s1:7")))
        assertEquals(setOf("101", "emby-s1:7"), dao.linkedRatingKeys("p1", "m", "uuid-1").toSet())
        assertEquals(setOf("101", "emby-s1:7"), dao.serverRatingKeysByTmdb("m", "949").toSet())

        // Signing out of one server leaves the other's titles.
        dao.clearItems("emby-s1")
        assertEquals(setOf("plex"), dao.items(M_KIND).map { it.server }.toSet())

        // Aliases are handed out once and kept.
        dao.insertAliases(listOf(MediaServerAliasEntity(ratingKey = "emby-s1:9")))
        dao.insertAliases(listOf(MediaServerAliasEntity(ratingKey = "emby-s1:9")))
        assertEquals(1, dao.allAliases().size)
        db.close()
    }

    @Test
    fun `the step runs twice without harm`() = runTest {
        makeVersion42()
        // Run the SQL by hand, twice, on the raw version 42 file.
        val raw = androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory().create(
            androidx.sqlite.db.SupportSQLiteOpenHelper.Configuration.builder(context)
                .name(name)
                .callback(object : androidx.sqlite.db.SupportSQLiteOpenHelper.Callback(42) {
                    override fun onCreate(db: androidx.sqlite.db.SupportSQLiteDatabase) = Unit
                    override fun onUpgrade(db: androidx.sqlite.db.SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
                })
                .build(),
        )
        val sql = raw.writableDatabase
        DatabaseModule.MIGRATION_42_43_SQL.forEach(sql::execSQL)
        // The second run: the column exists, so only the statements that guard themselves run.
        DatabaseModule.MIGRATION_42_43_SQL.filterNot { it.startsWith("ALTER TABLE `media_server_item`") }.forEach(sql::execSQL)
        val count = sql.query("SELECT COUNT(*) FROM media_server_link").use { it.moveToFirst(); it.getInt(0) }
        assertEquals(1, count)
        raw.close()
    }
}
