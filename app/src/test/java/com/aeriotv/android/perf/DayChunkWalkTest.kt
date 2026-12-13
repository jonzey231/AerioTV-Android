package com.aeriotv.android.perf

import com.aeriotv.android.core.data.db.entity.PlaylistEntity
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * The background day-chunk walk (`extendGridWindowInBackground`, Dispatcharr >= 0.30): after the
 * live -1h..+24h grid paints, one grid request per missing UTC day is fetched and merged, 250 ms
 * apart, and recorded in `epg_chunk_coverage` so the next launch fetches only what is missing.
 */
@RunWith(RobolectricTestRunner::class)
class DayChunkWalkTest {
    private val day = 86_400_000L

    private fun playlist(url: String, guideDays: Int?) = PlaylistEntity(
        name = "d", urlString = url, sourceType = "DispatcharrApiKey", apiKey = "test-key",
        dispatcharrServerVersion = "0.34.1",
        epgRetentionDays = guideDays ?: com.aeriotv.android.core.data.db.entity.GUIDE_DAYS_ALL,
    )

    /** Wait until the walk has been quiet (no new grid request) for [quietMs]. */
    private suspend fun awaitQuiet(server: FakeDispatcharrServer, quietMs: Long = 1_500, maxMs: Long = 120_000) {
        val t0 = System.currentTimeMillis()
        var last = -1
        var lastChange = System.currentTimeMillis()
        while (System.currentTimeMillis() - t0 < maxMs) {
            val n = server.requestLog.size
            if (n != last) { last = n; lastChange = System.currentTimeMillis() }
            if (System.currentTimeMillis() - lastChange > quietMs && n > 0) return
            delay(100)
        }
    }

    private fun chunkRequests(server: FakeDispatcharrServer) =
        server.requestLog.filter { it.startsWith("/api/epg/grid/?") && "start=" in it }

    /** Fixed Guide Days: a launch fetches each missing day once; the next launch fetches none. */
    @Test
    fun secondWalkFetchesNothingWhenCoverageIsFresh() = runBlocking {
        val now = System.currentTimeMillis()
        val handler = DispatcharrFixtures.epgGridWindowHandler(200, now - 3 * day, now + 6 * day, now)
        FakeDispatcharrServer(emptyMap(), dynamicRoutes = mapOf("/api/epg/grid/" to handler)).use { server ->
            RefreshHarness().use { h ->
                val pl = playlist(server.baseUrl, 2)
                h.db.playlistDao().upsert(pl)
                h.repository.loadEpg(pl).getOrThrow()
                awaitQuiet(server)
                val first = chunkRequests(server).size
                assertTrue("first walk fetched $first chunks: ${server.requestLog}", first in 3..5)
                assertEquals("each day chunk fetched once", first, chunkRequests(server).toSet().size)
                val rowsAfterFirst = h.db.epgProgrammeDao().let { dao ->
                    h.db.openHelper.readableDatabase.query("SELECT COUNT(*) FROM epg_programme").use { c -> c.moveToFirst(); c.getInt(0) }
                }
                assertTrue(rowsAfterFirst > 200 * 24)

                h.repository.loadEpg(pl).getOrThrow() // second launch, coverage is fresh
                awaitQuiet(server)
                assertEquals("second launch refetched chunks", first, chunkRequests(server).size)
            }
        }
    }

    /** Timing report: All Available at a mid-size lineup. Opt-in. */
    @Test
    fun walkAllAvailable() = runBlocking {
        PerfGate.require()
        val channels = 2_000
        val now = System.currentTimeMillis()
        val handler = DispatcharrFixtures.epgGridWindowHandler(channels, now - 3 * day, now + 6 * day, now)
        FakeDispatcharrServer(emptyMap(), dynamicRoutes = mapOf("/api/epg/grid/" to handler)).use { server ->
            RefreshHarness().use { h ->
                val pl = playlist(server.baseUrl, null)
                h.db.playlistDao().upsert(pl)
                val t0 = System.nanoTime()
                h.repository.loadEpg(pl).getOrThrow()
                val liveMs = (System.nanoTime() - t0) / 1_000_000
                val w0 = System.nanoTime()
                awaitQuiet(server)
                val walkMs = (System.nanoTime() - w0) / 1_000_000 - 1_500
                val n = chunkRequests(server).size
                val rows = h.db.openHelper.readableDatabase.query("SELECT COUNT(*) FROM epg_programme").use { c -> c.moveToFirst(); c.getInt(0) }
                println(
                    "DAYWALK channels=$channels live_ms=$liveMs chunk_requests=$n walk_ms=$walkMs " +
                        "per_chunk_ms=${walkMs / maxOf(n, 1)} (of which ${250} is the fixed pause) rows=$rows bytes=${server.bytes}",
                )
                val t1 = System.nanoTime()
                h.repository.loadEpg(pl).getOrThrow()
                val before = chunkRequests(server).size
                val liveMs2 = (System.nanoTime() - t1) / 1_000_000
                awaitQuiet(server)
                println("DAYWALK second launch: live_ms=$liveMs2 new_chunk_requests=${chunkRequests(server).size - before}")
                println("DAYWALK new requests: ${chunkRequests(server).drop(before)}")
                println("DAYWALK first-walk requests: ${chunkRequests(server).take(before)}")
                val t2 = System.nanoTime()
                h.repository.loadEpg(pl).getOrThrow()
                println("DAYWALK third launch live_ms=${(System.nanoTime() - t2) / 1_000_000}")
            }
        }
    }
}
