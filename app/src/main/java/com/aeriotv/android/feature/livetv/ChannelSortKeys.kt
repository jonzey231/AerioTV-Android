package com.aeriotv.android.feature.livetv

import com.aeriotv.android.core.data.M3UChannel
import java.lang.ref.WeakReference

/**
 * The lowercased name and parsed number of each channel, by position in the list. They cost more
 * than the sort that uses them, and a launch sorts the same list several times as settings load.
 * Kept for the last list only, compared by reference.
 */
internal class ChannelSortKeys private constructor(channels: List<M3UChannel>) {
    val names: Array<String>
    val numbers: DoubleArray
    private val source = WeakReference(channels)

    init {
        val list = channels.toTypedArray()
        names = Array(list.size) { list[it].name.lowercase() }
        numbers = DoubleArray(list.size) { list[it].channelNumber?.toDoubleOrNull() ?: Double.MAX_VALUE }
    }

    companion object {
        @Volatile
        private var last: ChannelSortKeys? = null

        fun of(channels: List<M3UChannel>): ChannelSortKeys =
            last?.takeIf { it.source.get() === channels } ?: ChannelSortKeys(channels).also { last = it }
    }
}
