package com.aeriotv.android.core.network

import com.aeriotv.android.perf.DispatcharrFixtures
import java.util.Random
import org.junit.Assert.assertEquals
import org.junit.Test

/** Pins [sortedForGuide] to the compareBy expression it replaced, ties and nulls included. */
class DispatcharrChannelOrderTest {

    private fun legacy(list: List<DispatcharrChannel>) = list.sortedWith(
        compareBy({ it.displayChannelNumber ?: Double.MAX_VALUE }, { it.displayName.lowercase() }),
    )

    private fun channels(n: Int, seed: Long): List<DispatcharrChannel> {
        val rnd = Random(seed)
        return List(n) { i ->
            DispatcharrChannel(
                id = i,
                name = DispatcharrFixtures.name(rnd, i),
                uuid = "u$i",
                // Few distinct numbers + some null => many ties, which must stay in server order.
                channelNumber = if (rnd.nextInt(6) == 0) null else rnd.nextInt(40).toDouble(),
                effectiveName = if (rnd.nextInt(5) == 0) DispatcharrFixtures.name(rnd, i) else null,
                effectiveChannelNumber = if (rnd.nextInt(8) == 0) rnd.nextInt(40) + 0.5 else null,
            )
        }
    }

    @Test
    fun sameOrderIncludingTies() {
        for (seed in 1L..8L) {
            val list = channels(3_000, seed)
            assertEquals("seed $seed", legacy(list).map { it.id }, list.sortedForGuide().map { it.id })
        }
    }

    @Test
    fun emptyAndSingle() {
        assertEquals(emptyList<DispatcharrChannel>(), emptyList<DispatcharrChannel>().sortedForGuide())
        val one = channels(1, 1)
        assertEquals(one, one.sortedForGuide())
    }
}
