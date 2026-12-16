package com.aeriotv.android.core.playback.blackout

/**
 * Which feed of a channel the blackout check has pinned the player to.
 *
 * While pinned, the player is playing /proxy/ts/stream/<stream_hash> directly, a
 * session of its own that is NOT the channel's shared session. Two things that
 * watch the channel's session must stand down so they do not undo the pin:
 * the failover walk (it would change_stream the channel under everyone else) and
 * the status follower (it would read the channel session's different upstream as
 * an external switch, or its absence as a dead session, and pull playback back).
 */
object BlackoutPin {
    @Volatile var channelId: String? = null
        private set

    @Volatile var feedId: Int? = null
        private set

    fun pin(channelId: String, feedId: Int) {
        this.channelId = channelId
        this.feedId = feedId
    }

    fun clear() {
        channelId = null
        feedId = null
    }

    /** True while [channelId] is the pinned channel. */
    fun isPinned(channelId: String?): Boolean = channelId != null && this.channelId == channelId

    /** The pinned feed for [channelId], or null when it is not pinned. */
    fun feedFor(channelId: String?): Int? = if (isPinned(channelId)) feedId else null
}
