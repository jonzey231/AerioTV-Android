package com.aeriotv.android.core.media

import com.aeriotv.android.core.media.server.ServerItem
import com.aeriotv.android.core.media.server.ServerItemType

/** Turns what the server added lately into one entry per movie or show. */
object RecentArrivals {
    private const val WINDOW_SEC = 30L * 24 * 60 * 60

    /** [item] stands for the movie, or for the newest added episode of a show. */
    data class Arrival(val ratingKey: String, val item: ServerItem, val label: String)

    /** Newest first. A show says "New Season" when a later season's first episode arrived. */
    fun of(items: List<ServerItem>, nowSec: Long, max: Int): List<Arrival> =
        items.filter { it.addedAt > nowSec - WINDOW_SEC }
            .sortedByDescending { it.addedAt }
            .groupBy { if (it.type == ServerItemType.EPISODE) it.showKey else it.ratingKey }
            .mapNotNull { (key, group) ->
                if (key == null) return@mapNotNull null
                val label = when {
                    group.first().type != ServerItemType.EPISODE -> "New"
                    group.any { it.episode == 1 && (it.season ?: 0) > 1 } -> "New Season"
                    group.any { it.episode == 1 && it.season == 1 } -> "New"
                    else -> "New Episodes"
                }
                Arrival(key, group.first(), label)
            }
            .take(max)
}
