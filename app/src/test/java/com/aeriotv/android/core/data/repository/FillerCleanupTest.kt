package com.aeriotv.android.core.data.repository

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

class FillerCleanupTest {
    private val targets = List(FILLER_BATCH_CHANNELS * 2 + 1) { it }

    @Test
    fun theLogIsEmptiedAfterEveryBatch() = runBlocking {
        val events = mutableListOf<String>()
        val result = cleanFillerInBatches(
            targets,
            freeBytes = { FILLER_MIN_FREE_BYTES },
            delete = { events.add("delete ${it.size}"); it.size },
            flushLog = { events.add("flush") },
        )
        assertEquals(FillerCleanupResult(targets.size, finished = true), result)
        assertEquals(
            listOf("flush", "delete 25", "flush", "delete 25", "flush", "delete 1", "flush"),
            events,
        )
    }

    @Test
    fun itStopsUnfinishedWhenSpaceRunsLow() = runBlocking {
        var free = FILLER_MIN_FREE_BYTES
        val result = cleanFillerInBatches(
            targets,
            freeBytes = { free },
            delete = { free -= 1; it.size },
            flushLog = {},
        )
        assertEquals(FillerCleanupResult(FILLER_BATCH_CHANNELS, finished = false), result)
    }
}
