package com.aeriotv.android.feature.livetv.grid

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GuideLogoBudgetTest {

    @Test fun underBothCapsNothingGoes() {
        val b = GuideLogoBudget(maxEntries = 3, maxBytes = 100)
        assertEquals(emptyList<String>(), b.record("a", 10))
        assertEquals(emptyList<String>(), b.record("b", 10))
        assertEquals(emptyList<String>(), b.record("c", 10))
        assertEquals(3, b.size)
        assertEquals(30L, b.bytes)
    }

    @Test fun overTheEntryCapTheOldestGoes() {
        val b = GuideLogoBudget(maxEntries = 2, maxBytes = 1_000)
        b.record("a", 10)
        b.record("b", 10)
        assertEquals(listOf("a"), b.record("c", 10))
        assertFalse("a" in b)
        assertTrue("b" in b)
        assertTrue("c" in b)
        assertEquals(20L, b.bytes)
    }

    @Test fun aDrawnLogoIsKeptOverAnOlderOne() {
        val b = GuideLogoBudget(maxEntries = 2, maxBytes = 1_000)
        b.record("a", 10)
        b.record("b", 10)
        b.touch("a")
        assertEquals(listOf("b"), b.record("c", 10))
        assertTrue("a" in b)
    }

    @Test fun overTheByteCapAsManyGoAsItTakes() {
        val b = GuideLogoBudget(maxEntries = 100, maxBytes = 100)
        b.record("a", 40)
        b.record("b", 40)
        b.record("c", 10)
        assertEquals(listOf("a", "b"), b.record("d", 60))
        assertEquals(70L, b.bytes)
        assertEquals(2, b.size)
    }

    @Test fun theLogoJustRecordedIsNeverEvicted() {
        val b = GuideLogoBudget(maxEntries = 100, maxBytes = 100)
        b.record("a", 40)
        assertEquals(listOf("a"), b.record("huge", 500))
        assertTrue("huge" in b)
        assertEquals(500L, b.bytes)
    }

    @Test fun recordingAgainReplacesTheSize() {
        val b = GuideLogoBudget(maxEntries = 100, maxBytes = 100)
        b.record("a", 40)
        assertEquals(emptyList<String>(), b.record("a", 60))
        assertEquals(1, b.size)
        assertEquals(60L, b.bytes)
    }

    @Test fun failedLoadsCountAsEntriesOnly() {
        val b = GuideLogoBudget(maxEntries = 2, maxBytes = 100)
        b.record("bad1", 0)
        b.record("bad2", 0)
        assertEquals(listOf("bad1"), b.record("bad3", 0))
        assertEquals(0L, b.bytes)
    }

    @Test fun forgetFreesTheBytes() {
        val b = GuideLogoBudget(maxEntries = 100, maxBytes = 100)
        b.record("a", 40)
        b.record("b", 40)
        b.forget("a")
        b.forget("missing")
        assertEquals(40L, b.bytes)
        assertEquals(emptyList<String>(), b.record("c", 60))
    }

    @Test fun touchingAnUnknownUrlAddsNothing() {
        val b = GuideLogoBudget(maxEntries = 2, maxBytes = 100)
        b.touch("nope")
        assertEquals(0, b.size)
        assertFalse("nope" in b)
    }
}
