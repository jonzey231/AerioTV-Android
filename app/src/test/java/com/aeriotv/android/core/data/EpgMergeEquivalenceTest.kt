package com.aeriotv.android.core.data

import com.aeriotv.android.core.data.db.entity.EpgProgrammeEntity
import com.aeriotv.android.perf.RefreshHarness
import java.util.Random
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * mergeForPlaylist now deletes with `+endMillis` (a planner hint). It must leave exactly the
 * rows the plain-SQL delete left, whatever the span grouping looks like.
 */
@RunWith(RobolectricTestRunner::class)
class EpgMergeEquivalenceTest {

    private fun feed(rnd: Random, now: Long, channels: Int, aligned: Boolean): List<EpgProgrammeEntity> {
        val out = ArrayList<EpgProgrammeEntity>()
        for (c in 0 until channels) {
            var t = now - 3_600_000L - (if (aligned) 900_000L * rnd.nextInt(4) else rnd.nextInt(1_800_000).toLong())
            repeat(1 + rnd.nextInt(9)) {
                val len = 900_000L * (1 + rnd.nextInt(6))
                out += EpgProgrammeEntity(playlistId = "x", channelId = "c$c", title = "t${rnd.nextInt(50)}", description = "",
                    startMillis = t, endMillis = t + len, category = "", dispatcharrProgramId = null, fetchedAt = now)
                t += len + if (rnd.nextInt(6) == 0) 600_000L else 0L
            }
        }
        return out
    }

    private fun rows(h: RefreshHarness, playlist: String): List<List<Any>> =
        runBlocking { h.db.epgProgrammeDao().forPlaylist(playlist) }
            .map { listOf(it.channelId, it.startMillis, it.endMillis, it.title) }
            .sortedWith(compareBy({ it[0] as String }, { it[1] as Long }))

    @Test
    fun sameRowsAsPlainDelete() = runBlocking {
        RefreshHarness().use { h ->
            val dao = h.db.epgProgrammeDao()
            val db = h.db.openHelper.writableDatabase
            for (seed in 1L..12L) for (aligned in listOf(false, true)) {
                val rnd = Random(seed)
                val now = 1_800_000_000_000L
                val first = feed(rnd, now - 7_200_000L, 60, aligned)     // what is cached
                val second = feed(rnd, now, 70, aligned)                  // the fresh feed
                val newP = "new-$seed-$aligned"; val oldP = "old-$seed-$aligned"
                dao.insertAll(first.map { it.copy(playlistId = newP) })
                dao.insertAll(first.map { it.copy(playlistId = oldP) })
                dao.mergeForPlaylist(newP, second.map { it.copy(playlistId = newP) }, now)
                // Reference: the same merge with the delete as it was before the hint.
                val fresh = second.map { it.copy(playlistId = oldP) }.filter { it.endMillis - it.startMillis >= 30_000L }
                val span = HashMap<String, LongArray>()
                for (r in fresh) { val c = span[r.channelId]; if (c == null) span[r.channelId] = longArrayOf(r.startMillis, r.endMillis) else { c[0] = minOf(c[0], r.startMillis); c[1] = maxOf(c[1], r.endMillis) } }
                for ((ch, sp) in span) {
                    val from = maxOf(now, sp[0]); if (sp[1] <= from) continue
                    db.execSQL("DELETE FROM epg_programme WHERE playlistId = '$oldP' AND endMillis > $from AND startMillis < ${sp[1]} AND channelId IN ('$ch')")
                }
                dao.insertAll(fresh)
                assertEquals("seed=$seed aligned=$aligned", rows(h, oldP), rows(h, newP))
            }
        }
    }
}
