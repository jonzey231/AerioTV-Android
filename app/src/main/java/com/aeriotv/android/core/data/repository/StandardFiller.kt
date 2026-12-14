package com.aeriotv.android.core.data.repository

import com.aeriotv.android.core.data.db.dao.SnapshotNameRow

/**
 * Dispatcharr's guide grid invents six 4 hour blocks a day, titled with the
 * channel name, for every channel with no guide assigned (apps/epg/api_grid.py,
 * ids "dummy-standard-..."). The guide already draws the channel name for a
 * channel with no programmes, so storing them only grows the cache: about
 * 800,000 of 1.13 million rows on a 7,891 channel lineup (2026-12-14).
 * The user's own dummy EPG sources ("dummy-custom-...") are real guide data.
 */
internal fun isStandardFiller(id: String?): Boolean = id?.startsWith("dummy-standard-") == true

internal const val STANDARD_FILLER_LENGTH_MS = 4L * 60L * 60L * 1000L

/**
 * The (stored key, title) pairs whose stored filler can be removed. Rows are
 * stored under the channel's guide key, its tvg-id or its uuid, depending on
 * which path saved them. Only Dispatcharr channels have such rows.
 */
internal fun fillerTargets(channels: List<SnapshotNameRow>): List<Pair<String, String>> =
    channels.filter { it.channelId.startsWith("disp:") && it.name.isNotBlank() }
        .flatMap { row ->
            listOf(row.channelId, row.channelId.removePrefix("disp:"), row.tvgID)
                .filter { it.isNotBlank() }
                .map { it to row.name }
        }
        .distinct()
