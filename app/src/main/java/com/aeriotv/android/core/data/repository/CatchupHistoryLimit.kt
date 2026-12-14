package com.aeriotv.android.core.data.repository

/**
 * A channel's catch-up days after the user's Catch-up History choice. The
 * choice can only shorten what the server offers; [limitDays] 0 means All.
 * A channel without catch-up (0) stays at 0, so it keeps its usual 24 hours.
 */
internal fun cappedCatchupDays(channelDays: Int, limitDays: Int): Int =
    if (limitDays > 0) minOf(channelDays, limitDays) else channelDays
