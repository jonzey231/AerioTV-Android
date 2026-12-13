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
}
