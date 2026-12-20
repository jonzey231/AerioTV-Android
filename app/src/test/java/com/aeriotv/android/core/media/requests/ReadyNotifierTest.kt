package com.aeriotv.android.core.media.requests

import android.app.Application
import android.app.NotificationManager
import android.content.ContentProvider
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import androidx.tvprovider.media.tv.TvContractCompat
import androidx.tvprovider.media.tv.WatchNextProgram
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [36])
/** Telling the person a request arrived: a notification on a phone, the home row on a TV. */
class ReadyNotifierTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val manager = context.getSystemService(NotificationManager::class.java)
    private val notifier = ReadyNotifier(context)

    private val dune = RequestedTitle(1, true, "Dune", 2021, "/dune.jpg", readyAtMs = 1_000)
    private val severance = RequestedTitle(2, false, "Severance", 2022, null, readyAtMs = 2_000)

    /** The TV home screen's Watch Next rows, held in memory. */
    class FakeWatchNext : ContentProvider() {
        val rows = LinkedHashMap<Long, ContentValues>()
        private var next = 1L
        override fun onCreate() = true
        override fun query(uri: Uri, projection: Array<out String>?, selection: String?, args: Array<out String>?, sort: String?): Cursor {
            val columns = WatchNextProgram.PROJECTION
            val cursor = MatrixCursor(columns)
            rows.forEach { (id, values) ->
                cursor.addRow(columns.map { c -> if (c == TvContractCompat.WatchNextPrograms._ID) id else values.get(c) }.toTypedArray())
            }
            return cursor
        }
        override fun insert(uri: Uri, values: ContentValues?): Uri {
            val id = next++
            rows[id] = ContentValues(values)
            return ContentUris.withAppendedId(uri, id)
        }
        override fun delete(uri: Uri, selection: String?, args: Array<out String>?): Int =
            if (rows.remove(ContentUris.parseId(uri)) != null) 1 else 0
        override fun update(uri: Uri, values: ContentValues?, selection: String?, args: Array<out String>?) = 0
        override fun getType(uri: Uri): String? = null
    }

    private fun tv(on: Boolean) = shadowOf(context.packageManager).setSystemFeature(PackageManager.FEATURE_LEANBACK, on)

    @Before fun setUp() = tv(false)

    @Test fun aPhoneIsToldOfEachArrival() {
        notifier.notify(listOf(dune, severance))
        val posted = shadowOf(manager).allNotifications
        assertEquals(2, posted.size)
        assertEquals(setOf("Dune", "Severance"), posted.map { it.extras.getString("android.title") }.toSet())
        assertTrue(posted.all { it.channelId == "ready_to_watch" })
        assertTrue(posted.all { it.extras.getString("android.text") == "Ready to watch" })
        assertEquals("Ready to Watch", manager.getNotificationChannel("ready_to_watch").name)
    }

    @Test fun nothingArrivedTellsNothing() {
        notifier.notify(emptyList())
        assertTrue(shadowOf(manager).allNotifications.isEmpty())
    }

    @Test fun notificationsTurnedOffTellNothing() {
        shadowOf(manager).setNotificationsEnabled(false)
        notifier.notify(listOf(dune))
        assertTrue(shadowOf(manager).allNotifications.isEmpty())
    }

    @Test fun aTvGetsNoNotification() {
        tv(true)
        notifier.notify(listOf(dune))
        assertTrue(shadowOf(manager).allNotifications.isEmpty())
    }

    @Test fun aPhoneHasNoHomeRow() = runBlocking {
        val provider = Robolectric.buildContentProvider(FakeWatchNext::class.java).create(TvContractCompat.AUTHORITY).get()
        notifier.syncHome(listOf(dune))
        assertTrue(provider.rows.isEmpty())
    }

    @Test fun aTvsHomeRowFollowsWhatIsReady() = runBlocking {
        tv(true)
        val provider = Robolectric.buildContentProvider(FakeWatchNext::class.java).create(TvContractCompat.AUTHORITY).get()
        // Another app's entry is never touched.
        provider.rows[99L] = ContentValues().apply { put(TvContractCompat.WatchNextPrograms.COLUMN_INTERNAL_PROVIDER_ID, "other:1") }
        notifier.syncHome(listOf(dune, severance))
        val ours = provider.rows.values.mapNotNull { it.getAsString(TvContractCompat.WatchNextPrograms.COLUMN_INTERNAL_PROVIDER_ID) }
        assertEquals(setOf("other:1", "ready:movie:1", "ready:tv:2"), ours.toSet())
        val duneRow = provider.rows.values.first { it.getAsString(TvContractCompat.WatchNextPrograms.COLUMN_INTERNAL_PROVIDER_ID) == "ready:movie:1" }
        assertEquals("aeriotv://request/movie/1", duneRow.getAsString(TvContractCompat.WatchNextPrograms.COLUMN_INTENT_URI))
        assertEquals("https://image.tmdb.org/t/p/w342/dune.jpg", duneRow.getAsString(TvContractCompat.WatchNextPrograms.COLUMN_POSTER_ART_URI))

        // Watched or dismissed: it leaves; one already there is left where it is.
        notifier.syncHome(listOf(severance))
        val left = provider.rows.values.mapNotNull { it.getAsString(TvContractCompat.WatchNextPrograms.COLUMN_INTERNAL_PROVIDER_ID) }
        assertEquals(setOf("other:1", "ready:tv:2"), left.toSet())
        assertEquals("the entry kept is the same row", setOf(99L, 2L), provider.rows.keys)
    }

    @Test fun aTvWithNoHomeScreenProviderDoesNotFail() = runBlocking {
        tv(true)
        notifier.syncHome(listOf(dune))
        notifier.syncHome(emptyList())
    }
}
