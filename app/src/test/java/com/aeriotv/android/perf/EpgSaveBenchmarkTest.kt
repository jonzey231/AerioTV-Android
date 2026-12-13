package com.aeriotv.android.perf

import com.aeriotv.android.core.data.db.entity.EpgProgrammeEntity
import java.util.Random
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * The guide cache merge (`EpgProgrammeDao.mergeForPlaylist`) at a 7,894-channel / 63k-row
 * lineup. Real guides carry whole-second timestamps, so many channels share a span and the
 * merge deletes them in small `channelId IN (...)` groups; that is the shape that used to
 * scan the whole table once per group (32 s here, see [EpgProgrammeDao.deleteCoveredSpanForChannels]).
 */
@RunWith(RobolectricTestRunner::class)
class EpgSaveBenchmarkTest {

    private fun rows(channels: Int, per: Int, now: Long, wholeSeconds: Boolean): List<EpgProgrammeEntity> {
        val rnd = Random(3)
        val out = ArrayList<EpgProgrammeEntity>(channels * per)
        for (c in 0 until channels) {
            var t = now - 3_600_000L - rnd.nextInt(1_800_000)
            if (wholeSeconds) t = t / 1000 * 1000
            repeat(per) { k ->
                val len = 1_800_000L + 900_000L * rnd.nextInt(4)
                out += EpgProgrammeEntity(
                    playlistId = "p", channelId = "disp:ch$c", title = "Show ${rnd.nextInt(5000)}",
                    description = if (k % 2 == 0) "A short synopsis of the programme that is long enough to look like guide data." else "",
                    startMillis = t, endMillis = t + len, category = "", dispatcharrProgramId = null, fetchedAt = now,
                )
                t += len
            }
        }
        return out
    }

    private inline fun ms(block: () -> Unit): Long { val t = System.nanoTime(); block(); return (System.nanoTime() - t) / 1_000_000 }

    @Test
    fun mergeTimeByTimestampShape() = runBlocking {
        PerfGate.require()
        RefreshHarness().use { h ->
            val dao = h.db.epgProgrammeDao()
            val now = System.currentTimeMillis()
            for ((label, whole) in listOf("ms-jitter" to false, "whole-seconds" to true)) {
                val data = rows(7_894, 8, now, whole)
                val pid = "m-$label"
                val runs = List(3) { ms { runBlocking { dao.mergeForPlaylist(pid, data.map { it.copy(playlistId = pid) }, now) } } }
                println("EPGMERGE $label rows=${data.size} merge_ms(cold,warm,warm)=$runs")
            }
        }
    }

    /** Deterministic guard: the small-group delete must seek by channel, never scan by end time. */
    @Test
    fun spanDeleteUsesTheChannelIndex() {
        RefreshHarness().use { h ->
            val sql = "EXPLAIN QUERY PLAN DELETE FROM epg_programme WHERE playlistId = 'p' AND +endMillis > 1 AND startMillis < 2 AND channelId IN ('a','b','c')"
            val plan = h.db.openHelper.readableDatabase.query(sql).use { c -> buildList { while (c.moveToNext()) add(c.getString(3)) } }
            assertTrue(plan.toString(), plan.all { "playlistId_channelId_startMillis" in it })
        }
    }

    /**
     * Always on, and machine-independent because it is a RATIO: the same lineup merged with
     * whole-second timestamps (many channels share a span, so small delete groups) must not cost
     * many times the ms-jitter version (one channel per group). Before the planner hint this
     * was ~30x at 7,894 channels; the bound leaves room for noise on a loaded CI box.
     */
    @Test
    fun mergeDoesNotDegradeWhenChannelsShareSpans() = runBlocking {
        RefreshHarness().use { h ->
            val dao = h.db.epgProgrammeDao()
            val now = System.currentTimeMillis()
            fun timeMerge(whole: Boolean): Long {
                val pid = "r-$whole"
                val data = rows(6_000, 8, now, whole).map { it.copy(playlistId = pid) }
                runBlocking { dao.mergeForPlaylist(pid, data, now) } // fill, so the next merge has rows to delete
                return List(3) { ms { runBlocking { dao.mergeForPlaylist(pid, data, now) } } }.sorted()[1]
            }
            timeMerge(false); timeMerge(true) // warm
            val jitter = timeMerge(false)
            val whole = timeMerge(true)
            assertTrue("whole-second merge ${whole}ms vs ms-jitter ${jitter}ms", whole <= jitter * 3 + 150)
        }
    }
}
