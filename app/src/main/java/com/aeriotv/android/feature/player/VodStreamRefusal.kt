package com.aeriotv.android.feature.player

import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import com.aeriotv.android.core.network.RateLimitReason
import com.aeriotv.android.core.network.rateLimitedMessage
import com.aeriotv.android.core.network.serverBusyCountdown
import com.aeriotv.android.core.playback.DispatcharrConnectionLimit
import com.aeriotv.android.core.playback.FailureNoun
import com.aeriotv.android.core.playback.PlaybackFailureCopy
import com.aeriotv.android.core.playback.StreamGate

/**
 * On demand, recordings, and catch-up on the touch player: what a stream 429
 * means for its error card (shared spec 2026-11-10). Kept out of
 * VODPlayerScreen, which sits at the ART verifier's register limit; there is
 * one on-demand player at a time, so this is a single state.
 *
 *  - Rate-limited (API key lockout, or the gate paused after a 429): the card
 *    counts the pause down in the shared 429 wording and retries once when it
 *    ends; after [StreamGate.MAX_AUTO_RETRIES] it shows the give-up line and
 *    waits for Retry. Never the 5 s / 10 s / 20 s / 30 s ladder.
 *  - Stream limit (or every provider profile full): the line, no auto retry.
 */
@OptIn(UnstableApi::class)
internal object VodStreamRefusal {
    @Volatile private var reason: RateLimitReason? = null
    @Volatile private var waitSeconds = 0L
    @Volatile private var retries = 0
    @Volatile private var final = false
    @Volatile private var limited = false
    /** The last stream open was refused because its API key is held as rejected (not a held Child's address). */
    @Volatile private var keyHeld = false

    /** The card line for [error], or null when it is neither refusal (the usual card). */
    fun onError(error: Throwable?, url: String?): String? {
        // The stream's key was refused and held (StreamAuth): the usual card,
        // and no automatic retry (each would be another counted failed-key
        // open). The "Sign-in not accepted" prompt shows.
        com.aeriotv.android.core.playback.StreamAuth.find(error)?.let { held ->
            reason = null
            limited = true
            keyHeld = held !is com.aeriotv.android.core.playback.StreamRouteHeldException
            // A held Child's address (item 15): the line the lists show.
            return if (held is com.aeriotv.android.core.playback.StreamRouteHeldException) com.aeriotv.android.feature.settings.DISPATCHARR_UNREACHABLE else null
        }
        keyHeld = false
        StreamGate.find(error)?.let { rl ->
            limited = false
            reason = rl.reason
            waitSeconds = StreamGate.waitSeconds(url, rl)
            final = retries >= StreamGate.MAX_AUTO_RETRIES
            return if (final) rateLimitedMessage(waitSeconds, rl.reason) else serverBusyCountdown(waitSeconds, rl.reason)
        }
        DispatcharrConnectionLimit.parse(error)?.let { notice ->
            reason = null
            limited = true
            return notice.message
        }
        reason = null
        limited = false
        return null
    }

    /**
     * Catch-up on a phone or tablet stops at once with the live player's
     * "API key no longer valid" notice when its API key is held as rejected
     * (Apple stops a catch-up with that alert): the stream open was refused
     * with the held key, or the key the stream signs in with ([headers]) is
     * held, which also stops a session re-mint before it is sent. Android
     * TV keeps its card.
     */
    fun catchupKeyNotice(isCatchup: Boolean, isTv: Boolean, headers: Map<String, String>): Boolean =
        isCatchup && !isTv && (keyHeld || heldKeyIn(headers))

    /** Whether the API key in [headers] is held as rejected. Pure apart from the gate's state. */
    internal fun heldKeyIn(headers: Map<String, String>): Boolean {
        val key = headers.entries.firstOrNull { it.key.equals("X-API-Key", ignoreCase = true) }?.value
        return !key.isNullOrBlank() && com.aeriotv.android.core.network.DispatcharrRequestGate.isKeyRejected(key)
    }

    /** No automatic retry for this card (stream limit, or the rate-limit budget is spent). */
    val noAutoRetry: Boolean get() = limited || (reason != null && final)

    /** Seconds to count down before the one retry, or null for the usual ladder. */
    fun countdownSeconds(): Long? = if (reason != null && !final) waitSeconds else null

    /** The card line for [secondsLeft] of the countdown. */
    fun countdownText(secondsLeft: Long): String = serverBusyCountdown(secondsLeft, reason ?: RateLimitReason.Other)

    /** The countdown ended: one retry spent. */
    fun noteRetry() {
        retries++
    }

    /** The stream played (or the player closed): a fresh budget next time. */
    fun reset() {
        reason = null
        waitSeconds = 0L
        retries = 0
        final = false
        limited = false
        keyHeld = false
    }

    /**
     * The Playback Problem card line for any other failure: the plain
     * [PlaybackFailureCopy] sentence ("channel" for catch-up, "title" for
     * movies, episodes, and recordings) and its action. Never the raw player
     * error, which can carry the server's address; the raw detail is logged
     * here with its category.
     */
    fun failureText(error: androidx.media3.common.PlaybackException, isCatchup: Boolean, context: android.content.Context): String {
        val httpStatus = com.aeriotv.android.core.playback.Dispatcharr503.findInvalidResponseCode(error)?.responseCode
        val category = PlaybackFailureCopy.classify(
            errorCode = error.errorCode,
            cause = error,
            httpStatus = httpStatus,
            serverReason = null,
            noData = false,
            online = com.aeriotv.android.core.playback.AerioExoPlayerHolder.deviceOnline(context),
        )
        android.util.Log.w(
            "VODPlayerScreen",
            "[FAILURE] ${error.errorCodeName}: " +
                "${com.aeriotv.android.core.debug.LogSanitizer.maskNetworkText(error.cause?.message)} " +
                "category=$category http=${httpStatus ?: "-"}",
        )
        return PlaybackFailureCopy.text(
            category,
            if (isCatchup) FailureNoun.CHANNEL else FailureNoun.TITLE,
            httpStatus,
            hasRetryControl = true,
        )
    }

    /** A manual Retry from the card earns the budget again. */
    fun manualRetry() {
        retries = 0
        final = false
    }
}
