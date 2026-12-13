package com.aeriotv.android.perf

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.aeriotv.android.core.data.db.AerioDatabase
import com.aeriotv.android.core.data.repository.PlaylistRepository
import com.aeriotv.android.core.network.DispatcharrClient
import com.aeriotv.android.core.network.PlaylistFetcher
import io.mockk.mockk
import io.mockk.every

/**
 * The real [PlaylistRepository] over in-memory Room (real SQLite via Robolectric), the real
 * fetcher and Dispatcharr client, and relaxed stand-ins for every collaborator a refresh
 * does not exercise (playback, profiles, VOD stores, preferences, auth broker).
 * Built by hand so the benchmark needs no Hilt graph.
 */
class RefreshHarness(
    queryCallback: androidx.room.RoomDatabase.QueryCallback? = null,
    val prefs: com.aeriotv.android.core.preferences.AppPreferences = mockk(relaxed = true),
) : AutoCloseable {
    val context: Context = ApplicationProvider.getApplicationContext()
    val db: AerioDatabase = Room.inMemoryDatabaseBuilder(context, AerioDatabase::class.java)
        .allowMainThreadQueries()
        .apply { if (queryCallback != null) setQueryCallback(kotlinx.coroutines.Dispatchers.Unconfined, queryCallback) }
        .build()
    val auth: com.aeriotv.android.core.network.DispatcharrAuthBroker = mockk(relaxed = true)

    init {
        // A relaxed broker would return a default instead of running the block.
        io.mockk.coEvery { auth.withApiKeyRetry<Any?>(any(), captureLambda()) } coAnswers {
            @Suppress("UNCHECKED_CAST")
            (lambda<suspend (String) -> Any?>().captured)("test-key")
        }
    }

    val repository = PlaylistRepository(
        context = context,
        dao = db.playlistDao(),
        fetcher = PlaylistFetcher(),
        dispatcharrClient = DispatcharrClient(),
        dispatcharrAuth = auth,
        dispatcharrTokenStore = mockk(relaxed = true),
        appPreferences = prefs,
        epgProgrammeDao = db.epgProgrammeDao(),
        epgChunkCoverageDao = db.epgChunkCoverageDao(),
        channelSnapshotDao = db.channelSnapshotDao(),
        database = db,
        activeCredentials = mockk(relaxed = true),
        lanReachability = mockk(relaxed = true),
        xtreamApi = mockk(relaxed = true),
        timeshiftController = mockk(relaxed = true),
        catchupResolver = mockk(relaxed = true),
        vodCatalogStore = mockk(relaxed = true),
        vodSnapshotStore = mockk(relaxed = true),
        snapshotStamps = mockk(relaxed = true),
        profileManager = javax.inject.Provider { mockk(relaxed = true) },
    )

    override fun close() = db.close()
}
