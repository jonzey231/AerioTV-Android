package com.aeriotv.android.core.playback

import com.aeriotv.android.core.debug.LogSanitizer
import com.aeriotv.android.core.network.DispatcharrError

/**
 * A failure BEFORE a player exists: resolving a movie's or an episode's
 * playback session, or a catch-up session. It reads exactly like a failure
 * after playback started ([PlaybackFailureCopy]), never the exception text,
 * which names the server ("Unable to resolve host ..."). Pure logic, so the
 * JVM unit tests exercise it directly.
 */
object PrePlayFailure {

    /** The category for [error]; [online] as [PlaybackFailureCopy.classify]. */
    fun category(error: Throwable, online: Boolean?): FailureCategory {
        val status = when (error) {
            is DispatcharrError.Unauthorized, is DispatcharrError.InvalidCredentials -> 401
            is DispatcharrError.Forbidden -> 403
            is DispatcharrError.NotFound -> 404
            else -> null
        }
        return PlaybackFailureCopy.classify(
            errorCode = null,
            cause = error,
            httpStatus = status,
            serverReason = null,
            noData = false,
            online = online,
        )
    }

    /**
     * The Playback Problem card line: the category sentence and its action. A
     * Dispatcharr rate limit keeps the app's own rate-limit sentence (it names
     * the wait, never the server).
     */
    fun text(error: Throwable, noun: FailureNoun, online: Boolean?): String {
        if (error is DispatcharrError.RateLimited || error is DispatcharrError.LoginThrottled) {
            error.message?.takeIf { it.isNotBlank() }?.let { return it }
        }
        return PlaybackFailureCopy.text(category(error, online), noun, hasRetryControl = true)
    }

    /** The on-demand card's auto-retry ladder: 5 s, 10 s, 20 s, then 30 s for
     *  every later attempt (the same ladder as the in-player card). */
    fun retrySeconds(attempt: Int): Int = minOf(30, 5 shl minOf(attempt.coerceAtLeast(0), 3))

    /** Seconds before the next automatic attempt: the ladder, or the server's
     *  rate-limit wait when that is longer. */
    fun countdownSeconds(error: Throwable?, attempt: Int): Int {
        val wait = when (error) {
            is DispatcharrError.RateLimited -> error.retryAfterSeconds
            is DispatcharrError.LoginThrottled -> error.retryAfterSeconds
            else -> 0L
        }
        return maxOf(retrySeconds(attempt).toLong(), wait.coerceAtMost(600L)).toInt()
    }

    /**
     * The card's next automatic attempt for the state it was COMPOSED with:
     * null while a resolve is in flight (the card shows "Reconnecting…"),
     * otherwise a positive countdown. Every settled failure schedules one, so
     * the ladder never ends (5, 10, 20, then 30 s for good).
     */
    fun autoRetrySeconds(resolving: Boolean, error: Throwable?, attempt: Int): Int? =
        if (resolving) null else countdownSeconds(error, attempt)

    /** The `[FAILURE]` log line: the raw detail with the server's address
     *  masked (the exportable file masks it again). */
    fun logLine(what: String, error: Throwable, category: FailureCategory): String =
        "[FAILURE] pre-play $what ${error.javaClass.simpleName}: " +
            "${LogSanitizer.maskNetworkText(error.message)} category=$category"
}
