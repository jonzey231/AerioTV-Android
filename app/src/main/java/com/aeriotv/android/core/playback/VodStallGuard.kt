package com.aeriotv.android.core.playback

import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy
import java.net.SocketTimeoutException
import java.util.concurrent.TimeUnit
import okhttp3.Call
import okhttp3.Interceptor
import okhttp3.Response

/**
 * Gets a movie or episode past a connection that goes silent while the buffer
 * still has video in it. One instance per player.
 *
 * Seen 2026-12-20: the server stopped sending mid-file with the socket open.
 * The shared 30 s read timeout is longer than the buffer often was, and the
 * reopen then waited up to 30 s more, so the picture froze until the user
 * skipped.
 *
 * Once this player has received a response, silence ends a connection after
 * [quickMs], and so does a reopen that is not answered. From the third failure
 * in a row the wait returns to [patientMs], so a slow server still gets its
 * chance. The first open always waits [patientMs].
 *
 * [quickMs] must stay above Dispatcharr's own recovery: its VOD proxy gives
 * the provider 10 s of silence, then reopens at the same byte without the
 * client noticing. Hanging up at 10 s would cut off a server about to recover.
 */
@UnstableApi
class VodStallGuard(
    private val quickMs: Int = QUICK_TIMEOUT_MS,
    private val patientMs: Int = PlaybackHttp.DEFAULT_TIMEOUT_MS,
) {
    @Volatile private var answered = false
    @Volatile private var failures = 0
    @Volatile private var lastWasSilence = false
    @Volatile private var load: Call? = null

    /** The part of the file that keeps failing, if there is one. */
    val deadSpot = VodDeadSpot { System.nanoTime() / 1_000_000 }

    /** Under the player's HTTP source: a new server session for a dead spot. */
    val sessions = VodSessionRenewal(deadSpot)

    internal fun timeoutMs(): Int =
        if (answered && failures < PATIENT_FROM_FAILURE) quickMs else patientMs

    /** Media3 counts [errorCount] from the last load that made progress. */
    internal fun onLoadError(error: Throwable?, errorCount: Int) {
        failures = errorCount
        lastWasSilence = isSilence(error)
    }

    /** Shorter waits use retries up sooner, so silence gets more of them and
     *  the error card comes no earlier than it did with 30 s waits. */
    internal fun retryCount(base: Int): Int =
        if (answered && lastWasSilence) maxOf(base, SILENCE_RETRIES) else base

    /**
     * Runs [seek], then ends the request that was open before it. Media3 opens
     * nothing at the new place until the old request returns, and a silent one
     * returns only at its timeout. Seeking first makes Media3 treat the ended
     * request as one it canceled, not as another failure.
     */
    internal fun leaveLoad(seek: () -> Unit) {
        val old = load
        seek()
        old?.cancel()
    }

    val interceptor = Interceptor { chain ->
        load = chain.call()
        val waitMs = timeoutMs()
        val response: Response = chain
            .withReadTimeout(waitMs, TimeUnit.MILLISECONDS)
            .proceed(chain.request())
        failures = 0
        // The body of a first open is no longer an open: it may go quick.
        if (!answered) {
            answered = true
            response.body?.source()?.timeout()?.timeout(quickMs.toLong(), TimeUnit.MILLISECONDS)
        }
        response
    }

    val loadErrorPolicy: LoadErrorHandlingPolicy = object : DefaultLoadErrorHandlingPolicy() {
        override fun getRetryDelayMsFor(loadErrorInfo: LoadErrorHandlingPolicy.LoadErrorInfo): Long {
            onLoadError(loadErrorInfo.exception, loadErrorInfo.errorCount)
            return super.getRetryDelayMsFor(loadErrorInfo)
        }

        override fun getMinimumLoadableRetryCount(dataType: Int): Int =
            retryCount(super.getMinimumLoadableRetryCount(dataType))
    }

    companion object {
        const val QUICK_TIMEOUT_MS = 15_000
        private const val PATIENT_FROM_FAILURE = 3
        /** 3 waits of 15 s and 3 of 30 s, against 4 of 30 s before. */
        internal const val SILENCE_RETRIES = 5

        /** Keep the reserve full. Letting it drain to 15 s before refilling
         *  left less video than one timeout. */
        const val MIN_BUFFER_MS = 50_000

        internal fun isSilence(error: Throwable?): Boolean =
            generateSequence(error) { it.cause }.take(8).any { it is SocketTimeoutException }

        /** Movies and episodes only; recordings and catch-up keep the shared waits. */
        fun forTitle(isDvr: Boolean, isCatchup: Boolean): VodStallGuard? =
            if (isDvr || isCatchup) null else VodStallGuard()
    }
}
