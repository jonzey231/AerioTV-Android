package com.aeriotv.android.feature.livetv

import com.aeriotv.android.core.data.M3UChannel
import com.aeriotv.android.feature.playlist.PlaylistViewModel
import com.aeriotv.android.feature.playlist.SortMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Test

class ChannelSortKeysTest {
    private fun ch(name: String, number: String?, group: String = "G") =
        M3UChannel(id = name, name = name, url = "http://x/$name", channelNumber = number, groupTitle = group)

    private val channels = listOf(
        ch("delta", "10"), ch("Hidden", "1", group = "H"), ch("Bravo", "9.5"), ch("alpha", null), ch("Charlie", "x"),
    )

    private fun order(list: List<M3UChannel>, sort: SortMode, favorites: Set<String> = emptySet()) =
        computeDisplayChannels(
            list, PlaylistViewModel.ALL_GROUPS, "", sort, listOf("G", "H"), GroupSortMode.Default,
            hiddenGroups = setOf("H"), favoriteIds = favorites, collections = emptyList(),
        ).map { it.name }

    @Test
    fun `keys stay with their channel when a hidden group is left out`() {
        assertEquals(listOf("Bravo", "delta", "alpha", "Charlie"), order(channels, SortMode.ByNumber))
        assertEquals(listOf("alpha", "Bravo", "Charlie", "delta"), order(channels, SortMode.ByName))
        assertEquals(listOf("delta", "Bravo", "alpha", "Charlie"), order(channels, SortMode.FavoritesFirst, setOf("delta")))
    }

    @Test
    fun `the same list reuses its keys and a new list gets its own`() {
        val first = ChannelSortKeys.of(channels)
        assertSame(first, ChannelSortKeys.of(channels))
        val renumbered = channels.map { if (it.name == "delta") it.copy(channelNumber = "2") else it }
        assertNotSame(first, ChannelSortKeys.of(renumbered))
        assertEquals("delta", order(renumbered, SortMode.ByNumber).first())
    }
}
