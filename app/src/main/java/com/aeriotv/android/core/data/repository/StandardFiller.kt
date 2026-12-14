package com.aeriotv.android.core.data.repository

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
 * The (guide key, title) pairs whose stored filler can be removed, from each
 * channel's key and name. Only Dispatcharr keys: other sources have no such rows.
 */
internal fun fillerTargets(channels: List<Pair<String, String>>): List<Pair<String, String>> =
    channels.filter { (key, name) -> key.startsWith("disp:") && name.isNotBlank() }.distinct()
