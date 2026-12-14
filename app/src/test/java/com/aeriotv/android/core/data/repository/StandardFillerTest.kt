package com.aeriotv.android.core.data.repository

import com.aeriotv.android.core.data.db.dao.SnapshotNameRow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class StandardFillerTest {
    @Test
    fun onlyTheServersOwnFillerIsSkipped() {
        assertTrue(isStandardFiller("dummy-standard-42-20261214T100000"))
        assertFalse(isStandardFiller("dummy-custom-42-20261214T100000"))
        assertFalse(isStandardFiller("17284"))
        assertFalse(isStandardFiller(null))
    }

    @Test
    fun cleanupOnlyTargetsDispatcharrChannels() {
        val channels = listOf(
            SnapshotNameRow("disp:a", "u", "One", "a"),
            SnapshotNameRow("b", "u", "Two", "two.tv"),
            SnapshotNameRow("disp:c", "u", "", "c"),
        )
        assertEquals(listOf("disp:a" to "One", "a" to "One"), fillerTargets(channels))
    }
}
