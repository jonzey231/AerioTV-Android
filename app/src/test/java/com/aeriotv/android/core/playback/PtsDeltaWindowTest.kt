package com.aeriotv.android.core.playback

import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Test

class PtsDeltaWindowTest {

    /** The boxed implementation this class replaced. */
    private class Reference {
        private val deltas = ArrayDeque<Long>()
        val size get() = deltas.size
        fun add(d: Long) {
            deltas.addLast(d)
            if (deltas.size > 60) deltas.removeFirst()
        }
        fun median(): Long = deltas.sorted().let { it[it.size / 2] }
        fun trimmedMean(): Double {
            val sorted = deltas.sorted()
            val trim = sorted.size / 10
            return sorted.subList(trim, sorted.size - trim).average()
        }
    }

    @Test fun matchesTheBoxedImplementationOnRandomStreams() {
        val random = Random(20261214)
        repeat(1_000) {
            val window = PtsDeltaWindow(60)
            val reference = Reference()
            repeat(1 + random.nextInt(200)) {
                val d = 4_000L + random.nextLong(206_001L)
                window.add(d)
                reference.add(d)
                assertEquals(reference.size, window.size)
                assertEquals(reference.median(), window.medianUs())
                assertEquals(reference.trimmedMean(), window.trimmedMeanUs(), 0.0)
            }
        }
    }

    // Some feeds round PTS to whole milliseconds (16 / 17 ms alternating at 59.94 fps);
    // the trimmed mean recovers about 16.5 ms where a median would land on 17 ms.
    @Test fun trimmedMeanRecoversRoundedMillisecondTimestamps() {
        val window = PtsDeltaWindow(60)
        repeat(60) { window.add(if (it % 3 == 0) 16_000L else 17_000L) }
        assertEquals(16_666.7, window.trimmedMeanUs(), 100.0)
        assertEquals(17_000L, window.medianUs())
    }

    @Test fun clearEmptiesTheWindow() {
        val window = PtsDeltaWindow(60)
        repeat(90) { window.add(20_000L) }
        window.clear()
        assertEquals(0, window.size)
        window.add(40_000L)
        assertEquals(1, window.size)
        assertEquals(40_000L, window.medianUs())
    }
}
