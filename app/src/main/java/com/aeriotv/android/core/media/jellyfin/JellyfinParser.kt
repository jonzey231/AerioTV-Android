package com.aeriotv.android.core.media.jellyfin

import com.aeriotv.android.core.media.server.MediaBrowserParser

/**
 * Reads Jellyfin answers (see the fixtures' README for the servers they were recorded from): the
 * ones it shares with Emby, Quick Connect and intro segments. Never throws; null is a body it
 * cannot read.
 */
object JellyfinParser : MediaBrowserParser("Jellyfin") {
    /** A new Quick Connect code (`POST /QuickConnect/Initiate`). */
    fun code(body: String): JellyfinCode? {
        val o = root(body) ?: return null
        return JellyfinCode(o.str("Code") ?: return null, o.str("Secret") ?: return null)
    }

    /** Whether a code has been approved (`GET /QuickConnect/Connect`). */
    fun approved(body: String): Boolean = root(body)?.flag("Authenticated") == true

    /** Whether the server offers Quick Connect (`GET /QuickConnect/Enabled`): a bare `true` or `false`. */
    fun enabled(body: String): Boolean? = body.trim().toBooleanStrictOrNull()

    /** Start and end of the first intro in milliseconds (`GET /MediaSegments/{id}`). */
    fun introSegment(body: String): Pair<Long, Long>? {
        val intro = root(body)?.objects("Items")?.firstOrNull { it.str("Type") == "Intro" } ?: return null
        val from = intro.long("StartTicks") ?: return null
        val to = intro.long("EndTicks") ?: return null
        return (from / TICKS_PER_MS to to / TICKS_PER_MS).takeIf { to > from }
    }
}
