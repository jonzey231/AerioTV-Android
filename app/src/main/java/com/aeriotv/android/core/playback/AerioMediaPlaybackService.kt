package com.aeriotv.android.core.playback

import kotlinx.coroutines.flow.distinctUntilChanged
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.annotation.OptIn
import androidx.core.app.NotificationCompat
import androidx.media3.common.C
import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.LibraryResult
import androidx.media3.session.MediaLibraryService
import androidx.media3.session.MediaSession
import com.aeriotv.android.MainActivity
import com.aeriotv.android.R
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.SettableFuture
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * Media3 [MediaLibraryService] backing both background audio (notification +
 * lock screen + Bluetooth) AND Android Auto.
 *
 * Auto support (CarPlay parity) is the [LibraryCallback] browse tree built by
 * [AutoBrowseTree]: root -> Favorites + Groups -> channels, each row showing
 * name / now-playing programme / logo. Playback from a browse pick resolves the
 * channel's stream URL + Dispatcharr auth headers (rebuilt from the current
 * effective base so a car on cellular never gets a home-LAN URL), loads the
 * sibling list as the timeline so the head unit's next/previous flips channels,
 * and drops the video track (the car is audio-only).
 *
 * MediaLibraryService is a superset of the previous MediaSessionService, so
 * the existing foreground-audio behavior is unchanged. The one lifecycle
 * adjustment: the 5s foreground-start placeholder moved from onCreate to
 * onStartCommand. Android Auto BINDS the service (no onStartCommand) just to
 * browse, so it must NOT trigger a foreground "Starting playback..."
 * notification (which would also risk a ForegroundServiceStartNotAllowed crash
 * when bound from the background). The explicit background-audio start path
 * (startForegroundService -> onStartCommand) still satisfies the deadline.
 *
 * The MediaSession wraps the SAME ExoPlayer instance mounted in
 * PersistentExoWindow, so foreground PlayerScreen, background controls, and Auto
 * all read/drive identical state.
 */
@OptIn(UnstableApi::class)
@AndroidEntryPoint
class AerioMediaPlaybackService : MediaLibraryService() {

    @Inject lateinit var exoHolder: AerioExoPlayerHolder
    @Inject lateinit var timeshiftController: com.aeriotv.android.core.timeshift.TimeshiftController
    @Inject lateinit var browseTree: AutoBrowseTree
    @Inject lateinit var profileManager: com.aeriotv.android.core.profiles.ProfileManager
    @Inject lateinit var castReceiver: com.aeriotv.android.core.cast.AerioCastReceiverController
    @Inject lateinit var castSender: com.aeriotv.android.core.cast.AerioCastSender
    @Inject lateinit var exoWindowState: com.aeriotv.android.feature.player.ExoWindowState
    @Inject lateinit var miniPlayerSession: com.aeriotv.android.feature.miniplayer.MiniPlayerSession

    private var mediaSession: MediaLibrarySession? = null
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val mainHandler = android.os.Handler(android.os.Looper.getMainLooper())
    /** An IDLE notification update was skipped under the holder's recovery
     *  hold and has not been handed back to Media3 yet. Main thread only. */
    private var skippedIdleUpdate = false

    /** Tap target for the foreground notification -> back into the app (the
     *  stream when local, the cast remote when casting via the mini controller). */
    private val launchPi: PendingIntent by lazy {
        PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_NEW_TASK
            },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
    }

    override fun onCreate() {
        super.onCreate()
        ensureChannel()

        val player = exoHolder.acquireOrCreate(this)

        // SkipIntervalsPlayer: seek back / forward from the notification, lock
        // screen, and Bluetooth follow Settings > Skip Intervals live (an
        // ExoPlayer's own increments are fixed when it is built).
        mediaSession = MediaLibrarySession.Builder(this, sessionPlayerFor(player), LibraryCallback())
            .setSessionActivity(launchPi)
            .apply {
                // TV: Cast Connect rereads the session metadata every few
                // seconds, artwork Bitmap included; keep that Bitmap small.
                if (isTvDevice()) {
                    setBitmapLoader(
                        androidx.media3.session.CacheBitmapLoader(
                            CappedArtworkLoader(androidx.media3.datasource.DataSourceBitmapLoader(this@AerioMediaPlaybackService)),
                        ),
                    )
                }
            }
            .build()

        // GH #178 (Z Fold 5, 2026-12-09): the holder builds a NEW ExoPlayer on
        // every full rebuild (surface death, codec rebuild, black-screen
        // recreate, a changed audio or buffer setting). The session stayed on
        // the released one, so the notification and lock screen sat at NONE
        // with a frozen position and media keys went to a dead player. Follow
        // the holder's instance. Media3 removes its listener from the old
        // wrapper (and through it from the old ExoPlayer) on setPlayer; the
        // session, its token (Cast Connect), and Android Auto stay the same.
        scope.launch {
            exoHolder.playerInstance.collect { fresh ->
                val session = mediaSession ?: return@collect
                if (fresh == null) return@collect
                val current = (session.player as? ForwardingPlayer)?.wrappedPlayer ?: session.player
                if (current === fresh) return@collect
                session.player = sessionPlayerFor(fresh)
                android.util.Log.i(TAG, "[SESSION] media session now follows the rebuilt player")
            }
        }

        // Cast Connect (GH #33): hand this session's token to the receiver so a
        // sender casting to this Android TV sees live play/pause + now-playing
        // metadata. getSessionCompatToken() is exactly the type MediaManager
        // wants; the controller no-ops off-TV / without Cast, so this is safe on
        // every device. Playback itself still runs through the shared ExoPlayer
        // the receiver drives via the fullscreen player.
        mediaSession?.let { castReceiver.publishSessionToken(it.sessionCompatToken) }

        // Let Media3 own the foreground notification so it shows the REAL
        // now-playing (channel name, programme, logo, play/pause/next) pulled
        // from the session's current MediaItem metadata. Pinned to the SAME
        // channel + notification id as our onStartCommand placeholder so the
        // rich notification REPLACES "Starting playback..." instead of leaving
        // it stuck (car report: the only sign the app was running was that
        // useless placeholder, in Auto AND on the phone). Once Auto plays, Media3
        // promotes the bound service via onStartCommand, so the placeholder did
        // show there too -- this aligns the ids so it's swapped out immediately.
        // Radio Mode (Android#127): a Stop button on the media notification
        // while it is active (Play/Pause comes from the session itself).
        scope.launch {
            com.aeriotv.android.feature.player.RadioMode.state.collect { radio ->
                mediaSession?.setCustomLayout(
                    if (radio == null) emptyList() else listOf(
                        androidx.media3.session.CommandButton.Builder()
                            .setDisplayName("Stop")
                            .setIconResId(android.R.drawable.ic_menu_close_clear_cancel)
                            .setSessionCommand(RADIO_STOP)
                            .build(),
                    ),
                )
            }
        }
        // Radio Mode on a failed stream (Channel Unavailable): the
        // notification says so instead of the channel's "Live" line; a
        // recovered stream puts the normal line back.
        scope.launch {
            kotlinx.coroutines.flow.combine(
                com.aeriotv.android.feature.player.RadioMode.state,
                exoHolder.streamUnavailable,
                exoHolder.failedChannel,
                exoHolder.audioOnlyHolding,
            ) { radio, unavailable, failedId, holding ->
                when {
                    radio == null -> 0
                    unavailable || failedId != null -> 1
                    holding -> 2
                    else -> 0
                }
            }
                .distinctUntilChanged()
                .collect { status ->
                    if (com.aeriotv.android.feature.player.RadioMode.state.value == null) return@collect
                    val failed = status == 1
                    com.aeriotv.android.core.pip.PipState.nowPlayingSubtitle = when (status) {
                        1 -> com.aeriotv.android.feature.multiview.RADIO_UNAVAILABLE
                        2 -> com.aeriotv.android.feature.multiview.RADIO_BUFFERING
                        else -> ""
                    }
                    runCatching {
                        (getSystemService(NOTIFICATION_SERVICE) as android.app.NotificationManager)
                            .notify(NOTIF_ID, buildNowPlayingNotification())
                    }
                    android.util.Log.i(TAG, "[RADIO] notification ${if (failed) "Channel Unavailable" else if (status == 2) "Buffering" else "Live"}")
                }
        }
        // GH #178: when the holder's recovery hold ends with the player still
        // IDLE (the retry was cancelled, or the HAL rebuild gave up), hand the
        // update Media3 was refused back to it, so the notification and the
        // foreground state end as they would have. Posted, never inline: the
        // hold drops right before the retry's playUrl, and the check must see
        // the state after it (BUFFERING keeps Media3's own path).
        scope.launch {
            // Logged on every transition, not only when Media3 asks: on the
            // Z Fold 5 (2026-12-09) Media3 never consulted onUpdateNotification
            // (the session is not added to its notification manager until a
            // controller binds the service), so the foreground came from
            // onStartCommand and the old lines inside onUpdateNotification
            // never printed. These say which mechanism is in charge.
            var held = false
            exoHolder.foregroundHold.collect { hold ->
                if (hold != held) {
                    held = hold
                    // Says what actually follows: the hold only stops IDLE
                    // updates from reaching Media3, so ending it releases the
                    // foreground only when Media3 then sees an idle player.
                    val why = exoHolder.foregroundHoldReason
                    android.util.Log.i(
                        TAG,
                        when {
                            hold ->
                                "[UNAVAILABLE] holder recovery pending ($why); keeping the media service in the foreground " +
                                    "(${foregroundStateForLog()})"
                            why == "playback READY" ->
                                "[UNAVAILABLE] holder recovery ended: playback READY; Media3 follows the playing session " +
                                    "(${foregroundStateForLog()})"
                            why.endsWith("media session pause") ->
                                "[UNAVAILABLE] holder recovery ended: retry cancelled, session paused; the service stays " +
                                    "as the paused session dictates (${foregroundStateForLog()})"
                            else ->
                                "[UNAVAILABLE] holder recovery ended ($why); Media3 decides the foreground from the " +
                                    "player state (${foregroundStateForLog()})"
                        },
                    )
                }
                if (hold || !skippedIdleUpdate) return@collect
                mainHandler.post {
                    val session = mediaSession ?: return@post
                    if (exoHolder.foregroundHold.value || !skippedIdleUpdate) return@post
                    skippedIdleUpdate = false
                    if (session.player.playbackState == androidx.media3.common.Player.STATE_IDLE) {
                        android.util.Log.i(TAG, "[UNAVAILABLE] recovery hold ended with the player idle; handing the skipped idle update to Media3 (${foregroundStateForLog()})")
                        onUpdateNotification(session, false)
                    }
                }
            }
        }
        setMediaNotificationProvider(
            androidx.media3.session.DefaultMediaNotificationProvider.Builder(this)
                .setChannelId(CHANNEL_ID)
                .setChannelName(R.string.app_name)
                .setNotificationId(NOTIF_ID)
                .build(),
        )
    }

    /** The session's view of a holder player: Skip Intervals increments plus
     *  the session stop / pause / play hooks (GH #178), identical for the
     *  first player and every rebuilt one. */
    private fun sessionPlayerFor(player: androidx.media3.common.Player): SkipIntervalsPlayer =
        SkipIntervalsPlayer(
            player,
            isHoldingForBuffer = { exoHolder.isHoldingForBuffer() },
            onSessionStop = ::onSessionStop,
            onSessionPause = exoHolder::onMediaSessionPause,
            onSessionPlay = exoHolder::onMediaSessionPlay,
            isTuneOwnedByHolder = exoHolder::isStreamUnavailable,
        )

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // A null intent is the system re-creating a sticky service after process
        // death. There is nothing to resume (the player lived in the dead
        // process), and the app is usually in the background, where
        // startForeground() throws ForegroundServiceStartNotAllowedException
        // (JayK crash: "Unable to start service ... with null"). Stop quietly.
        if (intent == null) {
            val p = exoHolder.player
            val active = p != null && p.playWhenReady && p.currentMediaItem != null
            if (!active) {
                android.util.Log.i(TAG, "sticky restart with null intent and no playback; stopping")
                stopSelf(startId)
                return START_NOT_STICKY
            }
        }
        // Explicit start (background-audio promotion from PlayerScreen) must
        // beat the API 31+ 5s foreground-start deadline. Android Auto only
        // BINDS to browse, so it never reaches here -- no spurious foreground
        // notification, no FGS-start-not-allowed risk.
        return try {
            startForegroundCompat(buildNowPlayingNotification())
            super.onStartCommand(intent, flags, startId)
            // Never sticky: a system restart after process death has no player
            // to promote and would only hit the background FGS-start ban.
            START_NOT_STICKY
        } catch (e: IllegalStateException) {
            // ForegroundServiceStartNotAllowedException (API 31+) extends
            // IllegalStateException; Media3's own promotion can throw it too.
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                e is android.app.ForegroundServiceStartNotAllowedException
            ) {
                android.util.Log.w(TAG, "startForeground not allowed from background; stopping", e)
                stopSelf(startId)
                START_NOT_STICKY
            } else {
                throw e
            }
        }
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaLibrarySession? =
        mediaSession

    /**
     * GH #178. Media3 1.4.1 (MediaNotificationManager) stops the foreground
     * service and removes the notification as soon as the player is IDLE.
     * The holder stops the player itself before a scheduled re-prime (the
     * Channel Unavailable countdown, a codec HAL rebuild after a decoder
     * reclaim). In the background that demotion lets the system freeze the
     * process before the re-prime runs, and on Android 12+ the re-promotion
     * from the background is refused (ForegroundServiceStartNotAllowed), so
     * the channel stayed down until the app was opened. While the holder
     * holds, the IDLE update is skipped and the service stays as it was; any
     * non-IDLE update (the re-prime's BUFFERING) goes to Media3 as usual.
     */
    override fun onUpdateNotification(session: MediaSession, startInForegroundRequired: Boolean) {
        if (exoHolder.foregroundHold.value &&
            session.player.playbackState == androidx.media3.common.Player.STATE_IDLE
        ) {
            if (!skippedIdleUpdate) {
                android.util.Log.i(TAG, "[UNAVAILABLE] player idle during holder recovery; keeping the media service in the foreground")
            }
            skippedIdleUpdate = true
            return
        }
        super.onUpdateNotification(session, startInForegroundRequired)
    }

    /** Media3 tracking, the service's foreground state, and the player state,
     *  for the hold log lines. */
    private fun foregroundStateForLog(): String {
        val session = mediaSession
        val tracked = session != null && isSessionAdded(session)
        val fg = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            (foregroundServiceType != 0).toString()
        } else {
            "unknown"
        }
        val state = when (session?.player?.playbackState) {
            androidx.media3.common.Player.STATE_IDLE -> "IDLE"
            androidx.media3.common.Player.STATE_BUFFERING -> "BUFFERING"
            androidx.media3.common.Player.STATE_READY -> "READY"
            androidx.media3.common.Player.STATE_ENDED -> "ENDED"
            else -> "none"
        }
        return "media3Notification=$tracked foreground=$fg player=$state"
    }

    /**
     * GH #178 follow-up. A media session STOP (notification, lock screen,
     * Bluetooth, the launcher's media card, `cmd media_session dispatch stop`)
     * used to stop the raw ExoPlayer under the holder. Z Fold 5, 14:33:08:
     * it landed during the auto-retry's tune, the player went IDLE with no
     * error, nothing cleaned up, the notification stayed about 95 s until
     * the X, and the reopened player was black with no card. It now runs the
     * player X's teardown (the mini X's when the mini was up), so the end
     * state matches a user close.
     */
    private fun onSessionStop() {
        val mode = exoWindowState.mode.value
        android.util.Log.i(TAG, "[SESSION] media session stop; closing playback (window=$mode)")
        // Logs the retry cancel under this name before stop() would.
        exoHolder.onMediaSessionStop(
            exitPlayer = mode == com.aeriotv.android.feature.player.ExoWindowState.Mode.Fullscreen,
        )
        if (com.aeriotv.android.feature.player.RadioMode.isActive) {
            // Radio Mode's own stop (the notification's Stop button) already
            // tears down the holder, the window, and this service.
            com.aeriotv.android.feature.player.RadioMode.stop(this, "media session stop")
            return
        }
        runCatching { miniPlayerSession.dismiss() }
        runCatching { exoWindowState.hide() }
        runCatching { exoHolder.stop() }
        if (mode == com.aeriotv.android.feature.player.ExoWindowState.Mode.Mini) {
            // The mini X's Keep Recent Channels Live decision. The full-screen
            // player makes its own when the exit pops it.
            runCatching { timeshiftController.onMiniClosed("media session stop") }
        }
        // Posted: this runs inside the session's own command dispatch, and
        // stopping the service releases the session.
        mainHandler.post { stop(applicationContext) }
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        val player = mediaSession?.player
        if (player != null && !player.playWhenReady) {
            runCatching { timeshiftController.shutdown("task removed") }
            stopSelf()
        }
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        // Service teardown with no live player left: end any rewind session
        // and delete its directory (no-op while the activity still plays).
        if (exoHolder.let { runCatching { it.player?.isPlaying }.getOrNull() } != true) {
            runCatching { timeshiftController.shutdown("service destroy") }
        }
        scope.cancel()
        mediaSession?.run {
            // Do NOT release the player here -- it's owned by
            // AerioExoPlayerHolder and may still be in use by PlayerScreen.
            release()
        }
        mediaSession = null
        super.onDestroy()
    }

    /**
     * The Android Auto / Assistant browse + play callback. Browse methods walk
     * the [AutoBrowseTree]; play methods resolve the pick into a header-authed,
     * audio-only timeline.
     */
    private inner class LibraryCallback : MediaLibrarySession.Callback {

        // Only the app itself, system-level controllers (Auto, Assistant,
        // Bluetooth, media resumption -- all have MEDIA_CONTENT_CONTROL and
        // show as isTrusted), and known car packages may drive playback.
        // Any other third-party app is rejected to prevent player-state hijack.
        override fun onConnect(
            session: MediaSession,
            controller: MediaSession.ControllerInfo,
        ): MediaSession.ConnectionResult {
            val pkg = controller.packageName
            val isCar = pkg == "com.google.android.projection.gearhead" ||
                pkg == "com.google.android.apps.automotive.templates.host" ||
                pkg.startsWith("com.google.android.gms.car") ||
                packageManager.hasSystemFeature(android.content.pm.PackageManager.FEATURE_AUTOMOTIVE)
            return if (pkg == packageName || controller.isTrusted || isCar) {
                MediaSession.ConnectionResult.accept(
                    MediaSession.ConnectionResult.DEFAULT_SESSION_AND_LIBRARY_COMMANDS
                        .buildUpon().add(RADIO_STOP).build(),
                    MediaSession.ConnectionResult.DEFAULT_PLAYER_COMMANDS,
                )
            } else {
                MediaSession.ConnectionResult.reject()
            }
        }

        override fun onCustomCommand(
            session: MediaSession,
            controller: MediaSession.ControllerInfo,
            customCommand: androidx.media3.session.SessionCommand,
            args: android.os.Bundle,
        ): ListenableFuture<androidx.media3.session.SessionResult> {
            if (customCommand.customAction == RADIO_STOP.customAction) {
                com.aeriotv.android.feature.player.RadioMode.stop(this@AerioMediaPlaybackService, "notification")
                return com.google.common.util.concurrent.Futures.immediateFuture(
                    androidx.media3.session.SessionResult(androidx.media3.session.SessionResult.RESULT_SUCCESS),
                )
            }
            return super.onCustomCommand(session, controller, customCommand, args)
        }

        override fun onGetLibraryRoot(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            params: LibraryParams?,
        ): ListenableFuture<LibraryResult<MediaItem>> = future {
            LibraryResult.ofItem(browseTree.rootItem(), params)
        }

        override fun onGetChildren(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            parentId: String,
            page: Int,
            pageSize: Int,
            params: LibraryParams?,
        ): ListenableFuture<LibraryResult<com.google.common.collect.ImmutableList<MediaItem>>> = future {
            LibraryResult.ofItemList(browseTree.children(parentId), params)
        }

        // Android Auto / Automotive controllers play audio-only (no car
        // surface). EVERY other media-session controller on a PHONE (Bluetooth
        // device, Assistant, system media-resumption, the notification) also
        // routes through these callbacks, and blanking video for them left the
        // foreground player black with audio still running (user report,
        // Pixel 9 Pro XL). Only a real car controller should drop video.
        private fun isCarController(controller: MediaSession.ControllerInfo): Boolean {
            val pkg = controller.packageName
            return pkg == "com.google.android.projection.gearhead" ||
                pkg == "com.google.android.apps.automotive.templates.host" ||
                pkg.startsWith("com.google.android.gms.car") ||
                packageManager.hasSystemFeature(android.content.pm.PackageManager.FEATURE_AUTOMOTIVE)
        }

        // Android Auto / Assistant calls this on connect (and "resume" voice
        // commands) to restart the last session without the user re-browsing.
        // Supporting it is an Auto quality-guideline checklist item; we resume
        // the last channel the holder played, rebuilt against the current
        // LAN/WAN base so a car on cellular gets the remote URL.
        override fun onPlaybackResumption(
            mediaSession: MediaSession,
            controller: MediaSession.ControllerInfo,
        ): ListenableFuture<MediaSession.MediaItemsWithStartPosition> = future {
            // PIN: never resume (Kept Live, Radio Mode, car) into a locked profile.
            if (profileManager.isPinGated()) throw UnsupportedOperationException("profile locked")
            val lastId = exoHolder.currentChannelId
                ?: throw UnsupportedOperationException("no previous channel to resume")
            val info = browseTree.resolveForPlayback(lastId)
                ?: throw UnsupportedOperationException("previous channel no longer available")
            exoHolder.httpHeaders = info.headers
            if (isCarController(controller)) exoHolder.setVideoTrackEnabled(false)
            MediaSession.MediaItemsWithStartPosition(info.items, info.startIndex, C.TIME_UNSET)
        }

        override fun onSetMediaItems(
            mediaSession: MediaSession,
            controller: MediaSession.ControllerInfo,
            mediaItems: MutableList<MediaItem>,
            startIndex: Int,
            startPositionMs: Long,
        ): ListenableFuture<MediaSession.MediaItemsWithStartPosition> = future {
            if (profileManager.isPinGated()) throw UnsupportedOperationException("profile locked")
            val pickedId = mediaItems.getOrNull(startIndex)?.mediaId
                ?: mediaItems.firstOrNull()?.mediaId
            val info = pickedId?.let { browseTree.resolveForPlayback(it) }
            if (info != null) {
                exoHolder.httpHeaders = info.headers
                if (isCarController(controller)) exoHolder.setVideoTrackEnabled(false)
                MediaSession.MediaItemsWithStartPosition(info.items, info.startIndex, C.TIME_UNSET)
            } else {
                MediaSession.MediaItemsWithStartPosition(mediaItems, startIndex, startPositionMs)
            }
        }

        override fun onAddMediaItems(
            mediaSession: MediaSession,
            controller: MediaSession.ControllerInfo,
            mediaItems: MutableList<MediaItem>,
        ): ListenableFuture<MutableList<MediaItem>> = future {
            if (profileManager.isPinGated()) throw UnsupportedOperationException("profile locked")
            val resolved = mediaItems.mapNotNull { item ->
                val info = browseTree.resolveForPlayback(item.mediaId) ?: return@mapNotNull null
                exoHolder.httpHeaders = info.headers
                if (isCarController(controller)) exoHolder.setVideoTrackEnabled(false)
                info.items.getOrNull(info.startIndex)
            }
            if (resolved.isNotEmpty()) resolved.toMutableList() else mediaItems
        }
    }

    /** Bridge a suspend producer to the Guava ListenableFuture the session
     *  callbacks expect. Runs on the session's main thread so player touches
     *  are thread-safe; the repository's suspend reads dispatch internally. */
    private fun <T> future(block: suspend () -> T): ListenableFuture<T> {
        val f = SettableFuture.create<T>()
        scope.launch {
            try {
                f.set(block())
            } catch (t: Throwable) {
                f.setException(t)
            }
        }
        return f
    }

    /** Android TV, where the Cast Connect receiver watches this session. */
    private fun isTvDevice(): Boolean =
        packageManager.hasSystemFeature(android.content.pm.PackageManager.FEATURE_LEANBACK) ||
            packageManager.hasSystemFeature("android.software.leanback")

    private fun ensureChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val mgr = getSystemService(NotificationManager::class.java)
        if (mgr.getNotificationChannel(CHANNEL_ID) != null) return
        val channel = NotificationChannel(
            CHANNEL_ID,
            "Background playback",
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = "Ongoing notification while AerioTV plays audio in the background."
            setShowBadge(false)
        }
        mgr.createNotificationChannel(channel)
    }

    /** The live "Now Playing" notification: real channel + programme (or
     *  "Casting to <TV>" while casting), tappable back into the app. Replaces the
     *  old static "Starting playback..." placeholder that stuck + did nothing. */
    private fun buildNowPlayingNotification(): Notification {
        val casting = castSender.state.value is
            com.aeriotv.android.core.cast.AerioCastSender.State.Connected
        val title = com.aeriotv.android.core.pip.PipState.nowPlayingTitle.ifBlank { "AerioTV" }
        val text = if (casting) {
            val device = (
                castSender.state.value as?
                    com.aeriotv.android.core.cast.AerioCastSender.State.Connected
                )?.deviceName
            if (!device.isNullOrBlank()) "Casting to $device" else "Casting"
        } else {
            com.aeriotv.android.core.pip.PipState.nowPlayingSubtitle.ifBlank { "Live" }
        }
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_launcher)
            .setContentTitle(title)
            .setContentText(text)
            .setContentIntent(launchPi)
            .setOngoing(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            // Discord report (praveen12bnitt): live playback surfaced this
            // plain notification instead of the system media card. The rich
            // Media3 provider replaces it once the session player reports
            // media + state, but until then (and on any path where that swap
            // never fires) a NON-MediaStyle foreground notification is what
            // the OS shows - and it is not eligible for the Quick Settings
            // media carousel. Binding MediaStyle to the session token makes
            // even the placeholder render as a proper media card.
            .apply {
                mediaSession?.let {
                    setStyle(
                        androidx.media.app.NotificationCompat.MediaStyle()
                            .setMediaSession(it.sessionCompatToken),
                    )
                }
            }
            .build()
    }

    private fun startForegroundCompat(notification: Notification) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(
                NOTIF_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK,
            )
        } else {
            @Suppress("DEPRECATION")
            startForeground(NOTIF_ID, notification)
        }
    }

    companion object {
        private const val TAG = "AerioPlaybackService"
        private const val CHANNEL_ID = "aeriotv_background_playback"
        private val RADIO_STOP = androidx.media3.session.SessionCommand("com.aeriotv.android.RADIO_STOP", android.os.Bundle.EMPTY)
        private const val NOTIF_ID = 0xAF

        fun startBackground(context: android.content.Context) {
            val intent = Intent(context, AerioMediaPlaybackService::class.java)
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }

        fun stop(context: android.content.Context) {
            val intent = Intent(context, AerioMediaPlaybackService::class.java)
            context.stopService(intent)
        }
    }
}
