package com.aeriotv.android.feature.livetv.grid

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SlotLabelCacheTest {
    private val slot = 30 * 60_000L
    // A real slot start: epoch milliseconds, far outside the boxed Long cache.
    private val t0 = 1_797_000_000_000L / slot * slot

    @Test fun aStoredLabelComesBack() {
        val cache = SlotLabelCache<String>()
        assertNull(cache[t0])
        cache[t0] = "6:00pm"
        cache[t0 + slot] = "6:30pm"
        assertEquals("6:00pm", cache[t0])
        assertEquals("6:30pm", cache[t0 + slot])
        assertEquals(2, cache.size)
    }

    @Test fun aFullCacheIsEmptiedBeforeTheNextLabel() {
        val cache = SlotLabelCache<String>(maxEntries = 3)
        for (i in 0 until 3) cache[t0 + i * slot] = "s$i"
        assertEquals(3, cache.size)
        cache[t0 + 3 * slot] = "s3"
        assertEquals(1, cache.size)
        assertNull(cache[t0])
        assertEquals("s3", cache[t0 + 3 * slot])
    }

    @Test fun replacingALabelInAFullCacheKeepsTheOthers() {
        val cache = SlotLabelCache<String>(maxEntries = 2)
        cache[t0] = "a"
        cache[t0 + slot] = "b"
        cache[t0] = "a2"
        assertEquals(2, cache.size)
        assertEquals("a2", cache[t0])
        assertEquals("b", cache[t0 + slot])
    }

    @Test fun itNeverHoldsMoreThanItsCap() {
        val cache = SlotLabelCache<String>(maxEntries = 8)
        for (i in 0 until 1_000) {
            cache[t0 + i * slot] = "s$i"
            assert(cache.size <= 8)
        }
    }
}
