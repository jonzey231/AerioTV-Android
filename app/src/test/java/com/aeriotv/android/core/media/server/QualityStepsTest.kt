package com.aeriotv.android.core.media.server

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Stepping the stream quality down, and when a connection counts as too slow. */
class QualityStepsTest {
    @Test
    fun `quality steps down one level at a time and stops at the bottom`() {
        val (original, high, medium, low) = Quality.all
        assertEquals(Quality.ORIGINAL, original)
        assertNull(original.maxKbps)
        assertEquals(high, Quality.below(original))
        assertEquals(8_000, high.maxKbps)
        assertEquals(medium, Quality.below(high))
        assertEquals(4_000, medium.maxKbps)
        assertEquals(low, Quality.below(medium))
        assertEquals(1_500, low.maxKbps)
        assertNull(Quality.below(low))
        assertEquals(4, Quality.all.size)
        assertEquals(Quality.all.map { it.label }.toSet().size, Quality.all.size)
    }

    /** Plays [watch] from [from] to [to] (inclusive) a tick a second; true when any tick asked to drop. */
    private fun run(watch: StallWatch, from: Long, to: Long, buffering: Boolean, wantsToPlay: Boolean = true): List<Long> =
        (from..to step 1_000).filter { watch.tick(it, buffering, wantsToPlay) }

    @Test
    fun `starting up may take 25 seconds before quality drops`() {
        val watch = StallWatch()
        assertEquals(listOf(25_000L), run(watch, 0, 30_000, buffering = true))
    }

    @Test
    fun `once playing, one stall of 12 seconds drops quality`() {
        val watch = StallWatch()
        run(watch, 0, 5_000, buffering = false)
        assertFalse(watch.tick(10_000, buffering = true, wantsToPlay = true))
        assertFalse(watch.tick(21_999, buffering = true, wantsToPlay = true))
        assertTrue(watch.tick(22_000, buffering = true, wantsToPlay = true))
    }

    @Test
    fun `it answers once, then waits for new evidence`() {
        val watch = StallWatch()
        run(watch, 0, 1_000, buffering = false)
        assertEquals(listOf(13_000L), run(watch, 1_000, 20_000, buffering = true).take(1))
        // Still buffering after the drop: the settle time and a fresh long-stall clock apply.
        assertEquals(emptyList<Long>(), run(watch, 14_000, 32_000, buffering = true))
        assertTrue(watch.tick(33_000, buffering = true, wantsToPlay = true))
    }

    @Test
    fun `three short stalls within two minutes drop quality`() {
        val watch = StallWatch()
        run(watch, 0, 9_000, buffering = false)
        assertEquals(emptyList<Long>(), run(watch, 10_000, 12_000, buffering = true))
        assertEquals(emptyList<Long>(), run(watch, 13_000, 39_000, buffering = false))
        assertEquals(emptyList<Long>(), run(watch, 40_000, 42_000, buffering = true))
        assertEquals(emptyList<Long>(), run(watch, 43_000, 69_000, buffering = false))
        assertTrue(watch.tick(70_000, buffering = true, wantsToPlay = true))
    }

    @Test
    fun `stalls spread over more than two minutes do not`() {
        val watch = StallWatch()
        run(watch, 0, 1_000, buffering = false)
        for (start in listOf(10_000L, 75_000L, 131_000L)) {
            assertEquals(emptyList<Long>(), run(watch, start, start + 2_000, buffering = true))
            assertEquals(emptyList<Long>(), run(watch, start + 3_000, start + 5_000, buffering = false))
        }
    }

    @Test
    fun `buffering while paused is not a stall`() {
        val watch = StallWatch()
        run(watch, 0, 1_000, buffering = false)
        assertEquals(emptyList<Long>(), run(watch, 2_000, 120_000, buffering = true, wantsToPlay = false))
        // Paused before ever playing does not count as having played either.
        val fresh = StallWatch()
        run(fresh, 0, 5_000, buffering = false, wantsToPlay = false)
        assertFalse(fresh.tick(6_000, buffering = true, wantsToPlay = true))
        assertFalse(fresh.tick(6_000 + 24_000, buffering = true, wantsToPlay = true))
        assertTrue(fresh.tick(6_000 + 25_000, buffering = true, wantsToPlay = true))
    }

    @Test
    fun `the wait after a seek is not counted`() {
        val watch = StallWatch()
        run(watch, 0, 99_000, buffering = false)
        watch.reset(100_000)
        // The long-stall clock starts when the 8 second settle ends.
        assertEquals(listOf(120_000L), run(watch, 100_000, 125_000, buffering = true))
    }

    @Test
    fun `stalls during the settle time after a seek do not add up`() {
        val watch = StallWatch()
        run(watch, 0, 9_000, buffering = false)
        watch.reset(10_000)
        // Three short stalls, all within the settle time.
        for (start in listOf(10_000L, 13_000L, 16_000L)) {
            assertFalse(watch.tick(start, buffering = true, wantsToPlay = true))
            assertFalse(watch.tick(start + 1_000, buffering = false, wantsToPlay = true))
        }
        assertFalse(watch.tick(30_000, buffering = true, wantsToPlay = true))
    }

    @Test
    fun `a new stream that has not started gets the start-up allowance again`() {
        val watch = StallWatch()
        run(watch, 0, 9_000, buffering = false)
        watch.reset(10_000, started = false)
        // Measured from the end of the settle time (18 s), the 25 second start-up allowance applies.
        assertEquals(listOf(43_000L), run(watch, 10_000, 50_000, buffering = true))
    }
}
