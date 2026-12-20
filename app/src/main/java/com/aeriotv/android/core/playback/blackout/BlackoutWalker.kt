package com.aeriotv.android.core.playback.blackout

/** One playable feed of a channel (a Dispatcharr stream). */
data class BlackoutFeed(
    val id: Int,
    val name: String,
    /** stream_hash: /proxy/ts/stream/<hash> plays this feed alone. */
    val hash: String,
)

/** A few frames of one feed, and a way to read the words off its picture. */
class FrameSample(
    val frames: List<LumaFrame>,
    /** Reads the notice text off the picture. Slow, so only called when the
     *  frames are still. Null result = nothing readable (or no reader). */
    val readText: suspend () -> String?,
)

/** What the walk found. */
sealed interface BlackoutWalkResult {
    /** [feed] is playing real picture; the walk stopped on it. */
    data class Found(val feed: BlackoutFeed, val skipped: List<BlackoutFeed>) : BlackoutWalkResult

    /** Every feed was blacked out (or would not play). */
    data class AllBlackedOut(val skipped: List<BlackoutFeed>) : BlackoutWalkResult

    /** The picture could not be read (no surface, capture refused). */
    data class NotCheckable(val reason: String) : BlackoutWalkResult

    /** A motion-only walk ([BlackoutWalker.walk] requireMotion) found no feed
     *  with a moving picture. Nothing was marked: the start feed may be fine. */
    data class NoneMoving(val tried: List<BlackoutFeed>) : BlackoutWalkResult
}

/** What the walk needs from the player; the app implements it, tests fake it. */
interface BlackoutWalkPorts {
    /** Frames of whatever is playing now, or null when the picture can't be read. */
    suspend fun sample(): FrameSample?

    /** Switch playback to [feed] and wait for its picture; false when it will not start. */
    suspend fun play(feed: BlackoutFeed): Boolean

    /** Progress for the viewer: checking [position] of [total]. */
    fun progress(position: Int, total: Int, feed: BlackoutFeed)
}

/**
 * Walks a channel's other feeds until one shows real picture.
 *
 * The caller already knows the playing feed is a blackout (the viewer pressed the
 * button, or the automatic check saw it) and hands over [reference], a frame of
 * that screen. Each candidate is switched to, sampled, and judged by
 * [BlackoutJudge]; a blackout is marked in the [tracker] and the walk moves on.
 *
 * With requireMotion the caller is NOT sure: the picture is frozen but nothing on
 * it says "blackout" (the words could not be read, or it is blank). Then only a
 * feed whose picture moves counts as found, a still candidate is passed over
 * without a mark, and the start feed is not marked either.
 */
class BlackoutWalker(
    private val tracker: BlackoutFeedTracker,
    private val ports: BlackoutWalkPorts,
) {
    suspend fun walk(
        channelId: String,
        feeds: List<BlackoutFeed>,
        currentFeedId: Int?,
        reference: LumaFrame?,
        requireMotion: Boolean = false,
    ): BlackoutWalkResult {
        if (feeds.size < 2) return BlackoutWalkResult.NotCheckable("only one feed")
        val startIndex = feeds.indexOfFirst { it.id == currentFeedId }.takeIf { it >= 0 } ?: 0
        fun markStart() {
            if (!requireMotion) feeds.getOrNull(startIndex)?.let { tracker.markBlackedOut(channelId, it.id) }
        }
        markStart()

        // Start after the playing feed and wrap, so a channel whose second feed
        // is good is reached in one step.
        val order = (1 until feeds.size).map { feeds[(startIndex + it) % feeds.size] }
        var candidates = order.filterNot { tracker.isBlackedOut(channelId, it.id) }
        if (candidates.isEmpty()) {
            // Everything was marked on an earlier press. Marks expire, but a
            // press should always look again rather than answer from memory.
            tracker.reset(channelId)
            markStart()
            candidates = order
        }

        val skipped = mutableListOf<BlackoutFeed>()
        feeds.getOrNull(startIndex)?.let { skipped += it }
        val tried = mutableListOf<BlackoutFeed>()
        for ((i, feed) in candidates.withIndex()) {
            tried += feed
            ports.progress(i + 1, candidates.size, feed)
            if (!ports.play(feed)) {
                tracker.markBlackedOut(channelId, feed.id)
                skipped += feed
                continue
            }
            val sample = ports.sample()
                ?: return BlackoutWalkResult.NotCheckable("could not read the picture")
            val text = if (BlackoutJudge.isNearlyStill(sample.frames)) sample.readText() else null
            when (BlackoutJudge.judge(sample.frames, text, reference)) {
                is FrameVerdict.Blackout -> {
                    tracker.markBlackedOut(channelId, feed.id)
                    skipped += feed
                }
                FrameVerdict.Unreadable -> {
                    return BlackoutWalkResult.NotCheckable("could not read the picture")
                }
                FrameVerdict.StillUnknown -> {
                    // A still picture with no notice (a pre-game card) is real
                    // programming once the start was a known blackout; when the
                    // start was only frozen, it proves nothing either way.
                    if (requireMotion) continue
                    tracker.markGood(channelId, feed.id)
                    return BlackoutWalkResult.Found(feed, skipped)
                }
                FrameVerdict.Live -> {
                    tracker.markGood(channelId, feed.id)
                    return BlackoutWalkResult.Found(feed, skipped)
                }
            }
        }
        return if (requireMotion) BlackoutWalkResult.NoneMoving(tried) else BlackoutWalkResult.AllBlackedOut(skipped)
    }
}

/** Builds the direct-play URL for one feed from the channel's own proxy URL. */
object BlackoutFeedUrl {
    private const val MARKER = "/proxy/ts/stream/"

    /**
     * Replaces the channel uuid in [channelUrl] with [hash], keeping the server
     * address, port and any query string (so a LAN/WAN-failed-over base is
     * followed). Null when [channelUrl] is not a Dispatcharr proxy stream URL.
     */
    fun forHash(channelUrl: String, hash: String): String? {
        val start = channelUrl.indexOf(MARKER)
        if (start < 0 || hash.isBlank()) return null
        val idStart = start + MARKER.length
        var idEnd = idStart
        while (idEnd < channelUrl.length && channelUrl[idEnd] != '/' && channelUrl[idEnd] != '?' &&
            channelUrl[idEnd] != '#'
        ) idEnd++
        if (idEnd == idStart) return null
        return channelUrl.substring(0, idStart) + hash + channelUrl.substring(idEnd)
    }
}
