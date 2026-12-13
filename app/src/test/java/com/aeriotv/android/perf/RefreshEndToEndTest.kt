package com.aeriotv.android.perf

import com.aeriotv.android.core.data.db.entity.PlaylistEntity
import java.io.File
import kotlinx.coroutines.runBlocking
import java.lang.management.ManagementFactory
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * The real PlaylistRepository.refresh() against a local fake provider, Room and all.
 * Reports the median of [RUNS] refreshes after a warm-up: wall time, whole-process CPU
 * (the work runs on background threads) and bytes served. Same file runs unchanged
 * against older production code to give a before/after on the full path.
 */
@RunWith(RobolectricTestRunner::class)
class RefreshEndToEndTest {
    private val os = ManagementFactory.getOperatingSystemMXBean() as com.sun.management.OperatingSystemMXBean

    private companion object { const val RUNS = 15 }

    private fun gate() = PerfGate.require()

    private suspend fun timed(label: String, refresh: suspend () -> Result<List<*>>, min: Int, traffic: () -> String) {
        assertTrue("warm-up: ${refresh().exceptionOrNull()}", refresh().getOrThrow().size > min)
        val wall = ArrayList<Long>(); val cpu = ArrayList<Long>()
        repeat(RUNS) {
            System.gc()
            val c0 = os.processCpuTime; val w0 = System.nanoTime()
            assertTrue(refresh().getOrThrow().size > min)
            wall += (System.nanoTime() - w0) / 1_000_000
            cpu += (os.processCpuTime - c0) / 1_000_000
        }
        println("E2E $label wall_ms=${wall.sorted()[RUNS / 2]} cpu_ms=${cpu.sorted()[RUNS / 2]} runs=$wall ${traffic()}")
    }

    @Test
    fun plainM3uRefresh() = runBlocking {
        gate()
        val file = M3uFixtures.write(File.createTempFile("e2e", ".m3u"), M3uFixtures.plain(5_000))
        FakeFeedServer(file).use { server ->
            RefreshHarness().use { h ->
                val playlist = PlaylistEntity(name = "t", urlString = server.url, sourceType = "M3uUrl")
                h.db.playlistDao().upsert(playlist)
                timed("m3u-5k", { h.repository.refresh(playlist) }, 4_000) { "requests=${server.requests} bytes=${server.bodyBytes}" }
            }
        }
    }

    /** A direct-connect refresh at the live server's size: 7,894 channels, 16,746 EPG rows. */
    @Test
    fun dispatcharrDirectConnectRefresh() = runBlocking {
        gate()
        val routes = mapOf(
            "/api/channels/channels/" to DispatcharrFixtures.channelsJson(7_894),
            "/api/channels/groups/" to "[]",
            "/api/epg/epgdata/" to DispatcharrFixtures.epgDataJson(16_746),
            "/api/epg/sources/" to "[]",
        )
        FakeDispatcharrServer(routes).use { server ->
            RefreshHarness().use { h ->
                val playlist = PlaylistEntity(
                    name = "d", urlString = server.baseUrl, sourceType = "DispatcharrApiKey", apiKey = "test-key",
                )
                h.db.playlistDao().upsert(playlist)
                timed("dispatcharr-7894ch", { h.repository.refresh(playlist) }, 7_000) { "requests=${server.requestsByPath.values.sum()} bytes=${server.bytes}" }
            }
        }
    }

    /**
     * The guide half of a direct-connect refresh: loadEpg (grid download, decode, mapping)
     * and saveEpgToCache (the Room merge), 7,894 channels x 8 programmes = 63k rows.
     */
    @Test
    fun dispatcharrGuideLoadAndSave() = runBlocking {
        gate()
        val body = DispatcharrFixtures.epgGridJson(7_894, 8)
        FakeDispatcharrServer(mapOf("/api/epg/grid/" to body)).use { server ->
            RefreshHarness().use { h ->
                val playlist = PlaylistEntity(
                    name = "d", urlString = server.baseUrl, sourceType = "DispatcharrApiKey", apiKey = "test-key",
                )
                h.db.playlistDao().upsert(playlist)
                suspend fun once(): Pair<Long, Long> {
                    val t0 = System.nanoTime()
                    val programmes = h.repository.loadEpg(playlist).getOrThrow()
                    val t1 = System.nanoTime()
                    h.repository.saveEpgToCache(playlist.id, programmes)
                    val t2 = System.nanoTime()
                    assertTrue(programmes.size > 60_000)
                    return (t1 - t0) / 1_000_000 to (t2 - t1) / 1_000_000
                }
                once()
                val runs = List(RUNS) { System.gc(); once() }
                println(
                    "E2E guide-63k load_ms=${runs.map { it.first }.sorted()[RUNS / 2]} " +
                        "save_ms=${runs.map { it.second }.sorted()[RUNS / 2]} json_mb=${body.length / 1_000_000}",
                )
            }
        }
    }

    /**
     * Always on, machine-independent: how many requests a direct-connect refresh makes. Pins the
     * current shape (one list fetch per endpoint, whoami twice, the rest optional probes) so an
     * accidental fan-out or a per-page re-fetch shows up as a failing count, not as a slow app.
     */
    @Test
    fun dispatcharrRefreshRequestBudget() = runBlocking {
        val routes = mapOf(
            "/api/channels/channels/" to DispatcharrFixtures.channelsJson(300),
            "/api/channels/groups/" to "[]",
            "/api/epg/epgdata/" to DispatcharrFixtures.epgDataJson(100),
            "/api/epg/sources/" to "[]",
        )
        FakeDispatcharrServer(routes).use { server ->
            RefreshHarness().use { h ->
                val playlist = PlaylistEntity(name = "d", urlString = server.baseUrl, sourceType = "DispatcharrApiKey", apiKey = "test-key")
                h.db.playlistDao().upsert(playlist)
                assertTrue(h.repository.refresh(playlist).isSuccess)
                val r = server.requestsByPath
                for (p in listOf("/api/channels/channels/", "/api/channels/groups/", "/api/epg/epgdata/", "/api/epg/sources/")) {
                    org.junit.Assert.assertEquals("requests to $p", 1, r[p])
                }
                assertTrue("total requests ${r.values.sum()}: $r", r.values.sum() <= 10)
            }
        }
    }

    /**
     * A refresh against a server with a real round trip (100 ms, a VPN or a remote host) at a
     * modest lineup, so the number is about request SEQUENCING, not decode. Reports the median of 5.
     */
    @Test
    fun dispatcharrRefreshOverARemoteLink() = runBlocking {
        gate()
        val routes = mapOf(
            "/api/channels/channels/" to DispatcharrFixtures.channelsJson(2_000),
            "/api/channels/groups/" to "[]",
            "/api/epg/epgdata/" to DispatcharrFixtures.epgDataJson(2_000),
            "/api/epg/sources/" to "[]",
        )
        FakeDispatcharrServer(routes, latencyMs = 100).use { server ->
            RefreshHarness().use { h ->
                val playlist = PlaylistEntity(name = "d", urlString = server.baseUrl, sourceType = "DispatcharrApiKey", apiKey = "test-key")
                h.db.playlistDao().upsert(playlist)
                assertTrue(h.repository.refresh(playlist).isSuccess)
                val wall = List(5) { val t = System.nanoTime(); assertTrue(h.repository.refresh(playlist).isSuccess); (System.nanoTime() - t) / 1_000_000 }
                println("E2E remote-100ms wall_ms=${wall.sorted()[2]} runs=$wall requests_per_refresh=${server.requestsByPath.values.sum() / 6}")
            }
        }
    }

    private fun meJson(profiles: List<Int>) =
        """{"id":1,"username":"kid","api_key":"k","channel_profiles":[${profiles.joinToString(",")}]}"""

    /**
     * Child-safety filter, always on. The account's channel-profile membership is fetched
     * alongside the other lookups now, so pin both outcomes: members only when it answers,
     * NOTHING (a failed refresh, the prior list kept) when it does not. Fail-closed.
     */
    @Test
    fun accountProfileFilterStaysFailClosed() = runBlocking {
        val channels = DispatcharrFixtures.channelsJson(50)
        val base = mapOf(
            "/api/channels/channels/" to channels,
            "/api/channels/groups/" to "[]",
            "/api/epg/epgdata/" to "[]",
            "/api/epg/sources/" to "[]",
            "/api/accounts/users/me/" to meJson(listOf(7)),
        )
        // Membership answers: only channels 64000..64004 survive.
        FakeDispatcharrServer(base + ("/api/channels/profiles/7/" to """{"id":7,"name":"kids","channels":[64000,64001,64002,64003,64004]}""")).use { server ->
            RefreshHarness().use { h ->
                val pl = PlaylistEntity(name = "d", urlString = server.baseUrl, sourceType = "DispatcharrApiKey", apiKey = "test-key")
                h.db.playlistDao().upsert(pl)
                val r = h.repository.refresh(pl)
                org.junit.Assert.assertTrue(r.exceptionOrNull()?.toString(), r.isSuccess)
                org.junit.Assert.assertEquals(5, r.getOrThrow().size)
            }
        }
        // Membership is unavailable: the refresh FAILS, it never widens to all 50 channels.
        FakeDispatcharrServer(base).use { server ->
            RefreshHarness().use { h ->
                val pl = PlaylistEntity(name = "d", urlString = server.baseUrl, sourceType = "DispatcharrApiKey", apiKey = "test-key")
                h.db.playlistDao().upsert(pl)
                val r = h.repository.refresh(pl)
                org.junit.Assert.assertTrue("must fail closed, got ${r.getOrNull()?.size} channels", r.isFailure)
            }
        }
    }

    /**
     * Always on: the client advertises gzip and reads a compressed response. Compression is the
     * server's to switch on (a stock Dispatcharr behind some proxies sends JSON uncompressed);
     * this pins that the app side of the bargain holds, and reports what it is worth.
     */
    @Test
    fun clientNegotiatesGzipAndDecodesIt() = runBlocking {
        val channels = DispatcharrFixtures.channelsJson(7_894)
        val routes = mapOf(
            "/api/channels/channels/" to channels, "/api/channels/groups/" to "[]",
            "/api/epg/epgdata/" to DispatcharrFixtures.epgDataJson(16_746), "/api/epg/sources/" to "[]",
        )
        var plainBytes = 0L; var gzBytes = 0L
        for (gz in listOf(false, true)) {
            FakeDispatcharrServer(routes, gzip = gz).use { server ->
                RefreshHarness().use { h ->
                    val pl = PlaylistEntity(name = "d", urlString = server.baseUrl, sourceType = "DispatcharrApiKey", apiKey = "test-key")
                    h.db.playlistDao().upsert(pl)
                    val r = h.repository.refresh(pl)
                    assertTrue(r.exceptionOrNull()?.toString(), r.isSuccess)
                    org.junit.Assert.assertEquals(7_894, r.getOrThrow().size)
                    assertTrue("Accept-Encoding was ${server.lastAcceptEncoding}", server.lastAcceptEncoding?.contains("gzip") == true)
                    if (gz) gzBytes = server.bytes.get() else plainBytes = server.bytes.get()
                }
            }
        }
        println("GZIP refresh bytes on the wire: uncompressed=$plainBytes gzip=$gzBytes (${gzBytes * 100 / plainBytes}%)")
        assertTrue("gzip $gzBytes vs plain $plainBytes", gzBytes < plainBytes / 2)
    }
}
