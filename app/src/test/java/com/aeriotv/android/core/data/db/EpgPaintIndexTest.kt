package com.aeriotv.android.core.data.db

import android.app.Application
import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.aeriotv.android.core.data.db.entity.EpgProgrammeEntity
import com.aeriotv.android.core.di.DatabaseModule
import java.util.Random
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The launch guide read (`EpgProgrammeDao.paintRowsForChannels`) on the channel + end-time index
 * returns exactly the rows plain SQL does: history, programmes running across the window's edges,
 * multi-day blocks and rows that end exactly at the window's start. And a version 41 database
 * gains the index without losing a row.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = Application::class)
class EpgPaintIndexTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val name = "epg-paint-index.db"
    private val hour = 3_600_000L
    private val now = 1_797_861_317_000L

    @After fun clean() { context.deleteDatabase(name) }

    private fun rows(seed: Long): List<EpgProgrammeEntity> {
        val rnd = Random(seed)
        val out = ArrayList<EpgProgrammeEntity>()
        for (c in 0 until 60) {
            var t = now - 30 * 24 * hour - rnd.nextInt(3_600) * 1000L
            val end = now + 14 * 24 * hour
            while (t < end) {
                val len = when (c % 10) {
                    0 -> 48 * hour                 // dummy-style multi-day blocks
                    1 -> 6 * hour
                    else -> listOf(hour / 2, hour, hour, 2 * hour)[rnd.nextInt(4)]
                }
                out += EpgProgrammeEntity(
                    playlistId = if (c % 7 == 0) "other" else "p", channelId = "disp:ch$c", title = "t$c-$t",
                    description = "d", startMillis = t, endMillis = t + len, category = "",
                    dispatcharrProgramId = null, fetchedAt = now,
                )
                t += len
            }
        }
        return out
    }

    private fun db() = Room.inMemoryDatabaseBuilder(context, AerioDatabase::class.java).allowMainThreadQueries().build()

    @Test
    fun returnsExactlyThePlainSqlRows() = runBlocking {
        val db = db()
        db.epgProgrammeDao().insertAll(rows(1))
        val raw = db.openHelper.readableDatabase
        val channels = (0 until 60 step 3).map { "disp:ch$it" } + "disp:missing"
        val windows = listOf(
            now - 2 * hour to now + 8 * hour,
            now - 30 * 24 * hour to now,               // the whole history
            now + 13 * 24 * hour to now + 20 * 24 * hour, // past the last saved day
            now to now + 1,                            // a single instant
        )
        for ((from, to) in windows) {
            val got = db.epgProgrammeDao().paintRowsForChannels("p", channels, from, to).map { it.id }.sorted()
            val args = channels.joinToString(",") { "'$it'" }
            val want = raw.query(
                "SELECT id FROM epg_programme NOT INDEXED WHERE playlistId = 'p' AND channelId IN ($args) " +
                    "AND endMillis > $from AND startMillis < $to ORDER BY id",
            ).use { c -> buildList { while (c.moveToNext()) add(c.getLong(0)) } }
            assertEquals("window $from..$to", want, got)
        }
        // A row ending exactly where the window opens is not in it; one starting exactly where it closes is not either.
        val edge = db.epgProgrammeDao().paintRowsForChannels("p", listOf("disp:ch3"), now, now + hour)
        assertTrue(edge.all { it.endMillis > now && it.startMillis < now + hour })
        db.close()
    }

    @Test
    fun version41GainsTheIndexAndKeepsItsRows() = runBlocking {
        fun build(vararg m: androidx.room.migration.Migration) =
            Room.databaseBuilder(context, AerioDatabase::class.java, name).addMigrations(*m).allowMainThreadQueries().build()
        context.deleteDatabase(name)
        val old = build()
        old.epgProgrammeDao().insertAll(rows(2))
        val before = old.openHelper.readableDatabase.query("SELECT count(*) FROM epg_programme").use { it.moveToFirst(); it.getLong(0) }
        old.openHelper.writableDatabase.apply {
            execSQL("DROP INDEX `index_epg_programme_playlistId_channelId_endMillis_startMillis`")
            version = 41
        }
        old.close()

        // Room checks the upgraded table and its indexes against the entity on open.
        val upgraded = build(DatabaseModule.MIGRATION_41_42)
        val r = upgraded.openHelper.readableDatabase
        assertEquals(42, r.version)
        assertEquals(before, r.query("SELECT count(*) FROM epg_programme").use { it.moveToFirst(); it.getLong(0) })
        assertEquals(1L, r.query("SELECT count(*) FROM sqlite_master WHERE name = 'index_epg_programme_playlistId_channelId_endMillis_startMillis'").use { it.moveToFirst(); it.getLong(0) })
        assertTrue(upgraded.epgProgrammeDao().paintRowsForChannels("p", listOf("disp:ch1"), now - hour, now + hour).isNotEmpty())
        upgraded.close()
    }
}
