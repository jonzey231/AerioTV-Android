package com.aeriotv.android.core.media.state

import com.aeriotv.android.core.data.db.entity.WatchProgressEntity
import kotlin.math.abs
import kotlin.math.max

/** What to tell the media server about one playback, and which position to resume from. */
object WatchRules {
    private const val WATCHED = 0.9
    private const val LENGTH_TOLERANCE = 0.05
    private const val LENGTH_SLACK_MS = 120_000L

    fun isWatched(positionMs: Long, durationMs: Long): Boolean =
        durationMs > 0 && positionMs >= durationMs * WATCHED

    /**
     * Whether a position in one copy means the same moment in the other. A different cut or a
     * longer intro would resume in the wrong place. An unknown length counts as different.
     */
    fun sameLength(playingMs: Long, serverMs: Long): Boolean =
        playingMs > 0 && serverMs > 0 &&
            abs(playingMs - serverMs) <= max(LENGTH_SLACK_MS, (serverMs * LENGTH_TOLERANCE).toLong())

    /**
     * The server's position when it is the newer of the two, else null to keep this device's.
     * [serverSeenSec] is in seconds, as the server sends it; [localUpdatedMs] in milliseconds.
     */
    fun serverResume(serverOffsetMs: Long, serverSeenSec: Long, localUpdatedMs: Long): Long? =
        serverOffsetMs.takeIf { it > 0 && serverSeenSec * 1000 > localUpdatedMs }

    /** Whether a server title should resume from its playlist copy's row [local], which is newer than what the server has. */
    fun resumesFromPlaylist(local: WatchProgressEntity, serverDurationMs: Long, serverSeenSec: Long): Boolean =
        !local.isFinished && local.positionMs > 0 && local.updatedAt > serverSeenSec * 1000 &&
            sameLength(local.durationMs, serverDurationMs)
}
