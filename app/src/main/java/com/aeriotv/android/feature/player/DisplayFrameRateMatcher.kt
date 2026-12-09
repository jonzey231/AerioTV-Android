package com.aeriotv.android.feature.player

import android.os.Build
import android.util.Log
import android.view.Surface
import android.view.SurfaceView
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.video.VideoFrameMetadataListener
import kotlin.math.abs

/**
 * tvOS-style content frame-rate matching for live TV (the UHD "super stuttery"
 * fix).
 *
 * Dispatcharr's MPEG-TS feed for UK UHD channels (e.g. Sky Sports Main Event
 * UHD) runs at 50fps but does NOT signal its frame rate in the container
 * (Format.frameRate == -1). With nothing to match, the panel stays pinned at
 * 60Hz and 50-on-60 pulldown produces constant judder.
 *
 * We measure the real frame rate from rendered-frame presentation timestamps
 * and request a matching display refresh rate via [Surface.setFrameRate] with
 * [Surface.CHANGE_FRAME_RATE_ALWAYS].
 *
 * ALWAYS here does NOT mean "force a mode switch": the framework arbitrates
 * against the USER'S system setting (Display & Sound -> Match content frame
 * rate). Seamless-only users get exactly the old behavior (seamless when the
 * panel can, no-op when it can't); users who chose "Always" get the real
 * non-seamless 60->50 switch they explicitly opted into - the short black
 * resync other players do. The previous ONLY_IF_SEAMLESS request capped
 * everyone at seamless and made the OS-level "Always" opt-in dead weight:
 * 60->50 is a different mode group on virtually every panel, so European
 * 50fps streams never matched (field report alturismo 2026-07-18, Google TV
 * Streamer + Shield, system setting Always, TV pinned at 60Hz).
 *
 * Why this and NOT the old preferredDisplayModeId pin (GOTCHA 23): the pin
 * forced a raw HDMI re-handshake that destroyed the persistent SurfaceView
 * mid-stream with no rebind -> dead surface, black picture, audio continuing.
 * A setFrameRate-driven switch is framework-managed: the system coordinates
 * the mode change and the SurfaceView receives normal destroyed/created
 * callbacks, which PlayerView handles by rebinding the video surface.
 *
 * Lifetime: attached once by [PersistentExoWindow] to the activity-lifetime
 * PlayerView's SurfaceView. The listener only does work while frames are
 * actually being rendered, so it is inert when nothing is playing.
 */
@OptIn(UnstableApi::class)
object DisplayFrameRateMatcher {
    private const val TAG = "AerioFpsMatch"

    /*
     * Hysteresis (jonzey231/AerioTV-Android#168). A stream that declares no
     * frame rate is measured from rendered timestamps, and that measurement
     * can wander between classes (25 / 30 content doubled to 50 / 60, a
     * stall or a burst skewing the window). Every class change used to cast
     * a new vote at once, so the display switched modes over and over.
     *
     * After the first vote of a tune, a different class is voted only when
     * it has been seen for [STABLE_CLASS_MS] with no other class in between,
     * and at most once per [MIN_CHANGE_INTERVAL_MS]. The first vote of a
     * tune (attach, a new media item, a timestamp jump, or the setting
     * turning the vote on) stays immediate so normal matching is not
     * delayed. The app's own mode pick (MainActivity, Always) runs from the
     * same decision, so it inherits the same rule.
     */
    /** How long a new rate class must be seen, uninterrupted, before it is
     *  voted. About 3 s: longer than a stall or burst skews the 60-frame
     *  window, short enough that a real cadence change follows soon. */
    private const val STABLE_CLASS_MS = 3_000L

    /** At most one change per this interval after the first vote of a
     *  tune: each change is an HDMI mode switch (a blink on most panels). */
    private const val MIN_CHANGE_INTERVAL_MS = 10_000L

    /** Targets this close are one class (59.94 vs 60, 23.976 vs 24): the
     *  same tolerance the matcher always used before re-requesting. */
    private const val SAME_CLASS_FPS = 1.0f

    /** While a change is held, repeat the "held" log at most this often. */
    private const val HELD_LOG_INTERVAL_MS = 1_000L

    /** Latest requested rate class (50 / 59.94 / 60), 0 until measured. */
    @Volatile var lastRequestedRate: Float = 0f
        private set

    /**
     * The MEASURED content frame rate (the raw median, NOT the doubled request
     * class), 0 when nothing has been measured for the current stream. Live
     * MPEG-TS very often carries no frameRate in the container
     * (Format.frameRate == -1), so this is the fallback the Stream Info panel
     * and the chrome's format badge use rather than printing nothing (Logan
     * 2026-09-11). Cleared on a stream discontinuity / channel flip, so a new
     * channel never shows the previous one's rate.
     */
    val contentFps = kotlinx.coroutines.flow.MutableStateFlow(0f)

    /** The handle the most recent [attach] returned. A surface-epoch swap
     *  builds the NEW view (and attaches) before the OLD view's onRelease
     *  runs; the old release must not detach / re-register over the newer
     *  attachment on the same player (Logan 2026-10-04: that left the phone
     *  and tablet badge at "720p" with no fps for the whole session). */
    @Volatile var latestHandle: Any? = null
        private set

    /** The player [contentFps] belongs to, so another player (VOD, a
     *  Multiview tile) never borrows the main player's rate. */
    @Volatile var attachedPlayer: ExoPlayer? = null
        private set

    /** Fired (on the metadata thread) whenever the requested rate class
     *  changes. MainActivity uses it to pick a display MODE at that rate when
     *  the seamless request cannot be honoured (2160p50 on a 60 Hz mode). */
    @Volatile var onRateRequested: ((Float) -> Unit)? = null

    /** Fired on the main thread when the VOD player's attachment is torn
     *  down, so MainActivity can drop a mode pin the VOD title requested
     *  when no live playback needs it. */
    @Volatile var onVodDetached: (() -> Unit)? = null

    /** Speed mirrors per attachment handle, so [detach] can remove the
     *  Player.Listener that feeds each one. */
    private val speedListeners =
        java.util.Collections.synchronizedMap(java.util.WeakHashMap<Any, Player.Listener>())

    /**
     * Whether the vote runs: Settings > Player > Match Frame Rate is Follow
     * System Setting or Always (MatchFrameRateMode.votes); MainActivity sets
     * it from the preference. While false (Off) no attachment calls
     * Surface.setFrameRate, so the app casts no refresh-rate vote at all
     * (jonzey231/AerioTV-Android#168). Measuring keeps running for the format
     * badge and Stream Info. Starts false so nothing votes before the stored
     * value is known; the first value turns it on for the default, and the
     * epoch bump makes that vote immediate.
     */
    @Volatile var userMatchEnabled: Boolean = false
        private set

    /** Guards [userMatchEnabled] against a vote in flight on the playback
     *  thread, so turning the setting off can never be followed by a late
     *  vote that outlives the clear. */
    private val voteLock = Any()

    /** Bumped on every setting change; each attachment re-requests its rate
     *  on the next frame after a bump (so turning the setting on votes
     *  without waiting for the rate to change). */
    private val voteEpoch = java.util.concurrent.atomic.AtomicInteger(0)

    /** Surfaces that currently carry a vote from this matcher. */
    private val votedSurfaces: MutableSet<SurfaceView> =
        java.util.Collections.newSetFromMap(java.util.WeakHashMap())

    /** Apply the Match Frame Rate setting. Turning it off clears every vote
     *  this matcher cast; the window's mode pin is MainActivity's to drop. */
    fun setUserMatchEnabled(enabled: Boolean) {
        synchronized(voteLock) {
            if (userMatchEnabled == enabled) return
            userMatchEnabled = enabled
            voteEpoch.incrementAndGet()
            if (!enabled) {
                votedSurfaces.toList().forEach(::clearVote)
                votedSurfaces.clear()
                Log.i(TAG, "[AerioFpsMatch] Match Frame Rate off: votes cleared")
            } else {
                Log.i(TAG, "[AerioFpsMatch] Match Frame Rate votes on (system or always)")
            }
        }
    }

    private fun clearVote(surfaceView: SurfaceView?) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return
        val surface = surfaceView?.holder?.surface
        if (surface != null && surface.isValid) {
            runCatching {
                surface.setFrameRate(
                    0f,
                    Surface.FRAME_RATE_COMPATIBILITY_DEFAULT,
                    Surface.CHANGE_FRAME_RATE_ONLY_IF_SEAMLESS,
                )
            }
        }
    }

    /**
     * Start measuring [player]'s frame rate and request a refresh-rate match on
     * [surfaceView]'s Surface (framework arbitrates via the user's OS Match
     * content frame rate setting). Returns an opaque handle to pass back to
     * [detach]; null on API < S (the 3-arg setFrameRate strategy is API 31+).
     */
    fun attach(
        player: ExoPlayer,
        surfaceView: SurfaceView,
        /** False on phones / tablets: measure [contentFps] only (the format
         *  badge and Stream Info need it) and never request a display rate. */
        matchRate: Boolean = true,
        /** VOD only: also request the 24 film class (23.976 / 24). Live keeps
         *  the 50 / 60 classes only. */
        filmRate: Boolean = false,
    ): Any? {
        // Android#134: measure on every API level. Below S (Shield on
        // Android 11) there is no Surface.setFrameRate, but the measured rate
        // still drives MainActivity's Match Frame Rate mode pick through
        // [onRateRequested].
        val deltasUs = ArrayDeque<Long>()
        var lastPtsUs = -1L
        var lastAppliedFps = 0f
        var lastLoggedClass = Float.NaN
        // Playback speed, mirrored from the application thread by a
        // Player.Listener (reading player.playbackParameters here on the
        // playback thread would trip the wrong-thread check). At a non-1.0
        // speed the renderer drops frames, the measured rate slides (57.62
        // down to 45.63 within 1 s at 1.5x on the Streamer, 2026-10-29), and
        // each slide re-requested setFrameRate: repeated HDMI mode switches,
        // a black flash. Off 1.0x we freeze the last measurement and request
        // nothing; on return to 1.0x the sample window starts fresh.
        val speed = java.util.concurrent.atomic.AtomicReference(
            runCatching { player.playbackParameters.speed }.getOrDefault(1f),
        )
        val resetWindow = java.util.concurrent.atomic.AtomicBoolean(false)
        var paused = false
        var lastDeclared = 0f
        var seenEpoch = voteEpoch.get()
        // Hysteresis state (see STABLE_CLASS_MS). Playback thread only,
        // except the transition flag set from the application thread.
        var tuneOpen = true
        val newMediaItem = java.util.concurrent.atomic.AtomicBoolean(false)
        var lastVoteAt = 0L
        var candidate = 0f
        var candidateSince = 0L
        var lastHeldLogAt = 0L
        fun f2(v: Float) = "%.2f".format(v)
        fun vote(target: Float, fps: Float, source: String, why: String) {
            lastAppliedFps = target
            lastRequestedRate = target
            lastVoteAt = android.os.SystemClock.elapsedRealtime()
            tuneOpen = false
            candidate = 0f
            // MainActivity's mode pin gates itself on the same setting
            // (Always only); it also records the rate for later.
            onRateRequested?.invoke(target)
            synchronized(voteLock) {
                if (!userMatchEnabled) {
                    Log.i(TAG, "[AerioFpsMatch] no vote for ${f2(target)} (measured ${f2(fps)}, source=$source): Match Frame Rate off")
                    return
                }
                Log.i(TAG, "[AerioFpsMatch] vote ${f2(target)} (measured ${f2(fps)}, source=$source, $why)")
                val surface = surfaceView.holder.surface
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                    surface != null && surface.isValid
                ) {
                    runCatching {
                        surface.setFrameRate(
                            target,
                            Surface.FRAME_RATE_COMPATIBILITY_FIXED_SOURCE,
                            Surface.CHANGE_FRAME_RATE_ALWAYS,
                        )
                    }.onSuccess {
                        votedSurfaces.add(surfaceView)
                        Log.i(TAG, "setFrameRate(${f2(target)}) for content ${f2(fps)}fps strategy=ALWAYS")
                    }
                }
            }
        }
        /** One measurement (declared or measured) for this frame. Decides
         *  vote vs hold; see STABLE_CLASS_MS for the rule. */
        fun consider(target: Float, fps: Float, source: String) {
            if (!matchRate) return // phones / tablets: measure only
            val now = android.os.SystemClock.elapsedRealtime()
            val epoch = voteEpoch.get()
            if (epoch != seenEpoch) {
                // The setting changed: vote again at once.
                seenEpoch = epoch
                lastAppliedFps = 0f
                tuneOpen = true
                candidate = 0f
            }
            if (target <= 0f) {
                // No class to request (24 on live, out of range).
                if (candidate > 0f) {
                    Log.i(TAG, "[AerioFpsMatch] measured ${f2(fps)} -> no class: held, candidate ${f2(candidate)} dropped after ${"%.1f".format((now - candidateSince) / 1000f)}s")
                    candidate = 0f
                }
                return
            }
            if (lastAppliedFps > 0f && abs(target - lastAppliedFps) <= SAME_CLASS_FPS) {
                // Snapped class unchanged: never re-vote.
                if (candidate > 0f) {
                    Log.i(TAG, "[AerioFpsMatch] measured ${f2(fps)} -> class ${f2(target)} (current): held, candidate ${f2(candidate)} dropped after ${"%.1f".format((now - candidateSince) / 1000f)}s")
                    candidate = 0f
                }
                tuneOpen = false
                return
            }
            if (tuneOpen) {
                vote(target, fps, source, "first of tune")
                return
            }
            if (candidate <= 0f || abs(target - candidate) > SAME_CLASS_FPS) {
                if (candidate > 0f) {
                    Log.i(TAG, "[AerioFpsMatch] candidate ${f2(candidate)} dropped after ${"%.1f".format((now - candidateSince) / 1000f)}s")
                }
                candidate = target
                candidateSince = now
                lastHeldLogAt = now
                Log.i(TAG, "[AerioFpsMatch] measured ${f2(fps)} -> class ${f2(target)}: held (unstable 0.0s, current ${f2(lastAppliedFps)}, source=$source)")
                return
            }
            val stableMs = now - candidateSince
            if (stableMs < STABLE_CLASS_MS) {
                if (now - lastHeldLogAt >= HELD_LOG_INTERVAL_MS) {
                    lastHeldLogAt = now
                    Log.i(TAG, "[AerioFpsMatch] measured ${f2(fps)} -> class ${f2(target)}: held (unstable ${"%.1f".format(stableMs / 1000f)}s)")
                }
                return
            }
            val sinceVote = now - lastVoteAt
            if (sinceVote < MIN_CHANGE_INTERVAL_MS) {
                if (now - lastHeldLogAt >= HELD_LOG_INTERVAL_MS) {
                    lastHeldLogAt = now
                    Log.i(TAG, "[AerioFpsMatch] measured ${f2(fps)} -> class ${f2(target)}: held (rate limit, ${"%.1f".format(sinceVote / 1000f)}s since last vote)")
                }
                return
            }
            vote(target, fps, source, "stable ${"%.1f".format(stableMs / 1000f)}s")
        }
        /** A new tune (new media item, or a timestamp jump): the next class
         *  is voted at once. A jump within MIN_CHANGE_INTERVAL_MS of the
         *  last vote does not reopen it, so a stream that keeps jumping
         *  cannot bypass the rule. */
        fun openTune(reason: String, force: Boolean) {
            if (!matchRate) return
            val sinceVote = android.os.SystemClock.elapsedRealtime() - lastVoteAt
            candidate = 0f
            if (force || lastVoteAt == 0L || sinceVote >= MIN_CHANGE_INTERVAL_MS) {
                tuneOpen = true
                Log.i(TAG, "[AerioFpsMatch] new tune ($reason)")
            } else {
                Log.i(TAG, "[AerioFpsMatch] $reason ${"%.1f".format(sinceVote / 1000f)}s after last vote: stability rule still applies")
            }
        }
        val listener = VideoFrameMetadataListener { presentationTimeUs, _, format, _ ->
            val sp = speed.get()
            if (sp != 1.0f) {
                if (!paused) {
                    paused = true
                    Log.i(TAG, "[AerioFpsMatch] paused: speed=${"%.2f".format(sp)}")
                }
                lastPtsUs = -1L
                return@VideoFrameMetadataListener
            }
            if (resetWindow.getAndSet(false) || paused) {
                if (paused) Log.i(TAG, "[AerioFpsMatch] resumed")
                paused = false
                deltasUs.clear()
                lastPtsUs = -1L
            }
            if (newMediaItem.getAndSet(false)) openTune("new media item", force = true)
            if (lastPtsUs >= 0L) {
                val d = presentationTimeUs - lastPtsUs
                if (d < 0L || d > 1_000_000L) {
                    deltasUs.clear() // stream discontinuity / channel flip
                    contentFps.value = 0f
                    lastLoggedClass = Float.NaN
                    lastDeclared = 0f
                    openTune("timestamp jump", force = false)
                } else if (d in 4_000L..210_000L) {
                    deltasUs.addLast(d)
                    if (deltasUs.size > 60) deltasUs.removeFirst()
                }
            }
            lastPtsUs = presentationTimeUs
            // A rate the container declares wins over measuring (VOD owner
            // direction 2026-11-14; live too since jonzey231/AerioTV-Android#168,
            // where a measured rate wandering between classes switched the
            // mode repeatedly). Rendered timestamps are often whole
            // milliseconds, which measured a 24/1 Matroska title at 23.976
            // and switched the panel to 23.98 Hz; Apple TV plays it at 24.
            // Format.frameRate comes from the MP4 sample table, an HLS
            // FRAME-RATE, or a Matroska DefaultDuration
            // (DeclaredRateExtractorsFactory). Live MPEG-TS usually declares
            // nothing and keeps measuring; a live declaration outside the
            // 50 / 60 classes is ignored so it cannot stop matching.
            val declared = FrameRateClass.declared(format.frameRate)?.takeIf {
                filmRate || FrameRateClass.target(it, false) { false } > 0f
            }
            if (declared != null) {
                if (abs(declared - contentFps.value) > 0.01f) contentFps.value = declared
                val target = FrameRateClass.target(declared, filmRate) { has23976Mode(surfaceView) }
                if (abs(declared - lastDeclared) > 0.001f) {
                    lastDeclared = declared
                    lastLoggedClass = if (target > 0f) target else Math.round(declared).toFloat()
                    Log.i(TAG, "[AerioFpsMatch] declared ${"%.3f".format(declared)} (source=container) -> class ${"%.3f".format(target)}")
                }
                consider(target, declared, "container")
                return@VideoFrameMetadataListener
            }
            if (deltasUs.size >= 30) {
                // Trimmed MEAN, not the median: some feeds carry PTS rounded
                // to whole milliseconds (16 / 17 ms alternating at 59.94), and
                // a median lands on 17 ms = 58.82 fps (measured on the Streamer
                // 2026-10-05). The mean of the middle 80% recovers 16.68 ms.
                val sorted = deltasUs.sorted()
                val trim = sorted.size / 10
                val mid = sorted.subList(trim, sorted.size - trim)
                val fps = (1_000_000.0 / mid.average()).toFloat()
                if (abs(fps - contentFps.value) > 0.2f) contentFps.value = fps
                // Map measured CONTENT fps to the rate we actually request.
                // Only the 50 / 59.94 / 60 class is ever requested: 25 / 29.97
                // / 30 content is requested at DOUBLE rate, which the panel
                // shows with a clean 2:2 cadence - same judder-free result as
                // a native low-rate mode, on a mode the UI can also live on.
                //
                // NEVER request a sub-mode rate directly. Requesting 25 while
                // in the 1080p50 mode put kirkwood's SurfaceFlinger into a
                // 25Hz per-uid frameRateOverride with broken present pacing:
                // 38-40 skipped UI frames at a time and repeated visible video
                // dropouts on the TV (Logan's Hisense, 2026-07-18). The
                // doubling also makes a 25-vs-50 measurement flap harmless -
                // both map to a 50 request, so no repeated mode switches.
                //
                // 24-class film cadence (23.976 / 24) is deliberately NOT
                // requested: it divides neither 50 nor 60, so it keeps the
                // status-quo 3:2 behavior until handled on purpose.
                //
                // VOD (filmRate) requests the 24 class directly: a film title
                // on a 60 Hz panel otherwise plays with 3:2 pulldown judder
                // (Streamer 2026-10-27). 24 is a real panel mode, not a
                // sub-mode override, so the 25 lesson above does not apply.
                val target = when {
                    fps in 45f..65f -> fps
                    fps in 24.5f..32.5f -> fps * 2f
                    filmRate && fps in 23.5f..24.5f -> filmTarget(sorted, surfaceView)
                    else -> 0f
                }
                val cls = if (target > 0f) target else Math.round(fps).toFloat()
                if (lastLoggedClass.isNaN() || abs(cls - lastLoggedClass) > 1.0f) {
                    lastLoggedClass = cls
                    // Always PTS-derived: this runs on the playback thread,
                    // where reading player.videoFormat throws a wrong-thread
                    // runtime check.
                    Log.i(TAG, "[AerioFpsMatch] measured ${"%.3f".format(fps)} (n=${deltasUs.size}, source=pts) -> class ${"%.2f".format(cls)}")
                }
                consider(target, fps, "pts")
            }
        }
        val speedListener = object : Player.Listener {
            override fun onPlaybackParametersChanged(playbackParameters: PlaybackParameters) {
                val old = speed.getAndSet(playbackParameters.speed)
                if (old != 1.0f && playbackParameters.speed == 1.0f) resetWindow.set(true)
            }

            // A channel change or a new title: the next class is voted at
            // once (hysteresis applies within a tune only).
            override fun onMediaItemTransition(mediaItem: androidx.media3.common.MediaItem?, reason: Int) {
                newMediaItem.set(true)
            }
        }
        runCatching { player.addListener(speedListener) }
        speedListeners[listener] = speedListener
        player.setVideoFrameMetadataListener(listener)
        latestHandle = listener
        attachedPlayer = player
        return listener
    }

    /** 23.976 when the median frame interval says below 24.0 fps and the
     *  display lists a 23.976-class mode, else 24. */
    private fun filmTarget(sorted: List<Long>, surfaceView: SurfaceView): Float {
        val median = 1_000_000.0 / sorted[sorted.size / 2]
        if (median >= 24.0) return 24f
        return if (has23976Mode(surfaceView)) 23.976f else 24f
    }

    private fun has23976Mode(surfaceView: SurfaceView): Boolean {
        val modes = runCatching { surfaceView.display?.supportedModes }.getOrNull() ?: return false
        return modes.any { abs(it.refreshRate - 23.976f) < 0.01f }
    }

    /** Hand ownership back to an earlier attachment (the live window) after
     *  a temporary one (VOD) detaches, so [attachedPlayer] / [latestHandle]
     *  never keep pointing at a released player. */
    fun restoreOwner(player: ExoPlayer?, handle: Any?) {
        attachedPlayer = player
        latestHandle = handle
    }

    /** Stop measuring and release our frame-rate preference (so the guide /
     *  launcher revert to the panel default). */
    fun detach(player: ExoPlayer?, handle: Any?, surfaceView: SurfaceView?) {
        contentFps.value = 0f
        (handle as? VideoFrameMetadataListener)?.let { l ->
            runCatching { player?.clearVideoFrameMetadataListener(l) }
            speedListeners.remove(l)?.let { sl -> runCatching { player?.removeListener(sl) } }
        }
        synchronized(voteLock) {
            surfaceView?.let { votedSurfaces.remove(it) }
            clearVote(surfaceView)
        }
    }
}

/**
 * Maps a container-declared frame rate to the display rate requested, with
 * the same classes the measured path uses: 50 / 59.94 / 60 as is, 25 / 29.97
 * / 30 doubled, and (VOD only) the film class at 23.976 or 24 as declared.
 * Pure, unit tested.
 */
internal object FrameRateClass {
    /** A usable declared rate, or null when the format carries none. */
    fun declared(frameRate: Float): Float? = frameRate.takeIf { it > 1f && !it.isNaN() }

    fun target(fps: Float, filmRate: Boolean, has23976Mode: () -> Boolean): Float = when {
        fps in 45f..65f -> fps
        fps in 24.5f..32.5f -> fps * 2f
        // Midpoint of 23.976 and 24: a declared 24000/1001 asks for the
        // 23.976 mode when the panel has one, a declared 24 for 24.
        filmRate && fps in 23.5f..24.5f -> if (fps < 23.988f && has23976Mode()) 23.976f else 24f
        else -> 0f
    }
}
