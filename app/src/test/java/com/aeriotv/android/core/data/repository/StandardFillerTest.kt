package com.aeriotv.android.core.data.repository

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
        val channels = listOf("disp:a" to "One", "disp:a" to "One", "m3u:b" to "Two", "disp:c" to "")
        assertEquals(listOf("disp:a" to "One"), fillerTargets(channels))
    }
}
