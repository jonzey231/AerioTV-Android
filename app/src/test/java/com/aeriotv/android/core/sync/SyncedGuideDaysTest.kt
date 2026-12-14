package com.aeriotv.android.core.sync

import org.junit.Assert.assertEquals
import org.junit.Test

class SyncedGuideDaysTest {
    @Test
    fun theSyncedValueWins() {
        assertEquals(7, syncedGuideDays(remote = 7, local = 3))
    }

    @Test
    fun anOlderFileKeepsThisDevicesValue() {
        assertEquals(3, syncedGuideDays(remote = null, local = 3))
        assertEquals(0, syncedGuideDays(remote = null, local = null))
    }
}
