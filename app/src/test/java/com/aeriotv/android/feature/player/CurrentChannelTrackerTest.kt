package com.aeriotv.android.feature.player

import org.junit.Assert.assertEquals
import org.junit.Test

class CurrentChannelTrackerTest {

    private val id: (String) -> String = { it }

    /** What PlayerScreen does each composition: resolve, then report the
     *  channel the index landed on. Returns the index. */
    private fun CurrentChannelTracker.compose(list: List<String>, index: Int = indexIn(list, id)): Int {
        list.getOrNull(index)?.let { onResolved(index, it) }
        return index
    }

    @Test fun opensOnTheChannelItWasGiven() {
        val t = CurrentChannelTracker("b")
        assertEquals(1, t.compose(listOf("a", "b", "c")))
    }

    /** The bug: zap from A to B, then a playlist refresh hands over a new
     *  list instance. The viewer must stay on B, not go back to A. */
    @Test fun listRefreshKeepsTheZappedChannel() {
        val t = CurrentChannelTracker("a")
        val first = listOf("a", "b", "c")
        assertEquals(0, t.compose(first))
        // The viewer flips to "b": the screen writes index 1.
        t.compose(first, index = 1)
        assertEquals("b", t.channelId)
        val refreshed = listOf("a", "b", "c")
        assertEquals(1, t.compose(refreshed))
    }

    /** The zap wrote the index, but the new list landed before the next
     *  composition could report it: the reseed must still see the zap. */
    @Test fun zapNotYetComposedSurvivesANewList() {
        val t = CurrentChannelTracker("a")
        val first = listOf("a", "b", "c")
        assertEquals(0, t.compose(first))
        // Index written to 2 ("c"); no composition, so no onResolved.
        assertEquals("a", t.channelId)
        val refreshed = listOf("x", "a", "b", "c")
        assertEquals(3, t.reseed(first, 2, refreshed, id))
        assertEquals("c", t.channelId)
    }

    @Test fun reseedWithNoEarlierListOrAMissKeepsTheWantedChannel() {
        val t = CurrentChannelTracker("b")
        // First list ever: nothing to read back.
        assertEquals(1, t.reseed(null, -1, listOf("a", "b"), id))
        // The index was a miss (-1) against an empty list: keep "b".
        assertEquals(0, t.reseed(emptyList(), -1, listOf("b", "a"), id))
        // An index past the old list's end reads nothing either.
        assertEquals(0, t.reseed(listOf("a"), 7, listOf("b", "a"), id))
        assertEquals("b", t.channelId)
    }

    @Test fun refreshThatReordersFollowsTheChannel() {
        val t = CurrentChannelTracker("a")
        val first = listOf("a", "b", "c")
        t.compose(first)
        t.compose(first, index = 2)
        assertEquals(0, t.compose(listOf("c", "x", "a", "b")))
        assertEquals("c", t.channelId)
    }

    /** A removed channel is a miss (-1), never channel 0, and the wanted
     *  channel is kept so a later list that has it resolves again. */
    @Test fun channelRemovedFromListIsAMissNotChannelZero() {
        val t = CurrentChannelTracker("a")
        val first = listOf("a", "b", "c")
        t.compose(first)
        t.compose(first, index = 1)
        assertEquals(-1, t.compose(listOf("a", "c")))
        assertEquals("b", t.channelId)
        assertEquals(2, t.compose(listOf("a", "c", "b")))
    }

    /** Hydration race: the list is empty when the player opens. */
    @Test fun listArrivesLater() {
        val t = CurrentChannelTracker("c")
        assertEquals(-1, t.compose(emptyList()))
        assertEquals("c", t.channelId)
        assertEquals(2, t.compose(listOf("a", "b", "c")))
    }

    @Test fun unknownIdStaysAMiss() {
        val t = CurrentChannelTracker("zz")
        assertEquals(-1, t.compose(listOf("a", "b")))
        assertEquals(-1, t.compose(listOf("a", "b", "c")))
    }

    /** Two rows share an id: the viewer's own row wins while it still holds
     *  the id, so a refresh does not move them to the other row. */
    @Test fun duplicateIdsKeepTheViewersRow() {
        val t = CurrentChannelTracker("a")
        val first = listOf("a", "dup", "b", "dup")
        t.compose(first)
        t.compose(first, index = 3)
        assertEquals(3, t.compose(listOf("a", "dup", "b", "dup")))
    }

    @Test fun duplicateIdsFallBackToTheFirstMatch() {
        val t = CurrentChannelTracker("dup")
        // Never resolved before: first match.
        assertEquals(1, t.compose(listOf("a", "dup", "b", "dup")))
        // The viewer's row no longer holds the id: first match.
        val first = listOf("a", "dup", "b", "dup")
        t.compose(first, index = 3)
        assertEquals(1, t.compose(listOf("a", "dup", "b")))
        assertEquals(0, t.compose(listOf("dup")))
    }

    @Test fun pureLookupNeverCoercesAMiss() {
        assertEquals(-1, CurrentChannelTracker.indexOf(listOf("a", "b"), "c", 0, id))
        assertEquals(-1, CurrentChannelTracker.indexOf(emptyList(), "a", 5, id))
    }
}
