package com.aeriotv.android.perf

import com.aeriotv.android.core.data.M3UChannel
import com.aeriotv.android.core.data.db.entity.PlaylistEntity
import java.util.Random
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** The channel snapshot write in PlaylistRepository.saveChannelsToCache, at lineup sizes from a Dispatcharr server to a big XC panel. */
@RunWith(RobolectricTestRunner::class)
class SnapshotWriteBenchmarkTest {

    @org.junit.Before fun gate() = PerfGate.require()

    private fun channels(n: Int): List<M3UChannel> {
        val rnd = Random(5)
        return List(n) { i ->
            M3UChannel(
                id = "disp:uuid-${i.toString().padStart(8, '0')}-aaaa-bbbb-cccc-dddddddddddd",
                name = DispatcharrFixtures.name(rnd, i),
                url = "http://192.168.100.190:9191/proxy/ts/stream/uuid-$i",
                groupTitle = "Group ${i % 40}",
                tvgID = "ch$i.us", tvgName = "Channel $i", tvgLogo = "http://192.168.100.190:9191/api/channels/logos/$i/cache/",
                channelNumber = (1 + i).toString(), dispatcharrChannelId = i,
                catchupDays = if (i % 9 == 0) 3 else 0, catchupStreamId = if (i % 9 == 0) "$i" else null,
            )
        }
    }

    private inline fun ms(block: () -> Unit): Long { val t = System.nanoTime(); block(); return (System.nanoTime() - t) / 1_000_000 }

    @Test
    fun write() = runBlocking {
        RefreshHarness().use { h ->
            val pl = PlaylistEntity(id = "s", name = "s", urlString = "http://h", sourceType = "DispatcharrApiKey", apiKey = "k")
            h.db.playlistDao().upsert(pl)
            for (n in listOf(7_894, 53_000, 100_000)) {
                val list = channels(n)
                h.repository.saveChannelsToCache("s", list) // warm
                val save = List(3) { ms { runBlocking { h.repository.saveChannelsToCache("s", list) } } }
                val read = List(3) { ms { runBlocking { h.db.channelSnapshotDao().forPlaylistKey("s") } } }
                val touch = List(3) { ms { runBlocking { h.db.openHelper.writableDatabase.execSQL("UPDATE channel_snapshot SET fetchedAt = ${System.currentTimeMillis()} WHERE playlistId = 's'") } } }
                println("SNAPSHOT n=$n save_ms=$save read_ms=$read touch_ms=$touch")
            }
        }
    }

    /**
     * Every saveEpgToCache builds the catch-up history window from the WHOLE channel snapshot
     * (read all rows, map each to a channel, derive its guide key). The background guide walk
     * saves once per day-chunk, so that cost repeats. Measured with a ten-programme save so the
     * snapshot work is all there is to see.
     */
    @Test
    fun epgSaveCostOfTheHistoryWindow() = runBlocking {
        RefreshHarness().use { h ->
            val pl = PlaylistEntity(id = "w", name = "w", urlString = "http://h", sourceType = "DispatcharrApiKey", apiKey = "k")
            h.db.playlistDao().upsert(pl)
            val now = System.currentTimeMillis()
            val tiny = List(10) { i ->
                com.aeriotv.android.core.data.EPGProgramme(channelId = "disp:ch$i", title = "t$i", description = "", startMillis = now + i * 3_600_000L, endMillis = now + (i + 1) * 3_600_000L, category = "")
            }
            val none = List(3) { ms { runBlocking { h.repository.saveEpgToCache("w", tiny) } } }
            println("HISTWINDOW no snapshot: $none")
            for (n in listOf(7_894, 53_000)) {
                h.repository.saveChannelsToCache("w", channels(n))
                h.repository.saveEpgToCache("w", tiny)
                val withSnap = List(3) { ms { runBlocking { h.repository.saveEpgToCache("w", tiny) } } }
                println("HISTWINDOW n=$n channels in snapshot, 10-programme save ms: $withSnap")
            }
        }
    }
}

/** sha1Hex is the guide-key hash for every non-Dispatcharr channel. */
class GuideKeyHashBenchmarkTest {
    private fun legacy(s: String): String {
        val d = java.security.MessageDigest.getInstance("SHA-1").digest(s.toByteArray(Charsets.UTF_8))
        val sb = StringBuilder(40)
        for (b in d) sb.append(String.format("%02x", b))
        return sb.toString()
    }

    @org.junit.Test
    fun sameOutputAndFaster() {
        val rnd = Random(8)
        val urls = List(53_000) { "http://panel.example:8080/live/user/pass/${rnd.nextInt(1_000_000)}.ts" } + listOf("", " x ", "é€😀")
        for (u in urls.take(2_000) + urls.takeLast(3)) org.junit.Assert.assertEquals(legacy(u), com.aeriotv.android.core.guide.sha1Hex(u))
        if (!PerfGate.enabled) return
        val results = ArrayList<PerfResult>()
        var a = 0; var b = 0
        results += PerfRecorder.measure("sha1 hex x53k: String.format per byte", urls.size) { a = 0; for (u in urls) a += legacy(u).length }
        results += PerfRecorder.measure("sha1 hex x53k: lookup table", urls.size) { b = 0; for (u in urls) b += com.aeriotv.android.core.guide.sha1Hex(u).length }
        org.junit.Assert.assertEquals(a, b)
        PerfRecorder.report("Guide key hash", results, "guide-key-hash.md")
    }
}
