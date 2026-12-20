package com.aeriotv.android.core.media.requests

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ArrivalRechecksTest {
    @Test
    fun `a title never seen on the server stops causing reads`() {
        val r = ArrivalRechecks(limit = 3)
        repeat(3) { assertTrue(r.shouldRead(setOf("m:1"))) }
        assertFalse(r.shouldRead(setOf("m:1")))
    }

    @Test
    fun `a newly arrived title gets its own tries`() {
        val r = ArrivalRechecks(limit = 1)
        assertTrue(r.shouldRead(setOf("m:1")))
        assertFalse(r.shouldRead(setOf("m:1")))
        assertTrue(r.shouldRead(setOf("m:1", "s:2")))
    }

    @Test
    fun `a title that showed up and left again starts over`() {
        val r = ArrivalRechecks(limit = 1)
        assertTrue(r.shouldRead(setOf("m:1")))
        assertFalse(r.shouldRead(emptySet()))
        assertTrue(r.shouldRead(setOf("m:1")))
    }
}
