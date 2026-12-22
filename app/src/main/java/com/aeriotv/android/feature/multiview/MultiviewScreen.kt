package com.aeriotv.android.feature.multiview

import androidx.compose.foundation.layout.wrapContentHeight
import kotlinx.coroutines.launch
import com.aeriotv.android.ui.theme.decorTertiary
import com.aeriotv.android.ui.scale.subtext
import com.aeriotv.android.ui.theme.textAccent
import android.content.res.Configuration
import android.util.Log
import androidx.compose.runtime.rememberCoroutineScope
import com.aeriotv.android.core.data.db.entity.canSwitchStream
import androidx.compose.material.icons.filled.SwapVert
import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.union
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.FastForward
import androidx.compose.material.icons.filled.FastRewind
import androidx.compose.material.icons.filled.LiveTv
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Apps
import androidx.compose.material.icons.filled.Audiotrack
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Dashboard
import androidx.compose.material.icons.filled.GridView
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Fullscreen
import androidx.compose.material.icons.filled.OpenWith
import androidx.compose.material.icons.filled.Subtitles
import androidx.compose.material.icons.filled.TableRows
import androidx.compose.material.icons.filled.Timeline
import androidx.compose.material.icons.filled.ViewSidebar
import androidx.compose.material.icons.filled.SwapHoriz
import androidx.compose.material.icons.filled.VolumeUp
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.activity.compose.BackHandler
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.asImageBitmap
import coil3.toBitmap
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.foundation.focusable
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.zIndex
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import com.aeriotv.android.R
import com.aeriotv.android.core.tv.TvActionMenuDialog
import com.aeriotv.android.core.tv.TvMenuAction
import com.aeriotv.android.core.tv.rememberTvMenuGuard
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.exoplayer.hls.HlsMediaSource
import androidx.media3.extractor.DefaultExtractorsFactory
import androidx.media3.extractor.ts.TsExtractor
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import com.aeriotv.android.feature.player.AudioTracksSheet
import com.aeriotv.android.feature.player.SubtitlesSheet
import com.aeriotv.android.feature.player.failureCardFocusRing
import com.aeriotv.android.feature.player.readAudioTracks
import com.aeriotv.android.feature.player.readCurrentAid
import com.aeriotv.android.feature.player.readCurrentSid
import com.aeriotv.android.feature.player.readSubtitleTracks
import com.aeriotv.android.feature.player.selectAudioTrack
import com.aeriotv.android.feature.player.selectSubtitleTrack
import com.aeriotv.android.feature.settings.SettingsViewModel
import com.aeriotv.android.feature.settings.bufferMillisFor

private const val TAG = "MultiviewScreen"

/** TV Multiview chrome auto-hide: Apple's MultiviewChromeState fadeDelayNs (5 s). */
private const val MULTIVIEW_TV_CHROME_HIDE_MS = 5_000L

/**
 * Multiview tile grid. Mirrors iOS MultiviewContainerView (Aerio/Features/
 * Multiview/MultiviewContainerView.swift) - one MPVPlayerView per selected
 * channel, only the audio-focused tile plays sound (others get aid=no), tap a
 * tile to swap audio focus.
 *
 * Phase 11b ships the 1/2/4/9-tile shape. 3/5/6/7/8 reuse the same column
 * grid logic with empty tail tiles. Audio-focus visual indicator (the
 * configurable centerIcon / grayPersistent / themeFading modes from iOS
 * MultiviewAudioFocusStyle) is the default centerIcon variant only;
 * Phase 11c surfaces the Settings toggle and other modes.
 */
@Composable
fun MultiviewScreen(
    onClose: () -> Unit,
    /** Logan 2026-10-12: a running Multiview reduced to one live channel
     *  hands that channel to the standard single-channel player. */
    onPlaySingleChannel: ((String) -> Unit)? = null,
    httpHeaders: Map<String, String> = emptyMap(),
    storeHandle: MultiviewStoreHandle = rememberMultiviewStoreHandle(),
    settingsVm: SettingsViewModel = hiltViewModel(),
    watchVm: com.aeriotv.android.feature.watchprogress.WatchProgressViewModel = hiltViewModel(),
    // The PLAYLIST_GRAPH-scoped PlaylistViewModel (Navigation.kt hoists the same
    // instance via hiltViewModel(parent)). Forwarded to the re-entrant
    // AddToMultiviewSheet below so the "Add streams" picker reuses the single
    // graph-attached VM instead of spinning up a 2nd, graph-detached one.
    playlistVm: com.aeriotv.android.feature.playlist.PlaylistViewModel = hiltViewModel(),
) {
    // Keep the screen on while multiview is active. Same reason as
    // PlayerScreen -- watching 2-9 live streams without the screen
    // sleeping mid-grid. iOS parity via IdleTimerRefCount.
    com.aeriotv.android.feature.player.KeepScreenOnWhilePlaying()

    val isTvDevice = (
        LocalConfiguration.current.uiMode and Configuration.UI_MODE_TYPE_MASK
        ) == Configuration.UI_MODE_TYPE_TELEVISION

    // Back from the background dock card (round 2, 2026-10-07): stop the
    // headless tiles BEFORE any tile player starts (server slots), and put
    // the grid back exactly as it was.
    remember {
        MultiviewBackground.takeForReturn()?.let { bg ->
            storeHandle.setStaging(false)
            storeHandle.restore(bg.tiles, bg.focus)
        }
        Unit
    }
    val selected by storeHandle.selected.collectAsState()
    val focused by storeHandle.audioFocusedIndex.collectAsState()
    val bufferSize by settingsVm.streamBufferSize.collectAsState(initial = "default")
    val audioFocusStyle by settingsVm.multiviewAudioFocusStyle.collectAsState(initial = "centerIcon")
    val tilePadding by settingsVm.multiviewTilePadding.collectAsState(initial = false)
    val tileRounded by settingsVm.multiviewTileCornersRounded.collectAsState(initial = false)
    // Issue #48: the selectable, persisted grid layout (Default / Even Grid /
    // Spotlight / Hero + Corner). Picked from the tile context menu; one global
    // value for all tile counts, mirroring iOS @AppStorage multiviewLayoutMode.
    val layoutModeKey by settingsVm.multiviewLayoutMode.collectAsState(initial = "auto")
    // Spotlight is a per-tile action only (see MultiviewLayoutMode.available); it is
    // no longer a grid-wide shape. Coerce any legacy persisted "spotlight" value to
    // Default so it can't leave a stuck grid-wide spotlight at counts where the
    // layout picker no longer appears. Per-tile spotlight still works via spotlightId.
    val layoutMode = MultiviewLayoutMode.from(layoutModeKey)
        .let { if (it == MultiviewLayoutMode.Spotlight) MultiviewLayoutMode.Auto else it }

    var chromeVisible by remember { mutableStateOf(true) }
    // Bumped whenever the user navigates between tiles (D-pad focus change)
    // so the auto-hide timer re-arms instead of fading the channel names
    // mid-navigation. Mirrors PlayerScreen's lastInteractionAt pattern.
    var lastInteractionAt by remember { mutableStateOf(0L) }
    // Long-press a tile -> relocate mode. The next tap swaps positions with
    // the relocating tile. Tap the same tile again (or the close X) to cancel.
    var relocatingIndex by remember { mutableStateOf<Int?>(null) }
    // Double-tap a tile -> fullscreen that single tile (other tiles hidden +
    // their MPV instances paused). Double-tap the same tile or the close X
    // to exit. Mirrors iOS MultiviewStore.fullscreenTileID --
    // architecture spec section F: "Full-screen mode hides all but
    // fullscreenTileID."
    var fullscreenIndex by remember { mutableStateOf<Int?>(null) }
    // Spotlight (tvOS MultiviewStore.spotlightTileID): the spotlit tile takes
    // the left 2/3 of the viewport at full height; the others stack in the
    // right 1/3 column in list order, all still PLAYING (no pause). Keyed by
    // channel id (iOS keys by tile id) so swaps/moves never re-aim it; the
    // index is derived below with a contains-guard, mirroring iOS.
    var spotlightId by remember { mutableStateOf<String?>(null) }
    // Long-OK on a tile (TV) opens the tile context menu, the Android port of
    // tvOS MultiviewTileView.tileContextMenu. Gated to N > 1 like tvOS
    // (no actions at all on a single tile).
    var tileMenuIndex by remember { mutableStateOf<Int?>(null) }
    // Playback submenu (iOS parity 2026-08-28): per-tile RW/Pause/FF +
    // conditional Return to Live, opened from the tile menu.
    var playbackMenuIndex by remember { mutableStateOf<Int?>(null) }
    var layoutMenuOpen by remember { mutableStateOf(false) }
    // Exit Multiview defers the store clear to disposal (see the menu
    // action) so the grid never shows the empty placeholder mid-pop.
    val exitClearRequested = remember { mutableStateOf(false) }

    val tileMenuGuard = rememberTvMenuGuard()
    // Per-tile track sheets (indices into `selected`). Set from the tile menu;
    // the sheet reads/writes THAT tile's hoisted ExoPlayer.
    var subtitleTileIndex by remember { mutableStateOf<Int?>(null) }
    var audioTrackTileIndex by remember { mutableStateOf<Int?>(null) }
    // Hoisted per-tile player handles, keyed by tile POSITION (the tiles are
    // positional: a removal shifts channels through them, but each ExoTile
    // instance keeps its index for life). Registered by ExoTile's factory,
    // unregistered in onRelease.
    val tilePlayers = remember { mutableStateMapOf<Int, ExoPlayer>() }
    // Pinch in (phones and tablets): leave to the browse screens with the
    // tiles playing headless (MultiviewBackground). The headless players
    // start after this screen and its tile players are disposed.
    val mvContext = LocalContext.current
    val backgroundRequest = remember { mutableStateOf<MultiviewBackground.State?>(null) }
    val backgroundPositions = remember { mutableMapOf<Int, Long>() }
    val latestHeaders by rememberUpdatedState(httpHeaders)
    // Background sweeps (EPG, VOD, DVR) hold while Multiview is up: their GC
    // and Room churn dropped frames on every tile at once (EpgSweepGate).
    DisposableEffect(Unit) {
        com.aeriotv.android.core.data.repository.EpgSweepGate.onMultiviewShown()
        onDispose { com.aeriotv.android.core.data.repository.EpgSweepGate.onMultiviewHidden() }
    }
    DisposableEffect(Unit) {
        onDispose {
            val req = backgroundRequest.value
            if (req == null) {
                // Any exit that does not hand the tiles to the background
                // (Back, Exit Multiview, last tile removed) ends Multiview, so
                // the Live TV mirror of the running set clears with it and the
                // menus return to "Add to Multiview" (device pass cc2c37c7:
                // Back left every channel marked "in Multiview" with no card).
                android.util.Log.i(
                    "AerioMV",
                    "[MV] mirror cleared: local Multiview exited" +
                        if (exitClearRequested.value) " (Exit Multiview)" else "",
                )
                storeHandle.clear()
                return@onDispose
            }
            val positions = backgroundPositions.toMap()
            val headers = latestHeaders
            android.os.Handler(android.os.Looper.getMainLooper()).post {
                MultiviewBackground.enter(mvContext, req.tiles, req.focus, headers, positions)
            }
        }
    }
    val enterBackground: () -> Unit = {
        // TV too since the Leave Multiview "Back to Guide" action (2026-10-12):
        // the guide shows the background banner instead of the dock card.
        if (selected.isNotEmpty() && backgroundRequest.value == null) {
            backgroundPositions.clear()
            selected.forEachIndexed { i, t ->
                if (t.kind != TileKind.Live) tilePlayers[i]?.let { backgroundPositions[i] = it.currentPosition }
            }
            backgroundRequest.value = MultiviewBackground.State(selected, focused)
            onClose()
        }
    }
    // VOD tiles that have reached end-of-file (Phase 3 Finished overlay). Keyed
    // by tile POSITION (same as tilePlayers). The overlay renders the checkmark
    // + title + Replay/Remove only on a Vod tile in this set. iOS parity:
    // MultiviewTile.isFinished + the "Finished" card.
    var finishedTiles by remember { mutableStateOf(setOf<Int>()) }
    // VOD/DVR tiles whose per-tile scrubber overlay is toggled ON (Item #16).
    // Keyed by tile POSITION, same as tilePlayers/finishedTiles. The overlay
    // reads tilePlayers[idx].currentPosition and seeks that same player. LIVE
    // tiles never enter this set (the menu row is kind-gated below).
    var scrubberTiles by remember { mutableStateOf(setOf<Int>()) }
    // EOF handler. iOS reassignAudioIfFinishedTileWasAudio: when the audio tile
    // finishes, audio promotes to the newest remaining tile (the removeAt
    // newest-tile rule) so sound never goes silent on the grid.
    val onTileFinished: (Int) -> Unit = { idx ->
        finishedTiles = finishedTiles + idx
        if (idx == focused && selected.size > 1) {
            val newest = selected.indices.last { it != idx }
            storeHandle.setAudioFocus(newest)
        }
    }
    // For the themeFading mode: track the last time audio focus changed so the
    // accent border can auto-hide after 5s. Resets when the user taps a new tile.
    var focusActivityAt by remember { mutableStateOf(System.currentTimeMillis()) }
    LaunchedEffect(focused) { focusActivityAt = System.currentTimeMillis() }
    var focusFadedOut by remember { mutableStateOf(false) }
    LaunchedEffect(focusActivityAt) {
        focusFadedOut = false
        kotlinx.coroutines.delay(5_000L)
        focusFadedOut = true
    }

    // User report (v0.1.6, Amlogic S905X4): "there is an X near the top left
    // but no matter what I press on the remote, it doesn't let me exit
    // Multiview." The grid host is the single focusable and consumes every
    // D-pad arrow for tile navigation, so the touch-only X is never reachable
    // by a remote -- leaving no exit. BACK is the Android-TV exit convention;
    // wire it explicitly with the same cascade the X uses (cancel relocate ->
    // exit fullscreen -> leave multiview) so a sub-mode is backed out of
    // first instead of dumping the user straight to the guide.
    // TV BACK opens a "Leave Multiview?" choice instead of exiting outright:
    // the @Singleton MultiviewStore survives the pop, so "Back to TV Guide"
    // resumes later via the guide's staged banner while "Exit Multiview"
    // clears the staged set. `enabled = !exitDialogOpen` hands BACK to the
    // Dialog window while it is up (same pattern as the guide exit dialog).
    var exitDialogOpen by remember { mutableStateOf(false) }
    val exitGuard = rememberTvMenuGuard()
    // "Add streams" reopens the Add-to-Multiview picker OVER the live grid.
    // The picker writes through the same @Singleton MultiviewStore the grid
    // reads (toggle / addTile APPEND, never clear), so newly picked tiles grow
    // the existing grid and BACK out of the picker keeps everything.
    var addPickerOpen by remember { mutableStateOf(false) }
    // Swap Stream: the tile the picker should RE-POINT rather than append to.
    // Null = the picker's normal add behaviour. Cleared whenever it closes so a
    // later "Add streams" can never inherit a stale target.
    var swapTargetTileId by remember { mutableStateOf<String?>(null) }
    BackHandler(enabled = !exitDialogOpen) {
        when {
            relocatingIndex != null -> relocatingIndex = null
            fullscreenIndex != null -> fullscreenIndex = null
            // Every form factor (2026-10-12), 2 or more tiles: Back to Guide,
            // Exit Multiview, Cancel. A single tile exits directly.
            selected.size >= 2 -> {
                exitDialogOpen = true
                exitGuard.arm()
            }
            else -> onClose()
        }
    }

    // Derived spotlight index (null when the spotlit channel is no longer
    // tiled -- the contains-guard iOS applies to spotlightTileID).
    val spotlightIndex = selected.indexOfFirst { it.id == spotlightId }.takeIf { it >= 0 }
    // iOS MultiviewStore.remove(id:) clears spotlightTileID on removal, so a
    // re-added channel never inherits an old spotlight. Android removals can
    // also happen OUTSIDE this screen's remove paths (the re-entrant picker's
    // toggle, the memory-pressure shed), so reconcile against the list itself:
    // once the spotlit id is gone, drop it for good instead of leaving it
    // latent to silently re-engage when the same channel is re-added.
    LaunchedEffect(selected) {
        if (spotlightId != null && selected.none { it.id == spotlightId }) spotlightId = null
    }
    // If the tile count shrinks under an open per-tile sheet, drop the stale
    // index so the sheet cannot re-attach to a future tile at that position.
    LaunchedEffect(selected.size) {
        if ((subtitleTileIndex ?: -1) >= selected.size) subtitleTileIndex = null
        if ((audioTrackTileIndex ?: -1) >= selected.size) audioTrackTileIndex = null
        if ((tileMenuIndex ?: -1) >= selected.size) tileMenuIndex = null
        // Store-side removals (picker toggle, memory shed) bypass removeTileAt:
        // if fullscreen points past the end, clear it so the grid can never
        // wedge in the everything-parked-off-screen state.
        if ((fullscreenIndex ?: -1) >= selected.size) fullscreenIndex = null
        // Drop Finished overlays for tile positions that no longer exist (a
        // removal shifted the grid), so a stale checkmark never paints over a
        // different tile that slid into the slot.
        finishedTiles = finishedTiles.filter { it < selected.size }.toSet()
        scrubberTiles = scrubberTiles.filter { it < selected.size }.toSet()
    }

    // Single removal path for both screen-level removers (the tile menu's
    // Remove and the Finished overlay's Remove). The tiles are POSITIONAL:
    // removing index i slides every higher channel down one slot, so all
    // position-keyed state must slide with it or it re-attaches to whichever
    // tile lands in the slot. iOS removes by stable tile id
    // (MultiviewStore.remove(id:), which also clears fullscreen/spotlight),
    // so this reconciliation is the positional-Android equivalent.
    val removeTileAt: (Int) -> Unit = { idx ->
        if (spotlightId == selected.getOrNull(idx)?.id) spotlightId = null
        relocatingIndex = null
        // Clear fullscreen when the fullscreen tile itself is removed (iOS
        // MultiviewStore.swift remove(id:)); shift it down when a lower tile
        // is removed so the SAME tile stays fullscreen. Without this, the
        // stale index either promotes the wrong tile or -- when the removed
        // tile was last -- parks every tile off-screen (black, silent grid).
        fullscreenIndex = fullscreenIndex?.let { f ->
            when {
                f == idx -> null
                f > idx -> f - 1
                else -> f
            }
        }
        fun shift(set: Set<Int>): Set<Int> = set.mapNotNull {
            when {
                it == idx -> null
                it > idx -> it - 1
                else -> it
            }
        }.toSet()
        finishedTiles = shift(finishedTiles)
        scrubberTiles = shift(scrubberTiles)
        storeHandle.removeAt(idx)
    }

    // One channel left after removals (picker deselects or a tile's Remove)
    // plays in the standard player once the picker is closed: Play, swipe
    // down and Back all close it. Same rule as MainScaffold's single-staged
    // and one-background-channel paths. Only after the grid had 2 or more
    // tiles, and only for a live tile (on-demand tiles have no channel).
    var hadMultipleTiles by remember { mutableStateOf(false) }
    LaunchedEffect(selected.size, addPickerOpen, tileMenuIndex) {
        if (selected.size >= 2) hadMultipleTiles = true
        val only = selected.singleOrNull() ?: return@LaunchedEffect
        if (!hadMultipleTiles || addPickerOpen || tileMenuIndex != null) return@LaunchedEffect
        if (only.kind != TileKind.Live || onPlaySingleChannel == null) return@LaunchedEffect
        android.util.Log.i("AerioMV", "[MV] one channel left (${only.displayName}): standard player")
        hadMultipleTiles = false
        exitClearRequested.value = true
        onPlaySingleChannel(only.id)
    }

    if (selected.isEmpty()) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(MaterialTheme.colorScheme.background),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = "No tiles selected.",
                style = MaterialTheme.typography.bodyMedium.subtext(),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (!isTvDevice) CloseButton(onClose = onClose)
        }
        return
    }

    val heldWindowRect by remember {
        dagger.hilt.android.EntryPointAccessors.fromApplication(
            mvContext.applicationContext,
            com.aeriotv.android.feature.main.MainScaffoldEntryPoint::class.java,
        ).exoWindowState().tileRectPx
    }.collectAsState()
    val heldTileId by MultiviewHeld.tileId.collectAsState()
    var rootOffset by remember { mutableStateOf(androidx.compose.ui.geometry.Offset.Zero) }
    Box(
        modifier = Modifier
            .fillMaxSize()
            .onGloballyPositioned { rootOffset = it.boundsInRoot().topLeft }
            // Black, except the held tile's rect (MultiviewHeldTile.kt): that
            // is cleared so the live window under the NavHost shows through.
            .drawBehind {
                drawRect(Color.Black)
                val r = heldWindowRect
                if (heldTileId != null && r.width > 0f && r.height > 0f) {
                    drawRect(
                        color = Color.Transparent,
                        topLeft = r.topLeft - rootOffset,
                        size = r.size,
                        blendMode = androidx.compose.ui.graphics.BlendMode.Clear,
                    )
                }
            }
            // TV Back is claimed HERE (ancestor of the focused grid host), so it
            // fires before both the grid host's onKeyEvent AND MainActivity's
            // onKeyDown/onKeyLongPress -- neutralizing the 0.3.0 held-Back
            // "Close AerioTV?" hijack that shadowed the multiview exit. Consuming
            // BOTH edges keeps the Activity from ever starting long-press
            // tracking, so exit is press-duration-independent. Deferred while a
            // per-tile scrubber is open (scrubberTiles): that overlay owns Back
            // itself (Key.Back -> hide scrubber). The exit dialog / tile menu /
            // Add-streams picker / track sheets each run in their OWN window, so
            // this main-window handler never fires while one of them is up.
            .onPreviewKeyEvent { ev ->
                if (!isTvDevice || ev.key != Key.Back || scrubberTiles.isNotEmpty()) {
                    return@onPreviewKeyEvent false
                }
                if (ev.type == KeyEventType.KeyUp) {
                    when {
                        relocatingIndex != null -> relocatingIndex = null
                        fullscreenIndex != null -> fullscreenIndex = null
                        selected.isNotEmpty() -> { exitDialogOpen = true; exitGuard.arm() }
                        else -> onClose()
                    }
                }
                true
            }
            // Pinch in = Multiview to the background (the single player's
            // minimize pinch, 0.85 threshold). Initial pass so the tiles' own
            // tap and drag detectors never see the two-finger gesture.
            .pointerInput(isTvDevice) {
                if (isTvDevice) return@pointerInput
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                    var start = 0f
                    var ratio = 1f
                    do {
                        val ev = awaitPointerEvent(PointerEventPass.Initial)
                        val down = ev.changes.filter { it.pressed }
                        if (down.size >= 2) {
                            val span = (down[0].position - down[1].position).getDistance()
                            if (start <= 0f) start = span else if (start > 0f) ratio = span / start
                            ev.changes.forEach { it.consume() }
                        }
                    } while (ev.changes.any { it.pressed })
                    if (start > 0f && ratio < 0.85f) enterBackground()
                }
            }
            .clickable(
                interactionSource = remember { androidx.compose.foundation.interaction.MutableInteractionSource() },
                indication = null,
            ) { chromeVisible = !chromeVisible },
    ) {
        TileGrid(
            tiles = selected,
            focusedIndex = focused,
            relocatingIndex = relocatingIndex,
            fullscreenIndex = fullscreenIndex,
            spotlightIndex = spotlightIndex,
            layoutMode = layoutMode,
            httpHeaders = httpHeaders,
            cachingMs = bufferMillisFor(bufferSize),
            audioFocusStyle = audioFocusStyle,
            tilePadding = tilePadding,
            tileRounded = tileRounded,
            chromeVisible = chromeVisible,
            focusFadedOut = focusFadedOut,
            watchVm = watchVm,
            finishedTiles = finishedTiles,
            scrubberTiles = scrubberTiles,
            tilePlayers = tilePlayers,
            onHideScrubber = { idx -> scrubberTiles = scrubberTiles - idx },
            onTileFinished = onTileFinished,
            onReplayTile = { idx ->
                finishedTiles = finishedTiles - idx
                tilePlayers[idx]?.let { p -> p.seekTo(0L); p.playWhenReady = true }
            },
            onRemoveTile = removeTileAt,
            onTileFocused = {
                // D-pad moved onto a tile: re-show the channel names + count
                // chip and re-arm the auto-hide so they stay up while the
                // user is actively navigating the grid.
                chromeVisible = true
                lastInteractionAt = android.os.SystemClock.uptimeMillis()
            },
            onTileTap = { idx ->
                val r = relocatingIndex
                if (r != null && r != idx) {
                    storeHandle.swap(r, idx)
                    relocatingIndex = null
                } else if (r == idx) {
                    relocatingIndex = null
                } else if (selected.size == 1) {
                    // Desktop repro 2026-08-05: after removing down to a sole
                    // tile, a remote user had NO path back to the chrome -
                    // audio focus is a no-op on the only tile, and the other
                    // chrome trigger (tile focus) needs a neighbor to move
                    // to. OK (and a touch tap on the tile) now toggles the
                    // chrome, same as the touch background tap.
                    chromeVisible = !chromeVisible
                    lastInteractionAt = android.os.SystemClock.uptimeMillis()
                } else {
                    storeHandle.setAudioFocus(idx)
                    // iPad parity: a tile tap also brings up the chrome
                    // (Close, Add, Layout) so touch always has a way out.
                    chromeVisible = true
                    lastInteractionAt = android.os.SystemClock.uptimeMillis()
                }
            },
            onTileLongPress = { idx ->
                // Long-press picks up the tile (drag-to-reorder start, or the
                // tap-to-swap fallback if released in place). No-op in
                // fullscreen mode -- nothing else on screen to reorder against
                // -- and at N=1 (iOS gates relocate behind the N>1 menu; a
                // sole tile has nothing to swap with, so picking it up only
                // shows a stuck "Tap a tile to swap" and eats a BACK).
                if (fullscreenIndex != null || selected.size <= 1) return@TileGrid
                // A drag after the threshold menu opened: the drag wins.
                tileMenuIndex = null
                relocatingIndex = idx
            },
            onReorder = { from, to ->
                // Committed on drag-drop. Insert semantics (move, not swap) to
                // match iOS drag-reorder. Clears the pickup highlight.
                storeHandle.move(from, to)
                relocatingIndex = null
            },
            onTileDoubleTap = { idx ->
                // Toggle fullscreen for this tile. Audio focus rides along
                // so the fullscreened tile is the one playing sound. Gated on
                // N>1 like iOS (MultiviewTileView "Gate on N>1: at N=1
                // there's nothing to zoom into"): a sole tile already fills
                // the screen, so latching the mode would only hide the "+"
                // button and eat the next BACK press invisibly.
                if (fullscreenIndex == null && selected.size <= 1) return@TileGrid
                fullscreenIndex = if (fullscreenIndex == idx) null else idx
                if (fullscreenIndex != null) {
                    storeHandle.setAudioFocus(idx)
                    relocatingIndex = null
                }
            },
            onTileMenu = { idx ->
                // tvOS parity (MultiviewTileView line 355): no context menu
                // at N=1. Suppressed mid-move so a held OK can't pop the
                // menu over the relocate machinery.
                // Touch (phone / tablet) also opens it at N=1, Apple parity:
                // the single-stream menu offers Add Channel (Logan
                // 2026-10-11, after the top-right "+" was removed).
                if (relocatingIndex == null && (selected.size > 1 || !isTvDevice)) {
                    tileMenuIndex = idx
                    tileMenuGuard.arm()
                }
            },
            onRelocateStep = { from, to ->
                // Move Tile (tvOS parity): each arrow swaps the relocating
                // tile with its neighbor immediately; swaps commit as they
                // happen, BACK/OK merely finishes.
                storeHandle.swap(from, to)
                relocatingIndex = to
            },
            onTilePlayer = { idx, player ->
                if (player != null) tilePlayers[idx] = player else tilePlayers.remove(idx)
            },
        )

        // TV has no Close X (Apple tvOS Multiview has none; Logan
        // 2026-10-10): Back runs the same cascade. Touch keeps the X.
        if (chromeVisible && !isTvDevice) {
            CloseButton(onClose = {
                // Close X cascades through transient modes before fully
                // exiting multiview: cancel relocate -> exit fullscreen ->
                // exit multiview. Mirrors iOS Menu-button cascade.
                when {
                    relocatingIndex != null -> relocatingIndex = null
                    fullscreenIndex != null -> fullscreenIndex = null
                    selected.size >= 2 -> {
                        exitDialogOpen = true
                        exitGuard.arm()
                    }
                    else -> onClose()
                }
            })
            val countLabel = when {
                // On TV the tile gestures are D-pad: arrows move, OK picks
                // audio, BACK exits. Surface that so a remote user isn't
                // hunting for the touch-only X.
                relocatingIndex != null -> if (isTvDevice) "Move Tile · arrows to move · OK or Back to finish" else "Tap a tile to swap"
                fullscreenIndex != null -> if (isTvDevice) "Back to exit fullscreen" else "Double-tap to exit fullscreen"
                isTvDevice -> "${selected.size} / ${storeHandle.maxTiles} · Back to exit"
                else -> "${selected.size} / ${storeHandle.maxTiles}"
            }
            val labelHighlighted = relocatingIndex != null || fullscreenIndex != null
            Text(
                text = countLabel,
                style = MaterialTheme.typography.labelMedium,
                color = if (labelHighlighted)
                    MaterialTheme.colorScheme.textAccent
                else
                    Color.White.copy(alpha = 0.85f),
                fontWeight = if (labelHighlighted) FontWeight.Bold else FontWeight.Normal,
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .statusBarsPadding()
                    .padding(end = 18.dp, top = 18.dp),
            )
            // The top-right Add (+) and Layout buttons were removed (Logan
            // 2026-10-11): the tile long-press menu carries Add Channel and
            // Layout, so they were redundant.
        }
    }

    if (exitDialogOpen) {
        TvActionMenuDialog(
            title = "Leave Multiview?",
            actions = listOf(
                // Back to Guide (2026-10-12, replaces "Add streams": Add
                // Channel lives in the tile menu): the tiles keep playing
                // headless (MultiviewBackground) with their channels staged;
                // the dock card (phone, tablet) or the guide banner (TV)
                // returns to the grid.
                TvMenuAction(
                    label = "Back to Guide",
                    icon = Icons.Filled.LiveTv,
                    onClick = {
                        exitDialogOpen = false
                        enterBackground()
                    },
                ),
                TvMenuAction(
                    label = "Exit Multiview",
                    icon = Icons.Outlined.Close,
                    destructive = true,
                    // Only FLAG the clear here: clearing while the nav pop
                    // animates recomposed the grid onto the "No tiles
                    // selected." placeholder for a beat (field 2026-08-31).
                    // The store is cleared in onDispose below, after the
                    // screen is actually gone, so tiles keep rendering
                    // through the exit transition.
                    onClick = {
                        exitClearRequested.value = true
                        onClose()
                    },
                ),
            ),
            guard = exitGuard,
            onDismiss = { exitDialogOpen = false },
        )
    }

    // Re-entrant Add-to-Multiview picker (from the menu's "Add streams").
    // currentChannel = null: there is no single "now playing" stream to seed
    // or pin here, and nothing must be excluded -- the grid already holds the
    // tiles. All dismissal paths just close the picker; the store keeps the
    // appended tiles (no restore/clear), so the grid grows in place.
    if (addPickerOpen) {
        AddToMultiviewSheet(
            currentChannel = null,
            multiviewStore = storeHandle,
            // Reuse the screen's graph-scoped PlaylistViewModel rather than
            // hiltViewModel()'s fresh, graph-detached instance, matching
            // Navigation.kt's hiltViewModel(parent) wiring.
            playlistVm = playlistVm,
            swapTargetTileId = swapTargetTileId,
            // Deselecting a checked row removes that tile in place (fixed
            // slots, removeTileAt). The sole remaining tile is never removed
            // here: it stays selected with a "Last channel in the Multiview"
            // toast (Apple decision 2026-10-12).
            onRemoveTile = { id ->
                val idx = selected.indexOfFirst { it.id == id }
                if (idx >= 0) {
                    if (selected.size <= 1) {
                        // Apple parity: the last tile stays selected.
                        android.util.Log.i("AerioMV", "[MV] picker: last channel kept (${selected.first().displayName})")
                        android.widget.Toast.makeText(mvContext, "Last channel in the Multiview", android.widget.Toast.LENGTH_SHORT).show()
                    } else {
                        removeTileAt(idx)
                    }
                }
            },
            onLaunch = { addPickerOpen = false; swapTargetTileId = null },
            onCancel = { addPickerOpen = false; swapTargetTileId = null },
            onDismiss = { addPickerOpen = false; swapTargetTileId = null },
        )
    }

    // Tile context menu: the Android port of tvOS MultiviewTileView
    // tileContextMenu. Same items and order (see the list below); Layout is
    // ONE row opening a shape submenu and the track rows live in Playback, so
    // every row fits. Opened by long-OK on a tile; only reachable from the
    // grid (the key handler is gated off in fullscreen), so no "Exit
    // Full-Screen" row is needed -- BACK exits.
    // GH #125 (Apple 5e34cf6 parity): per-tile Switch Stream on the LOCAL
    // tile menu, the same wording and gate as the composite preview menu.
    // Shown only for a Dispatcharr live channel on an account that may switch
    // (canSwitchStream fails closed while the level is unknown); hidden
    // otherwise. Dispatcharr switches the channel's upstream in place, so
    // only this tile's source changes and the other tiles keep running.
    val mvPlaylistState by playlistVm.state.collectAsState()
    val mvLivePlaylist by playlistVm.activePlaylistLive.collectAsState(initial = null)
    val mvCanSwitchStream = (mvLivePlaylist ?: mvPlaylistState.playlist)
        ?.let { with(it) { canSwitchStream() } } ?: false
    // Live tiles' stream walk (Apple tile stepFailover parity): the same
    // Dispatcharr calls and gate as the player's LiveFailoverStatusOverlay,
    // read by each tile at walk time. Channel ids arrive as parameters.
    val mvChannelsNow = androidx.compose.runtime.rememberUpdatedState(mvPlaylistState.channels)
    val mvCanSwitchNow = androidx.compose.runtime.rememberUpdatedState(mvCanSwitchStream)
    // Installed during composition, not in an effect: the tiles' AndroidView
    // factories run before effects, and the first prime's ingest timeout
    // (134 s when the tune can walk) is decided there.
    MultiviewTileFailover.hooks = remember(playlistVm) {
        com.aeriotv.android.core.playback.LiveStreamFailover.Hooks(
            canSwitch = { id ->
                mvCanSwitchNow.value && id.startsWith("disp:") &&
                    mvChannelsNow.value.firstOrNull { it.id == id }?.dispatcharrChannelId != null
            },
            listStreamIds = { id ->
                val pk = mvChannelsNow.value.firstOrNull { it.id == id }?.dispatcharrChannelId
                if (pk == null) emptyList() else playlistVm.loadChannelStreams(pk).map { it.id }
            },
            currentStreamId = { uuid -> playlistVm.loadCurrentStreamId(uuid) },
            changeStream = { uuid, streamId -> playlistVm.switchChannelStream(uuid, streamId).getOrThrow() },
        )
    }
    DisposableEffect(playlistVm) { onDispose { MultiviewTileFailover.hooks = null } }
    fun tileSwitchChannel(tile: MultiviewTile): com.aeriotv.android.core.data.M3UChannel? =
        if (tile.kind != TileKind.Live) null
        else mvPlaylistState.channels.firstOrNull { it.id == tile.id }
            ?.takeIf { it.id.startsWith("disp:") && it.dispatcharrChannelId != null }
    val switchScope = rememberCoroutineScope()
    var tileSwitchStreams by remember { mutableStateOf<List<com.aeriotv.android.feature.player.StreamOption>?>(null) }
    var tileSwitchCurrentId by remember { mutableStateOf<Int?>(null) }
    var tileSwitchChannel by remember { mutableStateOf<com.aeriotv.android.core.data.M3UChannel?>(null) }
    val menuIdx = tileMenuIndex
    val menuTile = menuIdx?.let { selected.getOrNull(it) }
    if (menuIdx != null && menuTile != null) {
        val isSpotlit = spotlightId == menuTile.id
        // Touch at N=1: only the items that apply to a sole tile. Move Tile,
        // Full-Screen in Grid and Spotlight need a second tile; Layout hides
        // itself (no layout choices at 1 tile).
        val soleTouchTile = !isTvDevice && selected.size <= 1
        TvActionMenuDialog(
            title = menuTile.displayName,
            actions = buildList {
                // Apple tvOS tileContextMenu order (MultiviewTileView.swift):
                // Remove, Move Tile, Playback, Switch Stream, Change Channel,
                // Add Channel, Full-Screen in Grid, Spotlight, Layout. Audio
                // and subtitle tracks live inside Playback, as on Apple.
                add(
                    TvMenuAction(
                        label = "Remove",
                        icon = Icons.Outlined.Close,
                        destructive = true,
                        onClick = {
                            // iOS MultiviewStore.remove(id:) semantics: audio
                            // promotes in removeAt; ALL position-keyed screen
                            // state (spotlight, relocate, fullscreen, overlay
                            // sets) reconciles in removeTileAt.
                            // Touch at N=1: exit exactly as the Close X does.
                            if (soleTouchTile) {
                                onClose()
                            } else {
                                val removingLast = selected.size <= 1
                                removeTileAt(menuIdx)
                                if (removingLast) onClose()
                            }
                        },
                    ),
                )
                if (!soleTouchTile) {
                    add(
                        TvMenuAction(
                            label = "Move Tile",
                            icon = Icons.Filled.OpenWith,
                            onClick = {
                                relocatingIndex = menuIdx
                                chromeVisible = true
                            },
                        ),
                    )
                }
                add(
                    TvMenuAction(
                        label = "Playback",
                        icon = Icons.Filled.PlayArrow,
                        onClick = { playbackMenuIndex = menuIdx },
                    ),
                )
                val switchCh = if (mvCanSwitchStream) tileSwitchChannel(menuTile) else null
                val switchChPk = switchCh?.dispatcharrChannelId
                if (switchCh != null && switchChPk != null) {
                    add(
                        TvMenuAction(
                            label = "Switch Stream",
                            icon = Icons.Filled.SwapVert,
                            onClick = {
                                Log.i(TAG, "[MV] tile menu: Switch Stream tile=$menuIdx channel=${switchCh.name}")
                                tileSwitchChannel = switchCh
                                switchScope.launch {
                                    if (!playlistVm.recheckSwitchStreamAllowed("Switch Stream open (Multiview tile)")) {
                                        android.widget.Toast.makeText(
                                            mvContext,
                                            com.aeriotv.android.feature.player.SWITCH_DENIED_MESSAGE,
                                            android.widget.Toast.LENGTH_LONG,
                                        ).show()
                                        return@launch
                                    }
                                    val m3uNames = playlistVm.loadM3uAccountNames()
                                    tileSwitchCurrentId = playlistVm.loadCurrentStreamId(switchCh.id.removePrefix("disp:"))
                                    tileSwitchStreams = playlistVm.loadChannelStreams(switchChPk).map { st ->
                                        com.aeriotv.android.feature.player.StreamOption(
                                            id = st.id,
                                            name = st.name.orEmpty(),
                                            resolution = st.resolution,
                                            fps = st.sourceFps,
                                            bitrateKbps = st.outputBitrateKbps,
                                            videoCodec = st.videoCodec,
                                            audioCodec = st.audioCodec,
                                            sourceName = st.m3uAccount?.let { m3uNames[it] },
                                        )
                                    }
                                }
                            },
                        ),
                    )
                }
                // "Change Channel" (nee Swap Stream, renamed with iOS
                // 2026-08-28 - it re-points the tile at another CHANNEL).
                add(
                    TvMenuAction(
                        label = "Change Channel",
                        icon = Icons.Filled.SwapHoriz,
                        onClick = {
                            swapTargetTileId = menuTile.id
                            addPickerOpen = true
                        },
                    ),
                )
                if (selected.size < storeHandle.maxTiles) {
                    add(
                        TvMenuAction(
                            label = "Add Channel",
                            icon = Icons.Filled.Add,
                            onClick = { addPickerOpen = true },
                        ),
                    )
                }
                if (!soleTouchTile) {
                    add(
                        TvMenuAction(
                            label = "Full-Screen in Grid",
                            icon = Icons.Filled.Fullscreen,
                            onClick = {
                                // First D-pad entry point to the existing mode
                                // (touch enters via double-tap). Audio rides
                                // along, matching the double-tap path; BACK exits.
                                fullscreenIndex = menuIdx
                                storeHandle.setAudioFocus(menuIdx)
                                relocatingIndex = null
                            },
                        ),
                    )
                }
                if (!soleTouchTile) {
                    add(
                        TvMenuAction(
                            label = if (isSpotlit) "Remove Spotlight" else "Spotlight",
                            icon = Icons.Filled.ViewSidebar,
                            onClick = {
                                if (isSpotlit) {
                                    spotlightId = null
                                } else {
                                    spotlightId = menuTile.id
                                    // Mutually exclusive with fullscreen, tvOS
                                    // parity (MultiviewTileView 452-455).
                                    fullscreenIndex = null
                                }
                            },
                        ),
                    )
                }
                // Layout (Apple tvOS parity): ONE "Layout: <current>" row that
                // opens the shape submenu, instead of a row per shape. Issue
                // #48 rules live in the submenu below.
                val rowModes = MultiviewLayoutMode.available(selected.size)
                if (rowModes.isNotEmpty()) {
                    // The label names the layout actually rendered (Hero +
                    // Corner away from 6 tiles renders Default).
                    val shown = if (layoutMode == MultiviewLayoutMode.HeroCorner && layoutMode !in rowModes)
                        MultiviewLayoutMode.Auto else layoutMode
                    add(
                        TvMenuAction(
                            label = "Layout: ${shown.displayName}",
                            icon = layoutMode.menuIcon(),
                            onClick = { layoutMenuOpen = true },
                        ),
                    )
                }
            },
            guard = tileMenuGuard,
            onDismiss = { tileMenuIndex = null },
        )
    }

    tileSwitchStreams?.let { streams ->
        com.aeriotv.android.feature.player.SwitchStreamSheet(
            streams = streams,
            currentStreamId = tileSwitchCurrentId,
            onSelect = { streamId ->
                val uuid = tileSwitchChannel?.id?.removePrefix("disp:")
                tileSwitchStreams = null
                if (uuid != null) {
                    // Optimistic radio mark; a failure puts the previous one
                    // back (cast card and Apple SwitchStreamView parity).
                    val previousId = tileSwitchCurrentId
                    tileSwitchCurrentId = streamId
                    switchScope.launch {
                        val error = playlistVm.switchChannelStream(uuid, streamId).exceptionOrNull()
                        if (error == null) {
                            Log.i(TAG, "[SwitchStream] multiview tile change_stream ok stream=$streamId")
                            return@launch
                        }
                        if (tileSwitchCurrentId == streamId) tileSwitchCurrentId = previousId
                        Log.w(TAG, "[SwitchStream] multiview tile change_stream failed stream=$streamId: ${error.message}")
                        android.widget.Toast.makeText(
                            mvContext,
                            com.aeriotv.android.feature.player.switchStreamFailureMessage(
                                "switch the stream",
                                com.aeriotv.android.feature.player.SWITCH_DENIED_MESSAGE,
                                error,
                            ),
                            android.widget.Toast.LENGTH_LONG,
                        ).show()
                        if ((error as? com.aeriotv.android.core.network.DispatcharrHttpFailure)?.status == 403) {
                            playlistVm.recheckSwitchStreamAllowed("403 on change_stream")
                        }
                    }
                }
            },
            onDismiss = { tileSwitchStreams = null },
            // Apple MultiviewContainerView tile Switch Stream wording.
            emptyText = "No alternate streams are available for this channel.",
        )
    }

    // Playback submenu (iOS Playback submenu twin): acts on the tile's
    // own ExoPlayer. Each press dismisses (menu-dialog semantics, same
    // as iOS's system menu); Return to Live appears only when the tile
    // is live AND paused or sitting well behind the edge, and uses
    // Exo's own seekToDefaultPosition (live-edge return).
    val pbIdx = playbackMenuIndex
    val pbTile = pbIdx?.let { selected.getOrNull(it) }
    if (pbIdx != null && pbTile != null) {
        val pbPlayer = tilePlayers[pbIdx]
        TvActionMenuDialog(
            title = "Playback",
            actions = buildList {
                add(
                    TvMenuAction(
                        label = "RW 60s",
                        icon = Icons.Filled.FastRewind,
                        onClick = {
                            pbPlayer?.let { it.seekTo((it.currentPosition - 60_000L).coerceAtLeast(0L)) }
                        },
                    ),
                )
                add(
                    TvMenuAction(
                        label = if (pbPlayer?.playWhenReady == false) "Play" else "Pause",
                        icon = if (pbPlayer?.playWhenReady == false) Icons.Filled.PlayArrow else Icons.Filled.Pause,
                        onClick = {
                            pbPlayer?.let { it.playWhenReady = !it.playWhenReady }
                        },
                    ),
                )
                add(
                    TvMenuAction(
                        label = "FF 60s",
                        icon = Icons.Filled.FastForward,
                        onClick = {
                            pbPlayer?.let {
                                val target = it.currentPosition + 60_000L
                                val dur = it.duration
                                it.seekTo(if (dur != C.TIME_UNSET) minOf(target, dur) else target)
                            }
                        },
                    ),
                )
                val behindLive = pbPlayer != null && pbPlayer.isCurrentMediaItemLive &&
                    (!pbPlayer.playWhenReady || pbPlayer.currentLiveOffset > 15_000L)
                if (behindLive) {
                    add(
                        TvMenuAction(
                            label = "Return to Live",
                            icon = Icons.Filled.LiveTv,
                            onClick = {
                                pbPlayer?.let {
                                    it.seekToDefaultPosition()
                                    it.playWhenReady = true
                                }
                            },
                        ),
                    )
                }
                // Track rows sit inside Playback (Apple tvOS parity). Audio
                // Track only on the audio tile: other tiles' audio renderers
                // are disabled by the budget gate.
                if (pbIdx == focused && (pbPlayer?.readAudioTracks()?.size ?: 0) > 1) {
                    add(
                        TvMenuAction(
                            label = "Audio Track",
                            icon = Icons.Filled.Audiotrack,
                            onClick = { audioTrackTileIndex = pbIdx },
                        ),
                    )
                }
                if (pbPlayer?.readSubtitleTracks()?.isNotEmpty() == true) {
                    add(
                        TvMenuAction(
                            label = "Subtitle Track",
                            icon = Icons.Filled.Subtitles,
                            onClick = { subtitleTileIndex = pbIdx },
                        ),
                    )
                }
                // Item #16: scrubber toggle, VOD/DVR only.
                if (pbTile.kind == TileKind.Vod || pbTile.kind == TileKind.Dvr) {
                    val scrubOn = pbIdx in scrubberTiles
                    add(
                        TvMenuAction(
                            label = if (scrubOn) "Hide Scrubber" else "Show Scrubber",
                            icon = Icons.Filled.Timeline,
                            onClick = {
                                scrubberTiles = if (scrubOn) scrubberTiles - pbIdx
                                else scrubberTiles + pbIdx
                            },
                        ),
                    )
                }
            },
            guard = tileMenuGuard,
            onDismiss = { playbackMenuIndex = null },
        )
    }

    // Layout submenu (Apple tvOS "Layout: <current>" Menu). Issue #48:
    // grid-wide shape, only shapes that exist for this tile count. The
    // checkmark is the layout actually RENDERED: Hero + Corner away from 6
    // tiles falls back to Default, and a persisted Even Grid that is no
    // longer offered checks nothing. Picking any shape clears the per-tile
    // spotlight so a leftover hero cannot make the switch a no-op.
    if (layoutMenuOpen) {
        val availableModes = MultiviewLayoutMode.available(selected.size)
        val effectiveMode =
            if (layoutMode == MultiviewLayoutMode.HeroCorner && layoutMode !in availableModes)
                MultiviewLayoutMode.Auto else layoutMode
        TvActionMenuDialog(
            title = "Layout",
            actions = availableModes.map { mode ->
                TvMenuAction(
                    label = mode.displayName,
                    icon = if (effectiveMode == mode) Icons.Filled.Check else mode.menuIcon(),
                    onClick = {
                        settingsVm.setMultiviewLayoutMode(mode.key)
                        spotlightId = null
                    },
                )
            },
            guard = tileMenuGuard,
            onDismiss = { layoutMenuOpen = false },
        )
    }

    // Per-tile Subtitle Track sheet. selectSubtitleTrack only writes
    // TEXT-type overrides, so it cannot disturb the critical audio-budget
    // gate, and ExoTile.update's buildUpon() preserves it across
    // recompositions. The tile PlayerView renders captions via its built-in
    // SubtitleView.
    val subtitlePlayer = subtitleTileIndex?.let { tilePlayers[it] }
    if (subtitlePlayer != null) {
        SubtitlesSheet(
            tracks = subtitlePlayer.readSubtitleTracks(),
            currentTrackId = subtitlePlayer.readCurrentSid(),
            onSelect = { sid ->
                subtitlePlayer.selectSubtitleTrack(sid)
                subtitleTileIndex = null
            },
            onDismiss = { subtitleTileIndex = null },
        )
    }
    // Per-tile Audio Track sheet (audio-focused tile only; see the menu row).
    val audioTrackPlayer = audioTrackTileIndex?.let { tilePlayers[it] }
    if (audioTrackPlayer != null) {
        AudioTracksSheet(
            tracks = audioTrackPlayer.readAudioTracks(),
            currentTrackId = audioTrackPlayer.readCurrentAid(),
            onSelect = { aid ->
                audioTrackPlayer.selectAudioTrack(aid)
                audioTrackTileIndex = null
            },
            onDismiss = { audioTrackTileIndex = null },
        )
    }

    // Auto-hide stands down while a tile is being moved so the instruction
    // label cannot fade mid-move; the key restarts the timer when the move
    // finishes.
    // Connection issue on the sole tile (Apple MultiviewContainerView
    // connectionIssueChanged): summon and pin the chrome for the whole
    // outage; the normal fade takes over again on recovery.
    val soleTileIssue = selected.size == 1 && MultiviewTileFailover.issueTiles.value.isNotEmpty()
    LaunchedEffect(soleTileIssue) {
        if (soleTileIssue) {
            Log.i(TAG, "[MV] connection issue on the sole tile; chrome pinned")
            chromeVisible = true
        }
    }
    LaunchedEffect(chromeVisible, lastInteractionAt, relocatingIndex, soleTileIssue) {
        if (chromeVisible && relocatingIndex == null && !soleTileIssue) {
            // TV: 5 s, Apple's MultiviewChromeState fade (the focus
            // indicator and the tile pills ride on it); the 3 s single
            // player value hid the tile pills two seconds before Apple TV.
            kotlinx.coroutines.delay(
                if (isTvDevice) MULTIVIEW_TV_CHROME_HIDE_MS
                else com.aeriotv.android.feature.player.PLAYER_CHROME_HIDE_MS,
            )
            chromeVisible = false
        }
    }

    DisposableEffect(Unit) { onDispose { /* per-tile views own their lifecycle */ } }
}

/** Leading-edge width the Close X occupies: 14 dp inset + 44 dp circle + 8 dp gap. */
private val CLOSE_BUTTON_CLEARANCE = 66.dp

/** How far below the status bar inset the Close X reaches: 14 dp inset + 44 dp circle. */
private val CLOSE_BUTTON_BOTTOM = 58.dp

@Composable
private fun BoxScope.CloseButton(onClose: () -> Unit) {
    Box(
        modifier = Modifier
            .align(Alignment.TopStart)
            .statusBarsPadding()
            .padding(start = 14.dp, top = 14.dp)
            .size(44.dp)
            .clip(CircleShape)
            .background(Color.Black.copy(alpha = 0.55f)),
        contentAlignment = Alignment.Center,
    ) {
        IconButton(onClick = onClose) {
            Icon(
                imageVector = Icons.Filled.Close,
                contentDescription = "Exit multiview",
                tint = Color.White,
            )
        }
    }
}

/** Menu icon for each layout mode (the active mode shows a checkmark instead). */
private fun MultiviewLayoutMode.menuIcon(): androidx.compose.ui.graphics.vector.ImageVector =
    when (this) {
        MultiviewLayoutMode.Auto -> Icons.Filled.GridView
        MultiviewLayoutMode.EvenGrid -> Icons.Filled.Apps
        MultiviewLayoutMode.Spotlight -> Icons.Filled.ViewSidebar
        MultiviewLayoutMode.HeroCorner -> Icons.Filled.Dashboard
        MultiviewLayoutMode.Stacked -> Icons.Filled.TableRows
    }

@Composable
private fun TileGrid(
    tiles: List<MultiviewTile>,
    focusedIndex: Int,
    relocatingIndex: Int?,
    fullscreenIndex: Int?,
    spotlightIndex: Int?,
    layoutMode: MultiviewLayoutMode,
    httpHeaders: Map<String, String>,
    cachingMs: Int,
    audioFocusStyle: String,
    tilePadding: Boolean,
    tileRounded: Boolean,
    chromeVisible: Boolean,
    focusFadedOut: Boolean,
    watchVm: com.aeriotv.android.feature.watchprogress.WatchProgressViewModel,
    finishedTiles: Set<Int>,
    scrubberTiles: Set<Int>,
    tilePlayers: Map<Int, ExoPlayer>,
    onHideScrubber: (Int) -> Unit,
    onTileFinished: (Int) -> Unit,
    onReplayTile: (Int) -> Unit,
    onRemoveTile: (Int) -> Unit,
    onTileFocused: () -> Unit,
    onTileTap: (Int) -> Unit,
    onTileLongPress: (Int) -> Unit,
    onTileDoubleTap: (Int) -> Unit,
    onReorder: (Int, Int) -> Unit,
    onTileMenu: (Int) -> Unit,
    onRelocateStep: (Int, Int) -> Unit,
    onTilePlayer: (Int, ExoPlayer?) -> Unit,
) {
    val isTv = (
        LocalConfiguration.current.uiMode and Configuration.UI_MODE_TYPE_MASK
        ) == Configuration.UI_MODE_TYPE_TELEVISION

    // D-pad navigation index (TV only). The tiles are placed with
    // Modifier.offset for the persistent-composition architecture, which
    // breaks Compose's spatial focus search across them (offset siblings
    // don't yield a clean left/right/up/down graph). So we own focus
    // ourselves: a single focusable host on the grid captures the D-pad
    // keys and moves this index through the rows x cols arithmetic, and
    // each tile draws its ring from `index == dpadIndex`. OK/Center acts
    // on the selected tile.
    var dpadIndex by remember(tiles.size) {
        mutableStateOf(focusedIndex.coerceIn(0, (tiles.size - 1).coerceAtLeast(0)))
    }
    val gridFocusRequester = remember { FocusRequester() }
    var gridHostFocused by remember { mutableStateOf(false) }
    // GH #138: a single request on entry can lose a race with the screen we
    // came from (the guide, entered via the staging banner's Play, is still
    // composed for the exit transition). Keep asking for about a second
    // until the grid host actually holds focus.
    LaunchedEffect(Unit) {
        if (!isTv) return@LaunchedEffect
        repeat(30) { attempt ->
            if (!gridHostFocused) {
                val ok = runCatching { gridFocusRequester.requestFocus() }.isSuccess
                if (attempt > 0) com.aeriotv.android.ui.tv.TvFocusTrace.player("multiview grid refocus attempt=$attempt ok=$ok")
            }
            kotlinx.coroutines.delay(50L)
        }
    }
    val slotKeyState = remember { TileSlotKeys() }
    // Item #16 focus-trap fix: while a per-tile scrubber strip is up it owns
    // focus; once every scrubber is hidden/removed, pull focus back to the grid
    // host so the remote drives tile nav again instead of landing nowhere.
    LaunchedEffect(scrubberTiles.isEmpty()) {
        if (isTv && scrubberTiles.isEmpty()) runCatching { gridFocusRequester.requestFocus() }
    }
    // Re-arm the chrome (channel names + count chip) on every navigation.
    LaunchedEffect(dpadIndex) { if (isTv) onTileFocused() }
    // tvOS parity (MultiviewTileView.shouldPause): "fullscreen a tile" only
    // changes which tile is drawn full size -- NO tile is ever unmounted or
    // destroyed. Every tile's MPVPlayerView stays in the composition so its
    // libmpv handle survives; the focused tile fills the viewport while the
    // others stay mounted (just parked off-screen) with their mpv PAUSED to
    // save decode/GPU/network. Exiting fullscreen un-pauses them and they
    // resume instantly -- no factory rebuild, no reload, no black flash. (The
    // old code early-returned with only the focused Tile composed, which
    // dropped every other AndroidView and fired its onRelease { destroy() }.)
    // D-pad neighbor topology runs against a fixed 16:9 reference so it is
    // size-independent (iOS physicalNeighbor uses a 1920x1080 default). Unlike
    // iOS it uses the ACTUAL displayed rects (mode + spotlight applied) so
    // navigation always tracks what is on screen. The reference must match the
    // displayed ORIENTATION: portrait has its own rect tables (stacked, not
    // side-by-side), so a fixed landscape reference would send Left/Right where
    // the user sees Up/Down. Only the aspect matters, not the absolute size.
    val refConfig = LocalConfiguration.current
    val refPortrait = refConfig.screenHeightDp > refConfig.screenWidthDp
    val neighborRects = MultiviewGridMath.resolvedRects(
        layoutMode, tiles.size, spotlightIndex,
        if (refPortrait) 1080f else 1920f,
        if (refPortrait) 1920f else 1080f,
        0f,
    )
    val pad = if (tilePadding) 4.dp else 0.dp
    val anyFullscreen = fullscreenIndex != null

    // Drag-to-reorder state. The MPV tiles are positional (never moved); a
    // long-press picks a tile up and we only commit the reorder on drop, so no
    // SurfaceView is relocated mid-drag (avoids the black-flash the in-place
    // swap architecture is built to prevent). dragPos is an absolute pixel
    // coordinate within the grid; it maps to the hovered cell for the
    // drop-target highlight + the final move.
    var dragSource by remember { mutableStateOf<Int?>(null) }
    var dragPos by remember { mutableStateOf(Offset.Zero) }

    // Long-OK latch for the tile context menu: set when KeyDown auto-repeat
    // fires the menu so the eventual KeyUp does not ALSO fire the tap.
    var centerLongFired by remember { mutableStateOf(false) }

    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            // Single focusable host for the whole grid (TV). It captures
            // the D-pad and we move dpadIndex by hand; returning true
            // consumes the event so Compose's own focus search never
            // pulls focus into an individual (offset-placed) tile, which
            // is what made the ring vanish on first navigation.
            .focusRequester(gridFocusRequester)
            .onFocusChanged { gridHostFocused = it.isFocused }
            .focusable()
            .onKeyEvent { ev ->
                if (!isTv || anyFullscreen) return@onKeyEvent false
                // OK/Center is handled on BOTH edges: KeyDown auto-repeat
                // (repeatCount >= 1, ~500ms in, the same signal TvMenuGuard's
                // docs describe) opens the tile context menu once; KeyUp
                // without the long-latch is the plain tap. The non-KeyDown
                // gate therefore lives below, after this branch.
                if (ev.key == Key.DirectionCenter || ev.key == Key.Enter) {
                    when (ev.type) {
                        KeyEventType.KeyDown -> {
                            if (ev.nativeKeyEvent.repeatCount == 0) {
                                centerLongFired = false
                            } else if (!centerLongFired) {
                                centerLongFired = true
                                onTileMenu(dpadIndex)
                            }
                        }
                        KeyEventType.KeyUp -> {
                            if (!centerLongFired) onTileTap(dpadIndex)
                            centerLongFired = false
                        }
                        else -> Unit
                    }
                    return@onKeyEvent true
                }
                if (ev.type != KeyEventType.KeyDown) return@onKeyEvent false
                // One neighbor topology for both cursor navigation and the Move
                // Tile stepping, computed geometrically from the ACTUAL layout
                // rects (any mode + spotlight). Nearest edge-adjacent tile with
                // perpendicular overlap wins, so every mode -- even grid,
                // spotlight, hero-corner, the holes in layout5/7/8 -- gets a
                // correct graph without a per-mode special case.
                fun neighborOf(from: Int, key: Key): Int? {
                    val dir = when (key) {
                        Key.DirectionLeft -> NeighborDirection.Left
                        Key.DirectionRight -> NeighborDirection.Right
                        Key.DirectionUp -> NeighborDirection.Up
                        Key.DirectionDown -> NeighborDirection.Down
                        else -> return null
                    }
                    return MultiviewGridMath.neighbor(from, neighborRects, dir)
                }
                when (ev.key) {
                    Key.DirectionRight, Key.DirectionLeft,
                    Key.DirectionDown, Key.DirectionUp -> {
                        val reloc = relocatingIndex
                        if (reloc != null) {
                            // Move Tile mode (tvOS MultiviewContainerView
                            // .onMoveCommand): each arrow swaps the relocating
                            // tile with its neighbor immediately; the cursor
                            // stays pinned on the moving tile.
                            val n = neighborOf(reloc, ev.key)
                            if (n != null) {
                                onRelocateStep(reloc, n)
                                dpadIndex = n
                            }
                            // Consume even at an edge so the cursor cannot
                            // escape mid-move.
                            true
                        } else {
                            val n = neighborOf(dpadIndex, ev.key)
                            if (n != null) { dpadIndex = n; true } else false
                        }
                    }
                    else -> false
                }
            },
    ) {
        val gridW = maxWidth
        val gridH = maxHeight
        // Per-tile rects for THIS container -- Dp for on-screen placement, px
        // for pointer hit-testing (drag-to-reorder). Both from the same layout
        // math (mode + spotlight reconciled); spacing 0 because the inter-tile
        // gap is the per-tile .padding below.
        val dpRects = MultiviewGridMath.resolvedRects(
            layoutMode, tiles.size, spotlightIndex, gridW.value, gridH.value, 0f,
        )
        val pxRects = MultiviewGridMath.resolvedRects(
            layoutMode, tiles.size, spotlightIndex,
            constraints.maxWidth.toFloat(), constraints.maxHeight.toFloat(), 0f,
        )
        val hoverIndex = dragSource?.let { MultiviewGridMath.indexAt(dragPos, pxRects) }

        // Every selected tile is placed absolutely (NOT via a Column/Row that
        // would drop tiles from the composition), so toggling fullscreen never
        // releases an AndroidView / destroys an mpv handle. Normal mode tiles
        // the grid; fullscreen promotes the focused tile to the whole viewport
        // (zIndex on top) and parks the rest just off the right edge, paused.
        // Move Tile / drag reorder must MOVE a tile's player with it, not
        // re-tune both slots (Streamer 2026-10-11: each swap re-prepared two
        // players, stalled them for up to 15 s and left the [PERF] tracers
        // reporting the old channel names). Each tile composes under a slot
        // key that follows its channel through swaps and moves, so Compose
        // moves the keyed group (AndroidView and ExoPlayer included). A
        // replacement in place (Change Channel, Switch Stream) inherits the
        // replaced tile's key, so it keeps the in-place stream swap.
        val slotKeys = slotKeyState.keysFor(tiles)
        tiles.forEachIndexed { index, tile ->
          androidx.compose.runtime.key(slotKeys[index]) {
            var slotPlayer by remember { mutableStateOf<ExoPlayer?>(null) }
            DisposableEffect(index, slotPlayer) {
                val p = slotPlayer
                if (p != null) onTilePlayer(index, p)
                onDispose { if (p != null && tilePlayers[index] === p) onTilePlayer(index, null) }
            }
            val isFull = fullscreenIndex == index
            // This tile's rect in the current layout (mode + spotlight already
            // reconciled into dpRects). Fullscreen branch stays OUTERMOST
            // (fullscreen overrides the layout visually, matching iOS render
            // priority); the layout transition deliberately does NOT animate
            // (iOS snaps; snapping also avoids TextureView resize churn).
            val dr = dpRects.getOrNull(index)
            val drX = (dr?.left ?: 0f).dp
            val drY = (dr?.top ?: 0f).dp
            val drW = (dr?.width ?: 0f).dp
            val drH = (dr?.height ?: 0f).dp
            val tileX: Dp
            val tileY: Dp
            val tileW: Dp
            val tileH: Dp
            when {
                isFull -> {
                    tileX = 0.dp; tileY = 0.dp
                    tileW = gridW; tileH = gridH
                }
                anyFullscreen -> {
                    // Parked just off the right edge (paused) at its slot size.
                    tileX = gridW + drX
                    tileY = drY
                    tileW = drW; tileH = drH
                }
                else -> {
                    tileX = drX
                    tileY = drY
                    tileW = drW; tileH = drH
                }
            }
            Box(
                modifier = Modifier
                    .offset(x = tileX, y = tileY)
                    .size(width = tileW, height = tileH)
                    .zIndex(if (isFull) 1f else 0f)
                    .padding(pad)
                    .then(
                        if (!anyFullscreen) {
                            Modifier.pointerInput(index, tiles.size, pxRects.getOrNull(index)) {
                                // Touch long-press serves two verbs. A long
                                // press that then DRAGS is reorder, exactly as
                                // before; a long press RELEASED in place opens
                                // the tile action menu (iOS long-press parity).
                                // Until now release-in-place entered the
                                // tap-to-swap relocate mode, so phones had NO
                                // route to the menu at all - Make Audio,
                                // Spotlight, Swap Stream were TV-only in
                                // practice (Logan's Fold, 2026-08-16). Pickup
                                // (and the relocate fallback) now arms on the
                                // first actual drag movement instead.
                                // Threshold, not "any callback": a finger
                                // resting on glass still emits tiny moves, so
                                // arming on the first onDrag made release-in-
                                // place unreachable in practice (measured on
                                // Logan's Fold - the menu never opened).
                                // Runs on the Initial pass (2026-10-04, Onn
                                // tablet): the Tile's own combinedClickable
                                // (tap / double tap) consumes the down, so a
                                // Main-pass detectDragGesturesAfterLongPress
                                // here never saw a long press and touch had
                                // no route to the tile menu. Initial runs
                                // parent first; nothing is consumed until the
                                // long press fires, so taps still reach Tile.
                                val dragSlop = viewConfiguration.touchSlop * 2f
                                val longPressMs = viewConfiguration.longPressTimeoutMillis
                                awaitEachGesture {
                                    val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                                    val pressStart = down.position
                                    var longPressed = false
                                    var lifted = false
                                    // Phase 1: wait out the long-press timeout without consuming.
                                    withTimeoutOrNull(longPressMs) {
                                        while (true) {
                                            val ev = awaitPointerEvent(PointerEventPass.Initial)
                                            val c = ev.changes.firstOrNull { it.id == down.id }
                                            if (c == null || !c.pressed || ev.changes.size > 1) { lifted = true; break }
                                            if ((c.position - pressStart).getDistance() > viewConfiguration.touchSlop) { lifted = true; break }
                                        }
                                    }
                                    if (lifted) return@awaitEachGesture
                                    longPressed = true
                                    dragSource = index
                                    val pr = pxRects.getOrNull(index)
                                    dragPos = Offset((pr?.left ?: 0f) + pressStart.x, (pr?.top ?: 0f) + pressStart.y)
                                    var moved = false
                                    var travelled = 0f
                                    var last = pressStart
                                    var cancelled = false
                                    // The menu opens AT the long-press
                                    // threshold, finger still down (Apple
                                    // parity; Logan 2026-10-11: it used to
                                    // wait for the release). The Dialog does
                                    // not take this touch stream (it stays
                                    // with the window that got the down), so
                                    // a drag past dragSlop still reorders and
                                    // onTileLongPress closes the menu.
                                    onTileMenu(index)
                                    // Phase 2: own the pointer (consume on Initial so Tile sees no tap).
                                    while (longPressed) {
                                        val ev = awaitPointerEvent(PointerEventPass.Initial)
                                        val c = ev.changes.firstOrNull { it.id == down.id }
                                        if (c == null) { cancelled = true; break }
                                        c.consume()
                                        if (!c.pressed) break
                                        val delta = c.position - last
                                        last = c.position
                                        travelled += delta.getDistance()
                                        if (!moved && travelled > dragSlop) {
                                            moved = true
                                            onTileLongPress(index)
                                        }
                                        dragPos += delta
                                    }
                                    val from = dragSource
                                    if (!cancelled) {
                                        if (moved && from != null) {
                                            val to = MultiviewGridMath.indexAt(dragPos, pxRects)
                                            if (to != from) onReorder(from, to)
                                        }
                                    }
                                    dragSource = null
                                }
                            }
                        } else {
                            Modifier
                        },
                    ),
            ) {
                Tile(
                    tile = tile,
                    isAudioFocused = index == focusedIndex,
                    isRelocating = index == relocatingIndex || index == dragSource,
                    isDropTarget = hoverIndex == index && dragSource != index,
                    paused = anyFullscreen && !isFull,
                    gridHeaders = httpHeaders,
                    cachingMs = cachingMs,
                    audioFocusStyle = audioFocusStyle,
                    tileRounded = if (isFull) false else tileRounded,
                    chromeVisible = chromeVisible,
                    focusFadedOut = focusFadedOut,
                    watchVm = watchVm,
                    // D-pad selection ring (TV only): the tile the remote is
                    // currently on. Suppressed in fullscreen (single tile).
                    isDpadFocused = isTv && !anyFullscreen && index == dpadIndex,
                    singleTile = tiles.size <= 1,
                    onTap = { onTileTap(index) },
                    onDoubleTap = { onTileDoubleTap(index) },
                    onPlayer = { player -> slotPlayer = player },
                    onFinished = { onTileFinished(index) },
                )
                // Finished overlay (Phase 3). Sibling of the Tile so its
                // Replay / Remove targets sit ON TOP of the video and take real
                // taps / focus. iOS parity: the "Finished" card with a
                // checkmark, the title, and Replay + Remove.
                if (index in finishedTiles && tile.kind == TileKind.Vod) {
                    TileFinishedOverlay(
                        title = tile.displayName,
                        onReplay = { onReplayTile(index) },
                        onRemove = { onRemoveTile(index) },
                    )
                }
                // Item #16: per-tile scrubber overlay. VOD/DVR only (the menu
                // row that fills scrubberTiles is itself kind-gated; the extra
                // guard here is belt-and-suspenders against a stale index after
                // a swap). Reads/seeks the hoisted player for THIS position.
                if (index in scrubberTiles &&
                    (tile.kind == TileKind.Vod || tile.kind == TileKind.Dvr)) {
                    TileScrubberOverlay(
                        player = tilePlayers[index],
                        isTv = isTv,
                        isDvr = tile.kind == TileKind.Dvr,
                        // Item #16 focus-trap fix: the strip must be able to hand
                        // the D-pad back to the single grid host (which owns ALL
                        // nav + the long-OK tile menu where "Hide Scrubber"
                        // lives). UP/DOWN/BACK return focus; BACK also hides the
                        // scrubber so a remote can never get pinned on the strip.
                        gridFocusRequester = gridFocusRequester,
                        onHideScrubber = { onHideScrubber(index) },
                    )
                }
            }
          }
        }
    }
}

/**
 * Black scrim shown over a VOD tile that reached end-of-file. Mirrors iOS's
 * "Finished" card: a checkmark, the title, and Replay (restart this tile) +
 * Remove (drop it from the grid). Rendered as a sibling of the tile's video so
 * the buttons receive real taps / D-pad focus.
 */
@Composable
private fun BoxScope.TileFinishedOverlay(
    title: String,
    onReplay: () -> Unit,
    onRemove: () -> Unit,
) {
    Column(
        modifier = Modifier
            .matchParentSize()
            .background(Color.Black.copy(alpha = 0.82f)),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Icon(
            imageVector = Icons.Filled.CheckCircle,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier.size(40.dp),
        )
        Spacer(Modifier.height(6.dp))
        Text(
            text = "Finished",
            style = MaterialTheme.typography.labelLarge,
            color = Color.White,
            fontWeight = FontWeight.SemiBold,
        )
        Text(
            text = title,
            style = MaterialTheme.typography.bodySmall,
            color = Color.White.copy(alpha = 0.85f),
            maxLines = 2,
            overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
        )
        Spacer(Modifier.height(10.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .background(MaterialTheme.colorScheme.primary)
                    .clickable(onClick = onReplay)
                    .padding(horizontal = 14.dp, vertical = 8.dp),
            ) {
                Text(
                    text = "Replay",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onPrimary,
                    fontWeight = FontWeight.SemiBold,
                )
            }
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .background(Color.White.copy(alpha = 0.15f))
                    .clickable(onClick = onRemove)
                    .padding(horizontal = 14.dp, vertical = 8.dp),
            ) {
                Text(
                    text = "Remove",
                    style = MaterialTheme.typography.labelMedium,
                    color = Color.White,
                    fontWeight = FontWeight.SemiBold,
                )
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun Tile(
    tile: MultiviewTile,
    isAudioFocused: Boolean,
    isRelocating: Boolean,
    isDropTarget: Boolean,
    paused: Boolean,
    // Grid-level Dispatcharr auth headers; live tiles use these, VOD/DVR tiles
    // use their own per-tile headers (see ExoTile).
    gridHeaders: Map<String, String>,
    cachingMs: Int,
    audioFocusStyle: String,
    tileRounded: Boolean,
    chromeVisible: Boolean,
    focusFadedOut: Boolean,
    watchVm: com.aeriotv.android.feature.watchprogress.WatchProgressViewModel,
    isDpadFocused: Boolean,
    // Single tile: full-screen controls cover the corners, so no logo.
    singleTile: Boolean,
    onTap: () -> Unit,
    onDoubleTap: () -> Unit,
    onPlayer: (ExoPlayer?) -> Unit,
    onFinished: () -> Unit,
    // Same activity-scoped Settings VM the screen already uses; the tile
    // only needs the passthrough flag at player-build time.
    settingsVm: SettingsViewModel = hiltViewModel(),
) {
    val audioPassthrough by settingsVm.audioPassthroughEnabled
        .collectAsState(initial = false)
    // Show Channel Logos (Settings > Multiview). Collected here so changes
    // apply live while the grid is open.
    val showLogos by settingsVm.multiviewShowLogos.collectAsState(initial = false)
    val logoPosition by settingsVm.multiviewLogoPosition.collectAsState(initial = "top_left")
    val logoSize by settingsVm.multiviewLogoSize.collectAsState(initial = 10)
    // Displayed video aspect (width / height incl. pixel aspect), tracked from
    // the tile's ExoPlayer so the logo sits inside the picture, not the
    // letterbox. 0 = unknown (falls back to 16:9).
    var videoAspect by remember(tile.id) { mutableStateOf(0f) }
    var tilePlayer by remember { mutableStateOf<ExoPlayer?>(null) }
    // The tile is reconnecting or showing its failure card (ExoTile). The
    // name badge stays up meanwhile, so a black or failed tile still says
    // which channel it is (device run 2026-12-09: the badge had faded with
    // the chrome, leaving an unlabeled black tile).
    var tileIssue by remember(tile.id) { mutableStateOf(false) }
    // Audio-only (radio) tile, GH AerioTV#90: tracks carry audio and no video
    // group, so the tile shows the channel logo instead of a black cell.
    var tileAudioOnly by remember(tile.id) { mutableStateOf(false) }
    DisposableEffect(tilePlayer) {
        val p = tilePlayer
        var firstAudioLogged = false
        val listener = object : androidx.media3.common.Player.Listener {
            override fun onVideoSizeChanged(videoSize: androidx.media3.common.VideoSize) {
                if (videoSize.width > 0 && videoSize.height > 0) {
                    videoAspect = videoSize.width * videoSize.pixelWidthHeightRatio / videoSize.height
                }
            }
            override fun onTracksChanged(tracks: androidx.media3.common.Tracks) {
                if (tracks.groups.isEmpty()) return
                val audioOnlyNow =
                    tracks.groups.any { it.type == androidx.media3.common.C.TRACK_TYPE_AUDIO } &&
                        tracks.groups.none { it.type == androidx.media3.common.C.TRACK_TYPE_VIDEO }
                if (audioOnlyNow == tileAudioOnly) return
                tileAudioOnly = audioOnlyNow
                // The audio-only card is a 16:9 rect like a video, so the
                // corner logo and focus border size against 16:9.
                if (audioOnlyNow) videoAspect = 16f / 9f
                firstAudioLogged = false
                if (audioOnlyNow) {
                    android.util.Log.i("AerioMultiview", "[AUDIO-ONLY] detected: no video track tile=${tile.displayName}")
                    p?.let { if (it.isPlaying) onIsPlayingChanged(true) }
                }
            }
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                if (isPlaying && tileAudioOnly && !firstAudioLogged) {
                    firstAudioLogged = true
                    android.util.Log.i(
                        "AerioMultiview",
                        "[AUDIO-ONLY] first audio rendered, treating as first frame tile=${tile.displayName}",
                    )
                }
            }
        }
        p?.let {
            listener.onVideoSizeChanged(it.videoSize)
            listener.onTracksChanged(it.currentTracks)
            it.addListener(listener)
        }
        onDispose { p?.removeListener(listener) }
    }
    val shape = if (tileRounded) RoundedCornerShape(8.dp) else RoundedCornerShape(0.dp)
    // D-pad focus (which tile the remote is currently on) is owned by the
    // grid host and passed in as [isDpadFocused]. Distinct from AUDIO focus
    // (which tile is playing sound): the user moves the ring around the grid
    // and presses OK to promote the ringed tile to audio focus.
    //
    // The bright white ring FADES OUT with the chrome (4s after the last D-pad
    // move; onTileFocused re-arms `chromeVisible`) instead of persisting, so a
    // resting grid isn't dominated by a hard white box. The persistent
    // "which tile is active" cue is the audio-focus border configured in
    // Settings > Multiview (Gray Outline / themeFading), which is unaffected.
    val dpadFocused = isDpadFocused && chromeVisible
    // Resolve the AUDIO-focus indicator for this tile. iOS canon:
    //   centerIcon: speaker icon fades with the chrome
    //   grayPersistent: muted gray border always around the active tile
    //   themeFading: cyan border that auto-hides after 5s of inactivity
    val showCenterIcon = isAudioFocused && audioFocusStyle == "centerIcon" && chromeVisible
    // Border priority: transient drag states first, then the D-pad focus
    // ring (bright, always visible while navigating), then the audio-focus
    // border styles, then the resting hairline. The D-pad ring deliberately
    // outranks the audio-focus border so the navigation cursor is never
    // ambiguous; the speaker icon still distinguishes the audio tile.
    val targetBorderColor = when {
        isDropTarget -> MaterialTheme.colorScheme.decorTertiary
        isRelocating -> MaterialTheme.colorScheme.primary
        dpadFocused -> Color.White
        isAudioFocused && audioFocusStyle == "grayPersistent" ->
            Color.White.copy(alpha = 0.5f)
        isAudioFocused && audioFocusStyle == "themeFading" && !focusFadedOut ->
            MaterialTheme.colorScheme.primary
        // No resting hairline: at zero tile spacing adjacent tiles'
        // 1dp borders fused into full-height seam lines across the grid
        // (Logan 2026-08-31: "ugly, looks like an overlooked artifact").
        // Borders now appear only for focus / audio / drag states.
        else -> Color.Transparent
    }
    val targetBorderWidth = when {
        isDropTarget -> 4.dp
        dpadFocused -> 4.dp
        isRelocating -> 3.dp
        isAudioFocused && (audioFocusStyle == "grayPersistent" ||
                (audioFocusStyle == "themeFading" && !focusFadedOut)) -> 2.dp
        else -> 0.dp
    }
    // Animate the border so the white D-pad ring EASES out (and back in) with
    // the chrome rather than popping. 350ms matches the chrome cross-fade feel.
    val borderColor by androidx.compose.animation.animateColorAsState(
        targetValue = targetBorderColor,
        animationSpec = androidx.compose.animation.core.tween(350),
        label = "tileBorderColor",
    )
    val borderWidth by androidx.compose.animation.core.animateDpAsState(
        targetValue = targetBorderWidth,
        animationSpec = androidx.compose.animation.core.tween(350),
        label = "tileBorderWidth",
    )
    Box(
        modifier = Modifier
            .fillMaxSize()
            .clip(shape)
            .combinedClickable(
                onClick = onTap,
                onDoubleClick = onDoubleTap,
            ),
    ) {
        // The channel that was playing in the mini player keeps its player
        // (MultiviewHeldTile.kt): no tile ExoPlayer, the live window shows
        // through this rect.
        val heldId by MultiviewHeld.tileId.collectAsState()
        if (heldId != null && heldId == tile.id) {
            HeldTileSurface(
                isAudioFocused = isAudioFocused,
                paused = paused,
                onPlayer = { p -> tilePlayer = p; onPlayer(p) },
            )
        } else {
            ExoTile(
                tile = tile,
                gridHeaders = gridHeaders,
                cachingMs = cachingMs,
                isAudioFocused = isAudioFocused,
                paused = paused,
                onPlayer = { p -> tilePlayer = p; onPlayer(p) },
                audioPassthrough = audioPassthrough,
                watchVm = watchVm,
                onFinished = onFinished,
                onIssue = { tileIssue = it },
            )
        }
        if (tileAudioOnly) {
            com.aeriotv.android.feature.player.AudioOnlyArtwork(
                logoUrl = tile.logoUrl,
                name = tile.displayName,
                compact = true,
            )
        }
        if (showLogos && !singleTile && tile.logoUrl.isNotBlank()) {
            TileChannelLogo(
                url = tile.logoUrl,
                position = logoPosition,
                sizePercent = logoSize,
                videoAspect = videoAspect,
                // The channel-name badge sits top-left while the chrome is up;
                // push a top-left logo below it so it never covers the name.
                avoidNameBadge = chromeVisible || tileIssue,
            )
        }
        // The ring, the channel name and the speaker glyph sit on the
        // FITTED video rect, not the slot (Logan 2026-10-11, Streamer: a
        // full-height slot letterboxes 16:9 video, and the ring wrapped the
        // whole slot with the name 330 px above the picture). Aspect fit of
        // the decoder's reported aspect, 16:9 until it is known; matches the
        // player's RESIZE_MODE_FIT so the ring frames the picture exactly.
        androidx.compose.foundation.layout.BoxWithConstraints(Modifier.matchParentSize()) {
            val slotW = maxWidth
            val slotH = maxHeight
            val aspect = if (videoAspect > 0f && !tileAudioOnly) videoAspect else 16f / 9f
            val fitW: Dp
            val fitH: Dp
            if (slotW.value / slotH.value.coerceAtLeast(0.001f) > aspect) {
                fitH = slotH; fitW = slotH * aspect
            } else {
                fitW = slotW; fitH = slotW / aspect
            }
            Box(
                Modifier
                    .align(Alignment.Center)
                    .size(fitW, fitH)
                    .border(borderWidth, borderColor, shape),
            ) {
                // Channel-name overlay (top-left). Fades with the chrome: it's up
                // on launch + whenever the user interacts (tap toggles chrome,
                // D-pad navigation re-arms it) and auto-hides after 4s so the tile
                // is an unobstructed video cell at rest. AnimatedVisibility gives
                // a soft cross-fade rather than a hard pop.
                // Tiles on the top row start at the window's top edge, under the
                // status bar on touch devices (Onn tablet: the badge drew over the
                // clock). Push the badge down by however much of the status-bar inset
                // overlaps THIS tile, so lower rows keep their 6 dp corner position.
                // A top-row tile at the leading edge also shares its corner with the
                // screen's Close X (CloseButton: 14 dp inset, 44 dp circle), so its
                // badge starts past the X instead of sitting on it.
                val density = LocalDensity.current
                val statusTopPx = WindowInsets.statusBars.union(WindowInsets.displayCutout)
                    .getTop(density)
                var tileOriginPx by remember { mutableStateOf(Offset.Zero) }
                val badgeTopDp = with(density) { (statusTopPx - tileOriginPx.y).coerceAtLeast(0f).toDp() }
                // The X (touch only) reaches down to the status inset + 58 dp; a tile
                // that starts above that line shares its corner even when it sits
                // below the status bar (Z Fold cover screen, landscape).
                val sharesCloseCorner = !com.aeriotv.android.ui.settings.rememberIsTvDevice() &&
                    tileOriginPx.y < statusTopPx + with(density) { CLOSE_BUTTON_BOTTOM.toPx() }
                val badgeStartDp = if (badgeTopDp > 0.dp || sharesCloseCorner) {
                    with(density) { (CLOSE_BUTTON_CLEARANCE.toPx() - tileOriginPx.x).coerceAtLeast(0f).toDp() }
                } else {
                    0.dp
                }
                Box(
                    Modifier
                        .matchParentSize()
                        .onGloballyPositioned { tileOriginPx = it.positionInWindow() },
                )
                androidx.compose.animation.AnimatedVisibility(
                    visible = chromeVisible || tileIssue,
                    enter = androidx.compose.animation.fadeIn(),
                    exit = androidx.compose.animation.fadeOut(),
                    modifier = Modifier.align(Alignment.TopStart).padding(top = badgeTopDp, start = badgeStartDp),
                ) {
                    Box(
                        modifier = Modifier
                            .padding(6.dp)
                            .clip(RoundedCornerShape(4.dp))
                            .background(Color.Black.copy(alpha = 0.55f))
                            .padding(horizontal = 6.dp, vertical = 2.dp),
                    ) {
                        Text(
                            text = tile.displayName,
                            style = MaterialTheme.typography.labelSmall,
                            color = Color.White,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                }
                // Resolution / frame rate pill (bottom-right), the same
                // readout the single player shows, fading with the tile
                // chrome. A single tile runs the full player chrome, which
                // carries its own pill (Logan 2026-11-04: tiles showed none).
                val tileFormatBadge = com.aeriotv.android.feature.player
                    .rememberVideoFormatBadge(tilePlayer, tile.id)
                // The pipeline pill ("ExoPlayer · TS") sits to its left, the
                // same wording and capsule as the single player's readout
                // (Logan 2026-11-04: tiles showed only the format pill).
                val tilePipeline = rememberTilePipelineLabel(tilePlayer)
                androidx.compose.animation.AnimatedVisibility(
                    visible = chromeVisible && !singleTile &&
                        (tileFormatBadge != null || tilePipeline != null),
                    enter = androidx.compose.animation.fadeIn(),
                    exit = androidx.compose.animation.fadeOut(),
                    // Above the picture's bottom inset (the lowest 22%):
                    // tickers and lower thirds fill it; the pill sat on ESPN2's
                    // ticker (tvOS review 2026-11-05, Apple parity).
                    // Apple MultiviewTileView.formatPill: 8 pt from the side,
                    // max(8 pt, 22 percent) from the bottom, 6 pt between the
                    // two pills (halved for the 960 dp canvas).
                    modifier = Modifier.align(Alignment.TopEnd)
                        .fillMaxHeight(0.78f)
                        .wrapContentHeight(Alignment.Bottom)
                        .padding(horizontal = 4.dp, vertical = 4.dp),
                ) {
                    // Apple TV draws the tile pills at 14 pt on the 1920 pt
                    // canvas (formatPillSize), 7 sp on the 960 dp one; the
                    // Streamer drew them at 12 sp, 1.7 times Apple's size
                    // (Logan 2026-11-06: "they don't look as nice as Apple
                    // TV"). iPad 12 and iPhone 10 stay.
                    val pillSize = if (com.aeriotv.android.ui.settings.rememberIsTvDevice()) 7.sp
                    else if (LocalConfiguration.current.smallestScreenWidthDp >= 600) 12.sp else 10.sp
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(3.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (tilePipeline != null) {
                            MultiviewTilePill(text = tilePipeline, fontSize = pillSize)
                        }
                        if (tileFormatBadge != null) {
                            MultiviewTilePill(text = tileFormatBadge, fontSize = pillSize)
                        }
                    }
                }
                // Audio-focus indicator. centerIcon mode shows the speaker icon over
                // the active tile while the chrome is visible. grayPersistent and
                // themeFading are border-only, handled above on the outer Box.
                if (showCenterIcon) {
                    Icon(
                        imageVector = Icons.Filled.VolumeUp,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary.copy(alpha = 0.85f),
                        modifier = Modifier
                            .align(Alignment.Center)
                            .size(48.dp),
                    )
                }
            }
        }
    }
}

/**
 * Channel logo overlay for a Multiview tile. Draws inside the tile in the
 * chosen corner of the VIDEO rect (aspect fit of [videoAspect], else 16:9,
 * inside the tile) with an 8dp inset. The logo is measured by its OPAQUE
 * bounding box (alpha scan, cached per URL) and only that region is drawn.
 * With a = cropW / cropH and h = video height x [sizePercent] minus the
 * backdrop padding: height = h x clamp(sqrt(3 / a), 1, 2), width = height x a,
 * width capped at 4h and at half the video width (height follows the cap).
 * A 3:1 or wider logo stays h tall, a square one is 1.73h, a tall one 2h.
 * Until the crop is known the aspect is assumed 3:1. Drawn on the same black
 * 55 percent rounded backdrop as the name
 * badge. Not focusable and not clickable, so taps and D-pad focus go to the
 * tile as before. Loaded through Coil's singleton loader (same loader and
 * cache as the guide).
 */
@Composable
private fun TileChannelLogo(
    url: String,
    position: String,
    sizePercent: Int,
    videoAspect: Float,
    avoidNameBadge: Boolean,
) {
    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val aspect = if (videoAspect > 0f) videoAspect else 16f / 9f
        val tileAspect = if (maxHeight.value > 0f) maxWidth.value / maxHeight.value else aspect
        val videoW = if (tileAspect > aspect) maxHeight * aspect else maxWidth
        val videoH = if (tileAspect > aspect) maxHeight else maxWidth / aspect
        // Backdrop padding is 4dp per side; h excludes it (old footprint).
        val h = (videoH * (sizePercent.coerceIn(5, 25) / 100f) - 8.dp).coerceAtLeast(1.dp)
        var decoded by remember(url) { mutableStateOf<android.graphics.Bitmap?>(null) }
        var crop by remember(url) { mutableStateOf(TileLogoCrop.cache.get(url)) }
        val c = crop
        val a = if (c != null && c.width() > 0 && c.height() > 0) {
            c.width().toFloat() / c.height().toFloat()
        } else 3f
        var logoH = h * kotlin.math.sqrt(3f / a).coerceIn(1f, 2f)
        var logoW = logoH * a
        val maxW = minOf(h * 4f, videoW * 0.5f - 8.dp)
        if (logoW > maxW) {
            logoW = maxW
            logoH = maxW / a
        }
        val alignment = when (position) {
            "top_right" -> Alignment.TopEnd
            "bottom_left" -> Alignment.BottomStart
            "bottom_right" -> Alignment.BottomEnd
            else -> Alignment.TopStart
        }
        // Name badge is ~labelSmall + 2x2dp padding + 6dp inset (about 28dp).
        val topShift by androidx.compose.animation.core.animateDpAsState(
            targetValue = if (alignment == Alignment.TopStart && avoidNameBadge) 28.dp else 0.dp,
            animationSpec = androidx.compose.animation.core.tween(350),
            label = "tileLogoShift",
        )
        Box(
            modifier = Modifier
                .align(Alignment.Center)
                .size(videoW, videoH),
        ) {
        Box(
            modifier = Modifier
                .align(alignment)
                .padding(8.dp)
                .offset(y = topShift)
                .clip(RoundedCornerShape(4.dp))
                .background(Color.Black.copy(alpha = 0.55f))
                .padding(4.dp),
        ) {
            val loader = coil3.compose.rememberAsyncImagePainter(
                model = url,
                onSuccess = { state ->
                    val bmp = TileLogoCrop.softwareBitmap(state.result.image)
                    if (bmp != null) {
                        decoded = bmp
                        val r = TileLogoCrop.cache.get(url)
                            ?: TileLogoCrop.opaqueBounds(bmp).also { TileLogoCrop.cache.put(url, it) }
                        crop = r
                    }
                },
            )
            val bmp = decoded
            val painter = if (bmp != null && c != null && c.width() > 0 && c.height() > 0) {
                remember(bmp, c) {
                    androidx.compose.ui.graphics.painter.BitmapPainter(
                        bmp.asImageBitmap(),
                        srcOffset = androidx.compose.ui.unit.IntOffset(c.left, c.top),
                        srcSize = androidx.compose.ui.unit.IntSize(c.width(), c.height()),
                    )
                }
            } else loader
            androidx.compose.foundation.Image(
                painter = painter,
                contentDescription = null,
                contentScale = androidx.compose.ui.layout.ContentScale.Fit,
                modifier = Modifier.size(logoW, logoH),
            )
        }
        }
    }
}

/** Opaque-bounds measurement for Multiview channel logos, cached per URL. */
internal object TileLogoCrop {
    val cache = android.util.LruCache<String, android.graphics.Rect>(64)

    /** Software ARGB copy of a Coil image (hardware bitmaps cannot be read). */
    fun softwareBitmap(image: coil3.Image): android.graphics.Bitmap? {
        val raw = runCatching { image.toBitmap() }.getOrNull() ?: return null
        return if (raw.config == android.graphics.Bitmap.Config.HARDWARE) {
            raw.copy(android.graphics.Bitmap.Config.ARGB_8888, false)
        } else raw
    }

    /** Alpha bounding rect, scanned on a 4 px grid; full canvas if nothing is opaque. */
    fun opaqueBounds(bmp: android.graphics.Bitmap): android.graphics.Rect {
        val w = bmp.width
        val hh = bmp.height
        if (w <= 0 || hh <= 0) return android.graphics.Rect(0, 0, w, hh)
        val step = 4
        var minX = w; var minY = hh; var maxX = -1; var maxY = -1
        val row = IntArray(w)
        var y = 0
        while (y < hh) {
            bmp.getPixels(row, 0, w, 0, y, w, 1)
            var x = 0
            while (x < w) {
                if ((row[x] ushr 24) > 8) {
                    if (x < minX) minX = x
                    if (x > maxX) maxX = x
                    if (y < minY) minY = y
                    if (y > maxY) maxY = y
                }
                x += step
            }
            y += step
        }
        if (maxX < 0) return android.graphics.Rect(0, 0, w, hh)
        // Widen by one stride so the grid never clips an edge.
        return android.graphics.Rect(
            (minX - step + 1).coerceAtLeast(0),
            (minY - step + 1).coerceAtLeast(0),
            (maxX + step).coerceAtMost(w),
            (maxY + step).coerceAtMost(hh),
        )
    }
}

/**
 * A Multiview tile's Playback Problem line for [error]: the plain
 * [com.aeriotv.android.core.playback.PlaybackFailureCopy] sentence ("channel"
 * for a live tile, "title" for on demand and recordings) with its action.
 * Never the raw player error, which can carry the server's address; the raw
 * detail is logged here with its category. The tile has a Retry button, not
 * Retry Now, so a catch-up action never applies.
 */
private fun tileFailureText(
    error: PlaybackException,
    live: Boolean,
    context: android.content.Context,
    channelName: String,
): String {
    val httpStatus = com.aeriotv.android.core.playback.Dispatcharr503.findInvalidResponseCode(error)?.responseCode
    val category = com.aeriotv.android.core.playback.PlaybackFailureCopy.classify(
        errorCode = error.errorCode,
        cause = error,
        httpStatus = httpStatus,
        serverReason = null,
        noData = false,
        online = com.aeriotv.android.core.playback.AerioExoPlayerHolder.deviceOnline(context),
    )
    Log.w(
        TAG,
        "[FAILURE] tile $channelName ${error.errorCodeName}: " +
            "${com.aeriotv.android.core.debug.LogSanitizer.maskNetworkText(error.cause?.message)} " +
            "category=$category http=${httpStatus ?: "-"}",
    )
    return com.aeriotv.android.core.playback.PlaybackFailureCopy.text(
        category,
        if (live) com.aeriotv.android.core.playback.FailureNoun.CHANNEL
        else com.aeriotv.android.core.playback.FailureNoun.TITLE,
        httpStatus,
        hasRetryControl = false,
    )
}

/**
 * The line for a live tile whose loader has delivered nothing through two
 * stall re-primes in a row: no data from the server, or this device is
 * offline. Logged as a `[FAILURE]` line like a player error.
 */
private fun tileStallFailureText(context: android.content.Context, channelName: String, stalledMs: Long): String {
    val category = com.aeriotv.android.core.playback.PlaybackFailureCopy.classify(
        errorCode = null,
        cause = null,
        httpStatus = null,
        serverReason = null,
        noData = true,
        online = com.aeriotv.android.core.playback.AerioExoPlayerHolder.deviceOnline(context),
    )
    Log.w(TAG, "[FAILURE] tile $channelName no data after two stall re-primes (${stalledMs}ms) category=$category")
    return com.aeriotv.android.core.playback.PlaybackFailureCopy.text(
        category,
        com.aeriotv.android.core.playback.FailureNoun.CHANNEL,
        hasRetryControl = false,
    )
}

/**
 * Per-tile Media3 ExoPlayer + PlayerView. Direct counterpart of the
 * libmpv tile we deleted (task #63).
 *
 * Lifetime: factory builds one ExoPlayer per tile. update() handles
 * channel swap (setMediaItem on the same player -- no rebuild),
 * audio-focus changes (volume), and paused flag (playWhenReady).
 * onRelease releases the player.
 *
 * Audio strategy: libmpv used `mute` because `aid=no` didn't survive
 * the async file-load. Media3 exposes a direct `volume` (0f..1f) on
 * Player that applies immediately and persists across setMediaItem,
 * so the two-knob libmpv dance collapses to one knob here.
 *
 * Resource budget: each tile is one ExoPlayer = one MediaCodec
 * instance + one AudioRenderer. The Streamer (MediaTek, modest 32-bit
 * SoC) caps at ~8 concurrent MediaCodec instances; the existing
 * Multiview UI already exposes N=1..9 tiles. If we hit
 * MediaCodec.CONFIGURE_ERROR / INSUFFICIENT_RESOURCE we surface
 * the failure via the player's Listener; the existing N-aware audio
 * strategy + thermal/soft-limit/OOM guards (task #35) still apply.
 */
@OptIn(UnstableApi::class)
@Composable
private fun ExoTile(
    tile: MultiviewTile,
    // Grid-level headers used by LIVE tiles; VOD/DVR tiles carry their own.
    gridHeaders: Map<String, String>,
    cachingMs: Int,
    isAudioFocused: Boolean,
    paused: Boolean,
    // Hoists the tile's player handle to the screen (per-tile track sheets).
    // Called with the player once from factory, with null from onRelease.
    onPlayer: (ExoPlayer?) -> Unit,
    // Surround sound passthrough pref at player-build time (see aerioRenderersFactory).
    audioPassthrough: Boolean,
    // Phase 3: VOD-tile periodic save (same store as the single VOD player).
    watchVm: com.aeriotv.android.feature.watchprogress.WatchProgressViewModel,
    // Phase 3: fired once a VOD tile reaches end-of-file.
    onFinished: () -> Unit,
    // True while the tile shows a reconnecting status, the Playback Problem
    // card, or a limit notice; the tile keeps its name badge up meanwhile.
    onIssue: (Boolean) -> Unit,
    retainedVm: com.aeriotv.android.feature.livetv.RetainedChannelsViewModel = hiltViewModel(),
) {
    val url = tile.resolvedUrl
    val channelName = tile.displayName
    // A Move Tile swap re-points this positional tile in place; the factory's
    // TileStats runnable must log the CURRENT channel, not the one the tile
    // opened with (the 2026-10-10 freeze log had every swapped tile's stats
    // under the other tile's name).
    val channelNameNow = androidx.compose.runtime.rememberUpdatedState(channelName)
    // Live tiles use the grid's headers; VOD/DVR carry their own per-tile auth.
    val headers = if (tile.kind == TileKind.Live) gridHeaders else tile.httpHeaders
    val isVod = tile.kind == TileKind.Vod
    val currentUrlRef = remember { mutableStateOf("") }
    val playerRef = remember { mutableStateOf<ExoPlayer?>(null) }
    // Developer Force HLS: the tile gets the main player's HLS treatment
    // (load profile, per-channel target, warm join, trough ramp).
    // Read so a tile recomposes once its host is learned as server HLS.
    @Suppress("UNUSED_VARIABLE")
    val serverHlsVersion = com.aeriotv.android.core.playback.ForceHls.serverHlsVersion.intValue
    val forcedHlsTile = tile.kind == TileKind.Live && (
        com.aeriotv.android.core.playback.ForceHls.isForcedHlsUrl(url) ||
            ((com.aeriotv.android.core.playback.ForceHls.enabled ||
                com.aeriotv.android.core.playback.ForceHls.isServerHlsHost(url)) &&
                com.aeriotv.android.core.playback.ForceHls.isDispatcharrLive(url))
        )
    val forceHlsTargetMs = remember(tile.id, url) {
        com.aeriotv.android.core.playback.ForceHls.liveOffsetLookup(
            com.aeriotv.android.core.playback.ForceHls.channelKeyFor(url),
        )
    }
    val forceHlsCushion = remember(tile.id) { com.aeriotv.android.core.playback.ForceHlsCushion(channelName) }
    // Developer Force HLS: one Dispatcharr HLS session per tile (live only).
    val forceHlsTile = remember(tile.id) {
        val ua = "AerioTV/${com.aeriotv.android.BuildConfig.VERSION_NAME} (Android; ${android.os.Build.MODEL})"
        val hdrs = if (headers.keys.any { it.equals("User-Agent", ignoreCase = true) }) headers
        else headers + ("User-Agent" to ua)
        com.aeriotv.android.core.playback.ForceHlsTileSession(channelName, hdrs)
    }
    val statsStopRef = remember { mutableStateOf<java.util.concurrent.atomic.AtomicBoolean?>(null) }
    val audioGateRef = remember { mutableStateOf<com.aeriotv.android.core.playback.TileAudioGate?>(null) }
    // Live tile connections, closed on swap / re-prime / release (see TileLiveCalls).
    val liveCalls = remember { TileLiveCalls() }
    // Once-only resume seek guard (first STATE_READY for a VOD tile).
    val didResumeRef = remember(tile.id) { mutableStateOf(false) }
    // A channel kept live in the background (Keep Recent Channels Live) holds
    // one of the server's stream slots; opening the same channel as a tile
    // then gets HTTP 503 and the tile never starts (Logan 2026-09-02, ESPN HD).
    // Release the retained buffer first; the tile's own connection replaces it.
    LaunchedEffect(tile.id) {
        if (tile.kind == com.aeriotv.android.feature.multiview.TileKind.Live) retainedVm.stop(tile.id)
    }
    // Task #150 (iOS parity): per-tile playback-error overlay. Set when the
    // bounded re-prepare gives up (or the format is unplayable); cleared by
    // STATE_READY. The retry lambda is hoisted out of the AndroidView
    // factory so the overlay's Retry button can re-prime with the factory's
    // header-aware DataSource.
    val tileError = remember { mutableStateOf<String?>(null) }
    // Dispatcharr connection-limit refusal on this tile (exact server signal,
    // Direct Connect only): static notice with Retry, no auto-reconnect.
    val tileLimit = remember { mutableStateOf<com.aeriotv.android.core.playback.DispatcharrConnectionLimit.Notice?>(null) }
    val tileRetryRef = remember { mutableStateOf<(() -> Unit)?>(null) }
    // The fast internal re-prepare ladder below (3 attempts, 5 s cooldown)
    // is running. Device run 2026-12-09 (Z Fold 5, offline): the tile drew
    // nothing for those 15 to 17 s, plain black, before the Playback Problem
    // card; it now shows the tile's "Reconnecting..." status. Cleared by
    // READY and by a channel change.
    val tileReprimeRetrying = remember { mutableStateOf(false) }
    LaunchedEffect(url) { tileReprimeRetrying.value = false }
    // Main-thread scope for the clean-end wait (verification + backoff); the
    // tile's player is main-thread confined like the live holder's.
    // Wall clock (epoch seconds) at which this tile's current live connection
    // opened, so the session check can tell a NEWER session elsewhere from ours.
    val tileTuneWall = remember { doubleArrayOf(System.currentTimeMillis() / 1000.0) }
    // Clean end of a live tile (Dispatcharr ended this client): [0] = when the
    // last clean-end reconnect opened, [1] = the streak (1 = reconnect now,
    // then 5 s / 15 s / 30 s / 60 s), [2] = 1 while a reconnect is waiting.
    // Reset by Retry, by a swap, and by 60 s of healthy playback.
    // [3] = clean ends in a row whose session delivered under 256 KB.
    val tileCleanEnd = remember { longArrayOf(0L, 0L, 0L, 0L) }
    // Rate-limit waits spent on this tile (StreamGate): [0] count; reset when
    // the tile plays again.
    val tileRateWaits = remember { intArrayOf(0) }
    // Stall re-primes in a row without reaching READY: [0]. The second shows
    // the Playback Problem card instead of re-priming silently again.
    val tileStallReprimes = remember { intArrayOf(0) }
    val tileContext = androidx.compose.ui.platform.LocalContext.current
    val tileRetrySerial = remember { mutableIntStateOf(0) }
    // Live tile stream walk and 503 handling (Apple TSHLSRemuxer tile
    // parity): the player's LiveStreamFailover, one per tile, walking on the
    // tile's own connection through the screen's hooks.
    val failoverScope = remember {
        kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Main.immediate + kotlinx.coroutines.SupervisorJob())
    }
    val failover = remember {
        com.aeriotv.android.core.playback.LiveStreamFailover(failoverScope, surface = "tile")
            .also { it.hooks = MultiviewTileFailover.tileHooks }
    }
    val failoverStatus by failover.statusText.collectAsState()
    // [0] "Channel is stopping" same-url retries, [1] ms waited on them,
    // [2] when this tile last released its own connection (elapsed ms),
    // [3] standing retries, [4] tune serial (a pending timer from an older
    // tune is dropped), [5] 1 while the current prime has had no byte.
    // Reset by a channel change; [0], [1] and [3] also by steady playback.
    val tile503 = remember { longArrayOf(0L, 0L, 0L, 0L, 0L, 0L) }
    val tileServerReason = remember { mutableStateOf<String?>(null) }
    // Whether tileServerReason came from the 503's JSON `error` field (a raw
    // body is never shown on screen).
    val tileServerReasonFromField = remember { booleanArrayOf(true) }
    val liveTileIdRef = remember { mutableStateOf(if (tile.kind == TileKind.Live) tile.id else null) }
    DisposableEffect(Unit) {
        onDispose {
            failover.onWalkOutcome = null
            failover.resetWalk()
            failoverScope.coroutineContext[kotlinx.coroutines.Job]?.cancel()
        }
    }
    // Always-on playback tracer (tag AerioTrace), one per tile. The "press"
    // is the tune that opened this tile, so press->firstFrame measures a
    // multiview tile start the same way the live holder measures a zap.
    val tracer = remember {
        com.aeriotv.android.core.playback.PlaybackTracer().also { it.markPress(channelName) }
    }
    val traceKind = when (tile.kind) {
        TileKind.Vod -> "vod"
        TileKind.Dvr -> "dvr"
        else -> "live"
    }
    Box(modifier = Modifier.fillMaxSize()) {
    AndroidView(
        modifier = Modifier.fillMaxSize(),
        factory = { ctx ->
            // LoadControl by kind. LIVE keeps the 5s-floor live control (a
            // tile that dipped used to stall again immediately once N tiles
            // shared bandwidth). VOD/DVR use the single VOD player's shape
            // (VODPlayerScreen.kt: 15s/50s/2s/5s) for smoother seeking and
            // fewer rebuffers across a long title.
            val loadControl = if (isVod) {
                DefaultLoadControl.Builder()
                    .setBufferDurationsMs(15_000, 50_000, 2_000, 5_000)
                    .build()
            } else if (forcedHlsTile) {
                // Developer Force HLS: the main player's HLS profile. Start on
                // one Dispatcharr burst plus margin; resume after a rebuffer
                // only once a full target offset is buffered again.
                val holder = com.aeriotv.android.core.playback.AerioExoPlayerHolder
                val rebufferMs = forceHlsTargetMs
                val minMs = maxOf(holder.FORCE_HLS_MIN_BUFFER_MS, rebufferMs)
                Log.i(
                    "AerioTV",
                    "[FORCE-HLS] tile $channelName start gate ${holder.FORCE_HLS_START_GATE_MS} ms, " +
                        "min $minMs ms, max ${minMs * 2} ms, rebuffer gate $rebufferMs ms",
                )
                DefaultLoadControl.Builder()
                    .setBufferDurationsMs(minMs, minMs * 2, holder.FORCE_HLS_START_GATE_MS, rebufferMs)
                    .setPrioritizeTimeOverSizeThresholds(true)
                    .build()
            } else {
                // Logan 2026-10-10 (mv5min.log, Streamer): a live tile stalled
                // 6 times in 5 min, each time its buffer drained to ~120 ms,
                // because Dispatcharr sends in 8 to 9.5 s bursts and the tile
                // kept 5 s and resumed on 3 s. Same rule as the composite cast
                // tiles (MultiviewCompositor TILE_*_BUFFER_MS, cf285e3f): keep
                // and resume on a full burst gap (10 s). Max 20 s (not the
                // composite's 30 s) bounds memory with 4+ tiles on the
                // Streamer: about 20 MB a tile at 8 Mbps. Start stays short so
                // opening a tile is not gated on 10 s; Apple tvOS tiles get the
                // same cushion from their live join offset (TSHLSRemuxer
                // [AVP-MV] offset, 3x target duration plus the stream buffer).
                val minBufferMs = maxOf(LIVE_TILE_MIN_BUFFER_MS, cachingMs)
                DefaultLoadControl.Builder()
                    .setBufferDurationsMs(
                        minBufferMs,
                        maxOf(LIVE_TILE_MAX_BUFFER_MS, minBufferMs),
                        LIVE_TILE_START_BUFFER_MS,
                        LIVE_TILE_REBUFFER_MS,
                    )
                    .setPrioritizeTimeOverSizeThresholds(true)
                    .build()
            }
            // Send a real player UA (parity with live path); some panels
            // reject the platform "Dalvik/..." default.
            val tileUserAgent = "AerioTV/${com.aeriotv.android.BuildConfig.VERSION_NAME} (Android; ${android.os.Build.MODEL})"
            // OkHttp under the shared sign-in redirect rule (PlaybackHttp); a
            // User-Agent header wins over tileUserAgent.
            val httpFactory = com.aeriotv.android.core.playback.PlaybackHttp.factory(headers, tileUserAgent)
            // VOD/DVR: wrap the header-aware HTTP factory in
            // DefaultDataSource.Factory so a completed-recording file:// URL
            // resolves through FileDataSource (a bare HTTP factory cannot open
            // file://, cf VODPlayerScreen.kt). LIVE gets a fresh tracked
            // OkHttp factory per source (same headers, UA and 30 s timeouts)
            // so a superseded source's socket can be closed, + TsExtractor
            // routing. Call only inside liveCalls.setSource.
            // Byte-flow accounting for the [FEED] heartbeat. Pass-through
            // only; it counts bytes and changes nothing about the transfer.
            val vodDataSourceFactory: androidx.media3.datasource.DataSource.Factory? =
                if (isVod || tile.kind == TileKind.Dvr) {
                    tracer.wrapDataSourceFactory(DefaultDataSource.Factory(ctx, com.aeriotv.android.core.playback.StreamGate.Factory(httpFactory, headers)))
                } else {
                    null
                }
            val dataSourceFactory: () -> androidx.media3.datasource.DataSource.Factory = {
                vodDataSourceFactory
                    ?: tracer.wrapDataSourceFactory(
                        com.aeriotv.android.core.playback.ServerHlsGuard.Factory(
                            // A tune that can walk keeps its ingest open across the
                            // whole walk (Apple 5267c55, 134 s); the silent-start
                            // deadline owns the silence.
                            forceHlsTile.wrap(
                                liveCalls.newFactory(
                                    headers,
                                    tileUserAgent,
                                    if (failover.canWalk(liveTileIdRef.value)) {
                                        com.aeriotv.android.core.playback.LiveStreamFailover.WALK_INGEST_TIMEOUT_MS.toInt()
                                    } else {
                                        30_000
                                    },
                                ),
                            ),
                        ),
                    )
            }
            // Tiles decode audio to PCM (no passthrough): PCM AudioTracks are
            // mixed by the platform in any number, so every tile can keep its
            // audio track selected and focus changes are a volume flip. The
            // passthrough setting still governs the fullscreen player.
            // A/B hook (dev only, 2026-09-02): `adb shell setprop debug.aerio.tile_audio track`
            // restores the old track-disable strategy for a same-channels comparison.
            val audioStrategy = tileAudioStrategy()
            val legacyTrackAudio = audioStrategy == "track"
            val audioGate = if (audioStrategy == "gate") com.aeriotv.android.core.playback.TileAudioGate(initiallyMuted = !isAudioFocused) else null
            audioGateRef.value = audioGate
            val renderersFactory =
                com.aeriotv.android.core.playback.aerioRenderersFactory(
                    ctx,
                    audioPassthrough = legacyTrackAudio && audioPassthrough,
                    tileAudioGate = audioGate,
                )
            // Route raw .ts / /proxy/ts via TsExtractor like the Live
            // TV holder; HLS via HlsMediaSource; everything else via
            // the default factory. Same routing logic as
            // AerioExoPlayerHolder.buildMediaSource. The factory is
            // constructed per-prepare in buildTileMediaSource below
            // rather than being passed as a top-level MediaSource.Factory,
            // because we route by URL shape at call time.
            val statsStoppedRef = java.util.concurrent.atomic.AtomicBoolean(false)
            statsStopRef.value = statsStoppedRef
            val player = ExoPlayer.Builder(ctx)
                .setRenderersFactory(renderersFactory)
                .setLoadControl(loadControl)
                .setHandleAudioBecomingNoisy(false) // tile is muted-by-default; don't react
                // Event-driven playback loop instead of the fixed 10ms
                // doSomeWork cadence; up to 9 busy-scheduling loops are
                // measurable on a TV SoC. Tiles only, not the main holder.
                .experimentalSetDynamicSchedulingEnabled(true)
                .build()
                .apply {
                    // Always-on tune/stall/feed tracer (tag AerioTrace).
                    addAnalyticsListener(tracer.analyticsListener)
                    tracer.tracedPlayer = this
                    // Per-frame render cadence for the [PERF] line: tiles never
                    // installed it, so every tile logged render=0.0fps.
                    setVideoFrameMetadataListener(tracer.frameMetadataListener())
                    // jonzey231/AerioTV-Android#168: Media3's default
                    // (ONLY_IF_SEAMLESS) votes a refresh rate on the tile's
                    // SurfaceView. With Match Frame Rate Off the app votes
                    // nothing; Follow System Setting and Always keep the
                    // default. Read at tile creation.
                    if (!com.aeriotv.android.feature.player.DisplayFrameRateMatcher.userMatchEnabled) {
                        setVideoChangeFrameRateStrategy(C.VIDEO_CHANGE_FRAME_RATE_STRATEGY_OFF)
                    }
                    // Audio focus is a VOLUME flip, never a track toggle
                    // (Logan 2026-09-02: switching the focused tile froze the
                    // stream for a moment). Disabling/enabling the audio track
                    // makes ExoPlayer rebuild the audio renderer and hand the
                    // playback clock to the new audio sink, which stalls video
                    // until audio catches up. With PCM tiles (see the renderers
                    // factory above) every tile keeps its audio track selected
                    // and only the focused one is audible. The old sink-limit
                    // failure ("Audio sink error" with 4 passthrough AC-3 sinks)
                    // is handled by the listener below: a tile whose audio sink
                    // fails falls back to a disabled audio track.
                    volume = if (audioStrategy == "pcm" && !isAudioFocused) 0f else 1f
                    if (legacyTrackAudio) {
                        trackSelectionParameters = trackSelectionParameters
                            .buildUpon()
                            .setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, !isAudioFocused)
                            .build()
                        volume = 1f
                    }
                    playWhenReady = !paused
                    // Per-tile render statistics every 10 s from the decoder
                    // counters: dropped frames and the average frame processing
                    // offset (how early/late frames are released; a judder
                    // proxy). INFO so release builds report it.
                    val statsHandler = android.os.Handler(android.os.Looper.getMainLooper())
                    val statsStopped = statsStoppedRef
                    val statsPlayer = this
                    statsHandler.postDelayed(object : Runnable {
                        private var lastDropped = 0
                        private var lastRendered = 0
                        private var lastOffsetUs = 0L
                        private var lastOffsetCount = 0
                        override fun run() {
                            val c = statsPlayer.videoDecoderCounters
                            if (c != null) {
                                c.ensureUpdated()
                                val dropped = c.droppedBufferCount - lastDropped
                                val rendered = c.renderedOutputBufferCount - lastRendered
                                val offUs = c.totalVideoFrameProcessingOffsetUs - lastOffsetUs
                                val offN = c.videoFrameProcessingOffsetCount - lastOffsetCount
                                lastDropped = c.droppedBufferCount; lastRendered = c.renderedOutputBufferCount
                                lastOffsetUs = c.totalVideoFrameProcessingOffsetUs; lastOffsetCount = c.videoFrameProcessingOffsetCount
                                val avgMs = if (offN > 0) offUs / offN / 1000.0 else 0.0
                                Log.i("TileStats", "${channelNameNow.value} audio=$audioStrategy dropped=$dropped frames=$rendered avgOffsetMs=${"%.1f".format(avgMs)} maxConsecDrop=${c.maxConsecutiveDroppedBufferCount}")
                            }
                            if (!statsStopped.get()) statsHandler.postDelayed(this, 10_000L)
                        }
                    }, 10_000L)
                }
            playerRef.value = player
            onPlayer(player)
            MultiviewTilePlayers.register(player)
            com.aeriotv.android.core.playback.PlaybackActivityTracker.playerCreated()

            // ---- Live tile stream walk and 503 handling (Apple tile parity) ----
            // Bytes feed the silent-start deadline exactly as the live holder's
            // tracer does (AerioExoPlayerHolder onFirstByte / onByteActivity).
            tracer.onFirstByte = {
                tile503[5] = 0L
                failover.noteFirstByte()
            }
            tracer.onByteActivity = { failover.noteBytes() }
            failover.isTuneActive = { id ->
                liveTileIdRef.value == id && tileError.value == null && tileLimit.value == null &&
                    playerRef.value?.let { it.playbackState != Player.STATE_IDLE } == true
            }
            // A 503 stops the tile on purpose before walking: that is not the
            // tune going away (Apple 6c5b9c2).
            failover.isTuneWanted = { id ->
                liveTileIdRef.value == id && tileError.value == null && tileLimit.value == null &&
                    playerRef.value != null
            }
            // Arm the walk for the prime that just started. An internal re-prime
            // keeps the status line it was showing until the first byte.
            fun armLiveTune(userInitiated: Boolean) {
                val id = liveTileIdRef.value ?: return
                tile503[5] = 1L
                val keep = failover.statusText.value
                failover.onLiveTune(id, channelNameNow.value, userInitiated)
                if (!userInitiated && keep != null) failover.publishServerStatus(keep)
            }
            // The tile re-opened its own channel: a "Channel is stopping" now is
            // this tile's previous session draining (Apple 65c0663).
            fun noteLiveReprime(userInitiated: Boolean) {
                if (liveTileIdRef.value == null) return
                tile503[2] = android.os.SystemClock.elapsedRealtime()
                armLiveTune(userInitiated)
            }
            // A delayed step of this tune; dropped when the tile is gone or
            // the channel changed meanwhile.
            fun scheduleLive(delayMs: Long, what: String, block: () -> Unit) {
                val serial = tile503[4]
                failoverScope.launch {
                    kotlinx.coroutines.delay(delayMs)
                    if (serial != tile503[4] || playerRef.value == null || currentUrlRef.value.isBlank()) {
                        Log.i(TAG, "[RECOVER] tile ${channelNameNow.value} $what dropped (tile gone or channel changed)")
                        return@launch
                    }
                    block()
                }
            }
            fun reprimeLive(why: String) {
                val p = playerRef.value ?: return
                val u = currentUrlRef.value
                if (u.isBlank()) return
                liveCalls.setSource(p) { buildTileMediaSource(u, dataSourceFactory()) }
                tracer.recover(why)
                tracer.markTuneStart(channelNameNow.value, traceKind)
                p.prepare()
                p.playWhenReady = !paused
                armLiveTune(userInitiated = false)
            }
            // Apple scheduleStandingRetry: 15 s, 30 s, then every 60 s, quoting
            // the server when it said something.
            fun standingRetry(reason: String) {
                tile503[3] += 1
                val n = tile503[3].toInt()
                val delayMs = com.aeriotv.android.core.playback.TileLive503Policy.standingRetryDelayMs(n)
                failover.disarm()
                liveCalls.stop(player)
                failover.showServerStatus(tileServerReason.value, "Reconnecting...", tileServerReasonFromField[0])
                Log.i(TAG, "[RECOVER] tile ${channelNameNow.value} standing retry #$n in ${delayMs}ms ($reason)")
                scheduleLive(delayMs, "standing retry") { reprimeLive("tile standing retry #$n") }
            }
            failover.onWalkOutcome = { from503, outcome ->
                when {
                    // The 503 had no connection to keep: start a fresh pipeline
                    // on the stream the server just switched to.
                    from503 && outcome == com.aeriotv.android.core.playback.LiveStreamFailover.WalkOutcome.SWITCHED ->
                        scheduleLive(com.aeriotv.android.core.playback.TileLive503Policy.POST_SWITCH_RESTART_MS, "post-switch start") {
                            reprimeLive("tile 503 walk step")
                        }
                    from503 || outcome == com.aeriotv.android.core.playback.LiveStreamFailover.WalkOutcome.EXHAUSTED ->
                        standingRetry("walk ${outcome.name.lowercase()}")
                }
            }
            // An explained Dispatcharr 503, parsed exactly as the live holder
            // parses it ([Dispatcharr503]); the tile's recovery is Apple's tile.
            fun handleTile503(info: com.aeriotv.android.core.playback.Dispatcharr503.Info) {
                if (liveTileIdRef.value == null) return
                tileServerReason.value = info.reason
                tileServerReasonFromField[0] = info.fromErrorField
                val now = android.os.SystemClock.elapsedRealtime()
                when (
                    val a = com.aeriotv.android.core.playback.TileLive503Policy.decide(
                        info, tile503[0].toInt(), tile503[1], tile503[2], now,
                    )
                ) {
                    is com.aeriotv.android.core.playback.TileLive503Policy.Action.SameUrlRetry -> {
                        tile503[0] = a.attempt.toLong()
                        tile503[1] = a.waitedMs
                        Log.i(
                            TAG,
                            "[RECOVER] tile ${channelNameNow.value} 503 reason=\"${info.reason}\"; same-URL retry " +
                                "${a.attempt} in ${a.delayMs}ms (server retryAfter=${info.retryAfterMs}ms, " +
                                "waited ${a.waitedMs}ms of ${a.budgetMs}ms" +
                                (if (a.drainingOwn) ", draining this tile's own previous session" else "") + ")",
                        )
                        failover.disarm()
                        liveCalls.stop(player)
                        failover.publishServerStatus("Reconnecting...")
                        scheduleLive(a.delayMs, "channel-stopping retry") {
                            reprimeLive("tile 503 stopping retry ${a.attempt}")
                        }
                    }
                    com.aeriotv.android.core.playback.TileLive503Policy.Action.Walk -> {
                        // No connection is open (the response WAS the failure);
                        // the walk's outcome restarts the pipeline or falls to
                        // the standing retry.
                        liveCalls.stop(player)
                        failover.onServer503(info.reason, info.fromErrorField)
                    }
                    com.aeriotv.android.core.playback.TileLive503Policy.Action.StandingRetry -> {
                        Log.i(
                            TAG,
                            "[FAILOVER] 503 reason=\"${info.reason}\" after this tile's own release; " +
                                "no stream walk, standing retry channel=${channelNameNow.value}",
                        )
                        standingRetry("503 ${info.reason}")
                    }
                }
            }

            // Bounded re-prepare on fatal error, copying the cooldown shape
            // of AerioExoPlayerHolder.forceReload (5s cooldown, 3 attempts,
            // counter reset on recovery). Without it a tile hitting an HTTP
            // error or MediaCodec INSUFFICIENT_RESOURCE freezes silently for
            // the rest of the session. STATE_READY (VOD) also drives the
            // one-shot resume seek; STATE_ENDED on a VOD tile fires onFinished.
            player.addListener(object : Player.Listener {
                private var lastRetryAtMs = 0L
                private var consecutiveRetries = 0
                // An error inside the 5 s cooldown is waiting for it to end.
                private var cooldownErrorPending = false

                // The tracer's AnalyticsListener does not observe first frame,
                // so the summary line is emitted here (once per tune; the
                // tracer self-guards).
                override fun onRenderedFirstFrame() {
                    tracer.onFirstFrame()
                }

                // Audio-only (radio) tile: first audio playback is the first
                // frame for the tune summary (GH AerioTV#90).
                override fun onIsPlayingChanged(isPlaying: Boolean) {
                    val groups = player.currentTracks.groups
                    if (isPlaying &&
                        groups.any { it.type == androidx.media3.common.C.TRACK_TYPE_AUDIO } &&
                        groups.none { it.type == androidx.media3.common.C.TRACK_TYPE_VIDEO }
                    ) {
                        tracer.onFirstFrame()
                    }
                }

                override fun onPlaybackStateChanged(playbackState: Int) {
                    if (playbackState == Player.STATE_READY) {
                        tileRateWaits[0] = 0
                        consecutiveRetries = 0
                        tileStallReprimes[0] = 0
                        tile503[0] = 0L
                        tile503[1] = 0L
                        tile503[3] = 0L
                        // Task #150: a retry reached steady playback.
                        tileError.value = null
                        tileLimit.value = null
                        tileReprimeRetrying.value = false
                        // Resume from the pre-resolved position (Phase 2 picker
                        // looked it up via WatchProgressDao), once per tile.
                        if (isVod && !didResumeRef.value) {
                            didResumeRef.value = true
                            val resume = tile.resumePositionMs ?: 0L
                            if (resume > 0L) player.seekTo(resume)
                        }
                    } else if (playbackState == Player.STATE_ENDED && isVod) {
                        onFinished()
                    } else if (playbackState == Player.STATE_ENDED && tile.kind == TileKind.Live) {
                        // Clean end of a live tile: keep reconnecting on the
                        // shared backoff and only stop once StreamEndVerifier
                        // proves the account is at its stream limit.
                        val retryUrl = currentUrlRef.value
                        if (retryUrl.isBlank() || tileLimit.value != null || tileCleanEnd[2] == 1L) return
                        val verifier = com.aeriotv.android.core.playback.StreamEndVerifier
                        val now = android.os.SystemClock.elapsedRealtime()
                        val since = now - tileCleanEnd[0]
                        // Only a session that delivered data counts as healthy
                        // playback (Apple parity 890f521: 34 closes after 188 B
                        // each restarted the ladder every 2 minutes).
                        val sessionBytes = tracer.feedSinceTune().first
                        val delivered = sessionBytes >= verifier.EMPTY_SESSION_BYTES
                        tileCleanEnd[3] = verifier.emptyRunAfter(tileCleanEnd[3].toInt(), sessionBytes).toLong()
                        if (verifier.stopsReconnects(tileCleanEnd[3].toInt())) {
                            Log.w(
                                TAG,
                                "[RECONNECT] tile $channelName upstream closed the live stream after $sessionBytes B; " +
                                    "${tileCleanEnd[3]} empty sessions in a row, stopping reconnects",
                            )
                            tracer.recover("tile ${tileCleanEnd[3]} consecutive empty sessions; stopping")
                            tileCleanEnd[0] = 0L
                            tileCleanEnd[1] = 0L
                            tileCleanEnd[3] = 0L
                            tileError.value = null
                            failover.halt("stream ended notice")
                            tileLimit.value =
                                com.aeriotv.android.core.playback.DispatcharrConnectionLimit.STREAM_ENDED
                            liveCalls.stop(player)
                            return
                        }
                        tileCleanEnd[1] =
                            if (!delivered || (tileCleanEnd[0] > 0L && since < verifier.HEALTHY_RESET_MS)) {
                                tileCleanEnd[1] + 1
                            } else {
                                1L
                            }
                        val streak = tileCleanEnd[1].toInt()
                        val backoffMs = verifier.backoffMs(streak)
                        Log.w(
                            TAG,
                            "[RECOVER] tile $channelName clean end #$streak; reconnecting in ${backoffMs}ms " +
                                "(session $sessionBytes B, empty in a row ${tileCleanEnd[3]})",
                        )
                        tracer.recover("tile clean end #$streak; reconnect in ${backoffMs}ms")
                        tileCleanEnd[2] = 1L
                        kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Main.immediate).launch {
                            if (streak >= 2) {
                                val verdict = verifier.verify(
                                    verifier.channelUuidFromUrl(retryUrl),
                                    tileTuneWall[0],
                                )
                                Log.i(
                                    TAG,
                                    "[RECOVER] tile $channelName clean end #$streak session check: " +
                                        "${if (verdict.stopped) "AT LIMIT" else "not verified"} (${verdict.detail})",
                                )
                                if (verdict.stopped) {
                                    tileCleanEnd[2] = 0L
                                    tileCleanEnd[0] = 0L
                                    tileCleanEnd[1] = 0L
                                    tileError.value = null
                                    tileLimit.value =
                                        com.aeriotv.android.core.playback.DispatcharrConnectionLimit.STREAM_ENDED
                                    liveCalls.stop(player)
                                    return@launch
                                }
                            }
                            if (backoffMs > 0L) kotlinx.coroutines.delay(backoffMs)
                            tileCleanEnd[2] = 0L
                            if (tileLimit.value != null) return@launch
                            val url2 = currentUrlRef.value
                            if (url2.isBlank()) return@launch
                            Log.i(TAG, "[RECOVER] tile $channelName clean end #$streak: reconnecting")
                            tileCleanEnd[0] = android.os.SystemClock.elapsedRealtime()
                            tileTuneWall[0] = System.currentTimeMillis() / 1000.0
                            liveCalls.setSource(player) { buildTileMediaSource(url2, dataSourceFactory()) }
                            tracer.markTuneStart(channelName, traceKind)
                            player.prepare()
                            player.playWhenReady = !paused
                            noteLiveReprime(userInitiated = false)
                        }
                    }
                }

                override fun onPlayerError(error: PlaybackException) {
                    val retryUrl = currentUrlRef.value
                    if (retryUrl.isBlank()) return
                    // Dispatcharr proxy output set to HLS: the host is now learned,
                    // so rebuilding the source routes the tile through its HLS session.
                    com.aeriotv.android.core.playback.ForceHls.findServerHlsRedirect(error)?.let { redirect ->
                        Log.i(TAG, "[FORCE-HLS] tile $channelName live URL answered with an HLS playlist; re-tuning through the HLS session path")
                        // Adopt the session the redirected open minted (no second resolve).
                        forceHlsTile.adopt(
                            com.aeriotv.android.core.playback.ForceHls.apply(retryUrl, "multiview tile"),
                            com.aeriotv.android.core.playback.ForceHls.Session(
                                redirect.playlistUrl,
                                com.aeriotv.android.core.playback.ForceHls.tokenFor(redirect.playlistUrl),
                            ),
                        )
                        liveCalls.setSource(player) { buildTileMediaSource(retryUrl, dataSourceFactory()) }
                        tracer.recover("server HLS adoption")
                        tracer.markTuneStart(channelName, traceKind)
                        player.prepare()
                        player.playWhenReady = !paused
                        noteLiveReprime(userInitiated = false)
                        return
                    }
                    // The stream's key was refused and held (StreamAuth): the tile
                    // stops with the error shown; no ladder, no member-stream walk,
                    // no automatic retry. The "Sign-in not accepted" prompt shows.
                    if (com.aeriotv.android.core.playback.StreamAuth.find(error) != null) {
                        Log.w(TAG, "[AUTH] tile $channelName: stream key rejected; stopping, no retry")
                        failover.halt("key rejected")
                        liveCalls.stop(player)
                        // The exception's message is one of the app's own fixed
                        // notices (API key no longer valid / server unreachable).
                        tileError.value = com.aeriotv.android.core.playback.StreamAuth.find(error)?.message
                            ?: tileFailureText(error, tile.kind == TileKind.Live, ctx, channelName)
                        return
                    }
                    // Dispatcharr rate-limited this network (StreamGate): count the
                    // pause down on the tile, retry once, never the tile ladder
                    // or a member-stream walk.
                    com.aeriotv.android.core.playback.StreamGate.find(error)?.let { rl ->
                        tileError.value = null
                        failover.halt("rate limited")
                        liveCalls.stop(player)
                        val wait = com.aeriotv.android.core.playback.StreamGate.waitSeconds(retryUrl, rl)
                        if (tileRateWaits[0] >= com.aeriotv.android.core.playback.StreamGate.MAX_AUTO_RETRIES) {
                            Log.w(TAG, "[RATE] tile $channelName rate-limited (${rl.reason}); waiting for Retry")
                            tileLimit.value = com.aeriotv.android.core.playback.StreamGate.finalNotice(wait, rl.reason)
                            return
                        }
                        tileRateWaits[0] += 1
                        Log.w(TAG, "[RATE] tile $channelName rate-limited (${rl.reason}); retrying once in ${wait}s")
                        failoverScope.launch {
                            var left = wait
                            while (left > 0) {
                                if (tileLimit.value?.kind != com.aeriotv.android.core.playback.DispatcharrConnectionLimit.Kind.RATE_LIMITED &&
                                    left != wait
                                ) return@launch
                                tileLimit.value = com.aeriotv.android.core.playback.StreamGate.countdownNotice(left, rl.reason)
                                kotlinx.coroutines.delay(1_000L)
                                left--
                            }
                            if (tileLimit.value?.kind != com.aeriotv.android.core.playback.DispatcharrConnectionLimit.Kind.RATE_LIMITED) return@launch
                            tileRetryRef.value?.invoke()
                        }
                        return
                    }
                    if (!isVod && tile.kind != TileKind.Dvr) {
                        com.aeriotv.android.core.playback.DispatcharrConnectionLimit.parse(error)?.let { notice ->
                            Log.w(TAG, "[LIMIT] tile $channelName ${notice.kind} \"${notice.message}\"; waiting for Retry")
                            tileError.value = null
                            failover.halt("connection limit notice")
                            tileLimit.value = notice
                            return
                        }
                        if (tile.kind == TileKind.Live) {
                            com.aeriotv.android.core.playback.Dispatcharr503.parse(error)?.let { info ->
                                handleTile503(info)
                                return
                            }
                        }
                    }
                    // Audio sink could not be created or written (the device's
                    // audio HAL is out of tracks): keep the tile's video by
                    // dropping its audio track, then re-prepare. The focused
                    // tile re-enables audio on the next focus flip.
                    if (error.errorCode == PlaybackException.ERROR_CODE_AUDIO_TRACK_INIT_FAILED ||
                        error.errorCode == PlaybackException.ERROR_CODE_AUDIO_TRACK_WRITE_FAILED
                    ) {
                        Log.w(TAG, "Tile audio sink failed, continuing without audio: $channelName (${error.errorCodeName})")
                        player.trackSelectionParameters = player.trackSelectionParameters
                            .buildUpon()
                            .setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, true)
                            .build()
                        liveCalls.setSource(player) { buildTileMediaSource(retryUrl, dataSourceFactory()) }
                        tracer.recover("audio sink fallback (${error.errorCodeName})")
                        tracer.markTuneStart(channelName, traceKind)
                        player.prepare()
                        player.playWhenReady = !paused
                        noteLiveReprime(userInitiated = false)
                        return
                    }
                    // A format this device's decoders can NEVER play (wrong
                    // codec/profile, or beyond the SoC's capabilities) fails
                    // identically on every re-prepare, so skip the bounded retry
                    // and surface the dead tile immediately instead of burning
                    // 3 attempts x 5s of futile codec init. Decoder-INIT failures
                    // are deliberately NOT treated as fatal here: on a multiview
                    // grid they're usually transient hardware-decoder contention
                    // (another tile holds the codec), which the cooldown-gated
                    // retry below recovers once a tile frees a decoder.
                    if (error.errorCode == PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED ||
                        error.errorCode == PlaybackException.ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES
                    ) {
                        Log.w(TAG, "Tile format unplayable on this device, not retrying: $channelName (${error.errorCodeName})")
                        // Task #150: surface the reason on the tile, as the plain
                        // category sentence (never the raw error).
                        tileError.value = tileFailureText(error, tile.kind == TileKind.Live, ctx, channelName)
                        return
                    }
                    val now = android.os.SystemClock.elapsedRealtime()
                    val cooldownLeftMs = 5_000L - (now - lastRetryAtMs)
                    if (cooldownLeftMs > 0L) {
                        // An error inside the cooldown used to be dropped, which
                        // left the tile IDLE: black, no card, and no retry ever
                        // again (offline test 2026-12-09: the re-prepare failed
                        // 3 s later and the tile stayed black). Handle it when
                        // the cooldown ends, unless something re-primed meanwhile.
                        if (cooldownErrorPending) return
                        cooldownErrorPending = true
                        Log.w(TAG, "Tile error inside the retry cooldown: $channelName ${error.errorCodeName}; handling it in ${cooldownLeftMs}ms")
                        failoverScope.launch {
                            kotlinx.coroutines.delay(cooldownLeftMs)
                            cooldownErrorPending = false
                            if (playerRef.value === player && player.playerError != null &&
                                tileError.value == null && tileLimit.value == null &&
                                currentUrlRef.value == retryUrl
                            ) {
                                onPlayerError(error)
                            }
                        }
                        return
                    }
                    if (consecutiveRetries >= 3) {
                        Log.w(TAG, "Tile giving up after $consecutiveRetries retries: $channelName (${error.errorCodeName})")
                        // Task #150: the internal fast ladder is exhausted --
                        // show the error card; its Retry / auto-reconnect
                        // takes over from here.
                        tileError.value = tileFailureText(error, tile.kind == TileKind.Live, ctx, channelName)
                        return
                    }
                    lastRetryAtMs = now
                    consecutiveRetries++
                    tileReprimeRetrying.value = true
                    Log.w(TAG, "Tile re-prepare on error: $channelName ${error.errorCodeName} attempt=$consecutiveRetries")
                    liveCalls.setSource(player) { buildTileMediaSource(retryUrl, dataSourceFactory()) }
                    tracer.recover("tile re-prepare attempt=$consecutiveRetries")
                    tracer.markTuneStart(channelName, traceKind)
                    player.prepare()
                    noteLiveReprime(userInitiated = false)
                }
            })

            // Task #150: hoisted retry for the error overlay (manual button
            // + auto-reconnect loop). Re-primes the CURRENT url with the
            // factory's header-aware DataSource.
            tileRetryRef.value = {
                val p = playerRef.value
                val u = currentUrlRef.value
                if (p != null && u.isNotBlank()) {
                    Log.i(TAG, "Tile error-overlay retry: $channelName")
                    tileLimit.value = null
                    tileCleanEnd[0] = 0L
                    tileCleanEnd[1] = 0L
                    tileCleanEnd[3] = 0L
                    tileTuneWall[0] = System.currentTimeMillis() / 1000.0
                    liveCalls.setSource(p) { buildTileMediaSource(u, dataSourceFactory()) }
                    tracer.recover("tile error-overlay retry")
                    tracer.markTuneStart(channelName, traceKind)
                    p.prepare()
                    tile503[0] = 0L
                    tile503[1] = 0L
                    tile503[3] = 0L
                    tile503[4] += 1
                    noteLiveReprime(userInitiated = false)
                }
            }

            Log.i(TAG, "Tile ExoPlayer loading: $channelName")
            if (url.isNotBlank()) {
                liveCalls.setSource(player) { buildTileMediaSource(url, dataSourceFactory()) }
                tracer.markTuneStart(channelName, traceKind)
                player.prepare()
                currentUrlRef.value = url
                armLiveTune(userInitiated = true)
            }

            // Inflated (not PlayerView(ctx)) because surface_type is a
            // constructor-time XML attr; the layout pins it to texture_view
            // so N tiles share the app window layer instead of N
            // punch-through SurfaceViews (TV HWC overlay-budget stutter).
            // SurfaceView tiles (default, see tileViewIsSurface): the HWC/MDP
            // composes the decoder buffers directly. The scaling property
            // exists in case a device's scaler exposes 1088-row padding.
            val surfaceTiles = tileViewIsSurface
            val playerView = LayoutInflater.from(ctx)
                .inflate(if (surfaceTiles) R.layout.multiview_tile_player_surface else R.layout.multiview_tile_player, null) as PlayerView
            playerView.apply {
                layoutParams = ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT,
                )
                useController = false
                setShowBuffering(PlayerView.SHOW_BUFFERING_NEVER)
                resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
                setPlayer(player)
            }
            // API 33+ only: below that SurfaceView ignores clipBounds and the
            // overscanned layer would spill over the neighboring tiles.
            if (surfaceTiles && android.os.Build.VERSION.SDK_INT >= 33) {
                // Green tile edges (Logan 2026-10-10, Streamer): a 720p
                // channel decodes into a 1920x1088 adaptive buffer
                // (SurfaceFlinger: geomBufferSize=[0 0 1920 1088]
                // geomContentCrop=[0 0 1280 720], composition=DEVICE). The
                // HWC scaler's filter taps past the content crop into
                // unwritten buffer area (YUV 0 = green), drawing a 1 to 2 px
                // green line along the tile edges. GPU screencaps never show
                // it. Overscan the SurfaceView by TILE_SURFACE_OVERSCAN_PX on
                // every side inside the content frame (clipChildren) so the
                // layer's source crop starts a few texels inside the picture
                // and the filter only ever reads real video.
                (playerView.videoSurfaceView as? android.view.SurfaceView)?.let { sv ->
                    val m = TILE_SURFACE_OVERSCAN_PX
                    sv.layoutParams = android.widget.FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.MATCH_PARENT,
                    ).apply { setMargins(-m, -m, -m, -m) }
                    // Parent clipChildren does NOT crop a SurfaceView layer
                    // (measured: displayFrame grew 8 px per side, sourceCrop
                    // unchanged). SurfaceView clip bounds do (API 33+): they
                    // become the layer crop, so the source crop moves inside
                    // the picture.
                    sv.addOnLayoutChangeListener { v, l, t, r, b, _, _, _, _ ->
                        val w = r - l
                        val h = b - t
                        if (w > 2 * m && h > 2 * m) {
                            val want = android.graphics.Rect(m, m, w - m, h - m)
                            if (v.clipBounds != want) v.clipBounds = want
                        }
                    }
                }
            }
            if (surfaceTiles && tileScalingIsCrop) {
                player.videoScalingMode = C.VIDEO_SCALING_MODE_SCALE_TO_FIT_WITH_CROPPING
            }
            Log.i(TAG, "Tile view: ${if (surfaceTiles) "SurfaceView" else "TextureView"} scaling=${if (tileScalingIsCrop) "crop" else "fit"}")
            playerView
        },
        update = { view ->
            val player = playerRef.value ?: return@AndroidView
            // In-place stream swap: the positional Tile sees a new
            // channel (via MultiviewStore.swap or replaceTile). Don't
            // teardown -- hand the new URL to the same player.
            if (url.isNotBlank() && currentUrlRef.value != url) {
                Log.i(TAG, "Tile ExoPlayer swap: ${com.aeriotv.android.core.debug.LogSanitizer.maskStreamUrl(currentUrlRef.value)} -> ${com.aeriotv.android.core.debug.LogSanitizer.maskStreamUrl(url)}")
                tileLimit.value = null
                tileCleanEnd[0] = 0L
                tileCleanEnd[1] = 0L
                tileCleanEnd[3] = 0L
                tileTuneWall[0] = System.currentTimeMillis() / 1000.0
                // A channel change starts a fresh walk and fresh 503 counters;
                // any timer of the old channel is dropped by the serial.
                tile503[0] = 0L
                tile503[1] = 0L
                tile503[2] = 0L
                tile503[3] = 0L
                tile503[4] += 1
                tileServerReason.value = null
                liveTileIdRef.value = if (tile.kind == TileKind.Live) tile.id else null
                // setSource closes the old channel's live connection once the
                // player has dropped it; the swap factory is built inside so
                // the new source's tracker is never the one retired.
                liveCalls.setSource(player) {
                    // Same file://-capable wrap as the factory path for VOD/DVR.
                    val swapFactory: androidx.media3.datasource.DataSource.Factory =
                        tracer.wrapDataSourceFactory(
                            if (isVod || tile.kind == TileKind.Dvr) {
                                // Shared sign-in redirect rule (PlaybackHttp), the
                                // 8 s connect + read this swap always used, and the
                                // tile's real player UA instead of the platform one.
                                val swapHttp = com.aeriotv.android.core.playback.PlaybackHttp.factory(
                                    headers,
                                    "AerioTV/${com.aeriotv.android.BuildConfig.VERSION_NAME} (Android; ${android.os.Build.MODEL})",
                                    connectTimeoutMs = 8_000,
                                    readTimeoutMs = 8_000,
                                )
                                DefaultDataSource.Factory(view.context, com.aeriotv.android.core.playback.StreamGate.Factory(swapHttp, headers))
                            } else {
                                // DefaultHttpDataSource defaults: 8 s connect + read.
                                com.aeriotv.android.core.playback.ServerHlsGuard.Factory(
                                    forceHlsTile.wrap(
                                        liveCalls.newFactory(
                                            headers,
                                            "AerioTV/${com.aeriotv.android.BuildConfig.VERSION_NAME} (Android; ${android.os.Build.MODEL})",
                                            if (failover.canWalk(liveTileIdRef.value)) {
                                                com.aeriotv.android.core.playback.LiveStreamFailover.WALK_INGEST_TIMEOUT_MS.toInt()
                                            } else {
                                                8_000
                                            },
                                        ),
                                    ),
                                )
                            },
                        )
                    buildTileMediaSource(url, swapFactory)
                }
                tracer.markPress(channelName)
                tracer.markTuneStart(channelName, traceKind)
                player.prepare()
                currentUrlRef.value = url
                val liveId = liveTileIdRef.value
                if (liveId != null) {
                    tile503[5] = 1L
                    failover.onLiveTune(liveId, channelName, userInitiated = true)
                } else {
                    failover.onLiveTune(null, null, userInitiated = false)
                }
            }
            // Flip audio on focus change: volume only, no track change, so the
            // video never stalls on the switch. A tile that had to fall back to
            // a disabled audio track (sink failure) is re-enabled when it gains
            // focus so the focused tile is always audible.
            val strategy = tileAudioStrategy()
            audioGateRef.value?.muted = !isAudioFocused
            player.volume = if (strategy == "pcm" && !isAudioFocused) 0f else 1f
            if (strategy == "track") {
                player.trackSelectionParameters = player.trackSelectionParameters
                    .buildUpon()
                    .setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, !isAudioFocused)
                    .build()
                player.volume = 1f
            } else if (isAudioFocused && player.trackSelectionParameters.disabledTrackTypes.contains(C.TRACK_TYPE_AUDIO)) {
                player.trackSelectionParameters = player.trackSelectionParameters
                    .buildUpon()
                    .setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, false)
                    .build()
            }
            player.playWhenReady = !paused
        },
        onRelease = { _ ->
            Log.i(TAG, "Tile ExoPlayer releasing: $channelName")
            failover.halt("tile released")
            tile503[4] += 1
            forceHlsTile.end("tile released")
            statsStopRef.value?.set(true)
            onPlayer(null)
            tracer.tracedPlayer = null
            playerRef.value?.let {
                MultiviewTilePlayers.unregister(it)
                it.removeAnalyticsListener(tracer.analyticsListener)
                // Releases, then closes any live socket still parked in a read.
                liveCalls.release(it)
                com.aeriotv.android.core.playback.PlaybackActivityTracker.playerReleased()
            }
            playerRef.value = null
        },
    )

    // 1 s heartbeat poll for the tracer (parity with the live holder's
    // watchdog cadence). The tracer itself rate-limits to one [PERF] + one
    // [FEED] line per 15 s and is silent while the tile is not playing.
    // Developer Force HLS: a tile stall raises this channel's learned offset
    // the same way a main player stall does (applies to the next tune).
    LaunchedEffect(tracer, forcedHlsTile, url) {
        val key = com.aeriotv.android.core.playback.ForceHls.channelKeyFor(url)
        tracer.onStall = if (forcedHlsTile && key != null) {
            { snapshot ->
                if (snapshot.isLive) com.aeriotv.android.core.playback.ForceHls.learnLiveOffset(key, snapshot.worstGapMs)
            }
        } else null
    }
    LaunchedEffect(playerRef.value) {
        val p = playerRef.value ?: return@LaunchedEffect
        var lastItem: androidx.media3.common.MediaItem? = null
        // Live-tile stall watchdog (Logan 2026-10-10, Streamer freeze log):
        // a tile's loader stopped receiving bytes with no error and no clean
        // end (last [FEED] gap 21:05:31, then nothing), so the tile sat in
        // BUFFERING with frames=0 forever; only errors and clean ends ever
        // reconnected. Buffering longer than TILE_STALL_REPRIME_MS (above the
        // Dispatcharr proxy's measured 8 to 9.5 s burst cadence) re-primes
        // the current URL through the same path as the overlay Retry.
        var bufferingSinceMs = 0L
        var bufferedAtCheckMs = 0L
        while (true) {
            kotlinx.coroutines.delay(1_000L)
            tracer.tick(p)
            // A walk-capable tile waiting for its first byte belongs to the
            // silent-start deadline and the stream walk, not this watchdog: a
            // re-prime there would drop the one connection the walk keeps open.
            val walkOwnsSilence = tile503[5] == 1L && failover.canWalk(liveTileIdRef.value)
            if (traceKind == "live" && p.playWhenReady &&
                p.playbackState == androidx.media3.common.Player.STATE_BUFFERING &&
                tileError.value == null && tileLimit.value == null && !walkOwnsSilence
            ) {
                // Only a SILENT loader re-primes: a tile refilling toward the
                // 10 s resume gate can buffer for two bursts (~19 s) while
                // its buffer grows; that is progress, not a stall.
                val nowMs = android.os.SystemClock.elapsedRealtime()
                val buffered = p.totalBufferedDuration
                if (bufferingSinceMs == 0L || buffered > bufferedAtCheckMs + 500L) {
                    bufferingSinceMs = nowMs
                    bufferedAtCheckMs = buffered
                } else if (nowMs - bufferingSinceMs >= TILE_STALL_REPRIME_MS) {
                    val stalledMs = nowMs - bufferingSinceMs
                    bufferingSinceMs = 0L
                    tileStallReprimes[0] += 1
                    if (tileStallReprimes[0] >= 2) {
                        // The re-prime delivered nothing either: say so on the
                        // tile instead of staying black. The card's own ladder
                        // (5 s, 10 s, 20 s, 30 s) keeps retrying, and READY
                        // clears it.
                        tileStallReprimes[0] = 0
                        tileError.value = tileStallFailureText(tileContext, channelName, stalledMs)
                    } else {
                        Log.w(TAG, "[RECOVER] tile $channelName no buffer growth for ${stalledMs}ms (buffered=${buffered}ms); re-priming")
                        tileRetryRef.value?.invoke()
                    }
                }
            } else {
                bufferingSinceMs = 0L
            }
            if (forcedHlsTile) {
                // A new source (swap, retry, reconnect) is a new prime.
                val item = p.currentMediaItem
                if (item !== lastItem) {
                    lastItem = item
                    forceHlsCushion.reset(p, "prime")
                }
                forceHlsCushion.tick(p, true, forceHlsTargetMs.toLong(), android.os.SystemClock.elapsedRealtime())
            }
        }
    }

    // Task #150 (iOS parity): tile playback-error overlay. Real error text,
    // a Retry button, and an auto-reconnect loop on an escalating 5s->30s
    // delay. STATE_READY in the listener clears it.
    // Live status line (Apple tile overlay): "Reconnecting...", "Server:
    // <reason>. Trying another stream...", with the loading detail line
    // ("Connecting to server", "Waiting for stream data"). A tile hidden
    // behind a full-screen tile shows no Reconnecting / Retrying spinner.
    val tileStatus = failoverStatus
    // The failover's line wins; otherwise the internal re-prepare ladder
    // shows the same "Reconnecting..." status (any tile kind).
    val shownStatus = (if (tile.kind == TileKind.Live) tileStatus else null)
        ?: if (tileReprimeRetrying.value) "Reconnecting..." else null
    val statusShowing = shownStatus != null && tileError.value == null && tileLimit.value == null &&
        !(paused && (shownStatus.startsWith("Reconnecting") || shownStatus.startsWith("Retrying")))
    if (statusShowing && shownStatus != null) {
        com.aeriotv.android.feature.player.TileLiveStatus(
            statusText = shownStatus,
            isTv = com.aeriotv.android.ui.settings.rememberIsTvDevice(),
            sample = { tracer.loadingSnapshot() },
        )
    }
    // Connection issue for the screen's sole-tile chrome pin.
    val issueKey = remember { Any() }
    val hasIssue = tile.kind == TileKind.Live &&
        (tileStatus != null || tileError.value != null || tileLimit.value != null)
    LaunchedEffect(hasIssue) { MultiviewTileFailover.reportIssue(issueKey, hasIssue) }
    val badgeIssue = statusShowing || tileError.value != null || tileLimit.value != null
    LaunchedEffect(badgeIssue) { onIssue(badgeIssue) }
    DisposableEffect(Unit) { onDispose { onIssue(false) } }
    DisposableEffect(issueKey) { onDispose { MultiviewTileFailover.reportIssue(issueKey, false) } }
    tileLimit.value?.let { notice ->
        com.aeriotv.android.feature.player.ConnectionLimitCard(
            notice = notice,
            isTv = false,
            compact = true,
            onRetry = {
                tileRetrySerial.intValue += 1
                // A manual Retry earns the rate-limit retry budget again.
                tileRateWaits[0] = 0
                // Retry is a fresh tune: the walk starts over.
                failover.resetWalk()
                tileRetryRef.value?.invoke()
            },
        )
    }
    if (tileLimit.value == null) tileError.value?.let { errMsg ->
        // Apple reconnectStatusText: "Retrying in Ns" while the countdown
        // runs, "Reconnecting…" while the retry itself runs.
        var retryCountdown by remember { mutableIntStateOf(0) }
        LaunchedEffect(tileRetrySerial.intValue) {
            val seconds = minOf(30, 5 shl minOf(tileRetrySerial.intValue, 3))
            for (left in seconds downTo 1) {
                retryCountdown = left
                kotlinx.coroutines.delay(1_000L)
            }
            retryCountdown = 0
            tileRetrySerial.intValue += 1
            tileRetryRef.value?.invoke()
        }
        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black.copy(alpha = 0.82f))
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterVertically),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(
                text = "Playback Problem",
                style = MaterialTheme.typography.titleSmall,
                color = Color.White,
            )
            Text(
                text = errMsg,
                style = MaterialTheme.typography.bodySmall,
                color = Color.White.copy(alpha = 0.85f),
                textAlign = TextAlign.Center,
                maxLines = 3,
            )
            Text(
                text = if (retryCountdown > 0) "Retrying in ${retryCountdown}s" else "Reconnecting\u2026",
                style = MaterialTheme.typography.labelSmall,
                color = Color.White.copy(alpha = 0.7f),
            )
            Button(
                onClick = {
                    tileRetrySerial.intValue += 1
                    failover.resetWalk()
                    tileRetryRef.value?.invoke()
                },
                modifier = Modifier.failureCardFocusRing(),
            ) {
                Text("Retry")
            }
        }
    }
    }

    // Periodic save for VOD tiles with a continue-watching id. Reuses the SAME
    // save() the single VOD player calls (VODPlayerScreen.kt), so the
    // 5-min-from-end isFinished heuristic + advanceUpNext fire for free.
    if (isVod && tile.vodId != null) {
        val player = playerRef.value
        LaunchedEffect(player, tile.id) {
            if (player == null) return@LaunchedEffect
            while (true) {
                kotlinx.coroutines.delay(10_000L)
                val pos = player.currentPosition
                val dur = player.duration.coerceAtLeast(0L)
                if (pos <= 0L || dur <= 0L) continue
                watchVm.save(
                    videoId = tile.vodId,
                    title = tile.displayName,
                    posterUrl = tile.posterUrl,
                    positionMs = pos,
                    durationMs = dur,
                    vodType = tile.vodType,
                    seriesId = tile.seriesId,
                    seasonNumber = tile.seasonNumber,
                    episodeNumber = tile.episodeNumber,
                )
            }
        }
    }
}

/**
 * Pipeline label for a tile's player, the same wording the single player's
 * readout uses ("ExoPlayer · TS", "ExoPlayer · HLS"), derived from the URI
 * the tile actually loaded with the routing [buildTileMediaSource] applies.
 * Updates on every media item change; null while nothing is loaded.
 */
/**
 * One Multiview tile pill, Apple's capsule (TVVideoFormatBadge and the tile
 * pipeline pill): semibold text in white at 85 percent (raised from Apple's
 * 55 percent, Logan 2026-11-06: the pills were tough to read on the Streamer;
 * Apple matches), side padding 16/18
 * and vertical padding 10/18 of the font size, on a neutral translucent
 * capsule standing in for the ultra-thin material: measured on the Apple TV
 * simulator the material reads as about gray 150 at 60 percent over the
 * picture (lighter on a dark scene, darker on a bright one), where a white
 * 14 percent fill vanished on a bright scene.
 */
@Composable
internal fun MultiviewTilePill(text: String, fontSize: androidx.compose.ui.unit.TextUnit) {
    val density = LocalDensity.current
    val sidePad = with(density) { (fontSize.toPx() * 16f / 18f).toDp() }
    val vertPad = with(density) { (fontSize.toPx() * 10f / 18f).toDp() }
    Text(
        text = text,
        fontSize = fontSize,
        lineHeight = fontSize * 1.2f,
        fontWeight = FontWeight.SemiBold,
        color = Color.White.copy(alpha = 0.85f),
        maxLines = 1,
        modifier = Modifier
            .clip(androidx.compose.foundation.shape.CircleShape)
            .background(Color(0.59f, 0.59f, 0.59f, 0.60f))
            .padding(horizontal = sidePad, vertical = vertPad),
    )
}

@androidx.compose.runtime.Composable
internal fun rememberTilePipelineLabel(player: ExoPlayer?): String? {
    var label by remember(player) {
        mutableStateOf(player?.currentMediaItem?.localConfiguration?.uri?.toString()?.let(::tilePipelineLabel))
    }
    androidx.compose.runtime.DisposableEffect(player) {
        val p = player ?: return@DisposableEffect onDispose { }
        val listener = object : androidx.media3.common.Player.Listener {
            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                label = mediaItem?.localConfiguration?.uri?.toString()?.let(::tilePipelineLabel)
            }
            override fun onTimelineChanged(timeline: androidx.media3.common.Timeline, reason: Int) {
                label = p.currentMediaItem?.localConfiguration?.uri?.toString()?.let(::tilePipelineLabel)
            }
        }
        p.addListener(listener)
        onDispose { p.removeListener(listener) }
    }
    return label
}

internal fun tilePipelineLabel(url: String): String {
    val forcedHls = com.aeriotv.android.core.playback.ForceHls.isForcedHlsUrl(url)
    val path = url.substringBefore('?').substringBefore('#')
    val ext = path.substringAfterLast('/').substringAfterLast('.', "").lowercase()
    val kind = when {
        ext == "m3u8" || forcedHls -> "HLS"
        ext == "ts" || url.contains("/proxy/ts/", ignoreCase = true) -> "TS"
        ext == "mpd" -> "DASH"
        ext in setOf("mp4", "m4v", "mov") -> "MP4"
        ext == "mkv" -> "MKV"
        ext == "webm" -> "WebM"
        ext.isNotEmpty() && ext.length <= 4 -> ext.uppercase()
        else -> "Auto"
    }
    return "ExoPlayer \u00B7 $kind"
}

@OptIn(UnstableApi::class)
internal fun buildTileMediaSource(
    requestedUrl: String,
    dataSourceFactory: androidx.media3.datasource.DataSource.Factory,
): androidx.media3.exoplayer.source.MediaSource {
    // Developer Force HLS: same Dispatcharr live rewrite as the main player.
    val url = com.aeriotv.android.core.playback.ForceHls.apply(requestedUrl, "multiview tile")
    val forcedHls = com.aeriotv.android.core.playback.ForceHls.isForcedHlsUrl(url)
    if (forcedHls) {
        android.util.Log.i("AerioTV", "[FORCE-HLS] multiview tile media source: HlsMediaSource")
    }
    val mediaItem = MediaItem.fromUri(url)
    return when {
        url.endsWith(".m3u8", ignoreCase = true) || forcedHls ->
            HlsMediaSource.Factory(dataSourceFactory)
                // A connection-limit refusal or an explained 503 is handled by
                // the tile, never re-GET by Media3.
                .setLoadErrorHandlingPolicy(TileLiveLoadErrorPolicy())
                .createMediaSource(mediaItem)
        url.endsWith(".ts", ignoreCase = true) ||
            url.contains("/proxy/ts/", ignoreCase = true) -> {
            // AudioOnlyTrackGuard (GH AerioTV#90): a radio channel whose PMT
            // declares a video PID that never carries a picture still prepares.
            val extractors = androidx.media3.extractor.ExtractorsFactory {
                DefaultExtractorsFactory()
                    .setTsExtractorMode(TsExtractor.MODE_SINGLE_PMT)
                    .createExtractors()
                    .map { e ->
                        if (e is TsExtractor) com.aeriotv.android.core.playback.AudioOnlyTrackGuard(com.aeriotv.android.core.playback.safeTsExtractor()) else e
                    }
                    .toTypedArray()
            }
            ProgressiveMediaSource.Factory(dataSourceFactory, extractors)
                .setLoadErrorHandlingPolicy(TileLiveLoadErrorPolicy())
                .createMediaSource(mediaItem)
        }
        else -> DefaultMediaSourceFactory(dataSourceFactory).createMediaSource(mediaItem)
    }
}

/**
 * Item #16: a thin per-tile transport overlay for VOD / DVR tiles. Pinned to
 * the bottom of the tile; reads [player].currentPosition on a 500ms tick and
 * seeks the same player. TV-D-pad-friendly: a focusable strip captures
 * LEFT/RIGHT to preview +/-10s and commits the seek 650ms after the last step
 * (the same debounced-commit shape as VODPlayerScreen). Touch users drag the
 * bar directly. No new player is created, the handle is the one ExoTile
 * already hoisted into tilePlayers.
 */
@OptIn(UnstableApi::class)
@Composable
private fun BoxScope.TileScrubberOverlay(
    player: ExoPlayer?,
    isTv: Boolean,
    isDvr: Boolean,
    // Item #16 focus-trap fix: the single grid host that owns ALL D-pad nav and
    // the long-OK tile menu (where "Hide Scrubber" lives). The strip hands focus
    // back to it on UP/DOWN/BACK so the remote is never pinned on the scrubber.
    gridFocusRequester: FocusRequester,
    // Hide this tile's scrubber (drops it from scrubberTiles). Called on BACK so
    // a remote escapes the strip without dumping the user into the exit dialog.
    onHideScrubber: () -> Unit,
) {
    if (player == null) return
    var positionMs by remember { mutableStateOf(0L) }
    var durationMs by remember { mutableStateOf(0L) }
    // Pending D-pad scrub target (preview); committed by the debounce below.
    var scrubTargetMs by remember { mutableStateOf<Long?>(null) }
    val focusReq = remember { FocusRequester() }

    // Poll live position/duration every 500ms while the overlay is up.
    LaunchedEffect(player) {
        while (true) {
            positionMs = player.currentPosition.coerceAtLeast(0L)
            durationMs = player.duration.coerceAtLeast(0L)
            kotlinx.coroutines.delay(500L)
        }
    }
    // Debounced D-pad seek commit (VODPlayerScreen parity, 650ms).
    LaunchedEffect(scrubTargetMs) {
        val target = scrubTargetMs ?: return@LaunchedEffect
        kotlinx.coroutines.delay(650L)
        player.seekTo(target)
        positionMs = target
        scrubTargetMs = null
    }
    // Park focus on the strip so the remote drives it as soon as it appears.
    LaunchedEffect(Unit) { if (isTv) runCatching { focusReq.requestFocus() } }

    val shown = scrubTargetMs ?: positionMs
    val fraction = if (durationMs > 0L)
        (shown.toFloat() / durationMs.toFloat()).coerceIn(0f, 1f) else 0f
    val maxPos = if (isDvr && durationMs > 0L) (durationMs - 5_000L).coerceAtLeast(0L)
    else durationMs

    Column(
        modifier = Modifier
            .align(Alignment.BottomCenter)
            .fillMaxWidth()
            .background(Color.Black.copy(alpha = 0.55f))
            .padding(horizontal = 10.dp, vertical = 6.dp)
            // TV: focusable strip. LEFT/RIGHT preview +/-10s. OK commits a pending
            // seek; a plain OK with nothing pending BUBBLES to the grid host
            // (return false) so its long-OK opens the tile menu where "Hide
            // Scrubber" lives. UP/DOWN/BACK hand focus back to the grid host so
            // the remote is never trapped on the strip (Item #16 focus-trap fix);
            // BACK also hides the scrubber instead of hitting the exit dialog.
            .then(
                if (isTv) Modifier
                    .focusRequester(focusReq)
                    .focusable()
                    .onKeyEvent { ev ->
                        if (ev.type != KeyEventType.KeyDown) return@onKeyEvent false
                        when (ev.key) {
                            Key.DirectionRight -> {
                                val base = scrubTargetMs ?: positionMs
                                scrubTargetMs = (base + 10_000L)
                                    .coerceIn(0L, if (maxPos > 0L) maxPos else Long.MAX_VALUE)
                                true
                            }
                            Key.DirectionLeft -> {
                                val base = scrubTargetMs ?: positionMs
                                scrubTargetMs = (base - 10_000L).coerceAtLeast(0L)
                                true
                            }
                            Key.DirectionUp, Key.DirectionDown -> {
                                // Leave the strip: hand the D-pad back to the grid
                                // host so the user can navigate / re-open the tile
                                // menu (and Hide Scrubber). Fixes the ring desync
                                // where UP/DOWN moved the ring but focus stayed.
                                runCatching { gridFocusRequester.requestFocus() }
                                true
                            }
                            Key.Back -> {
                                // Escape the strip without falling through to the
                                // MultiviewScreen exit dialog: hide this scrubber
                                // and return focus to the grid host.
                                onHideScrubber()
                                runCatching { gridFocusRequester.requestFocus() }
                                true
                            }
                            Key.DirectionCenter, Key.Enter -> {
                                val t = scrubTargetMs
                                if (t != null) {
                                    player.seekTo(t); positionMs = t; scrubTargetMs = null
                                    true
                                } else {
                                    // No pending seek: bubble to the grid host so
                                    // its long-OK opens the tile menu.
                                    false
                                }
                            }
                            else -> false
                        }
                    }
                else Modifier,
            ),
    ) {
        // Thin progress bar. Touch: tap/drag to seek by fraction.
        androidx.compose.material3.LinearProgressIndicator(
            progress = { fraction },
            modifier = Modifier
                .fillMaxWidth()
                .height(4.dp)
                .then(
                    if (!isTv) Modifier.pointerInput(durationMs) {
                        detectDragGesturesAfterLongPress(
                            onDragStart = {},
                            onDrag = { change, _ ->
                                change.consume()
                                val w = size.width.toFloat().coerceAtLeast(1f)
                                val f = (change.position.x / w).coerceIn(0f, 1f)
                                if (durationMs > 0L) {
                                    // Same DVR live-edge clamp as the D-pad path:
                                    // never seek past duration - 5s on a DVR tile.
                                    scrubTargetMs = (f * durationMs).toLong()
                                        .coerceIn(0L, if (maxPos > 0L) maxPos else durationMs)
                                }
                            },
                            onDragEnd = {
                                scrubTargetMs?.let { player.seekTo(it); positionMs = it; scrubTargetMs = null }
                            },
                            onDragCancel = { scrubTargetMs = null },
                        )
                    } else Modifier,
                ),
            color = MaterialTheme.colorScheme.primary,
            trackColor = Color.White.copy(alpha = 0.25f),
        )
        Spacer(Modifier.height(3.dp))
        Text(
            text = "${mvFormatTime(shown)} / ${mvFormatTime(durationMs)}",
            style = MaterialTheme.typography.labelSmall,
            color = Color.White,
        )
    }
}

/** Local copy of VODPlayerScreen.formatTime (that one is file-private). */
private fun mvFormatTime(ms: Long): String {
    if (ms <= 0L) return "--:--"
    val totalSecs = ms / 1000L
    val h = totalSecs / 3600
    val m = (totalSecs % 3600) / 60
    val s = totalSecs % 60
    return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%d:%02d".format(m, s)
}

/**
 * Tile audio strategy. Default "track": only the audio-focused tile has its
 * audio track selected; the others have it disabled (measured 2026-09-02 on
 * the Streamer: zero dropped frames on every muted tile). Re-enabling the
 * track on a focus switch makes the live source reconnect, so the newly
 * focused tile pauses briefly. The alternatives stay behind a dev-only A/B
 * switch (`adb shell setprop debug.aerio.tile_audio pcm|gate`): "pcm" keeps
 * every tile decoding into a real sink with volume 0/1 (judders), "gate"
 * keeps the track selected behind a swallowing sink (experimental; its
 * pacing variants all dropped frames so far).
 */
private fun tileAudioStrategy(): String = tileAudioStrategyCached

/** Read ONCE per process: the exec-based read was running on every tile
 *  update and its process spawns were a measurable GC load (2026-09-02). */
private val tileAudioStrategyCached: String by lazy {
    runCatching {
        java.io.BufferedReader(java.io.InputStreamReader(
            Runtime.getRuntime().exec(arrayOf("getprop", "debug.aerio.tile_audio")).inputStream,
        )).use { it.readLine()?.trim() }
    }.getOrNull().let { if (it == "pcm" || it == "gate") it else "track" }
}

/**
 * Tile video view. Default SurfaceView (2026-09-02, measured on the Google TV
 * Streamer): the display hardware composes the four decoder buffers directly
 * and the grid runs a steady 60fps with zero dropped frames once settled;
 * TextureView tiles cost HWUI ~19ms per frame (MDP fence waits) and held the
 * grid at 30fps. `adb shell setprop debug.aerio.tile_view texture` restores
 * the TextureView path for comparison.
 */
private val tileViewIsSurface: Boolean by lazy { readDebugProp("debug.aerio.tile_view") != "texture" }

/**
 * Pixels the tile SurfaceView extends past its content frame on each side
 * (clipped away). Keeps the HWC scaler's filter taps inside the decoded
 * picture so buffer padding never shows as a green edge.
 */
private const val TILE_SURFACE_OVERSCAN_PX = 4

/** Live tile LoadControl (see the ExoTile factory): one Dispatcharr burst gap. */
private const val LIVE_TILE_MIN_BUFFER_MS = 10_000
private const val LIVE_TILE_MAX_BUFFER_MS = 20_000
private const val LIVE_TILE_START_BUFFER_MS = 2_000
private const val LIVE_TILE_REBUFFER_MS = 10_000

/** BUFFERING with no buffer growth on a live tile before the watchdog re-primes it. */
private const val TILE_STALL_REPRIME_MS = 15_000L

/** Dev-only: `adb shell setprop debug.aerio.tile_scaling crop|fit` for SurfaceView tiles. */
private val tileScalingIsCrop: Boolean by lazy { readDebugProp("debug.aerio.tile_scaling") == "crop" }

private fun readDebugProp(name: String): String? = runCatching {
    java.io.BufferedReader(java.io.InputStreamReader(
        Runtime.getRuntime().exec(arrayOf("getprop", name)).inputStream,
    )).use { it.readLine()?.trim() }
}.getOrNull()

/**
 * Stable composition keys for Multiview tiles. A tile keeps its key while its
 * channel id stays in the list (swaps and moves carry it along); a new id
 * takes the key of the tile it replaced at the same position, or a fresh one.
 */
internal class TileSlotKeys {
    private var lastIds: List<String> = emptyList()
    private var lastKeys: List<Int> = emptyList()
    private var next = 0

    fun keysFor(tiles: List<MultiviewTile>): List<Int> {
        val ids = tiles.map { it.id }
        if (ids == lastIds) return lastKeys
        val byId = HashMap<String, Int>(lastIds.size)
        lastIds.forEachIndexed { i, id -> byId[id] = lastKeys[i] }
        val stillPresent = ids.toHashSet()
        val used = HashSet<Int>()
        val keys = ids.mapIndexed { i, id ->
            byId[id]?.takeIf { used.add(it) } ?: run {
                val inherited = lastIds.getOrNull(i)
                    ?.takeIf { it !in stillPresent }
                    ?.let { byId[it] }
                    ?.takeIf { used.add(it) }
                inherited ?: (next++).also { used.add(it) }
            }
        }
        // Keep fresh keys clear of inherited ones.
        next = maxOf(next, (keys.maxOrNull() ?: -1) + 1)
        lastIds = ids
        lastKeys = keys
        return keys
    }
}
