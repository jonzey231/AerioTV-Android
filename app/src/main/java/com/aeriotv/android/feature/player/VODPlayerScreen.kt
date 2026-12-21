package com.aeriotv.android.feature.player

import android.util.Log
import android.view.ViewGroup
import androidx.annotation.OptIn
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Fullscreen
import androidx.compose.material.icons.filled.FullscreenExit
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PictureInPicture
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material.icons.outlined.GridView
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.aeriotv.android.BuildConfig
import com.aeriotv.android.core.data.VodLearnedStream
import com.aeriotv.android.core.pip.PipState
import com.aeriotv.android.core.pip.enterPip16x9
import com.aeriotv.android.core.pip.findActivity
import com.aeriotv.android.core.pip.supportsPip
import com.aeriotv.android.feature.ondemand.VodProviderOption
import com.aeriotv.android.feature.ondemand.VodVersionPickerSheet
import com.aeriotv.android.feature.player.PLAYER_CHROME_HIDE_MS
import com.aeriotv.android.feature.settings.SettingsViewModel
import com.aeriotv.android.feature.settings.bufferMillisFor
import com.aeriotv.android.feature.watchprogress.WatchProgressViewModel
import com.aeriotv.android.ui.settings.dpadFocusRing
import com.aeriotv.android.ui.tv.tvFocusScale
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import com.aeriotv.android.core.ui.SkipIntervals
import com.aeriotv.android.core.ui.rememberSkipBackSeconds
import com.aeriotv.android.core.ui.rememberSkipForwardSeconds

private const val TAG = "VODPlayerScreen"

/**
 * GH #78: how long the "Watch from Beginning" watcher follows an in-progress
 * DVR recording after prepare(), waiting to see whether media3's live-edge
 * default overrode our pinned start position. Generous on purpose: on a cold
 * app launch on a low-power Google TV box, a 25-minute recording's playlist
 * (375+ segments at Dispatcharr's -hls_time 4) can take many seconds to
 * resolve, and the previous 6-second cap expired before it ever did.
 */
private const val WATCH_FROM_START_WINDOW_MS = 45_000L

/**
 * GH #78: target live offset used to drag an in-progress recording's live
 * window default start position back to its FIRST segment. Any value larger
 * than the recording can possibly be works, because HlsMediaSource constrains
 * it to the playlist duration before subtracting; 30 days is far beyond any
 * real recording and stays clear of overflow in Util.msToUs.
 */
private const val WATCH_FROM_START_TARGET_OFFSET_MS = 30L * 24L * 60L * 60L * 1000L
/** Apple #93 parity: seeks in an in-progress recording stay this far behind the written end. */
private const val DVR_WRITTEN_END_GUARD_MS = 12_000L
/** Apple #93 parity: at most this many /file/ to HLS fallbacks per session. */
private const val DVR_MAX_HLS_RETURNS = 3

/** Cap on re-corrections so a window that refuses to hold position 0 degrades
 *  to "starts at live" rather than an endless seek loop. */
private const val WATCH_FROM_START_MAX_CORRECTIONS = 5
/** One shared countdown with the live player (see PLAYER_CHROME_HIDE_MS); was
 *  a separate 4 s copy here. */
private const val AUTO_HIDE_MS = PLAYER_CHROME_HIDE_MS

/**
 * Android-TV VOD transport focus zones (Archie spec, task #44). The whole
 * D-pad model is driven from the single root onPreviewKeyEvent below, so
 * "focus" here is app-owned state rather than Compose focus traversal
 * (the catch-all handler swallows every D-pad key before a child could
 * receive it). PlayPause is the default landing spot when controls reveal;
 * LEFT/RIGHT cycle Rewind <-> PlayPause <-> Forward; UP enters Scrubber.
 */
private enum class TvVodFocusZone { None, Rewind, PlayPause, Forward, Multiview, Options, Scrubber }

/**
 * WatchProgress identity for one VOD / episode / recording playback, collapsed
 * into a single @Immutable parameter. [vodType] is "movie", "episode" or
 * "recording"; [seriesId] / [seasonNumber] / [episodeNumber] are set for an
 * episode only and are what the series-scoped queries
 * (WatchProgressDao.observeEpisodesForSeries, seriesTarget, Continue Watching)
 * match on. [upNextQueue] is the JSON queue from
 * WatchProgressViewModel.encodeQueue, stashed at launch so finishing this
 * episode advances Continue Watching.
 */
@Immutable
data class VodProgressMeta(
    val vodType: String,
    val seriesId: String? = null,
    val seasonNumber: Int = 0,
    val episodeNumber: Int = 0,
    val upNextQueue: String? = null,
)

/**
 * Persist one position sample. Both save sites (the 5 s loop and the exit
 * flush) funnel through here so the flattening of [VodProgressMeta] happens
 * outside VODPlayerScreen's verifier-straining body. Season / episode ride
 * along only for an episode row, so a movie save never stamps 0 / 0.
 */
internal fun saveVodProgress(
    watchVm: WatchProgressViewModel,
    videoId: String,
    title: String,
    posterUrl: String?,
    positionMs: Long,
    durationMs: Long,
    meta: VodProgressMeta?,
    paused: Boolean = false,
) {
    val seriesId = meta?.seriesId
    watchVm.save(
        videoId = videoId,
        title = title,
        posterUrl = posterUrl,
        positionMs = positionMs,
        durationMs = durationMs,
        vodType = meta?.vodType,
        seriesId = seriesId,
        seasonNumber = if (seriesId != null) meta.seasonNumber else null,
        episodeNumber = if (seriesId != null) meta.episodeNumber else null,
        paused = paused,
    )
}

/**
 * Episode metadata annotate (2026-09-11). Every path into episode playback
 * lands here -- the TV hero, a companion deep link, the series detail page --
 * so the row carries series / season / episode and the up-next queue from the
 * first moment, not only when the detail page annotated it first. Metadata
 * only: the position is never reset, so this cannot wipe a resume point. Its
 * own composable so none of it lands in VODPlayerScreen's already
 * verifier-straining body.
 */
@Composable
private fun EpisodeProgressAnnotate(
    videoId: String?,
    title: String,
    posterUrl: String?,
    meta: VodProgressMeta?,
    watchVm: WatchProgressViewModel,
) {
    val seriesId = meta?.seriesId
    LaunchedEffect(videoId, meta, title) {
        if (videoId.isNullOrBlank() || seriesId.isNullOrBlank()) return@LaunchedEffect
        watchVm.captureEpisodePlay(
            videoId = videoId,
            title = title,
            posterUrl = posterUrl,
            seriesId = seriesId,
            seasonNumber = meta.seasonNumber,
            episodeNumber = meta.episodeNumber,
            streamUrl = null,
            upNextQueue = meta.upNextQueue,
        )
    }
}

/**
 * VOD playback. Task #62: rebuilt on Media3 ExoPlayer.
 *
 * The earlier libmpv version owned a per-screen MPVPlayerView and
 * polled `time-pos` / `duration` / `pause` via setOptionString every
 * 500ms. We now spin up a dedicated ExoPlayer for the lifetime of
 * this screen (we don't share the Live TV persistent holder -- VOD
 * has its own buffering profile, doesn't need surface persistence
 * across nav transitions, and the lifetimes don't overlap usefully).
 *
 * Position + duration come from Player.contentPosition /
 * contentDuration; play/pause/seek are direct Player API calls.
 * Save / resume continues to use WatchProgress unchanged.
 */
@OptIn(UnstableApi::class)
@Composable
fun VODPlayerScreen(
    streamUrl: String,
    title: String,
    httpHeaders: Map<String, String> = emptyMap(),
    onClose: () -> Unit = {},
    loadingMessage: String? = null,
    videoId: String? = null,
    /** WatchProgress identity for this playback: the classification plus, for
     *  an episode, the series / season / episode the series-scoped queries
     *  match on. ONE parameter on purpose: the composable sits near ART's
     *  verifier limit and a 31-argument @Composable was rejected outright
     *  (VerifyError on the Streamer, 2026-09-11). */
    progressMeta: VodProgressMeta? = null,
    posterUrl: String? = null,
    /** Hero "Play from Beginning" (tvOS MoviesView:1507-1511): ignore the
     *  saved position and start at 0. The WatchProgress row is left alone,
     *  so Continue Watching keeps the title, and saving continues as usual. */
    startFromBeginning: Boolean = false,
    isDvr: Boolean = false,
    startAtLiveEdge: Boolean = true,
    /** Tap-on-row semantics (iOS parity 2026-08-28): resume the saved
     *  position when one exists, else start from the beginning. */
    dvrAutoResume: Boolean = false,
    /** The recording's scheduled end (effective end incl. post-roll);
     *  0 = unknown. Drives the proactive Recording Ending prompt. */
    recEndMillis: Long = 0L,
    /** The finalized /file/ twin of an in-progress /hls/ URL. When the
     *  growing playlist dies mid-watch (Dispatcharr finalized), the
     *  player migrates here in place at the same position. */
    completedUrl: String? = null,
    /** Tune the recorded channel live (Recording Ending prompt's
     *  Continue on Live TV); null when the channel can't be resolved. */
    onContinueOnLive: (() -> Unit)? = null,
    /** Catch-up (task #136): the programme's UTC window + the panel timezone
     *  the timeshift URL's start was rendered in. When csEnd > csStart the
     *  player runs in catch-up mode: duration = programme length and seeks
     *  re-tune by rebuilding the URL at the target start (the timeshift
     *  protocol's only random access), enabling commercial skipping. */
    catchupStartMillis: Long = 0L,
    catchupEndMillis: Long = 0L,
    catchupTz: String = "",
    /** Task #149: Dispatcharr channel uuid, non-blank only for NATIVE
     *  catch-up sessions (/proxy/catchup/ playback URL). Seeks then
     *  re-mint a session at programmeStart+offset instead of rebuilding
     *  an XC wall-clock URL, and closing the player revokes the
     *  session (frees the server's per-session provider slot). */
    catchupChannelUuid: String = "",
    /** GH #116: the catch-up program's channel id; keys the resume
     *  position together with catchupStartMillis. Blank = no resume. */
    catchupChannelId: String = "",
    /** Task #149: mint a fresh native session for a seek re-tune at the
     *  given absolute UTC start. Returns the new absolute playback URL
     *  or null (the player keeps its current window). */
    onRemintCatchup: suspend (channelUuid: String, currentUrl: String, absStartMillis: Long) -> String? = { _, _, _ -> null },
    /** Task #149: best-effort revoke of the native session on close
     *  (frees the server's per-session provider slot early). */
    onRevokeCatchup: (playbackUrl: String) -> Unit = {},
    /** Task #183: report local playhead/pause for a native catch-up
     *  session (keeps server stats honest + refreshes the idle TTL
     *  through long pauses). Returns false when the server lacks the
     *  endpoint - the screen then stops reporting for this playback. */
    onReportCatchupPosition: suspend (playbackUrl: String, positionSecs: Double, paused: Boolean) -> Boolean =
        { _, _, _ -> true },
    /** VOD version switching (Dispatcharr Direct Connect): the provider
     *  copies of the playing item. The Options sheet offers "Switch Version"
     *  only when there is more than one. */
    versionOptions: List<VodProviderOption> = emptyList(),
    /** The pinned version, or null for "Auto" (server priority + failover). */
    selectedVersion: VodProviderOption? = null,
    /** Records the selection in the VM and re-resolves the playback URL for
     *  it (null option = back to Auto). Returns the new session URL, or null
     *  when resolution failed (the player then keeps the current stream). */
    onSelectVersion: suspend (VodProviderOption?) -> String? = { null },
    /** Remembers what ExoPlayer MEASURED for the pinned provider copy, so the
     *  Version picker can describe copies the upstream panel never did.
     *
     *  MOVIES ONLY: wired by the movie player route alone. An episode option
     *  pins an m3u ACCOUNT rather than a specific file, so its relation id
     *  says nothing about what played; DVR and live playback have no provider
     *  copy at all. Leaving this at its no-op default is what excludes them. */
    onLearnStream: suspend (relationId: Int, stream: VodLearnedStream) -> Unit = { _, _ -> },
    /** GH #76: non-null on a DVR recording; shows the Multiview button. */
    onMultiview: (() -> Unit)? = null,
) {
    // Keep the screen on during VOD playback. Matches PlayerScreen for the
    // same reason: system screen-timeout would otherwise dim/sleep the panel
    // mid-movie. iOS parity via IdleTimerRefCount.
    KeepScreenOnWhilePlaying()

    val settingsVm: SettingsViewModel = hiltViewModel()
    val audioPassthrough by settingsVm.audioPassthroughEnabled
        .collectAsStateWithLifecycle(initialValue = false)
    val streamBufferSize by settingsVm.streamBufferSize.collectAsStateWithLifecycle(initialValue = "default")
    val videoScaleMode by settingsVm.videoScaleMode.collectAsStateWithLifecycle(
        initialValue = VIDEO_SCALE_FIT,
    )
    // Settings > Remote Control > Show remote hints.
    val showRemoteHints by settingsVm.showRemoteHints
        .collectAsStateWithLifecycle(initialValue = true)
    val watchVm: WatchProgressViewModel = hiltViewModel()

    val context = LocalContext.current
    val inPip by PipState.inPictureInPicture
    val pipAvailable = remember { context.supportsPip() }

    // VOD is always video, so leaving the app should auto-enter PiP while this
    // screen is up. Cleared when the player leaves composition.
    DisposableEffect(Unit) {
        PipState.videoPlaybackActive.value = true
        PipState.audioPlaybackActive.value = false
        onDispose { PipState.videoPlaybackActive.value = false }
    }

    var chromeVisible by remember { mutableStateOf(true) }
    var exoPlayer by remember { mutableStateOf<ExoPlayer?>(null) }
    // Always-on playback tracer (tag AerioTrace), the same instrument the live
    // holder uses. The "press" is the play / resume action that opened this
    // screen, so press->firstFrame here measures the whole on-demand tune.
    val tracer = remember {
        com.aeriotv.android.core.playback.PlaybackTracer().also { it.markPress(title) }
    }
    // Resolution / frame rate readout for the band's right end. Recomputed on
    // video-size / track changes only, never polled.
    val vodFormatBadge = rememberVideoFormatBadge(exoPlayer, streamUrl)

    // Options entry point (bottom chrome, rightmost): a small sheet with
    // Switch Version (when the item has > 1 provider copy) + Audio Track +
    // Subtitles. All FormFactorModal-based so they work on phone AND TV.
    var showOptionsSheet by remember { mutableStateOf(false) }
    var showVersionSheet by remember { mutableStateOf(false) }
    var showAudioSheet by remember { mutableStateOf(false) }
    var showSubtitlesSheet by remember { mutableStateOf(false) }
    var showSpeedSheet by remember { mutableStateOf(false) }
    var showQualitySheet by remember { mutableStateOf(false) }

    // The copy has a video track this device has no decoder for, so ExoPlayer
    // dropped it and is playing audio only. AerioMediaCodecVideoRenderer
    // already rescues what it can (Dolby Vision falls back to its HEVC base
    // layer); this is the residue that nothing can decode, and without a
    // notice it looks like a black-screen bug.
    var videoUnsupported by remember { mutableStateOf(false) }

    // GH #33 companion remote: register this screen's per-screen player with the
    // companion host while mounted, so a paired phone's play/pause/seek drives
    // THIS VOD/recording playback (the host otherwise drives the shared live
    // player, which is stopped on this route). Inert off Android TV: the host
    // only starts on FEATURE_LEANBACK devices.
    val companionHostReg = remember {
        dagger.hilt.android.EntryPointAccessors.fromApplication(
            context.applicationContext,
            PlayerScreenEntryPoint::class.java,
        ).companionHost()
    }
    DisposableEffect(Unit) {
        val provider = { exoPlayer }
        companionHostReg.externalPlayerProvider = provider
        onDispose {
            // Identity check: on A->B navigation between two VOD/recording items
            // the NavHost keeps A composed through the transition, so B registers
            // FIRST and A's dispose runs after -- an unconditional null here would
            // clobber B's registration and kill companion transport on B.
            if (companionHostReg.externalPlayerProvider === provider) {
                companionHostReg.externalPlayerProvider = null
            }
        }
    }

    // Player progress, polled every 500ms while the player is mounted. Backs
    // the scrubber + position/duration row. positionMs is the canonical
    // playback position; previewMs is the user's pending-drag position before
    // the seek is committed.
    var positionMs by remember { mutableLongStateOf(0L) }
    var durationMs by remember { mutableLongStateOf(0L) }
    var isPaused by remember { mutableStateOf(false) }
    var isDragging by remember { mutableStateOf(false) }
    var dragFraction by remember { mutableFloatStateOf(0f) }
    // Task #149: native catch-up seeks mint a session over the network,
    // so the re-tune lands via this scope rather than synchronously.
    val seekScope = rememberCoroutineScope()
    // Task #149: one-shot 4xx recovery for native sessions. A session's
    // 10-minute idle TTL lapses during a long pause; the next range
    // request then 404s, which the shared 4xx branch would treat as
    // "no archive" and close the player mid-replay. One silent re-mint
    // at the current position absorbs that; a second 4xx closes.
    var nativeRemintRecoveryUsed by remember { mutableStateOf(false) }
    // GH #116: catch-up resume position, recorded only while the player is
    // READY and after the resume lookup settled, so teardown and re-tune
    // transients (offset + 0) can never overwrite or drop the saved entry.
    var catchupResumeMs by remember { mutableStateOf(-1L) }
    var catchupResumeSettled by remember { mutableStateOf(false) }

    // ── Catch-up mode (task #136) ────────────────────────────────────────
    // durationMs is pinned to the programme length and positionMs is
    // programme-relative: the tuned stream only covers from the URL's start
    // to the programme end, so displayed position = window offset + player
    // position. Seeks outside the buffered window re-tune (see seekPlayer).
    val isCatchup = catchupEndMillis > catchupStartMillis &&
        (streamUrl.contains("/timeshift/") || streamUrl.contains("/proxy/catchup/"))
    // Task #149: native Dispatcharr catch-up session (vs XC wall-clock URL).
    val isNativeCatchup = isCatchup && catchupChannelUuid.isNotBlank() &&
        streamUrl.contains("/proxy/catchup/")
    // Tracer url-kind for this screen's tunes: dvr / catchup / vod.
    val traceKind = when {
        isDvr -> "dvr"
        isCatchup -> "catchup"
        else -> "vod"
    }
    // The URL the player is CURRENTLY tuned to. For native catch-up every
    // seek re-mint replaces it (new session_id); revoke-on-close and the
    // re-mint's base-host derivation both read this, never the original
    // streamUrl param.
    var currentPlaybackUrl by remember { mutableStateOf(PhoneVodMini.restoreUrl(streamUrl)) }
    // Task #149: native re-mints are serialized. While one mint is in
    // flight, later seek targets coalesce here and only the LATEST runs
    // when it lands (rapid +/-30s presses used to race out of order and
    // 503 the server's provider slot).
    var nativeRemintInFlight by remember { mutableStateOf(false) }
    var nativeRemintPendingMs by remember { mutableStateOf<Long?>(null) }
    // Task #150 (iOS parity): playback-error card state. The card shows the
    // real error, auto-retries on an escalating 5s->30s delay, and offers a
    // manual Retry; STATE_READY (any successful retry) clears everything.
    var playbackErrorMessage by remember { mutableStateOf<String?>(null) }
    var errorRetrySerial by remember { mutableIntStateOf(0) }
    var errorRetryCountdown by remember { mutableIntStateOf(0) }
    var errorReconnecting by remember { mutableStateOf(false) }
    // Programme-relative start of the currently tuned timeshift window (0 on
    // first tune; the seek target after each re-tune).
    var catchupOffsetMs by remember { mutableLongStateOf(PhoneVodMini.restoreCatchupOffset(streamUrl)) }

    // ── TV transport (task #44) ──────────────────────────────────────────
    // D-pad / media-key scrub preview. Non-null while the user is stepping
    // LEFT/RIGHT; holds the pending seek target in ms. The debounced
    // LaunchedEffect below commits the seek 650ms after the last step (iOS
    // PlayerView.scheduleScrubCommit parity) so key autorepeat sweeps the
    // preview instead of queueing one seek per repeat (no stutter).
    var scrubTargetMs by remember { mutableStateOf<Long?>(null) }
    // GH #78: set by the first deliberate seek of any kind (scrub commit,
    // d-pad skip, media key, scrubber drag). The from-beginning watcher below
    // stands down the moment this flips, so a correction can never land on top
    // of a position the user chose.
    var userSeeked by remember { mutableStateOf(false) }
    // In-progress DVR flow (iOS parity 2026-08-28). dvrActive flips OFF
    // when the recording finalizes mid-watch and playback migrates to
    // the completed /file/ item - the live-edge clamps and growing-
    // window duration logic must stop applying to what is now a fixed
    // file. One-shot migration; the end prompt is one-shot per session.
    var dvrActive by remember { mutableStateOf(PhoneVodMini.restoreDvrActive(streamUrl, isDvr)) }
    var dvrMigrated by remember { mutableStateOf(PhoneVodMini.restoreDvrMigrated(streamUrl)) }
    var dvrEndPromptVisible by remember { mutableStateOf(false) }
    // Apple #93 parity: position a /file/ migration started from (-1 = none
    // pending verification), how many times it fell back to HLS, and the
    // "Reloading..." status shown while it does.
    var dvrMigratedFromMs by remember { mutableStateOf(-1L) }
    var dvrReturnsToHls by remember { mutableStateOf(0) }
    var dvrStatusText by remember { mutableStateOf<String?>(null) }
    val returnToInProgressHls: (androidx.media3.exoplayer.ExoPlayer, Long, String) -> Unit = { p, atMs, why ->
        dvrReturnsToHls++
        Log.i(TAG, "[DVR] file not finalized; back to in-progress HLS at ${atMs}ms ($why)")
        dvrMigrated = false
        dvrActive = true
        dvrMigratedFromMs = -1L
        dvrStatusText = "Reloading..."
        p.setMediaItem(MediaItem.fromUri(streamUrl), atMs)
        p.prepare()
        p.playWhenReady = true
    }
    var dvrEndPromptDismissed by remember { mutableStateOf(false) }
    // iOS PlayerView.scrubStep acceleration: consecutive same-direction
    // steps grow the multiplier (1 + count/2, capped 12x of the 10s base).
    var scrubAccelCount by remember { mutableIntStateOf(0) }
    var scrubLastDirection by remember { mutableIntStateOf(0) }
    var scrubLastStepAt by remember { mutableLongStateOf(0L) }
    // Bumped on every handled remote press so the chrome auto-hide re-arms
    // (PlayerScreen Phase 172 pattern). Stays 0 on phone.
    var lastInteractionAt by remember { mutableLongStateOf(0L) }
    val playbackFocus = remember { FocusRequester() }
    // Which transport control the D-pad is "on" while chrome is up (TV only).
    // None on phone / while chrome hidden. PlayPause is the reveal default.
    var tvFocusZone by remember { mutableStateOf(TvVodFocusZone.None) }
    val isTvForm = (
        context.resources.configuration.uiMode and
            android.content.res.Configuration.UI_MODE_TYPE_MASK
        ) == android.content.res.Configuration.UI_MODE_TYPE_TELEVISION

    // GH #7 (True Android Fullscreen), VOD parity with the live player: hide the
    // status + nav bars in LANDSCAPE for edge-to-edge playback, but keep the
    // status bar in PORTRAIT so the top control banner never slides under a
    // camera cutout (in portrait the OS reliably reserves the cutout area with
    // the status bar on every device; the DisplayCutout inset is not always
    // exposed to apps, e.g. the Samsung Z Fold cover screen). Plus a manual
    // fullscreen toggle (forcedLandscape) that force-rotates to landscape and
    // pins it under a portrait rotation-lock (iOS PlayerView parity). Keyed on
    // orientation so a rotation re-applies the right mode; restored on dispose.
    var forcedLandscape by remember { mutableStateOf(false) }
    if (!isTvForm) {
        val activity = context.findActivity()
        val isLandscape = LocalConfiguration.current.orientation ==
            android.content.res.Configuration.ORIENTATION_LANDSCAPE
        DisposableEffect(activity, isLandscape) {
            val window = activity?.window
            val controller = window?.let {
                androidx.core.view.WindowCompat.getInsetsController(it, it.decorView)
            }
            controller?.apply {
                systemBarsBehavior = androidx.core.view.WindowInsetsControllerCompat
                    .BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                if (isLandscape) {
                    hide(androidx.core.view.WindowInsetsCompat.Type.systemBars())
                } else {
                    show(androidx.core.view.WindowInsetsCompat.Type.systemBars())
                }
            }
            onDispose {
                controller?.show(androidx.core.view.WindowInsetsCompat.Type.systemBars())
            }
        }
        // Orientation restore must NOT live in the isLandscape-keyed effect
        // above: that effect disposes on every rotation, so the forced
        // landscape from the fullscreen button was released the moment the
        // rotation landed and the phone snapped back to portrait.
        RestoreOrientationOnExit(activity)
    }

    // "Audio keeps playing after leaving the app" on TV (jonzee222): VOD owns
    // its OWN ExoPlayer (not the live holder MainActivity.onUserLeaveHint tears
    // down), and a TV has no PiP, so HOME left this player decoding audio at
    // the launcher. Pause on ON_STOP when on a TV (also covers screen-off).
    // Phone keeps the existing PiP / continue behavior. The player stays built,
    // so returning resumes from where it paused.
    if (isTvForm) {
        val lifecycleOwner = androidx.lifecycle.compose.LocalLifecycleOwner.current
        DisposableEffect(lifecycleOwner, exoPlayer) {
            val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
                if (event == androidx.lifecycle.Lifecycle.Event.ON_STOP) {
                    exoPlayer?.playWhenReady = false
                }
            }
            lifecycleOwner.lifecycle.addObserver(observer)
            onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
        }
    }

    // Phone (#120): HOME auto-enters PiP and VOD SHOULD keep playing in that
    // window, but CLOSING the PiP with its X must stop it -- mirroring the live
    // #106 fix. MainActivity's onPictureInPictureModeChanged X-dismiss branch
    // fires at the right moment (activity already CREATED) but reaches only the
    // live holder, so it invokes PipState.onPipDismissed; register this VOD
    // player's stop here. (onStop can't detect the X-dismiss: it runs BEFORE
    // onPictureInPictureModeChanged flips inPictureInPicture.) Cleared on
    // dispose so a backgrounded VOD screen is never stopped by a later live PiP.
    DisposableEffect(exoPlayer) {
        PipState.onPipDismissed = { exoPlayer?.playWhenReady = false }
        onDispose { PipState.onPipDismissed = null }
    }

    // Step the scrub preview one increment. Mirrors iOS PlayerView.scrubStep
    // (a single press moves by the Skip Intervals setting; key repeats use
    // the 10_000ms base, accelerating to 12x). Autorepeat events are throttled
    // to one step per 250ms so holding LEFT/RIGHT sweeps smoothly instead of
    // rocketing at the raw ~50ms system key-repeat rate.
    val scrubStep: (Int, Boolean) -> Unit = step@{ dir, isRepeat ->
        val now = android.os.SystemClock.uptimeMillis()
        if (isRepeat && now - scrubLastStepAt < 250L) return@step
        if (dir == scrubLastDirection && now - scrubLastStepAt < 1_000L) {
            scrubAccelCount += 1
        } else {
            scrubAccelCount = 0
        }
        scrubLastDirection = dir
        scrubLastStepAt = now
        val mult = minOf(12, 1 + scrubAccelCount / 2)
        val base = scrubTargetMs ?: positionMs
        // Clamp a DVR scrub a few seconds behind the live edge so a forward
        // sweep can't overrun the growing window and stall; plain VOD clamps
        // at the duration; unknown duration steps unclamped.
        val maxPos = if (durationMs > 0L) {
            if (dvrActive) (durationMs - DVR_WRITTEN_END_GUARD_MS).coerceAtLeast(0L) else durationMs
        } else {
            Long.MAX_VALUE
        }
        scrubTargetMs = (base + SkipIntervals.scrubDeltaMs(dir, isRepeat, mult)).coerceIn(0L, maxPos)
        chromeVisible = true
        lastInteractionAt = now
    }
    // Every transport seek funnels through here. Plain VOD/DVR = a direct
    // player seek. Catch-up (task #136) = the timeshift stream has no in-band
    // random access (unknown length, session-bound), but its URL encodes the
    // start time, so a seek outside the buffered window is a RE-TUNE: rebuild
    // the URL at programmeStart + target and prepare again. The URL's start
    // segment has minute granularity, so the window starts at the floored
    // minute and a residual in-stream seek lands the exact second. Targets
    // inside what's already buffered use a normal (instant) player seek.
    // Read from the player, which is current even while the controls are hidden.
    val introPlayer by androidx.compose.runtime.rememberUpdatedState(exoPlayer)
    val introEnd = rememberIntroEnd(videoId, positionMs = { introPlayer?.currentPosition ?: -1L })
    val serverQuality = rememberServerQuality(videoId, introPlayer)
    val seekPlayer: (Long) -> Unit = seek@{ rawTarget ->
        val player = exoPlayer ?: return@seek
        userSeeked = true
        if (!isCatchup) {
            var target = rawTarget
            if (dvrActive) {
                // Apple #93 parity: an in-progress recording's written end has
                // nothing buffered past it; a seek there stalls. Hold 12 s back.
                val writtenEnd = player.duration.takeIf { it > 0L }
                Log.i(TAG, "[DVR] seek to ${rawTarget / 1000}s (written end ${writtenEnd?.div(1000) ?: "?"}s)")
                if (writtenEnd != null) {
                    val maxPos = (writtenEnd - DVR_WRITTEN_END_GUARD_MS).coerceAtLeast(0L)
                    // >=: the scrub and skip paths already cap their target
                    // at the same guard, so a capped request arrives equal.
                    if (target >= maxPos) {
                        Log.i(TAG, "[DVR] seek clamped ${target / 1000}s -> ${maxPos / 1000}s (written end ${writtenEnd / 1000}s)")
                        target = maxPos
                    }
                }
                target = target.coerceAtLeast(0L)
            }
            player.seekTo(target)
            positionMs = target
            return@seek
        }
        val progLenMs = catchupEndMillis - catchupStartMillis
        val target = rawTarget.coerceIn(0L, (progLenMs - 5_000L).coerceAtLeast(0L))
        // NO in-buffer fast path: the catch-up stream reports LENGTH_UNSET
        // (UnboundedLengthDataSource) so TsExtractor emits an UNSEEKABLE
        // SeekMap and media3 collapses every seekTo into t=0 - which, with
        // backBufferDurationMs=0, resets the load and restarted playback
        // at the current WINDOW START (press +10s, jump minutes back).
        // Every catch-up seek re-tunes; it already handles both directions.
        val absFlooredStart = ((catchupStartMillis + target) / 60_000L) * 60_000L
        val windowOffset = (absFlooredStart - catchupStartMillis).coerceAtLeast(0L)
        if (isNativeCatchup) {
            // Task #149: native session seek = mint a NEW session at the
            // exact programme offset. NO minute flooring here: the sessions
            // API takes full-second timestamps, and flooring broke the
            // +/-30s skips (a +30 press from mid-minute floored BACKWARD
            // and then pinned every following press to the same window).
            // Mints are SERIALIZED: rapid presses used to fire overlapping
            // mint/prepare cycles that raced out of order and 503'd the
            // server's provider slot (tvOS log 2026-07-11); while one is
            // in flight, later targets coalesce and only the LATEST runs.
            // The outgoing session is revoked once the new one is playing
            // so its provider slot frees ahead of the 10-minute idle TTL.
            if (nativeRemintInFlight) {
                nativeRemintPendingMs = target
                positionMs = target
                return@seek
            }
            seekScope.launch {
                nativeRemintInFlight = true
                var t = target
                while (true) {
                    val outgoing = currentPlaybackUrl
                    val minted = onRemintCatchup(
                        catchupChannelUuid,
                        outgoing,
                        catchupStartMillis + t,
                    )
                    val pending = nativeRemintPendingMs
                    if (pending != null) {
                        // A newer target arrived while minting: the session
                        // just minted was never played, so free its slot and
                        // chase the newest target instead of a stale window.
                        nativeRemintPendingMs = null
                        if (minted != null) onRevokeCatchup(minted)
                        t = pending
                        continue
                    }
                    if (minted == null) {
                        Log.w(TAG, "Native catch-up re-mint failed; keeping current window")
                        // Held API key: stop at once with the key notice (Apple).
                        if (VodStreamRefusal.catchupKeyNotice(isCatchup, isTvForm, httpHeaders)) {
                            player.stop()
                            playbackErrorMessage = com.aeriotv.android.core.network.KEY_REJECTED_MESSAGE
                        }
                        break
                    }
                    onRevokeCatchup(outgoing)
                    currentPlaybackUrl = minted
                    catchupOffsetMs = t
                    positionMs = t
                    player.setMediaItem(MediaItem.fromUri(minted))
                    player.prepare()
                    player.playWhenReady = true
                    Log.i(TAG, "Native catch-up re-mint to ${t / 1000}s")
                    break
                }
                nativeRemintInFlight = false
            }
            return@seek
        }
        val newUrl = com.aeriotv.android.core.playback.CatchupUrlBuilder.rebuildForOffset(
            url = streamUrl,
            panelTimeZoneId = catchupTz.ifBlank { "UTC" },
            programmeStartMillis = catchupStartMillis,
            programmeEndMillis = catchupEndMillis,
            offsetMillis = windowOffset,
        )
        if (newUrl == null) {
            // Unable to rebuild the window URL: do nothing. A raw seekTo
            // would collapse to t=0 on the unseekable stream (see above).
            Log.w(TAG, "Catch-up re-tune URL rebuild failed; ignoring seek")
            return@seek
        }
        catchupOffsetMs = windowOffset
        // Honest minute granularity: the residual in-stream seek also
        // collapsed to 0 on the unseekable stream, so the scrubber showed
        // the target then visibly snapped back. Playback starts at the
        // floored minute; say so.
        positionMs = windowOffset
        player.setMediaItem(MediaItem.fromUri(newUrl))
        player.prepare()
        player.playWhenReady = true
        Log.i(TAG, "Catch-up re-tune to ${target / 1000}s (window ${windowOffset / 1000}s)")
    }
    // GH #135: hidden-chrome Left/Right outcome from VodHiddenChromeScrub
    // (Custom map SEEK_* / PLAY_PAUSE, or Skip Without Controls).
    val vodHiddenChromeAction: (Int, Boolean) -> Unit = { mode, isLeft ->
        when (mode) {
            VodHiddenChromeScrub.SKIP_BACK, VodHiddenChromeScrub.SKIP_FORWARD -> {
                scrubTargetMs = null
                scrubAccelCount = 0
                scrubLastDirection = 0
                val fwd = mode == VodHiddenChromeScrub.SKIP_FORWARD
                val skipFromMs = positionMs
                if (fwd) {
                    seekPlayer(min(
                        if (durationMs <= 0L) Long.MAX_VALUE
                        else if (dvrActive) (durationMs - DVR_WRITTEN_END_GUARD_MS).coerceAtLeast(0L) else durationMs,
                        positionMs + SkipIntervals.forwardMs,
                    ))
                } else {
                    seekPlayer(max(0L, positionMs - SkipIntervals.backMs))
                }
                val mapped = if (isLeft) VodHiddenChromeScrub.customLeftShort else VodHiddenChromeScrub.customRightShort
                if (mapped == com.aeriotv.android.core.remote.PlayerRemoteAction.SEEK_BACKWARD ||
                    mapped == com.aeriotv.android.core.remote.PlayerRemoteAction.SEEK_FORWARD
                ) {
                    Log.i(
                        TAG,
                        "[VOD] remote map ${if (isLeft) "Left" else "Right"} -> seek " +
                            if (fwd) "+${SkipIntervals.forwardMs / 1000} s" else "-${SkipIntervals.backMs / 1000} s",
                    )
                }
                // seekPlayer has already set positionMs to the target, so log
                // the press-time position captured above (the old line read
                // "from=<target>", which looked like a seek landing short).
                com.aeriotv.android.ui.tv.TvFocusTrace.player("vod hidden-chrome skip fwd=$fwd from=$skipFromMs to=$positionMs")
            }
            VodHiddenChromeScrub.PLAY_PAUSE -> exoPlayer?.let { it.playWhenReady = !it.playWhenReady }
            else -> Unit
        }
    }
    // Commit an in-progress scrub immediately (OK press, iOS "Select commits
    // an in-progress scrub right away"). Setting scrubTargetMs back to null
    // also cancels the pending debounce commit.
    val commitScrub: () -> Unit = {
        scrubTargetMs?.let { target -> seekPlayer(target) }
        scrubTargetMs = null
        scrubAccelCount = 0
        scrubLastDirection = 0
    }
    // Task #150: retry from the playback-error card (manual button + the
    // auto-reconnect loop). Catch-up re-tunes through seekPlayer (native
    // mints a fresh session -- the tuned URL is session-bound and may be
    // dead; XC rebuilds the window URL); plain VOD/DVR re-prepares the
    // current item in place (media3 keeps the position across prepare()).
    val doErrorRetry: () -> Unit = {
        val p = exoPlayer
        if (p != null) {
            if (isCatchup) {
                seekPlayer(positionMs)
            } else {
                p.prepare()
                p.playWhenReady = true
            }
        }
    }
    val togglePlayPause: () -> Unit = {
        exoPlayer?.let { player ->
            val nowPaused = !player.playWhenReady
            player.playWhenReady = nowPaused
            isPaused = !nowPaused
        }
        chromeVisible = true
        lastInteractionAt = android.os.SystemClock.uptimeMillis()
    }
    // Switch the playing item to another provider copy IN PLACE (same
    // mechanism as the native catch-up re-mint above): record the selection +
    // re-resolve via the caller, then swap the media item at the current
    // position so playback resumes where it was. Watch progress is keyed by
    // the movie/episode uuid, which is unchanged across versions, so resume
    // state survives the swap untouched.
    val switchVersion: (VodProviderOption?) -> Unit = { option ->
        seekScope.launch {
            val newUrl = onSelectVersion(option)
            val p = exoPlayer
            if (newUrl != null && p != null) {
                val resumeAt = p.contentPosition.coerceAtLeast(0L)
                currentPlaybackUrl = newUrl
                p.setMediaItem(MediaItem.fromUri(newUrl), resumeAt)
                p.prepare()
                p.playWhenReady = true
                Log.i(TAG, "VOD version switch; resuming at ${resumeAt / 1000}s")
            } else if (newUrl == null) {
                Log.w(TAG, "VOD version switch failed to resolve; keeping current stream")
            }
        }
    }

    // ── Learned stream measurements ─────────────────────────────────────
    // Dispatcharr relays each provider panel's ffprobe output to the Version
    // picker, but coverage is uneven: on a live server many copies publish a
    // bitrate and nothing else, and some publish nothing at all. A copy that
    // is PLAYING is fully described though, so we hand the real frame size and
    // codecs back to the VM and the picker keeps showing them. Still a
    // measurement start to finish; provider titles are never parsed.
    //
    // Keyed on the pinned copy's relation id: on Auto there is no copy to
    // attribute the measurement to. [onLearnStream] is a no-op unless the
    // caller is the MOVIE route (see its KDoc), and isDvr is belt and braces.
    val learnRelationId = selectedVersion?.relationId?.takeIf { !isDvr }
    val currentOnLearnStream by rememberUpdatedState(onLearnStream)
    DisposableEffect(exoPlayer, learnRelationId) {
        val player = exoPlayer
        if (player == null || learnRelationId == null) return@DisposableEffect onDispose { }
        // Playback reports the same format repeatedly (tracks change, then
        // READY, then again on every renderer reconfigure), so only a CHANGED
        // measurement is worth handing on.
        var lastRecorded: VodLearnedStream? = null
        fun capture() {
            val measured = player.readLearnedStream()
            if (measured.isEmpty || measured == lastRecorded) return
            lastRecorded = measured
            seekScope.launch { currentOnLearnStream(learnRelationId, measured) }
        }
        val listener = object : Player.Listener {
            override fun onTracksChanged(tracks: Tracks) = capture()
            override fun onPlaybackStateChanged(playbackState: Int) {
                if (playbackState == Player.STATE_READY) capture()
            }
        }
        player.addListener(listener)
        // A version switch reuses this ExoPlayer, so the copy already playing
        // can have announced its tracks before this effect re-registered.
        capture()
        onDispose { player.removeListener(listener) }
    }

    // ── Undecodable video detection ─────────────────────────────────────
    // Read support off the track groups rather than Tracks.isTypeSupported so
    // the meaning is explicit: the item carries video, and not one of its
    // video tracks can be played here. Support flags come from the renderer
    // capabilities, so a Dolby Vision copy rescued by the HEVC base-layer
    // fallback reads as supported and never trips this.
    DisposableEffect(exoPlayer) {
        val player = exoPlayer ?: return@DisposableEffect onDispose { }
        fun evaluate(tracks: Tracks) {
            val videoGroups = tracks.groups.filter { it.type == C.TRACK_TYPE_VIDEO }
            val playable = videoGroups.any { group ->
                (0 until group.length).any { group.isTrackSupported(it) }
            }
            val unsupported = videoGroups.isNotEmpty() && !playable
            if (unsupported != videoUnsupported) {
                videoUnsupported = unsupported
                if (unsupported) {
                    val codecs = videoGroups.flatMap { group ->
                        (0 until group.length).map { group.getTrackFormat(it).sampleMimeType ?: "?" }
                    }.distinct().joinToString()
                    Log.w(TAG, "No decoder for this copy's video ($codecs); playing audio only")
                }
            }
        }
        val listener = object : Player.Listener {
            override fun onTracksChanged(tracks: Tracks) = evaluate(tracks)
        }
        player.addListener(listener)
        evaluate(player.currentTracks)
        onDispose { player.removeListener(listener) }
    }

    EpisodeProgressAnnotate(videoId, title, posterUrl, progressMeta, watchVm)

    // Saved progress lookup. Null while loading; -1L after a confirmed "no
    // saved progress" read. Drives the resume-seek LaunchedEffect.
    var savedPositionMs by remember(videoId) { mutableStateOf<Long?>(null) }
    LaunchedEffect(videoId) {
        if (videoId.isNullOrBlank()) return@LaunchedEffect
        val existing = watchVm.get(videoId)
        // GH #75: a recording watched to (near) the end starts over on the
        // next open instead of resuming into its last minutes. Movies get
        // the same rule from the detail screen's Play / Resume split; a
        // recording has no detail screen, so the player applies it.
        // Not for an in-progress recording: its duration keeps growing, so a
        // position near the old written end reads as "finished" and Resume
        // restarted from 0 (Streamer 2026-10-12, recording 130).
        val finishedRecording = progressMeta?.vodType == "recording" && !isDvr &&
            existing != null && existing.isFinished
        savedPositionMs = PhoneVodMini.resumePosition(videoId, if (finishedRecording) -1L else existing?.positionMs ?: -1L)
    }

    // Black player background -- not the navy app-background -- so the
    // pre-first-frame gap reads as "loading" and 4:3/2.35:1 streams
    // letterbox to black bars instead of navy. Matches PlayerScreen +
    // every video player on every platform.
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
            // Android TV transport (task #44, tvOS PlayerView parity).
            // Live TV keeps its own model in PlayerScreen; this handler is
            // VOD + DVR recordings only and never runs on phone. Gated on
            // exoPlayer readiness so the loading screen's Close button
            // still receives OK presses.
            .onPreviewKeyEvent { event ->
                if (!isTvForm || exoPlayer == null) return@onPreviewKeyEvent false
                // The error overlay owns the remote while it is up. The player
                // object still exists during a playback error, so without this
                // the handler below keeps eating OK and the arrows for its
                // transport model: the card takes focus on Retry Now, the
                // button highlights, and no press ever reaches it or moves to
                // Close. Reported on the Google TV Streamer, 2026-08-15.
                // There is nothing playing behind the card to transport anyway.
                if (playbackErrorMessage != null) return@onPreviewKeyEvent false
                if (dvrEndPromptVisible) return@onPreviewKeyEvent false
                val handledKey = when (event.key) {
                    Key.DirectionCenter, Key.Enter, Key.NumPadEnter,
                    Key.DirectionLeft, Key.DirectionRight,
                    Key.DirectionUp, Key.DirectionDown,
                    Key.MediaPlayPause, Key.MediaPlay, Key.MediaPause,
                    Key.MediaRewind, Key.MediaFastForward,
                    -> true
                    else -> false
                }
                if (!handledKey) return@onPreviewKeyEvent false
                val skipTo = introEnd
                if (skipTo != null && !chromeVisible &&
                    (event.key == Key.DirectionCenter || event.key == Key.Enter || event.key == Key.NumPadEnter)
                ) {
                    if (event.type == KeyEventType.KeyDown) seekPlayer(skipTo)
                    return@onPreviewKeyEvent true
                }
                // Swallow the matching KeyUp too so the focused clickable
                // underneath never sees a half-delivered press.
                if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent true
                val isRepeat = event.nativeKeyEvent.repeatCount > 0
                val now = android.os.SystemClock.uptimeMillis()
                // EVERY handled press is a user action. The per-branch bumps
                // below are now redundant but harmless; this one guarantees no
                // branch can be added later that silently leaves the countdown
                // running from the previous action.
                lastInteractionAt = now
                val reveal = {
                    chromeVisible = true
                    if (tvFocusZone == TvVodFocusZone.None) tvFocusZone = TvVodFocusZone.PlayPause
                    lastInteractionAt = now
                }
                when (event.key) {
                    // Hardware media keys keep working regardless of zone.
                    Key.MediaPlay -> {
                        exoPlayer?.playWhenReady = true; isPaused = false; reveal()
                    }
                    Key.MediaPause -> {
                        exoPlayer?.playWhenReady = false; isPaused = true; reveal()
                    }
                    Key.MediaPlayPause -> {
                        if (scrubTargetMs != null) commitScrub(); togglePlayPause()
                        reveal()
                    }
                    Key.MediaRewind -> { reveal(); tvFocusZone = TvVodFocusZone.Scrubber; scrubStep(-1, isRepeat) }
                    Key.MediaFastForward -> { reveal(); tvFocusZone = TvVodFocusZone.Scrubber; scrubStep(+1, isRepeat) }

                    // OK / Select.
                    Key.DirectionCenter, Key.Enter, Key.NumPadEnter -> {
                        if (!chromeVisible) {
                            // First OK only reveals controls + lands on Play/Pause.
                            reveal()
                        } else when (tvFocusZone) {
                            TvVodFocusZone.Scrubber -> {
                                // Commit an in-progress scrub (iOS Select-commits).
                                if (scrubTargetMs != null) commitScrub()
                                lastInteractionAt = now
                            }
                            TvVodFocusZone.Rewind -> {
                                // Drop any stale scrub preview so its debounce
                                // can't override this discrete seek (see DOWN).
                                scrubTargetMs = null
                                scrubAccelCount = 0
                                scrubLastDirection = 0
                                val target = max(0L, positionMs - SkipIntervals.backMs)
                                seekPlayer(target); reveal()
                            }
                            TvVodFocusZone.Forward -> {
                                scrubTargetMs = null
                                scrubAccelCount = 0
                                scrubLastDirection = 0
                                val maxPos = if (durationMs > 0L) {
                                    if (dvrActive) (durationMs - DVR_WRITTEN_END_GUARD_MS).coerceAtLeast(0L) else durationMs
                                } else Long.MAX_VALUE
                                val target = min(maxPos, positionMs + SkipIntervals.forwardMs)
                                seekPlayer(target); reveal()
                            }
                            TvVodFocusZone.Options -> {
                                showOptionsSheet = true
                                lastInteractionAt = now
                            }
                            TvVodFocusZone.Multiview -> { onMultiview?.invoke() }
                            else -> { togglePlayPause() } // PlayPause / None
                        }
                    }

                    Key.DirectionLeft -> {
                        // A long press that STARTS with the chrome hidden scrubs
                        // exactly as it does with the chrome showing, revealing the
                        // chrome and the scrub position as it goes.
                        val skipMode = VodHiddenChromeScrub.skipDecision(true, isRepeat, chromeVisible, now)
                        if (skipMode != VodHiddenChromeScrub.NOT_SKIP) {
                            vodHiddenChromeAction(skipMode, true)
                            return@onPreviewKeyEvent true
                        }
                        if (VodHiddenChromeScrub.shouldScrub(isRepeat, chromeVisible)) {
                            reveal()
                            tvFocusZone = TvVodFocusZone.Scrubber
                            scrubStep(-1, true)
                        } else if (!chromeVisible) { reveal() }
                        else when (tvFocusZone) {
                            TvVodFocusZone.Scrubber -> scrubStep(-1, isRepeat)
                            TvVodFocusZone.PlayPause -> { tvFocusZone = TvVodFocusZone.Rewind; lastInteractionAt = now }
                            TvVodFocusZone.Forward -> { tvFocusZone = TvVodFocusZone.PlayPause; lastInteractionAt = now }
                            TvVodFocusZone.Options -> { tvFocusZone = if (onMultiview != null) TvVodFocusZone.Multiview else TvVodFocusZone.Forward; lastInteractionAt = now }
                            TvVodFocusZone.Multiview -> { tvFocusZone = TvVodFocusZone.Forward; lastInteractionAt = now }
                            else -> { tvFocusZone = TvVodFocusZone.Rewind; lastInteractionAt = now } // Rewind/None: stay leftmost
                        }
                        chromeVisible = true
                    }
                    Key.DirectionRight -> {
                        // A long press that STARTS with the chrome hidden scrubs
                        // exactly as it does with the chrome showing, revealing the
                        // chrome and the scrub position as it goes.
                        val skipMode = VodHiddenChromeScrub.skipDecision(false, isRepeat, chromeVisible, now)
                        if (skipMode != VodHiddenChromeScrub.NOT_SKIP) {
                            vodHiddenChromeAction(skipMode, false)
                            return@onPreviewKeyEvent true
                        }
                        if (VodHiddenChromeScrub.shouldScrub(isRepeat, chromeVisible)) {
                            reveal()
                            tvFocusZone = TvVodFocusZone.Scrubber
                            scrubStep(+1, true)
                        } else if (!chromeVisible) { reveal() }
                        else when (tvFocusZone) {
                            TvVodFocusZone.Scrubber -> scrubStep(+1, isRepeat)
                            TvVodFocusZone.PlayPause -> { tvFocusZone = TvVodFocusZone.Forward; lastInteractionAt = now }
                            TvVodFocusZone.Rewind -> { tvFocusZone = TvVodFocusZone.PlayPause; lastInteractionAt = now }
                            TvVodFocusZone.Forward -> { tvFocusZone = if (onMultiview != null) TvVodFocusZone.Multiview else TvVodFocusZone.Options; lastInteractionAt = now }
                            TvVodFocusZone.Multiview -> { tvFocusZone = TvVodFocusZone.Options; lastInteractionAt = now }
                            else -> { tvFocusZone = TvVodFocusZone.Options; lastInteractionAt = now } // Options/None: stay rightmost
                        }
                        chromeVisible = true
                    }
                    // UP enters the scrubber so the user can D-pad scrub.
                    Key.DirectionUp -> {
                        reveal(); tvFocusZone = TvVodFocusZone.Scrubber
                    }
                    // DOWN drops back from the scrubber to the control row
                    // (Play/Pause); from the control row it just keeps chrome up.
                    Key.DirectionDown -> {
                        reveal()
                        if (tvFocusZone == TvVodFocusZone.Scrubber) {
                            // Cancel any pending scrub preview when leaving the
                            // scrubber so its ~650ms debounce can't later fire a
                            // stale seekTo over a Rewind/Forward/PlayPause action.
                            scrubTargetMs = null
                            scrubAccelCount = 0
                            scrubLastDirection = 0
                            tvFocusZone = TvVodFocusZone.PlayPause
                        }
                    }
                }
                true
            },
    ) {
        // Loading detail line ("Connecting to server" / "Waiting for stream
        // data" / "Received X MB") under the spinner text, after 3 s. Kept in
        // LoadingDetailLine.kt and called with ONE line: this composable is at
        // the ART verifier's register limit.
        VodLoadingDetail(loadingMessage, streamUrl, exoPlayer, tracer, isTvForm)
        // Don't mount MPV until the proxy redirect has been resolved into a
        // session URL - otherwise libmpv hits the 301 path that strips our
        // auth headers and fails with "Failed to open".
        if (streamUrl.isBlank() || loadingMessage != null) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text(
                    text = loadingMessage ?: "Loading…",
                    style = MaterialTheme.typography.titleMedium,
                    color = Color.White,
                )
            }
            // Close affordance during load / error. Phone/tablet only: the X is
            // not D-pad-reachable on TV (GH #32), so TV cancels a stuck load with
            // the remote Back button (pops the nav back stack) instead.
            if (!isTvForm) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .align(Alignment.TopCenter)
                        .windowInsetsPadding(WindowInsets.statusBars.union(WindowInsets.displayCutout))
                        .padding(horizontal = 12.dp, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(
                        modifier = Modifier
                            .size(44.dp)
                            .clip(CircleShape)
                            .background(Color.Black.copy(alpha = 0.55f)),
                        contentAlignment = Alignment.Center,
                    ) {
                        IconButton(onClick = onClose) {
                            Icon(
                                imageVector = Icons.Filled.Close,
                                contentDescription = "Close",
                                tint = Color.White,
                            )
                        }
                    }
                }
            }
            return
        }

        AndroidView(
            // Half folded: the top half only (HalfFoldPlayer.kt).
            modifier = halfFoldVideoModifier(isTvForm),
            factory = { ctx ->
                // VOD-friendly buffer windows. Bigger than the live numbers
                // in AerioExoPlayerHolder because VOD users tolerate a
                // slightly slower start in exchange for smoother seeking
                // and fewer rebuffers across the duration of a long film.
                // Apple #93 parity: an in-progress recording caps the forward
                // buffer at 15 s, so start, resume and seek fetch only what is
                // about to play from a playlist the server is still writing.
                val inProgressDvr = dvrActive && !dvrMigrated
                val loadControl = DefaultLoadControl.Builder()
                    .setBufferDurationsMs(
                        /* minBufferMs */ 15_000,
                        /* maxBufferMs */ if (inProgressDvr) 15_000 else 50_000,
                        /* bufferForPlaybackMs */ 2_000,
                        /* bufferForPlaybackAfterRebufferMs */ 5_000,
                    )
                    .build()

                // OkHttp under the shared sign-in redirect rule (PlaybackHttp):
                // the DefaultHttpDataSource this replaces re-sent the auth
                // headers on every redirect hop, to any host. Send a real
                // player UA (parity with live path); some panels reject the
                // platform "Dalvik/..." default. A User-Agent header wins.
                // [VOD-HTTP] per-connection trace (observer only; VodHttpTrace).
                val httpTrace = com.aeriotv.android.core.playback.VodHttpTrace()
                val dataSourceFactory = com.aeriotv.android.core.playback.PlaybackHttp.factory(
                    httpHeaders,
                    "AerioTV/${com.aeriotv.android.BuildConfig.VERSION_NAME} (Android; ${android.os.Build.MODEL})",
                    eventListenerFactory = httpTrace.eventListenerFactory,
                )

                val renderersFactory =
                    com.aeriotv.android.core.playback.aerioRenderersFactory(
                        ctx,
                        audioPassthrough,
                        // GH #45: on-demand (VOD + DVR recordings) prefers the
                        // FFmpeg audio decoder so HE-AAC/SBR recordings that the
                        // platform hardware AAC decoder fails on (Hisense/MediaTek
                        // c2.android.aac.decoder err 0xe) decode reliably. Live +
                        // multiview keep hardware-first (default false).
                        preferSoftwareAudio = true,
                    )

                // Wrap the header-aware HTTP factory in DefaultDataSource.Factory
                // so a local DVR recording's file:// URL resolves through
                // FileDataSource while remote URLs (VOD + Dispatcharr server
                // recordings) still flow through the HTTP factory carrying the
                // auth headers. A bare HTTP factory cannot open file://, so
                // local recordings would otherwise fail to load.
                val upstreamFactory: androidx.media3.datasource.DataSource.Factory =
                    DefaultDataSource.Factory(ctx, com.aeriotv.android.core.playback.StreamGate.Factory(dataSourceFactory, httpHeaders)).let { base ->
                        // Catch-up (task #133): a Dispatcharr /timeshift/ archive
                        // reports an estimated Content-Length and re-redirects to
                        // a fresh ?session_id on every connection, so ExoPlayer's
                        // TS end-seek-for-duration EOFs before playback. Hiding the
                        // length makes it stream forward like live TS. VOD +
                        // recordings keep their real length for whole-file seeking.
                        if (streamUrl.contains("/timeshift/")) {
                            com.aeriotv.android.core.playback.UnboundedLengthDataSource.Factory(base)
                        } else {
                            base
                        }
                    }
                // Byte-flow accounting for the [FEED] heartbeat. Pass-through
                // only; it counts bytes and changes nothing about the transfer.
                val tracedFactory = tracer.wrapDataSourceFactory(httpTrace.wrap(upstreamFactory))
                // Matroska titles carry their declared frame rate into the
                // video Format (frame-rate match, DeclaredRateExtractorsFactory).
                // A helper call, not an inline constructor: this composable
                // sits at the ART verifier's register limit.
                val mediaSourceFactory = com.aeriotv.android.core.playback.vodMediaSourceFactory(ctx)
                    .setDataSourceFactory(tracedFactory)
                    // A rate-limited or stream-limited open is never re-GET by
                    // Media3 itself (StreamGate, VodStreamRefusal).
                    .setLoadErrorHandlingPolicy(com.aeriotv.android.core.playback.StreamGate.LoadErrorPolicy())

                // Phone mini expand (PhoneVodMini.kt): adopt the instance that
                // kept playing in the floating mini instead of building one.
                val player = (
                    PhoneVodMini.adopt(streamUrl) ?: ExoPlayer.Builder(ctx)
                        .setRenderersFactory(renderersFactory)
                        .setLoadControl(loadControl)
                        .setMediaSourceFactory(mediaSourceFactory)
                        .setHandleAudioBecomingNoisy(true)
                        .build()
                    )
                    .apply {
                        // Always-on tune/stall/feed tracer (tag AerioTrace).
                        addAnalyticsListener(tracer.analyticsListener)
                        com.aeriotv.android.core.playback.VodHttpTrace.attach(this, httpTrace)
                        tracer.tracedPlayer = this
                        addListener(object : Player.Listener {
                            // The tracer's AnalyticsListener does not observe
                            // first frame, so the summary line is emitted here
                            // (once per tune; the tracer self-guards).
                            override fun onRenderedFirstFrame() {
                                tracer.onFirstFrame()
                            }

                            override fun onPlayerError(error: PlaybackException) {
                                Log.e(TAG, "VOD ExoPlayer error: ${error.errorCodeName}", error)
                                com.aeriotv.android.core.playback.VodHttpTrace.forPlayer(this@apply)
                                    ?.logSummary(error.errorCodeName)
                                // [VOD-PARSE] cause chain + first bytes; PARSING_* only.
                                com.aeriotv.android.core.playback.VodHttpTrace
                                    .logParseFailure(this@apply, error, traceKind)
                                // Stream 429 (shared spec 2026-11-10): Dispatcharr
                                // rate-limited this network, or the stream limit.
                                // Before the catch-up 4xx rules: timeshift says
                                // "Stream limit exceeded" with a 403.
                                VodStreamRefusal.onError(error, streamUrl)?.let { line ->
                                    playbackErrorMessage = line
                                    errorReconnecting = false
                                    return
                                }
                                // The screen that owns the stream may have its own fix
                                // (Plex: ask the server for a playable copy, or explain).
                                StreamFixes.handle(streamUrl, error, this@apply)?.let { line ->
                                    if (line.isNotEmpty()) {
                                        playbackErrorMessage = line
                                        errorReconnecting = false
                                    }
                                    return
                                }
                                // Catch-up (task #136): a provider that flags
                                // tv_archive but serves no archive answers the
                                // timeshift URL with 404 "Catch-up not
                                // available yet". Only a genuine no-archive
                                // 4xx closes; everything else falls through to
                                // the task #150 error card below.
                                if (isCatchup &&
                                    error.errorCode ==
                                    PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS
                                ) {
                                    val status = (error.cause as?
                                        androidx.media3.datasource.HttpDataSource
                                            .InvalidResponseCodeException)?.responseCode ?: 0
                                    if (status in 400..499 &&
                                        isNativeCatchup && !nativeRemintRecoveryUsed
                                    ) {
                                        // Native session TTL lapsed (long
                                        // pause / missed handshake): re-mint
                                        // at the current position instead of
                                        // kicking the user out.
                                        nativeRemintRecoveryUsed = true
                                        seekScope.launch {
                                            val resumeAt = positionMs.coerceAtLeast(0L)
                                            val minted = onRemintCatchup(
                                                catchupChannelUuid,
                                                currentPlaybackUrl,
                                                catchupStartMillis + resumeAt,
                                            )
                                            val p = exoPlayer
                                            if (minted != null && p != null) {
                                                currentPlaybackUrl = minted
                                                catchupOffsetMs = resumeAt
                                                positionMs = resumeAt
                                                p.setMediaItem(MediaItem.fromUri(minted))
                                                tracer.recover("catch-up session re-mint")
                                                tracer.markTuneStart(title, traceKind)
                                                p.prepare()
                                                p.playWhenReady = true
                                                Log.i(TAG, "Native catch-up session recovered after 4xx")
                                            } else {
                                                // Silent recovery failed: the
                                                // card (with its remint-aware
                                                // Retry) takes over.
                                                Log.w(TAG, "Catch-up session expired (HTTP $status); re-mint failed")
                                                playbackErrorMessage =
                                                    com.aeriotv.android.core.playback.PlaybackFailureCopy.text(
                                                        com.aeriotv.android.core.playback.FailureCategory.CATCHUP_EXPIRED,
                                                        com.aeriotv.android.core.playback.FailureNoun.CHANNEL,
                                                        hasRetryControl = true,
                                                    )
                                                errorReconnecting = false
                                            }
                                        }
                                        return
                                    }
                                    if (status in 400..499 && !isNativeCatchup) {
                                        android.widget.Toast.makeText(
                                            ctx,
                                            "Catch-up isn't available for this program on your provider.",
                                            android.widget.Toast.LENGTH_LONG,
                                        ).show()
                                        onClose()
                                        return
                                    }
                                }
                                // In-progress DVR: the /hls/ playlist DIES when
                                // Dispatcharr finalizes the recording (404 ->
                                // SPA HTML / parser error). The recording is
                                // not gone - it became a file. Migrate in
                                // place to the completed /file/ endpoint at
                                // the same position (iOS parity) instead of
                                // letting the retry loop hammer a URL that
                                // will never come back.
                                if (dvrMigrated && dvrMigratedFromMs >= 0L && dvrReturnsToHls < DVR_MAX_HLS_RETURNS) {
                                    // The /file/ twin failed right after a
                                    // migration: not finalized yet. Back to
                                    // the in-progress HLS at the saved spot.
                                    returnToInProgressHls(this@apply, dvrMigratedFromMs, "error ${error.errorCodeName}")
                                    return
                                }
                                if (dvrActive && completedUrl != null && !dvrMigrated) {
                                    dvrMigrated = true
                                    dvrActive = false
                                    dvrEndPromptVisible = false
                                    val resumeAt = this@apply.currentPosition.coerceAtLeast(0L)
                                    dvrMigratedFromMs = resumeAt
                                    Log.i(TAG, "DVR finalized mid-watch: migrating to /file/ at ${resumeAt}ms")
                                    this@apply.setMediaItem(
                                        MediaItem.fromUri(completedUrl),
                                        resumeAt,
                                    )
                                    tracer.recover("DVR finalized; migrating to /file/")
                                    tracer.markTuneStart(title, "dvr")
                                    this@apply.prepare()
                                    this@apply.playWhenReady = true
                                    return
                                }
                                // Task #150 (iOS parity): every other failure
                                // surfaces the error card; the card auto-retries
                                // and offers manual Retry. It shows the plain
                                // category sentence, never the raw error (a
                                // screenshot must not expose the server); the
                                // raw error is in the log line above.
                                playbackErrorMessage = VodStreamRefusal.failureText(error, isCatchup, ctx)
                                errorReconnecting = false
                            }

                            override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                                if (!dvrActive) return
                                Log.i(TAG, "[DVR] ${if (playWhenReady) "resume" else "pause"} at ${this@apply.currentPosition / 1000}s")
                            }

                            override fun onPlaybackStateChanged(playbackState: Int) {
                                // A retry (manual, auto, or the silent native
                                // re-mint) reached steady playback: dismiss
                                // the card and reset the escalation.
                                // A migrated /file/ that is ready but not
                                // seekable (no cues yet) is still being
                                // written; a resume position would restart it
                                // from the top.
                                if (playbackState == Player.STATE_READY && dvrMigrated && dvrMigratedFromMs >= 0L) {
                                    if (!this@apply.isCurrentMediaItemSeekable && dvrMigratedFromMs > 0L &&
                                        dvrReturnsToHls < DVR_MAX_HLS_RETURNS
                                    ) {
                                        returnToInProgressHls(this@apply, dvrMigratedFromMs, "unseekable")
                                        return
                                    }
                                    dvrMigratedFromMs = -1L
                                }
                                if (playbackState == Player.STATE_READY) dvrStatusText = null
                                if (playbackState == Player.STATE_READY) VodStreamRefusal.reset()
                                if (playbackState == Player.STATE_READY &&
                                    playbackErrorMessage != null
                                ) {
                                    playbackErrorMessage = null
                                    errorReconnecting = false
                                    errorRetryCountdown = 0
                                    errorRetrySerial = 0
                                }
                            }
                        })
                        playWhenReady = PhoneVodMini.playWhenReadyFor(this)
                        // "Watch from Beginning" on an in-progress recording
                        // pins the START POSITION at prepare time rather than
                        // seeking afterwards. Media3 resolves a live HLS to its
                        // DEFAULT position (the live edge) the moment the window
                        // is known, so a seek issued from a LaunchedEffect was
                        // racing that resolution and losing - the user landed at
                        // live and had to rewind by hand (Logan 2026-08-10).
                        // An explicit start position means the default is never
                        // consulted, so there is no race to lose.
                        //
                        // GH #78: the pin alone was not enough. Dispatcharr's
                        // DVR muxer omits EXT-X-ENDLIST, so media3 builds a
                        // DYNAMIC window whose DEFAULT position is the live
                        // edge, and any time our pinned 0 was masked against
                        // the placeholder timeline that default won instead.
                        // So move the default itself. HlsMediaSource derives
                        // the live window's default start position as
                        // `durationUs + liveEdgeOffsetUs - targetOffsetMs`,
                        // having first constrained targetOffsetMs to at most
                        // `durationUs + liveEdgeOffsetUs`. Dispatcharr writes
                        // no EXT-X-PROGRAM-DATE-TIME, so liveEdgeOffsetUs is
                        // 0, an oversized target offset clamps to the full
                        // duration, and the default start position lands on
                        // the FIRST segment. That is the same thing the Apple
                        // build asks ffmpeg for with live_start_index=0: the
                        // decision is made before the first byte is fetched,
                        // so there is no resolution race left to lose.
                        // Leaving min/max playback speed unset also pins the
                        // rate at 1.0x, so media3 never speeds up trying to
                        // chase the live edge.
                        if (PhoneVodMini.isAdopted(this)) {
                            // Already tuned and positioned; prepare() below is a no-op.
                        } else if (isDvr && !startAtLiveEdge) {
                            val fromStartItem = MediaItem.Builder()
                                .setUri(streamUrl)
                                .setLiveConfiguration(
                                    MediaItem.LiveConfiguration.Builder()
                                        .setTargetOffsetMs(WATCH_FROM_START_TARGET_OFFSET_MS)
                                        .build(),
                                )
                                .build()
                            setMediaItem(fromStartItem, 0L)
                        } else {
                            setMediaItem(MediaItem.fromUri(streamUrl))
                        }
                        tracer.markTuneStart(title, traceKind)
                        prepare()
                    }

                Log.i(TAG, "Loading VOD on ExoPlayer: ${com.aeriotv.android.core.debug.LogSanitizer.maskStreamUrl(streamUrl)}")
                exoPlayer = player

                PlayerView(ctx).apply {
                    layoutParams = ViewGroup.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.MATCH_PARENT,
                    )
                    useController = false
                    // Never PlayerView's own spinner: VodLoadingDetail draws the
                    // single tvOS-parity stack (spinner + status + detail line).
                    setShowBuffering(PlayerView.SHOW_BUFFERING_NEVER)
                    resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
                    setPlayer(player)
                    VodFrameRateMatch.attach(this, player, tracer)
                }
            },
            update = { view ->
                // Video Scale (Fit / Fill); PiP always stays Fit. See VideoScale.kt.
                view.resizeMode = videoScaleResizeMode(videoScaleMode, inPip)
            },
            onRelease = { view ->
                // Releases (with the task #149 native catch-up revoke), or keeps
                // the instance when it was handed to the phone mini.
                VodFrameRateMatch.detach(view, tracer)
                PhoneVodMini.releaseOrRetain(
                    exoPlayer, tracer, view, catchupOffsetMs,
                    isNativeCatchup, currentPlaybackUrl, onRevokeCatchup,
                )
                exoPlayer = null
            },
        )

        // Transient "Fit" / "Fill" label for the pinch gesture on the tap layer
        // below. Non-interactive: the detector itself is a modifier there, since
        // a sibling overlay Box would swallow every tap. One line: all of the
        // state lives in VideoScale.kt, since this composable is at the ART
        // verifier's register limit.
        VideoScaleLabelOverlay(enabled = !isTvForm && !inPip)

        // 1 s heartbeat poll for the tracer (parity with the live holder's
        // watchdog cadence). The tracer itself rate-limits to one [PERF] +
        // one [FEED] line per 15 s and is silent while not playing.
        LaunchedEffect(exoPlayer) {
            val player = exoPlayer ?: return@LaunchedEffect
            while (true) {
                delay(1_000L)
                tracer.tick(player)
            }
        }

        // Resume from saved position. Wait until the player reports a
        // sane duration before issuing seekTo -- ExoPlayer accepts
        // seekTo in STATE_IDLE but it's a no-op until the manifest is
        // parsed and contentDuration arrives.
        LaunchedEffect(exoPlayer, savedPositionMs) {
            val player = exoPlayer ?: return@LaunchedEffect
            // DVR: the tap path resumes the saved position (iOS parity,
            // dvrAutoResume); explicit Start at Live / Watch from
            // Beginning keep their own start handling.
            if (isDvr && !dvrAutoResume) return@LaunchedEffect
            if (startFromBeginning) return@LaunchedEffect
            val pos = savedPositionMs ?: return@LaunchedEffect
            if (pos <= 0L) return@LaunchedEffect
            // The from-beginning watcher would drag a DVR resume back to
            // 0 for 45s; a deliberate restore counts as a user seek.
            if (isDvr) userSeeked = true
            // Spin until the player has parsed duration. Bail out after
            // ~6s so a broken / DRM-locked stream doesn't leak this
            // coroutine.
            var waited = 0L
            while (player.contentDuration <= 0L && waited < 6_000L) {
                delay(200L)
                waited += 200L
            }
            // Defensive (GH #45): never seek into a player that has already
            // errored. A seekTo triggers a codec flush; flushing an
            // already-errored MediaCodec throws IllegalStateException and turns
            // a recoverable decode error into a fatal native crash cascade
            // (seen in the #45 logcat: "Resumed from 10000ms" -> native_flush
            // IllegalStateException). The HE-AAC decode fix makes this path
            // healthy, but the guard is cheap insurance for any future error.
            if (player.contentDuration > 0L && player.playerError == null) {
                player.seekTo(pos)
                Log.i(TAG, "Resumed from ${pos}ms")
                // GH #75: recordings have no Resume / Play choice up front,
                // so say where playback picked up (possibly a position saved
                // on another device via sync).
                if (progressMeta?.vodType == "recording") {
                    val totalSecs = pos / 1000L
                    val label = if (totalSecs >= 3600L) {
                        String.format(
                            java.util.Locale.US, "%d:%02d:%02d",
                            totalSecs / 3600L, (totalSecs % 3600L) / 60L, totalSecs % 60L,
                        )
                    } else {
                        String.format(java.util.Locale.US, "%d:%02d", totalSecs / 60L, totalSecs % 60L)
                    }
                    android.widget.Toast.makeText(
                        context, "Resuming from $label", android.widget.Toast.LENGTH_SHORT,
                    ).show()
                }
            }
        }

        // GH #116: catch-up resume, same model as recordings above (GH #75):
        // no up-front choice, silent auto-resume (Apple parity), not the "Resuming from M:SS"
        // toast. Keyed by channel id + program start; saved on exit,
        // cleared once playback reaches the end.
        // A mini-player expand hands over a session already at its spot.
        val catchupExpandHandoff = remember {
            PhoneVodMini.restoreUrl(streamUrl) != streamUrl ||
                PhoneVodMini.restoreCatchupOffset(streamUrl) > 0L
        }
        LaunchedEffect(exoPlayer) {
            val player = exoPlayer ?: return@LaunchedEffect
            if (!isCatchup) return@LaunchedEffect
            if (catchupChannelId.isBlank() || catchupExpandHandoff) {
                Log.i(TAG, "[CATCHUP] resume skipped (channel=${catchupChannelId.isNotBlank()} handoff=$catchupExpandHandoff)")
                if (catchupExpandHandoff && catchupChannelId.isNotBlank()) {
                    Log.i(TAG, "[CATCHUP] identity carried on expand id=${com.aeriotv.android.core.playback.CatchupResumeStore.key(catchupChannelId, catchupStartMillis)}")
                }
                catchupResumeSettled = true
                return@LaunchedEffect
            }
            val progLen = catchupEndMillis - catchupStartMillis
            val saved = com.aeriotv.android.core.playback.CatchupResumeStore.get(
                context, catchupChannelId, catchupStartMillis, progLen,
            ) ?: run {
                Log.i(TAG, "[CATCHUP] no resume entry for $catchupChannelId@$catchupStartMillis")
                catchupResumeSettled = true
                return@LaunchedEffect
            }
            var waited = 0L
            while (player.playbackState != androidx.media3.common.Player.STATE_READY && waited < 8_000L) {
                delay(200L)
                waited += 200L
            }
            // No playerError gate: the re-tune is itself the recovery path
            // (native re-mints a fresh session, Xtream rebuilds the window URL).
            catchupResumeMs = saved
            seekPlayer(saved)
            catchupResumeSettled = true
            Log.i(TAG, "[CATCHUP] resuming at ${saved / 1000L}s")
        }
        LaunchedEffect(exoPlayer) {
            val player = exoPlayer ?: return@LaunchedEffect
            if (!isCatchup || catchupChannelId.isBlank()) return@LaunchedEffect
            while (true) {
                delay(1_000L)
                // ENDED alone is not "reached the end": a revoked session or a
                // dropped TS connection also ends the source mid-program.
                if (player.playbackState == androidx.media3.common.Player.STATE_ENDED &&
                    positionMs >= (catchupEndMillis - catchupStartMillis) - com.aeriotv.android.core.playback.CatchupResumeStore.END_MARGIN_MS
                ) {
                    com.aeriotv.android.core.playback.CatchupResumeStore.clear(
                        context, catchupChannelId, catchupStartMillis,
                    )
                }
            }
        }
        DisposableEffect(exoPlayer) {
            onDispose {
                val player = exoPlayer ?: return@onDispose
                if (!isCatchup || catchupChannelId.isBlank()) return@onDispose
                val progLen = catchupEndMillis - catchupStartMillis
                val ended = player.playbackState == androidx.media3.common.Player.STATE_ENDED &&
                    positionMs >= progLen - com.aeriotv.android.core.playback.CatchupResumeStore.END_MARGIN_MS
                // Never observed READY (and no resume applied): keep any entry.
                if (!ended && catchupResumeMs < 0L) return@onDispose
                com.aeriotv.android.core.playback.CatchupResumeStore.save(
                    context, catchupChannelId, catchupStartMillis,
                    if (ended) progLen else catchupResumeMs, progLen,
                )
            }
        }

        // GH #78: "Watch from Beginning" on an in-progress recording.
        //
        // The start position is pinned to 0 at setMediaItem time (see the
        // player builder above), which is the primary fix. It is not
        // sufficient on its own. Dispatcharr records with
        // `-hls_flags append_list+omit_endlist` and writes no
        // EXT-X-PLAYLIST-TYPE, so by spec the playlist is a LIVE playlist and
        // media3 builds a DYNAMIC window whose DEFAULT position is the live
        // edge. Whenever the real window resolves after our pin was masked
        // against the placeholder timeline, that default wins and the user
        // lands at live with 25 minutes to rewind by hand.
        //
        // The previous backstop sampled the position exactly ONCE, and only
        // within 6 seconds of the player being built. Both limits fail in
        // precisely the case kmac reported: on a cold app launch on a
        // low-power Google TV box, a 25-minute recording's playlist (375+
        // segments at Dispatcharr's -hls_time 4) can take longer than 6s to
        // resolve, and if the single sample lands BEFORE it resolves it reads
        // ~0, logs "nothing to correct", and exits, leaving nothing to catch
        // the drag that follows. That is exactly the reported shape: broken
        // from a fresh launch, fine once the app is warm.
        //
        // So follow playback instead of guessing once. Dispatcharr uses
        // `-hls_list_size 0`, so no segment ever rolls off and window position
        // 0 stays valid for the whole recording; a correction can never
        // strand the user mid-window.
        LaunchedEffect(exoPlayer, isDvr, startAtLiveEdge) {
            if (!isDvr || startAtLiveEdge) return@LaunchedEffect
            val player = exoPlayer ?: return@LaunchedEffect
            val startedAt = android.os.SystemClock.elapsedRealtime()
            var lastPos = -1L
            var corrections = 0
            while (android.os.SystemClock.elapsedRealtime() - startedAt < WATCH_FROM_START_WINDOW_MS) {
                delay(200L)
                if (userSeeked) {
                    Log.i(TAG, "DVR from-beginning: user seeked, standing down (corrections=$corrections)")
                    return@LaunchedEffect
                }
                // GH #45: never seek into an errored player. seekTo flushes the
                // codec, and flushing an already-errored MediaCodec turns a
                // recoverable decode error into a fatal native crash cascade.
                // Reset the position baseline so the reconnect that follows is
                // not mistaken for a live-edge drag.
                if (player.playerError != null) {
                    lastPos = -1L
                    continue
                }
                // media3 publishes a placeholder window (empty timeline, not
                // seekable) while the playlist loads. Treat that as "not
                // resolved yet" and KEEP WAITING; the old 6s cap gave up here.
                if (player.currentTimeline.isEmpty || !player.isCurrentMediaItemSeekable) {
                    lastPos = -1L
                    continue
                }
                val pos = player.contentPosition
                // Two shapes of the same failure. Either the window resolved
                // straight to the live edge (the first resolved sample is
                // already deep into the recording), or it resolved late and
                // DRAGGED playback forward (position jumped much further than
                // 200ms of wall clock can account for). Normal playback moves
                // ~200ms per sample, so a 3s jump is never organic.
                val resolvedAtEdge = lastPos < 0L && pos > 5_000L
                val draggedForward = lastPos >= 0L && pos - lastPos > 3_000L
                if (resolvedAtEdge || draggedForward) {
                    if (corrections >= WATCH_FROM_START_MAX_CORRECTIONS) {
                        Log.w(
                            TAG,
                            "DVR from-beginning: window returned to ${pos}ms after $corrections " +
                                "corrections; standing down rather than looping seeks",
                        )
                        return@LaunchedEffect
                    }
                    player.seekTo(player.currentMediaItemIndex, 0L)
                    corrections++
                    Log.i(
                        TAG,
                        "DVR from-beginning: window resolved at ${pos}ms (live edge); " +
                            "corrected to window start (correction $corrections)",
                    )
                    lastPos = 0L
                    continue
                }
                lastPos = pos
            }
            Log.i(
                TAG,
                "DVR from-beginning: watcher done after ${WATCH_FROM_START_WINDOW_MS}ms " +
                    "(corrections=$corrections, position=${lastPos}ms)",
            )
        }

        // Periodic save. Mirrors iOS NowPlayingManager.currentWatchProgress's
        // ~5s persistence cadence. Same logic, just reading from ExoPlayer
        // instead of libmpv property-strings.
        //
        // rememberUpdatedState: this loop launches before the nav route's
        // movie/episode lookup resolves (Navigation.kt passes title/posterUrl
        // from a route-scoped ViewModel whose library is still loading), and
        // a LaunchedEffect closure captures its parameters at launch. Without
        // the indirection every save would persist the initial null poster +
        // placeholder title, which is how Continue Watching cards ended up
        // art-less.
        val latestTitle by rememberUpdatedState(title)
        val latestPosterUrl by rememberUpdatedState(posterUrl)
        LaunchedEffect(exoPlayer, videoId) {
            val player = exoPlayer ?: return@LaunchedEffect
            if (videoId.isNullOrBlank()) return@LaunchedEffect
            while (true) {
                delay(5_000L)
                // Once playback has ENDED, stop persisting: contentPosition pins
                // at the end, so the loop would keep re-saving a stale past-EOF
                // position and could overwrite the finished / advanced-up-next
                // state the final save already recorded. `continue` (not break)
                // so a seek back into the movie -- which leaves STATE_ENDED --
                // resumes saving for the re-watch.
                if (player.playbackState == androidx.media3.common.Player.STATE_ENDED) continue
                val pos = player.contentPosition
                val dur = player.contentDuration
                if (pos <= 0L || dur <= 0L) continue
                saveVodProgress(watchVm, videoId, latestTitle, latestPosterUrl, pos, dur, progressMeta, paused = !player.playWhenReady)
            }
        }

        // Exit flush + sync freshness (2026-08-28): the 5s loop loses the
        // tail on close, and progress otherwise reaches Drive only on the
        // 6h unmetered worker - cross-device resume felt broken. Persist
        // the final position on dispose and nudge an expedited one-shot
        // push (debounced by unique-work REPLACE; the worker re-checks
        // the master/category/initial-pull gates itself).
        val flushContext = androidx.compose.ui.platform.LocalContext.current
        DisposableEffect(exoPlayer, videoId) {
            onDispose {
                val player = exoPlayer ?: return@onDispose
                if (videoId.isNullOrBlank()) return@onDispose
                val pos = player.contentPosition
                val dur = player.contentDuration
                if (pos > 0L && dur > 0L &&
                    player.playbackState != androidx.media3.common.Player.STATE_ENDED
                ) {
                    saveVodProgress(watchVm, videoId, latestTitle, latestPosterUrl, pos, dur, progressMeta)
                }
                watchVm.playbackStopped(videoId, pos, dur)
                com.aeriotv.android.core.sync.DriveSyncWorker
                    .enqueueOneShotPush(flushContext.applicationContext)
            }
        }

        // Tight 500ms poll for scrubber state. ExoPlayer exposes the
        // values directly; no string parsing. The poll-instead-of-
        // observe trade is the same as the libmpv version: cheaper than
        // wiring listener callbacks for properties that fire on every
        // frame, and only runs while VOD is mounted.
        LaunchedEffect(exoPlayer) {
            val player = exoPlayer ?: return@LaunchedEffect
            val window = androidx.media3.common.Timeline.Window()
            // Task #183: throttled position/pause reports for native
            // catch-up sessions ride this poll (which keeps running while
            // paused - each accepted report refreshes the session idle
            // TTL, so a long pause can't expire the session). 20s cadence,
            // immediate on a pause-state flip; one 404 latches reporting
            // off (stable-tag server without the endpoint).
            var reportUnsupported = false
            var lastReportAtMs = 0L
            var lastReportedPaused: Boolean? = null
            var lastResumeSaveAtMs = android.os.SystemClock.elapsedRealtime()
            while (true) {
                delay(500L)
                if (isDragging) continue
                // Catch-up: the tuned stream only spans window-start..prog-end,
                // so the programme-relative position adds the window offset and
                // the duration is the (fixed, known) programme length.
                if (isCatchup) {
                    positionMs = catchupOffsetMs + player.contentPosition.coerceAtLeast(0L)
                    durationMs = catchupEndMillis - catchupStartMillis
                    isPaused = !player.playWhenReady
                    if (catchupResumeSettled && catchupChannelId.isNotBlank() &&
                        player.playbackState == androidx.media3.common.Player.STATE_READY
                    ) {
                        catchupResumeMs = positionMs
                        val nowMs = android.os.SystemClock.elapsedRealtime()
                        if (nowMs - lastResumeSaveAtMs >= 30_000L) {
                            lastResumeSaveAtMs = nowMs
                            com.aeriotv.android.core.playback.CatchupResumeStore.save(
                                context, catchupChannelId, catchupStartMillis,
                                catchupResumeMs, catchupEndMillis - catchupStartMillis,
                            )
                        }
                    }
                    if (isNativeCatchup && !reportUnsupported) {
                        val nowMs = android.os.SystemClock.elapsedRealtime()
                        val pausedChanged = lastReportedPaused != isPaused
                        if (pausedChanged || nowMs - lastReportAtMs >= 20_000L) {
                            lastReportAtMs = nowMs
                            lastReportedPaused = isPaused
                            val url = currentPlaybackUrl
                            val posSecs = positionMs / 1000.0
                            val pausedNow = isPaused
                            // Child launch so a slow report can't stall the poll.
                            launch {
                                if (!onReportCatchupPosition(url, posSecs, pausedNow)) {
                                    reportUnsupported = true
                                }
                            }
                        }
                    }
                    continue
                }
                positionMs = player.contentPosition.coerceAtLeast(0L)
                durationMs = if (dvrActive) {
                    // Live HLS window: contentDuration is C.TIME_UNSET. Derive
                    // an effective right edge from the seekable window length,
                    // floored at positionMs (iOS PlayerView.timelineEndMs).
                    val tl = player.currentTimeline
                    val winLen = if (!tl.isEmpty) {
                        tl.getWindow(player.currentMediaItemIndex, window).durationMs
                    } else {
                        androidx.media3.common.C.TIME_UNSET
                    }
                    maxOf(if (winLen > 0L) winLen else 0L, positionMs)
                } else {
                    player.contentDuration.coerceAtLeast(0L)
                }
                isPaused = !player.playWhenReady
            }
        }

        // Skip Intro, for the media server's copies. On TV it shows with the controls hidden.
        if (!inPip && !(isTvForm && chromeVisible)) {
            introEnd?.let { end -> SkipIntroButton(onSkip = { seekPlayer(end) }) }
        }

        serverQuality.note?.takeIf { !inPip }?.let { QualityNote(it) }

        // Tap-to-toggle chrome layer. On TV it doubles as the D-pad focus
        // anchor so the root onPreviewKeyEvent above sees every remote press.
        Box(
            modifier = Modifier
                .fillMaxSize()
                .focusRequester(playbackFocus)
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                ) { chromeVisible = !chromeVisible }
                // Pinch to switch Fit <-> Fill on touch devices, plus the phone
                // top-strip swipe-down to the mini (PhoneVodMini.kt). Same
                // modifier chain as the tap handler: a sibling overlay Box would
                // win hit testing and swallow every tap.
                .vodTapLayerGestures(settingsVm, enabled = !isTvForm && !inPip),
        )

        // TV: park D-pad focus on the playback surface (mount + every chrome
        // toggle) so key events keep routing through the transport handler.
        if (isTvForm) {
            LaunchedEffect(chromeVisible, exoPlayer) {
                delay(100)
                runCatching { playbackFocus.requestFocus() }
            }
            // Drive the default transport zone off chrome visibility (Archie
            // spec default focus). When chrome SHOWS (initial 4s auto-reveal or
            // a tap toggle false->true), land focus on Play/Pause if no zone is
            // active yet, so the first OK reveals nothing-new and OK lands on a
            // highlighted Play/Pause instead of blindly toggling play/pause.
            // When chrome HIDES, clear the zone so the next reveal re-defaults.
            // An in-flight LEFT/RIGHT/UP transition (already a non-None zone) is
            // left untouched.
            LaunchedEffect(chromeVisible) {
                tvFocusZone = if (!chromeVisible) {
                    TvVodFocusZone.None
                } else if (tvFocusZone == TvVodFocusZone.None) {
                    TvVodFocusZone.PlayPause
                } else {
                    tvFocusZone
                }
            }
        }

        // Debounced scrub commit: seek 650ms after the last LEFT/RIGHT step
        // (iOS scheduleScrubCommit parity). Each step restarts this effect;
        // an OK press commits early by nulling scrubTargetMs itself.
        LaunchedEffect(scrubTargetMs) {
            val target = scrubTargetMs ?: return@LaunchedEffect
            delay(650L)
            seekPlayer(target)
            scrubTargetMs = null
            scrubAccelCount = 0
            scrubLastDirection = 0
        }

        // Half folded: the controls fill the bottom-half panel and stay up
        // (no Guide on VOD, DVR, or catch-up). HalfFoldPlayer.kt.
        HalfFoldVodChrome(isTvForm) { halfFoldForce ->
        AnimatedVisibility(
            visible = (chromeVisible || halfFoldForce) && !inPip,
            enter = fadeIn(),
            exit = fadeOut(),
        ) {
            Box(modifier = Modifier.fillMaxSize()) {
                // Top scrim so the title + X button stay legible against bright frames.
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(140.dp)
                        .background(Color.Black.copy(alpha = 0.55f))
                        .align(Alignment.TopCenter),
                )

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .align(Alignment.TopCenter)
                        .windowInsetsPadding(WindowInsets.statusBars.union(WindowInsets.displayCutout))
                        .padding(horizontal = 12.dp, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    // GH #32 (djkotik): the Close "X" and the Fullscreen toggle
                    // below are phone affordances -- on Android TV the X is not
                    // reachable by the D-pad and Fullscreen is meaningless (TV is
                    // always landscape). Match the tvOS player, which compiles both
                    // out (#if !os(tvOS) / #if os(iOS)) and exits via the remote
                    // Back/Menu button; here VOD Back falls through onPreviewKeyEvent
                    // to pop the nav back stack. TV keeps only the title + the
                    // bottom transport row.
                    if (!isTvForm) {
                        Box(
                            modifier = Modifier
                                .size(44.dp)
                                .clip(CircleShape)
                                .background(Color.Black.copy(alpha = 0.55f)),
                            contentAlignment = Alignment.Center,
                        ) {
                            IconButton(onClick = onClose) {
                                Icon(
                                    imageVector = Icons.Filled.Close,
                                    contentDescription = "Close",
                                    tint = Color.White,
                                )
                            }
                        }
                        Spacer(Modifier.width(12.dp))
                    }
                    Text(
                        text = title,
                        style = MaterialTheme.typography.titleMedium,
                        color = Color.White,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.weight(1f),
                    )
                    if (!isTvForm) {
                        Spacer(Modifier.width(8.dp))
                        Box(
                            modifier = Modifier
                                .size(44.dp)
                                .clip(CircleShape)
                                .background(Color.Black.copy(alpha = 0.55f)),
                            contentAlignment = Alignment.Center,
                        ) {
                            IconButton(onClick = {
                                forcedLandscape = !forcedLandscape
                                context.findActivity()?.requestedOrientation = if (forcedLandscape) {
                                    android.content.pm.ActivityInfo.SCREEN_ORIENTATION_USER_LANDSCAPE
                                } else {
                                    // Auto-Rotate aware release (App Behaviors).
                                    com.aeriotv.android.core.preferences.AutoRotateState.restingOrientation
                                }
                            }) {
                                Icon(
                                    imageVector = if (forcedLandscape) {
                                        Icons.Filled.FullscreenExit
                                    } else {
                                        Icons.Filled.Fullscreen
                                    },
                                    contentDescription = if (forcedLandscape) "Exit fullscreen" else "Fullscreen",
                                    tint = Color.White,
                                )
                            }
                        }
                    }
                    // PiP is a phone/tablet affordance; the TV player has no PiP
                    // button (tvOS parity), and the top-bar cluster is hidden on TV.
                    if (!isTvForm && pipAvailable) {
                        Spacer(Modifier.width(8.dp))
                        Box(
                            modifier = Modifier
                                .size(44.dp)
                                .clip(CircleShape)
                                .background(Color.Black.copy(alpha = 0.55f)),
                            contentAlignment = Alignment.Center,
                        ) {
                            IconButton(onClick = { context.findActivity()?.enterPip16x9() }) {
                                Icon(
                                    imageVector = Icons.Filled.PictureInPicture,
                                    contentDescription = "Picture in picture",
                                    tint = Color.White,
                                )
                            }
                        }
                    }
                }

                // Bottom chrome: scrubber + position/duration + play/pause + skip.
                // Mirrors iOS PlayerView scrubberBar + transport control row.
                // While a D-pad scrub is pending, the bar previews the target
                // position so the user sees the jump before the seek commits.
                BottomChrome(
                    positionMs = scrubTargetMs ?: positionMs,
                    livePositionMs = positionMs,
                    isTvForm = isTvForm,
                    tvFocusZone = tvFocusZone,
                    durationMs = durationMs,
                    isPaused = isPaused,
                    isDragging = isDragging,
                    dragFraction = dragFraction,
                    onDragStart = { isDragging = true },
                    onDragChanged = { dragFraction = it },
                    onDragEnd = { fraction ->
                        val target = (fraction * durationMs).toLong()
                        seekPlayer(target)
                        isDragging = false
                    },
                    onTogglePlay = {
                        val player = exoPlayer ?: return@BottomChrome
                        val nowPaused = !player.playWhenReady
                        player.playWhenReady = nowPaused  // toggling: paused -> resume
                        isPaused = !nowPaused
                    },
                    onSkipBack = {
                        seekPlayer(max(0L, positionMs - SkipIntervals.backMs))
                    },
                    onSkipForward = {
                        val maxPos = if (durationMs > 0) {
                            if (dvrActive) (durationMs - DVR_WRITTEN_END_GUARD_MS).coerceAtLeast(0L) else durationMs
                        } else {
                            Long.MAX_VALUE
                        }
                        seekPlayer(min(maxPos, positionMs + SkipIntervals.forwardMs))
                    },
                    isDvr = dvrActive,
                    onSeekToLive = {
                        val p = exoPlayer ?: return@BottomChrome
                        p.seekToDefaultPosition()
                        positionMs = durationMs
                    },
                    onOptions = {
                        showOptionsSheet = true
                        lastInteractionAt = android.os.SystemClock.uptimeMillis()
                    },
                    onMultiview = onMultiview,
                    // Generated from the VOD player's OWN key model (it runs a
                    // focus-zone transport and deliberately ignores the remote
                    // map), so the pairs follow the zone the user is in.
                    formatBadge = vodFormatBadge,
                    hintPairs = if (isTvForm && showRemoteHints) {
                        com.aeriotv.android.core.remote.RemoteControlHints
                            .vodPlayerStripHints(
                                scrubberZone = tvFocusZone == TvVodFocusZone.Scrubber,
                                isPaused = isPaused,
                            )
                    } else {
                        emptyList()
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .align(Alignment.BottomCenter),
                )
            }
        }
        }

        // Audio-only notice. Playback is healthy, so this is deliberately not
        // the error card: no Retry, no auto-reconnect, nothing to retry into.
        // Where another copy exists the way out is a version switch, which on
        // TV runs through the Options zone (the player swallows D-pad keys for
        // its own transport model, so a focusable button here would never see
        // an OK press); on touch the card itself opens the picker.
        val canSwitchVersion = versionOptions.size > 1
        if (videoUnsupported && playbackErrorMessage == null) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(32.dp)
                    .then(
                        if (canSwitchVersion && !isTvForm) {
                            Modifier.clickable { showVersionSheet = true }
                        } else Modifier
                    ),
                verticalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterVertically),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Icon(
                    imageVector = Icons.Filled.Warning,
                    contentDescription = null,
                    tint = Color(0xFFFF9800),
                    modifier = Modifier.size(44.dp),
                )
                Text(
                    text = "Video Not Supported",
                    style = MaterialTheme.typography.headlineSmall,
                    color = Color.White,
                )
                Text(
                    text = "This device cannot decode this copy's video format, " +
                        "so only the audio is playing.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = Color.White.copy(alpha = 0.85f),
                    textAlign = TextAlign.Center,
                )
                if (canSwitchVersion) {
                    Text(
                        text = if (isTvForm) {
                            "Open Options in the player controls, then Switch Version, " +
                                "to try another copy of this title."
                        } else {
                            "Tap here to try another copy of this title."
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = Color.White.copy(alpha = 0.7f),
                        textAlign = TextAlign.Center,
                    )
                }
            }
        }

        // Recording Ending prompt (iOS parity 2026-08-28): when the
        // viewer is at the live edge and the scheduled end is within
        // 20s, offer Continue on Live TV / Back to DVR / Keep Watching.
        // Viewers behind the edge are never interrupted (the finalize
        // migration serves them silently), and ignoring the prompt is
        // safe - the migration dismisses it.
        LaunchedEffect(exoPlayer, dvrActive, recEndMillis) {
            if (!dvrActive || recEndMillis <= 0L) return@LaunchedEffect
            val player = exoPlayer ?: return@LaunchedEffect
            while (dvrActive) {
                delay(2_000L)
                if (dvrEndPromptVisible || dvrEndPromptDismissed) continue
                if (System.currentTimeMillis() < recEndMillis - 20_000L) continue
                val dur = player.contentDuration
                val pos = player.currentPosition
                if (dur > 0L && dur - pos < 30_000L) {
                    Log.i(TAG, "DVR scheduled end imminent (edge viewer); raising prompt")
                    dvrEndPromptVisible = true
                }
            }
        }
        if (dvrEndPromptVisible) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color.Black.copy(alpha = 0.72f))
                    .padding(32.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterVertically),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(
                    text = "Recording Ending",
                    style = MaterialTheme.typography.headlineSmall,
                    color = Color.White,
                )
                Text(
                    text = "This recording is about to reach its scheduled end.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = Color.White.copy(alpha = 0.85f),
                    textAlign = TextAlign.Center,
                )
                val endPromptFocus = remember { FocusRequester() }
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    if (onContinueOnLive != null) {
                        Button(
                            onClick = {
                                dvrEndPromptDismissed = true
                                dvrEndPromptVisible = false
                                onContinueOnLive()
                            },
                            modifier = Modifier.focusRequester(endPromptFocus),
                        ) {
                            Text("Continue on Live TV")
                        }
                    }
                    Button(onClick = {
                        dvrEndPromptDismissed = true
                        dvrEndPromptVisible = false
                        onClose()
                    }) {
                        Text("Back to DVR")
                    }
                    Button(onClick = {
                        dvrEndPromptDismissed = true
                        dvrEndPromptVisible = false
                    }) {
                        Text("Keep Watching")
                    }
                }
                if (isTvForm) {
                    LaunchedEffect(Unit) {
                        repeat(5) {
                            if (runCatching { endPromptFocus.requestFocus() }.isSuccess) {
                                return@LaunchedEffect
                            }
                            kotlinx.coroutines.delay(50)
                        }
                    }
                }
            }
        }

        // Apple #93 parity: status while a not-finalized /file/ falls back
        // to the in-progress HLS (same wording as Apple).
        dvrStatusText?.let { msg ->
            androidx.compose.material3.Text(
                text = msg,
                color = androidx.compose.ui.graphics.Color.White,
                modifier = Modifier
                    .align(androidx.compose.ui.Alignment.Center)
                    .background(
                        androidx.compose.ui.graphics.Color.Black.copy(alpha = 0.6f),
                        androidx.compose.foundation.shape.RoundedCornerShape(12.dp),
                    )
                    .padding(horizontal = 16.dp, vertical = 8.dp),
            )
        }

        // Task #150 (iOS parity): playback-error card. Shows the real error,
        // auto-retries on an escalating 5s->30s delay, and offers manual
        // Retry / Close. STATE_READY in the listener clears it the moment a
        // retry reaches steady playback.
        playbackErrorMessage?.let { errMsg ->
            // Catch-up with a held API key (phones and tablets): the live
            // player's notice and Retry, no countdown (Apple stops at once).
            val keyNotice = VodStreamRefusal.catchupKeyNotice(isCatchup, isTvForm, httpHeaders)
            LaunchedEffect(errorRetrySerial) {
                errorReconnecting = false
                // Stream limit, or the rate-limit budget is spent: no auto retry.
                if (VodStreamRefusal.noAutoRetry || keyNotice) {
                    errorRetryCountdown = 0
                    return@LaunchedEffect
                }
                // Rate-limited: count the server's pause down, then ONE retry.
                val rateWait = VodStreamRefusal.countdownSeconds()
                // 5s, 10s, 20s, then 30s forever.
                var remaining = rateWait?.toInt() ?: minOf(30, 5 shl minOf(errorRetrySerial, 3))
                while (remaining > 0) {
                    if (VodStreamRefusal.catchupKeyNotice(isCatchup, isTvForm, httpHeaders)) {
                        errorRetryCountdown = 0
                        return@LaunchedEffect
                    }
                    errorRetryCountdown = remaining
                    if (rateWait != null) playbackErrorMessage = VodStreamRefusal.countdownText(remaining.toLong())
                    delay(1_000L)
                    remaining -= 1
                }
                errorRetryCountdown = 0
                errorReconnecting = true
                if (rateWait != null) VodStreamRefusal.noteRetry()
                errorRetrySerial += 1
                doErrorRetry()
            }
            if (keyNotice) ConnectionLimitCard(
                notice = com.aeriotv.android.core.playback.DispatcharrConnectionLimit.KEY_REJECTED,
                isTv = false,
                onRetry = {
                    VodStreamRefusal.manualRetry()
                    errorRetrySerial += 1
                    doErrorRetry()
                },
            ) else Column(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color.Black.copy(alpha = 0.85f))
                    .padding(32.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterVertically),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Icon(
                    imageVector = Icons.Filled.Warning,
                    contentDescription = null,
                    tint = Color(0xFFFF9800),
                    modifier = Modifier.size(44.dp),
                )
                Text(
                    text = "Playback Problem",
                    style = MaterialTheme.typography.headlineSmall,
                    color = Color.White,
                )
                Text(
                    text = errMsg,
                    style = MaterialTheme.typography.bodySmall,
                    color = Color.White.copy(alpha = 0.85f),
                    textAlign = TextAlign.Center,
                )
                Text(
                    text = when {
                        errorReconnecting -> "Reconnecting…"
                        // The rate-limit line above already counts down.
                        VodStreamRefusal.countdownSeconds() != null -> " "
                        errorRetryCountdown > 0 -> "Retrying in ${errorRetryCountdown}s"
                        else -> " "
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    color = Color.White.copy(alpha = 0.72f),
                )
                // TV: nothing else on this overlay is focusable, so without an
                // explicit request the remote can never reach these buttons --
                // they render, look active, and simply do not respond. Logan hit
                // exactly that on the Android TV emulator (2026-08-10): "I can't
                // navigate to Retry Now or Close". Focusing Retry when the card
                // appears puts both in the focus order (Close is one step right).
                //
                // The live-TV card (PlayerScreen) solves the same problem the
                // other way, by hiding its button on TV and pointing at the
                // transport controls. Here there ARE no controls behind the
                // overlay to point at, so the buttons have to be reachable.
                val errorRetryFocus = remember { FocusRequester() }
                if (isTvForm) {
                    LaunchedEffect(errMsg, errorReconnecting) {
                        // runCatching: requesting focus on a node that is not
                        // yet attached throws, and a transient failure here
                        // must not take down the error overlay itself. Retry
                        // across a few frames rather than giving up on the
                        // first throw - a single swallowed attempt left the
                        // buttons unreachable (the original bug) whenever the
                        // node attached a frame late, and nothing re-ran until
                        // errMsg changed.
                        repeat(5) {
                            if (runCatching { errorRetryFocus.requestFocus() }.isSuccess) {
                                return@LaunchedEffect
                            }
                            kotlinx.coroutines.delay(50)
                        }
                    }
                }
                // TV focus ring, as on the pre-play card (VodPrePlayFailure):
                // a white ring on the focused filled button. One call per
                // button: the ring remembers its own focus state.
                @Composable
                fun errorTvRing(): Modifier = if (isTvForm) {
                    Modifier.dpadFocusRing(androidx.compose.foundation.shape.RoundedCornerShape(50), onFilled = true)
                } else {
                    Modifier
                }
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Button(
                        onClick = {
                            VodStreamRefusal.manualRetry()
                            errorReconnecting = true
                            errorRetrySerial += 1
                            doErrorRetry()
                        },
                        modifier = Modifier.focusRequester(errorRetryFocus).then(errorTvRing()),
                    ) {
                        Text("Retry Now")
                    }
                    Button(onClick = onClose, modifier = errorTvRing()) {
                        Text("Close")
                    }
                }
            }
        }

        // ── Options sheets ───────────────────────────────────────────────
        // FormFactorModal-based (bottom sheet on touch, centered dialog on
        // TV); the dialog window owns D-pad input while open, so the root
        // key handler above never fights the rows.
        if (showOptionsSheet) {
            com.aeriotv.android.ui.FormFactorModal(onDismiss = { showOptionsSheet = false }) {
                Column(modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp)) {
                    Text(
                        text = "Options",
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onBackground,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Spacer(Modifier.height(8.dp))
                    if (versionOptions.size > 1) {
                        PlayerOptionRow("Switch Version") {
                            showOptionsSheet = false
                            showVersionSheet = true
                        }
                    }
                    PlayerOptionRow("Audio Track") {
                        showOptionsSheet = false
                        showAudioSheet = true
                    }
                    PlayerOptionRow("Subtitles") {
                        showOptionsSheet = false
                        showSubtitlesSheet = true
                    }
                    PlayerOptionRow("Playback Speed") {
                        showOptionsSheet = false
                        showSpeedSheet = true
                    }
                    // Server titles only: the server can convert them to a lower quality.
                    if (serverQuality.available) {
                        PlayerOptionRow("Quality") {
                            showOptionsSheet = false
                            showQualitySheet = true
                        }
                    }
                    // Fit / Fill, cycled in place (all state in VideoScale.kt:
                    // this composable is at the JVM verifier register limit).
                    VideoScaleOptionRow(settingsVm)
                    Spacer(Modifier.height(12.dp))
                }
            }
        }
        if (showVersionSheet) {
            VodVersionPickerSheet(
                options = versionOptions,
                selected = selectedVersion,
                onSelect = { option ->
                    showVersionSheet = false
                    // Re-selecting the active version (or Auto while on Auto)
                    // would just re-tune the same copy; skip the churn.
                    if (option?.relationId != selectedVersion?.relationId) {
                        switchVersion(option)
                    }
                },
                onDismiss = { showVersionSheet = false },
            )
        }
        if (showAudioSheet) {
            exoPlayer?.let { p ->
                AudioTracksSheet(
                    tracks = remember { p.readAudioTracks() },
                    currentTrackId = p.readCurrentAid(),
                    onSelect = { id ->
                        p.selectAudioTrack(id)
                        showAudioSheet = false
                    },
                    onDismiss = { showAudioSheet = false },
                )
            }
        }
        if (showSubtitlesSheet) {
            exoPlayer?.let { p ->
                SubtitlesSheet(
                    tracks = remember { p.readSubtitleTracks() },
                    currentTrackId = p.readCurrentSid(),
                    onSelect = { id ->
                        p.selectSubtitleTrack(id)
                        showSubtitlesSheet = false
                    },
                    onDismiss = { showSubtitlesSheet = false },
                )
            }
        }
        if (showQualitySheet) ServerQualitySheet(serverQuality) { showQualitySheet = false }
        // Sheet body lives in VodPlaybackSpeed.kt (register limit, see above).
        if (showSpeedSheet) {
            VodPlaybackSpeedSheetHost(exoPlayer) { showSpeedSheet = false }
        }
    }

    // Auto-hide. The extra keys are inert on phone (lastInteractionAt stays
    // 0, scrubTargetMs stays null, tvHoldChrome stays false) so phone timing
    // is unchanged. On TV: every handled remote press re-arms the timer, a
    // pending scrub pins the chrome, and pause holds the chrome up until
    // resume (iOS scheduleControlsHide fires only while playing).
    val tvHoldChrome = isTvForm && isPaused
    // One hide job at a time: the keys cancel the running countdown and start
    // a fresh AUTO_HIDE_MS one, so a stale job from an earlier reveal can
    // never fire early. It does not start until the chrome is actually
    // visible, and it stands down while a sheet is open, while the scrubber
    // holds a pending target, and while a drag or a pause holds the chrome.
    val vodInteractionLocked = showOptionsSheet || showVersionSheet ||
        showAudioSheet || showSubtitlesSheet || showSpeedSheet || showQualitySheet
    LaunchedEffect(
        chromeVisible, isDragging, lastInteractionAt, scrubTargetMs, tvHoldChrome,
        vodInteractionLocked,
    ) {
        if (chromeVisible && !isDragging && scrubTargetMs == null && !tvHoldChrome &&
            !vodInteractionLocked
        ) {
            delay(AUTO_HIDE_MS)
            if (!isDragging) chromeVisible = false
        }
    }

    DisposableEffect(Unit) {
        onDispose { VodStreamRefusal.reset() /* AndroidView.onRelease handles native cleanup. */ }
    }
}

/** The player chrome's bottom band (Logan 2026-09-11: darkened from 55 to 75
 *  percent so the 9sp hint strip stays readable over bright video). One
 *  constant, shared with the live player chrome. */
internal val PLAYER_CHROME_BAND = Color.Black.copy(alpha = 0.88f)

@Composable
private fun BottomChrome(
    positionMs: Long,
    livePositionMs: Long,   // un-previewed playback position, for the delta
    isTvForm: Boolean,
    tvFocusZone: TvVodFocusZone = TvVodFocusZone.None,
    durationMs: Long,
    isPaused: Boolean,
    isDragging: Boolean,
    dragFraction: Float,
    onDragStart: () -> Unit,
    onDragChanged: (Float) -> Unit,
    onDragEnd: (Float) -> Unit,
    onTogglePlay: () -> Unit,
    onSkipBack: () -> Unit,
    onSkipForward: () -> Unit,
    isDvr: Boolean = false,
    onSeekToLive: () -> Unit = {},
    onOptions: () -> Unit = {},
    onMultiview: (() -> Unit)? = null,
    /** "1080p · 59.94 fps" for the band's right end; null hides it. TV only. */
    formatBadge: String? = null,
    /** Remote hint strip pairs (TV only; empty = nothing drawn). Rendered as
     *  the LAST row of this block, under the time row, as extra height so no
     *  control moves. */
    hintPairs: List<com.aeriotv.android.core.remote.RemoteHint> = emptyList(),
    modifier: Modifier = Modifier,
) {
    var thumbCenterPx by remember { mutableFloatStateOf(0f) }
    var trackWidthPx by remember { mutableFloatStateOf(1f) }
    // The preview/target position the bubble reflects: the dragged spot
    // while a finger is down, else the D-pad scrub target, else live.
    val targetMs = when {
        isDragging -> (dragFraction * durationMs).toLong()
        else -> positionMs            // already = scrubTargetMs ?: live from caller
    }
    val showBubble = isDragging || (positionMs != livePositionMs)
    val delta = targetMs - livePositionMs

    Box(
        modifier = modifier
            .background(PLAYER_CHROME_BAND)
            .navigationBarsPadding()
            .padding(horizontal = 16.dp, vertical = 12.dp),
    ) {
        Column {
            ScrubberBar(
                positionMs = positionMs,
                durationMs = durationMs,
                isDragging = isDragging,
                dragFraction = dragFraction,
                tvScrubberFocused = isTvForm && tvFocusZone == TvVodFocusZone.Scrubber,
                onDragStart = onDragStart,
                onDragChanged = onDragChanged,
                onDragEnd = onDragEnd,
                onThumbGeometry = { c, w -> thumbCenterPx = c; trackWidthPx = w },
            )
            Spacer(Modifier.height(6.dp))
            val displayMs = if (isDragging) (dragFraction * durationMs).toLong() else positionMs
            // Equal-weight side SLOTS with the transport at its natural width
            // in between. One weighted spacer either side looked centred but
            // was not: the right group (duration plus the Options button) is
            // wider than the elapsed time on the left, and splitting the
            // leftover space equally then pushed the transport left of screen
            // centre by half that difference. Slots pin the middle whatever
            // the sides hold, and each side stays inside its own half.
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
            Box(
                modifier = Modifier.weight(1f),
                contentAlignment = Alignment.CenterStart,
            ) {
                Text(
                    text = formatTime(displayMs),
                    style = MaterialTheme.typography.labelMedium,
                    color = Color.White,
                )
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
            // Skip Intervals setting, read live so a change re-renders.
            val backSeconds = rememberSkipBackSeconds()
            val forwardSeconds = rememberSkipForwardSeconds()
            TransportIconButton(
                icon = SkipIntervals.backIcon(backSeconds),
                contentDescription = SkipIntervals.backLabel(backSeconds),
                onClick = onSkipBack,
                focused = isTvForm && tvFocusZone == TvVodFocusZone.Rewind,
                isTvForm = isTvForm,
            )
            Spacer(Modifier.width(8.dp))
            val ppFocused = isTvForm && tvFocusZone == TvVodFocusZone.PlayPause
            // TV keeps the tvOS 30 dp control size (phone keeps its 52 dp
            // touch target); the glyph scales with it.
            Box(
                modifier = Modifier
                    .tvFocusScale(ppFocused)
                    .size(if (isTvForm) 36.dp else 52.dp)
                    .clip(CircleShape)
                    .background(if (ppFocused) Color.White else Color.White.copy(alpha = 0.18f))
                    .pointerInput(Unit) {
                        detectTapGestures(onTap = { onTogglePlay() })
                    },
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = if (isPaused) Icons.Filled.PlayArrow else Icons.Filled.Pause,
                    contentDescription = if (isPaused) "Play" else "Pause",
                    tint = if (ppFocused) Color.Black else Color.White,
                    modifier = Modifier.size(if (isTvForm) 18.dp else 34.dp),
                )
            }
            Spacer(Modifier.width(8.dp))
            TransportIconButton(
                icon = SkipIntervals.forwardIcon(forwardSeconds),
                contentDescription = SkipIntervals.forwardLabel(forwardSeconds),
                onClick = onSkipForward,
                focused = isTvForm && tvFocusZone == TvVodFocusZone.Forward,
                isTvForm = isTvForm,
            )
            }
            Row(
                modifier = Modifier.weight(1f),
                horizontalArrangement = Arrangement.End,
                verticalAlignment = Alignment.CenterVertically,
            ) {
            if (isDvr) {
                // LIVE pill (iOS PlayerView): filled red within 15s of the
                // live edge, hollow/gray when scrubbed back. Tapping it
                // jumps to the live edge.
                val atLive = durationMs > 0L && displayMs >= durationMs - 15_000L
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                    modifier = Modifier
                        .clip(RoundedCornerShape(50))
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                            onClick = onSeekToLive,
                        )
                        .padding(horizontal = 4.dp, vertical = 2.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .size(8.dp)
                            .clip(CircleShape)
                            .background(
                                if (atLive) Color(0xFFFF3B30)
                                else Color.White.copy(alpha = 0.4f),
                            ),
                    )
                    Text(
                        text = "LIVE",
                        style = MaterialTheme.typography.labelMedium,
                        color = if (atLive) Color.White else Color.White.copy(alpha = 0.55f),
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            } else {
                Text(
                    text = formatTime(durationMs),
                    style = MaterialTheme.typography.labelMedium,
                    color = Color.White,
                )
            }
            // Options entry point (rightmost): Switch Version / Audio Track /
            // Subtitles sheet. Same white-fill focus visual as the skip
            // buttons under the TV zone model.
            if (onMultiview != null) {
                Spacer(Modifier.width(8.dp))
                TransportIconButton(
                    icon = Icons.Outlined.GridView,
                    contentDescription = "Multiview",
                    onClick = onMultiview,
                    focused = isTvForm && tvFocusZone == TvVodFocusZone.Multiview,
                    isTvForm = isTvForm,
                )
            }
            Spacer(Modifier.width(8.dp))
            TransportIconButton(
                icon = Icons.Outlined.Tune,
                contentDescription = "Player options",
                onClick = onOptions,
                focused = isTvForm && tvFocusZone == TvVodFocusZone.Options,
                isTvForm = isTvForm,
            )
            // Resolution / frame rate readout, LAST in this right-hand group so
            // its right edge lines up with the scrubber track's (both end at
            // this block's own 16 dp inset). Plain Text: never focusable.
            if (formatBadge != null && isTvForm) {
                Spacer(Modifier.width(10.dp))
                StableFormatBadge(text = formatBadge)
            }
            }
            }
            // Remote hint strip: last row of the control block, 8dp under the
            // time row, centered. Plain Text, so it never takes focus, and it
            // adds height rather than displacing anything above it. Inside the
            // chrome's AnimatedVisibility, so it fades with the controls.
            if (hintPairs.isNotEmpty()) {
                Spacer(Modifier.height(8.dp))
                com.aeriotv.android.ui.tv.TvRemoteHintStrip(
                    hints = hintPairs,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
        // Floating scrub-readout bubble (iOS PlayerView.scrubReadout parity,
        // commit b7b7f6387). Overlay so it never shifts the timeline; it sits
        // above the thumb and fades/scales in only while the playhead moves.
        ScrubReadoutBubble(
            visible = showBubble,
            targetMs = targetMs,
            deltaMs = delta,
            thumbCenterPx = thumbCenterPx,
            trackWidthPx = trackWidthPx,
            isTvForm = isTvForm,
        )
    }
}

@Composable
private fun TransportIconButton(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    contentDescription: String,
    onClick: () -> Unit,
    focused: Boolean,
    isTvForm: Boolean,
) {
    // Touch (phone): a Material IconButton so the skip controls keep the 48dp
    // minimum touch target, the Material ripple, and the Role.Button semantics
    // they had before the IconButton -> TransportIconButton swap.
    if (!isTvForm) {
        IconButton(onClick = onClick) {
            Icon(
                imageVector = icon,
                contentDescription = contentDescription,
                tint = Color.White,
                modifier = Modifier.size(28.dp),
            )
        }
        return
    }
    // TV: white-fill + grow focus visual matching PlayerPill so the targeted
    // skip button reads as selected under the app-owned D-pad zone model (focus
    // is driven by the root key handler, not Compose traversal, so this is
    // purely a visual treatment).
    // tvOS player button metrics, halved: a 60 pt control is a 30 dp circle
    // with a 14 dp glyph, the same sizing the media page hero pills use
    // (TvMediaPage.TvHeroButtonView). Was 44 dp with a 28 dp glyph, about
    // 1.6x tvOS on the Streamer (Logan 2026-09-11).
    Box(
        modifier = Modifier
            .tvFocusScale(focused)
            .size(30.dp)
            .clip(CircleShape)
            .background(if (focused) Color.White else Color.Transparent)
            .pointerInput(Unit) { detectTapGestures(onTap = { onClick() }) },
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = contentDescription,
            tint = if (focused) Color.Black else Color.White,
            modifier = Modifier.size(14.dp),
        )
    }
}

/** One action row of the player Options sheet. Plain clickable (focusable on
 *  TV by default inside the dialog window) - no radio, these rows only open
 *  the dedicated picker sheets. */
@Composable
private fun PlayerOptionRow(label: String, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onBackground,
        )
    }
}

@Composable
private fun ScrubReadoutBubble(
    visible: Boolean,
    targetMs: Long,
    deltaMs: Long,
    thumbCenterPx: Float,
    trackWidthPx: Float,
    isTvForm: Boolean,
) {
    val density = LocalDensity.current
    // Approx bubble half-width so it clamps inside the track instead of
    // clipping at the edges. Two lines of short monospace text ~ 56dp wide.
    val halfWidthPx = with(density) { 40.dp.toPx() }
    val clampedCenter = thumbCenterPx.coerceIn(
        halfWidthPx,
        (trackWidthPx - halfWidthPx).coerceAtLeast(halfWidthPx),
    )
    val bubbleXDp = with(density) { (clampedCenter - halfWidthPx).toDp() }
    // Sits above the track. TV chrome is larger so it lifts higher.
    val liftDp = if (isTvForm) (-78).dp else (-52).dp

    Box(
        modifier = Modifier
            .padding(start = bubbleXDp.coerceAtLeast(0.dp))
            .offset(y = liftDp),
    ) {
        AnimatedVisibility(
            visible = visible,
            enter = fadeIn() + scaleIn(initialScale = 0.9f),
            exit = fadeOut() + scaleOut(targetScale = 0.9f),
        ) {
            Column(
                modifier = Modifier
                    .clip(RoundedCornerShape(12.dp))
                    .background(Color.Black.copy(alpha = 0.6f))
                    .border(
                        width = 1.dp,
                        color = Color.White.copy(alpha = 0.15f),
                        shape = RoundedCornerShape(12.dp),
                    )
                    .padding(
                        horizontal = if (isTvForm) 22.dp else 14.dp,
                        vertical = if (isTvForm) 12.dp else 8.dp,
                    ),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(
                    text = formatTime(targetMs.coerceAtLeast(0L)),
                    color = Color.White,
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.Bold,
                    style = if (isTvForm) MaterialTheme.typography.headlineSmall
                            else MaterialTheme.typography.titleMedium,
                )
                if (deltaMs != 0L) {
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = signedDelta(deltaMs),
                        color = if (deltaMs < 0L) Color(0xFFFF9800) else Color(0xFF4CAF50),
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.SemiBold,
                        style = if (isTvForm) MaterialTheme.typography.labelLarge
                                else MaterialTheme.typography.labelSmall,
                    )
                }
            }
        }
    }
}

/** "+2:30" / "-0:45": signed offset of the scrub target from the live
 * position. iOS PlayerView.signedDelta parity (commit b7b7f6387). */
private fun signedDelta(ms: Long): String {
    val sign = if (ms < 0L) "-" else "+"
    return sign + formatTime(abs(ms))
}

@Composable
private fun ScrubberBar(
    positionMs: Long,
    durationMs: Long,
    isDragging: Boolean,
    dragFraction: Float,
    tvScrubberFocused: Boolean = false,
    onDragStart: () -> Unit,
    onDragChanged: (Float) -> Unit,
    onDragEnd: (Float) -> Unit,
    onThumbGeometry: (thumbCenterPx: Float, trackWidthPx: Float) -> Unit = { _, _ -> },
) {
    val density = LocalDensity.current
    var widthPx by remember { mutableFloatStateOf(1f) }
    val durationFloat = max(1L, durationMs).toFloat()
    val raw = if (isDragging) dragFraction else positionMs.toFloat() / durationFloat
    val filledFraction = raw.coerceIn(0f, 1f)
    val active = isDragging || tvScrubberFocused
    val trackHeight = if (active) 6.dp else 3.dp
    val thumbSize = if (active) 18.dp else 12.dp

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(28.dp)
            // Measure the track eagerly. The thumb's x = widthPx * fraction,
            // and widthPx used to be set only inside the pointerInput blocks,
            // which never ran while durationMs was 0 and could read size
            // before layout, leaving the thumb pinned to the left edge while
            // the fraction-based fill advanced correctly (user-visible in
            // catch-up playback, task #136).
            .onSizeChanged { widthPx = it.width.toFloat() },
        contentAlignment = Alignment.CenterStart,
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(trackHeight)
                .clip(RoundedCornerShape(50))
                .background(Color.White.copy(alpha = 0.25f)),
        )
        Box(
            modifier = Modifier
                .fillMaxWidth(fraction = filledFraction)
                .height(trackHeight)
                .clip(RoundedCornerShape(50))
                .background(MaterialTheme.colorScheme.primary),
        )
        val thumbHalf = with(density) { (thumbSize / 2).toPx() }
        val thumbCenterPx = widthPx * filledFraction
        val thumbXPx = thumbCenterPx - thumbHalf
        val thumbX = with(density) { thumbXPx.toDp() }
        // Report the thumb center + active-track width so the floating
        // scrub-readout bubble (owned by BottomChrome) can sit above it.
        // widthPx starts at 1f and is set on first gesture; emit only once
        // it has been measured so the bubble doesn't snap from x=0.
        androidx.compose.runtime.LaunchedEffect(thumbCenterPx, widthPx) {
            if (widthPx > 1f) onThumbGeometry(thumbCenterPx, widthPx)
        }
        Box(
            modifier = Modifier
                .padding(start = thumbX.coerceAtLeast(0.dp))
                .size(thumbSize)
                .clip(CircleShape)
                .background(Color.White),
        )
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(28.dp)
                .pointerInput(durationMs) {
                    if (durationMs <= 0L) return@pointerInput
                    widthPx = size.width.toFloat()
                    // Track the fraction INSIDE the gesture scope. The
                    // `dragFraction` parameter is frozen at whatever value
                    // it had when this pointerInput coroutine (re)started -
                    // recompositions hand the modifier a NEW lambda but the
                    // OLD one keeps running - so committing it on drag-end
                    // seeks to a stale position (Z Fold field bug
                    // 2026-07-11: first catch-up drag re-tuned to 0s).
                    var lastGestureFraction = 0f
                    detectDragGestures(
                        onDragStart = { offset: Offset ->
                            onDragStart()
                            lastGestureFraction = (offset.x / widthPx).coerceIn(0f, 1f)
                            onDragChanged(lastGestureFraction)
                        },
                        onDrag = { change, _ ->
                            change.consume()
                            lastGestureFraction = (change.position.x / widthPx).coerceIn(0f, 1f)
                            onDragChanged(lastGestureFraction)
                        },
                        onDragEnd = {
                            onDragEnd(lastGestureFraction)
                        },
                        onDragCancel = {
                            onDragEnd(lastGestureFraction)
                        },
                    )
                }
                .pointerInput(durationMs) {
                    if (durationMs <= 0L) return@pointerInput
                    widthPx = size.width.toFloat()
                    detectTapGestures(onTap = { offset ->
                        val f = (offset.x / widthPx).coerceIn(0f, 1f)
                        onDragStart()
                        onDragChanged(f)
                        onDragEnd(f)
                    })
                },
        )
    }
}

private fun formatTime(ms: Long): String {
    if (ms <= 0L) return "--:--"
    val totalSecs = ms / 1000L
    val h = totalSecs / 3600
    val m = (totalSecs % 3600) / 60
    val s = totalSecs % 60
    return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%d:%02d".format(m, s)
}
