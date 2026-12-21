package com.aeriotv.android.feature.livetv

import com.aeriotv.android.core.data.M3UChannel
import com.aeriotv.android.feature.playlist.PlaylistViewModel
import com.aeriotv.android.feature.playlist.SortMode
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * All Channels follows the chosen channel sort whatever the group order is.
 * A Manual or A-Z group order used to cluster All by group, which moved a
 * whole group (channel 103 with it) away from its numbers (2026-12-21).
 */
class AllChannelsOrderTest {
    private fun ch(num: String, group: String) = M3UChannel(
        id = "id-$num", name = "Ch $num", url = "http://x/$num", channelNumber = num, groupTitle = group,
    )

    private val news = ch("10", "News")
    private val sports = ch("103", "Sports")
    private val kids = ch("200", "Kids")
    private val channels = listOf(kids, sports, news)

    private fun all(mode: GroupSortMode, groups: List<String>) = computeDisplayChannels(
        channels, PlaylistViewModel.ALL_GROUPS, "", SortMode.ByNumber,
        groups, mode, emptySet(), emptySet(), emptyList(),
    )

    @Test fun manualGroupOrderKeepsNumberOrder() {
        // Sports saved last in the manual order.
        val r = all(GroupSortMode.Manual, listOf(PlaylistViewModel.ALL_GROUPS, "Kids", "News", "Sports"))
        assertEquals(listOf(news, sports, kids), r)
    }

    @Test fun alphabeticalGroupOrderKeepsNumberOrder() {
        val r = all(GroupSortMode.Alphabetical, listOf(PlaylistViewModel.ALL_GROUPS, "Kids", "News", "Sports"))
        assertEquals(listOf(news, sports, kids), r)
    }

    @Test fun hiddenGroupStillLeavesAll() {
        val r = computeDisplayChannels(
            channels, PlaylistViewModel.ALL_GROUPS, "", SortMode.ByNumber,
            listOf("Kids", "News", "Sports"), GroupSortMode.Manual, setOf("Sports"), emptySet(), emptyList(),
        )
        assertEquals(listOf(news, kids), r)
    }
}
