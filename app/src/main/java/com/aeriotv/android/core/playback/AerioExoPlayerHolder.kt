package com.aeriotv.android.core.playback

import android.content.Context
import android.os.SystemClock
import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.LoadControl
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.exoplayer.hls.HlsMediaSource
import androidx.media3.extractor.DefaultExtractorsFactory
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorsFactory
import androidx.media3.extractor.ts.TsExtractor
import androidx.media3.common.Format
import androidx.media3.common.VideoSize
import androidx.media3.exoplayer.DecoderReuseEvaluation
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.source.LoadEventInfo
import androidx.media3.exoplayer.source.MediaLoadData
import androidx.media3.datasource.okhttp.OkHttpDataSource
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit
import com.aeriotv.android.BuildConfig
import com.aeriotv.android.core.network.RedirectAuthRule
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Media3 ExoPlayer holder mirroring [MPVPlayerHolder]'s lifetime contract.
 * Hoists ONE [ExoPlayer] instance out of any single composable lifecycle so
 * the underlying codec + audio renderer survives PlayerScreen <-> mini
 * transitions and channel switches. Without this, every nav transition
 * tears the player down and the next open costs a fresh MediaCodec
 * allocation + DataSource warm-up.
 *
 * Pattern (intentionally identical to MPVPlayerHolder so PlayerScreen
 * doesn't need to know which player is mounted):
 *   - PersistentExoWindow.factory calls [acquireOrCreate] on first
 *     composition. Subsequent calls (after back-out + resume) return
 *     the same ExoPlayer reference; the caller just rebinds the
 *     PlayerView's surface to it.
 *   - AndroidView's onRelease calls [detach] instead of release(),
 *     leaving ExoPlayer alive while surface is unparented.
 *   - X-close goes through [destroy] which releases the player.
 *
 * Live TV scaffold for the Media3 migration. VOD, MediaSession, and
 * multiview are subsequent tasks (#62, #63, #64).
 *
 * Threading: all entry points expect main thread (ExoPlayer's
 * `Looper.getMainLooper()` requirement).
 */
@OptIn(UnstableApi::class)
@Singleton
class AerioExoPlayerHolder @Inject constructor(
    private val timeshift: dagger.Lazy<com.aeriotv.android.core.timeshift.TimeshiftController>,
    private val appPreferences: com.aeriotv.android.core.preferences.AppPreferences,
    private val firstByteLearner: com.aeriotv.android.core.preferences.LiveFirstByteLearner,
) {

    var player: ExoPlayer? = null
        private set

    /**
     * Always-on release playback tracer (tag `AerioTrace`): the Android
     * counterpart of the Apple player's [TUNE] / [STALL] / feed lines. Purely
     * observational, never changes playback.
     */
    val tracer = PlaybackTracer()

    /**
     * Client-driven no-first-byte stream failover for live tunes (Apple parity
     * commit dc52f2a). Owned here, never driven from a composable; PlayerScreen
     * only supplies [LiveStreamFailover.Hooks] for the Dispatcharr calls.
     */
    val liveFailover = LiveStreamFailover()

    /** Live loading status published by the failover walk ("Trying another
     *  stream...", "Reconnecting...", "Channel unavailable. Retrying..."). */
    val liveStatusText: StateFlow<String?> get() = liveFailover.statusText

    /**
     * Stamp the REAL key event that starts a live channel change so
     * press->firstFrame is measured end to end (D-pad zap, number entry,
     * channel-list / recents pick, the guide's select press).
     */
    fun markTunePress(channelName: String?) = tracer.markPress(channelName)

    /**
     * Observable mirror of [player] so the persistent PlayerView can REBIND
     * when the instance is recreated. The view's AndroidView factory runs
     * once per process and bound the original instance; after a destroy()
     * (X-close) plus a re-create (next playUrl, the media service, or a
     * passthrough-pref rebuild) the view kept pointing at the RELEASED
     * player, so Media3 configured the codec against a placeholder surface:
     * audio played, the screen stayed black, and only an app restart
     * recovered (GitHub report, Pixel 9 Pro XL log).
     */
    private val _playerInstance = MutableStateFlow<ExoPlayer?>(null)
    val playerInstance: StateFlow<ExoPlayer?> = _playerInstance.asStateFlow()

    /**
     * Short technical label for the pipeline the CURRENT source runs on, for
     * the player chrome's bottom-left readout (Apple "AVPlayer · Remux TS"
     * parity, Logan 2026-10-04): "ExoPlayer · TS" (raw MPEG-TS through the
     * forced TsExtractor), "ExoPlayer · HLS", "ExoPlayer · DASH",
     * "ExoPlayer · MP4" / "MKV" (progressive by container), "ExoPlayer ·
     * Rewind TS" (Live Rewind buffer) and "ExoPlayer · Catch-up TS". Set
     * where the media source is built, so it always names what is actually
     * loaded; null after stop().
     */
    private val _pipelineLabel = MutableStateFlow<String?>(null)
    val pipelineLabel: StateFlow<String?> = _pipelineLabel.asStateFlow()

    private fun pipelineLabelFor(url: String, drm: Boolean): String {
        val path = url.substringBefore('?').substringBefore('#')
        val ext = path.substringAfterLast('/').substringAfterLast('.', "").lowercase()
        val kind = when {
            isRawTsUrl(url) -> "TS"
            ext == "m3u8" || ForceHls.isForcedHlsUrl(url) -> "HLS"
            ext == "mpd" -> "DASH"
            ext in setOf("mp4", "m4v", "mov") -> "MP4"
            ext == "mkv" -> "MKV"
            ext == "webm" -> "WebM"
            ext.isNotEmpty() && ext.length <= 4 -> ext.uppercase()
            else -> "Auto"
        }
        return "ExoPlayer · $kind" + if (drm) " · DRM" else ""
    }

    /** Application context captured at first acquire so playUrl can
     *  self-heal when called before/after the player exists. */
    private var appContext: android.content.Context? = null

    /** Passthrough state the current player was built with; a pref flip
     *  forces a rebuild because sink capabilities are fixed at build. */
    private var builtWithPassthrough: Boolean? = null
    /** Buffer floor (ms) the current player was built with; a pref flip forces
     *  a rebuild because the LoadControl is fixed at build time. */
    private var builtWithBufferFloorMs: Int? = null
    /** Start gate (bufferForPlaybackMs) the current player's load control is
     *  set to. A changed learned hold-back switches [gateLoadControl] in place
     *  (no rebuild), which [playUrl] does BEFORE priming so it never lands
     *  mid-playback. */
    private var builtWithStartGateMs: Int? = null
    /** Load control of the current player; switches the start gate in place. */
    private var gateLoadControl: GateSwitchingLoadControl? = null

    /** min = gate + 4 s keeps 4 s of real cushion above a raised start gate. */
    private fun minBufferFor(bufferFloorMs: Int, gateMs: Int): Int =
        maxOf(4_000, bufferFloorMs, gateMs + 4_000)

    /** At least LIVE_MAX_BUFFER_FLOOR_MS so the post-stall resume gate is reachable. */
    private fun liveMaxBufferFor(bufferFloorMs: Int, gateMs: Int): Int =
        maxOf(minBufferFor(bufferFloorMs, gateMs) * 2, LIVE_MAX_BUFFER_FLOOR_MS)

    /** Developer Force HLS: the load control is keyed by gate PLUS an HLS
     *  flag so a forced HLS tune gets its own delegate (bigger min buffer and
     *  rebuffer resume) through the same gate-switch path. */
    private fun gateKeyFor(gateMs: Int, hls: Boolean, rebufferMs: Int = 0): Int =
        // Forced HLS: the rebuffer resume gate rides in the key (100 ms units,
        // at least 1) so a changed live offset target gets its own delegate.
        if (hls) gateMs + HLS_GATE_KEY_FLAG * (rebufferMs / 100).coerceAtLeast(1) else gateMs
    private fun isHlsGateKey(key: Int): Boolean = key >= HLS_GATE_KEY_FLAG
    private fun gateOfKey(key: Int): Int = key % HLS_GATE_KEY_FLAG
    /** Forced HLS resume-after-rebuffer gate carried by [key]. */
    private fun hlsRebufferOfKey(key: Int): Int = (key / HLS_GATE_KEY_FLAG) * 100
    private fun minBufferForKey(bufferFloorMs: Int, key: Int): Int {
        val base = minBufferFor(bufferFloorMs, gateOfKey(key))
        // DefaultLoadControl requires minBufferMs >= the rebuffer gate.
        return if (isHlsGateKey(key)) maxOf(base, FORCE_HLS_MIN_BUFFER_MS, hlsRebufferOfKey(key)) else base
    }
    private fun maxBufferForKey(bufferFloorMs: Int, key: Int): Int {
        val base = liveMaxBufferFor(bufferFloorMs, gateOfKey(key))
        return if (isHlsGateKey(key)) maxOf(base, minBufferForKey(bufferFloorMs, key) * 2) else base
    }
    /** Start gate kind the next [acquireOrCreate] builds with: forced HLS or not. */
    @Volatile private var desiredForcedHls: Boolean = false
    /** True when the most recent live tune was a forced HLS session. Survives
     *  stop() so the close path can decide Keep Live after the X. */
    @Volatile var lastTuneWasForcedHls: Boolean = false
        private set
    /** Start gate the next [acquireOrCreate] must build with, stamped by
     *  [playUrl] from the learned per-channel hold-back. */
    @Volatile private var desiredStartGateMs: Int = LIVE_START_GATE_DEFAULT_MS
    /** In-memory mirror of AppPreferences.liveStartBufferMs so [playUrl] can
     *  read the learned hold-back without blocking the channel-tap path. */
    @Volatile private var cachedLiveStartBuffers:
        Map<String, com.aeriotv.android.core.preferences.LearnedStartBuffer> = emptyMap()
    /** iOS #37 kill-switch, cached at build/tune time. When false the stall +
     *  black-screen reload nets no-op; the cold-start no-data net stays armed. */
    @Volatile private var watchdogReloadEnabled: Boolean = true
    // GH #8: some devices (Chromecast w/ Google TV report) output NO audio
    // on the forced-PCM no-context sink the lip-sync fix uses when
    // passthrough is off. When the sink raises an AudioTrack init/write
    // error we rebuild THIS PROCESS with the stock context sink so audio
    // always comes out; the user's passthrough pref is untouched. Sticky once
    // tripped: re-trying the forced-PCM sink on every channel switch would
    // just re-fail and glitch audio on the affected device.
    private var audioSinkFallback = false

    /** Most-recent channel id played, so a resuming PlayerScreen knows
     *  whether to skip the setMediaItem re-init. */
    var currentChannelId: String? = null

    /** The URL the player is currently primed on (last [playUrl]); read by the
     *  LAN/WAN re-tune effect to skip a flip that resolves to the same base. */
    val currentPlayUrl: String? get() = lastPlayUrl

    /** Optional failover hook: on a terminal player error the holder asks this
     *  to re-probe LAN/WAN and return a fresh URL to reload instead of replaying
     *  the (possibly dead-host) lastPlayUrl. Set by PlayerScreen on mount; null
     *  elsewhere (Auto / background). iOS analog: PlayerSession.failoverRetryCurrent.
     *
     *  The channel id is passed AS A PARAMETER at call time, from the holder's own
     *  [currentChannelIdForRebuild]. Before 2026-09-11 the hook closed over a
     *  composable value captured on mount, so a flip to another channel left the
     *  lambda pointing at the PREVIOUS one: session2.txt 19:56:49.064 re-primed a
     *  UHD failure onto ESPN HD's URL and played the wrong channel for a minute. */
    @Volatile var onTerminalErrorRebuildUrl: (suspend (channelId: String) -> String?)? = null

    /** Live channel id the rebuild hook must be asked about, stamped by [playUrl]
     *  from the CALLER's channel id so it is always the channel actually primed
     *  (never a value captured earlier by a composable). */
    @Volatile var currentChannelIdForRebuild: String? = null

    /** Currently-applied custom HTTP headers, replayed onto the
     *  DataSource.Factory each time we build a MediaSource. Dispatcharr
     *  API-key auth lives here. */
    var httpHeaders: Map<String, String> = emptyMap()

    // ---- live stall watchdog ----
    // Port of the iOS MPVPlayerView reload-watchdog (commits 331f0bf / a6cf4b4
    // / 0c83124 / 53752ad). A live stream can wedge mid-play (server/proxy
    // hiccup, audio-device reconfig) with the network healthy but no frames
    // advancing. We poll currentPosition; if it stops advancing for too long
    // while we expect playback, re-prime the SAME url -- the Media3 analog of
    // mpv `loadfile <url> replace`.
    // Eagerly-cached DataStore prefs for the hot player path.
    // Collecting them once at singleton creation eliminates every runBlocking
    // on Main that would otherwise block the channel-tap and player-build paths.
    private val prefScope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    @Volatile private var cachedAudioPassthrough: Boolean = false
    @Volatile private var cachedBufferFloorMs: Int = com.aeriotv.android.feature.settings.bufferMillisFor("default")

    init {
        prefScope.launch {
            appPreferences.audioPassthroughEnabled.collect { cachedAudioPassthrough = it }
        }
        prefScope.launch {
            appPreferences.streamBufferSize.collect { size ->
                cachedBufferFloorMs = com.aeriotv.android.feature.settings.bufferMillisFor(size)
            }
        }
        prefScope.launch {
            appPreferences.autoRecoverFrozenStreams.collect { watchdogReloadEnabled = it }
        }
        prefScope.launch {
            appPreferences.liveStartBufferMs.collect { cachedLiveStartBuffers = it }
        }
        // Developer Force HLS: mirrored into ForceHls so the next tune (main
        // player and Multiview tiles) picks a flip up with no restart.
        prefScope.launch {
            appPreferences.developerForceHls.collect {
                ForceHls.enabled = it
                Log.i(ForceHls.TAG, "[FORCE-HLS] developer switch ${if (it) "ON" else "OFF"}")
            }
        }
        // Server-side HLS output: hosts whose plain live URL answered with an
        // HLS playlist are remembered per device so later tunes skip the TS try.
        ForceHls.onServerHlsChanged = { hosts -> prefScope.launch { appPreferences.setServerHlsHosts(hosts) } }
        prefScope.launch {
            // Dev hook: `adb shell setprop debug.aerio.server_hls_reset 1` forgets
            // the learned hosts at launch so the first-tune detection can be re-tested.
            val reset = runCatching {
                java.io.BufferedReader(java.io.InputStreamReader(
                    Runtime.getRuntime().exec(arrayOf("getprop", "debug.aerio.server_hls_reset")).inputStream,
                )).use { it.readLine()?.trim() }
            }.getOrNull() == "1"
            if (reset) {
                Log.i(ForceHls.TAG, "[FORCE-HLS] server HLS hosts reset (debug.aerio.server_hls_reset)")
                appPreferences.setServerHlsHosts(emptySet())
            }
            ForceHls.seedServerHlsHosts(if (reset) emptySet() else appPreferences.serverHlsHosts.first())
        }
        // Learned live start buffer: the tracer reports the feed shape at every
        // stall, this decides whether the feed was bursty-but-real-time.
        tracer.onStall = { snapshot -> learnStartBuffer(snapshot) }
        // No-first-byte failover: the tracer already knows when the first byte
        // lands, so the deadline is cancelled from there rather than by a second
        // counter.
        tracer.onFirstByte = { liveFailover.noteFirstByte() }
        // Bytes still arriving, however slowly: push the silent-start deadline
        // out instead of walking off a working-but-slow upstream (Glitzbr
        // 2026-09-15, an OTA HDHomeRun feed that degraded to 0.68 of real time).
        tracer.onByteActivity = { liveFailover.noteBytes() }
        // Per-channel learned time-to-first-byte, persisted exactly like the
        // learned hold-back: an OTA tuner that always takes 20 s to lock earns a
        // longer silent-start budget on later tunes.
        prefScope.launch { cachedFirstByteMs = firstByteLearner.allOnce() }
        liveFailover.learnedFirstByteMs = { id -> learnedFirstByteFor(id) }
        liveFailover.onLearnFirstByte = { id, ms ->
            prefScope.launch { cachedFirstByteMs = firstByteLearner.record(id, ms) }
        }
        // Every member stream answered and none delivered: hand over to the
        // standing Task #150 retry / unavailable ladder.
        liveFailover.onExhausted = { markStreamUnavailable() }
        // A status read or change_stream is only ever sent while that channel
        // is the active tune and the player is not IDLE.
        liveFailover.isTuneActive = { id ->
            val p = player
            p != null && p.playbackState != Player.STATE_IDLE && !_streamUnavailable.value &&
                (currentChannelId ?: currentChannelIdForRebuild) == id
        }
        // A walk started by a 503: the 503 leaves the player IDLE on purpose,
        // so only a channel change or Channel Unavailable ends it.
        liveFailover.isTuneWanted = { id ->
            player != null && !_streamUnavailable.value &&
                (currentChannelId ?: currentChannelIdForRebuild) == id
        }
    }

    /** Learned time-to-first-byte per channel, mirrored in memory so the
     *  failover can read it without blocking the tune path. */
    @Volatile
    private var cachedFirstByteMs:
        Map<String, com.aeriotv.android.core.preferences.LearnedFirstByte> = emptyMap()

    /** This channel's learned time-to-first-byte, or null when unknown or
     *  decayed past the learner's TTL (a one-off slow start must not stretch
     *  the budget forever). */
    private fun learnedFirstByteFor(channelId: String): Int? {
        val entry = cachedFirstByteMs[channelId] ?: return null
        val age = System.currentTimeMillis() - entry.learnedAtMs
        if (age > com.aeriotv.android.core.preferences.LiveFirstByteLearner.LEARNED_TTL_MS) {
            return null
        }
        return entry.ms.takeIf { it > 0 }
    }

    /**
     * Android analog of the Apple per-channel learned hold-back (Apple commit
     * 8679aa8). A stall on a feed that is still arriving at real time over the
     * trailing 30 s means the bytes came in BURSTS and one gap outran the start
     * cushion (Google TV Streamer, Sky Sports Main Event UHD through a
     * Dispatcharr progressive TS: 6.9-7.5 s gaps every ~40 s at a steady
     * 10-15 Mbps average, 3 stalls in 3 min). Raise THIS channel's start gate
     * so the NEXT tune begins with enough buffered media to ride the gap out.
     * A feed that is gaining media time slower than the wall clock is simply
     * starved upstream, which a deeper start buffer cannot fix, so that case is
     * only logged.
     *
     * Never touches the running playback.
     */
    /** Developer Force HLS: a stall raises the NEXT tune's live offset target
     *  for this channel by the measured gap (capped, same 30 minute TTL as the
     *  TS hold-back). Stored in the start-buffer map under a distinct key. */
    private fun learnHlsLiveOffset(snapshot: PlaybackTracer.FeedStallSnapshot) {
        val channelId = currentChannelIdForRebuild ?: return
        learnHlsLiveOffsetFor(channelId, snapshot.worstGapMs)
    }

    /** Shared with Multiview tiles via [ForceHls.learnLiveOffset]. */
    private fun learnHlsLiveOffsetFor(channelId: String, worstGapMs: Long) {
        val key = channelId + FORCE_HLS_OFFSET_KEY_SUFFIX
        val now = System.currentTimeMillis()
        val prior = cachedLiveStartBuffers[key]
            ?.takeIf { now - it.learnedAtMs <= HOLDBACK_LEARNED_TTL_MS }?.ms ?: 0
        val base = maxOf(prior, FORCE_HLS_TARGET_OFFSET_MS)
        val next = (base + worstGapMs.toInt())
            .coerceAtMost(FORCE_HLS_LEARNED_OFFSET_MAX_MS)
            .coerceAtLeast(prior)
        Log.i(ForceHls.TAG, "[FORCE-HLS] learned live offset $next ms for ch=$channelId (gap $worstGapMs ms)")
        cachedLiveStartBuffers = cachedLiveStartBuffers +
            (key to com.aeriotv.android.core.preferences.LearnedStartBuffer(next, now))
        prefScope.launch {
            cachedLiveStartBuffers = appPreferences.setLiveStartBufferMs(key, next, now)
        }
    }

    /** Live offset target for a forced HLS tune of [channelId]. */
    private fun hlsLiveOffsetFor(channelId: String?, audioOnly: Boolean = false): Int {
        val entry = channelId?.let { cachedLiveStartBuffers[it + FORCE_HLS_OFFSET_KEY_SUFFIX] }
            ?: return FORCE_HLS_TARGET_OFFSET_MS
        val ttl = if (audioOnly) AUDIO_ONLY_HOLDBACK_TTL_MS else HOLDBACK_LEARNED_TTL_MS
        val age = System.currentTimeMillis() - entry.learnedAtMs
        if (age > ttl) return FORCE_HLS_TARGET_OFFSET_MS
        if (audioOnly) {
            Log.i(TAG, "[AVP-HOLDBACK] learned ${entry.ms / 1000}s (audio-only, age ${age / 60_000L}m, 30d TTL)")
        }
        restampLearnedOnUse(channelId + FORCE_HLS_OFFSET_KEY_SUFFIX, entry)
        return maxOf(FORCE_HLS_TARGET_OFFSET_MS, entry.ms)
    }

    /** A tune that applies a learned value rolls its 30 minute TTL forward,
     *  so expiry counts from the last tune that used it (never forever: an
     *  unused value still lapses 30 minutes after its last use). */
    private val lastRestampAtMs = java.util.concurrent.ConcurrentHashMap<String, Long>()

    private fun restampLearnedOnUse(
        key: String,
        entry: com.aeriotv.android.core.preferences.LearnedStartBuffer,
    ) {
        val now = System.currentTimeMillis()
        // 20 s debounce (Apple parity): one tune can read the value more than
        // once (tune path plus rebuffer gate), so re-stamp and log only once.
        val last = lastRestampAtMs[key]
        if (last != null && now - last < RESTAMP_DEBOUNCE_MS) return
        lastRestampAtMs[key] = now
        Log.i(TAG, "[HOLDBACK] learned value re-stamped on use")
        cachedLiveStartBuffers = cachedLiveStartBuffers +
            (key to com.aeriotv.android.core.preferences.LearnedStartBuffer(entry.ms, now))
        prefScope.launch {
            cachedLiveStartBuffers = appPreferences.setLiveStartBufferMs(key, entry.ms, now)
        }
    }
    init {
        // Multiview tiles read the same per-channel target/learned offset.
        ForceHls.liveOffsetLookup = { id -> hlsLiveOffsetFor(id) }
        ForceHls.learnLiveOffset = { id, gapMs -> learnHlsLiveOffsetFor(id, gapMs) }
    }

    /** Offset target for the in-flight forced HLS tune, stamped by playUrl. */
    @Volatile private var forceHlsTargetOffsetMs: Int = FORCE_HLS_TARGET_OFFSET_MS

    private fun learnStartBuffer(snapshot: PlaybackTracer.FeedStallSnapshot) {
        if (!snapshot.isLive) return
        // Developer Force HLS: the bursty-feed learning is a TS-path tool; an
        // HLS session is buffered by Media3 from the playlist.
        if (lastPlayUrl?.let(ForceHls::isForcedHlsUrl) == true) {
            learnHlsLiveOffset(snapshot)
            return
        }
        val channelId = currentChannelIdForRebuild ?: return
        // A stream switch (its window, a skip, or the watch) and a same-channel
        // re-prime both stall by construction; that is not the feed's shape.
        // Learning from them pinned channels at the 10 s gate (2026-09-15).
        val now = SystemClock.elapsedRealtime()
        if (inSwitchWindow() || switchWatchJob?.isActive == true ||
            (sameChannelReopenAtMs != 0L && now - sameChannelReopenAtMs < SAME_CHANNEL_LEARN_QUIET_MS)
        ) {
            Log.i(TAG, "[HOLDBACK] ch=${snapshot.channelName} stall ignored: stream switch or same-channel re-prime")
            return
        }
        // Real time is a MEDIA-time question, not a bitrate one: a live
        // picture's bitrate swings with its content, so comparing the trailing
        // byte rate against the tune's own byte rate ignored two genuinely
        // bursty ESPNU HD stalls as "feed below real time" (session11
        // 22:24:19 and 22:25:33). The tracer's ring measures how much buffered
        // media the feed gained per unit of wall clock instead.
        val ratio = snapshot.feedMediaRatio
        if (ratio != null && ratio < HOLDBACK_MEDIA_RATIO_MIN) {
            Log.i(
                TAG,
                "[HOLDBACK] ch=${snapshot.channelName} stall ignored: feed below real time " +
                    "(media ratio ${"%.2f".format(ratio)})",
            )
            return
        }
        val learned = cachedLiveStartBuffers[channelId]?.ms ?: 0
        val next = (snapshot.worstGapMs + 1_000L)
            .coerceAtMost(LIVE_START_GATE_MAX_MS.toLong())
            .toInt()
            .coerceAtLeast(learned)
        // A stall that does not raise the value still RE-CONFIRMS it, which
        // re-arms its 30 minute life (Logan 2026-09-12); only the timestamp
        // moves in that case.
        val learnedAtMs = System.currentTimeMillis()
        val ratioText = if (ratio == null) "n/a" else "%.2f".format(ratio)
        Log.i(
            TAG,
            "[HOLDBACK] ch=${snapshot.channelName} bursty feed " +
                "(media ratio $ratioText, worst gap ${snapshot.worstGapMs} ms): " +
                "start buffer $learned -> $next ms for the NEXT tune " +
                "(learned at $learnedAtMs)",
        )
        // Update the cache immediately so a tune that beats the DataStore write
        // still applies the new gate; the write returns the stored map.
        cachedLiveStartBuffers = cachedLiveStartBuffers +
            (channelId to com.aeriotv.android.core.preferences.LearnedStartBuffer(next, learnedAtMs))
        prefScope.launch {
            cachedLiveStartBuffers =
                appPreferences.setLiveStartBufferMs(channelId, next, learnedAtMs)
        }
        // The learned hold-back applies on the NEXT tune (it is a start gate,
        // rebuilt into the LoadControl), never mid-stream: a live feed only
        // delivers at about real time, so holding for an 18 s learned value
        // just buys an 18 s pause (Apple device result 2026-09-13).
    }

    /**
     * How much media must be buffered AHEAD of the playhead before the resume
     * gate lets playback run again:
     *
     *   target = min(
     *       worst observed delivery gap * 1.5 + 2 s,
     *       12 s cap,
     *       maxBufferMs - 1 s          // what the LoadControl will actually hold
     *   )
     *
     * The 1.5x multiplier and the 12 s cap come from the Apple measurement of
     * the same design (2026-09-13): a feed with 7-8 s silent gaps pinned the old
     * gap+2 s / 8 s cap gate, so every hold bought exactly one burst and the
     * next gap drained it again (9 stalls in 90 s). Clearing the gap with real
     * margin is what stops the loop.
     *
     * The worst gap comes from the tracer's rolling 30 s feed ring, so it is the
     * measured shape of THIS feed, not a guess. The learned hold-back is
     * deliberately NOT part of this: a live feed delivers at about real time, so
     * waiting for a large learned value is simply a pause of that length.
     */
    private fun resumeGateTargetMs(): Long {
        val worstGapMs = tracer.worstGapMs().coerceAtLeast(0L)
        val want = (worstGapMs * 3L / 2L + RESUME_GATE_HEADROOM_MS)
            .coerceAtMost(RESUME_GATE_CAP_MS)
        val holdable = (builtMaxBufferMs - 1_000L).coerceAtLeast(0L)
        val target = maxOf(want, repeatHoldTargetMs)
        return if (holdable > 0L) minOf(target, holdable) else target
    }

    /** True when a resume gate may hold this playback: a live direct stream that
     *  had already reached steady playback (a cold start is the tune path's job,
     *  and timeshift / catch-up read a local buffer that cannot burst). */
    private fun resumeGateEligible(): Boolean {
        val p = player ?: return false
        val url = lastPlayUrl ?: return false
        if (isTimeshifting || isCatchup) return false
        if (PlaybackTracer.urlKind(url) != "live") return false
        // Developer Force HLS: Media3's HLS buffering (target duration,
        // EXT-X-START) governs; the TS resume gate and rejoin stay out.
        if (ForceHls.isForcedHlsUrl(url)) return false
        if (!hasReachedPlaybackRestart || !videoFrameRendered) return false
        return p.playWhenReady || resumeGateActive || audioOnlyHoldActive
    }

    // ---- repeat-stall rejoin ----
    // Elapsed-realtime of the last live underrun that reached the gate, and of
    // the last rejoin. Both are reset by a fresh tune.
    private var lastLiveUnderrunAtMs = 0L
    private var lastRejoinAtMs = 0L

    /** This channel's learned hold-back, honouring the same 30 minute TTL the
     *  tune path applies, or 0 when there is none. */
    private fun learnedHoldBackMs(): Int {
        val id = currentChannelIdForRebuild ?: currentChannelId ?: return 0
        val audio = if (_audioOnly.value) audioOnlyHoldBackMs(id) else 0
        val entry = cachedLiveStartBuffers[id] ?: return audio
        val age = System.currentTimeMillis() - entry.learnedAtMs
        return maxOf(audio, if (age > HOLDBACK_LEARNED_TTL_MS) 0 else entry.ms)
    }

    /** Learned audio-only hold-back of [channelId] (30 day TTL, 2026-10-18:
     *  a bursty radio feed keeps its shape, so every later tune starts on it
     *  instead of the 6 s floor), or 0. */
    private fun audioOnlyHoldBackMs(channelId: String?): Int {
        val entry = channelId?.let { cachedLiveStartBuffers[it + AUDIO_ONLY_HOLDBACK_KEY_SUFFIX] } ?: return 0
        val age = System.currentTimeMillis() - entry.learnedAtMs
        return if (age > AUDIO_ONLY_HOLDBACK_TTL_MS) 0 else entry.ms
    }

    // ---- audio-only bursty feed (2026-10-15, Apple parity) ----
    // Dispatcharr's proxy releases a low-bitrate audio-only stream in 256 KB
    // chunks, so after the opening burst nothing arrives for 5 to 10 s at a
    // time. The stall learner above raises the start buffer only after a stall
    // and only for the next tune, so a radio channel chopped for a minute or
    // more. For audio-only tunes only, the FIRST completed gap above 4 s sets
    // the hold-back to gap + 2 s (cap 20 s) at once, persists it for the next
    // tune's start gate, and rejoins at it now through the repeat-stall rejoin
    // path without its 60 s / 3 minute gating. Video tunes are untouched.
    //
    // In-session growth (2026-10-15, Apple bd635ff, Alt Nation): the
    // provider's bursts grew from 9 s to 19 to 29 s after the first raise and
    // the session kept its first hold-back, so the buffer ran empty. Every
    // later starved closure whose gap + 2 s (rounded up to whole seconds)
    // passes the current audio-only hold-back raises it at once, persists it,
    // and rejoins that far back through the local window (one rejoin seek per
    // 15 s at most, none for a raise under 2 s). Cap 32 s.
    private var audioOnlyBurstHandled = false
    private var audioOnlyBurstSinceMs = 0L
    private var audioOnlyHandledGapEndMs = 0L
    private var audioOnlyHoldBackNowMs = 0
    private var audioOnlyRaiseCount = 0
    private var audioOnlyLastRejoinSeekAtMs = 0L
    private var audioOnlyPendingRejoinMs = 0
    private var audioOnlyCapLogged = false
    private var audioOnlyRejoinDeferredLogged = false
    private var audioOnlySpacingLogged = false
    private var audioOnlyInRejoinWindow = false
    private var audioOnlyBlockedLogged = false

    private fun tickAudioOnlyBurst(now: Long) {
        if (!_audioOnly.value) return
        val url = lastPlayUrl ?: return
        // A rejoin of our own into the local window keeps the live feed
        // measured; any other timeshift (user rewind) is out.
        if (ForceHls.isForcedHlsUrl(url)) {
            tickAudioOnlyBurstHls(url, now)
            return
        }
        val blocked = when {
            PlaybackTracer.urlKind(url) != "live" -> "kind=${PlaybackTracer.urlKind(url)}"
            isTimeshifting && !audioOnlyInRejoinWindow -> "timeshifting"
            isCatchup -> "catch-up"
            !hasReachedPlaybackRestart -> "not restarted"
            inSwitchWindow() -> "switch window"
            switchWatchJob?.isActive == true -> "switch watch"
            currentChannelIdForRebuild == null -> "no channel id"
            else -> null
        }
        if (blocked != null) {
            if (!audioOnlyBlockedLogged && tracer.completedGapSinceMs(0L) > AUDIO_ONLY_BURST_MIN_GAP_MS) {
                audioOnlyBlockedLogged = true
                Log.i(TAG, "[AVP-HOLDBACK] audio-only bursty rule idle: $blocked")
            }
            return
        }
        val channelId = currentChannelIdForRebuild ?: return
        // Only gaps that end after audio playback began: the opening burst
        // and the time to first byte are not the feed's shape.
        if (audioOnlyBurstSinceMs == 0L) {
            audioOnlyBurstSinceMs = now
            audioOnlyHandledGapEndMs = now
            return
        }
        if (!audioOnlyBurstHandled) {
            val gapMs = tracer.completedGapSinceMs(audioOnlyBurstSinceMs)
            if (gapMs <= AUDIO_ONLY_BURST_MIN_GAP_MS) return
            audioOnlyBurstHandled = true
            audioOnlyHandledGapEndMs = tracer.completedGapsSince(audioOnlyBurstSinceMs)
                .lastOrNull()?.first ?: now
            val prior = audioOnlyHoldBackMs(channelId)
            val wanted = audioOnlyWantedMs(gapMs)
            val want = wanted.coerceAtMost(AUDIO_ONLY_HOLDBACK_MAX_MS)
            val target = maxOf(prior, want)
            audioOnlyHoldBackNowMs = target
            Log.i(
                TAG,
                "[AVP-HOLDBACK] audio-only bursty feed: gap ${"%.1f".format(gapMs / 1000.0)}s -> " +
                    "hold-back ${"%.1f".format(target / 1000.0)}s now (and for the next tune) " +
                    "channel=${lastPlayTitle ?: "-"}",
            )
            logAudioOnlyCapIfNeeded(gapMs, wanted)
            if (want <= prior + 500) return
            persistAudioOnlyHoldBack(channelId, target)
            // Pause-to-fill (2026-10-18): never seek backwards (that replays
            // audio already heard); hold at the current position until the
            // buffer ahead reaches the new hold-back.
            audioOnlyPendingRejoinMs = target
            tickAudioOnlyHoldPending(now)
            return
        }
        // Each starved closure after the first is handled once.
        val fresh = tracer.completedGapsSince(audioOnlyHandledGapEndMs)
        if (fresh.isNotEmpty()) {
            audioOnlyHandledGapEndMs = fresh.last().first
            val gapMs = fresh.maxOf { it.second }
            if (gapMs > AUDIO_ONLY_BURST_MIN_GAP_MS) {
                val wanted = audioOnlyWantedMs(gapMs)
                val want = wanted.coerceAtMost(AUDIO_ONLY_HOLDBACK_MAX_MS)
                val was = maxOf(audioOnlyHoldBackNowMs, audioOnlyHoldBackMs(channelId))
                if (want > was) {
                    audioOnlyRaiseCount += 1
                    audioOnlyHoldBackNowMs = want
                    persistAudioOnlyHoldBack(channelId, want)
                    Log.i(
                        TAG,
                        "[AVP-HOLDBACK] audio-only bursty feed: gap ${"%.1f".format(gapMs / 1000.0)}s -> " +
                            "hold-back ${want / 1000}s now (was ${"%.0f".format(was / 1000.0)}s, " +
                            "in-session raise #$audioOnlyRaiseCount) channel=${lastPlayTitle ?: "-"}",
                    )
                    if (want - was >= AUDIO_ONLY_MIN_RESEEK_RAISE_MS) {
                        audioOnlyPendingRejoinMs = maxOf(audioOnlyPendingRejoinMs, want)
                        audioOnlyRejoinDeferredLogged = false
                        audioOnlySpacingLogged = false
                    } else {
                        if (audioOnlyPendingRejoinMs > 0) {
                            audioOnlyPendingRejoinMs = maxOf(audioOnlyPendingRejoinMs, want)
                        }
                        Log.i(
                            TAG,
                            "[AVP-NUDGE] audio-only raise ${was / 1000}s -> ${want / 1000}s under " +
                                "${AUDIO_ONLY_MIN_RESEEK_RAISE_MS / 1000} s, no rejoin seek",
                        )
                    }
                }
                logAudioOnlyCapIfNeeded(gapMs, wanted)
            }
        }
        tickAudioOnlyHoldPending(now)
    }

    /**
     * Developer Force HLS twin of the rule above (2026-10-15): Media3 plays
     * Dispatcharr's HLS at [forceHlsTargetOffsetMs] behind the edge, so that
     * offset IS the hold-back. Every starved closure whose gap + 2 s (whole
     * seconds) passes it raises it at once (cap 32 s), persists it under the
     * HLS offset key (same TTL), and seeks that far behind the playlist edge
     * when the live window holds it (one seek per 15 s, none under 2 s). The
     * cushion keeper then holds the new target.
     */
    private fun tickAudioOnlyBurstHls(url: String, now: Long) {
        val p = player ?: return
        if (isTimeshifting || isCatchup || !hasReachedPlaybackRestart) return
        if (PlaybackTracer.urlKind(url) != "live") return
        val channelId = currentChannelIdForRebuild ?: return
        if (audioOnlyBurstSinceMs == 0L) {
            audioOnlyBurstSinceMs = now
            audioOnlyHandledGapEndMs = now
            audioOnlyHoldBackNowMs = forceHlsTargetOffsetMs
            return
        }
        val fresh = tracer.completedGapsSince(audioOnlyHandledGapEndMs)
        if (fresh.isNotEmpty()) {
            audioOnlyHandledGapEndMs = fresh.last().first
            val gapMs = fresh.maxOf { it.second }
            if (gapMs > AUDIO_ONLY_BURST_MIN_GAP_MS) {
                val wanted = audioOnlyWantedMs(gapMs)
                val want = wanted.coerceAtMost(AUDIO_ONLY_HOLDBACK_MAX_MS)
                val was = maxOf(audioOnlyHoldBackNowMs, forceHlsTargetOffsetMs)
                if (want > was) {
                    audioOnlyRaiseCount += 1
                    audioOnlyHoldBackNowMs = want
                    forceHlsTargetOffsetMs = want
                    val key = channelId + FORCE_HLS_OFFSET_KEY_SUFFIX
                    val at = System.currentTimeMillis()
                    cachedLiveStartBuffers = cachedLiveStartBuffers +
                        (key to com.aeriotv.android.core.preferences.LearnedStartBuffer(want, at))
                    prefScope.launch {
                        cachedLiveStartBuffers = appPreferences.setLiveStartBufferMs(key, want, at)
                    }
                    Log.i(
                        TAG,
                        "[AVP-HOLDBACK] audio-only bursty feed: gap ${"%.1f".format(gapMs / 1000.0)}s -> " +
                            "hold-back ${want / 1000}s now (was ${"%.0f".format(was / 1000.0)}s, " +
                            "in-session raise #$audioOnlyRaiseCount) channel=${lastPlayTitle ?: "-"}",
                    )
                    if (want - was >= AUDIO_ONLY_MIN_RESEEK_RAISE_MS) {
                        audioOnlyPendingRejoinMs = maxOf(audioOnlyPendingRejoinMs, want)
                        audioOnlyRejoinDeferredLogged = false
                        audioOnlySpacingLogged = false
                    } else {
                        if (audioOnlyPendingRejoinMs > 0) audioOnlyPendingRejoinMs = maxOf(audioOnlyPendingRejoinMs, want)
                        Log.i(TAG, "[AVP-NUDGE] audio-only raise ${was / 1000}s -> ${want / 1000}s under 2 s, no rejoin seek")
                    }
                }
                logAudioOnlyCapIfNeeded(gapMs, wanted)
            }
        }
        tickAudioOnlyHoldPending(now)
    }

    /** Legacy rejoin seek for the Force HLS twin, kept only as the fallback
     *  when a pause-to-fill hold sees ingest stall past 25 s. */
    private fun seekAudioOnlyHlsFallback(holdback: Int, now: Long) {
        val p = player ?: return
        val tl = p.currentTimeline
        if (tl.isEmpty) return
        val w = tl.getWindow(p.currentMediaItemIndex, androidx.media3.common.Timeline.Window())
        if (!w.isLive() || w.durationMs == androidx.media3.common.C.TIME_UNSET) return
        if (w.durationMs < holdback + REJOIN_WINDOW_MARGIN_MS) {
            if (!audioOnlyRejoinDeferredLogged) {
                audioOnlyRejoinDeferredLogged = true
                Log.i(TAG, "[AVP-NUDGE] audio-only rejoin to ${holdback / 1000} s deferred: live window ${w.durationMs} ms does not hold it yet")
            }
            return
        }
        if (audioOnlyLastRejoinSeekAtMs != 0L && now - audioOnlyLastRejoinSeekAtMs < AUDIO_ONLY_REJOIN_SPACING_MS) {
            if (!audioOnlySpacingLogged) {
                audioOnlySpacingLogged = true
                Log.i(TAG, "[AVP-NUDGE] audio-only rejoin to ${holdback / 1000} s held: last rejoin seek ${now - audioOnlyLastRejoinSeekAtMs} ms ago (min 15 s)")
            }
            return
        }
        val have = (w.durationMs - p.currentPosition).coerceAtLeast(0L)
        if (have >= holdback - 500) return
        audioOnlyLastRejoinSeekAtMs = now
        Log.i(TAG, "[HOLDBACK] rejoin: seeking to edge-$holdback ms (audio-only in-session raise, was $have ms, window ${w.durationMs} ms)")
        p.seekTo(p.currentMediaItemIndex, w.durationMs - holdback)
    }

    /** gap + 2 s, rounded up to whole seconds (uncapped). */
    private fun audioOnlyWantedMs(gapMs: Long): Int {
        val ms = gapMs + AUDIO_ONLY_HOLDBACK_HEADROOM_MS
        return (((ms + 999) / 1000) * 1000).toInt()
    }

    private fun persistAudioOnlyHoldBack(channelId: String, ms: Int) {
        val learnedAtMs = System.currentTimeMillis()
        val key = channelId + AUDIO_ONLY_HOLDBACK_KEY_SUFFIX
        cachedLiveStartBuffers = cachedLiveStartBuffers +
            (key to com.aeriotv.android.core.preferences.LearnedStartBuffer(ms, learnedAtMs))
        prefScope.launch {
            cachedLiveStartBuffers = appPreferences.setLiveStartBufferMs(key, ms, learnedAtMs)
        }
    }

    /** One line per tune when the audio-only ceiling holds the hold-back below gap + 2 s. */
    private fun logAudioOnlyCapIfNeeded(gapMs: Long, wantedMs: Int) {
        if (wantedMs <= AUDIO_ONLY_HOLDBACK_MAX_MS || audioOnlyCapLogged) return
        audioOnlyCapLogged = true
        Log.i(
            TAG,
            "[AVP-HOLDBACK] audio-only hold-back capped at ${AUDIO_ONLY_HOLDBACK_MAX_MS / 1000}s: " +
                "gap ${"%.1f".format(gapMs / 1000.0)}s wanted ${wantedMs / 1000}s channel=${lastPlayTitle ?: "-"}",
        )
    }

    // ---- audio-only pause-to-fill hold (2026-10-18, Apple parity) ----
    // A raise used to seek edge - hold-back, which on a progressive TS feed
    // (and the HLS twin) replays audio the listener already heard. Now a
    // raise holds playback at the current position until the buffer ahead
    // reaches the new hold-back (or the player cannot hold more), then
    // resumes. Ingest silent > 25 s during a hold falls back to the old seek.
    private var audioOnlyHoldActive = false
    private var audioOnlyHoldTargetMs = 0L
    private var audioOnlyHoldArmedAtMs = 0L
    private var audioOnlyHoldBufferedMs = 0L
    private var audioOnlyHoldGrowAtMs = 0L
    private var audioOnlyLastHoldAtMs = 0L
    private val _audioOnlyHolding = MutableStateFlow(false)

    /** True while an audio-only pause-to-fill hold is active: Radio Mode's
     *  card, sheet, TV banner, and notification say "Buffering". */
    val audioOnlyHolding: StateFlow<Boolean> = _audioOnlyHolding.asStateFlow()

    /** Arms a pending hold ([audioOnlyPendingRejoinMs]) once spacing allows.
     *  An active hold is driven by [tickAudioOnlyHold] from the watchdog. */
    private fun tickAudioOnlyHoldPending(now: Long) {
        val p = player ?: return
        // An active hold reads the raised value itself (watchdog tick).
        if (audioOnlyHoldActive) return
        val want = audioOnlyPendingRejoinMs
        if (want <= 0) return
        if (isCatchup || isTimeshifting || !p.playWhenReady) return
        if (audioOnlyLastHoldAtMs != 0L && now - audioOnlyLastHoldAtMs < AUDIO_ONLY_REJOIN_SPACING_MS) {
            if (!audioOnlySpacingLogged) {
                audioOnlySpacingLogged = true
                Log.i(
                    TAG,
                    "[AVP-NUDGE] audio-only hold to ${want / 1000} s waits: last hold " +
                        "${now - audioOnlyLastHoldAtMs} ms ago (min ${AUDIO_ONLY_REJOIN_SPACING_MS / 1000} s)",
                )
            }
            return
        }
        audioOnlyPendingRejoinMs = 0
        armAudioOnlyHold(p, want.toLong(), now)
    }

    /** Most buffered-ahead media this player can hold: the LoadControl's max
     *  buffer (TS), or the live window ahead of the playhead (HLS). */
    private fun audioOnlyHoldCeilingMs(p: ExoPlayer): Long {
        val url = lastPlayUrl
        if (url != null && ForceHls.isForcedHlsUrl(url)) {
            val tl = p.currentTimeline
            if (!tl.isEmpty) {
                val w = tl.getWindow(p.currentMediaItemIndex, androidx.media3.common.Timeline.Window())
                if (w.isLive() && w.durationMs != C.TIME_UNSET) {
                    // While paused the window slides; the hold ends when the
                    // playhead would fall off its tail (2 s margin).
                    return (w.durationMs - 2_000L).coerceAtLeast(0L)
                }
            }
        }
        return if (builtMaxBufferMs > 0L) (builtMaxBufferMs - 1_000L).coerceAtLeast(0L) else Long.MAX_VALUE
    }

    private fun armAudioOnlyHold(p: ExoPlayer, holdbackMs: Long, now: Long) {
        val ahead = bufferedAheadMs(p)
        val target = minOf(holdbackMs, audioOnlyHoldCeilingMs(p))
        if (ahead >= target - 500) return
        releaseResumeGate("audio-only hold")
        audioOnlyHoldActive = true
        audioOnlyHoldTargetMs = target
        audioOnlyHoldArmedAtMs = now
        audioOnlyHoldBufferedMs = p.bufferedPosition
        audioOnlyHoldGrowAtMs = now
        audioOnlyLastHoldAtMs = now
        _audioOnlyHolding.value = true
        Log.i(
            TAG,
            "[AVP-NUDGE] audio-only hold: pausing at pos ${p.currentPosition} until " +
                "${target / 1000} s ahead (hold-back ${holdbackMs / 1000} s, have ${ahead} ms)",
        )
        p.playWhenReady = false
    }

    private fun tickAudioOnlyHold(p: ExoPlayer, now: Long) {
        // Someone else resumed (user Play, media key): the hold is over.
        if (p.playWhenReady) {
            endAudioOnlyHold("resumed externally", resume = false)
            return
        }
        val raised = maxOf(audioOnlyPendingRejoinMs.toLong(), audioOnlyHoldTargetMs)
        audioOnlyPendingRejoinMs = 0
        audioOnlyHoldTargetMs = minOf(raised, audioOnlyHoldCeilingMs(p))
        val buffered = p.bufferedPosition
        if (buffered > audioOnlyHoldBufferedMs) {
            audioOnlyHoldBufferedMs = buffered
            audioOnlyHoldGrowAtMs = now
        }
        val ahead = bufferedAheadMs(p)
        val heldMs = now - audioOnlyHoldArmedAtMs
        when {
            ahead >= audioOnlyHoldTargetMs - 500 -> {
                Log.i(
                    TAG,
                    "[AVP-NUDGE] audio-only hold: resumed after ${"%.1f".format(heldMs / 1000.0)} s " +
                        "with ${"%.1f".format(ahead / 1000.0)} s ahead",
                )
                endAudioOnlyHold("filled", resume = true)
            }
            now - audioOnlyHoldGrowAtMs >= AUDIO_ONLY_HOLD_STALL_MS -> {
                val holdback = audioOnlyHoldTargetMs.toInt()
                Log.i(
                    TAG,
                    "[AVP-NUDGE] audio-only hold: ingest stalled ${(now - audioOnlyHoldGrowAtMs) / 1000} s " +
                        "with ${"%.1f".format(ahead / 1000.0)} s ahead; falling back to the rejoin seek",
                )
                endAudioOnlyHold("ingest stalled", resume = true)
                audioOnlyLastRejoinSeekAtMs = 0L
                val url = lastPlayUrl
                if (url != null && ForceHls.isForcedHlsUrl(url)) {
                    seekAudioOnlyHlsFallback(holdback, now)
                } else {
                    audioOnlyPendingRejoinMs = holdback
                    retryAudioOnlyRejoin(now)
                    audioOnlyPendingRejoinMs = 0
                }
            }
        }
    }

    /** Ends the hold; [resume] puts playWhenReady back. Safe when idle. */
    private fun endAudioOnlyHold(reason: String, resume: Boolean) {
        if (!audioOnlyHoldActive) return
        if (reason != "filled") Log.i(TAG, "[AVP-NUDGE] audio-only hold ended: $reason")
        // Flag stays true across the assignment so onPlayWhenReadyChanged
        // treats it as hold traffic, not a user resume.
        if (resume) player?.playWhenReady = true
        audioOnlyHoldActive = false
        audioOnlyHoldTargetMs = 0L
        audioOnlyHoldArmedAtMs = 0L
        _audioOnlyHolding.value = false
    }

    /** Silent reset for teardown, re-prime, and a new stream. */
    private fun clearAudioOnlyHold() {
        audioOnlyHoldActive = false
        audioOnlyHoldTargetMs = 0L
        audioOnlyHoldArmedAtMs = 0L
        audioOnlyLastHoldAtMs = 0L
        _audioOnlyHolding.value = false
    }

    /** Seeks [audioOnlyPendingRejoinMs] behind the local window's head once the
     *  window holds that much and 15 s passed since the last audio-only rejoin
     *  seek; otherwise keeps it pending for the next tick. */
    private fun retryAudioOnlyRejoin(now: Long) {
        val holdback = audioOnlyPendingRejoinMs
        if (holdback <= 0) return
        if (isCatchup || (isTimeshifting && !audioOnlyInRejoinWindow)) return
        if (player?.playWhenReady != true && !resumeGateActive) return
        val window = rewindWindow()
        val headWallMs = window?.get(1) ?: 0L
        val windowMs = if (window == null) 0L else (window[1] - window[0]).coerceAtLeast(0L)
        val usable = windowMs - REJOIN_WINDOW_MARGIN_MS
        if (window == null || headWallMs <= 0L || usable < holdback) {
            if (!audioOnlyRejoinDeferredLogged) {
                audioOnlyRejoinDeferredLogged = true
                Log.i(
                    TAG,
                    "[AVP-NUDGE] audio-only rejoin to ${holdback / 1000} s deferred: local window " +
                        "$windowMs ms does not hold it yet",
                )
            }
            return
        }
        if (audioOnlyLastRejoinSeekAtMs != 0L && now - audioOnlyLastRejoinSeekAtMs < AUDIO_ONLY_REJOIN_SPACING_MS) {
            if (!audioOnlySpacingLogged) {
                audioOnlySpacingLogged = true
                Log.i(
                    TAG,
                    "[AVP-NUDGE] audio-only rejoin to ${holdback / 1000} s held: last rejoin seek " +
                        "${now - audioOnlyLastRejoinSeekAtMs} ms ago (min ${AUDIO_ONLY_REJOIN_SPACING_MS / 1000} s)",
                )
            }
            return
        }
        audioOnlyPendingRejoinMs = 0
        audioOnlyLastRejoinSeekAtMs = now
        releaseResumeGate("rejoin")
        Log.i(
            TAG,
            "[HOLDBACK] rejoin: seeking back $holdback ms into the local window " +
                "(audio-only in-session raise, window $windowMs ms)",
        )
        if (playTimeshift(headWallMs - holdback)) {
            audioOnlyInRejoinWindow = true
            lastRejoinAtMs = now
            lastLiveUnderrunAtMs = 0L
        } else {
            Log.i(TAG, "[HOLDBACK] rejoin: local window entry failed")
        }
    }

    /**
     * Every live buffer underrun lands here. The FIRST one in a minute is the
     * resume gate's job: hold until the cushion covers the measured gap. A
     * SECOND one inside [REPEAT_STALL_WINDOW_MS] means the gate is not winning
     * on this feed (Apple measured this exact shape: 7-8 s gaps, gate pinned at
     * its cap, one burst bought per hold, 9 stalls in 90 s), so instead of
     * holding again we rejoin BEHIND the live edge by the learned hold-back and
     * resume immediately, which puts a real cushion between the playhead and
     * the feed's arrival point rather than waiting for one to accumulate.
     */
    private fun onLiveUnderrun(reason: String) {
        if (!resumeGateEligible()) return
        if (SystemClock.elapsedRealtime() < switchJumpGraceUntilMs) {
            Log.i(TAG, "[HOLDBACK] resume gate skipped: just jumped to a switched stream ($reason)")
            return
        }
        val now = SystemClock.elapsedRealtime()
        if (_audioOnly.value) {
            // Audio-only (2026-10-18): the buffer ran dry, usually on the first
            // burst after a join too close to the edge. Pause-to-fill at the
            // larger of the current hold-back and the measured gap shape, and
            // persist it; never the backward rejoin seek.
            val p = player ?: return
            val channelId = currentChannelIdForRebuild
            val stored = audioOnlyHoldBackMs(channelId)
            val want = maxOf(
                audioOnlyHoldBackNowMs.toLong(),
                stored.toLong(),
                resumeGateTargetMs(),
                AUDIO_ONLY_START_GATE_MIN_MS.toLong(),
            ).coerceAtMost(AUDIO_ONLY_HOLDBACK_MAX_MS.toLong()).toInt()
            if (channelId != null && want > stored) persistAudioOnlyHoldBack(channelId, want)
            audioOnlyHoldBackNowMs = maxOf(audioOnlyHoldBackNowMs, want)
            Log.i(TAG, "[AVP-HOLDBACK] audio-only underrun ($reason): hold-back ${want / 1000}s, pause-to-fill")
            if (audioOnlyHoldActive) {
                audioOnlyPendingRejoinMs = maxOf(audioOnlyPendingRejoinMs, want)
            } else {
                // An empty buffer is the case the spacing guards against least.
                armAudioOnlyHold(p, want.toLong(), now)
            }
            return
        }
        val sinceLast = now - lastLiveUnderrunAtMs
        val repeat = lastLiveUnderrunAtMs != 0L && sinceLast <= REPEAT_STALL_WINDOW_MS
        val cooled = lastRejoinAtMs == 0L || now - lastRejoinAtMs >= REJOIN_COOLDOWN_MS
        lastLiveUnderrunAtMs = now
        if (repeat && cooled && inSwitchWindow()) {
            Log.i(TAG, "[RECOVER] suppressed reload during switch window (reason=rejoin $reason)")
        } else if (repeat && cooled) {
            // Second underrun inside the window (Apple parity, a7cb5d9): the
            // old rejoin seeked backward into the local window and replayed
            // video the viewer had already watched. Hold at the playhead
            // instead until the learned hold-back is buffered, through the
            // same gate and timeout, and only ever resume forward. Reset the
            // repeat window so a third underrun goes through the normal gate.
            lastRejoinAtMs = now
            lastLiveUnderrunAtMs = 0L
            val gapTarget = tracer.worstGapMs().coerceAtLeast(0L) * 3L / 2L + RESUME_GATE_HEADROOM_MS
            repeatHoldTargetMs = minOf(REJOIN_MAX_BACK_MS, maxOf(learnedHoldBackMs().toLong(), gapTarget))
            Log.i(
                TAG,
                "[AVP-NUDGE] repeat stall: holding at the playhead until ${repeatHoldTargetMs} ms buffered " +
                    "(no backward seek), timeout ${RESUME_GATE_TIMEOUT_MS} ms",
            )
            armResumeGate("repeat $reason", skipRateCheck = true)
            return
        }
        repeatHoldTargetMs = 0L
        armResumeGate(reason)
    }

    /** Deeper gate target for a repeat-stall hold, or 0 for the normal gate. */
    private var repeatHoldTargetMs = 0L

    /** Arm (or re-arm) the gate. Safe to call repeatedly: an already-held gate
     *  simply keeps holding, and its target is re-read every watchdog tick so a
     *  hold-back learned during the hold raises the bar it must clear. */
    private fun armResumeGate(reason: String, skipRateCheck: Boolean = false) {
        if (resumeGateActive) return
        if (!resumeGateEligible()) return
        val p = player ?: return
        if (inSwitchWindow()) {
            // The next switch drops whatever this hold would release onto
            // (ResumeGatePolicy switch window rule). Defer one full hold to
            // the moment the window closes.
            resumeGatePeakTargetMs = ResumeGatePolicy.effectiveTarget(resumeGateTargetMs(), resumeGatePeakTargetMs)
            if (!postSwitchHoldPending) {
                Log.i(
                    TAG,
                    "[HOLDBACK] resume gate deferred ch=$currentChannelId reason=$reason: switch window open " +
                        "for up to ${switchWindow.closesByMs() - SystemClock.elapsedRealtime()}ms; one hold to " +
                        "${resumeGatePeakTargetMs}ms when it closes",
                )
            }
            postSwitchHoldPending = true
            return
        }
        // A feed gaining media time slower than the wall clock is starved
        // upstream, not bursty: there is no burst coming to refill the cushion,
        // so a gate would just sit there until the fuse blows.
        // The repeat-stall path used to skip this check (skipRateCheck), and
        // held 15.5 s on a 0.68x feed (Streamer, 2026-11-07). It now goes
        // through the same check; the flag only tags the log line.
        val ratio = tracer.feedMediaRatio()
        val target = ResumeGatePolicy.effectiveTarget(resumeGateTargetMs(), resumeGatePeakTargetMs)
        val ahead = bufferedAheadMs(p)
        if (ratio != null && ratio < ResumeGatePolicy.MEDIA_RATIO_MIN && target > 0L && ahead < target) {
            resumeGatePeakTargetMs = 0L
            Log.i(
                TAG,
                "[HOLDBACK] resume gate skipped: upstream rate ${"%.2f".format(ratio)} " +
                    "below ${ResumeGatePolicy.MEDIA_RATIO_MIN} (${if (skipRateCheck) "repeat" else "first"} stall, $reason)",
            )
            return
        }
        if (!ResumeGatePolicy.shouldArm(ahead, target, ratio, repeat = skipRateCheck)) {
            resumeGatePeakTargetMs = 0L
            return
        }
        resumeGateActive = true
        resumeGatePeakTargetMs = target
        resumeGateArmedAtMs = SystemClock.elapsedRealtime()
        resumeGateLoggedTargetMs = target
        Log.i(
            TAG,
            "[HOLDBACK] resume gate armed ch=$currentChannelId reason=$reason: " +
                "hold until ${target}ms buffered ahead (have ${ahead}ms, " +
                "worst gap ${tracer.worstGapMs()}ms, upstream rate " +
                "${ratio?.let { "%.2f".format(it) } ?: "n/a"}, " +
                "timeout ${RESUME_GATE_TIMEOUT_MS}ms)",
        )
        p.playWhenReady = false
    }

    /** A running hold met a switch start: keep holding (ResumeGatePolicy
     *  switch window rule) instead of releasing onto a buffer the switch is
     *  about to drop. Release then waits for the window to close and the
     *  target to be met, bounded by the hard timeout from the original arm. */
    private fun extendResumeGateForSwitch(reason: String) {
        if (!resumeGateActive) return
        Log.i(
            TAG,
            "[HOLDBACK] resume gate extended ch=$currentChannelId: $reason; holding until the switch " +
                "window closes and ${resumeGatePeakTargetMs}ms is buffered " +
                "(held ${SystemClock.elapsedRealtime() - resumeGateArmedAtMs}ms of ${RESUME_GATE_TIMEOUT_MS}ms)",
        )
        player?.playWhenReady = false
    }

    /** Release the gate and let playback run. */
    private fun releaseResumeGate(reason: String) {
        postSwitchHoldPending = false
        if (!resumeGateActive) {
            resumeGatePeakTargetMs = 0L
            return
        }
        val p = player
        Log.i(TAG, "[HOLDBACK] resume gate released ch=$currentChannelId: $reason")
        // Flag stays true across the assignment so onPlayWhenReadyChanged still
        // treats this as gate traffic and not a user resume.
        p?.playWhenReady = true
        resumeGateActive = false
        resumeGateArmedAtMs = 0L
        resumeGateLoggedTargetMs = 0L
        resumeGatePeakTargetMs = 0L
        repeatHoldTargetMs = 0L
    }

    /** Buffered media ahead of the playhead, the quantity the gate measures. */
    private fun bufferedAheadMs(p: ExoPlayer): Long {
        val buffered = p.bufferedPosition
        if (buffered == C.TIME_UNSET) return 0L
        return (buffered - p.currentPosition).coerceAtLeast(0L)
    }

    /** Drive the armed gate from the 1 s watchdog poll. */
    private fun tickResumeGate(p: ExoPlayer, now: Long) {
        val windowOpen = inSwitchWindow()
        if (!resumeGateActive) {
            if (postSwitchHoldPending && windowOpen) {
                resumeGatePeakTargetMs = ResumeGatePolicy.effectiveTarget(resumeGateTargetMs(), resumeGatePeakTargetMs)
            } else if (ResumeGatePolicy.shouldArmAfterSwitch(postSwitchHoldPending, windowOpen, resumeGateActive)) {
                postSwitchHoldPending = false
                if (resumeGateEligible()) {
                    Log.i(TAG, "[HOLDBACK] switch window closed ch=$currentChannelId; arming the deferred hold")
                    armResumeGate("post-switch")
                } else {
                    resumeGatePeakTargetMs = 0L
                }
            }
            return
        }
        if (!resumeGateEligible()) {
            releaseResumeGate("session changed")
            return
        }
        val target = ResumeGatePolicy.effectiveTarget(resumeGateTargetMs(), resumeGatePeakTargetMs)
        resumeGatePeakTargetMs = target
        if (target > resumeGateLoggedTargetMs) {
            Log.i(
                TAG,
                "[HOLDBACK] resume gate target raised ${resumeGateLoggedTargetMs}ms -> ${target}ms " +
                    "ch=$currentChannelId (worst gap ${tracer.worstGapMs()}ms)",
            )
            resumeGateLoggedTargetMs = target
        }
        checkResumeGateRelease(p, now, target)
    }

    /** Release the gate the moment the policy says so: target reached, feed
     *  starved, or hard timeout. Runs on every 1 s watchdog tick, which is not
     *  gated by the switch window, so a hold also ends mid-switch. */
    private fun checkResumeGateRelease(
        p: ExoPlayer,
        now: Long,
        target: Long = ResumeGatePolicy.effectiveTarget(resumeGateTargetMs(), resumeGatePeakTargetMs),
    ) {
        if (!resumeGateActive) return
        val ahead = bufferedAheadMs(p)
        val heldMs = now - resumeGateArmedAtMs
        val ratio = tracer.feedMediaRatio()
        when (ResumeGatePolicy.releaseOnTick(
            ahead, target, ratio, heldMs, RESUME_GATE_TIMEOUT_MS, inSwitchWindow = inSwitchWindow(),
        )) {
            ResumeGatePolicy.Release.TARGET_REACHED ->
                releaseResumeGate("buffered ${ahead}ms >= target ${target}ms after ${heldMs}ms")
            ResumeGatePolicy.Release.FEED_STARVED ->
                releaseResumeGate(
                    "upstream rate ${"%.2f".format(ratio)} below ${ResumeGatePolicy.MEDIA_RATIO_MIN} " +
                        "after ${heldMs}ms (${ahead}ms of ${target}ms); a starved feed cannot refill, resuming",
                )
            ResumeGatePolicy.Release.TIMEOUT ->
                releaseResumeGate(
                    "hard timeout ${RESUME_GATE_TIMEOUT_MS}ms reached with only ${ahead}ms " +
                        "of ${target}ms buffered; resuming anyway",
                )
            null -> Unit
        }
    }

    /** Drop the gate without touching playWhenReady (viewer pause). */
    private fun clearResumeGateSilently() {
        Log.i(TAG, "[HOLDBACK] resume gate cleared: viewer pause ch=$currentChannelId")
        resumeGateActive = false
        resumeGateArmedAtMs = 0L
        resumeGateLoggedTargetMs = 0L
        resumeGatePeakTargetMs = 0L
        postSwitchHoldPending = false
        repeatHoldTargetMs = 0L
    }

    private val watchdogScope = CoroutineScope(Dispatchers.Main.immediate + SupervisorJob())
    private var watchdogJob: Job? = null
    private var lastPositionAdvanceAtMs = 0L
    private var lastKnownPositionMs = 0L
    // Byte-ingest progress, tracked separately from render position. A wedged
    // proxy read stalls BOTH; an honest re-buffer (slow network moment, weak
    // device starved by UI work) stalls position while bufferedPosition keeps
    // advancing -- and reloading an honestly-buffering stream only makes it
    // worse (Chromecast field report 2026-07-18: EPG-scroll jank -> 3 stale
    // reloads in 18s -> player wedged -> terminal NO-DATA give-up).
    private var lastKnownBufferedPositionMs = 0L
    private var lastBufferAdvanceAtMs = 0L

    // ---- stall resume gate (live) ----
    // Apple parity (2026-09-13): a bursty live feed (worst delivery gap 4.8-7 s)
    // stalled six times in two minutes because the player resumed with ~2 s
    // buffered and then crept back toward the live edge, so the very next
    // delivery gap starved it again. After a buffer-underrun rebuffer we now
    // HOLD playback (playWhenReady=false, which keeps the LoadControl filling)
    // until there is enough media ahead to ride the worst observed gap out.
    // Deliberately a gate and not a bigger global buffer: the steady bounds in
    // [acquireOrCreate] govern every channel, this only costs the channels that
    // actually burst, and only right after they stall.
    /** True while the gate is holding playback. Also suppresses the Live Rewind
     *  pause/resume plumbing in [onPlayWhenReadyChanged]: this is not a user pause. */
    private var resumeGateActive = false
    /** elapsedRealtime the current gate was armed at (hard-timeout clock). */
    private var resumeGateArmedAtMs = 0L
    /** Last target logged, so a rising target logs once instead of every tick. */
    private var resumeGateLoggedTargetMs = 0L
    /** Highest target seen for the running or deferred hold; never shrinks
     *  until the hold ends (ResumeGatePolicy switch window rule). */
    private var resumeGatePeakTargetMs = 0L
    /** A hold was wanted inside a switch window; arm it once the window closes. */
    private var postSwitchHoldPending = false
    /** maxBufferMs the live LoadControl was built with. The gate can never wait
     *  for more media than the load control is willing to hold, so the target is
     *  clamped to just under it (a raised hold-back past this bound only takes
     *  full effect on the next tune, which rebuilds the player). */
    private var builtMaxBufferMs = 0

    /** True while this holder owns the "Reconnecting..." status published for a
     *  live ingest stall, so it only ever clears a line it set itself. */
    private var ingestStallStatusShown = false
    /** True while the internal starving signal ([isLiveIngestStalled] shape) is
     *  up. Logged only; it never drives UI on its own. */
    private var liveStarving = false
    /** Stall overlay position probe: the last playhead seen by the stall block
     *  and when it last moved. Separate from the heal clocks below so the
     *  overlay never depends on their early-outs. */
    private var stallProbePositionMs = -1L
    private var stallProbeAdvanceAtMs = 0L
    /** When playback last became commanded to run (playWhenReady and READY),
     *  0 while it is not; the frozen clock never starts before it. */
    private var stallRunningSinceMs = 0L

    /** Stamps a "playback should now be running" transition for the stall
     *  overlay, so a playhead that has not had time to move yet is not called
     *  frozen (Streamer 2026-12-13: Reconnecting flashed 200 to 470 ms after
     *  READY with 4.5 to 14 s buffered and bytes arriving). */
    private fun noteStallRunningBaseline() {
        val p = player ?: return
        stallRunningSinceMs =
            if (p.playWhenReady && p.playbackState == Player.STATE_READY) SystemClock.elapsedRealtime() else 0L
    }

    /** Milliseconds since the live buffer last grew (ingest freshness).
     *  GH #82: the Dispatcharr status follower must not declare a session
     *  dead while bytes are still arriving. */
    fun ingestAgeMs(): Long =
        if (lastBufferAdvanceAtMs == 0L) Long.MAX_VALUE
        else minOf(SystemClock.elapsedRealtime() - lastBufferAdvanceAtMs, tracer.feedSinceTune().second)

    /** Media the player still has ahead of the playhead, in ms. */
    fun bufferAheadMs(): Long {
        val p = player ?: return 0L
        return (p.bufferedPosition - p.currentPosition).coerceAtLeast(0L)
    }

    /**
     * The internal live "starving" predicate, used by the Dispatcharr
     * follow-poller's dead-session rule (and logged by the watchdog). It does
     * NOT drive the "Reconnecting" overlay, which waits for a real playback
     * stall (rebuffer, frozen playhead, or empty buffer). The PLAYER
     * is starving, not merely the socket quiet. True when there is under
     * [STALL_BUFFER_AHEAD_MS] of media ahead AND either ingest has been silent
     * for [INGEST_STALL_STATUS_MS] or the player is sitting in BUFFERING while
     * it wants to play. Must be called on the main thread.
     */
    fun isLiveIngestStalled(): Boolean {
        val p = player ?: return false
        if (bufferAheadMs() >= STALL_BUFFER_AHEAD_MS) return false
        return ingestAgeMs() >= INGEST_STALL_STATUS_MS ||
            (p.playWhenReady && p.playbackState == Player.STATE_BUFFERING)
    }
    // When the watchdog tick itself arrives late, the MAIN THREAD was blocked
    // (the scope is Main.immediate) -- staleness accrued during that hang is
    // evidence of UI jank, not of a dead stream.
    private var lastWatchdogTickAtMs = 0L
    private var lastForcedReloadAtMs = 0L
    // Armed only once the stream reaches steady playback (iOS
    // hasReachedPlaybackRestartForStream) so a slow cold-start probe is never
    // mistaken for a wedge. Backed by an observable flow so the live
    // follow-poller (PlayerScreen) can gate itself ON only while steady,
    // keeping it mutually exclusive with the cold-start no-data watchdog.
    private val _reachedSteadyPlayback = MutableStateFlow(false)
    val reachedSteadyPlayback: StateFlow<Boolean> = _reachedSteadyPlayback.asStateFlow()
    private var hasReachedPlaybackRestart: Boolean
        get() = _reachedSteadyPlayback.value
        set(value) { _reachedSteadyPlayback.value = value }
    private var consecutiveReloads = 0
    // Last foreground play() args, replayed by the watchdog to reload the same url.
    private var lastPlayUrl: String? = null
    private var lastPlayTitle: String? = null
    private var lastPlaySubtitle: String? = null
    private var lastPlayArtworkUri: android.net.Uri? = null
    // GH #27: DRM args ride along so watchdog re-primes keep the keys.
    private var lastPlayDrmType: String? = null
    private var lastPlayDrmKey: String? = null
    // Thresholds carried over from the iOS watchdog (6s stale / 5s cooldown).
    private val staleReloadThresholdMs = 6_000L
    private val reloadCooldownMs = 5_000L
    private val watchdogPollMs = 1_000L
    private val maxConsecutiveReloads = 3

    // ---- stream switch follow + single re-prime (manual Switch Stream, follow-poller, LAN/WAN) ----
    private val reprimeMutex = Mutex()
    @Volatile private var reprimeInFlight = false
    /** True while a switch follow or re-prime is mid-flight; the follow-poller parks on it. */
    val isReprimeInFlight: Boolean get() = reprimeInFlight

    /** Bumped by every [playUrl]. A switch follow that sees it move knows some
     *  other path (watchdog, error reload, 503 backoff) already re-primed. */
    @Volatile private var primeGeneration = 0L

    /** Read-only view of [primeGeneration] for the follow-poller: a deferred
     *  follow that sees it move knows the connection was reopened meanwhile. */
    val currentPrimeGeneration: Long get() = primeGeneration

    /**
     * GH #117 (FrankieBBBB, Shield): a kept-connection follow that lands while
     * a 503 quick retry is pending, or right after its re-prime reopened the
     * source (IDLE, or BUFFERING with nothing buffered), crashed
     * ExoPlayer:Playback with IllegalStateException. True while following now
     * is unsafe; the follow-poller defers and re-arms once this clears. Main thread.
     */
    fun isFollowUnsafe(): Boolean {
        if (stoppingRetryJob?.isActive == true) return true
        val p = player ?: return true
        return when (p.playbackState) {
            Player.STATE_IDLE -> true
            Player.STATE_BUFFERING -> bufferedAheadMs(p) <= 0L
            else -> false
        }
    }

    /** The live raw-TS source currently primed, wrapped so a stream switch can
     *  hard-switch onto the new stream on the same connection. Main thread. */
    private var switchSkipSource: SwitchSkipMediaSource? = null

    /** Until this elapsedRealtime, an underrun right after a switch jump does
     *  not arm the resume gate: the jump leaves a thin cushion by design and
     *  the next burst is already loading. */
    private var switchJumpGraceUntilMs = 0L

    /** Until this elapsedRealtime a stream switch is settling: Dispatcharr may
     *  still be connecting the new upstream (JayK: ~20 s of silence while the
     *  provider retried). A same-channel reopen in that window hits
     *  stream_limit before the server notices the old socket close, stops the
     *  channel and restarts it on the default stream. So only a player error
     *  (or the follow-poller's confirmed dead session) may reopen in it. */
    private val switchWindow = ResumeGatePolicy.SwitchWindow()
    /** Last position seen by [noteSwitchWindowTick]; -1 = none. */
    private var switchWindowLastPosMs = -1L

    private fun inSwitchWindow(): Boolean = switchWindow.isOpen(SystemClock.elapsedRealtime())

    /** Opens or re-arms the switch window (ResumeGatePolicy.SwitchWindow).
     *  [boundaryMs] is the buffered end now, so the old buffer playing out is
     *  not taken as the new source's first frame; null when the player is
     *  being re-prepared onto a new timeline. */
    private fun openSwitchWindow(nowMs: Long, boundaryMs: Long?, why: String) {
        val opened = switchWindow.noteSwitch(nowMs, boundaryMs, resetBoundary = boundaryMs == null)
        switchWindowLastPosMs = -1L
        if (opened) Log.i(TAG, "[SWITCH] switch window opened ($why, boundary ${boundaryMs ?: "none"}ms)")
    }

    /** Watchdog tick: records the new source's first rendered frame. */
    private fun noteSwitchWindowTick(p: ExoPlayer, nowMs: Long) {
        if (switchWindow.lastSwitchAtMs == null) return
        val pos = p.currentPosition
        val advanced = switchWindowLastPosMs >= 0L && pos > switchWindowLastPosMs && p.isPlaying
        switchWindowLastPosMs = pos
        if (switchWindow.noteTick(nowMs, pos, advanced)) {
            Log.i(
                TAG,
                "[SWITCH] new source first frame at ${pos}ms +${nowMs - (switchWindow.lastSwitchAtMs ?: nowMs)}ms " +
                    "after the last switch; window closes in ${ResumeGatePolicy.SWITCH_SETTLE_AFTER_FIRST_FRAME_MS}ms",
            )
        }
    }

    /** Wrap a freshly built live source for [followStreamSwitch]. Non raw-TS
     *  sources pass through untouched. */
    private fun wrapForSwitchSkip(url: String, source: MediaSource): MediaSource {
        releaseAudioHold("source rebuilt")
        if (!isRawTsUrl(url)) {
            switchSkipSource = null
            return source
        }
        return SwitchSkipMediaSource(source).also { switchSkipSource = it }
    }

    // ---- same-channel reopen 503 quick retry ----
    // JayK (Dispatcharr log): on a same-channel reconnect the server may still
    // count the old client (it has not noticed the close yet), so at
    // stream_limit 1 it terminates that one, the channel stops (shutdown delay
    // 0) and our new request is answered 503 ("became unavailable during
    // setup" / "Channel is stopping"). One quick retry once the server has
    // settled usually lands; only then does the normal 503 handling run.
    private var lastReopenUrl: String? = null
    private var lastReopenChannelId: String? = null
    private var sameChannelReopenAtMs = 0L
    private var sameChannelQuickRetryUsed = false

    /** Record a source (re)open. Same channel (id or url) stamps the reopen
     *  time; a different channel clears it and the quick retry budget. */
    private fun noteSourceOpen(url: String, channelId: String?) {
        val same = url == lastReopenUrl || (channelId != null && channelId == lastReopenChannelId)
        if (same) {
            sameChannelReopenAtMs = SystemClock.elapsedRealtime()
        } else {
            sameChannelReopenAtMs = 0L
            sameChannelQuickRetryUsed = false
        }
        lastReopenUrl = url
        if (channelId != null) lastReopenChannelId = channelId
    }

    /**
     * Re-prime [url] on ONE connection: [playUrl] retires the old source's
     * Calls on the playback looper before the new source's loader opens, so
     * the two sockets never overlap. Dispatcharr counts every live GET
     * against user.stream_limit, and a second concurrent GET (the old
     * keepalive) made it terminate the player's connection at limit 1, stop
     * the channel, and restart it on the default stream, undoing the switch.
     *
     * Serialised via [reprimeMutex] and gated on the shared [reloadCooldownMs]
     * (same window the stall watchdog uses) UNLESS [bypassCooldown].
     * Returns true if the re-prime ran.
     */
    suspend fun reprime(
        url: String,
        title: String? = null,
        subtitle: String? = null,
        artworkUri: android.net.Uri? = null,
        bypassCooldown: Boolean = false,
        reason: String = "re-prime",
    ): Boolean = reprimeMutex.withLock {
        val now = SystemClock.elapsedRealtime()
        // A notice owns the screen (limit refusal or repeated clean end): only
        // the user's Retry or a channel change may reopen the connection.
        if (_connectionLimit.value != null) {
            Log.i(TAG, "[RECOVER] re-prime skipped (reason=$reason): notice showing, waiting for Retry")
            return@withLock false
        }
        // The dead session that follows a clean end IS that end: let the
        // clean-end backoff own the reconnect instead of re-priming now.
        if (reason.startsWith("dead session") &&
            withContext(Dispatchers.Main) { onLiveCleanEnd(reason) }
        ) {
            return@withLock false
        }
        if (!bypassCooldown && now - lastForcedReloadAtMs < reloadCooldownMs) {
            Log.i(TAG, "[FOLLOW] re-prime skipped (within ${reloadCooldownMs}ms cooldown)")
            return@withLock false
        }
        reprimeInFlight = true
        try {
            singleReprimeLocked(url, title, subtitle, artworkUri, reason)
            true
        } finally {
            reprimeInFlight = false
        }
    }

    private suspend fun singleReprimeLocked(
        url: String,
        title: String?,
        subtitle: String?,
        artworkUri: android.net.Uri?,
        reason: String,
    ) {
        lastForcedReloadAtMs = SystemClock.elapsedRealtime()
        tracer.recover(reason)
        withContext(Dispatchers.Main) { primeUrl(url, title, subtitle, artworkUri) }
    }

    /** The running post-switch watch; a newer switch replaces it. */
    private var switchWatchJob: Job? = null

    // The upstream (Dispatcharr status url) the latest follow targeted, for the
    // proxy url it ran on. A manual switch followed by the follow-poller seeing
    // the same status change used to follow twice, and the second skip dropped
    // NEW-stream media (Nothing Phone 2026-09-15).
    @Volatile private var followTarget: String? = null
    @Volatile private var followTargetProxyUrl: String? = null
    @Volatile private var followTargetAtMs = 0L

    /** True when [target] on [proxyUrl] is the stream a follow is already
     *  watching, or was followed within the switch window. The follow-poller
     *  adopts such a status change as its baseline without following again. */
    fun isFollowingTarget(proxyUrl: String, target: String): Boolean =
        target == followTarget && proxyUrl == followTargetProxyUrl &&
            (switchWatchJob?.isActive == true ||
                SystemClock.elapsedRealtime() - followTargetAtMs < SWITCH_WINDOW_MS)

    /**
     * Follow a Dispatcharr upstream switch (manual change_stream, WebUI switch,
     * or server failover) WITHOUT touching the connection. Dispatcharr swaps
     * the upstream in place on the same socket and resets its buffer, so the
     * new stream's bytes arrive on the player's existing GET. The old stream's
     * buffered samples are dropped once new data is queued (see
     * [SwitchSkipMediaSource]); otherwise they simply play out.
     *
     * NEVER reopens the connection (JayK 2026-09-15: a provider that took 30 s
     * to connect the new upstream turned the old no-progress re-prime into a
     * stream_limit teardown and a restart on the default stream). While the
     * new upstream is silent the switch window stays open, so the watchdog
     * shows Reconnecting and waits. The only reopen triggers left are a fatal
     * player error and the follow-poller's confirmed dead session; neither is
     * blocked here, because the watch runs detached and does not mark a
     * re-prime in flight.
     *
     * [title], [subtitle], [artworkUri] and [bypassCooldown] are kept for the
     * call sites; nothing here re-primes any more. Returns true when the watch
     * started, false when there is no live player to follow.
     */
    @Suppress("UNUSED_PARAMETER")
    suspend fun followStreamSwitch(
        url: String,
        title: String? = null,
        subtitle: String? = null,
        artworkUri: android.net.Uri? = null,
        bypassCooldown: Boolean = false,
        /** The Dispatcharr status url being switched to; repeats for it are ignored. */
        targetStreamUrl: String? = null,
        /** The target stream's stream_stats.video_codec, when Dispatcharr probed it. */
        targetVideoCodec: String? = null,
    ): Boolean = withContext(Dispatchers.Main) {
        if (targetStreamUrl != null && isFollowingTarget(url, targetStreamUrl)) {
            Log.i(TAG, "[SWITCH] already following this stream; ignoring repeat follow")
            return@withContext true
        }
        if (targetStreamUrl != null) {
            followTarget = targetStreamUrl
            followTargetProxyUrl = url
            followTargetAtMs = SystemClock.elapsedRealtime()
        }
        val p = player
        if (p == null || isTimeshifting) {
            Log.i(TAG, "[SWITCH] no live player to follow; nothing to do")
            return@withContext false
        }
        // GH #117: never request a skip on a source that a 503 quick retry is
        // about to replace or has just reopened. The reopen already carries the
        // new upstream, so there is no old buffer to drop.
        if (isFollowUnsafe()) {
            Log.i(TAG, "[SWITCH] player recovering (state=${p.playbackState}, quick retry pending=${stoppingRetryJob?.isActive == true}); no kept-connection skip")
            openSwitchWindow(SystemClock.elapsedRealtime(), null, "follow while recovering")
            return@withContext true
        }
        // A known codec type change never rides the kept connection: the
        // decoder swap would happen in place (see sequentialCodecRebuild).
        // Unknown target codec: keep the connection; the PMT check catches it.
        val currentMime = p.videoFormat?.sampleMimeType
        if (CodecChangeRule.switchPlan(currentMime, targetVideoCodec) == CodecChangeRule.SwitchPlan.SEQUENTIAL) {
            sequentialCodecRebuild(CodecChangeRule.familyOf(currentMime), CodecChangeRule.familyOf(targetVideoCodec))
            return@withContext true
        }
        val startAt = SystemClock.elapsedRealtime()
        val startGen = primeGeneration
        val startPos = p.currentPosition
        val startBuffered = p.bufferedPosition
        Log.i(TAG, "[SWITCH] kept connection (buffered ahead ${startBuffered - startPos}ms at switch)")
        openSwitchWindow(startAt, startBuffered, "follow")
        // Drop the old stream's buffered samples as soon as new data is queued,
        // instead of playing them out. Any failure leaves the old buffer to play.
        val src = switchSkipSource
        val skipRequested = src != null && src.requestSkip(
            android.os.Handler(p.playbackLooper),
            android.os.Handler(android.os.Looper.getMainLooper()),
            minNewDataMs = SWITCH_SKIP_MIN_NEW_DATA_MS,
            timeoutMs = SWITCH_SKIP_TIMEOUT_MS,
        ) { result -> onSwitchSkipResult(result) }
        if (!skipRequested) Log.i(TAG, "[SWITCH] old buffer skip unavailable; playing it out")
        switchWatchJob?.cancel()
        switchWatchJob = watchdogScope.launch {
            var lastPos = startPos
            var lastMoveAt = startAt
            var lastWaitLogAt = 0L
            var resetRequested = false
            while (isActive) {
                delay(SWITCH_POLL_MS)
                val now = SystemClock.elapsedRealtime()
                val pl = player
                if (pl == null || primeGeneration != startGen || isTimeshifting || lastPlayUrl != url) {
                    Log.i(TAG, "[SWITCH] another path took over the player; ending watch")
                    return@launch
                }
                val pos = pl.currentPosition
                // A user pause is not a stuck switch.
                if (pos != lastPos || !pl.playWhenReady) { lastPos = pos; lastMoveAt = now }
                if (pos > startBuffered + SWITCH_PAST_BUFFER_MS && now - lastMoveAt < SWITCH_POLL_MS * 4) {
                    Log.i(TAG, "[SWITCH] playback resumed on new stream after ${now - startAt}ms")
                    return@launch
                }
                if (now - lastMoveAt >= SWITCH_NO_PROGRESS_MS) {
                    // Dispatcharr is still connecting the new upstream and fails
                    // over (or ends the session) on its own; keep the window open
                    // so no silence heal reopens the channel meanwhile.
                    openSwitchWindow(now, pl.bufferedPosition, "no progress on new upstream")
                    // Bytes are arriving, so the new upstream IS flowing; the
                    // extractor just cannot use them (changed PIDs, foreign
                    // timeline). Re-prime the extractor chain once.
                    if (!resetRequested && tracer.feedSinceTune().second < SERVER_SWITCH_BYTES_FLOWING_MS) {
                        resetRequested = true
                        currentSplice?.request("nosamples")
                    }
                    if (lastWaitLogAt == 0L) {
                        Log.i(TAG, "[SWITCH] waiting for new upstream (no reload) ${(now - startAt) / 1000}s")
                        lastWaitLogAt = now
                    } else if (now - lastWaitLogAt >= SWITCH_WAIT_LOG_MS) {
                        Log.i(TAG, "[SWITCH] still waiting for new upstream ${(now - startAt) / 1000}s")
                        lastWaitLogAt = now
                    }
                }
            }
        }
        true
    }

    // ---- post-jump audio hold ----
    // AMD 2026-09-16: on a jump the audio renderer plays the new stream from
    // any point, while the video decoder needs its first keyframe to arrive and
    // decode. That gap is exactly the reported "audio switched, picture frozen".
    // Mute (never pause: the picture holds on the last frame and the buffer
    // keeps draining normally) until the video renderer actually renders a
    // frame, bounded by SWITCH_AUDIO_HOLD_MS.
    private var switchAudioHoldVolume: Float? = null
    private var switchAudioHoldJob: Job? = null
    private var switchAudioHoldAtMs = 0L

    private fun renderedVideoFrames(): Long =
        player?.videoDecoderCounters?.let { it.renderedOutputBufferCount.toLong() } ?: -1L

    private fun holdAudioForFirstVideoFrame() {
        val p = player ?: return
        if (switchAudioHoldVolume != null) return
        val baseline = renderedVideoFrames()
        if (baseline < 0L) return // no video renderer: nothing to wait for
        switchAudioHoldVolume = p.volume
        switchAudioHoldAtMs = SystemClock.elapsedRealtime()
        p.volume = 0f
        switchAudioHoldJob?.cancel()
        switchAudioHoldJob = watchdogScope.launch {
            while (isActive) {
                delay(SWITCH_AUDIO_HOLD_POLL_MS)
                val now = SystemClock.elapsedRealtime()
                if (player == null || renderedVideoFrames() > baseline) {
                    releaseAudioHold("first video frame")
                    return@launch
                }
                if (now - switchAudioHoldAtMs >= SWITCH_AUDIO_HOLD_MS) {
                    releaseAudioHold("timeout, leaving it to stall recovery")
                    return@launch
                }
            }
        }
    }

    /** Main thread. Restores the volume the hold muted; a no-op otherwise. */
    private fun releaseAudioHold(reason: String) {
        val v = switchAudioHoldVolume ?: return
        switchAudioHoldVolume = null
        switchAudioHoldJob?.cancel()
        switchAudioHoldJob = null
        player?.volume = v
        Log.i(
            TAG,
            "[SWITCH] audio hold released after " +
                "${SystemClock.elapsedRealtime() - switchAudioHoldAtMs}ms ($reason)",
        )
    }

    /** Main thread: outcome of a [SwitchSkipMediaSource] skip. */
    private fun onSwitchSkipResult(result: SwitchSkipMediaSource.Result) {
        when (result) {
            is SwitchSkipMediaSource.Result.Jumped -> {
                Log.i(
                    TAG,
                    "[SWITCH] jumped to new stream at boundary +${result.boundaryOffsetMs}ms " +
                        "(dropped ${result.droppedMs}ms old buffer)",
                )
                switchJumpGraceUntilMs = SystemClock.elapsedRealtime() + SWITCH_JUMP_GRACE_MS
                holdAudioForFirstVideoFrame()
                // A running hold rides through the switch window (ResumeGatePolicy).
                extendResumeGateForSwitch("stream switch jump")
                lastPositionAdvanceAtMs = SystemClock.elapsedRealtime()
            }
            SwitchSkipMediaSource.Result.AlreadyPast ->
                Log.i(TAG, "[SWITCH] playhead already past the boundary; nothing to drop")
            is SwitchSkipMediaSource.Result.Abandoned -> {
                Log.i(TAG, "[SWITCH] old buffer skip abandoned (${result.reason}); playing it out")
                releaseAudioHold("skip abandoned")
            }
        }
    }

    // ---- black-screen (no-video-frame) net ----
    // The position poll above cannot see the field-reported black screen:
    // audio keeps currentPosition advancing while the video renderer never
    // draws a frame (Stream Info shows an active MediaCodec decoder and
    // state: playing over pure black; survives channel switches). Track the
    // FIRST rendered frame per primed stream; if steady playback runs this
    // long without one, heal: re-prime the url, then recreate the player
    // (fresh codec + fresh surface binding via the playerInstance flow).
    private var videoFrameRendered = false
    private var noFrameHealAttempts = 0
    private var streamPrimedAtMs = 0L
    // GH #178 (Z Fold 5, 2026-12-09): a tune while the app is in the
    // background (activity stopped, PiP denied, screen off) has no surface,
    // so no first frame can ever render. The no-frame net read that as a dead
    // surface, rebuilt twice, spent the budget, and looped Channel
    // Unavailable every ~14 s until the app was opened. The net only judges
    // while a visible surface exists, and its clock starts when one does.
    /** elapsedRealtime when the current visible surface was first seen by
     *  the watchdog; 0 while there is none. */
    private var surfaceLiveSinceMs = 0L
    /** Player position when [surfaceLiveSinceMs] was stamped. */
    private var surfaceLivePosMs = 0L
    /** [streamPrimedAtMs] of the prime whose no-surface skip was logged. */
    private var noSurfaceSkipLoggedForPrimeMs = -1L

    /** True when a first frame is expected: an app activity is started and
     *  the player holds a surface. Media3 reports 0x0 once the bound
     *  SurfaceView's surface is destroyed (activity stopped) or the output
     *  is cleared; an unknown size (a raw Surface) counts as present. */
    private fun surfaceExpectedToRender(p: Player): Boolean {
        val size = p.surfaceSize
        return size.width != 0 && size.height != 0 && isAppStarted()
    }
    // A healthy stream renders its first frame well under 1s after READY, and
    // field logs show users abandon a black screen in seconds (one closed the
    // player 7.8s in, 200ms before the original 8s trigger). 5s keeps a wide
    // margin over normal startup while healing before the user gives up.
    private val noVideoFrameThresholdMs = 5_000L
    // ---- cold-start no-data net (never-started stream) ----
    // A dead Dispatcharr upstream / proxy locked on a dead stream delivers ZERO
    // bytes, so the player never leaves STATE_BUFFERING, never reaches READY,
    // and every heal above (all gated on hasReachedPlaybackRestart) stays
    // disarmed -> black screen forever (field: 57s+ and counting). This is the
    // Android analog of iOS's libmpv network-timeout=30. After this long with no
    // bytes since prime we reconnect ONCE (a fresh GET to the same proxy url,
    // which also lets Dispatcharr re-select a live stream), then surface
    // "unavailable" instead of hanging.
    private val noDataStartupThresholdMs = 15_000L
    // Issue #17: for a LIVE Dispatcharr channel whose top source is dead, the
    // proxy fails that source over to a working one SERVER-SIDE on the same open
    // connection (~20-40s: MAX_RETRIES x CONNECTION_TIMEOUT + health monitor).
    // libmpv survives the silent gap on iOS via network-timeout=30 + deep cache;
    // ExoPlayer must be given the same patience or its 30s read timeout tears the
    // connection down and shows "Channel unavailable" before the waterfall
    // completes. So live gets a longer read timeout (kept ABOVE the ceiling) and
    // a longer no-data ceiling; and for live we DON'T reconnect at the ceiling (a
    // fresh GET would only abandon the connection the proxy is still advancing
    // on) -- if nothing arrived by then the whole channel is dead.
    private val liveNoDataStartupThresholdMs = 50_000L
    private val liveReadTimeoutMs = 55_000
    /** Read timeout for the CURRENT live tune's ingest: [liveReadTimeoutMs], or
     *  [LiveStreamFailover.WALK_INGEST_TIMEOUT_MS] when the tune can walk
     *  member streams (Apple parity 5267c55). Read per call by the live
     *  client's interceptor. */
    @Volatile private var liveIngestReadTimeoutMs = liveReadTimeoutMs
    /** True while the current live tune can walk member streams. */
    @Volatile private var liveTuneCanWalk = false
    private var noDataHealAttempts = 0
    /** Same-url retries already spent on a "Channel is stopping" 503 this tune.
     *  Reset by [resetWatchdogStateForNewStream] like every other heal budget. */
    private var stoppingRetries = 0
    /** When the CURRENT run of "Channel is stopping" 503s began, so the wait is
     *  capped by [Dispatcharr503.STOPPING_BUDGET_MS] of wall clock rather than
     *  by a retry count. 0 = no run in progress. */
    private var stoppingFirstAtMs = 0L
    /** The url whose 503 [handleLive503] most recently acted on, with when. A
     *  single 503 reaches us twice (the load error, then the terminal player
     *  error it becomes); the second arrival must not start a second retry or
     *  a second failover step. */
    private var live503HandledKey: String? = null
    private var live503HandledAtMs = 0L
    /** Whether that 503 left [handleLive503] owning recovery (a scheduled
     *  same-url retry). False means the generic ladder must still run. */
    private var live503OwnedRecovery = false
    /** Job holding the pending Retry-After wait, so a channel flip or teardown
     *  can cancel a retry that is no longer wanted. */
    private var stoppingRetryJob: Job? = null
    /** The server's verbatim 503 reason for the current tune. The unavailable
     *  overlay quotes it only when it came from the JSON `error` field and is
     *  safe to show ([PlaybackFailureCopy.serverCardText]); the log keeps it raw. */
    @Volatile private var serverReason: String? = null
    /** Whether [serverReason] came from the 503 body's JSON `error` field. */
    @Volatile private var serverReasonFromField = false
    /** Channel whose stream went Channel Unavailable, kept through the
     *  retries (which clear [streamUnavailable] while they reconnect) until
     *  it reaches READY. Keep Recent Channels Live never keeps it. */
    var failedChannelId: String?
        get() = _failedChannelId.value
        set(v) { _failedChannelId.value = v }
    private val _failedChannelId = MutableStateFlow<String?>(null)
    /** Observable [failedChannelId]: Radio Mode's card, sheet, and
     *  notification stay on Channel Unavailable until this clears. */
    val failedChannel: StateFlow<String?> = _failedChannelId.asStateFlow()

    /** Clears the failure once the stream is READY and playing again. */
    private fun clearFailureOnRecovery(why: String) {
        // A recovered stream starts the next outage's attempt count at 1.
        if (!_streamUnavailable.value) unavailableAutoRetryAttempts = 0
        // Playing again: an earlier media session pause no longer applies.
        pausedBySession = false
        val id = _failedChannelId.value ?: return
        if (_streamUnavailable.value) return
        _failedChannelId.value = null
        android.util.Log.i("AerioTV", "[RADIO] recovered $id ($why)")
    }

    private val _streamUnavailable = MutableStateFlow(false)
    /** True when a freshly-tuned live stream produced no data even after a
     *  reconnect, so the player UI can show "Channel unavailable" instead of an
     *  endless black screen. Cleared on the next [playUrl]. */
    val streamUnavailable: StateFlow<Boolean> = _streamUnavailable.asStateFlow()

    // ---- audio-only (radio) streams, GH AerioTV#90 ----
    // True once the current tune's tracks carry audio and NO video group at all
    // (a radio channel, or a declared-but-empty video PID that
    // AudioOnlyTrackGuard dropped). The player screen and the multiview tile
    // draw the channel logo instead of a black surface while it is set, and the
    // first audio playback stands in for the first video frame everywhere the
    // holder keys on one (stall watchdog, resume gate, tune trace).
    private val _audioOnly = MutableStateFlow(false)
    val audioOnly: StateFlow<Boolean> = _audioOnly.asStateFlow()

    /** Logo and title of the current tune, for the audio-only presentation. */
    val currentArtworkUri: android.net.Uri? get() = lastPlayArtworkUri
    val currentTitle: String? get() = lastPlayTitle

    private fun resetAudioOnly() {
        _audioOnly.value = false
    }

    private fun onTracksForAudioOnly(tracks: Tracks) {
        if (tracks.groups.isEmpty()) return
        val hasVideo = tracks.groups.any { it.type == C.TRACK_TYPE_VIDEO }
        val hasAudio = tracks.groups.any { it.type == C.TRACK_TYPE_AUDIO }
        val now = hasAudio && !hasVideo
        val key = currentChannelIdForRebuild ?: currentChannelId
        if (hasVideo) AudioOnlyChannelMemory.forget(key, "video track on this tune")
        // A Radio Mode cut is no evidence about the channel; only a normal
        // tune that ended audio-only teaches the memory.
        // A declared radio channel is no evidence either: the server's flag
        // already decides its start, so it never writes the memory.
        if (now && !radioVideoOff && !DeclaredRadioChannels.isFlagged(key)) AudioOnlyChannelMemory.remember(key)
        if (now == _audioOnly.value) return
        _audioOnly.value = now
        if (now) {
            Log.i(TAG, "[AUDIO-ONLY] detected: no video track ch=$currentChannelId")
            maybeAudioOnlyFirstFrame()
        }
    }

    /** First audio playback on an audio-only stream counts as the first frame. */
    private fun maybeAudioOnlyFirstFrame() {
        val p = player ?: return
        if (!_audioOnly.value || videoFrameRendered) return
        if (!p.isPlaying || p.playbackState != Player.STATE_READY) return
        videoFrameRendered = true
        noFrameHealAttempts = 0
        Log.i(
            TAG,
            "[AUDIO-ONLY] first audio rendered, treating as first frame ch=$currentChannelId " +
                "(+${SystemClock.elapsedRealtime() - streamPrimedAtMs}ms)",
        )
        tracer.onFirstFrame()
        maybeLogPressToAudio()
    }
    private val _lastErrorText = MutableStateFlow<String?>(null)
    /** Task #150: the most recent playback failure in user-showable form: the
     *  [PlaybackFailureCopy] sentence for its category plus its action (or a
     *  safe "Server: <reason>"). Never raw player, exception, or server text,
     *  so a screenshot of the card cannot expose the user's server; the raw
     *  detail goes to the log only ([lastErrorDetail]). Cleared on the next
     *  [playUrl]. */
    val lastErrorText: StateFlow<String?> = _lastErrorText.asStateFlow()
    private val _failureCategory = MutableStateFlow<FailureCategory?>(null)
    /** Category of [lastErrorText], for surfaces that pick their own copy
     *  (the catch-up card). Null while nothing failed. */
    val failureCategory: StateFlow<FailureCategory?> = _failureCategory.asStateFlow()
    /** Raw technical detail of the last failure (error code name + cause
     *  message, or the server's raw reason), for log lines only. */
    private var lastErrorDetail: String? = null
    /** HTTP status behind [failureCategory], when there was one ("(Error N)"). */
    @Volatile var failureHttpStatus: Int? = null
        private set

    /** Publishes a failure for display: the category's sentence and action
     *  (live, Radio Mode, and catch-up all say "channel"). */
    private fun publishFailure(category: FailureCategory, httpStatus: Int?, detail: String?) {
        lastErrorDetail = detail
        failureHttpStatus = httpStatus
        _failureCategory.value = category
        _lastErrorText.value = PlaybackFailureCopy.text(category, FailureNoun.CHANNEL, httpStatus)
    }

    private fun clearFailureText() {
        lastErrorDetail = null
        failureHttpStatus = null
        _failureCategory.value = null
        _lastErrorText.value = null
    }

    /** True when the device has an active network with validated internet,
     *  false when it has none, null when it cannot be read. */
    private fun isDeviceOnline(): Boolean? = deviceOnline(appContext)
    private val _connectionLimit = MutableStateFlow<DispatcharrConnectionLimit.Notice?>(null)
    /** Set when Dispatcharr refused the live / catch-up request with an exact
     *  connection-limit signal (see [DispatcharrConnectionLimit]). The player
     *  shows the notice with Retry; nothing retries automatically. Cleared by
     *  the next tune or [retryConnectionLimit]. */
    val connectionLimit: StateFlow<DispatcharrConnectionLimit.Notice?> = _connectionLimit.asStateFlow()
    /** Whether the tune the limit notice refused was a catch-up replay, so
     *  Retry re-tunes the archive and not the live channel. */
    private var connectionLimitWasCatchup = false
    /** The URL to replay when the unavailable overlay retries. Preserved by
     *  [markStreamUnavailable] BEFORE it calls [stop] (which nulls
     *  [lastPlayUrl]) - without this every [retryUnavailable] hit the
     *  `lastPlayUrl ?: return` guard and no-op'd, so the countdown cycled
     *  forever but never re-tuned and a returning server never recovered
     *  (Streamer field test 2026-07-12: Dispatcharr container killed then
     *  restarted, retry never reconnected). Cleared on a fresh [playUrl]. */
    private var reconnectUrl: String? = null

    /** Channel id of the stream [markStreamUnavailable] gave up on, preserved
     *  for the same reason as [reconnectUrl]: its [stop] nulls both channel
     *  ids, so the overlay retry used to re-prime with no id, the rebuild hook
     *  returned null, and every [STALL] line after the recovery read ch=null
     *  (phone log 2026-09-14 15:06:42 / 15:07:10, ESPN2 HD). */
    private var reconnectChannelId: String? = null

    // ---- Channel Unavailable auto-retry (GH AerioTV-Android#178) ----
    // The flat 5 s countdown used to live in the Channel Unavailable card's
    // LaunchedEffect. A stopped activity does not recompose, so with the app
    // in the background the countdown never ran and the channel stayed down
    // until the app came back to the front. The holder is process-scoped, so
    // the countdown lives here (Apple parity: PlayerSession owns it) and the
    // card, the TV chrome, and the Radio sheet only display it.

    /** The running countdown (one per holder). */
    private var unavailableRetryJob: Job? = null
    /** Bumped by every cancel, so a retry whose URL rebuild is still on the
     *  network cannot re-tune after the user ended or changed the session. */
    private var unavailableRetryGeneration = 0

    /** Which playback session this is. A tune, stop or destroy from outside
     *  the holder starts a new one; the holder's own recoveries do not. Each
     *  delayed recovery re-tune captures it before waiting and gives up when
     *  it changed (see [PlaybackSessionToken] for the four that needed it). */
    private val playbackSession = PlaybackSessionToken()

    /** A stop or destroy from outside the holder ends the session, and with
     *  it the rate-limit countdown: its retry used to fire after the player
     *  was closed, because only a new tune cleared the notice it checks. */
    private fun endSessionFromOutside() {
        playbackSession.begin()
        rateLimitJob?.cancel()
        rateLimitJob = null
        _connectionLimit.value = null
    }
    /** Auto retries fired in the current outage, for the log only. */
    private var unavailableAutoRetryAttempts = 0
    private val _unavailableRetryCountdown = MutableStateFlow(0)
    /** Seconds until the next automatic Channel Unavailable retry; 0 when
     *  none is pending (a retry is running, or nothing failed). */
    val unavailableRetryCountdown: StateFlow<Int> = _unavailableRetryCountdown.asStateFlow()

    private val _foregroundHoldForRetry = MutableStateFlow(false)
    private val _foregroundHoldForHalRebuild = MutableStateFlow(false)
    private val _foregroundHold = MutableStateFlow(false)
    /** True while the holder is between a stop it caused and the re-prime it
     *  has scheduled (the unavailable countdown, a codec HAL rebuild). Media3
     *  1.4.1 drops the media service out of the foreground as soon as the
     *  player is IDLE; in the background the process can then be frozen
     *  before the re-prime runs, and Android 12+ refuses the re-promotion.
     *  [AerioMediaPlaybackService] keeps its foreground state while this is
     *  set. */
    val foregroundHold: StateFlow<Boolean> = _foregroundHold.asStateFlow()

    /** Why [foregroundHold] last changed, for the service's log line (a
     *  pause must not read as "releasing foreground"). Main thread only. */
    var foregroundHoldReason: String = ""
        private set

    private fun publishForegroundHold(reason: String) {
        foregroundHoldReason = reason
        _foregroundHold.value = _foregroundHoldForRetry.value || _foregroundHoldForHalRebuild.value
    }

    /** GH #178 (Z Fold 5, 2026-12-09): the retry's hold used to drop when the
     *  attempt FIRED, so the service was unprotected for the whole attempt.
     *  True from the fire until the player reaches READY, the attempt fails
     *  and re-arms, or something else ends the session. */
    private var retryAttemptInFlight = false
    /** True only inside the retry's own playUrl, whose new-tune reset must
     *  not end the attempt it belongs to. */
    private var retryAttemptTuning = false
    /** True only inside [markStreamUnavailable]'s stop() when a re-arm
     *  follows, so the hold spans the failure instead of blinking off. */
    private var retryHoldThroughStop = false

    /** Starts the flat 5 s countdown (Archie, 2026-07-12: flat 5 s between
     *  every auto-retry, no cap), then retries the way the card did. */
    private fun armUnavailableRetry(reason: String) {
        unavailableRetryJob?.cancel()
        retryAttemptInFlight = false
        _foregroundHoldForRetry.value = true
        publishForegroundHold("auto-retry armed")
        Log.i(
            TAG,
            "[UNAVAILABLE] auto-retry armed in ${UNAVAILABLE_RETRY_SECONDS}s " +
                "reason=${com.aeriotv.android.core.debug.LogSanitizer.maskNetworkText(reason)} " +
                "ch=${reconnectChannelId ?: currentChannelId} appStarted=${isAppStarted()}",
        )
        unavailableRetryJob = watchdogScope.launch {
            for (left in UNAVAILABLE_RETRY_SECONDS downTo 1) {
                _unavailableRetryCountdown.value = left
                delay(1_000)
            }
            _unavailableRetryCountdown.value = 0
            unavailableRetryJob = null
            if (!_streamUnavailable.value) {
                // Something else already cleared the failure (a new tune
                // normally cancels first; this is the belt to that).
                _foregroundHoldForRetry.value = false
                publishForegroundHold("failure already cleared")
                return@launch
            }
            unavailableAutoRetryAttempts += 1
            Log.i(
                TAG,
                "[UNAVAILABLE] auto-retry firing attempt=$unavailableAutoRetryAttempts " +
                    "ch=${reconnectChannelId ?: currentChannelId} appStarted=${isAppStarted()}",
            )
            performUnavailableRetry()
        }
    }

    /** Cancels a pending automatic retry. [by] names the caller for the log;
     *  silent when nothing was pending. */
    private fun cancelUnavailableRetry(by: String) {
        unavailableRetryGeneration++
        // The retry's own tune, or the stop of a failure that re-arms right
        // after: the attempt (and its hold) carries on.
        if (retryAttemptTuning || retryHoldThroughStop) {
            unavailableRetryJob?.cancel()
            unavailableRetryJob = null
            _unavailableRetryCountdown.value = 0
            return
        }
        val pending = unavailableRetryJob != null || _foregroundHoldForRetry.value
        unavailableRetryJob?.cancel()
        unavailableRetryJob = null
        _unavailableRetryCountdown.value = 0
        retryAttemptInFlight = false
        if (!pending) return
        unavailableAutoRetryAttempts = 0
        _foregroundHoldForRetry.value = false
        publishForegroundHold("retry cancelled by $by")
        Log.i(TAG, "[UNAVAILABLE] auto-retry cancelled by $by")
    }

    /** The retry attempt's player reached READY: the outage is over and
     *  Media3 decides the foreground from the live player again. */
    private fun endRetryAttemptOnReady() {
        if (!retryAttemptInFlight) return
        retryAttemptInFlight = false
        if (!_foregroundHoldForRetry.value) return
        _foregroundHoldForRetry.value = false
        publishForegroundHold("playback READY")
        Log.i(TAG, "[UNAVAILABLE] retry attempt reached READY ch=$currentChannelId; recovery hold released")
    }

    /** Whether any activity of the app is STARTED, for the retry log lines.
     *  Main thread only (ProcessLifecycleOwner). */
    private fun isAppStarted(): Boolean = runCatching {
        androidx.lifecycle.ProcessLifecycleOwner.get().lifecycle.currentState
            .isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED)
    }.getOrDefault(false)

    // ---- media session commands (GH #178 follow-up) ----
    // Notification, lock screen, Bluetooth, the launcher's media card, and
    // `cmd media_session dispatch` reach the shared ExoPlayer through the
    // MediaSession's SkipIntervalsPlayer, never through this holder. A session
    // STOP during the retry's tune (Z Fold 5, 14:33:08) left the player IDLE
    // with no error, so nothing re-armed and nothing cleaned up: black player,
    // no card, notification up until the X. The service routes those commands
    // here.

    /** Set by a media session pause; cleared by a session play, an in-app
     *  resume, real playback, a stop, or a new stream. While set, a failure
     *  does not arm the auto-retry: a paused session must not start playing
     *  by itself. */
    private var pausedBySession = false

    private val _sessionStopExits = kotlinx.coroutines.channels.Channel<Unit>(
        kotlinx.coroutines.channels.Channel.CONFLATED,
    )
    /** A media session STOP closed the full-screen player while it was up;
     *  MainActivity leaves the player route the way the X does. Buffered, so
     *  a stop in the background is applied when the app comes back. */
    val sessionStopExits: kotlinx.coroutines.flow.Flow<Unit> = _sessionStopExits.receiveAsFlow()

    /** A media session STOP is about to close playback (the service runs the
     *  X-close teardown next). Cancels a pending retry under its own name. */
    fun onMediaSessionStop(exitPlayer: Boolean) {
        cancelUnavailableRetry("media session stop")
        if (exitPlayer) _sessionStopExits.trySend(Unit)
    }

    /** A media session PAUSE: a pending retry would start playback the
     *  user just paused, so it is cancelled; Play (or Retry Now) tunes again. */
    fun onMediaSessionPause() {
        pausedBySession = true
        cancelUnavailableRetry("media session pause")
    }

    /** A media session PLAY. Returns true when it was consumed: on Channel
     *  Unavailable the player holds no media item, so the play becomes a
     *  normal retry instead of preparing an empty playlist. */
    fun onMediaSessionPlay(): Boolean {
        pausedBySession = false
        if (!_streamUnavailable.value) return false
        Log.i(TAG, "[UNAVAILABLE] media session play on Channel Unavailable; retrying now")
        retryUnavailable()
        return true
    }

    /** True while Channel Unavailable stands (the player then has no media
     *  item to prepare). */
    fun isStreamUnavailable(): Boolean = _streamUnavailable.value

    /** Task #150: manual retry for the unavailable overlay (and the
     *  connection-limit notice's re-tune). A pending countdown is dropped and
     *  the retry runs once, now. */
    fun retryUnavailable() {
        unavailableRetryJob?.let {
            it.cancel()
            unavailableRetryJob = null
            _unavailableRetryCountdown.value = 0
            Log.i(TAG, "[UNAVAILABLE] auto-retry cancelled by manual retry; retrying now")
        }
        performUnavailableRetry()
    }

    /** Clears the flag, resets the no-data heal budget, and re-primes the last
     *  URL, through the LAN/WAN re-probe hook when the screen wired one, so a
     *  network flip since the failure is picked up. */
    private fun performUnavailableRetry() {
        // lastPlayUrl is null here (markStreamUnavailable -> stop() cleared it),
        // so fall back to the URL preserved at markStreamUnavailable time.
        val url = lastPlayUrl ?: reconnectUrl ?: run {
            // Nothing to re-tune. The card's loop used to count down again in
            // this case, so the holder does the same while the flag stands.
            if (_streamUnavailable.value) armUnavailableRetry("no url to replay") else {
                _foregroundHoldForRetry.value = false
                publishForegroundHold("no url to replay")
            }
            return
        }
        // Restore the id stop() cleared BEFORE the rebuild hook reads it.
        val channelId = currentChannelIdForRebuild ?: currentChannelId ?: reconnectChannelId
        channelId?.let { currentChannelIdForRebuild = it }
        val failureText = _lastErrorText.value
        val failureCategory = _failureCategory.value
        val failureDetail = lastErrorDetail
        val failureStatus = failureHttpStatus
        _streamUnavailable.value = false
        clearFailureText()
        noDataHealAttempts = 0
        val generation = unavailableRetryGeneration
        if (onTerminalErrorRebuildUrl != null) {
            watchdogScope.launch {
                val fresh = rebuildUrlForCurrentChannel()
                withContext(Dispatchers.Main) {
                    // A close, a new tune, or a cast takeover while the
                    // rebuild was on the network ends this retry.
                    if (generation != unavailableRetryGeneration) {
                        Log.i(TAG, "[UNAVAILABLE] retry dropped: session changed during url rebuild")
                        // A media session pause is not a close: the channel is
                        // still down, so put the card (and its Retry) back
                        // instead of leaving a black player with no card.
                        if (pausedBySession && lastPlayUrl == null) {
                            _lastErrorText.value = failureText
                            _failureCategory.value = failureCategory
                            lastErrorDetail = failureDetail
                            failureHttpStatus = failureStatus
                            _streamUnavailable.value = true
                        }
                        return@withContext
                    }
                    tuneRetryAttempt(if (!fresh.isNullOrBlank()) fresh else url, channelId)
                }
            }
        } else {
            tuneRetryAttempt(url, channelId)
        }
    }

    /** The retry's tune. A held retry keeps its hold through the attempt
     *  until READY or the next failure (GH #178: the service was unprotected
     *  for the whole attempt when the hold dropped here). A manual retry with
     *  no hold pending stays unheld, as before. */
    private fun tuneRetryAttempt(url: String, channelId: String?) {
        retryAttemptInFlight = _foregroundHoldForRetry.value
        retryAttemptTuning = true
        try {
            primeUrl(url, lastPlayTitle, lastPlaySubtitle, lastPlayArtworkUri, channelId = channelId)
        } finally {
            retryAttemptTuning = false
        }
    }

    /**
     * GH #107 (TwistdSpokes, Amazon Fire TV AFTKM / MediaTek, Android 11).
     *
     * Bumped whenever the holder needs the persistent window to throw away its
     * SurfaceView and build a NEW one. PersistentExoWindow collects this and
     * bumps its own surfaceEpoch, which re-runs the AndroidView factory.
     *
     * The failure this exists for: an in-place reload flushes the video
     * renderer, MediaCodec.flush() throws CodecException 0xffffff92, ACodec
     * goes "State machine stuck" and force-releases
     * OMX.MTK.VIDEO.DECODER.AVC. From that point every tune logs "Could not
     * find corresponding native window for surface": audio plays, the picture
     * is frozen, and only a device reboot recovered. Neither a re-prime nor a
     * player rebuild alone cures it, because the SURFACE the dead codec was
     * bound to is what the platform lost; it has to be recreated too.
     */
    private val _surfaceRebuildRequest = MutableStateFlow(0)
    val surfaceRebuildRequest: StateFlow<Int> = _surfaceRebuildRequest.asStateFlow()

    /** Full player + surface rebuilds attempted inside the current window. */
    private var fullRebuildAttempts = 0
    /** elapsedRealtime of the first rebuild in the current window. */
    private var fullRebuildWindowStartMs = 0L
    /** elapsedRealtime of the most recent rebuild (backoff floor). */
    private var lastFullRebuildAtMs = 0L

    /**
     * A decoder-level runtime failure: the MediaCodec instance itself died
     * (flush / init / queue threw CodecException), not the stream. Media3
     * reports the Fire TV flush death as ERROR_CODE_FAILED_RUNTIME_CHECK with
     * a MediaCodec.CodecException cause, because it is raised inside renderer
     * disable (onDisabled -> flush) rather than on a sample path.
     *
     * Deliberately NOT the same predicate as [isTransientDecoderError]: that
     * one covers the tune-time codec handover race a same-url re-prime cures.
     * This one means the codec is gone and anything short of a fresh player
     * AND a fresh surface will render into a dead native window.
     */
    private fun isDecoderDeath(error: PlaybackException, causeChain: String): Boolean {
        val codecFault = generateSequence(error as Throwable?) { it.cause }
            .any { it is android.media.MediaCodec.CodecException }
        if (!codecFault) {
            // Some OEM stacks surface the same death with no CodecException in
            // the chain, only the AOSP wording.
            if (!causeChain.contains("native_flush", ignoreCase = true) &&
                !causeChain.contains("MediaCodec.flush", ignoreCase = true) &&
                !causeChain.contains("native window for surface", ignoreCase = true)
            ) {
                return false
            }
        }
        return error.errorCode == PlaybackException.ERROR_CODE_FAILED_RUNTIME_CHECK ||
            error.errorCode == PlaybackException.ERROR_CODE_DECODER_INIT_FAILED ||
            error.errorCode == PlaybackException.ERROR_CODE_DECODER_QUERY_FAILED ||
            error.errorCode == PlaybackException.ERROR_CODE_DECODING_FAILED ||
            causeChain.contains("native_flush", ignoreCase = true) ||
            causeChain.contains("native window for surface", ignoreCase = true)
    }

    /**
     * Full teardown of the player AND the output surface, then re-tune the same
     * channel. The user-visible experience is the ordinary "Reconnecting"
     * recovery; only the depth of the teardown differs.
     *
     * Bounded: at most [MAX_FULL_REBUILDS] inside [FULL_REBUILD_WINDOW_MS],
     * with an escalating backoff. Past the cap the existing unavailable card
     * takes over instead of rebuilding forever. Returns true when a rebuild was
     * actually scheduled.
     */
    private fun rebuildPlayerAndSurface(reason: String): Boolean {
        if (isTimeshifting || isCatchup) return false
        val url = lastPlayUrl ?: reconnectUrl ?: return false
        val ctx = appContext ?: return false
        val now = SystemClock.elapsedRealtime()
        if (fullRebuildWindowStartMs != 0L && now - fullRebuildWindowStartMs > FULL_REBUILD_WINDOW_MS) {
            fullRebuildAttempts = 0
            fullRebuildWindowStartMs = 0L
        }
        if (fullRebuildAttempts >= MAX_FULL_REBUILDS) {
            Log.w(
                TAG,
                "[RECOVER] rebuild budget spent ($fullRebuildAttempts in " +
                    "${now - fullRebuildWindowStartMs}ms) reason=$reason; surfacing unavailable",
            )
            tracer.recover("rebuild budget spent; surfacing unavailable")
            markStreamUnavailable()
            return false
        }
        if (fullRebuildWindowStartMs == 0L) fullRebuildWindowStartMs = now
        fullRebuildAttempts++
        lastFullRebuildAtMs = now
        // First rebuild goes as fast as the surface swap allows; a second one
        // waits longer so a device that needs time to reclaim the codec gets it.
        val settleMs = if (fullRebuildAttempts <= 1) FULL_REBUILD_SETTLE_MS
        else FULL_REBUILD_SETTLE_MS * 3
        Log.w(
            TAG,
            "[RECOVER] $reason; rebuilding player and surface ch=$currentChannelId " +
                "attempt=$fullRebuildAttempts settle=${settleMs}ms",
        )
        tracer.recover("$reason; rebuilding player and surface attempt=$fullRebuildAttempts")
        liveFailover.publishServerStatus("Reconnecting...")
        val title = lastPlayTitle
        val subtitle = lastPlaySubtitle
        val art = lastPlayArtworkUri
        val chan = currentChannelId ?: currentChannelIdForRebuild ?: reconnectChannelId
        // Release the player (and with it the dead codec) BEFORE the window
        // drops the SurfaceView, so nothing is still bound to the old surface
        // when it is destroyed.
        releasePlayer()
        _surfaceRebuildRequest.value = _surfaceRebuildRequest.value + 1
        val session = playbackSession.current
        watchdogScope.launch {
            // Let the composition swap in a brand-new SurfaceView and let the
            // platform finish tearing the old native window down.
            delay(settleMs)
            withContext(Dispatchers.Main) {
                // A channel change or a close during the settle: this channel
                // must not start under the new one, or after the close.
                if (!playbackSession.isCurrent(session)) {
                    Log.i(TAG, "[RECOVER] rebuild re-tune dropped: session changed during the settle")
                    return@withContext
                }
                if (isTimeshifting || isCatchup) return@withContext
                acquireOrCreate(ctx)
                primeUrl(url, title, subtitle, art, channelId = chan)
                currentChannelId = chan
            }
        }
        return true
    }

    /** One transient-decoder retry per tune (session2.txt 19:56:48 codec handover).
     *  Reset by [resetWatchdogStateForNewStream] on a genuinely new tune; the retry
     *  itself re-sets it so only ONE retry runs per failure. */
    private var decoderRetryUsed = false

    /** [CODEC] rebuilds spent on the current channel; capped at
     *  [MAX_CODEC_REBUILDS_PER_TUNE] so a decoder that keeps dying hands over
     *  to the existing failover. Reset on a new channel or a rendered frame. */
    private var codecRebuildsThisTune = 0
    private var codecRebuildChannel: String? = null

    /** Last non-fatal codec / audio sink error Media3 reported for this
     *  prime (elapsedRealtime), 0 when none. The watchdog rebuilds sooner
     *  when one was seen and no decoded progress followed. */
    @Volatile private var codecErrorAtMs = 0L

    private fun codecTrackLabel(mime: String?): String = when {
        mime == null -> "media"
        mime.startsWith("audio/") -> "audio"
        mime.startsWith("video/") -> "video"
        else -> "media"
    }

    /** Logs the [CODEC] line and runs the full player rebuild, at most
     *  [MAX_CODEC_REBUILDS_PER_TUNE] times per channel. Returns false when the
     *  per-tune budget is spent (the caller falls through to its old path). */
    private fun rebuildForCodec(track: String, cause: String, reason: String): Boolean {
        val chan = currentChannelIdForRebuild ?: currentChannelId
        if (chan != codecRebuildChannel) {
            codecRebuildChannel = chan
            codecRebuildsThisTune = 0
        }
        if (codecRebuildsThisTune >= MAX_CODEC_REBUILDS_PER_TUNE) {
            Log.w(TAG, "[CODEC] $track decoder died: $cause; rebuild budget spent, failover takes over")
            return false
        }
        codecRebuildsThisTune++
        Log.w(TAG, "[CODEC] $track decoder died: $cause; rebuilding player")
        codecErrorAtMs = 0L
        return rebuildPlayerAndSurface(reason)
    }

    // ---- Vendor codec HAL death (Streamer 2026-11-01) ----------------------

    private val halRecovery = CodecHalRecovery { SystemClock.elapsedRealtime() }

    /** True from a Radio Mode start on a playing channel until its audio-only
     *  re-prepare is issued; a HAL death in that window completes as radio. */
    @Volatile private var radioStartInFlight = false

    /** elapsedRealtime the current HAL rebuild started, 0 when none. */
    private var halRebuildStartedAtMs = 0L
    private var halRebuildMode: CodecHalRecovery.Mode? = null
    private var halRebuildJob: Job? = null
    /** Identifies the newest HAL rebuild for [foregroundHold]. */
    private var halRebuildHoldToken = 0

    /** Completed by the analytics listener when a decoder is released. */
    @Volatile private var decoderReleaseSignal: CompletableDeferred<Unit>? = null

    /** stop() the player and wait for its decoders to be released (Media3
     *  decoder-released callback, bounded by [DECODER_RELEASE_WAIT_MS]), so
     *  the vendor HAL finishes one teardown before the next codec work. */
    private suspend fun stopAndAwaitDecoderRelease(p: androidx.media3.exoplayer.ExoPlayer): Long {
        val t0 = SystemClock.elapsedRealtime()
        val signal = CompletableDeferred<Unit>()
        decoderReleaseSignal = signal
        // A deliberate stop: the stall watchdog must not read the gap as a wedge.
        hasReachedPlaybackRestart = false
        val staleCalls = takeLiveCallTrackers()
        p.stop()
        retireLiveCalls(p, staleCalls)
        withTimeoutOrNull(DECODER_RELEASE_WAIT_MS) { signal.await() }
        decoderReleaseSignal = null
        return SystemClock.elapsedRealtime() - t0
    }

    private fun isCodecHalDeath(error: PlaybackException): Boolean =
        error.errorCode == PlaybackException.ERROR_CODE_DECODING_RESOURCES_RECLAIMED ||
            generateSequence(error as Throwable?) { it.cause }.any {
                it is android.media.MediaCodec.CodecException &&
                    (it.errorCode == CodecHalRecovery.DEAD_OBJECT ||
                        it.message?.contains("0xffffffe0", ignoreCase = true) == true ||
                        it.message?.contains("DEAD_OBJECT", ignoreCase = true) == true)
            }

    /**
     * Radio Mode start on a channel that is already playing. Disabling the
     * video track in place destroyed c2.mtk.hevc.decoder while the AC-3
     * decoder kept running, and the MediaTek HAL died 8 ms later (Streamer
     * 2026-11-01 19:05:03). Instead: stop (both decoders released), wait for
     * the release, then re-prepare the same URL audio-only. A prime that was
     * already built with the Radio policy (a menu start that just tuned) is
     * left alone.
     */
    fun enterRadioModeOnPlaying(timeshiftWallMs: Long?) {
        val p = player ?: return
        radioVideoOff = true
        if (radioPolicyGeneration == primeGeneration || p.playbackState == Player.STATE_IDLE ||
            isCatchup || lastPlayUrl == null
        ) {
            setVideoTrackEnabled(false)
            return
        }
        val wall = if (isTimeshifting) timeshiftWallMs else null
        radioStartInFlight = true
        val session = playbackSession.current
        watchdogScope.launch {
            val ms = stopAndAwaitDecoderRelease(p)
            Log.i(TAG, "[CODEC] Radio Mode start: decoders released +${ms}ms; re-preparing audio-only ch=$currentChannelId")
            try {
                // A channel change or a close during the release wait: the
                // new tune was built with the Radio policy already, and a
                // second re-prime would open the channel twice.
                if (!playbackSession.isCurrent(session)) {
                    Log.i(TAG, "[CODEC] Radio Mode re-prepare dropped: session changed during the release wait")
                    return@launch
                }
                if (player !== p || !radioVideoOff) return@launch
                setVideoTrackEnabled(false)
                if (isTimeshifting && wall != null) playTimeshift(wall) else reprimeSameUrl("Radio Mode start")
            } finally {
                radioStartInFlight = false
            }
        }
    }

    /** Generation of the last prime built with the Radio Mode policy. */
    @Volatile private var radioPolicyGeneration = -1L

    /**
     * HAL death recovery: settle, then rebuild in the mode that was active
     * (video stays video, radio stays radio, an in-flight Radio Mode start
     * completes as radio). No surface or window rebuild: the surface is
     * intact, only the HAL process was replaced. Returns false when the cap
     * is spent (caller surfaces unavailable).
     */
    private fun rebuildAfterHalDeath(): Boolean {
        if (lastPlayUrl == null) return false
        val p = player ?: return false
        val inFlight = radioStartInFlight
        return when (val d = halRecovery.decide(radioVideoOff, inFlight)) {
            is CodecHalRecovery.Decision.CapReached -> {
                Log.w(TAG, "[CODEC] hal rebuild cap reached (${d.rebuildsInWindow} in ${CodecHalRecovery.WINDOW_MS / 1000}s); surfacing unavailable")
                false
            }
            is CodecHalRecovery.Decision.Rebuild -> {
                Log.w(TAG, "[CODEC] codec HAL died (pid change expected); rebuilding in ${d.mode.logName} mode after settle")
                tracer.recover("codec HAL died; rebuilding in ${d.mode.logName} mode attempt=${d.attempt}")
                halRebuildJob?.cancel()
                halRebuildStartedAtMs = SystemClock.elapsedRealtime()
                halRebuildMode = d.mode
                // GH #178: the rebuild stops the player (IDLE) and re-primes
                // after the settle. In the background (a decoder reclaim by
                // another app) Media3 would drop the service out of the
                // foreground in between, so hold it until the re-prime.
                _foregroundHoldForHalRebuild.value = true
                publishForegroundHold("codec HAL rebuild")
                // A newer rebuild replaces this one; only the newest may drop
                // the hold (a cancelled job's finally can run after it armed).
                val holdToken = ++halRebuildHoldToken
                val session = playbackSession.current
                halRebuildJob = watchdogScope.launch {
                    try {
                        stopAndAwaitDecoderRelease(p)
                        Log.i(TAG, "[CODEC] hal settle ${d.settleMs}ms")
                        delay(d.settleMs)
                        // A channel change during the settle already tuned
                        // the new channel; re-priming it here would open it a
                        // second time in the mode of the old one.
                        if (!playbackSession.isCurrent(session)) {
                            Log.i(TAG, "[CODEC] hal rebuild re-prime dropped: session changed during the settle")
                            return@launch
                        }
                        if (player !== p || lastPlayUrl == null) return@launch
                        if (d.mode == CodecHalRecovery.Mode.RADIO) radioVideoOff = true
                        setVideoTrackEnabled(d.mode == CodecHalRecovery.Mode.VIDEO)
                        radioStartInFlight = false
                        reprimeSameUrl("codec HAL rebuild (${d.mode.logName})", rejoinNearLive = true)
                    } finally {
                        if (holdToken == halRebuildHoldToken) {
                            _foregroundHoldForHalRebuild.value = false
                            publishForegroundHold("codec HAL rebuild re-primed")
                        }
                    }
                }
                true
            }
        }
    }

    private fun noteHalRebuildReady() {
        val t0 = halRebuildStartedAtMs
        if (t0 == 0L) return
        halRebuildStartedAtMs = 0L
        Log.i(TAG, "[CODEC] rebuilt in ${halRebuildMode?.logName} +${SystemClock.elapsedRealtime() - t0}ms")
        halRebuildMode = null
    }

    /** Non-fatal codec reports. Media3 delivers these even when it does not
     *  raise a player error, which is the silent-death shape seen on the
     *  Streamer (DEAD_OBJECT on the new AC-3 decoder, player stuck BUFFERING). */
    private val codecErrorListener = object : androidx.media3.exoplayer.analytics.AnalyticsListener {
        override fun onAudioCodecError(
            eventTime: androidx.media3.exoplayer.analytics.AnalyticsListener.EventTime,
            audioCodecError: Exception,
        ) = noteCodecError("audio", audioCodecError)

        override fun onVideoCodecError(
            eventTime: androidx.media3.exoplayer.analytics.AnalyticsListener.EventTime,
            videoCodecError: Exception,
        ) = noteCodecError("video", videoCodecError)

        override fun onAudioSinkError(
            eventTime: androidx.media3.exoplayer.analytics.AnalyticsListener.EventTime,
            audioSinkError: Exception,
        ) = noteCodecError("audio sink", audioSinkError)

        override fun onVideoDecoderReleased(
            eventTime: androidx.media3.exoplayer.analytics.AnalyticsListener.EventTime,
            decoderName: String,
        ) { decoderReleaseSignal?.complete(Unit) }
    }

    private fun noteCodecError(track: String, e: Exception) {
        codecErrorAtMs = SystemClock.elapsedRealtime()
        Log.w(TAG, "[CODEC] $track codec error reported: ${e.javaClass.simpleName}: ${e.message}")
    }

    /** Codec-handover shaped failure: a reclaimed / dead MediaCodec rather than a
     *  dead stream. Matches by error code, and by the cause chain for the
     *  DEAD_OBJECT / CodecException wording MediaTek boxes report. */
    private fun isTransientDecoderError(error: PlaybackException, causeChain: String): Boolean =
        error.errorCode == PlaybackException.ERROR_CODE_DECODING_FAILED ||
            error.errorCode == PlaybackException.ERROR_CODE_DECODER_INIT_FAILED ||
            error.errorCode == PlaybackException.ERROR_CODE_DECODING_RESOURCES_RECLAIMED ||
            causeChain.contains("DEAD_OBJECT", ignoreCase = true) ||
            generateSequence(error as Throwable?) { it.cause }
                .any { it is android.media.MediaCodec.CodecException }

    /**
     * Ask the LAN/WAN rebuild hook for a fresh URL for the channel that is
     * ACTUALLY primed, and refuse an answer that belongs to a different one.
     *
     * session2.txt 19:56:49.064: the hook (then closing over a stale composable
     * value) handed back ESPN HD's /proxy/ts/stream/e022bf3d... while the holder
     * was primed on the Sky Sports UHD uuid d02863e4..., so the app played the
     * wrong channel under the UHD title and polled a 404 status endpoint for a
     * minute. Returning null here makes the caller fall through to a plain
     * forceReload of lastPlayUrl instead.
     */
    private suspend fun rebuildUrlForCurrentChannel(): String? {
        val hook = onTerminalErrorRebuildUrl ?: return null
        val id = currentChannelIdForRebuild ?: return null
        val fresh = runCatching { hook(id) }.getOrNull()
        if (fresh.isNullOrBlank()) return null
        val uuid = id.substringAfterLast(':')
        if (uuid.isNotBlank() && !fresh.contains(uuid)) {
            Log.w(TAG, "[RECOVER] rebuild url rejected: belongs to another channel")
            tracer.recover("rebuild url rejected: belongs to another channel")
            return null
        }
        return fresh
    }

    /** Developer Force HLS warm join + trough ramp (shared with Multiview tiles). */
    private val forceHlsCushion = ForceHlsCushion("main")

    private fun resetForceHlsCushion(reason: String) = forceHlsCushion.reset(player, reason)

    private fun tickForceHlsCushion(p: ExoPlayer, now: Long) {
        val url = lastPlayUrl
        val forced = url != null && ForceHls.isForcedHlsUrl(url) && !isTimeshifting && !isCatchup &&
            !audioOnlyHoldActive
        forceHlsCushion.tick(p, forced, forceHlsTargetOffsetMs.toLong(), now)
    }

    /** Arms the watchdog on first steady playback + recovers on a hard error. */
    private val watchdogListener = object : Player.Listener {
        override fun onPlaybackStateChanged(playbackState: Int) {
            // READY after a start gate, seek, go-live, or in-place reload is a
            // fresh "should now be running" baseline for the stall overlay.
            noteStallRunningBaseline()
            // Reaching READY means the failure (if any) is behind us, so a later
            // playWhenReady=false is a real user pause again.
            if (playbackState == Player.STATE_READY) {
                noteHalRebuildReady()
                endRetryAttemptOnReady()
                errorPending = false
                if (player?.playWhenReady == true) clearFailureOnRecovery("READY")
            }
            if (playbackState == Player.STATE_READY && player?.isPlaying == true) armWatchdog()
            // Buffer-underrun rebuffer on a live stream that was already
            // playing: hold the resume until the cushion is deep enough to
            // survive the worst delivery gap this feed has shown.
            if (playbackState == Player.STATE_BUFFERING) onLiveUnderrun("rebuffer")
            if (playbackState == Player.STATE_ENDED) onLiveCleanEnd("ENDED")
        }

        override fun onIsPlayingChanged(isPlaying: Boolean) {
            if (isPlaying && player?.playbackState == Player.STATE_READY) armWatchdog()
            if (isPlaying) clearFailureOnRecovery("playing")
            if (isPlaying) {
                maybeAudioOnlyFirstFrame()
                maybeLogPressToAudio()
            }
        }

        override fun onTracksChanged(tracks: Tracks) = onTracksForAudioOnly(tracks)

        override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
            // A resume (or start gate release) on a READY player restarts the
            // stall overlay's frozen clock; runs before the early returns below.
            noteStallRunningBaseline()
            // Live Rewind filler lifecycle (GH #51): the chrome transport was
            // the ONLY caller of onLivePaused/onLiveResumedAtEdge, so a pause
            // or resume that arrived through the MediaSession instead (remote
            // media key, notification, QS media card, Bluetooth) bypassed the
            // controller entirely. Worst case, chrome-pause + media-key-resume
            // left the independent filler streaming the full live feed
            // alongside the player's own tee for the rest of the channel
            // session: a genuine second Dispatcharr client (the reported
            // "ghost stream") AND two connections interleaving appends into
            // the same buffer. Driving the controller off the player's actual
            // playWhenReady makes every pause path arm the delayed filler and
            // every direct-live resume retire it. Checked at CALLBACK time,
            // not enqueue: the chrome's long-pause resume flips
            // playWhenReady=true then immediately enters timeshift, and by the
            // time this runs isTimeshifting is already true, so the filler
            // (which timeshift playback needs) is left alone.
            // The resume gate drives playWhenReady itself; it is neither a user
            // pause nor a live-edge resume, so the Live Rewind filler lifecycle
            // must not see it.
            if (resumeGateActive || audioOnlyHoldActive) return
            if (isTimeshifting || isCatchup) return
            val ts = timeshift.get()
            if (ts.activeWriter == null) return
            if (playWhenReady) {
                // GH #62: a MediaSession resume (remote play/pause key, QS
                // card, notification, Bluetooth) after a LONG pause used to
                // resume the DIRECT pipeline at the edge of the player's own
                // read-ahead. The provider had usually killed that idle
                // connection during the pause, so the runway ran dry within
                // seconds and the terminal-error re-prime jumped to LIVE,
                // discarding the pause buffer the recorder kept for exactly
                // this moment. Mirror the chrome transport's long-pause
                // branch: past the same 6s threshold, switch onto the buffer
                // at the pause point (clamped into the ring). Short pauses
                // keep the untouched-pipeline resume. The chrome long-pause
                // path is unaffected: it enters timeshift BEFORE this
                // callback runs, so isTimeshifting already returned above.
                val pausedAt = mediaPauseWallMs
                mediaPauseWallMs = 0L
                val w = ts.activeWriter
                if (pausedAt > 0 &&
                    System.currentTimeMillis() - pausedAt > 6_000 &&
                    w != null && !w.closed &&
                    playTimeshift((pausedAt - 1_000).coerceAtLeast(w.tailWallMs))
                ) {
                    Log.i(TAG, "[REWIND] media-key long-pause resume -> buffer at pause point")
                } else {
                    ts.onLiveResumedAtEdge()
                }
            } else {
                // session2.txt 19:57:48.711: a "media-key long-pause resume"
                // fired with NO user pause. playWhenReady=false also arrives on
                // a terminal error and on every stop / re-prime, so the stamp
                // was set by the failure itself and the next resume read it as
                // a 29 s user pause and entered timeshift. Only a genuine pause
                // of a READY player with no error pending counts.
                if (player?.playbackState == Player.STATE_READY && !errorPending) {
                    mediaPauseWallMs = System.currentTimeMillis()
                }
                ts.onLivePaused()
            }
        }

        override fun onPlayerError(error: PlaybackException) {
            clearPauseStamp("player error")
            errorPending = true
            // Task #150: remember the failure in user-showable form for the
            // unavailable overlay (self-heals below may still recover; the
            // text only surfaces if the stream ends up flagged unavailable).
            // The card shows the category's plain sentence, never the raw
            // error (a screenshot must not expose the server); the raw detail
            // stays in the log. OTA/ATSC channels are MPEG-2 video, which many
            // phones/tablets have no decoder for (TV boxes generally do): that
            // category keeps the README pointer (2026-09-01, iOS card parity).
            val causeChain = generateSequence(error as Throwable?) { it.cause }
                .mapNotNull { it.message }
                .joinToString(" ")
            val httpStatus = Dispatcharr503.findInvalidResponseCode(error)?.responseCode
            val category = PlaybackFailureCopy.classify(
                errorCode = error.errorCode,
                cause = error,
                httpStatus = httpStatus,
                serverReason = serverReason,
                noData = false,
                online = isDeviceOnline(),
                catchupArchive = isCatchup,
            )
            publishFailure(
                category,
                httpStatus,
                error.cause?.message?.let { "${error.errorCodeName}: $it" } ?: error.errorCodeName,
            )
            Log.w(TAG, "[FAILURE] ${error.errorCodeName} category=$category http=${httpStatus ?: "-"} catchup=$isCatchup")
            // Force HLS entry that is not HLS (body without #EXTM3U): play
            // this tune on the plain TS path at once, and remember the
            // channel for the session (ForceHls.isNotHls).
            val failedUrl = lastPlayUrl
            if (error.errorCode == PlaybackException.ERROR_CODE_PARSING_MANIFEST_MALFORMED &&
                failedUrl != null && ForceHls.isEntryUrl(failedUrl)
            ) {
                ForceHls.markNotHls(failedUrl, "manifest malformed: ${error.cause?.message ?: error.errorCodeName}")
                errorPending = false
                clearFailureText()
                primeUrl(ForceHls.stripHls(failedUrl), lastPlayTitle, lastPlaySubtitle, lastPlayArtworkUri, channelId = currentChannelIdForRebuild)
                return
            }
            // GH #8: the forced-PCM sink produced no audio / failed to init on
            // some devices. Rebuild once with the stock context sink (which is
            // the path that works everywhere) and replay. A plain forceReload
            // would just hit the same dead sink.
            if (!audioSinkFallback &&
                (error.errorCode == PlaybackException.ERROR_CODE_AUDIO_TRACK_INIT_FAILED ||
                    error.errorCode == PlaybackException.ERROR_CODE_AUDIO_TRACK_WRITE_FAILED)
            ) {
                Log.w(TAG, "[AUDIO-HEAL] sink failed (${error.errorCodeName}); rebuilding with stock context sink")
            tracer.recover("audio sink fallback (${error.errorCodeName})")
                audioSinkFallback = true
                rebuildWithStockAudioAndReplay()
                return
            }
            // Dispatcharr connection limit (exact server signal, Direct Connect
            // only): show the notice and stop. No reload ladder, no walk.
            // Dispatcharr proxy output set to HLS: the plain live URL redirected
            // to a session playlist. The host is now learned, so a fresh tune
            // of the entry URL goes through apply() + the HLS session resolve.
            ForceHls.findServerHlsRedirect(error)?.let { redirect ->
                Log.i(ForceHls.TAG, "[FORCE-HLS] live URL answered with an HLS playlist; re-tuning through the HLS session path")
                tracer.recover("server HLS adoption")
                consecutiveReloads = 0
                lastForcedReloadAtMs = 0L
                errorPending = false
                // Adopt the session the redirected open already minted (token
                // captured by the network interceptor) instead of ending it and
                // resolving again: a resolve right after the DELETE answered
                // 500/503 while the server tore the channel down (2026-10-14).
                val token = ForceHls.tokenFor(redirect.playlistUrl)
                setForceHlsSession(ForceHls.Session(redirect.playlistUrl, token))
                forceHlsTuneAtMs = SystemClock.elapsedRealtime()
                Log.i(ForceHls.TAG, "[FORCE-HLS] adopted the redirect's session token=${token?.take(8) ?: "none"}; playing token playlist")
                primeUrl(
                    redirect.playlistUrl, lastPlayTitle, lastPlaySubtitle, lastPlayArtworkUri,
                    lastPlayDrmType, lastPlayDrmKey, null,
                )
                return
            }
            LiveRedirect.findUpstreamHls(error)?.let { redirect ->
                Log.i(LiveRedirect.TAG, "[LIVE] redirect answered HLS; re-tuning the redirect target through HLS")
                tracer.recover("redirect HLS")
                consecutiveReloads = 0
                lastForcedReloadAtMs = 0L
                errorPending = false
                upstreamHlsUrl = redirect.landedUrl
                primeUrl(
                    redirect.landedUrl, lastPlayTitle, lastPlaySubtitle, lastPlayArtworkUri,
                    lastPlayDrmType, lastPlayDrmKey, null,
                )
                return
            }
            if (handleStreamKeyRejected(error)) return
            if (handleStreamRateLimit(error)) return
            if (handleConnectionLimit(error)) return
            // Android companion to the frame-stall path: a terminal source/HTTP
            // error. Re-prime under the same cooldown + reload cap. If a LAN/WAN
            // failover hook is set (PlayerScreen mount), ask it to re-probe and
            // hand back a fresh URL so we don't just replay a dead-host
            // lastPlayUrl (iOS PlayerSession.failoverRetryCurrent).
            // Live Rewind: an error while playing the buffer is a local
            // condition (typically ring eviction after a very long pause),
            // never a network failover case. Recover INSIDE the buffer by
            // re-entering at the current tail; if the session is gone,
            // fall back to the live stream.
            if (isTimeshifting) {
                val ts = timeshift.get()
                val w = ts.activeWriter
                // GH #65: a recorded splice gap is a KNOWN, positioned
                // time skip, not a failure. The reader refuses to feed
                // across it (TimeshiftDiscontinuityException) precisely
                // so we can re-open the buffer AT the gap: the re-open
                // resets TsExtractor and flushes the renderers, so the
                // forward PTS jump becomes a fresh timeline instead of
                // the mid-stream AudioSink discontinuity that storms the
                // audio renderer. Bounded per gap so a pathological
                // marker cannot loop; repeats fall through to the
                // ordinary tail/live recovery below.
                var cause: Throwable? = error
                var gapEx: com.aeriotv.android.core.timeshift.TimeshiftDiscontinuityException? = null
                while (cause != null && gapEx == null) {
                    gapEx = cause as? com.aeriotv.android.core.timeshift.TimeshiftDiscontinuityException
                    cause = cause.cause
                }
                if (gapEx != null && w != null && !w.closed) {
                    val key = "${gapEx.segName}+${gapEx.byteOffset}"
                    gapHops = if (key == lastGapKey) gapHops + 1 else 1
                    lastGapKey = key
                    if (gapHops <= 2) {
                        Log.i(TAG, "[REWIND] crossing recorded splice gap at $key; re-entering past it")
                        isTimeshifting = false
                        if (playTimeshiftAt(gapEx.segName, gapEx.byteOffset, gapEx.resumeWallMs)) return
                    }
                }
                timeshiftErrorRetries += 1
                // Triage: "evicted behind me" (position fell off the ring)
                // recovers at the tail; "stalled at the frozen head" (the
                // filler died, head stopped advancing) must go LIVE, or
                // the tail bump replays the whole buffer into the same
                // stall. Cap tail retries so an empty/dead buffer cannot
                // loop error->tail->error forever on a frozen frame.
                val posWall = ts.state.value.baseWallMs + (player?.contentPosition ?: 0L)
                val nearHead = w != null && w.headWallMs - posWall < 10_000
                if (w != null && !w.closed && !nearHead && timeshiftErrorRetries <= 2) {
                    Log.w(TAG, "[REWIND] buffer error ${error.errorCodeName}; re-entering at tail (retry $timeshiftErrorRetries)")
                    isTimeshifting = false
                    playTimeshift(w.tailWallMs + 2_000)
                } else {
                    Log.w(TAG, "[REWIND] buffer error ${error.errorCodeName}; returning to live (nearHead=$nearHead retries=$timeshiftErrorRetries)")
                    goLive()
                }
                return
            }
            // Catch-up (task #148): a terminal error on an archive replay
            // must NOT re-prime lastPlayUrl - that would yank playback to
            // the LIVE channel mid-replay. Leave the player in its error
            // state; the unified player surface owns recovery/exit.
            if (isCatchup) {
                // Codec init at catch-up tune-in can transiently fail while
                // the previous stream's decoder (mini-player, a 4K live
                // channel) is still being released - MediaTek boxes report
                // ERROR_CODE_DECODING_RESOURCES_RECLAIMED. The live path
                // survives this via forceReload; give the archive replay the
                // same courtesy with a bounded re-tune before surfacing.
                val transientDecode =
                    error.errorCode == PlaybackException.ERROR_CODE_DECODING_RESOURCES_RECLAIMED ||
                        error.errorCode == PlaybackException.ERROR_CODE_DECODER_INIT_FAILED
                val cu = lastCatchupUrl
                if (transientDecode && cu != null && catchupDecodeRetries < 2) {
                    catchupDecodeRetries += 1
                    Log.w(TAG, "[CATCHUP] ${error.errorCodeName} at tune-in; re-tuning (retry $catchupDecodeRetries)")
                    watchdogScope.launch {
                        delay(600)
                        withContext(Dispatchers.Main) {
                            if (isCatchup) {
                                catchupRetryPass = true
                                playCatchup(cu, lastCatchupTitle, lastCatchupSubtitle, lastCatchupArtworkUri)
                                catchupRetryPass = false
                            }
                        }
                    }
                    return
                }
                Log.w(TAG, "[CATCHUP] terminal error ${error.errorCodeName}; staying (no live re-prime)")
                // Task #148 milestone B: surface it - the unified TV player
                // renders its catch-up error overlay off these (a provider
                // that flags tv_archive but serves no archive 404s here).
                _streamUnavailable.value = true
                return
            }
            // Transient decoder death right at tune-in on live. session2.txt
            // 19:56:48.5: flipping from an AVC HD channel to a HEVC UHD one had
            // the MediaTek box reclaim c2.mtk.avc.decoder while c2.mtk.hevc.decoder
            // was being created, and 300 ms later the codec reported DEAD_OBJECT
            // in state STARTED - 200 ms after the 3840x2160 HEVC format landed.
            // That is a codec-handover race, not a dead stream, so re-priming the
            // SAME url once (the shape the catch-up path above already uses) gets
            // the channel instead of the terminal path's failover. Only inside the
            // first 3 s of the tune, and only once per tune.
            // GH #107: decoder DEATH, not a handover race. The MediaCodec
            // instance threw inside flush/init; an in-place reload here is what
            // pushed the Fire TV's ACodec into "State machine stuck" and cost
            // the whole session (every later tune: audio only, "Could not find
            // corresponding native window for surface", reboot to recover). Go
            // straight to the deepest teardown: release the player AND the
            // surface, then tune the same channel.
            // Streamer 2026-11-01: the vendor codec HAL process died. Rebuild
            // once after a settle in the mode that was active, no surface
            // rebuild, so a Radio Mode start or a video tune is not flipped.
            if (!isTimeshifting && isCodecHalDeath(error)) {
                if (!rebuildAfterHalDeath() && !_streamUnavailable.value) {
                    publishFailure(FailureCategory.DECODER_BUSY, null, lastErrorDetail)
                    markStreamUnavailable()
                }
                return
            }
            if (isDecoderDeath(error, causeChain) ||
                (!isTimeshifting && isTransientDecoderError(error, causeChain) &&
                    causeChain.contains("DEAD_OBJECT", ignoreCase = true))
            ) {
                val kind = if (causeChain.contains("flush", ignoreCase = true)) {
                    "decoder death (MediaCodec flush)"
                } else {
                    "decoder death (${error.errorCodeName})"
                }
                val mime = (error as? androidx.media3.exoplayer.ExoPlaybackException)
                    ?.rendererFormat?.sampleMimeType
                if (rebuildForCodec(codecTrackLabel(mime), "${error.errorCodeName}", kind)) return
                // Per-tune [CODEC] budget spent: hand over to the existing
                // unavailable path (its card owns the retry). When the rebuild
                // window budget was spent instead, it already ran inside.
                if (!_streamUnavailable.value) {
                    publishFailure(FailureCategory.DECODER_BUSY, null, lastErrorDetail)
                    markStreamUnavailable()
                }
                return
            }
            val liveUrl = lastPlayUrl
            if (liveUrl != null && !decoderRetryUsed && isTransientDecoderError(error, causeChain)) {
                val sinceTune = SystemClock.elapsedRealtime() - streamPrimedAtMs
                if (sinceTune in 0..DECODER_RETRY_WINDOW_MS) {
                    decoderRetryUsed = true
                    Log.w(TAG, "[RECOVER] decoder ${error.errorCodeName} at +${sinceTune}ms after tune; retrying same url once")
                    tracer.recover("decoder ${error.errorCodeName} at +${sinceTune}ms after tune; retrying same url once")
                    val session = playbackSession.current
                    watchdogScope.launch {
                        delay(600)
                        withContext(Dispatchers.Main) {
                            // A channel change or a close during the wait ends
                            // this retry: liveUrl is the OLD channel's url.
                            if (!playbackSession.isCurrent(session)) {
                                Log.i(TAG, "[RECOVER] decoder retry dropped: session changed during the wait")
                                return@withContext
                            }
                            if (!isTimeshifting && !isCatchup) {
                                primeUrl(
                                    liveUrl, lastPlayTitle, lastPlaySubtitle, lastPlayArtworkUri,
                                    drmLicenseType = lastPlayDrmType, drmLicenseKey = lastPlayDrmKey,
                                )
                                // playUrl resets the per-tune state; keep the
                                // retry spent so a second failure runs the
                                // existing terminal path.
                                decoderRetryUsed = true
                            }
                        }
                    }
                    return
                }
            }
            // A Dispatcharr 503 the server already explained is owned by
            // handleLive503 (wait out a "Channel is stopping" teardown, or walk
            // to the next member stream at once). It normally decides on the
            // load error a moment earlier and this call is the de-duplicated
            // second sighting; when the load error never arrives (a 503 on a
            // path that reports only the terminal error) this is where it is
            // decided. Either way the generic reload ladder must stand down:
            // re-GETting the same url 15 ms later is what produced the instant
            // "Channel Unavailable ... Retrying in 4s" card.
            if (handleLive503(error)) return
            if (lastPlayUrl != null) {
                if (onTerminalErrorRebuildUrl != null) {
                    val session = playbackSession.current
                    watchdogScope.launch {
                        val fresh = rebuildUrlForCurrentChannel()
                        // The re-probe was on the network. A channel change, a
                        // close, or a catch-up / rewind start meanwhile means
                        // this error belongs to a stream nobody is watching:
                        // neither re-tune it nor fail the new one for it.
                        if (!playbackSession.isCurrent(session) || isTimeshifting || isCatchup) {
                            Log.i(TAG, "[RETUNE] terminal error recovery dropped: session changed during the url re-probe")
                            return@launch
                        }
                        if (!fresh.isNullOrBlank() && fresh != lastPlayUrl) {
                            Log.w(TAG, "[RETUNE] terminal error; re-priming onto reprobed url ${com.aeriotv.android.core.debug.LogSanitizer.maskStreamUrl(fresh)}")
                            tracer.recover("terminal error; re-priming onto reprobed url")
                            withContext(Dispatchers.Main) {
                                if (!playbackSession.isCurrent(session)) return@withContext
                                primeUrl(fresh, lastPlayTitle, lastPlaySubtitle, lastPlayArtworkUri)
                            }
                        } else {
                            // Task #150: a terminal error with no reload slot
                            // (cooldown / attempt cap) used to strand the
                            // player IDLE on a silent black screen (repro:
                            // drop the network mid-stream - the second error
                            // lands inside the 5s cooldown and nothing ever
                            // fires again). Surface the unavailable card so
                            // its escalating auto-retry owns recovery.
                            withContext(Dispatchers.Main) {
                                if (!playbackSession.isCurrent(session)) return@withContext
                                if (!forceReload("error:${error.errorCodeName}")) markStreamUnavailable()
                            }
                        }
                    }
                } else {
                    if (!forceReload("error:${error.errorCodeName}")) markStreamUnavailable()
                }
            }
        }

        override fun onRenderedFirstFrame() {
            videoFrameRendered = true
            noFrameHealAttempts = 0
            // Playing again: the next rate-limit wait gets the full retry budget.
            rateLimitRetries = 0
            rateLimitKey = null
            codecRebuildsThisTune = 0
            // GH #107: video that has been painting steadily for a while means
            // the surface and codec are genuinely healthy again, so the rebuild
            // budget earns a fresh window. Guarded by elapsed time since the
            // last rebuild so a rebuild that paints one frame and re-freezes
            // cannot refill its own budget and loop.
            if (lastFullRebuildAtMs != 0L &&
                SystemClock.elapsedRealtime() - lastFullRebuildAtMs > FULL_REBUILD_WINDOW_MS / 3
            ) {
                fullRebuildAttempts = 0
                fullRebuildWindowStartMs = 0L
                lastFullRebuildAtMs = 0L
            }
            // The one line that lets a user log definitively separate "video
            // rendered" from "decoded but never painted". Once per prime, so
            // it's cheap enough for release builds.
            Log.i(TAG, "first video frame rendered ch=$currentChannelId (+${SystemClock.elapsedRealtime() - streamPrimedAtMs}ms)")
            if (isAdoptedLive && adoptedLiveTuneAtMs != 0L) {
                Log.i(
                    "AerioTV",
                    "[RETAIN] adopted live, no refetch ch=$currentChannelId " +
                        "firstFrame ${tracer.msSincePress()}ms after press " +
                        "(${SystemClock.elapsedRealtime() - adoptedLiveTuneAtMs}ms after start)",
                )
                adoptedLiveTuneAtMs = 0L
            }
            if (forceHlsTuneAtMs != 0L) {
                Log.i(
                    ForceHls.TAG,
                    "[FORCE-HLS] first frame ch=$currentChannelId " +
                        "${SystemClock.elapsedRealtime() - forceHlsTuneAtMs}ms after tune",
                )
                forceHlsTuneAtMs = 0L
            }
            tracer.onFirstFrame()
        }
    }

    /** elapsedRealtime of the last forced-HLS tune, 0 once its first frame logged. */
    @Volatile private var forceHlsTuneAtMs = 0L
    /** The resolved server session behind the playing token playlist. */
    @Volatile private var forceHlsSession: ForceHls.Session? = null

    /** Replaces the active server session, ending the previous one (channel change). */
    private fun setForceHlsSession(next: ForceHls.Session) {
        val prev = forceHlsSession
        forceHlsSession = next
        if (prev != null && prev.playlistUrl != next.playlistUrl) {
            val hdrs = httpHeaders
            prefScope.launch { ForceHls.endSession(prev, forceHlsRequestHeaders(hdrs)) }
        }
    }
    /** Entry URL whose redirect could not be resolved; played directly once. */
    private var forceHlsResolveSkipUrl: String? = null
    private var forceHlsResolveGeneration = 0

    /** Logs the redirect target of a forced-HLS request (302 to /proxy/hls/...). */
    private val forceHlsRedirectListener = object : androidx.media3.exoplayer.analytics.AnalyticsListener {
        override fun onLoadCompleted(
            eventTime: androidx.media3.exoplayer.analytics.AnalyticsListener.EventTime,
            loadEventInfo: androidx.media3.exoplayer.source.LoadEventInfo,
            mediaLoadData: androidx.media3.exoplayer.source.MediaLoadData,
        ) {
            val requested = loadEventInfo.dataSpec.uri.toString()
            if (!ForceHls.isEntryUrl(requested)) return
            val landed = loadEventInfo.uri.toString()
            if (landed != requested) {
                Log.i(ForceHls.TAG, "[FORCE-HLS] 302 Location: $landed")
            } else {
                Log.i(ForceHls.TAG, "[FORCE-HLS] no redirect observed, served at $requested")
            }
        }
    }

    /**
     * Dynamic HTTP DataSource.Factory used ONLY by the player's MediaSource
     * factory, i.e. the Android Auto path where a MediaController calls
     * setMediaItems(uri) and the player resolves the source itself. It reads
     * [httpHeaders] fresh on every createDataSource so the active source's
     * Dispatcharr key rides along. The foreground path bypasses this entirely
     * (it calls player.setMediaSource(buildMediaSource(...)) directly), so this
     * factory never affects PlayerScreen playback.
     *
     * Parity with the foreground live fix (GH #32): Android Auto live TV is a
     * separate, thinner path that historically used [DefaultHttpDataSource] --
     * the same HttpURLConnection stack that can open the Dispatcharr raw-TS
     * proxy on Android 16 yet never deliver bytes (permanent BUFFERING, silent
     * car). The Auto browse tree is live-channels-only, so route it through the
     * same OkHttp client the foreground live path uses (consistent across OS
     * versions), and always send a real player User-Agent -- falling back to
     * [DEFAULT_PLAYBACK_USER_AGENT] when the active source supplies none, so
     * anti-restream WAFs don't drop the connection on the platform Dalvik UA.
     * Headers are still read fresh per createDataSource for server switches.
     * (DHU-verified 2026-07-14: Auto playback did not itself reproduce the
     * stall on an Android 16 Z Fold, but this closes the same latent gap the
     * foreground fix already covers.)
     */
    private val autoDataSourceFactory = DataSource.Factory {
        val h = httpHeaders
        val headerUa = h.entries
            .firstOrNull { it.key.equals("User-Agent", ignoreCase = true) }
            ?.value
        val f = OkHttpDataSource.Factory(liveHttpClient)
            .setUserAgent(okHttpSafeUserAgent(headerUa ?: DEFAULT_PLAYBACK_USER_AGENT))
        val nonUaHeaders = okHttpSafeHeaders(
            h.filterKeys { !it.equals("User-Agent", ignoreCase = true) },
        )
        if (nonUaHeaders.isNotEmpty()) f.setDefaultRequestProperties(nonUaHeaders)
        f.createDataSource()
    }

    /**
     * Return the active ExoPlayer, creating it once on first call.
     * The caller is expected to bind it to a PlayerView via
     * `playerView.player = holder.acquireOrCreate(...)`.
     */
    fun acquireOrCreate(
        context: Context,
    ): ExoPlayer {
        appContext = context.applicationContext
        LoggingPlayerListener.onlineProbe = { isDeviceOnline() }
        AudioOnlyChannelMemory.init(context)
        val audioPassthrough = cachedAudioPassthrough || audioSinkFallback
        // Buffer floor comes from the pref-cache updated by the collector in init{}.
        val bufferFloorMs = cachedBufferFloorMs
        // Learned live start gate for THIS tune, stamped by playUrl. Clamped so a
        // corrupt stored value can never push the start gate past the ceiling.
        val startGateMs = gateKeyFor(
            desiredStartGateMs.coerceIn(LIVE_START_GATE_DEFAULT_MS, AUDIO_ONLY_HOLDBACK_MAX_MS),
            desiredForcedHls,
            forceHlsTargetOffsetMs,
        )
        // watchdogReloadEnabled is kept current by the autoRecoverFrozenStreams
        // collector launched in init{}; no blocking read needed here.
        player?.let { existing ->
            if (builtWithPassthrough == audioPassthrough &&
                builtWithBufferFloorMs == bufferFloorMs
            ) {
                // A changed learned start gate no longer rebuilds: the
                // release + build ran on the main thread before the new
                // stream was requested (Streamer guide tune with the mini
                // running: playUrl=3738). The running player's load control
                // switches gates instead, before the new source is primed.
                if (builtWithStartGateMs != startGateMs) {
                    Log.i(TAG, "[HOLDBACK] start gate $builtWithStartGateMs -> $startGateMs ms on the running player")
                    gateLoadControl?.requestGate(startGateMs)
                    builtWithStartGateMs = startGateMs
                    builtMaxBufferMs = maxBufferForKey(bufferFloorMs, startGateMs)
                }
                return existing
            }
            Log.i(TAG, "Player build pref changed (passthrough/buffer); rebuilding player")
            releasePlayer()
        }
        Log.i(TAG, "Creating fresh ExoPlayer in holder")

        // RenderersFactory: enable SW fallback (Media3 equivalent of
        // mpv's hwdec-software-fallback). On the rare codec that fails
        // HW init the renderer transparently retries SW. The QTI HEVC-
        // in-TS bug we hit on libmpv is fixed at this layer: Media3's
        // MediaCodecRenderer pulls SPS/VPS/PPS out of in-band Annex-B
        // NALs before MediaCodec.configure, so we don't even need the
        // fallback for that case -- HW just works.
        // forceVideoCodecReinit: some Codec2 decoders (Exynos C2 h264 in a
        // GitHub user report) go video-dead when Media3 flushes and reuses
        // the codec across a channel switch: audio plays, screen stays
        // black. Re-initialising the video codec per switch is the path
        // that works everywhere.
        val renderersFactory = com.aeriotv.android.core.playback.aerioRenderersFactory(
            context,
            audioPassthrough,
            forceVideoCodecReinit = true,
        )

        // LoadControl: live-stream buffer durations. The ExoPlayer defaults
        // (50s) over-buffer for live and delay channel-tap response, but the
        // original tuning here was the OPPOSITE extreme and was the dominant
        // cause of the freezing/skipping on the Streamer:
        //   - bufferForPlaybackMs=500 started playback on ~0.5s of media, i.e.
        //     on a PARTIAL initial GOP of a freshly-joined Dispatcharr MPEG-TS
        //     stream. That surfaced as either a cold-start starve->reload (ch103)
        //     or a MediaTek HW H.264 CodecException on the truncated GOP (ch107),
        //     each recovered only by the 6s reload-watchdog = a visible freeze+skip.
        //   - min=2500/max=5000 kept too shallow a steady-state cushion, so the
        //     jittery ~realtime TS feed drained it to empty ~once a minute, the
        //     recurring mid-stream micro-stutter seen in a 5-min on-device watch.
        // This is the Android analog of the iOS v1.7.0 live-startup tuning
        // (demuxer-lavf-analyzeduration 1.5s / probesize 1MB). The two levers
        // are deliberately decoupled:
        //   - The STEADY cushion (min 4s / max 8s) is what suppresses the
        //     recurring mid-stream micro-stutter: it gives the jittery ~realtime
        //     TS feed real headroom instead of the old 2.5s that drained to empty
        //     ~once a minute. A 5-min on-device watch went from ~6 rebuffers to 1.
        //   - The START gate (bufferForPlaybackMs) governs only tap-to-motion
        //     latency. 500ms was far too eager (started on a partial GOP -> the
        //     cold-start starve->reload and the MediaTek decoder CodecException);
        //     2000ms locked a clean start but cost ~6-7s tap-to-motion on a slow
        //     Dispatcharr cold-upstream ramp. 1200ms is the chosen balance: ~2x
        //     the data of a half-GOP start, well past the 500ms failure point,
        //     while keeping cold channel-taps responsive. afterRebuffer 2000ms
        //     keeps mid-stream rebuffer recovery snappy.
        // (Multiview + VOD have their own LoadControls; this governs only the
        // single live player.)
        // The 4s floor stays: it is the measured minimum that suppresses the
        // micro-stutter described above. The Buffer Size ladder no longer
        // offers anything below it - Small, Default and Large all used to
        // collapse onto this same value, which is why a user switching
        // between them measured no difference at all (see BUFFER_OPTIONS).
        // The learned hold-back raises the START gate, so the steady bounds have
        // to stay above it: a bufferForPlaybackMs at or past minBufferMs leaves
        // the load control nothing to work with. min = gate + 4s keeps the same
        // 4 s of real cushion the tuning above describes.
        // (Bounds computed per gate by minBufferFor / liveMaxBufferFor.)
        val liveMaxBufferMs = maxBufferForKey(bufferFloorMs, startGateMs)
        // The post-stall resume gate can only hold for what the LoadControl will
        // actually keep buffered ahead (target is clamped to maxBufferMs - 1 s),
        // and minBufferMs * 2 is only ~10.4 s at the base start gate. A live
        // player therefore gets at least 14 s of max buffer so a 12 s gate is
        // reachable; the MIN bound is untouched, so steady-state behaviour and
        // the Buffer Size ladder are unchanged.
        val loadControl = GateSwitchingLoadControl(startGateMs) { gateKey, allocator ->
            val gateMs = gateOfKey(gateKey)
            val hls = isHlsGateKey(gateKey)
            if (hls) {
                Log.i(
                    ForceHls.TAG,
                    "[FORCE-HLS] load control min ${minBufferForKey(bufferFloorMs, gateKey)} ms, " +
                        "max ${maxBufferForKey(bufferFloorMs, gateKey)} ms, rebuffer resume ${hlsRebufferOfKey(gateKey)} ms",
                )
            }
            DefaultLoadControl.Builder()
                .setAllocator(allocator)
                .setBufferDurationsMs(
                    /* minBufferMs = */ minBufferForKey(bufferFloorMs, gateKey),
                    // Real headroom between the bounds at EVERY rung. The old
                    // maxOf(8_000, minBufferMs) degenerated to min == max once the
                    // floor reached 8s, leaving the load control nothing to work
                    // with on precisely the setting chosen for poor networks.
                    /* maxBufferMs = */ maxBufferForKey(bufferFloorMs, gateKey),
                    /* bufferForPlaybackMs = */ gateMs,
                    /* bufferForPlaybackAfterRebufferMs = */ if (hls) hlsRebufferOfKey(gateKey) else 2_000,
                )
                .setPrioritizeTimeOverSizeThresholds(true)
                .build()
        }
        gateLoadControl = loadControl

        val fresh = ExoPlayer.Builder(context)
            .setRenderersFactory(renderersFactory)
            .setLoadControl(loadControl)
            // Skip Intervals at build time. The media session wraps this
            // player in SkipIntervalsPlayer, which reads the live setting, so
            // a change between builds still reaches lock screen and Bluetooth
            // seek commands.
            .setSeekBackIncrementMs(com.aeriotv.android.core.ui.SkipIntervals.backMs)
            .setSeekForwardIncrementMs(com.aeriotv.android.core.ui.SkipIntervals.forwardMs)
            // Header-aware + TS-aware MediaSource factory for the Android Auto
            // path (a controller's setMediaItems(uri) -> the player resolves the
            // source itself). The foreground path bypasses this with
            // setMediaSource(buildMediaSource(...)), so this only governs Auto.
            .setMediaSourceFactory(
                DefaultMediaSourceFactory(
                    autoDataSourceFactory,
                    DefaultExtractorsFactory().setTsExtractorMode(TsExtractor.MODE_SINGLE_PMT),
                ),
            )
            // Request audio focus + declare media-usage attributes. WITHOUT
            // this, Android Auto shows the stream "playing" (the head-unit
            // timeline advances) but routes NO audio to the car: the player
            // decodes but never holds audio focus, so the car's audio system
            // won't play it (car report -- silent in Auto, and the audio
            // resumed on the phone the instant it was unplugged from Auto).
            // handleAudioFocus=true also ducks/pauses correctly on phone-side
            // interruptions. handleAudioBecomingNoisy (headphone unplug pause)
            // is a SEPARATE concern, not audio focus.
            .setAudioAttributes(
                androidx.media3.common.AudioAttributes.Builder()
                    .setUsage(C.USAGE_MEDIA)
                    .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
                    .build(),
                /* handleAudioFocus = */ true,
            )
            .setHandleAudioBecomingNoisy(true)
            .build()
            .apply {
                PlaybackActivityTracker.playerCreated()
                addListener(LoggingPlayerListener)
                addListener(watchdogListener)
                // Always-on: network LOAD errors into the shareable log (GH #32).
                addAnalyticsListener(LoadErrorDiagnosticsListener())
                // Always-on tune/stall/feed tracer (tag AerioTrace).
                addAnalyticsListener(tracer.analyticsListener)
                addAnalyticsListener(codecErrorListener)
                // Developer Force HLS: log the 302 Location Media3 followed.
                addAnalyticsListener(forceHlsRedirectListener)
                // Always-on frame-pacing timer ([JUDDER] / [PERF] render=).
                // The single video-frame-metadata slot is shared with
                // DisplayFrameRateMatcher: PersistentExoWindow re-registers
                // this listener CHAINED in front of the matcher's when it
                // attaches, so whichever registers last carries both.
                setVideoFrameMetadataListener(tracer.frameMetadataListener())
                // Debug-only rich diagnostics firehose (codec / hwdec path,
                // input format changes, dropped frames, audio underruns) -- the
                // Android analog of iOS's libmpv log bridge. Read with
                // `adb logcat -s AerioPlayerDiag`.
                if (BuildConfig.DEBUG) addAnalyticsListener(DiagnosticAnalyticsListener)
                // Repeat off for live; setRepeatMode(REPEAT_MODE_ONE) is
                // a VOD concern.
                repeatMode = Player.REPEAT_MODE_OFF
                playWhenReady = true
                // DisplayFrameRateMatcher is the SOLE owner of the surface
                // frame-rate vote. Media3's own MediaCodecVideoRenderer also
                // calls Surface.setFrameRate from the container-signaled
                // Format.frameRate (seamless-only), which would race and
                // overwrite the matcher's measured CHANGE_FRAME_RATE_ALWAYS
                // request. Dispatcharr TS rarely signals fps, but when it does
                // the two owners fight -- so turn Media3's off here.
                setVideoChangeFrameRateStrategy(C.VIDEO_CHANGE_FRAME_RATE_STRATEGY_OFF)
            }

        player = fresh
        _playerInstance.value = fresh
        tracer.tracedPlayer = fresh
        builtWithPassthrough = audioPassthrough
        builtWithBufferFloorMs = bufferFloorMs
        builtWithStartGateMs = startGateMs
        builtMaxBufferMs = liveMaxBufferMs
        startWatchdog()
        return fresh
    }

    /**
     * Build a MediaSource appropriate to the URL + apply the current
     * HTTP headers. The factory is rebuilt each time so the latest
     * headers (Dispatcharr API key, custom User-Agent) ride along.
     *
     * Optional metadata (channel name / program / logo) is attached
     * to the MediaItem so MediaSessionService can render its
     * notification + lock-screen art automatically. We mirror the
     * iOS NowPlayingManager fields here.
     */
    fun buildMediaSource(
        url: String,
        title: String? = null,
        subtitle: String? = null,
        artworkUri: android.net.Uri? = null,
        drmLicenseType: String? = null,
        drmLicenseKey: String? = null,
    ): MediaSource {
        // Live Rewind: mirror the player's own bytes into the active
        // timeshift buffer (nil-safe; inert when no session is rolling).
        // Wrapping here means the tee survives LAN/WAN failover and the
        // stall-watchdog re-prime, both of which come back through
        // buildMediaSource with a fresh connection.
        val rawTs = isRawTsUrl(url)
        var dataSourceFactory: androidx.media3.datasource.DataSource.Factory =
            httpDataSourceFactory(rawTs)
        if (rawTs) {
            val tracker = liveCallTrackers.lastOrNull()
            // GH #159: LiveRedirectSniff sits under the server-HLS guard so a
            // Redirect-profile 302 to a provider HLS playlist is caught before
            // the TS extractor sees it.
            val tee = com.aeriotv.android.core.timeshift.TeeDataSource.Factory(
                ServerHlsGuard.Factory(LiveRedirectSniff.Factory(dataSourceFactory)),
            ) { timeshift.get().activeWriter }
            dataSourceFactory = tee
            liveTee = tee
            liveTeeTracker = tracker
        }
        // Byte-flow accounting for [TUNE] firstByte and the [FEED] lines. The
        // progressive TS load never "completes", so onLoadCompleted alone
        // would never see a byte on the live path.
        dataSourceFactory = tracer.wrapDataSourceFactory(dataSourceFactory)

        // Force-route raw .ts URLs through ProgressiveMediaSource +
        // TsExtractor. Without this, DefaultMediaSourceFactory looks at
        // the file extension and might mis-identify or fall through to
        // a generic path that doesn't know how to extract HEVC SPS/VPS/
        // PPS from MPEG-TS in-band NAL units.
        //
        // Dispatcharr serves channels as
        //   http://<host>:<port>/proxy/ts/stream/<uuid>
        // which has no extension. We detect raw TS by URL shape AND let
        // DefaultMediaSourceFactory handle .m3u8 (HLS) / .mpd (DASH) /
        // .mp4 (progressive) on its own.
        val mediaMetadata = MediaMetadata.Builder()
            .setTitle(title)
            .setArtist(subtitle)
            .setDisplayTitle(title)
            .setSubtitle(subtitle)
            .setArtworkUri(artworkUri)
            .build()
        // GH #27: encrypted-DASH channels signal keys via #KODIPROP. A
        // license-SERVER URL rides the MediaItem's DrmConfiguration (every
        // media source factory's default DrmSessionManagerProvider honors
        // it); a local ClearKey "kid:key" hex pair instead needs an explicit
        // session manager fed the JWK JSON via LocalMediaDrmCallback.
        val drmUuid: java.util.UUID? = drmLicenseType?.lowercase()?.let { t ->
            when {
                "clearkey" in t -> C.CLEARKEY_UUID
                "widevine" in t -> C.WIDEVINE_UUID
                "playready" in t -> C.PLAYREADY_UUID
                else -> null
            }
        }
        val licenseIsUrl = drmLicenseKey?.startsWith("http", ignoreCase = true) == true
        val drmConfiguration: MediaItem.DrmConfiguration? =
            if (drmUuid != null && drmLicenseKey != null && licenseIsUrl) {
                MediaItem.DrmConfiguration.Builder(drmUuid)
                    .setLicenseUri(drmLicenseKey)
                    .setMultiSession(true)
                    .build()
            } else null
        val localClearKeyJwk: String? =
            if (drmUuid == C.CLEARKEY_UUID && drmLicenseKey != null && !licenseIsUrl) {
                clearKeyJwk(drmLicenseKey)
            } else null
        val mediaItemBuilder = MediaItem.Builder()
            .setUri(url)
            .setMediaId(title.orEmpty().ifBlank { url })
            .setMediaMetadata(mediaMetadata)
        if (drmConfiguration != null) mediaItemBuilder.setDrmConfiguration(drmConfiguration)
        if (ForceHls.isForcedHlsUrl(url)) {
            // Overrides EXT-X-START (-5 s): the proxy delivers in 5 to 6 s
            // bursts, so a 5 s join drains to nothing. No rate nudging here.
            val target = forceHlsTargetOffsetMs
            mediaItemBuilder.setLiveConfiguration(
                MediaItem.LiveConfiguration.Builder()
                    .setTargetOffsetMs(target.toLong())
                    .setMinOffsetMs(FORCE_HLS_MIN_OFFSET_MS)
                    .setMaxOffsetMs(FORCE_HLS_MAX_OFFSET_MS)
                    .setMinPlaybackSpeed(1.0f)
                    .setMaxPlaybackSpeed(1.0f)
                    .build(),
            )
            Log.i(ForceHls.TAG, "[FORCE-HLS] live offset target $target ms")
        }
        val mediaItem = mediaItemBuilder.build()
        _pipelineLabel.value = pipelineLabelFor(url, drm = drmUuid != null && drmLicenseKey != null)
        return when {
            // GH #159: the provider URL a Redirect-profile channel landed on
            // answered with an HLS playlist. Talk to it directly with HLS and
            // without Dispatcharr's auth headers (a different host).
            url == upstreamHlsUrl -> {
                Log.i(LiveRedirect.TAG, "[LIVE] redirect target is HLS; HlsMediaSource without server auth")
                HlsMediaSource.Factory(tracer.wrapDataSourceFactory(httpDataSourceFactory(stripAuth = true)))
                    .setLoadErrorHandlingPolicy(Live503LoadErrorPolicy())
                    .createMediaSource(mediaItem)
            }
            isRawTsUrl(url) -> {
                // SINGLE_PMT is what HlsMediaSource uses internally and
                // what nearly every IPTV provider delivers: one program,
                // one PMT, one video PID, one or more audio PIDs.
                // MULTI_PMT is for mux'd transports with sibling programs
                // (BBC HD vs SD on the same TS) which Dispatcharr / Xtream
                // proxies never deliver.
                //
                // No additional FLAG_* on Media3 1.4 -- the only one
                // available is FLAG_EMIT_RAW_SUBTITLE_DATA which we leave
                // off (subtitle handling is task #66 and the parser
                // factory route is cleaner anyway).
                // TS-ONLY extractor factory (no container sniff). ProgressiveMediaSource's
                // BundledExtractorsAdapter skips the sniff entirely when exactly one
                // extractor is supplied. Sniffing the default 21 extractors against the
                // first bytes of /proxy/ts/stream intermittently fails when the proxy
                // starts mid-packet (not 0x47-aligned) -> UnrecognizedInputFormatException
                // -> forceReload -> the cold start is doubled. TsExtractor scans for the
                // sync byte itself, so a single forced TsExtractor handles the unaligned
                // join with no sniff and no reload. We still source it from
                // DefaultExtractorsFactory(MODE_SINGLE_PMT) so its TsExtractor config is
                // identical to before; we just hand ProgressiveMediaSource that one extractor.
                ProgressiveMediaSource.Factory(dataSourceFactory, tsOnlyExtractorsFactory())
                    // A Dispatcharr 503 must reach our own handler on the FIRST
                    // answer instead of being re-GET by Media3's retry ladder.
                    .setLoadErrorHandlingPolicy(Live503LoadErrorPolicy())
                    .createMediaSource(mediaItem)
            }
            url.endsWith(".m3u8", ignoreCase = true) || ForceHls.isForcedHlsUrl(url) -> {
                if (ForceHls.isForcedHlsUrl(url)) {
                    Log.i(ForceHls.TAG, "[FORCE-HLS] media source: HlsMediaSource (TS extractor, tee, switch skip skipped)")
                }
                HlsMediaSource.Factory(dataSourceFactory)
                    .setLoadErrorHandlingPolicy(Live503LoadErrorPolicy())
                    .createMediaSource(mediaItem)
            }
            else -> {
                val factory = DefaultMediaSourceFactory(dataSourceFactory)
                if (localClearKeyJwk != null) {
                    val manager = androidx.media3.exoplayer.drm.DefaultDrmSessionManager.Builder()
                        .setUuidAndExoMediaDrmProvider(
                            C.CLEARKEY_UUID,
                            androidx.media3.exoplayer.drm.FrameworkMediaDrm.DEFAULT_PROVIDER,
                        )
                        .setMultiSession(true)
                        .build(
                            androidx.media3.exoplayer.drm.LocalMediaDrmCallback(
                                localClearKeyJwk.toByteArray(Charsets.UTF_8),
                            ),
                        )
                    factory.setDrmSessionManagerProvider { manager }
                }
                factory.createMediaSource(mediaItem)
            }
        }
    }

    /** GH #27: ClearKey "kid:key" hex pair -> the JSON Web Key response the
     *  framework ClearKey CDM accepts (base64url, no padding). Null when the
     *  value doesn't parse as a hex pair (the caller then plays without DRM
     *  and the decoder surfaces the real error). */
    private fun clearKeyJwk(pair: String): String? {
        val parts = pair.split(":", limit = 2)
        if (parts.size != 2) return null
        fun hexToB64Url(hex: String): String? {
            val clean = hex.trim()
            if (clean.isEmpty() || clean.length % 2 != 0) return null
            val out = ByteArray(clean.length / 2)
            for (i in out.indices) {
                val hi = Character.digit(clean[i * 2], 16)
                val lo = Character.digit(clean[i * 2 + 1], 16)
                if (hi < 0 || lo < 0) return null
                out[i] = ((hi shl 4) or lo).toByte()
            }
            return android.util.Base64.encodeToString(
                out,
                android.util.Base64.URL_SAFE or android.util.Base64.NO_PADDING or android.util.Base64.NO_WRAP,
            )
        }
        val kid = hexToB64Url(parts[0]) ?: return null
        val k = hexToB64Url(parts[1]) ?: return null
        return """{"keys":[{"kty":"oct","kid":"$kid","k":"$k"}],"type":"temporary"}"""
    }

    /** Live extractor factory shared by the raw-stream path and the
     *  timeshift buffer reader. Two candidates, in order:
     *
     *  1. FragmentedMp4Extractor with its normal (strict, reliable) sniff:
     *     Dispatcharr's proxy can be set to fMP4 OUTPUT, and the old TS-only
     *     factory force-fed those bytes to TsExtractor, which died in
     *     SectionReader with an IllegalArgumentException (Logan 2026-08-06,
     *     "why doesn't Android support fMP4").
     *  2. A TsExtractor whose sniff ALWAYS accepts - the terminal fallback.
     *     This preserves the original no-sniff TS guarantee: a proxy join
     *     that starts mid-packet (not 0x47-aligned) used to fail the sniff
     *     and double the cold start; TsExtractor.read scans for the sync
     *     byte itself, so accepting unconditionally handles the unaligned
     *     join with no reload, exactly as the old single-extractor path did.
     *
     *  Both are sourced from DefaultExtractorsFactory so their configuration
     *  matches what the default pipeline would build.
     *
     *  The TsExtractor is additionally wrapped in ContinuousTsExtractor, which
     *  rebases sample timestamps when Dispatcharr swaps the channel's SOURCE
     *  stream on this same connection: MODE_SINGLE_PMT only unwraps the 33-bit
     *  roll, so the backup provider's unrelated PTS used to leave audio and
     *  queued video on different timelines (video held as "too early", or a
     *  31 min jump, plus the AudioSink discontinuity error). */
    private fun tsOnlyExtractorsFactory(): ExtractorsFactory {
        // Read ONCE per media source, on the main thread, before the prime:
        // Radio Mode and the per-channel audio-only memory decide how fast a
        // video-declaring PMT may be called audio-only (AudioOnlyGraceRule).
        val key = currentChannelIdForRebuild ?: currentChannelId
        val policy = audioOnlyPolicyFor(key)
        val gen = primeGeneration
        radioCutVideo = false
        if (policy == AudioOnlyStartPolicy.REQUESTED) radioPolicyGeneration = gen
        if (policy != AudioOnlyStartPolicy.UNKNOWN) {
            Log.i(TAG, "[AUDIO-ONLY] start policy ${policy.logName} ch=$key")
        }
        return tsOnlyExtractorsFactory(policy, key, gen)
    }

    /**
     * Fast audio-only start, exact conditions (GH AerioTV#90, SiriusXM
     * channels up to 15 s to start; Logan 2026-10-14):
     * - REQUESTED: Radio Mode is on for this tune ([radioVideoOff]: a Radio
     *   Mode start from a menu, a pick while in Radio Mode, or Channel Up /
     *   Down in Radio Mode). The guard drops the declared video track on the
     *   first audio sample. Switch to Video Mode re-prepares
     *   ([restoreVideoAfterRadio]).
     * - REMEMBERED: an earlier tune of this channel id ended audio-only on a
     *   normal (non-Radio) tune and no video was seen on it since
     *   ([AudioOnlyChannelMemory], 7 day TTL). Zero bytes on the declared
     *   video PID while 2 s of audio media time AND 1 s of wall time pass.
     *   Any video byte clears the memory; video after the call restarts the
     *   tune as a video program.
     * - DECLARED: the server flags the channel radio (DeclaredRadioChannels:
     *   Dispatcharr effective_is_radio, M3U radio="true", XC radio_streams)
     *   on a normal tune (the Watch artwork player). Same drop as REQUESTED;
     *   video after the call restarts the tune as video and the channel
     *   falls back to the normal rule for this channel list.
     * - UNKNOWN: everything else, including every regular video channel:
     *   unchanged (4 s wall with a silent video PID, 12 s if it sent bytes).
     */
    private fun audioOnlyPolicyFor(key: String?): AudioOnlyStartPolicy = when {
        radioVideoOff -> AudioOnlyStartPolicy.REQUESTED
        DeclaredRadioChannels.isDeclared(key) -> AudioOnlyStartPolicy.DECLARED
        AudioOnlyChannelMemory.isRemembered(key) -> AudioOnlyStartPolicy.REMEMBERED
        else -> AudioOnlyStartPolicy.UNKNOWN
    }

    /** A Radio Mode tune dropped the declared video track on this prime:
     *  Switch to Video Mode must re-prepare, a track toggle is not enough. */
    @Volatile private var radioCutVideo = false

    /** The newest live source's splice control (loader-thread object). */
    @Volatile private var currentSplice: SpliceControl? = null
    private var serverSwitchWatchJob: Job? = null

    /**
     * Loader thread: the extractor chain re-primed itself after a server-side
     * switch on the kept connection. Treat it as a fresh tune on the player
     * side: drop the old "waiting for new upstream" watch, release a resume
     * gate that was measuring the dead buffer, and watch for the picture to
     * move again. If it does not within [SERVER_SWITCH_RESUME_DEADLINE_MS]
     * while bytes keep arriving, re-prime the same url once (one connection,
     * the old socket is retired first; see [reprimeSameUrl]).
     */
    private fun onServerSwitchDetected(reason: String, gen: Long) {
        mainHandler.post {
            if (gen != primeGeneration) return@post
            val p = player ?: return@post
            val startAt = SystemClock.elapsedRealtime()
            switchWatchJob?.cancel()
            switchWatchJob = null
            extendResumeGateForSwitch("server-side switch (reason=$reason)")
            lastBufferAdvanceAtMs = startAt
            openSwitchWindow(startAt, p.bufferedPosition, "server-side switch")
            val startPos = p.currentPosition
            serverSwitchWatchJob?.cancel()
            serverSwitchWatchJob = watchdogScope.launch {
                while (isActive) {
                    delay(SWITCH_POLL_MS)
                    val pl = player
                    if (pl == null || primeGeneration != gen || isTimeshifting) return@launch
                    val now = SystemClock.elapsedRealtime()
                    if (pl.currentPosition >= startPos + SERVER_SWITCH_RESUMED_ADVANCE_MS) {
                        Log.i(TAG, "[SWITCH] resumed +${now - startAt}ms after server-side switch")
                        return@launch
                    }
                    if (now - startAt >= SERVER_SWITCH_RESUME_DEADLINE_MS) {
                        val byteGapMs = tracer.feedSinceTune().second
                        if (byteGapMs < SERVER_SWITCH_BYTES_FLOWING_MS && pl.playWhenReady) {
                            Log.i(
                                TAG,
                                "[SWITCH] no progress ${now - startAt}ms after server-side switch " +
                                    "while bytes arrive (last byte ${byteGapMs}ms ago); re-priming same url",
                            )
                            switchWindow.close()
                            reprimeSameUrl("server-side switch, no samples", rejoinNearLive = true)
                        }
                        return@launch
                    }
                }
            }
        }
    }

    /** Loader thread: the PMT changed the video codec type (see [CodecChangeRule]). */
    private fun onCodecTypeChangeDetected(oldType: Int, newType: Int, gen: Long) {
        mainHandler.post {
            if (gen != primeGeneration) return@post
            sequentialCodecRebuild(
                CodecChangeRule.familyOfStreamType(oldType),
                CodecChangeRule.familyOfStreamType(newType),
            )
        }
    }

    private var codecChangeJob: Job? = null
    private var lastTimeshiftCodecRebuildAtMs = 0L

    /**
     * A video codec TYPE change (H.264 to HEVC or the reverse) is never
     * handled in place: the MediaTek HAL died within 60 ms of every in-place
     * avc/hevc decoder swap on the Streamer (2026-11-01). Same path as the
     * Radio Mode start: stop the player, await the video decoder release,
     * settle [CodecChangeRule.SETTLE_MS], then re-prepare. On the direct live
     * stream that is a same-URL re-prime that rejoins near live; on the
     * rewind buffer it re-enters just past the change point (a second change
     * within 10 s goes live instead, so a bad interpolation cannot loop).
     */
    private fun sequentialCodecRebuild(old: String?, new: String?) {
        val p = player ?: return
        if (lastPlayUrl == null) return
        val now = SystemClock.elapsedRealtime()
        Log.i(TAG, "[SWITCH] codec change $old -> $new; sequential rebuild")
        tracer.recover("codec change $old -> $new; sequential rebuild")
        switchWatchJob?.cancel()
        switchWatchJob = null
        serverSwitchWatchJob?.cancel()
        serverSwitchWatchJob = null
        // Keep the stall and silence nets quiet while the player is stopped.
        openSwitchWindow(now, null, "codec rebuild")
        val inBuffer = isTimeshifting && !isAdoptedLive
        val reenterWall = if (inBuffer) {
            currentRewindWallMs()?.let { it + (p.bufferedPosition - p.currentPosition).coerceAtLeast(0L) + 500L }
        } else null
        val goLiveInstead = inBuffer && (reenterWall == null || now - lastTimeshiftCodecRebuildAtMs < 10_000L)
        if (inBuffer) lastTimeshiftCodecRebuildAtMs = now
        codecChangeJob?.cancel()
        codecChangeJob = watchdogScope.launch {
            val ms = stopAndAwaitDecoderRelease(p)
            delay(CodecChangeRule.SETTLE_MS)
            if (player !== p || lastPlayUrl == null) return@launch
            Log.i(TAG, "[CODEC] codec change: decoders released +${ms}ms, settled ${CodecChangeRule.SETTLE_MS}ms; re-preparing ch=$currentChannelId")
            when {
                isAdoptedLive || goLiveInstead -> goLive()
                inBuffer && reenterWall != null -> playTimeshift(reenterWall)
                else -> reprimeSameUrl("codec change $old -> $new", rejoinNearLive = true)
            }
        }
    }

    private fun onGuardDropped(policy: AudioOnlyStartPolicy, key: String?, gen: Long) {
        mainHandler.post {
            if (gen != primeGeneration) return@post
            if (policy == AudioOnlyStartPolicy.REQUESTED) radioCutVideo = true
            Log.i(TAG, "[TUNE] audio-only call +${tracer.msSincePress()}ms after press ch=$key policy=${policy.name}")
        }
    }

    private fun onGuardVideoAfterDrop(policy: AudioOnlyStartPolicy, key: String?, gen: Long) {
        AudioOnlyChannelMemory.forget(key, "video appeared after the audio-only call")
        mainHandler.post {
            if (gen != primeGeneration) return@post
            when (policy) {
                AudioOnlyStartPolicy.REQUESTED -> Log.i(
                    TAG,
                    "[AUDIO-ONLY] video bytes during a Radio Mode audio-only tune ch=$key; " +
                        "Switch to Video Mode restarts as video",
                )
                AudioOnlyStartPolicy.REMEMBERED -> {
                    Log.i(TAG, "[AUDIO-ONLY] video appeared after optimistic audio-only start; restarting as video ch=$key")
                    reprimeSameUrl("video after optimistic audio-only start")
                }
                AudioOnlyStartPolicy.DECLARED -> {
                    DeclaredRadioChannels.markVideoSeen(key)
                    Log.i(TAG, "[AUDIO-ONLY] video appeared on a declared radio channel; restarting as video ch=$key")
                    reprimeSameUrl("video on a declared radio channel")
                }
                AudioOnlyStartPolicy.UNKNOWN -> Unit
            }
        }
    }

    /**
     * Switch to Video Mode (Radio Mode end with the player reopening). A
     * Radio Mode tune that cut the declared video track re-prepares the same
     * stream as a video program; otherwise the video track is re-enabled in
     * place. [timeshiftWallMs] is the playhead when playing from the Live
     * Rewind buffer (re-opened there instead of jumping to live).
     */
    fun restoreVideoAfterRadio(timeshiftWallMs: Long?) {
        radioVideoOff = false
        setVideoTrackEnabled(true)
        if (!radioCutVideo) {
            Log.i(TAG, "[RADIO] Switch to Video Mode: video track re-enabled in place ch=$currentChannelId")
            return
        }
        radioCutVideo = false
        if (isTimeshifting && timeshiftWallMs != null) {
            Log.i(TAG, "[RADIO] Switch to Video Mode: video was cut for Radio Mode; re-preparing the buffer as video ch=$currentChannelId")
            playTimeshift(timeshiftWallMs)
        } else {
            Log.i(TAG, "[RADIO] Switch to Video Mode: video was cut for Radio Mode; re-preparing as video ch=$currentChannelId")
            reprimeSameUrl("Switch to Video Mode")
        }
    }

    /** "[TUNE] press->audio" once per prime (an audio-only start, or any
     *  Radio Mode start), so a user log shows where the time went. */
    @Volatile private var pressToAudioLoggedGen = -1L

    private fun maybeLogPressToAudio() {
        val p = player ?: return
        if (pressToAudioLoggedGen == primeGeneration) return
        if (!_audioOnly.value && !radioVideoOff) return
        if (!p.isPlaying || p.playbackState != Player.STATE_READY) return
        pressToAudioLoggedGen = primeGeneration
        Log.i(
            TAG,
            "[TUNE] press->audio ${tracer.msSincePress()} ms ch=$currentChannelId " +
                "(audioOnly=${_audioOnly.value} radio=$radioVideoOff +${SystemClock.elapsedRealtime() - streamPrimedAtMs}ms after prime)",
        )
    }

    private fun tsOnlyExtractorsFactory(
        policy: AudioOnlyStartPolicy,
        key: String?,
        gen: Long,
    ): ExtractorsFactory = ExtractorsFactory {
        val all: Array<Extractor> = DefaultExtractorsFactory()
            .setTsExtractorMode(TsExtractor.MODE_SINGLE_PMT)
            .createExtractors()
        val ts: Extractor? = all.firstOrNull { it is TsExtractor }
        val fmp4: Extractor? = all.firstOrNull {
            it is androidx.media3.extractor.mp4.FragmentedMp4Extractor
        }
        if (ts == null) return@ExtractorsFactory all
        // AudioOnlyTrackGuard (GH AerioTV#90): a PMT that declares a video PID
        // which never carries a picture must not hold preparation forever.
        // safeTsExtractor: same TsExtractor, but a corrupt AC-3 header resyncs
        // instead of failing the load (see SafeTsExtractor.kt).
        // Server-side stream switch on the kept connection (Streamer
        // 2026-11-01): SpliceResetTsExtractor swaps in a fresh TsExtractor when
        // the TS tables change, the AC-3 reader resyncs in a burst, or the
        // rebaser sees rebases it cannot reconcile; ContinuousTsExtractor then
        // puts every track on one shared base.
        val splice = SpliceControl(onDetected = { reason -> onServerSwitchDetected(reason, gen) })
        splice.onCodecChange = { old, new -> onCodecTypeChangeDetected(old, new, gen) }
        currentSplice = splice
        val guard = AudioOnlyTrackGuard(
            SpliceResetTsExtractor({ onResync -> safeTsExtractor(onResync) }, splice),
            policy = policy,
            onDropped = { pol, _ -> onGuardDropped(pol, key, gen) },
            onVideoAfterDrop = { pol -> onGuardVideoAfterDrop(pol, key, gen) },
            onVideoBytes = {
                if (policy == AudioOnlyStartPolicy.REMEMBERED) {
                    AudioOnlyChannelMemory.forget(key, "video bytes before the audio-only call")
                }
            },
        )
        val continuous: Extractor = ContinuousTsExtractor(guard, splice = splice)
        buildList {
            fmp4?.let { add(it) }
            add(object : Extractor by continuous {
                override fun sniff(
                    input: androidx.media3.extractor.ExtractorInput,
                ): Boolean = true
            })
        }.toTypedArray()
    }

    // MARK Live Rewind (task #143)

    /** True while playback runs from the local timeshift buffer instead of
     *  the direct live stream. Gates the stall watchdog and the LAN/WAN
     *  terminal-error rebuild, both of which would otherwise yank playback
     *  back to the live URL mid-rewind. */
    @Volatile
    var isTimeshifting = false
        private set

    /**
     * Switch the shared player onto the local timeshift buffer starting at
     * [fromWallMs] (wall-clock). The live tee keeps rolling: the buffer
     * continues to grow while the user is paused or rewound, exactly like
     * a cable DVR. Returns false when no buffer session is active.
     */
    /** Consecutive timeshift-error recoveries this rewind stint; reset on
     *  every fresh direct tune. Caps the error->tail retry loop. */
    private var timeshiftErrorRetries = 0

    /** GH #65: last splice-gap marker hopped and how many consecutive
     *  times, so a pathological marker cannot loop the gap re-open. */
    private var lastGapKey: String? = null
    private var gapHops = 0

    /** Wall-clock of the last MediaSession pause on direct live (GH #62).
     *  The watchdog listener's resume branch uses it to mirror the chrome
     *  transport's long-pause switch onto the rewind buffer. Cleared on
     *  every resume; a chrome pause ALSO stamps it harmlessly (the chrome
     *  resume enters timeshift first, so the callback never consumes it). */
    @Volatile private var mediaPauseWallMs = 0L

    /** True between a player error and the next prime, so the playWhenReady=false
     *  that rides along with the failure is not mistaken for a user pause
     *  (session2.txt 19:57:48 phantom long-pause resume). */
    @Volatile private var errorPending = false

    /** Clear the pause stamp whenever playback is (re-)primed or fails; both
     *  paths drive playWhenReady themselves and neither is a user pause. */
    private fun clearPauseStamp(reason: String) {
        errorPending = false
        if (mediaPauseWallMs == 0L) return
        mediaPauseWallMs = 0L
        Log.d(TAG, "[REWIND] pause stamp cleared ($reason)")
    }

    /** Live Rewind can only buffer what the tee mirrors: raw MPEG-TS.
     *  PlayerScreen gates session start on this so HLS/DASH live channels
     *  never show a transport over a permanently empty buffer. */
    fun canBufferLiveRewind(url: String): Boolean = isRawTsUrl(url)

    /** The newest raw-TS live source's tee and its Call tracker, so a Live
     *  Rewind entry can take over that connection. */
    @Volatile private var liveTee: com.aeriotv.android.core.timeshift.TeeDataSource.Factory? = null
    @Volatile private var liveTeeTracker: LiveCallTracker? = null

    /**
     * Live Rewind entry from the direct live stream: hand the player's own
     * open connection to the buffer filler instead of closing it and opening
     * a second GET (Streamer 2026-11-01 19:35:33). The tracker leaves the
     * retire set, so later source swaps do not cancel the kept call; the
     * controller cancels it on Go Live or session end. Null when there is no
     * open live connection or a filler already feeds the buffer.
     */
    private fun prepareLiveTakeover(
        ts: com.aeriotv.android.core.timeshift.TimeshiftController,
    ): com.aeriotv.android.core.timeshift.TimeshiftController.LiveTakeover? {
        if (isTimeshifting || isCatchup || ts.isFilling()) return null
        val tee = liveTee?.active ?: return null
        val tracker = liveTeeTracker ?: return null
        val takeover = com.aeriotv.android.core.timeshift.TimeshiftController.LiveTakeover { tracker.cancelAll() }
        if (!tee.requestHandoff { src -> takeover.adopt(src) }) return null
        liveCallTrackers.remove(tracker)
        liveTeeTracker = null
        return takeover
    }

    fun playTimeshift(fromWallMs: Long): Boolean {
        val p = player ?: return false
        val ts = timeshift.get()
        if (ts.activeWriter == null) return false
        // Live Rewind entry owns the player now; a pending live re-tune would
        // yank it back to the channel.
        cancelUnavailableRetry("Live Rewind entry")
        val takeover = prepareLiveTakeover(ts)
        isTimeshifting = true
        isAdoptedLive = false
        val factory = com.aeriotv.android.core.timeshift.TimeshiftDataSource.Factory { ts.activeWriter }
        val item = MediaItem.Builder()
            .setUri(com.aeriotv.android.core.timeshift.TimeshiftDataSource.uri(fromWallMs))
            .setMediaId("live-rewind")
            .build()
        val source = ProgressiveMediaSource.Factory(factory, tsOnlyExtractorsFactory())
            .createMediaSource(item)
        _pipelineLabel.value = "ExoPlayer · Rewind TS"
        p.setMediaSource(source)
        p.prepare()
        p.playWhenReady = true
        ts.onEnterTimeshift(fromWallMs, takeover)
        if (takeover != null) {
            Log.i(TAG, "[REWIND] entered timeshift (no new live connection) at $fromWallMs")
        } else {
            Log.i(TAG, "[REWIND] entered timeshift at $fromWallMs")
        }
        return true
    }

    /**
     * GH #65: re-enter the buffer at an EXACT byte position; used to hop
     * a recorded splice gap. A wall-time entry interpolates within the
     * segment and could land back BEFORE the gap byte, re-throwing the
     * same discontinuity forever; the byte-addressed URI opens exactly
     * at the first post-gap byte (and the reader knows not to re-fire
     * markers at or before it).
     */
    private fun playTimeshiftAt(segName: String, byteOffset: Long, resumeWallMs: Long): Boolean {
        val p = player ?: return false
        val ts = timeshift.get()
        if (ts.activeWriter == null) return false
        isTimeshifting = true
        isAdoptedLive = false
        val factory = com.aeriotv.android.core.timeshift.TimeshiftDataSource.Factory { ts.activeWriter }
        val item = MediaItem.Builder()
            .setUri(
                com.aeriotv.android.core.timeshift.TimeshiftDataSource.uriAt(
                    segName, byteOffset, resumeWallMs,
                ),
            )
            .setMediaId("live-rewind")
            .build()
        val source = ProgressiveMediaSource.Factory(factory, tsOnlyExtractorsFactory())
            .createMediaSource(item)
        _pipelineLabel.value = "ExoPlayer · Rewind TS"
        p.setMediaSource(source)
        p.prepare()
        p.playWhenReady = true
        ts.onEnterTimeshift(resumeWallMs)
        Log.i(TAG, "[REWIND] entered timeshift at $segName+$byteOffset (wall $resumeWallMs)")
        return true
    }

    /**
     * True while the player reads a kept channel's buffer at its live edge,
     * fed by that channel's own kept connection ([playRetainedLive]). Holder
     * gates treat it like timeshift (no direct-stream watchdog), but the UI
     * reads it as live. Cleared by any real rewind, Go Live, re-prime or stop.
     */
    @Volatile
    var isAdoptedLive = false
        private set

    /** Wall ms the adopted-live tune started, for the first-frame log. */
    private var adoptedLiveTuneAtMs = 0L

    /**
     * Keep Recent Channels Live re-tune with NO new server connection (Apple
     * parity: the kept remuxer's live window resumes with no new ingest).
     * The kept channel's own fill connection keeps appending to [writer];
     * the player reads that buffer from [ADOPT_LIVE_CUSHION_MS] behind its
     * head and follows it at 1x. The cushion is wider than Dispatcharr's
     * 8 to 9.5 s delivery bursts so the reader never catches the write head
     * between bursts. All bytes are local, so first frame needs no network.
     */
    fun playRetainedLive(
        writer: com.aeriotv.android.core.timeshift.TimeshiftWriter,
        url: String,
        title: String?,
        subtitle: String?,
        artworkUri: android.net.Uri?,
        channelId: String,
    ): Boolean {
        if (writer.closed || writer.headWallMs <= writer.tailWallMs) return false
        val p = appContext?.let { acquireOrCreate(it) } ?: player ?: return false
        // A tune from outside the holder, like playUrl: a recovery of the
        // previous channel that is still waiting must not tune it under this
        // one once the kept feed ends and goLive() primes this channel.
        playbackSession.begin()
        val ts = timeshift.get()
        val from = (writer.headWallMs - ADOPT_LIVE_CUSHION_MS).coerceAtLeast(writer.tailWallMs)
        isCatchup = false
        timeshiftErrorRetries = 0
        lastGapKey = null
        gapHops = 0
        // The direct URL stays the channel's, so Go Live, a feed end and the
        // failover hooks re-tune the right stream.
        lastPlayUrl = url
        lastPlayTitle = title
        lastPlaySubtitle = subtitle
        lastPlayArtworkUri = artworkUri
        lastPlayDrmType = null
        lastPlayDrmKey = null
        currentChannelIdForRebuild = channelId
        currentChannelId = channelId
        clearPauseStamp("adopted live")
        resetWatchdogStateForNewStream()
        setVideoTrackEnabled(!radioVideoOff)
        liveFailover.disarm()
        tracer.markTuneStart(title, "live")
        primeGeneration += 1
        resetForceHlsCushion("prime")
        isTimeshifting = true
        isAdoptedLive = true
        adoptedLiveTuneAtMs = SystemClock.elapsedRealtime()
        ts.onAdoptedFillEnded = { id ->
            mainHandler.post {
                if (isAdoptedLive && currentChannelId == id) {
                    Log.i(TAG, "[RETAIN] kept feed ended under adopted playback -> direct tune")
                    goLive()
                }
            }
        }
        val factory = com.aeriotv.android.core.timeshift.TimeshiftDataSource.Factory {
            ts.activeWriter?.takeIf { it === writer } ?: writer
        }
        val item = MediaItem.Builder()
            .setUri(com.aeriotv.android.core.timeshift.TimeshiftDataSource.uri(from))
            .setMediaId("live-rewind")
            .setMediaMetadata(
                MediaMetadata.Builder()
                    .setTitle(title)
                    .setArtist(subtitle)
                    .setDisplayTitle(title)
                    .setSubtitle(subtitle)
                    .setArtworkUri(artworkUri)
                    .build(),
            )
            .build()
        val source = ProgressiveMediaSource.Factory(factory, tsOnlyExtractorsFactory())
            .createMediaSource(item)
        _pipelineLabel.value = "ExoPlayer · Kept Live TS"
        val staleCalls = takeLiveCallTrackers()
        p.setMediaSource(source)
        retireLiveCalls(p, staleCalls)
        p.prepare()
        p.playWhenReady = true
        Log.i(
            TAG,
            "[RETAIN] adopted live start ch=$title from=${writer.headWallMs - from}ms behind head, " +
                "buffer ${(writer.headWallMs - writer.tailWallMs) / 1000}s",
        )
        return true
    }

    private val mainHandler by lazy { android.os.Handler(android.os.Looper.getMainLooper()) }

    /** Return to the live edge by re-tuning the DIRECT live stream. This blacks the
     *  screen ~1s while it re-primes (same cost as a channel tune) but it is CORRECT:
     *  a "smooth" seek to the buffer head instead STARVES -- you can only play as far
     *  as the recorder has written (~1x realtime), so there is no buffer-ahead cushion
     *  at the edge and the player constantly catches the write head and re-buffers
     *  (device: constant frame flashing, GH #33 2026-07-15). The direct stream pulls
     *  its own buffer-ahead off the live feed, so it plays smoothly at the edge. A
     *  truly smooth go-live would need a background direct re-prime + seamless swap. */
    fun goLive() {
        if (!isTimeshifting) return
        isTimeshifting = false
        isAdoptedLive = false
        audioOnlyInRejoinWindow = false
        timeshift.get().onGoLive()
        val url = lastPlayUrl ?: return
        Log.i(TAG, "[REWIND] go live -> re-tune direct stream")
        primeUrl(url, lastPlayTitle, lastPlaySubtitle, lastPlayArtworkUri)
    }

    /** True when playback is at the live edge: on the direct stream, or (in timeshift
     *  mode) with the playhead within 5s of the buffer head. Lets a smooth
     *  go-live-to-buffer-head still read as "live" for the LIVE indicators. */
    fun isAtLiveEdge(): Boolean {
        if (!isTimeshifting || isAdoptedLive) return true
        val w = rewindWindow() ?: return true
        val pos = currentRewindWallMs() ?: return true
        return pos >= w[1] - 5_000
    }

    // GH #33 cast rewind: read-only accessors so the cast RECEIVER can drive the
    // SAME rewind buffer the on-TV chrome scrubs (via playTimeshift/goLive) and
    // report the window/playhead back to the phone remote, without the receiver
    // needing its own TimeshiftController reference. Reads run on the ExoPlayer
    // main thread (the cast control listener's Main.immediate scope).

    /** Current wall-clock playhead while rewound, or null at the live edge / no
     *  session. Mirrors the on-TV formula (baseWallMs + raw player position). */
    fun currentRewindWallMs(): Long? =
        if (isTimeshifting) {
            timeshift.get().state.value.baseWallMs + (player?.currentPosition ?: 0L)
        } else {
            null
        }

    /** The rewind window as [tailWallMs, headWallMs], read FRESH off the active
     *  writer (the non-lagging source the on-TV commitScrubWall also reads), or
     *  null when no rewind session is rolling. */
    fun rewindWindow(): LongArray? =
        timeshift.get().activeWriter?.let { longArrayOf(it.tailWallMs, it.headWallMs) }

    /** True while the shared player runs a catch-up (server archive)
     *  replay inside the unified live player (task #148). Gates the same
     *  live-only machinery [isTimeshifting] gates - the stall watchdog,
     *  forceReload, and the terminal-error live re-prime would all yank
     *  playback back to the LIVE channel mid-replay. */
    @Volatile
    var isCatchup = false
        private set

    // Catch-up decoder-reclaim self-heal state: the last playCatchup args so
    // onPlayerError can replay the exact tune, a bounded retry counter, and a
    // flag so the retry replay doesn't reset its own counter.
    private var lastCatchupUrl: String? = null
    private var lastCatchupTitle: String? = null
    private var lastCatchupSubtitle: String? = null
    private var lastCatchupArtworkUri: android.net.Uri? = null
    private var catchupDecodeRetries = 0
    private var catchupRetryPass = false

    /**
     * Tune the shared player onto a catch-up timeshift URL. Raw MPEG-TS,
     * unseekable by design (Dispatcharr serves an estimated-length
     * stream) - seeks are URL re-tunes handled by the caller via
     * CatchupUrlBuilder.rebuildForOffset, mirroring VODPlayerScreen's
     * model. Deliberately NO tee (an archive replay must never fill the
     * Live Rewind buffer) and NO watchdog/failover. `lastPlayUrl` is left
     * pointing at the live channel so exiting catch-up can re-tune it.
     */
    fun playCatchup(
        url: String,
        title: String? = null,
        subtitle: String? = null,
        artworkUri: android.net.Uri? = null,
    ): Boolean {
        val p = player ?: appContext?.let { acquireOrCreate(it) } ?: return false
        // A catch-up tune ends the live session it replaces: a live recovery
        // still waiting must not fire after the viewer leaves catch-up. The
        // holder's own catch-up retries land here too, which is harmless: no
        // delayed live recovery belongs to a catch-up session.
        playbackSession.begin()
        if (isTimeshifting) {
            isTimeshifting = false
            timeshift.get().onGoLive()
        }
        isCatchup = true
        timeshiftErrorRetries = 0
        lastGapKey = null
        gapHops = 0
        if (!catchupRetryPass) catchupDecodeRetries = 0
        lastCatchupUrl = url
        lastCatchupTitle = title
        lastCatchupSubtitle = subtitle
        lastCatchupArtworkUri = artworkUri
        resetWatchdogStateForNewStream()
        setVideoTrackEnabled(!radioVideoOff)
        val mediaMetadata = MediaMetadata.Builder()
            .setTitle(title)
            .setArtist(subtitle)
            .setDisplayTitle(title)
            .setSubtitle(subtitle)
            .setArtworkUri(artworkUri)
            .build()
        val mediaItem = MediaItem.Builder()
            .setUri(url)
            .setMediaId("catchup")
            .setMediaMetadata(mediaMetadata)
            .build()
        tracer.markTuneStart(title, "catchup")
        _pipelineLabel.value = "ExoPlayer · Catch-up TS"
        val staleCalls = takeLiveCallTrackers()
        val source = ProgressiveMediaSource.Factory(
            tracer.wrapDataSourceFactory(httpDataSourceFactory(isLive = true)),
            tsOnlyExtractorsFactory(),
        )
            // A Dispatcharr connection-limit refusal is shown, never re-GET.
            .setLoadErrorHandlingPolicy(DispatcharrConnectionLimit.LoadErrorPolicy())
            .createMediaSource(mediaItem)
        p.setMediaSource(source)
        retireLiveCalls(p, staleCalls)
        p.prepare()
        p.playWhenReady = true
        Log.i(TAG, "[CATCHUP] tuned archive replay")
        return true
    }

    /**
     * Set the media item + start loading. Equivalent of MPV's
     * mpv.command("loadfile", url). Pass [title] / [subtitle] /
     * [artworkUri] for the MediaSession notification + lock-screen
     * art.
     *
     * This is the entry for callers OUTSIDE the holder, and it starts a new
     * playback session: any recovery of the previous session that is still
     * waiting (decoder retry, URL re-probe, player rebuild, rate-limit
     * countdown) gives up instead of tuning the old channel under this one.
     * Inside the holder call [primeUrl], which stays in the session.
     */
    fun playUrl(
        url: String,
        title: String? = null,
        subtitle: String? = null,
        artworkUri: android.net.Uri? = null,
        drmLicenseType: String? = null,
        drmLicenseKey: String? = null,
        channelId: String? = null,
    ) {
        playbackSession.begin()
        primeUrl(url, title, subtitle, artworkUri, drmLicenseType, drmLicenseKey, channelId)
    }

    /** The tune itself. The holder's own recoveries and re-primes call this
     *  directly so they stay in the session they belong to (a recovery that
     *  started a new session would cancel its own follow-up). */
    @Suppress("NAME_SHADOWING")
    private fun primeUrl(
        url: String,
        title: String? = null,
        subtitle: String? = null,
        artworkUri: android.net.Uri? = null,
        // GH #27: #KODIPROP DRM signalling for encrypted DASH channels
        // (license_type + license_key). Null for everything else.
        drmLicenseType: String? = null,
        drmLicenseKey: String? = null,
        // Channel id of the stream being primed (live tunes pass it). Stamped
        // onto currentChannelIdForRebuild so the terminal-error rebuild hook is
        // always asked about the channel actually playing (session2.txt
        // 19:56:49 wrong-channel re-prime). Internal re-primes pass null and
        // keep the existing id.
        channelId: String? = null,
    ) {
        // Self-heal: a channel tap can land before the persistent window's
        // factory ran, or after destroy() released the instance. Swallowing
        // the call here left the screen dead until the user picked a
        // DIFFERENT channel (PlayerScreen stamps currentChannelId after this
        // call, so re-selecting the same one was a no-op).
        // Learned live start buffer. ONLY live tunes get a raised gate: a VOD,
        // catch-up or DVR source is a seekable file served as fast as the link
        // allows, so the bursty-feed problem this solves does not exist there
        // and a deeper gate would only slow the open.
        // Developer Force HLS: Dispatcharr live only (path match); a re-prime of
        // an already rewritten url is left as is (never double-added).
        val url = if (PlaybackTracer.urlKind(url) == "live") {
            ForceHls.apply(url, "live tune")
        } else url
        // Developer Force HLS: resolve the entry 302 ONCE off the main thread
        // and re-enter with the token playlist. Media3 reloads a media
        // playlist from the URL it was given, so handing it the entry URL
        // would mint a new server client every target duration.
        if (ForceHls.isEntryUrl(url) && forceHlsResolveSkipUrl != url) {
            val hdrs = httpHeaders
            val gen = ++forceHlsResolveGeneration
            forceHlsTuneAtMs = SystemClock.elapsedRealtime()
            prefScope.launch {
                val t0 = SystemClock.elapsedRealtime()
                val session = ForceHls.resolveSession(url, forceHlsRequestHeaders(hdrs))
                withContext(Dispatchers.Main) {
                    if (gen != forceHlsResolveGeneration) return@withContext
                    val ms = SystemClock.elapsedRealtime() - t0
                    if (session != null) {
                        setForceHlsSession(session)
                        Log.i(ForceHls.TAG, "[FORCE-HLS] resolved in ${ms}ms; playing token playlist")
                        primeUrl(session.playlistUrl, title, subtitle, artworkUri, drmLicenseType, drmLicenseKey, channelId)
                    } else if (ForceHls.isNotHls(url)) {
                        // Entry 302'd to a non-HLS target: TS path now, no retry loop.
                        primeUrl(ForceHls.stripHls(url), title, subtitle, artworkUri, drmLicenseType, drmLicenseKey, channelId)
                    } else {
                        Log.w(ForceHls.TAG, "[FORCE-HLS] could not resolve the entry redirect in ${ms}ms; opening the entry URL directly")
                        forceHlsResolveSkipUrl = url
                        primeUrl(url, title, subtitle, artworkUri, drmLicenseType, drmLicenseKey, channelId)
                    }
                }
            }
            return
        }
        forceHlsResolveSkipUrl = null
        val forcedHls = ForceHls.isForcedHlsUrl(url)
        val kind = PlaybackTracer.urlKind(url)
        val effectiveChannelId = channelId ?: currentChannelIdForRebuild
        // A learned hold-back expires after 30 minutes so one bad session cannot
        // pin a channel's start buffer forever (Logan 2026-09-12). A missing
        // timestamp (prefs written before the stamp existed) reads as expired.
        val learnedEntry =
            if (kind == "live") effectiveChannelId?.let { cachedLiveStartBuffers[it] } else null
        val learnedAgeMs =
            learnedEntry?.let { System.currentTimeMillis() - it.learnedAtMs } ?: 0L
        val learnedExpired = learnedEntry != null && learnedAgeMs > HOLDBACK_LEARNED_TTL_MS
        if (learnedExpired && learnedEntry != null) {
            Log.i(
                TAG,
                "[HOLDBACK] learned ${learnedEntry.ms}ms expired " +
                    "(age ${learnedAgeMs / 60_000L}m), using base $LIVE_START_GATE_DEFAULT_MS ms",
            )
        }
        val learnedGateMs = if (learnedExpired) 0 else learnedEntry?.ms ?: 0
        if (!forcedHls && !learnedExpired && learnedEntry != null && learnedEntry.ms > 0) {
            restampLearnedOnUse(effectiveChannelId!!, learnedEntry)
        }
        // Forced HLS skips the learned TS start gate: the playlist's own
        // target duration governs the start, not the TS burst shape.
        // Forced HLS starts on one Dispatcharr burst plus margin so the first
        // 5 to 6 s burst gap does not drain a 1.2 s start buffer.
        // Audio-only hold-back (tickAudioOnlyBurst): stored under its own key,
        // written only by audio-only tunes, so a video tune never reads it.
        val audioOnlyLearnedMs =
            if (kind == "live" && !forcedHls) audioOnlyHoldBackMs(effectiveChannelId) else 0
        // A tune known to be audio-only before it starts (Radio Mode, a
        // declared radio channel, or one remembered audio-only) never starts
        // on less than 3 segments' worth of audio (6 s), Apple parity with
        // the 3x targetDuration audio-only join (2026-10-15: 2x chopped from
        // the first seconds on a clean AAC feed). Video tunes are unchanged.
        val knownAudioOnly = kind == "live" && !forcedHls &&
            audioOnlyPolicyFor(effectiveChannelId) != AudioOnlyStartPolicy.UNKNOWN
        val audioOnlyGateMs = if (knownAudioOnly) maxOf(audioOnlyLearnedMs, AUDIO_ONLY_START_GATE_MIN_MS)
        else audioOnlyLearnedMs
        val startGateMs = if (forcedHls) FORCE_HLS_START_GATE_MS
        else if (audioOnlyGateMs > 0) {
            if (audioOnlyLearnedMs > 0) {
                val e = cachedLiveStartBuffers.getValue(effectiveChannelId + AUDIO_ONLY_HOLDBACK_KEY_SUFFIX)
                Log.i(
                    TAG,
                    "[AVP-HOLDBACK] learned ${e.ms / 1000}s (audio-only, age " +
                        "${(System.currentTimeMillis() - e.learnedAtMs) / 60_000L}m, 30d TTL)",
                )
                restampLearnedOnUse(
                    effectiveChannelId!! + AUDIO_ONLY_HOLDBACK_KEY_SUFFIX,
                    cachedLiveStartBuffers.getValue(effectiveChannelId + AUDIO_ONLY_HOLDBACK_KEY_SUFFIX),
                )
            }
            Log.i(
                TAG,
                "[HOLDBACK] ch=${title ?: "?"} audio-only start gate $audioOnlyGateMs ms " +
                    "(learned $audioOnlyLearnedMs ms, floor $AUDIO_ONLY_START_GATE_MIN_MS ms when known audio-only)",
            )
            maxOf(LIVE_START_GATE_DEFAULT_MS, learnedGateMs.coerceAtMost(LIVE_START_GATE_MAX_MS), audioOnlyGateMs)
                .coerceAtMost(AUDIO_ONLY_HOLDBACK_MAX_MS)
        }
        else maxOf(LIVE_START_GATE_DEFAULT_MS, learnedGateMs)
            .coerceAtMost(LIVE_START_GATE_MAX_MS)
        if (forcedHls) {
            Log.i(ForceHls.TAG, "[FORCE-HLS] learned TS start gate skipped")
            Log.i(ForceHls.TAG, "[FORCE-HLS] start gate $startGateMs ms")
            forceHlsTargetOffsetMs = hlsLiveOffsetFor(
                effectiveChannelId,
                audioOnly = audioOnlyPolicyFor(effectiveChannelId) != AudioOnlyStartPolicy.UNKNOWN,
            )
            // Fast start, then spend the cushion at the first stall: resume
            // only once a full target offset is buffered again.
            Log.i(ForceHls.TAG, "[FORCE-HLS] rebuffer gate $forceHlsTargetOffsetMs ms")
            if (forceHlsTuneAtMs == 0L) forceHlsTuneAtMs = SystemClock.elapsedRealtime()
        } else {
            forceHlsTuneAtMs = 0L
        }
        Log.i(TAG, "[HOLDBACK] ch=${title ?: "?"} start gate $startGateMs ms (learned $learnedGateMs ms)")
        desiredStartGateMs = startGateMs
        desiredForcedHls = forcedHls
        if (kind == "live") lastTuneWasForcedHls = forcedHls
        // acquireOrCreate rebuilds when the gate changed (DefaultLoadControl is
        // fixed at build time). Doing it HERE, before the source is primed, is
        // what keeps a raised gate out of a running playback.
        val p = appContext?.let { acquireOrCreate(it) } ?: player ?: run {
            Log.w(TAG, "playUrl called before acquireOrCreate and no context cached")
            return
        }
        // Remember the args so the stall watchdog can re-prime the same stream;
        // reset its state for this fresh stream.
        if (isTimeshifting) {
            // A re-prime path (follow-poller, LAN/WAN flip, watchdog) can
            // land here mid-rewind; without this the controller stayed in
            // timeshifting=true and the independent filler streamed the
            // full live feed for the rest of the session.
            timeshift.get().onGoLive()
        }
        isTimeshifting = false
        isAdoptedLive = false
        isCatchup = false
        timeshiftErrorRetries = 0
        lastGapKey = null
        gapHops = 0
        lastPlayUrl = url
        // A fresh prime restarts the repeat-stall window; the rejoin cooldown
        // deliberately survives it, since a rejoin IS a re-prime.
        lastLiveUnderrunAtMs = 0L
        audioOnlyBurstHandled = false
        audioOnlyBurstSinceMs = 0L
        audioOnlyHandledGapEndMs = 0L
        audioOnlyHoldBackNowMs = 0
        audioOnlyRaiseCount = 0
        audioOnlyPendingRejoinMs = 0
        clearAudioOnlyHold()
        audioOnlyCapLogged = false
        audioOnlyRejoinDeferredLogged = false
        audioOnlySpacingLogged = false
        audioOnlyInRejoinWindow = false
        audioOnlyBlockedLogged = false
        lastPlayTitle = title
        lastPlaySubtitle = subtitle
        lastPlayArtworkUri = artworkUri
        lastPlayDrmType = drmLicenseType
        lastPlayDrmKey = drmLicenseKey
        // Restamped from effectiveChannelId: a gate rebuild above goes through
        // destroy(), which clears currentChannelIdForRebuild, so an internal
        // re-prime (channelId == null) would otherwise lose the id the
        // terminal-error rebuild hook needs.
        // Both ids: [STALL] and the other reporters read currentChannelId, and a
        // failover / unavailable recovery re-primes through here after stop()
        // nulled it, which is why every stall line after a recovery said
        // ch=null (Streamer 2026-09-14, 13:54:43 onward).
        effectiveChannelId?.let {
            currentChannelIdForRebuild = it
            currentChannelId = it
        }
        clearPauseStamp("re-prime")
        // A caller-supplied channel id is a real tune (channel change, user
        // Retry): the clean-end reconnect budget starts over.
        if (channelId != null) resetCleanEndBudget()
        if (kind == "live") liveTuneWallSec = System.currentTimeMillis() / 1000.0
        resetWatchdogStateForNewStream()
        // watchdogReloadEnabled is kept current by the collector in init{}; the
        // cached value reflects the latest pref without blocking the main thread.
        // Foreground playback wants video; re-enable it in case an Android Auto
        // session previously dropped the video track on this shared player --
        // UNLESS a companion remote explicitly asked for Audio Only, which a
        // watchdog/poller re-prime must not undo.
        setVideoTrackEnabled(!radioVideoOff)
        tracer.markTuneStart(title, kind)
        primeGeneration += 1
        resetForceHlsCushion("prime")
        noteSourceOpen(url, effectiveChannelId)
        val staleCalls = takeLiveCallTrackers()
        val source = wrapForSwitchSkip(
            url, buildMediaSource(url, title, subtitle, artworkUri, drmLicenseType, drmLicenseKey),
        )
        // Streamer 2026-11-01 18:20:19: on a live channel change the previous
        // channel's c2.dolby.ac3.decoder was reclaimed only AFTER the new AC-3
        // codec was created, and the new one died with DEAD_OBJECT. stop() is
        // queued on the playback thread ahead of setMediaSource/prepare, so the
        // renderers are disabled and the old codecs released before the next
        // channel creates decoders of the same MIME type.
        if (kind == "live" && channelId != null && p.playbackState != Player.STATE_IDLE) {
            Log.i(TAG, "[CODEC] releasing previous decoders before tune ch=$effectiveChannelId")
            p.stop()
        }
        liveTuneCanWalk = kind == "live" && liveFailover.canWalk(effectiveChannelId)
        liveIngestReadTimeoutMs =
            if (liveTuneCanWalk) LiveStreamFailover.WALK_INGEST_TIMEOUT_MS.toInt() else liveReadTimeoutMs
        if (liveTuneCanWalk) {
            Log.i(TAG, "[FAILOVER] ingest timeout ${liveIngestReadTimeoutMs}ms (walk-capable) ch=$effectiveChannelId")
        }
        p.setMediaSource(source)
        retireLiveCalls(p, staleCalls)
        p.prepare()
        p.playWhenReady = true
        // Arm the silent-start deadline for live only. A caller-supplied
        // channelId IS a user-initiated tune (internal re-primes pass null and
        // keep the walk's tried set).
        if (kind == "live") {
            liveFailover.onLiveTune(effectiveChannelId, title, userInitiated = channelId != null)
        } else {
            liveFailover.disarm()
        }
    }

    private fun httpDataSourceFactory(isLive: Boolean = false, stripAuth: Boolean = false): DataSource.Factory {
        // GH #32: live (raw-TS Dispatcharr proxy) playback goes through OkHttp,
        // not Media3's DefaultHttpDataSource. On Android 16 the HttpURLConnection
        // that DefaultHttpDataSource wraps can open the connection to the chunked
        // TS proxy but never deliver any bytes -- ExoPlayer sits in BUFFERING with
        // no error and the picture stays black. A working Android 14 device runs
        // the identical code and renders frames in ~2s, so it's an OS-level
        // HttpURLConnection quirk. OkHttp is consistent across OS versions and is
        // already the app's HTTP client everywhere else.
        if (isLive) return liveHttpDataSourceFactory()
        // On demand, catch-up, recordings, HLS and DASH: OkHttp under the shared
        // sign-in redirect rule (PlaybackHttp, RedirectAuthRule). The
        // DefaultHttpDataSource this replaces re-sent X-API-Key and
        // Authorization on every redirect hop, to any host.
        // Apply Dispatcharr API-key / custom User-Agent. The User-Agent header
        // (if present) replaces the default. Always send a real player
        // User-Agent: without one the request carried the platform default
        // ("Dalvik/2.1.0 ..."), which Xtream reseller panels' anti-restream WAFs
        // drop on LIVE ("connection closed before status line") while leaving
        // VOD /movie/ files ungated. iOS does the same (PlayerView
        // headers.isEmpty -> DeviceInfo.defaultUserAgent).
        val headers = if (stripAuth) RedirectAuthRule.withoutSignIn(httpHeaders) else httpHeaders
        val factory = PlaybackHttp.factory(headers, DEFAULT_PLAYBACK_USER_AGENT)
        // Same 429 rules as the OkHttp live path (StreamGate).
        return StreamGate.Factory(factory, headers)
    }

    /** OkHttp-backed [DataSource.Factory] for live raw-TS playback (GH #32).
     *  Mirrors the DefaultHttpDataSource header/User-Agent handling: a custom
     *  UA header (if the active source supplies one) wins, otherwise the real
     *  player UA; remaining headers (Dispatcharr X-API-Key etc.) ride as default
     *  request properties. The UA is set via [OkHttpDataSource.Factory.setUserAgent]
     *  so it is never duplicated as a second header. */
    private fun liveHttpDataSourceFactory(): DataSource.Factory {
        val headerUa = httpHeaders.entries
            .firstOrNull { it.key.equals("User-Agent", ignoreCase = true) }
            ?.value
        val calls = LiveCallTracker(liveHttpClient, pendingRetireGate).also { liveCallTrackers.add(it) }
        val factory = OkHttpDataSource.Factory(calls)
            .setUserAgent(okHttpSafeUserAgent(headerUa ?: DEFAULT_PLAYBACK_USER_AGENT))
        val nonUaHeaders = okHttpSafeHeaders(
            httpHeaders.filterKeys { !it.equals("User-Agent", ignoreCase = true) },
        )
        if (nonUaHeaders.isNotEmpty()) factory.setDefaultRequestProperties(nonUaHeaders)
        val authMode = when {
            nonUaHeaders.keys.any { it.equals("X-API-Key", true) } -> "X-API-Key"
            nonUaHeaders.entries.any { it.key.equals("Authorization", true) && it.value.startsWith("Bearer", true) } -> "Bearer"
            else -> "none"
        }
        android.util.Log.i("AerioLiveSource", "live factory headers=[${nonUaHeaders.keys.sorted().joinToString(",")}] " +
            "auth=$authMode uaCustom=${headerUa != null}")
        return factory
    }

    /**
     * Call.Factory for ONE live media source that remembers its recent Calls
     * so a superseded source's socket can be closed. ExoPlayer cancels the
     * loader on stop / a new source, but the loading thread sits in a blocking
     * OkHttp read that neither the cancel flag nor a thread interrupt breaks,
     * so the old Dispatcharr connection stayed open until the next burst
     * (~10 s) or the read timeout. Same discipline as TimeshiftController's
     * fill: cancel the CALL. A cancel after [cancelAll] applies to any late
     * retry the dying source still makes.
     *
     * [openGate] orders a same-player tune: the superseded source's Calls are
     * cancelled on the playback looper right after setMediaSource (so their
     * read failure reports as a canceled load), and a prepared player can start
     * the NEW source's loader before that post runs. The new source therefore
     * waits on the gate before issuing its first request, so the old
     * Dispatcharr connection is always closed before the new one opens (a
     * per-user stream limit otherwise counts both). Bounded so a player
     * released before the post runs can never wedge the loader thread.
     */
    private class LiveCallTracker(
        private val client: OkHttpClient,
        private val openGate: java.util.concurrent.CountDownLatch? = null,
    ) : okhttp3.Call.Factory {
        private val calls = ArrayDeque<okhttp3.Call>()
        private var cancelled = false

        override fun newCall(request: okhttp3.Request): okhttp3.Call {
            openGate?.let { gate ->
                if (gate.count > 0L) {
                    val closed = try {
                        gate.await(RETIRE_GATE_MAX_WAIT_MS, java.util.concurrent.TimeUnit.MILLISECONDS)
                    } catch (_: InterruptedException) {
                        Thread.currentThread().interrupt()
                        false
                    }
                    if (!closed) Log.w(TAG, "[TUNE] stale live connection not closed after ${RETIRE_GATE_MAX_WAIT_MS}ms; opening anyway")
                }
            }
            val call = client.newCall(request)
            synchronized(this) {
                if (cancelled) {
                    call.cancel()
                } else {
                    // A source opens one connection at a time; older entries
                    // are finished, so a short history is enough.
                    calls.addLast(call)
                    while (calls.size > 4) calls.removeFirst()
                }
            }
            return call
        }

        fun cancelAll() {
            val snapshot = synchronized(this) {
                cancelled = true
                calls.toList().also { calls.clear() }
            }
            snapshot.forEach { it.cancel() }
        }
    }

    /** Live sources built so far whose connections have not been retired. */
    private val liveCallTrackers = java.util.concurrent.CopyOnWriteArrayList<LiveCallTracker>()

    /** Detach every live source's tracker. Take this BEFORE building the next
     *  source so the new one is never in the set that gets cancelled. */
    private fun takeLiveCallTrackers(): List<LiveCallTracker> {
        val stale = liveCallTrackers.toList()
        liveCallTrackers.removeAll(stale.toSet())
        // A gate nobody retired (a take with no source swap after it) must
        // never hold a later source.
        pendingRetireGate?.countDown()
        pendingRetireGate = if (stale.isEmpty()) null else java.util.concurrent.CountDownLatch(1)
        return stale
    }

    /** Opens when the stale Calls taken by the latest [takeLiveCallTrackers]
     *  have been cancelled; live sources built in between wait on it before
     *  their first request (see [LiveCallTracker]). Main thread only. */
    private var pendingRetireGate: java.util.concurrent.CountDownLatch? = null

    /** Cancel [stale] Calls once ExoPlayer has released the old period.
     *  Posted to the playback looper, so it runs after the stop /
     *  setMediaSource already queued there has cancelled the loader: the
     *  resulting read failure then reports as a canceled load, never as a
     *  load error the reconnect / 503 / stall paths would act on. */
    private fun retireLiveCalls(p: ExoPlayer, stale: List<LiveCallTracker>) {
        val gate = pendingRetireGate
        pendingRetireGate = null
        if (stale.isEmpty()) {
            gate?.countDown()
            return
        }
        val posted = android.os.Handler(p.playbackLooper).post {
            try {
                stale.forEach { it.cancelAll() }
            } finally {
                gate?.countDown()
            }
        }
        if (!posted) {
            // Playback looper already gone: nothing is loading, close now.
            stale.forEach { it.cancelAll() }
            gate?.countDown()
        }
    }

    /**
     * GH #32: okhttp3 (the client behind the live + Android Auto DataSources)
     * enforces strict RFC-7230 header validation and throws
     * IllegalArgumentException on ANY header name/value byte that is < 0x20
     * (except tab) or >= 0x7f. The old [DefaultHttpDataSource] path -- Android's
     * vendored okhttp-2.x under HttpURLConnection, used for VOD/DVR until those
     * moved to OkHttp too (PlaybackHttp, which sanitizes the same way) --
     * silently accepted those bytes. So a Dispatcharr source carrying a stray
     * non-ASCII / control char in a custom header (or a device whose Build.MODEL
     * puts a non-ASCII char in the default UA) opened fine on VOD/DVR yet nuked
     * LIVE playback: the throw fires inside OkHttpDataSource.open() building the
     * request, propagates as Loader.UnexpectedLoaderException -> the terminal
     * ERROR_CODE_IO_UNSPECIFIED ("Unexpected IllegalArgumentException") the user
     * sees, and the picture stays black. Sanitize to exactly the set okhttp3
     * permits: a clean value passes through byte-for-byte (reference-equal map
     * returned, no behavior change for the 99% case), and only an illegal value
     * is repaired -- matching what the lenient HttpURLConnection path effectively
     * did. Never log the header VALUE (it may carry an API key); log only the
     * name and that a repair happened, so the offending header is visible in a
     * shared debug log without leaking the secret.
     */
    private fun okHttpSafeHeaders(headers: Map<String, String>): Map<String, String> {
        if (headers.isEmpty()) return headers
        var changed = false
        val out = LinkedHashMap<String, String>(headers.size)
        for ((name, value) in headers) {
            if (!isOkHttpSafeHeaderName(name)) {
                changed = true
                Log.w(TAG, "GH#32: dropped request header with illegal name (len=${name.length}) for okhttp")
                continue
            }
            val safe = sanitizeOkHttpHeaderValue(value)
            if (safe !== value) {
                changed = true
                Log.w(TAG, "GH#32: stripped illegal char(s) from '$name' header value for okhttp")
            }
            out[name] = safe
        }
        return if (changed) out else headers
    }

    /** Sanitize a User-Agent for okhttp3; falls back to the default UA if the
     *  value would otherwise be empty after stripping illegal chars. */
    /** Force HLS resolve/DELETE go through a bare OkHttpClient whose default
     *  UA is "okhttp/x.y"; send the player's User-Agent instead so the server
     *  sees the same client identity as the playlist and segment requests. */
    private fun forceHlsRequestHeaders(headers: Map<String, String>): Map<String, String> {
        val ua = headers.entries.firstOrNull { it.key.equals("User-Agent", ignoreCase = true) }?.value
        val rest = headers.filterKeys { !it.equals("User-Agent", ignoreCase = true) }
        return rest + ("User-Agent" to okHttpSafeUserAgent(ua ?: DEFAULT_PLAYBACK_USER_AGENT))
    }

    private fun okHttpSafeUserAgent(ua: String): String =
        sanitizeOkHttpHeaderValue(ua).ifBlank { DEFAULT_PLAYBACK_USER_AGENT }

    /** okhttp3 Headers.checkValue: legal chars are tab or 0x20..0x7e. Returns
     *  the same instance when already clean (so callers can cheaply detect a
     *  no-op via referential equality). */
    private fun sanitizeOkHttpHeaderValue(value: String): String {
        if (value.all { it == '\t' || it.code in 0x20..0x7e }) return value
        return buildString(value.length) {
            for (c in value) if (c == '\t' || c.code in 0x20..0x7e) append(c)
        }
    }

    /** okhttp3 Headers.checkName: legal name chars are 0x21..0x7e (no space,
     *  no control chars). An empty or otherwise illegal name is unrepairable. */
    private fun isOkHttpSafeHeaderName(name: String): Boolean =
        name.isNotEmpty() && name.all { it.code in 0x21..0x7e }

    /** OkHttp client for live playback. The long read timeout keeps a silent
     *  connection alive across Dispatcharr's server-side dead-source failover
     *  (Issue #17), matching the value the old DefaultHttpDataSource live path
     *  used. followSslRedirects mirrors setAllowCrossProtocolRedirects. */
    private val liveHttpClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(30, TimeUnit.SECONDS)
            .readTimeout(liveReadTimeoutMs.toLong(), TimeUnit.MILLISECONDS)
            // No stream opens while the server is paused after a 429, and a
            // lockout 429 on a stream pauses it (StreamGate, shared spec).
            .addInterceptor(StreamGate.interceptor)
            // A second open to a channel another player still holds waits up
            // to 3 s for that connection to go ([SINGLE-CONN]).
            .addInterceptor(LiveConnectionRegistry.interceptor)
            // A tune that can walk member streams keeps its ingest open for
            // the whole walk, not the 55 s floor.
            .addInterceptor { chain ->
                val ms = liveIngestReadTimeoutMs
                if (ms == liveReadTimeoutMs) chain.proceed(chain.request())
                else chain.withReadTimeout(ms, TimeUnit.MILLISECONDS).proceed(chain.request())
            }
            .eventListener(LiveConnectionRegistry.eventListener)
            .followRedirects(true)
            .followSslRedirects(true)
            .addNetworkInterceptor(ForceHls.redirectTokenInterceptor)
            // GH #159: a Redirect-profile 302 points at the provider; never
            // carry Dispatcharr's X-API-Key, Authorization, or Cookie there, or
            // over an https-to-http hop (the shared rule, installed last).
            // A URL from before the playlist moved is rebuilt on its current
            // address, or sent without the key (StreamAddresses).
            .let(com.aeriotv.android.core.network.StreamAddresses::install)
            .let(RedirectAuthRule::install)
            .build()
    }

    /** GH #159: the provider URL a redirected live open landed on when it
     *  answered with HLS. buildMediaSource routes exactly this URL to HLS. */
    @Volatile private var upstreamHlsUrl: String? = null

    private fun isRawTsUrl(url: String): Boolean {
        if (url == upstreamHlsUrl) return false
        // Developer Force HLS: a Dispatcharr live URL asking for HLS is a
        // playlist, so every TS-only path (tee, switch skip, stall nets) skips it.
        if (ForceHls.isForcedHlsUrl(url)) return false
        if (url.endsWith(".ts", ignoreCase = true)) return true
        // Dispatcharr / Xtream proxy URLs that have no file extension
        // but ARE raw MPEG-TS. The path shape is the strongest signal:
        //   /proxy/ts/stream/<uuid>
        //   /live/<user>/<pass>/<id>.ts
        //   /stream/<id>.ts
        if (url.contains("/proxy/ts/", ignoreCase = true)) return true
        if (url.contains("/live/", ignoreCase = true) && !url.contains(".m3u8")) return true
        return false
    }

    /**
     * Composable-unmount hook. Does NOT release ExoPlayer; the
     * persistent-view architecture keeps it alive across screen
     * transitions. Media3's setVideoSurface(null) cleanly releases
     * the surface binding without tearing down decode state.
     */
    fun detach() {
        val p = player ?: return
        p.setVideoSurface(null)
    }

    /** Stop playback without releasing the player. Used by the X-close
     *  and the mini's 3rd-Back dismiss. Equivalent of MPV's
     *  command("stop"). From outside the holder this ends the playback
     *  session; the holder's own stops call [stopPipeline]. */
    fun stop() {
        endSessionFromOutside()
        stopPipeline()
    }

    /** The stop itself, without ending the session: a failure that stops the
     *  pipeline to show a card (Channel Unavailable, a limit notice) keeps
     *  its notice and its pending retry. */
    private fun stopPipeline() {
        // Every user close, cast takeover, TV leave, multiview launch and
        // playlist switch lands here: a pending Channel Unavailable retry must
        // never resurrect a session that was ended. Before the null-player
        // guard, since the retry needs no player to be armed.
        cancelUnavailableRetry("stop")
        // A stopped session has nothing left to keep paused.
        pausedBySession = false
        val p = player ?: return
        resetForceHlsCushion("stop")
        _pipelineLabel.value = null
        forceHlsResolveGeneration++
        forceHlsSession?.let { session ->
            forceHlsSession = null
            val hdrs = httpHeaders
            prefScope.launch { ForceHls.endSession(session, forceHlsRequestHeaders(hdrs)) }
        }
        // A deliberate stop outranks any waiting clean-end reconnect.
        cleanEndJob?.cancel()
        cleanEndJob = null
        currentChannelId = null
        currentChannelIdForRebuild = null
        // Disarm the stall watchdog so a deliberate stop isn't seen as a wedge.
        hasReachedPlaybackRestart = false
        lastPlayUrl = null
        isCatchup = false
        // Adopted-live reads a local buffer whose feed the timeshift
        // controller owns (it is handed back to the kept list on close).
        if (isAdoptedLive) {
            isAdoptedLive = false
            isTimeshifting = false
        }
        // Cancel the first-byte deadline and any in-flight walk step with the
        // pipeline but KEEP the tried set: an internal retry is the same tune
        // on the same channel and re-arms through playUrl.
        liveFailover.halt("player stopped")
        val staleCalls = takeLiveCallTrackers()
        p.stop()
        retireLiveCalls(p, staleCalls)
        p.clearMediaItems()
    }

    /** GH #22: true when there is nothing actually playing or loading --
     *  no player, or a player sitting in STATE_IDLE. PlayerScreen's prime
     *  gate consults this so a stale currentChannelId latch (any stop path
     *  that missed clearing it) can never skip the prime against a dead
     *  player and strand the user on a silent black screen. */
    fun isIdle(): Boolean {
        val p = player ?: return true
        return p.playbackState == Player.STATE_IDLE
    }

    fun setPaused(paused: Boolean) {
        // A viewer pause during a gate or audio-only hold ends the hold
        // silently, so the hold's release can never undo the viewer's pause.
        if (paused) {
            if (resumeGateActive) clearResumeGateSilently()
            if (audioOnlyHoldActive) endAudioOnlyHold("viewer pause", resume = false)
        } else {
            // An in-app resume ends a media session pause.
            pausedBySession = false
        }
        player?.playWhenReady = !paused
    }

    /** Paused as the viewer sees it: a resume gate or audio-only hold is a
     *  buffering wait, not a pause, so it reads as playing (wantsToPlay). */
    fun isPaused(): Boolean = !wantsToPlay()

    /** True when the viewer wants playback running: playWhenReady, or a hold
     *  that drops playWhenReady only to fill the buffer. The chrome and the
     *  media session read this so a hold shows buffering, never Play. */
    fun wantsToPlay(): Boolean {
        val p = player ?: return false
        return ResumeGatePolicy.wantsToPlay(p.playWhenReady, resumeGateActive, audioOnlyHoldActive)
    }

    /** True while a hold (resume gate or audio-only) is dropping playWhenReady. */
    fun isHoldingForBuffer(): Boolean = player != null && (resumeGateActive || audioOnlyHoldActive)

    /**
     * Enable / disable the video track on the shared player. Android Auto plays
     * audio-only (no video on the car screen while driving), so the Auto session
     * disables video to avoid decoding frames with no surface; the foreground
     * PlayerScreen re-enables it via [playUrl]. Must be called on the main
     * thread (ExoPlayer requirement).
     */
    fun setVideoTrackEnabled(enabled: Boolean) {
        val p = player ?: return
        p.trackSelectionParameters = p.trackSelectionParameters
            .buildUpon()
            .setTrackTypeDisabled(C.TRACK_TYPE_VIDEO, !enabled)
            .build()
    }

    /**
     * Radio Mode keeps the video track off (RadioMode sets and clears it).
     * [playUrl]'s unconditional video re-enable exists for the Android Auto
     * case; without this flag any re-prime (follow-poller, stall watchdog,
     * LAN/WAN flip, a Radio channel switch) would bring video back while
     * Radio Mode plays. The user-facing Audio Only mode it used to back was
     * removed (Radio Mode replaces it, 2026-10-13).
     */
    @Volatile
    var radioVideoOff = false

    /** Full teardown for the X-close button. Releases the codec,
     *  audio renderer, and DataSource. Next acquire creates fresh. From
     *  outside the holder this ends the playback session; the holder's own
     *  rebuilds call [releasePlayer] and re-tune the same session. */
    fun destroy() {
        endSessionFromOutside()
        releasePlayer()
    }

    /** The teardown itself, without ending the session. */
    private fun releasePlayer() {
        // Holder release (app exit, recreate heals): no retry outlives it.
        cancelUnavailableRetry("destroy")
        val p = player ?: return
        player = null
        _playerInstance.value = null
        resumeGateActive = false
        clearAudioOnlyHold()
        currentChannelId = null
        currentChannelIdForRebuild = null
        // Full teardown clears the stream-failover walk and any pending
        // "Channel is stopping" retry.
        stoppingRetryJob?.cancel()
        stoppingRetryJob = null
        // A waiting clean-end reconnect must not outlive the player.
        cleanEndJob?.cancel()
        cleanEndJob = null
        liveFailover.resetWalk()
        watchdogJob?.cancel()
        watchdogJob = null
        lastPlayUrl = null
        val staleCalls = takeLiveCallTrackers()
        try {
            tracer.tracedPlayer = null
            p.removeAnalyticsListener(tracer.analyticsListener)
            p.removeListener(LoggingPlayerListener)
            p.removeListener(watchdogListener)
            p.release()
        } catch (t: Throwable) {
            Log.w(TAG, "ExoPlayer release failed", t)
        } finally {
            // release() blocks until the playback thread let go of the
            // loaders, so the stale Calls can be cancelled right here.
            staleCalls.forEach { it.cancelAll() }
            pendingRetireGate?.countDown()
            pendingRetireGate = null
            PlaybackActivityTracker.playerReleased()
        }
    }

    private fun armWatchdog() {
        // Steady playback: a later same-channel reopen earns a fresh quick retry.
        sameChannelQuickRetryUsed = false
        hasReachedPlaybackRestart = true
        lastPositionAdvanceAtMs = SystemClock.elapsedRealtime()
        lastKnownPositionMs = player?.currentPosition ?: 0L
        lastBufferAdvanceAtMs = lastPositionAdvanceAtMs
        lastKnownBufferedPositionMs = player?.bufferedPosition ?: 0L
        // Measure the no-frame window from steady playback, not from prime,
        // so a slow cold start is never mistaken for a black screen.
        if (!videoFrameRendered) streamPrimedAtMs = lastPositionAdvanceAtMs
    }

    private fun startWatchdog() {
        if (watchdogJob?.isActive == true) return
        lastWatchdogTickAtMs = 0L
        watchdogJob = watchdogScope.launch {
            while (isActive) {
                delay(watchdogPollMs)
                val p = player ?: continue
                val now = SystemClock.elapsedRealtime()
                // Steady-state heartbeat ([PERF] + [FEED], one pair per 15s).
                tracer.tick(p)

                // Jank discount. This loop runs on Main.immediate, so a tick
                // arriving well past its schedule means the MAIN THREAD was
                // hung (EPG scroll on a weak device, GC storm). Playback
                // starved by that same hang looks "stale" without the stream
                // being at fault -- don't count the hang against it.
                // (Chromecast field report 2026-07-18.)
                if (lastWatchdogTickAtMs != 0L) {
                    val overshoot = (now - lastWatchdogTickAtMs) - watchdogPollMs
                    if (overshoot > 2_000L) {
                        // Cap at `now`: an unbounded bump after a very long
                        // gap would park the baselines in the future and
                        // blind the watchdog for that long.
                        lastPositionAdvanceAtMs =
                            minOf(lastPositionAdvanceAtMs + overshoot, now)
                        lastBufferAdvanceAtMs =
                            minOf(lastBufferAdvanceAtMs + overshoot, now)
                    }
                }
                lastWatchdogTickAtMs = now

                // Surface presence for the no-first-frame net (GH #178).
                if (!surfaceExpectedToRender(p)) {
                    surfaceLiveSinceMs = 0L
                } else if (surfaceLiveSinceMs == 0L) {
                    surfaceLiveSinceMs = now
                    surfaceLivePosMs = p.currentPosition
                    if (lastPlayUrl != null && !videoFrameRendered && streamPrimedAtMs != 0L) {
                        Log.i(
                            TAG,
                            "[SURFACE] visible surface ${p.surfaceSize.width}x${p.surfaceSize.height} " +
                                "with no first frame yet; first-frame clock starts now ch=$currentChannelId",
                        )
                    }
                }

                // Ingest freshness, sampled EVERY tick (before any of the
                // early-outs below), so [ingestAgeMs] is honest for the
                // Dispatcharr follow-poller and for the stall status here.
                val bufferedNow = p.bufferedPosition
                if (bufferedNow != lastKnownBufferedPositionMs) {
                    lastKnownBufferedPositionMs = bufferedNow
                    lastBufferAdvanceAtMs = now
                }
                // "Ingest" is BYTES, the same clock as the [FEED] lines
                // (PlaybackTracer.onBytes). Streamer 2026-11-01: the old
                // buffer-advance clock said "ingest quiet 23024ms" while [FEED]
                // showed bytes every 3 to 4 s, because the extractor could not
                // turn the switched stream's bytes into samples. Buffer growth
                // still drives the stale-reload discriminator below.
                val ingestStaleNowMs = minOf(now - lastBufferAdvanceAtMs, tracer.feedSinceTune().second)
                // A frozen frame is never silent (field 2026-09-14: the stream
                // was stopped server-side and the picture sat frozen ~30s with
                // no message). Once bytes stop arriving on a live channel we
                // intend to play, show the existing "Reconnecting" status until
                // they flow again or the unavailable card takes over.
                val stallWatchLive = lastPlayUrl?.let { isRawTsUrl(it) } == true &&
                    p.playWhenReady && !isTimeshifting && !isCatchup &&
                    (hasReachedPlaybackRestart || videoFrameRendered) &&
                    !_streamUnavailable.value
                // "Starving" is a draining buffer, never a quiet socket. This
                // proxy bursts (8 to 9.5 s gaps with 10 s buffered), so silence
                // only counts while the buffer ahead of the playhead has drained
                // under STALL_BUFFER_AHEAD_MS, or on a real BUFFERING underrun.
                // That is an internal signal only (logged, mirrors
                // [isLiveIngestStalled] for the follow-poller). With the start
                // gate at 1200 ms the buffer routinely sits under 1.5 s between
                // bursts while the picture plays perfectly (Streamer 2026-09-14:
                // ~1 s Reconnecting flashes every few seconds at 60 fps), so the
                // OVERLAY waits for playback itself to stop: a rebuffer after
                // READY, the playhead frozen >= STALL_OVERLAY_FROZEN_MS, or the
                // buffer effectively empty with ingest silent. It clears as soon
                // as the playhead moves again.
                val bufferAheadNowMs = (bufferedNow - p.currentPosition).coerceAtLeast(0L)
                val lowBuffer = bufferAheadNowMs < STALL_BUFFER_AHEAD_MS
                val ingestSilent = ingestStaleNowMs >= INGEST_STALL_STATUS_MS
                val underrunBuffering =
                    p.playWhenReady && p.playbackState == Player.STATE_BUFFERING
                val starvingNow = stallWatchLive && lowBuffer && (ingestSilent || underrunBuffering)
                if (starvingNow != liveStarving) {
                    liveStarving = starvingNow
                    Log.i(
                        TAG,
                        if (starvingNow) {
                            "[STALL] starving: buffered ahead ${bufferAheadNowMs}ms, " +
                                "ingest quiet ${ingestStaleNowMs}ms ch=$currentChannelId"
                        } else {
                            "[STALL] fed: buffered ahead ${bufferAheadNowMs}ms ch=$currentChannelId"
                        },
                    )
                }
                val probePos = p.currentPosition
                val playheadAdvanced = probePos != stallProbePositionMs
                if (playheadAdvanced) {
                    stallProbePositionMs = probePos
                    stallProbeAdvanceAtMs = now
                }
                // Running baseline for the frozen clock (StallOverlayPolicy):
                // the listener stamps each "should now be running" transition;
                // this catches any transition it did not see, one tick late at
                // worst, and forgets the stamp while playback is not running.
                if (p.playWhenReady && p.playbackState == Player.STATE_READY) {
                    if (stallRunningSinceMs == 0L) stallRunningSinceMs = now
                } else {
                    stallRunningSinceMs = 0L
                }
                val playheadFrozen = StallOverlayPolicy.isPlayheadFrozen(
                    now, playheadAdvanced, stallProbeAdvanceAtMs, stallRunningSinceMs,
                )
                // An audio-only pause-to-fill hold freezes the playhead on
                // purpose; Radio Mode shows Buffering for it, not Reconnecting.
                // The start gate is not a stall. Z Fold 5 2026-12-09 (and the
                // same code in v0.5.15): on healthy tunes the first frame
                // renders while the load control still holds playback for its
                // ~8 s start gate, which arms stallWatchLive through
                // videoFrameRendered; the BUFFERING hold then read as an
                // underrun ("playback stalled: state=2 frozen=true buffered
                // ahead 7236ms, ingest quiet 0ms") and "Reconnecting..." showed
                // over live video for ~2 s until READY. That rule and the
                // post-READY running baseline live in StallOverlayPolicy.
                val reallyStalled = stallWatchLive && !audioOnlyHoldActive &&
                    StallOverlayPolicy.isStalled(
                        nowMs = now,
                        playbackState = p.playbackState,
                        playWhenReady = p.playWhenReady,
                        playheadAdvanced = playheadAdvanced,
                        lastAdvanceAtMs = stallProbeAdvanceAtMs,
                        runningSinceMs = stallRunningSinceMs,
                        bufferAheadMs = bufferAheadNowMs,
                        ingestQuietMs = ingestStaleNowMs,
                        reachedPlaybackRestart = hasReachedPlaybackRestart,
                    )
                if (reallyStalled) {
                    if (!ingestStallStatusShown) {
                        ingestStallStatusShown = true
                        Log.i(
                            TAG,
                            "[STALL] playback stalled: state=${p.playbackState} " +
                                "frozen=$playheadFrozen buffered ahead ${bufferAheadNowMs}ms, " +
                                "ingest quiet ${ingestStaleNowMs}ms ch=$currentChannelId; showing Reconnecting",
                        )
                        liveFailover.publishServerStatus("Reconnecting...")
                    }
                } else if (ingestStallStatusShown &&
                    (!stallWatchLive || playheadAdvanced)
                ) {
                    ingestStallStatusShown = false
                    Log.i(
                        TAG,
                        "[STALL] cleared: playback advancing, buffered ahead ${bufferAheadNowMs}ms " +
                            "ch=$currentChannelId; hiding Reconnecting",
                    )
                    liveFailover.publishServerStatus(null)
                }

                // Live resume gate: runs before every heal below, because while it
                // holds, playWhenReady is false and the stale-position check
                // deliberately skips the stream.
                noteSwitchWindowTick(p, now)
                tickResumeGate(p, now)
                tickAudioOnlyBurst(now)
                if (audioOnlyHoldActive) tickAudioOnlyHold(p, now)
                tickForceHlsCushion(p, now)

                // Cold-start NO-DATA net (never-started stream). Runs INDEPENDENT
                // of hasReachedPlaybackRestart: a dead Dispatcharr proxy stream
                // delivers zero bytes, never reaches READY, and would otherwise be
                // invisible to every heal below and hang on black forever (field:
                // 57s+). Android analog of iOS libmpv network-timeout=30. If we
                // still intend to play, no frame has rendered, we have not reached
                // steady playback, the player is still BUFFERING, and NOTHING has
                // arrived since prime, then after the threshold (1) reconnect once
                // -- a fresh GET to the same /proxy/ts/stream/<uuid> url, which also
                // gives Dispatcharr a chance to re-select a live stream -- and (2)
                // if still no bytes, surface "Channel unavailable" instead of black.
                // Issue #17: give a live Dispatcharr channel a MUCH longer ceiling
                // (the held-open connection is where the proxy fails a dead source
                // over to a working one server-side); VOD/other keep the tight net.
                val coldStartUrl = lastPlayUrl
                val coldStartIsLive = coldStartUrl != null && isRawTsUrl(coldStartUrl)
                // A walk-capable tune: the failover walk owns the silence and
                // ends in Channel Unavailable itself when every stream is
                // tried, so the net only bounds a walk that never finished.
                val coldStartCeilingMs = when {
                    coldStartIsLive && liveTuneCanWalk -> LiveStreamFailover.WALK_INGEST_TIMEOUT_MS
                    coldStartIsLive -> liveNoDataStartupThresholdMs
                    else -> noDataStartupThresholdMs
                }
                // Bytes flowing but nothing decoded: a local decoder fault, not
                // a dead stream (Streamer 2026-11-01 18:20, 47 MB delivered
                // while the old net said "no bytes" and walked every stream).
                // Counted at the data source, so a buffered position stuck at 0
                // behind a dead codec no longer reads as network silence.
                if (coldStartIsLive && coldStartUrl != null && p.playWhenReady &&
                    !hasReachedPlaybackRestart && !videoFrameRendered && !audioOnlyHoldActive &&
                    p.playbackState == Player.STATE_BUFFERING && p.currentPosition <= 0L
                ) {
                    val (feedBytes, sinceLastByte) = tracer.feedSinceTune()
                    val elapsedMs = now - streamPrimedAtMs
                    val flowing = LiveNoProgressPolicy.isFlowing(feedBytes, sinceLastByte)
                    val codecErr = codecErrorAtMs
                    val codecErrDue = codecErr != 0L && codecErr >= streamPrimedAtMs &&
                        now - codecErr >= CODEC_ERROR_REBUILD_MS
                    val verdict = LiveNoProgressPolicy.decide(
                        elapsedMs, coldStartCeilingMs, feedBytes, sinceLastByte, decodedProgress = false,
                    )
                    if (flowing && (verdict == LiveNoProgressPolicy.Verdict.REBUILD || codecErrDue)) {
                        Log.w(
                            TAG,
                            "[NO-DATA] bytes flowing (${feedBytes / 1024} KB in budget) but no decoded " +
                                "progress; rebuilding player ch=$currentChannelId",
                        )
                        if (rebuildForCodec(
                                "media", if (codecErrDue) "codec error, no progress" else "no decoded progress",
                                "no decoded progress",
                            )
                        ) {
                            continue
                        }
                    }
                    // Flowing feed with the rebuild budget spent, or still
                    // inside its budget: never declare the stream unavailable.
                    if (flowing) {
                        if (codecRebuildsThisTune >= MAX_CODEC_REBUILDS_PER_TUNE &&
                            elapsedMs >= coldStartCeilingMs
                        ) {
                            Log.w(
                                TAG,
                                "[NO-DATA] bytes flowing but no decoded progress after " +
                                    "$codecRebuildsThisTune rebuilds ch=$currentChannelId; surfacing unavailable",
                            )
                            markStreamUnavailable()
                        }
                        continue
                    }
                }
                if (coldStartUrl != null && p.playWhenReady && !hasReachedPlaybackRestart &&
                    !videoFrameRendered && p.playbackState == Player.STATE_BUFFERING &&
                    p.currentPosition <= 0L && p.bufferedPosition <= 0L &&
                    now - streamPrimedAtMs >= coldStartCeilingMs
                ) {
                    val deadMs = now - streamPrimedAtMs
                    if (coldStartIsLive) {
                        // The long read timeout already held this connection open
                        // across the server-side failover. Nothing arrived by the
                        // ceiling => the whole channel is dead. Reconnecting here
                        // would only abandon the connection the proxy is advancing
                        // on, so surface "unavailable" directly.
                        Log.w(TAG, "[NO-DATA] live no bytes after ${deadMs}ms ch=$currentChannelId; surfacing unavailable")
                        markStreamUnavailable()
                    } else {
                        when (noDataHealAttempts) {
                            0 -> if (forceReload("startup-no-data=${deadMs}ms")) noDataHealAttempts = 1
                            else -> {
                                noDataHealAttempts = 2
                                Log.w(TAG, "[NO-DATA] no bytes after reconnect ch=$currentChannelId (${deadMs}ms); surfacing unavailable")
                                markStreamUnavailable()
                            }
                        }
                    }
                    continue
                }

                // Only when we intend to play, have a url to reload, and aren't at
                // end-of-stream. Steady gate: skip a TRUE cold start (never reached
                // steady AND never rendered a frame -- the cold-start net above owns
                // that). But once a frame HAS rendered, keep monitoring even if the
                // steady flag later drops: a stream that played then wedged (proxy
                // dropped our read / decoder hung) clears hasReachedPlaybackRestart
                // WITHOUT a reload, and used to fall through BOTH the cold-start net
                // (needs !videoFrameRendered + 0 position) and this position-stall
                // check -- so it froze forever with no recovery (Shield field freeze
                // 2026-07-15: status 404 / read wedged, no reload for >1min).
                if (lastPlayUrl == null || isTimeshifting || isCatchup || !p.playWhenReady ||
                    (!hasReachedPlaybackRestart && !videoFrameRendered) ||
                    p.playbackState == Player.STATE_ENDED
                ) {
                    continue
                }
                // Black-screen net. Runs before the position check because an
                // advancing audio position is exactly what masks this failure.
                // videoFormat != null excludes radio/audio-only feeds; the
                // disabled-types check excludes deliberate Audio Only mode.
                val noFrameCandidate = watchdogReloadEnabled &&
                    !videoFrameRendered &&
                    p.isPlaying &&
                    p.videoFormat != null &&
                    !p.trackSelectionParameters.disabledTrackTypes.contains(C.TRACK_TYPE_VIDEO)
                // GH #178: no visible surface means no frame CAN render (app in
                // the background, screen off). Not a dead surface; wait for one.
                if (noFrameCandidate && surfaceLiveSinceMs == 0L &&
                    now - streamPrimedAtMs >= noVideoFrameThresholdMs &&
                    noSurfaceSkipLoggedForPrimeMs != streamPrimedAtMs
                ) {
                    noSurfaceSkipLoggedForPrimeMs = streamPrimedAtMs
                    Log.i(
                        TAG,
                        "[RECOVER] no first frame but no visible surface (appStarted=${isAppStarted()} " +
                            "surface=${p.surfaceSize.width}x${p.surfaceSize.height}); not a dead surface, " +
                            "no-frame net waits for a surface ch=$currentChannelId",
                    )
                }
                // The no-frame clock runs from the later of the prime and the
                // surface's arrival, so a surface attached after a background
                // tune gets the full threshold, and a genuinely dead surface
                // in the foreground is still caught.
                val surfaceAfterPrime = surfaceLiveSinceMs > streamPrimedAtMs
                if (noFrameCandidate && surfaceLiveSinceMs != 0L &&
                    now - maxOf(streamPrimedAtMs, surfaceLiveSinceMs) >= noVideoFrameThresholdMs
                ) {
                    // GH #107 dead-surface signal, measured not parsed: the
                    // AUDIO clock has genuinely advanced this far past the
                    // prime (so the pipeline is healthy and decoding) while the
                    // video renderer has a format, video is not disabled, and
                    // NO first frame ever arrived. That is exactly the state
                    // "Could not find corresponding native window for surface"
                    // produces. A re-prime cannot fix it - the surface is gone -
                    // so skip straight to the full rebuild.
                    val audioAdvancedMs =
                        if (surfaceAfterPrime) p.currentPosition - surfaceLivePosMs else p.currentPosition
                    if (audioAdvancedMs >= DEAD_SURFACE_AUDIO_ADVANCE_MS &&
                        noFrameHealAttempts == 0
                    ) {
                        noFrameHealAttempts = 2
                        Log.w(
                            TAG,
                            "[RECOVER] surface dead; rebuilding (audio +${audioAdvancedMs}ms, " +
                                "no first frame ch=$currentChannelId)",
                        )
                        if (!rebuildPlayerAndSurface("surface dead")) noFrameHealAttempts = 3
                        continue
                    }
                    when (NoFrameHealLadder.next(noFrameHealAttempts)) {
                        NoFrameHealLadder.Step.RELOAD ->
                            if (forceReload("no-video-frame")) noFrameHealAttempts = 1
                        NoFrameHealLadder.Step.RECREATE -> { noFrameHealAttempts = 2; recreateForBlackScreen() }
                        NoFrameHealLadder.Step.UNAVAILABLE -> {
                            // This step used to log "giving up" and nothing
                            // else: audio over a black picture, no message.
                            // It now ends where the other ladders end, in the
                            // unavailable card with the decoder sentence.
                            noFrameHealAttempts = NoFrameHealLadder.SPENT
                            Log.w(
                                TAG,
                                "[BLACKSCREEN] still no frame after reload + recreate " +
                                    "ch=$currentChannelId; surfacing unavailable",
                            )
                            tracer.recover("no video frame after reload + recreate; surfacing unavailable")
                            publishFailure(
                                FailureCategory.DECODE_FAILED, null,
                                "No video frame after reload and player recreate",
                            )
                            markStreamUnavailable(autoRetry = NoFrameHealLadder.CARD_AUTO_RETRIES)
                        }
                        NoFrameHealLadder.Step.DONE -> Unit
                    }
                    continue
                }
                val pos = p.currentPosition
                // GH #43: CHANGE-detection, not a monotonic watermark. Media3
                // positions for sliding-window live HLS (plain public playlists
                // like TDTChannels) are window-relative and sawtooth around a
                // constant as the window trims, so healthy playback never beats
                // the recorded MAXIMUM - the old `pos > lastKnown` comparison
                // let both staleness clocks accrue on a perfectly playing
                // stream and reload-cycled every channel switch (cut + resume).
                // A truly wedged player reports a bit-identical frozen position
                // on every 1s poll (its media clock stopped), so `!=` keeps the
                // Shield raw-TS wedge true-positive while curing the HLS one.
                if (pos != lastKnownPositionMs) {
                    lastKnownPositionMs = pos
                    lastPositionAdvanceAtMs = now
                    consecutiveReloads = 0
                    continue
                }
                // Byte-ingest discriminator: bufferedPosition advancing while
                // render position is stuck = data IS arriving and the player
                // is honestly buffering (or the decoder is starved on a weak
                // device). A reload there throws away the buffer it just
                // built and re-primes a healthy connection -- the reload
                // storm that wedged Frankie's Chromecast. Only a stream whose
                // INGEST is also stale (wedged proxy read, dead source) gets
                // the stale reload; that is the Shield 2026-07-15 wedge this
                // check exists for.
                // GH #43: same change-detection rationale as the render
                // position above - bufferedPosition is window-relative too.
                // Sampled once per tick at the top of the loop.
                val staleMs = now - lastPositionAdvanceAtMs
                val ingestStaleMs = ingestStaleNowMs
                // Dispatcharr live bursts every 8 to 13 s (gaps up to ~15 s), and a
                // same-channel reopen during a quiet upstream trips stream_limit
                // (JayK 2026-09-15). Raw-TS live therefore needs 25 s of silence
                // AND an empty buffer; other sources keep the 6 s rule.
                val rawTsLive = lastPlayUrl?.let { isRawTsUrl(it) } == true
                val ingestReloadMs =
                    if (rawTsLive) LIVE_INGEST_RELOAD_SILENCE_MS else staleReloadThresholdMs
                val bufferOk = !rawTsLive || bufferAheadNowMs < STALL_OVERLAY_EMPTY_BUFFER_MS
                // Developer Force HLS: a rebuffer that is filling toward the
                // (long) resume gate is a deliberate hold, not a wedge.
                val forcedHlsHold = lastPlayUrl?.let(ForceHls::isForcedHlsUrl) == true &&
                    p.playbackState == Player.STATE_BUFFERING &&
                    bufferAheadNowMs < forceHlsTargetOffsetMs &&
                    now - lastBufferAdvanceAtMs < staleReloadThresholdMs
                if (forcedHlsHold) {
                    if (staleMs >= staleReloadThresholdMs) {
                        Log.i(ForceHls.TAG, "[FORCE-HLS] rebuffer hold ${bufferAheadNowMs}/${forceHlsTargetOffsetMs} ms; watchdog reload skipped")
                    }
                    continue
                }
                if (watchdogReloadEnabled &&
                    staleMs >= staleReloadThresholdMs &&
                    ingestStaleMs >= ingestReloadMs &&
                    bufferOk
                ) {
                    forceReload("stale=${staleMs}ms ingest-stale=${ingestStaleMs}ms")
                }
            }
        }
    }

    /** Re-prime the demuxer + decoder against the SAME url (mpv loadfile
     *  replace). Returns true when a reload actually ran (false while inside
     *  the cooldown or past the attempt cap). */
    private fun forceReload(reason: String): Boolean {
        if (isTimeshifting || isCatchup) return false
        if (inSwitchWindow() && !reason.startsWith("error:")) {
            Log.i(TAG, "[RECOVER] suppressed reload during switch window (reason=$reason)")
            return false
        }
        val p = player ?: return false
        val url = lastPlayUrl ?: return false
        val now = SystemClock.elapsedRealtime()
        // Exponential backoff: 5s before attempt 1, 10s before attempt 2,
        // 20s before attempt 3. Back-to-back re-primes on a struggling
        // device compound the problem (each throws away buffer + decoder
        // state); spacing them out gives a healthy-but-starved pipeline
        // room to recover on its own before the next hammer falls.
        val backoffMs = reloadCooldownMs shl consecutiveReloads.coerceAtMost(3)
        if (now - lastForcedReloadAtMs < backoffMs) return false
        if (consecutiveReloads >= maxConsecutiveReloads) {
            // GH #63: do NOT dead-end here. Giving up used to leave the player
            // frozen forever with every recovery net disarmed: this watchdog
            // capped out, the follow-poller parked on the cleared steady flag,
            // and the cold-start net never re-arms for an in-place reload. A
            // Dispatcharr failover that takes longer than the three reload
            // attempts (~35s of backoff) hit exactly that hole and only a
            // manual close/reopen recovered. Escalate to the standard
            // unavailable overlay instead: it stops playback, tells the user,
            // and auto-retries a FRESH connection every 5 seconds until the
            // server actually comes back.
            Log.w(
                TAG,
                "[MPV-RELOAD] in-place reloads exhausted ($consecutiveReloads) " +
                    "ch=$currentChannelId reason=$reason; escalating to unavailable overlay",
            )
            markStreamUnavailable()
            return false
        }
        lastForcedReloadAtMs = now
        consecutiveReloads++
        // A re-prime throws the buffer away, so any gate holding against it is
        // stale; the fresh stream is governed by the tune-path start gate.
        resumeGateActive = false
        clearAudioOnlyHold()
        Log.w(TAG, "[MPV-RELOAD] live stall reload ch=$currentChannelId reason=$reason attempt=$consecutiveReloads")
        clearPauseStamp("re-prime")
        tracer.recover("in-place reload reason=$reason attempt=$consecutiveReloads")
        tracer.markTuneStart(lastPlayTitle, PlaybackTracer.urlKind(url))
        // Disarm until the re-primed stream reaches steady playback again.
        hasReachedPlaybackRestart = false
        lastKnownPositionMs = 0L
        lastPositionAdvanceAtMs = now
        videoFrameRendered = false
        resetAudioOnly()
        streamPrimedAtMs = now
        lastKnownBufferedPositionMs = 0L
        lastBufferAdvanceAtMs = now
        primeGeneration += 1
        resetForceHlsCushion("prime")
        noteSourceOpen(url, currentChannelIdForRebuild ?: currentChannelId)
        val staleCalls = takeLiveCallTrackers()
        val source = wrapForSwitchSkip(
            url,
            buildMediaSource(
                url, lastPlayTitle, lastPlaySubtitle, lastPlayArtworkUri,
                lastPlayDrmType, lastPlayDrmKey,
            ),
        )
        p.setMediaSource(source)
        retireLiveCalls(p, staleCalls)
        p.prepare()
        p.playWhenReady = true
        return true
    }

    /**
     * Dispatcharr 503 handling for the live tune path (Nothing Phone
     * session4.txt 01:48:51, ESPN HD: HTTP 503 on every attempt, four ExoPlayer
     * retries then four in-place reloads, then "stream unavailable; stopping" --
     * no other stream was ever tried and the message guessed at a cause).
     *
     * The server always says WHY in the 503 body, so:
     *  - "Channel is stopping, retry shortly": the previous session for this
     *    channel is still being torn down (typically right after a cast ended).
     *    Wait the advertised Retry-After (1 s default, 3 s ceiling) and retry the
     *    SAME url, up to [Dispatcharr503.MAX_STOPPING_RETRIES] times, before
     *    anything else is attempted.
     *  - anything else ("No available streams for this channel", "Channel
     *    resources unavailable", a specific upstream error_reason): the server has
     *    already tried this channel's streams and failed, so waiting on this URL
     *    cannot help. Trigger the SAME failover walk the first-byte deadline uses,
     *    immediately.
     *
     * The user-facing text quotes the server verbatim either way; we never
     * substitute a guessed cause such as "too many connections".
     */
    private fun handleLive503(error: Throwable): Boolean {
        if (DispatcharrConnectionLimit.parse(error) != null) return false
        val info = Dispatcharr503.parse(error) ?: return false
        // Live only: VOD / catch-up / DVR have their own error paths and no
        // member-stream walk to fall back on.
        val url = lastPlayUrl ?: return false
        if (isTimeshifting || isCatchup || PlaybackTracer.urlKind(url) != "live") return false
        // The same 503 arrives twice: once as the load error, then again as the
        // terminal player error it turns into. Act once, but keep OWNING it both
        // times so the generic reload ladder stands down on the second arrival.
        val now = SystemClock.elapsedRealtime()
        if (live503HandledKey == url && now - live503HandledAtMs < LIVE_503_DEDUPE_MS) {
            return live503OwnedRecovery
        }
        live503HandledKey = url
        live503HandledAtMs = now
        live503OwnedRecovery = false
        serverReason = info.reason
        serverReasonFromField = info.fromErrorField
        if (!sameChannelQuickRetryUsed && sameChannelReopenAtMs != 0L &&
            now - sameChannelReopenAtMs <= SAME_CHANNEL_REOPEN_WINDOW_MS &&
            stoppingRetryJob?.isActive != true
        ) {
            sameChannelQuickRetryUsed = true
            Log.i(
                TAG,
                "[RECONNECT] same-channel reopen rejected, quick retry " +
                    "(503 \"${info.reason}\" ${now - sameChannelReopenAtMs}ms after reopen; " +
                    "retrying in ${SAME_CHANNEL_QUICK_RETRY_MS}ms)",
            )
            liveFailover.publishServerStatus("Reconnecting...")
            stoppingRetryJob = watchdogScope.launch {
                delay(SAME_CHANNEL_QUICK_RETRY_MS)
                if (lastPlayUrl != url) return@launch
                reprimeSameUrl("503 ${info.reason} same-channel quick retry")
            }
            live503OwnedRecovery = true
            return true
        }
        if (info.kind == Dispatcharr503.Kind.STOPPING) {
            // A teardown is the one case where waiting is the whole cure. The
            // failover walk must NOT run here: on the Streamer 2026-09-14
            // teardown it POSTed change_stream twice (both answered 504 "Stream
            // switch was not confirmed by the channel owner"), walked every
            // member stream, and recovered on the stream it started from, while
            // the five 1.2 s retries per cycle turned one server stop into 60
            // requests in 52 s. So: back off on the SAME url on the
            // 2/4/8/16/30 s ladder, up to a 60 s budget, then the unavailable
            // card with Retry.
            if (stoppingFirstAtMs == 0L) stoppingFirstAtMs = now
            val elapsedMs = now - stoppingFirstAtMs
            if (stoppingRetryJob?.isActive == true) {
                // One in-flight retry at a time: the duplicate copy of this same
                // 503 (load error, then the terminal player error) and any later
                // 503 arriving mid-wait must not double-schedule.
                live503OwnedRecovery = true
                return true
            }
            if (stoppingRetries >= Dispatcharr503.MAX_STOPPING_RETRIES ||
                elapsedMs >= Dispatcharr503.STOPPING_BUDGET_MS
            ) {
                Log.w(
                    TAG,
                    "[RECOVER] 503 reason=\"${info.reason}\" still stopping after " +
                        "${elapsedMs}ms / $stoppingRetries retries; surfacing unavailable",
                )
                markStreamUnavailable()
                live503OwnedRecovery = true
                return true
            }
            stoppingRetries += 1
            val attempt = stoppingRetries
            val waitMs = Dispatcharr503.stoppingDelayMs(
                attempt = attempt,
                retryAfterMs = info.retryAfterMs,
                elapsedMs = elapsedMs,
            )
            liveFailover.publishServerStatus("Reconnecting...")
            Log.i(
                TAG,
                "[RECOVER] 503 reason=\"${info.reason}\" backing off ${waitMs}ms " +
                    "then retrying same url ($attempt/${Dispatcharr503.MAX_STOPPING_RETRIES}, " +
                    "${elapsedMs}ms of ${Dispatcharr503.STOPPING_BUDGET_MS}ms budget spent)",
            )
            stoppingRetryJob = watchdogScope.launch {
                delay(waitMs)
                // A channel flip / teardown since the wait started means this
                // retry belongs to a stream nobody is watching any more.
                if (lastPlayUrl != url) return@launch
                reprimeSameUrl("503 ${info.reason} retry $attempt")
            }
            live503OwnedRecovery = true
            return true
        }
        // "No available streams", "Channel resources unavailable", a specific
        // upstream error_reason: start the walk now, and leave the generic
        // ladder running behind it -- the walk can legitimately find nothing to
        // switch to, and that case must still reach the unavailable card.
        liveFailover.onServer503(info.reason, info.fromErrorField)
        return false
    }

    // ---- repeated clean end (Dispatcharr "terminate on limit exceeded") ----
    // The server ends the OLDEST client's stream cleanly when a new client
    // takes the account's last slot, and the booted client sees nothing but a
    // clean end of stream. Reconnecting immediately boots the other device,
    // which reconnects in turn: two devices bouncing forever. So: always keep
    // reconnecting (a clean end is usually just a restarted stream), but back
    // off - now, 5 s, 15 s, 30 s, then every 60 s - and give up ONLY when
    // [StreamEndVerifier] can prove the account is at its stream limit with a
    // newer session elsewhere. Never on a guess.
    /** Clean ends in the current run: 1 = the first (immediate reconnect). */
    private var cleanEndStreak = 0
    /** Clean ends in a row whose session delivered under
     *  [StreamEndVerifier.EMPTY_SESSION_BYTES]. */
    private var cleanEndEmptyRun = 0
    /** When the reconnect after a clean end opened; 0 when none is pending. */
    private var cleanEndReconnectAtMs = 0L
    /** The scheduled reconnect (verification + backoff), if one is waiting. */
    private var cleanEndJob: Job? = null
    /** Wall clock (epoch seconds) at which the current live session opened,
     *  so the verifier can tell a NEWER session elsewhere from our own. */
    @Volatile private var liveTuneWallSec = 0.0

    /** Channel change, Retry, teardown: forget the streak and any wait. */
    private fun resetCleanEndBudget() {
        cleanEndStreak = 0
        cleanEndEmptyRun = 0
        cleanEndReconnectAtMs = 0L
        cleanEndJob?.cancel()
        cleanEndJob = null
    }

    /**
     * Main thread. A live stream ended cleanly ([source] = "ENDED") or the
     * follow-poller found the session dead after such an end. Returns true
     * when this owns recovery (a reconnect is scheduled, or the notice is up),
     * so the caller must not reconnect as well.
     */
    private fun onLiveCleanEnd(source: String): Boolean {
        val url = lastPlayUrl ?: return false
        if (isTimeshifting || isCatchup || PlaybackTracer.urlKind(url) != "live") return false
        if (_connectionLimit.value != null) return true
        // A reconnect is already waiting out its backoff; this end is the same
        // one seen twice (ENDED, then the follow-poller's dead session).
        if (cleanEndJob?.isActive == true) return true
        if (inSwitchWindow()) {
            Log.i(TAG, "[RECOVER] clean end ($source) during switch window; left to the switch watch")
            return false
        }
        // A dead session with no clean end behind it is the old wedge case:
        // leave the follow-poller's own re-prime alone.
        if (source != "ENDED" && cleanEndStreak == 0) return false
        val now = SystemClock.elapsedRealtime()
        val sinceReconnect = now - cleanEndReconnectAtMs
        // Only a session that delivered data counts as healthy playback: a
        // server that answers and closes after a few hundred bytes must not
        // restart the ladder every 60 s (Apple parity 890f521).
        val sessionBytes = tracer.feedSinceTune().first
        val delivered = sessionBytes >= StreamEndVerifier.EMPTY_SESSION_BYTES
        if (delivered) cleanEndEmptyRun = 0 else cleanEndEmptyRun += 1
        if (cleanEndEmptyRun >= StreamEndVerifier.EMPTY_ENDS_LIMIT) {
            Log.w(
                TAG,
                "[RECONNECT] upstream closed the live stream after $sessionBytes B; " +
                    "$cleanEndEmptyRun empty sessions in a row, stopping reconnects ch=$currentChannelId",
            )
            stopForVerifiedStreamEnd(url, "$cleanEndEmptyRun consecutive empty sessions")
            return true
        }
        cleanEndStreak = if (
            !delivered ||
            (cleanEndReconnectAtMs > 0L && sinceReconnect < StreamEndVerifier.HEALTHY_RESET_MS)
        ) {
            cleanEndStreak + 1
        } else {
            if (cleanEndStreak > 0) {
                Log.i(
                    TAG,
                    "[RECOVER] clean-end streak reset: ${sinceReconnect}ms of playback " +
                        "since the last reconnect ch=$currentChannelId",
                )
            }
            1
        }
        val streak = cleanEndStreak
        val backoffMs = StreamEndVerifier.backoffMs(streak)
        val channelUuid = StreamEndVerifier.channelUuidFromUrl(url)
        val connectedAtSec = liveTuneWallSec
        Log.w(
            TAG,
            "[RECOVER] clean end ($source) #$streak ch=$currentChannelId; " +
                "reconnecting in ${backoffMs}ms (session $sessionBytes B, empty in a row $cleanEndEmptyRun)",
        )
        tracer.recover("clean end ($source) #$streak; reconnect in ${backoffMs}ms")
        // The stream is gone and we are waiting; say so instead of freezing on
        // the last frame with no message. Deliberately NOT the stall
        // watchdog's flag: that clears the moment the (stopped) player stops
        // looking live, which would blank the status through the whole wait.
        // The next tune's first byte clears it (LiveStreamFailover).
        if (backoffMs > 0L) liveFailover.publishServerStatus("Reconnecting...")
        cleanEndJob = watchdogScope.launch {
            // Verification first: the ONLY way this ever stops for good. A
            // non-admin account, an old server or any transport failure
            // answers "not verified" and we just keep reconnecting.
            if (streak >= 2) {
                val verdict = StreamEndVerifier.verify(channelUuid, connectedAtSec)
                Log.i(
                    TAG,
                    "[RECOVER] clean end #$streak session check: " +
                        "${if (verdict.stopped) "AT LIMIT" else "not verified"} (${verdict.detail})",
                )
                if (verdict.stopped) {
                    withContext(Dispatchers.Main) { stopForVerifiedStreamEnd(url) }
                    return@launch
                }
            }
            if (backoffMs > 0L) delay(backoffMs)
            withContext(Dispatchers.Main) {
                if (_connectionLimit.value != null || isTimeshifting || isCatchup) return@withContext
                val target = lastPlayUrl ?: url
                Log.i(TAG, "[RECOVER] clean end #$streak: reconnecting ch=$currentChannelId")
                cleanEndReconnectAtMs = SystemClock.elapsedRealtime()
                // Keep the follow-poller (and the stall watchdog) from opening a
                // SECOND connection right behind this one.
                lastForcedReloadAtMs = cleanEndReconnectAtMs
                primeUrl(
                    target, lastPlayTitle, lastPlaySubtitle, lastPlayArtworkUri,
                    drmLicenseType = lastPlayDrmType, drmLicenseKey = lastPlayDrmKey,
                )
            }
        }
        return true
    }

    /** Verified boot: this account is at its stream limit and a newer session
     *  elsewhere took the slot. Stop everything until the user presses Retry. */
    private fun stopForVerifiedStreamEnd(url: String, reason: String = "verified at the stream limit") {
        if (_connectionLimit.value != null) return
        Log.w(TAG, "[RECOVER] stream end ($reason) ch=$currentChannelId; stopping, waiting for Retry")
        tracer.recover("stream end ($reason); stopping")
        cleanEndJob = null
        resetCleanEndBudget()
        stoppingRetryJob?.cancel()
        stoppingRetryJob = null
        reconnectUrl = lastPlayUrl ?: url
        reconnectChannelId = currentChannelIdForRebuild ?: currentChannelId ?: reconnectChannelId
        connectionLimitWasCatchup = false
        // No failover walk after this: forget it along with the pipeline.
        liveFailover.resetWalk()
        liveFailover.publishServerStatus(null)
        ingestStallStatusShown = false
        _connectionLimit.value = DispatcharrConnectionLimit.STREAM_ENDED
        stopPipeline()
    }

    /**
     * Dispatcharr connection-limit refusal on a live or catch-up tune: record
     * the notice, stop the pipeline (no reconnect, no failover walk, no
     * Reconnecting status) and keep what Retry needs. Returns true when the
     * error was a limit refusal this holder now owns, including the duplicate
     * second sighting (load error, then terminal player error).
     */
    private fun handleConnectionLimit(error: Throwable): Boolean {
        val notice = DispatcharrConnectionLimit.parse(error) ?: return false
        if (_connectionLimit.value != null) return true
        if (isTimeshifting) return false
        val url = lastPlayUrl
        val catchup = isCatchup
        if (!catchup && (url == null || PlaybackTracer.urlKind(url) != "live")) return false
        Log.w(TAG, "[LIMIT] ${notice.kind} \"${notice.message}\"; stopping, waiting for Retry")
        tracer.recover("connection limit ${notice.kind}; stopping")
        stoppingRetryJob?.cancel()
        stoppingRetryJob = null
        if (!catchup) {
            reconnectUrl = url ?: reconnectUrl
            reconnectChannelId = currentChannelIdForRebuild ?: currentChannelId ?: reconnectChannelId
        }
        connectionLimitWasCatchup = catchup
        liveFailover.publishServerStatus(null)
        _connectionLimit.value = notice
        stopPipeline()
        return true
    }

    /**
     * A stream open was answered 401 and the key broker held the key
     * (StreamAuth, Logan 2026-11-10): the stream stops. No reload ladder, no
     * failover walk and no retry: each would be another open the server
     * counts against this network's failed-key limit. The player shows the
     * "API key no longer valid" notice on the limit card (Apple
     * LiveStopNotice.keyRejected, 2026-11-11), and the prompt shows from the
     * request gate. Retry is one fresh tune: StreamGate strips the held key,
     * so nothing is sent with it, and a key replaced in Edit Playlist plays.
     * Returns true when this holder now owns the error, including the
     * duplicate second sighting (load error, then terminal player error).
     */
    private fun handleStreamKeyRejected(error: Throwable): Boolean {
        val held = StreamAuth.find(error) ?: return false
        // A held Child's address (item 15) shows "Could not reach your Dispatcharr server".
        val notice = DispatcharrConnectionLimit.heldNotice(held)
        if (_connectionLimit.value?.kind == notice.kind) return true
        if (held is StreamRouteHeldException) {
            Log.w(TAG, "[PROFILE-HOST] stream refused ch=$currentChannelId: the active profile is held at this address; stopping, no retry or failover")
        } else {
            Log.w(TAG, "[AUTH] stream key rejected ch=$currentChannelId; stopping, no retry or failover")
        }
        tracer.recover(if (held is StreamRouteHeldException) "stream address held" else "stream key rejected")
        stoppingRetryJob?.cancel()
        stoppingRetryJob = null
        rateLimitJob?.cancel()
        val url = lastPlayUrl
        val catchup = isCatchup
        if (!catchup) {
            reconnectUrl = url ?: reconnectUrl
            reconnectChannelId = currentChannelIdForRebuild ?: currentChannelId ?: reconnectChannelId
        }
        connectionLimitWasCatchup = catchup
        liveFailover.resetWalk()
        liveFailover.publishServerStatus(null)
        _connectionLimit.value = notice
        stopPipeline()
        return true
    }

    /** The running rate-limit countdown (one per holder). */
    private var rateLimitJob: Job? = null
    /** Automatic retries spent on [rateLimitKey]'s rate-limit waits. */
    private var rateLimitRetries = 0
    private var rateLimitKey: String? = null

    /**
     * Stream rate-limited (shared spec 2026-11-10): the server's API key
     * lockout answered the open, or the request gate was already paused after
     * a 429 so the open never went out. Stop the pipeline (no reload ladder,
     * no failover walk: no stream may open while the gate is paused), count
     * down the pause on the limit card with the API 429 wording, then retry
     * once; after [StreamGate.MAX_AUTO_RETRIES] show the rate-limit copy and
     * wait for Retry. Returns true when this holder now owns the error.
     */
    private fun handleStreamRateLimit(error: Throwable): Boolean {
        val rl = StreamGate.find(error) ?: return false
        if (isTimeshifting) return false
        val current = _connectionLimit.value
        if (current != null) return true
        val url = lastPlayUrl
        val catchup = isCatchup
        val key = if (catchup) lastCatchupUrl else url
        if (key == null) return false
        if (key != rateLimitKey) {
            rateLimitKey = key
            rateLimitRetries = 0
        }
        val wait = StreamGate.waitSeconds(key, rl)
        Log.w(TAG, "[RATE] stream rate-limited (${rl.reason}) ch=$currentChannelId wait=${wait}s retries=$rateLimitRetries/${StreamGate.MAX_AUTO_RETRIES}; stopping, no failover")
        tracer.recover("stream rate-limited; waiting ${wait}s")
        stoppingRetryJob?.cancel()
        stoppingRetryJob = null
        if (!catchup) {
            reconnectUrl = url ?: reconnectUrl
            reconnectChannelId = currentChannelIdForRebuild ?: currentChannelId ?: reconnectChannelId
        }
        connectionLimitWasCatchup = catchup
        liveFailover.resetWalk()
        liveFailover.publishServerStatus(null)
        rateLimitJob?.cancel()
        if (rateLimitRetries >= StreamGate.MAX_AUTO_RETRIES) {
            _connectionLimit.value = StreamGate.finalNotice(wait, rl.reason)
            stopPipeline()
            return true
        }
        rateLimitRetries++
        _connectionLimit.value = StreamGate.countdownNotice(wait, rl.reason)
        stopPipeline()
        val session = playbackSession.current
        rateLimitJob = watchdogScope.launch {
            var left = wait
            while (true) {
                while (left > 0) {
                    if (_connectionLimit.value?.kind != DispatcharrConnectionLimit.Kind.RATE_LIMITED) return@launch
                    _connectionLimit.value = StreamGate.countdownNotice(left, rl.reason)
                    delay(1_000)
                    left--
                }
                // A later 429 (an API call meanwhile) can extend the pause.
                left = StreamGate.pausedSeconds(key)
                if (left <= 0) break
            }
            if (_connectionLimit.value?.kind != DispatcharrConnectionLimit.Kind.RATE_LIMITED) return@launch
            // A close also cancels this job; the check covers a destroy or a
            // tune that leaves the notice standing.
            if (!playbackSession.isCurrent(session)) {
                Log.i(TAG, "[RATE] retry dropped: session changed during the pause")
                return@launch
            }
            Log.i(TAG, "[RATE] pause over; retrying once ch=${reconnectChannelId ?: currentChannelId}")
            retryAfterRateLimit()
        }
        return true
    }

    private fun retryAfterRateLimit() {
        if (_connectionLimit.value == null) return
        _connectionLimit.value = null
        if (connectionLimitWasCatchup) {
            val cu = lastCatchupUrl ?: return
            playCatchup(cu, lastCatchupTitle, lastCatchupSubtitle, lastCatchupArtworkUri)
        } else {
            retryUnavailable()
        }
    }

    /** Retry button of the connection-limit notice: one fresh tune of what
     *  was refused. */
    fun retryConnectionLimit() {
        if (_connectionLimit.value == null) return
        // A user Retry after a rate-limit give-up earns the retry budget again.
        if (_connectionLimit.value?.kind == DispatcharrConnectionLimit.Kind.RATE_LIMITED) {
            rateLimitJob?.cancel()
            rateLimitRetries = 0
        }
        _connectionLimit.value = null
        if (connectionLimitWasCatchup) {
            val cu = lastCatchupUrl ?: return
            playCatchup(cu, lastCatchupTitle, lastCatchupSubtitle, lastCatchupArtworkUri)
        } else {
            retryUnavailable()
        }
    }

    /**
     * Re-prime the SAME url right now, with no backoff and outside the stall
     * watchdog's attempt cap. Used only by the "Channel is stopping" 503 path,
     * where the server explicitly told us when to come back: spending the
     * watchdog's escalating budget on a retry the server invited would burn the
     * ladder that exists for genuinely wedged streams.
     */
    private fun reprimeSameUrl(reason: String, rejoinNearLive: Boolean = false) {
        val p = player ?: return
        val url = lastPlayUrl ?: return
        val now = SystemClock.elapsedRealtime()
        tracer.recover("re-prime same url reason=$reason")
        tracer.markTuneStart(lastPlayTitle, PlaybackTracer.urlKind(url))
        hasReachedPlaybackRestart = false
        lastKnownPositionMs = 0L
        lastPositionAdvanceAtMs = now
        videoFrameRendered = false
        resetAudioOnly()
        streamPrimedAtMs = now
        lastKnownBufferedPositionMs = 0L
        lastBufferAdvanceAtMs = now
        LoggingPlayerListener.sawTracksChangedSincePrime = false
        primeGeneration += 1
        resetForceHlsCushion("prime")
        noteSourceOpen(url, currentChannelIdForRebuild ?: currentChannelId)
        val staleCalls = takeLiveCallTrackers()
        val source = wrapForSwitchSkip(
            url,
            buildMediaSource(
                url, lastPlayTitle, lastPlaySubtitle, lastPlayArtworkUri,
                lastPlayDrmType, lastPlayDrmKey,
            ),
        )
        if (rejoinNearLive) armRejoinNearLive(source)
        p.setMediaSource(source)
        retireLiveCalls(p, staleCalls)
        p.prepare()
        p.playWhenReady = true
    }

    /**
     * After a rebuild on the same URL (codec HAL rebuild, codec change
     * rebuild, server-side switch rebuild) Dispatcharr serves its channel
     * buffer from its start, which replays seconds the user already saw.
     * Streamer 2026-11-01 19:35:47 HAL rebuild: buffered ahead 7936 ms at
     * READY, 14259 ms one second later, and the rewind buffer trimmed
     * 11.8 MB of that burst as overlap with bytes it already held. Skip to
     * the newest keyframe in that burst that keeps [LiveRejoin.KEEP_AHEAD_MS]
     * (or the channel's learned hold-back, when larger) buffered. A fresh
     * tune never comes through here, so its hold-back logic is unchanged.
     */
    private fun armRejoinNearLive(source: MediaSource) {
        val skip = source as? SwitchSkipMediaSource ?: return
        val gen = primeGeneration
        val keep = maxOf(LiveRejoin.KEEP_AHEAD_MS, learnedHoldBackMs().toLong())
        skip.requestRejoin(mainHandler, keep) { r ->
            if (gen != primeGeneration) return@requestRejoin
            when (r) {
                is SwitchSkipMediaSource.RejoinResult.Skipped -> {
                    Log.i(TAG, "[RECOVER] rejoined near live: skipped ${r.droppedMs}ms of replayed buffer (${r.aheadAfterMs}ms ahead)")
                    holdAudioForFirstVideoFrame()
                    lastPositionAdvanceAtMs = SystemClock.elapsedRealtime()
                }
                is SwitchSkipMediaSource.RejoinResult.NotNeeded ->
                    Log.i(TAG, "[RECOVER] rejoin near live: nothing to skip (${r.aheadMs}ms buffered, keep ${keep}ms)")
                is SwitchSkipMediaSource.RejoinResult.Abandoned ->
                    Log.i(TAG, "[RECOVER] rejoin near live abandoned (${r.reason})")
            }
        }
    }

    /** Terminal heal for a never-started live stream: the Dispatcharr proxy
     *  produced no bytes even after a reconnect. Flag it so the player UI shows
     *  "Channel unavailable" (instead of an endless black screen) and stop the
     *  dead connection. A fresh [playUrl] (channel flip / re-tap) clears it. */
    private fun markStreamUnavailable(autoRetry: Boolean = true) {
        // Preserve the replay URL BEFORE stop() nulls lastPlayUrl, so the
        // overlay's countdown + Retry can actually re-tune (and recover when
        // the server returns). Prefer whatever fresh URL a rebuild hook would
        // yield next; the raw lastPlayUrl is the reliable fallback.
        reconnectUrl = lastPlayUrl ?: reconnectUrl
        reconnectChannelId = currentChannelIdForRebuild ?: currentChannelId ?: reconnectChannelId
        val reasonNow = serverReason
        when {
            // The player error already published its category sentence.
            _lastErrorText.value != null -> Unit
            reasonNow != null -> {
                // Quote the server when it told us why and its words are safe to
                // show; otherwise the category sentence for its answer. The raw
                // reason goes to the log only.
                val category = PlaybackFailureCopy.serverCategory(reasonNow, 503)
                lastErrorDetail = "Server: $reasonNow" + if (serverReasonFromField) "" else " (raw body)"
                failureHttpStatus = 503
                _failureCategory.value = category
                _lastErrorText.value = PlaybackFailureCopy.serverCardText(reasonNow, serverReasonFromField, 503)
            }
            else -> {
                // Nothing was said: the stream opened but sent no bytes (or the
                // device lost its network meanwhile).
                publishFailure(
                    PlaybackFailureCopy.classify(
                        errorCode = null, cause = null, httpStatus = null, serverReason = null,
                        noData = true, online = isDeviceOnline(),
                    ),
                    null,
                    "No data received from the stream",
                )
            }
        }
        _streamUnavailable.value = true
        failedChannelId = reconnectChannelId
        tracer.recover("stream unavailable; stopping")
        liveFailover.halt("channel unavailable")
        // A catch-up replay shows its own card with no auto-retry; keep it so.
        val wasCatchup = isCatchup
        val reason = "${lastErrorDetail ?: "unknown"} category=${_failureCategory.value ?: "unknown"}"
        // Read before stop(), which clears it.
        val sessionPaused = pausedBySession
        // stop() cancels any pending retry (it is also the user's close), so
        // the countdown is armed after it. A failed retry attempt that re-arms
        // keeps its hold across the stop, so the hold spans the whole outage.
        retryHoldThroughStop = !wasCatchup && !sessionPaused && autoRetry && retryAttemptInFlight
        try {
            stopPipeline()
        } finally {
            retryHoldThroughStop = false
        }
        if (wasCatchup) return
        if (sessionPaused) {
            // The card's Retry Now and a media session Play still retry.
            Log.i(TAG, "[UNAVAILABLE] auto-retry not armed: playback was paused from the media session")
            return
        }
        if (!autoRetry) {
            // The card's Retry Now and a media session Play still retry.
            Log.i(TAG, "[UNAVAILABLE] auto-retry not armed: the failure repeats on every tune ($reason)")
            return
        }
        armUnavailableRetry(reason)
    }

    /** Last-resort black-screen heal: full player teardown + rebuild + replay.
     *  A recreate gets a fresh video codec AND a fresh surface binding (the
     *  persistent window rebinds via the playerInstance flow), curing wedges
     *  a same-player re-prime cannot reach. */
    private fun recreateForBlackScreen() {
        val url = lastPlayUrl ?: return
        val ctx = appContext ?: return
        Log.w(TAG, "[BLACKSCREEN] no video frame after reload; recreating player ch=$currentChannelId")
        tracer.recover("recreating player (no video frame)")
        val title = lastPlayTitle
        val subtitle = lastPlaySubtitle
        val art = lastPlayArtworkUri
        val chan = currentChannelId
        val attempts = noFrameHealAttempts
        releasePlayer()
        // GH #107: a recreate that keeps the OLD SurfaceView re-binds the fresh
        // codec to the same (possibly dead) native window. Ask the persistent
        // window for a new one at the same time; the rebind happens through the
        // playerInstance flow either way, so this only ever adds a surface swap.
        _surfaceRebuildRequest.value = _surfaceRebuildRequest.value + 1
        acquireOrCreate(ctx)
        primeUrl(url, title, subtitle, art, channelId = chan)
        // destroy()/playUrl() reset these; the heal must keep its place in the
        // escalation ladder and the screen's channel identity.
        currentChannelId = chan
        noFrameHealAttempts = attempts
    }

    /** GH #8 audio self-heal: full teardown + rebuild (acquireOrCreate now
     *  sees audioSinkFallback=true, so it builds the stock context sink) +
     *  replay the same channel. Preserves the screen's channel identity across
     *  the destroy()/playUrl() resets, same shape as recreateForBlackScreen. */
    private fun rebuildWithStockAudioAndReplay() {
        val url = lastPlayUrl ?: return
        val ctx = appContext ?: return
        val title = lastPlayTitle
        val subtitle = lastPlaySubtitle
        val art = lastPlayArtworkUri
        val chan = currentChannelId
        releasePlayer()
        acquireOrCreate(ctx)
        primeUrl(url, title, subtitle, art, channelId = chan)
        currentChannelId = chan
        // destroy() cleared the flag's backing player but not the field; keep
        // it set so this session stays on the working sink.
        audioSinkFallback = true
    }

    /** Reset watchdog state for a brand-new stream (iOS play(url:)/swapStream). */
    private fun resetWatchdogStateForNewStream() {
        // A fresh stream gets the tune-path start gate, not a stale hold.
        resumeGateActive = false
        clearAudioOnlyHold()
        resumeGateArmedAtMs = 0L
        resumeGateLoggedTargetMs = 0L
        hasReachedPlaybackRestart = false
        consecutiveReloads = 0
        lastForcedReloadAtMs = 0L
        lastKnownPositionMs = 0L
        lastPositionAdvanceAtMs = SystemClock.elapsedRealtime()
        videoFrameRendered = false
        resetAudioOnly()
        noFrameHealAttempts = 0
        noDataHealAttempts = 0
        stoppingRetries = 0
        stoppingFirstAtMs = 0L
        LoggingPlayerListener.sawTracksChangedSincePrime = false
        live503HandledKey = null
        live503HandledAtMs = 0L
        live503OwnedRecovery = false
        stoppingRetryJob?.cancel()
        stoppingRetryJob = null
        serverReason = null
        serverReasonFromField = false
        // Any tune (channel change, catch-up, adopted live, the retry's own
        // playUrl) supersedes a pending Channel Unavailable countdown.
        cancelUnavailableRetry("new tune")
        // A tune is a request to play.
        pausedBySession = false
        _streamUnavailable.value = false
        clearFailureText()
        _connectionLimit.value = null
        // A fresh stream is starting; if it fails, markStreamUnavailable will
        // re-preserve the current URL. (retryUnavailable already captured its
        // URL before the playUrl that lands here, so clearing is safe.)
        reconnectUrl = null
        reconnectChannelId = null
        decoderRetryUsed = false
        streamPrimedAtMs = lastPositionAdvanceAtMs
    }

    private object LoggingPlayerListener : Player.Listener {

        /** Whether ANY tracks-changed callback has arrived for the current
         *  prime. The first one can precede track discovery, so the "no audio
         *  track group" warning waits for the second. */
        @Volatile
        var sawTracksChangedSincePrime = false

        /** Reads the device's network state for the category on the error
         *  line; wired by the holder once it has a context. */
        @Volatile
        var onlineProbe: (() -> Boolean?)? = null

        override fun onPlayerError(error: PlaybackException) {
            val category = runCatching {
                PlaybackFailureCopy.classify(
                    errorCode = error.errorCode,
                    cause = error,
                    httpStatus = Dispatcharr503.findInvalidResponseCode(error)?.responseCode,
                    serverReason = null,
                    noData = false,
                    online = onlineProbe?.invoke(),
                )
            }.getOrNull()
            Log.e(TAG, "ExoPlayer error: ${error.errorCodeName} (${error.errorCode}) category=$category", error)
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            val label = when (playbackState) {
                Player.STATE_IDLE -> "IDLE"
                Player.STATE_BUFFERING -> "BUFFERING"
                Player.STATE_READY -> "READY"
                Player.STATE_ENDED -> "ENDED"
                else -> "UNKNOWN($playbackState)"
            }
            Log.i(TAG, "ExoPlayer state -> $label")
        }

        // GH #8 diagnostic (release-safe, so it lands in a user's captured
        // debug log): "No Sound / no audio track" on some devices (e.g.
        // Chromecast with Google TV). When the stream carries an audio track
        // the device can decode in neither hardware nor the bundled FFmpeg
        // software decoder (since 2026-09-14 the bundled build covers aac, ac3,
        // eac3, dca, truehd, mlp, mp2, mp3, flac and alac, so this path is now
        // reached only by codecs outside that set, e.g. Opus or Vorbis on a
        // device with no hardware decoder for them), ExoPlayer exposes the
        // group but marks it
        // unsupported, and the track selector offers nothing -- silent
        // playback with "no audio track available". Logging every audio group
        // with its codec + per-track support pins the exact culprit codec
        // (e.g. ac-3 support=UNSUPPORTED_TYPE) from a user's log, which the
        // AnalyticsListener format hooks cannot show because no audio renderer
        // ever selects the track. Distinguishes that from "stream has no audio
        // group at all" (a demux/remux problem, not a decoder gap).
        override fun onTracksChanged(tracks: Tracks) {
            val audioGroups = tracks.groups.filter { it.type == C.TRACK_TYPE_AUDIO }
            if (audioGroups.isEmpty()) {
                // The FIRST callback after a prime routinely lands before track
                // discovery finishes (Streamer 2026-09-14: this warning at
                // 14:25:11.656, AC-3 selected 370 ms later), so it is never
                // evidence of a demux problem. Warn only if a later callback
                // still has no audio group.
                if (sawTracksChangedSincePrime) {
                    Log.w(TAG, "ExoPlayer audio: stream exposes NO audio track group")
                } else {
                    sawTracksChangedSincePrime = true
                }
                return
            }
            sawTracksChangedSincePrime = true
            audioGroups.forEachIndexed { g, group ->
                for (i in 0 until group.length) {
                    val f = group.getTrackFormat(i)
                    val support = when (group.getTrackSupport(i)) {
                        C.FORMAT_HANDLED -> "HANDLED"
                        C.FORMAT_EXCEEDS_CAPABILITIES -> "EXCEEDS_CAPABILITIES"
                        C.FORMAT_UNSUPPORTED_DRM -> "UNSUPPORTED_DRM"
                        C.FORMAT_UNSUPPORTED_SUBTYPE -> "UNSUPPORTED_SUBTYPE"
                        C.FORMAT_UNSUPPORTED_TYPE -> "UNSUPPORTED_TYPE"
                        else -> "UNKNOWN"
                    }
                    Log.i(
                        TAG,
                        "ExoPlayer audio track g$g:$i -> ${f.sampleMimeType} " +
                            "codecs=${f.codecs} ${f.channelCount}ch ${f.sampleRate}Hz " +
                            "support=$support selected=${group.isTrackSelected(i)}",
                    )
                }
            }
        }
    }

    /**
     * Debug-only player diagnostics, the Android analog of iOS's libmpv log
     * bridge ([MPV-DIAG]): the chosen decoder (hwdec path, e.g.
     * c2.qti.avc.decoder), input format changes, dropped frames, audio
     * underruns, and video size. Registered only under BuildConfig.DEBUG
     * (mirrors iOS's `#if DEBUG` gate); tagged for `adb logcat -s AerioPlayerDiag`.
     */
    /** Release-safe network diagnostics: logs every media LOAD error (HTTP
     *  connect/read failures, source errors) into the shareable log. Player
     *  errors are already logged, but those are only the TERMINAL failure after
     *  ExoPlayer's internal retries; a load that fails and gets retried (or a
     *  connection that opens then dies) left no trace before this. Kept minimal
     *  and always attached so black-screen reports (GH #32) carry the real
     *  network cause. URIs are redacted for embedded credentials by
     *  LogSanitizer before the log is shared. */
    private inner class LoadErrorDiagnosticsListener : AnalyticsListener {
        /** Always-on: which audio renderer actually claimed the track on this
         *  tune. The decoder name distinguishes the platform MediaCodec
         *  renderer (e.g. c2.android.ac3.decoder, OMX.google.raw.decoder) from
         *  the bundled FFmpeg fallback renderer (names starting "ffmpeg"). The
         *  2026-09-14 Shield E-AC-3 silence was exactly this gap: with
         *  passthrough off the platform exposed E-AC-3 for bitstream only, so
         *  the track fell through to the FFmpeg renderer, which at the time no
         *  longer carried an eac3 decoder and refused it as well. Debug builds
         *  log the same name under AerioPlayerDiag; this copy is release-safe
         *  so a user's shared log answers "which renderer took the audio". */
        override fun onAudioDecoderInitialized(
            eventTime: AnalyticsListener.EventTime,
            decoderName: String,
            initializedTimestampMs: Long,
            initializationDurationMs: Long,
        ) {
            val renderer =
                if (decoderName.startsWith("ffmpeg", ignoreCase = true)) "FFmpeg extension renderer"
                else "platform MediaCodec renderer"
            Log.i(TAG, "audio renderer -> $renderer (decoder=$decoderName)")
        }

        override fun onLoadError(
            eventTime: AnalyticsListener.EventTime,
            loadEventInfo: LoadEventInfo,
            mediaLoadData: MediaLoadData,
            error: java.io.IOException,
            wasCanceled: Boolean,
        ) {
            // wasCanceled here does NOT mean "the user cancelled": Media3 sets
            // it from `!loadErrorAction.isRetry()` (ProgressiveMediaPeriod /
            // HlsSampleStreamWrapper), i.e. "this load will not be retried".
            // Live503LoadErrorPolicy deliberately returns C.TIME_UNSET for a
            // 503, which makes the action DONT_RETRY_FATAL -- so every 503 the
            // policy handed us arrived here flagged wasCanceled and the old
            // blanket early-return threw it away before handleLive503 ever ran
            // (Frankie B. Shield log 2026-09-14 18:21:03: 503, no parse, no
            // Retry-After, straight into the generic in-place reload ladder and
            // the "Channel Unavailable ... Retrying in 4s" card).
            val limit = DispatcharrConnectionLimit.parse(error)
            val is503 = Dispatcharr503.parse(error) != null
            val rateLimited = StreamGate.find(error) != null
            val keyRejected = StreamAuth.find(error) != null
            if (wasCanceled && !is503 && limit == null && !rateLimited && !keyRejected) return
            Log.w(
                TAG,
                "load error uri=${com.aeriotv.android.core.debug.LogSanitizer.maskStreamUrl(loadEventInfo.uri.toString())} " +
                    com.aeriotv.android.core.debug.LogSanitizer.maskNetworkText(
                        "${error.javaClass.simpleName}: ${error.message}${causeChain(error)}",
                    ),
            )
            // The stream's key was refused and held (StreamAuth): stop.
            if (keyRejected) {
                handleStreamKeyRejected(error)
                return
            }
            // Rate-limited (API key lockout, or the gate paused after a 429):
            // wait it out and retry once; no ladder, no failover walk.
            if (rateLimited) {
                handleStreamRateLimit(error)
                return
            }
            // A connection-limit refusal owns the error outright: the 503 flavor
            // of it must not start the stopping ladder or the failover walk.
            if (limit != null) {
                handleConnectionLimit(error)
                return
            }
            // A Dispatcharr 503 carries the server's OWN reason; act on it here
            // rather than letting the retry ladders guess (see handleLive503).
            handleLive503(error)
        }

        /** Append the CLASS names of the cause chain (GH #32). Media3 wraps an
         *  unexpected RuntimeException from a DataSource as UnexpectedLoaderException
         *  ("Unexpected IllegalArgumentException"), whose own message hides the real
         *  fault class; walking .cause surfaces it. Deliberately logs class names
         *  ONLY -- a cause message can embed a request header value (e.g. okhttp's
         *  "Unexpected char ... in <name> value: <value>"), which may be a credential. */
        private fun causeChain(error: Throwable): String {
            val sb = StringBuilder()
            var cause = error.cause
            var depth = 0
            while (cause != null && depth < 4) {
                sb.append(" <- ").append(cause.javaClass.simpleName)
                cause = cause.cause
                depth++
            }
            return sb.toString()
        }
    }

    private object DiagnosticAnalyticsListener : AnalyticsListener {
        override fun onVideoDecoderInitialized(
            eventTime: AnalyticsListener.EventTime,
            decoderName: String,
            initializedTimestampMs: Long,
            initializationDurationMs: Long,
        ) {
            Log.i(TAG_DIAG, "video decoder -> $decoderName (init ${initializationDurationMs}ms)")
        }

        override fun onAudioDecoderInitialized(
            eventTime: AnalyticsListener.EventTime,
            decoderName: String,
            initializedTimestampMs: Long,
            initializationDurationMs: Long,
        ) {
            Log.i(TAG_DIAG, "audio decoder -> $decoderName")
        }

        override fun onVideoInputFormatChanged(
            eventTime: AnalyticsListener.EventTime,
            format: Format,
            decoderReuseEvaluation: DecoderReuseEvaluation?,
        ) {
            Log.i(
                TAG_DIAG,
                "video format -> ${format.sampleMimeType} ${format.width}x${format.height} " +
                    "@${format.frameRate}fps ${format.bitrate}bps codecs=${format.codecs}",
            )
        }

        override fun onAudioInputFormatChanged(
            eventTime: AnalyticsListener.EventTime,
            format: Format,
            decoderReuseEvaluation: DecoderReuseEvaluation?,
        ) {
            Log.i(
                TAG_DIAG,
                "audio format -> ${format.sampleMimeType} ${format.sampleRate}Hz " +
                    "${format.channelCount}ch ${format.bitrate}bps",
            )
        }

        override fun onDroppedVideoFrames(
            eventTime: AnalyticsListener.EventTime,
            droppedFrames: Int,
            elapsedMs: Long,
        ) {
            Log.w(TAG_DIAG, "dropped $droppedFrames frames over ${elapsedMs}ms")
        }

        override fun onAudioUnderrun(
            eventTime: AnalyticsListener.EventTime,
            bufferSize: Int,
            bufferSizeMs: Long,
            elapsedSinceLastFeedMs: Long,
        ) {
            Log.w(
                TAG_DIAG,
                "audio underrun: bufferMs=$bufferSizeMs elapsedSinceFeed=${elapsedSinceLastFeedMs}ms",
            )
        }

        override fun onVideoSizeChanged(
            eventTime: AnalyticsListener.EventTime,
            videoSize: VideoSize,
        ) {
            Log.i(TAG_DIAG, "video size -> ${videoSize.width}x${videoSize.height}")
        }
    }

    companion object {
        private const val TAG = "AerioExoPlayer"

        /** True when [ctx] has an active network, false when it has none, null
         *  when it cannot be read. Deliberately not "validated internet": a
         *  home network with no internet still reaches a server on the LAN, and
         *  calling that device offline would be wrong. Uses only
         *  ACCESS_NETWORK_STATE, which the merged manifest already holds. */
        internal fun deviceOnline(ctx: android.content.Context?): Boolean? {
            if (ctx == null) return null
            return runCatching {
                val cm = ctx.getSystemService(android.content.Context.CONNECTIVITY_SERVICE)
                    as? android.net.ConnectivityManager ?: return null
                val net = cm.activeNetwork ?: return@runCatching false
                cm.getNetworkCapabilities(net) != null
            }.getOrNull()
        }
        /** Flat wait before each Channel Unavailable auto-retry (the card's
         *  cadence since 2026-07-12; GH #178 moved it into the holder). */
        const val UNAVAILABLE_RETRY_SECONDS = 5
        /** Ingest silence that COUNTS toward a stall, once the player is also
         *  starving. Silence alone means nothing: the Dispatcharr proxy delivers
         *  in bursts (Streamer 2026-09-14: routine 8 to 9.5 s gaps with 10 s
         *  buffered and zero rebuffers), which produced ~200 false Reconnecting
         *  overlays in 22 minutes of perfect playback and armed the dead-session
         *  rule that turned one teardown into a 52 s request storm. */
        const val INGEST_STALL_STATUS_MS = 2_000L

        /** Buffered-ahead (bufferedPosition - currentPosition) below which the
         *  player is actually starving. THIS is what "stalled" means. */
        const val STALL_BUFFER_AHEAD_MS = 1_500L

        /** Playhead frozen this long while we intend to play = a real stall
         *  worth showing "Reconnecting" for. */
        const val STALL_OVERLAY_FROZEN_MS = 1_000L

        /** Playhead frozen this long after a switch = the new upstream is not
         *  flowing yet; the watch starts logging and keeps the switch window open. */
        const val SWITCH_NO_PROGRESS_MS = 6_000L
        /** Playhead advance that proves playback resumed after a server-side switch. */
        private const val SERVER_SWITCH_RESUMED_ADVANCE_MS = 500L
        /** No progress this long after an extractor re-prime while bytes flow:
         *  re-prime the same url. */
        private const val SERVER_SWITCH_RESUME_DEADLINE_MS = 8_000L
        /** A last byte this recent means the feed is flowing (Dispatcharr
         *  bursts every 3 to 10 s). */
        private const val SERVER_SWITCH_BYTES_FLOWING_MS = 5_000L
        private const val SWITCH_POLL_MS = 250L
        /** Interval of the "[SWITCH] still waiting for new upstream" log. */
        private const val SWITCH_WAIT_LOG_MS = 10_000L
        /** How far past the buffered head at the switch the playhead must get
         *  before playback counts as running on the new stream's bytes. */
        private const val SWITCH_PAST_BUFFER_MS = 1_000L
        /** New-stream media that must be loaded past the boundary before old
         *  samples are dropped. Small by design (AMD 2026-09-16): the earliest
         *  switch onto the new stream is the intent, and the keyframe gate in
         *  [SwitchSkipMediaSource] is what guarantees a clean decoder start, so
         *  there is no reason to play out a 16 to 22 s old buffer first. */
        private const val SWITCH_SKIP_MIN_NEW_DATA_MS = 750L
        /** A skip that has not seen new data by now is abandoned (old buffer plays out). */
        private const val SWITCH_SKIP_TIMEOUT_MS = 30_000L
        /** Underruns inside this window after a jump do not arm the resume gate. */
        private const val SWITCH_JUMP_GRACE_MS = 5_000L
        /** Longest the new stream's audio is muted waiting for its first video
         *  frame after a switch jump; on timeout the normal stall recovery owns it. */
        private const val SWITCH_AUDIO_HOLD_MS = 3_000L
        private const val SWITCH_AUDIO_HOLD_POLL_MS = 100L
        /** After a switch follow, only a player error or a confirmed dead
         *  session may reopen the channel. The resume gate's switch window
         *  closes earlier, on the new source's first frame (ResumeGatePolicy). */
        private const val SWITCH_WINDOW_MS = ResumeGatePolicy.SWITCH_WINDOW_CAP_MS
        /** Raw-TS live ingest silence required (with an empty buffer) before
         *  the watchdog reopens the same channel. */
        const val LIVE_INGEST_RELOAD_SILENCE_MS = 25_000L
        /** A 503 this soon after a same-channel reopen gets one quick retry. */
        private const val SAME_CHANNEL_REOPEN_WINDOW_MS = 3_000L
        private const val SAME_CHANNEL_QUICK_RETRY_MS = 1_000L
        /** Stalls this soon after a same-channel re-prime do not train the start buffer. */
        private const val SAME_CHANNEL_LEARN_QUIET_MS = 30_000L

        /** Buffered-ahead treated as empty for the overlay (with ingest silent). */
        const val STALL_OVERLAY_EMPTY_BUFFER_MS = 250L

        /** Baseline live start gate (bufferForPlaybackMs). See the LoadControl
         *  comment in [acquireOrCreate] for why 1_200 and not 500 or 2_000. */
        private const val LIVE_START_GATE_DEFAULT_MS = 1_200

        /** Kept Live re-tune: how far behind the kept buffer's head the
         *  player starts. Wider than Dispatcharr's 8 to 9.5 s delivery bursts
         *  so 1x playback never reaches the write head between bursts. */
        private const val ADOPT_LIVE_CUSHION_MS = 12_000L
        /** Ceiling on the learned hold-back: past 10 s the tap-to-motion cost
         *  outweighs riding out the gap. */
        private const val LIVE_START_GATE_MAX_MS = 10_000
        /** Audio-only bursty feed rule (tickAudioOnlyBurst): first completed
         *  gap above this sets the hold-back to gap + headroom, capped. */
        private const val AUDIO_ONLY_BURST_MIN_GAP_MS = 4_000L
        private const val AUDIO_ONLY_HOLDBACK_HEADROOM_MS = 2_000L
        /** Raised from 20 s on 2026-10-15: Alt Nation's bursts grew to 19 to 29 s mid-session. */
        private const val AUDIO_ONLY_HOLDBACK_MAX_MS = 32_000
        /** At most one audio-only in-session rejoin seek per this interval. */
        private const val AUDIO_ONLY_REJOIN_SPACING_MS = 15_000L
        /** An in-session raise smaller than this is stored but does not seek. */
        private const val AUDIO_ONLY_MIN_RESEEK_RAISE_MS = 2_000
        /** Known audio-only tunes start on at least 3 x 2 s segments' worth. */
        private const val AUDIO_ONLY_START_GATE_MIN_MS = 6_000
        private const val AUDIO_ONLY_HOLDBACK_KEY_SUFFIX = "#audio_only_holdback"
        /** Learned audio-only hold-back lifetime (video keeps 30 minutes). */
        private const val AUDIO_ONLY_HOLDBACK_TTL_MS = 30L * 24L * 60L * 60L * 1_000L
        /** A pause-to-fill hold whose buffer stops growing this long falls back to the rejoin seek. */
        private const val AUDIO_ONLY_HOLD_STALL_MS = 25_000L
        /** At or above this media-time ratio the feed is keeping up with real
         *  time, so a stall means the bytes arrived in bursts and the start
         *  cushion was too shallow. */
        private const val HOLDBACK_MEDIA_RATIO_MIN = 0.9
        /** How long a learned hold-back stays valid. Past this a tune discards it
         *  and uses the base gate, so one bad session does not pin a channel
         *  (Logan 2026-09-12). A fresh learn re-arms it. */
        private const val HOLDBACK_LEARNED_TTL_MS = 30L * 60L * 1_000L
        private const val RESTAMP_DEBOUNCE_MS = 20_000L
        private const val HLS_GATE_KEY_FLAG = 1_000_000
        const val FORCE_HLS_MIN_BUFFER_MS = 15_000
        const val FORCE_HLS_START_GATE_MS = 6_500
        private const val FORCE_HLS_TARGET_OFFSET_MS = ForceHls.DEFAULT_TARGET_OFFSET_MS
        private const val FORCE_HLS_MIN_OFFSET_MS = 8_000L
        private const val FORCE_HLS_MAX_OFFSET_MS = 34_000L // above the 32 s audio-only hold-back cap
        private const val FORCE_HLS_LEARNED_OFFSET_MAX_MS = 20_000
        private const val FORCE_HLS_OFFSET_KEY_SUFFIX = "#hls_live_offset"
        /** Cushion added on top of the worst observed delivery gap so the feed
         *  has room to land the next burst before the buffer runs dry. */
        private const val RESUME_GATE_HEADROOM_MS = 2_000L
        /** Ceiling on the resume gate. A live feed delivers at about real time,
         *  so every millisecond of cushion is a millisecond of wait, but an 8 s
         *  ceiling was BELOW the gaps it had to ride out (Apple device result
         *  2026-09-13: 7-8 s gaps, gate pinned at 8 s, 9 stalls in 90 s). 12 s
         *  clears a gap of that size with margin; past it the hold costs more
         *  than the stall it prevents, and the repeat-stall rejoin takes over. */
        private const val RESUME_GATE_CAP_MS = 12_000L
        /** The gate can only hold what the LoadControl will keep, so a live
         *  player is built with at least this much max buffer (the default
         *  minBufferMs * 2 tops out around 10.4 s at the base start gate, which
         *  would silently clamp a 12 s gate to 9.4 s). */
        private const val LIVE_MAX_BUFFER_FLOOR_MS = 14_000
        /** Two underruns inside this window mean the gate is not winning on this
         *  feed, so the next recovery holds deeper at the playhead instead. */
        private const val REPEAT_STALL_WINDOW_MS = 60_000L
        /** Minimum spacing between repeat-stall holds: at most one per 3 minutes. */
        private const val REJOIN_COOLDOWN_MS = 180_000L
        /** Ceiling on the repeat-stall hold target. */
        private const val REJOIN_MAX_BACK_MS = 18_000L
        /** Safety margin kept off the tail of the local window so a rejoin never
         *  seeks to or past the oldest byte retained. */
        private const val REJOIN_WINDOW_MARGIN_MS = 1_000L
        /** Hard timeout: a feed that cannot rebuild the cushion in 25 s is not
         *  going to, so resume with whatever is buffered and log why. */
        private const val RESUME_GATE_TIMEOUT_MS = 25_000L
        private const val TAG_DIAG = "AerioPlayerDiag"

        /** How long after a tune a decoder failure still counts as the codec
         *  handover race (session2.txt: the error landed 2.5 s after the flip). */
        private const val DECODER_RETRY_WINDOW_MS = 3_000L
        /** GH #107: full player + surface rebuilds allowed per window. */
        private const val MAX_FULL_REBUILDS = 2
        private const val MAX_CODEC_REBUILDS_PER_TUNE = 2
        private const val DECODER_RELEASE_WAIT_MS = 150L
        /** After a reported codec error, how long a flowing feed may go
         *  without decoded progress before the rebuild. */
        private const val CODEC_ERROR_REBUILD_MS = 3_000L
        /** GH #107: rolling window the rebuild budget is counted in. */
        private const val FULL_REBUILD_WINDOW_MS = 90_000L
        /** GH #107: settle time between dropping the old surface and tuning
         *  into the new one (tripled on the second attempt). */
        private const val FULL_REBUILD_SETTLE_MS = 600L
        /** GH #107: a tune whose audio clock has advanced this far with no
         *  first video frame is rendering into a dead surface. */
        private const val DEAD_SURFACE_AUDIO_ADVANCE_MS = 3_000L

        /** How long one 503 stays "already decided" while its load error and the
         *  terminal player error it becomes both reach [handleLive503]. Shorter
         *  than [Dispatcharr503.DEFAULT_RETRY_AFTER_MS] so the NEXT 503, the one
         *  answering a scheduled retry, is always judged fresh. */
        private const val LIVE_503_DEDUPE_MS = 500L
        /** Longest a new live source waits for the superseded source's
         *  connection to be closed before opening its own anyway. */
        private const val RETIRE_GATE_MAX_WAIT_MS = 1_500L

        /**
         * Default player User-Agent. Without an explicit UA, Media3's
         * DefaultHttpDataSource falls back to the platform default
         * ("Dalvik/2.1.0 ..."), which Xtream reseller panels' anti-restream
         * WAFs fingerprint as a bot and drop on LIVE ("connection closed
         * before status line") while leaving VOD /movie/ files ungated. Same
         * shape as DispatcharrClient's UA + iOS DeviceInfo.defaultUserAgent.
         */
        private val DEFAULT_PLAYBACK_USER_AGENT =
            "AerioTV/${BuildConfig.VERSION_NAME} (Android; ${android.os.Build.MODEL})"
    }
}
