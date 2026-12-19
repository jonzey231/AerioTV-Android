package com.aeriotv.android

import android.app.PictureInPictureParams
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.util.Log
import android.util.Rational
import android.view.KeyEvent
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.CompositionLocalProvider
import androidx.activity.enableEdgeToEdge
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.aeriotv.android.core.pip.enterPip16x9
import com.aeriotv.android.core.playback.AerioMediaPlaybackService
import kotlinx.coroutines.launch
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.collectAsState
import androidx.compose.foundation.background
import androidx.compose.runtime.getValue
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Close
import com.aeriotv.android.core.tv.TvActionMenuDialog
import com.aeriotv.android.core.tv.TvMenuAction
import com.aeriotv.android.core.tv.rememberTvMenuGuard
import androidx.compose.ui.Modifier
import com.aeriotv.android.core.cast.AerioCastReceiverController
import com.aeriotv.android.core.pip.PipState
import com.aeriotv.android.core.playback.AerioExoPlayerHolder
import com.aeriotv.android.core.preferences.AppPreferences
import com.aeriotv.android.core.system.NotificationPermissionGate
import com.aeriotv.android.feature.miniplayer.MiniPlayerSession
import com.aeriotv.android.feature.player.ExoWindowState
import com.aeriotv.android.feature.player.PersistentExoWindow
import com.aeriotv.android.feature.splash.SplashGate
import com.aeriotv.android.ui.theme.AerioTVTheme
import com.aeriotv.android.ui.scale.LocalAppTextScale
import com.aeriotv.android.ui.scale.ProvideAppTextScale
import com.aeriotv.android.ui.theme.AppTheme
import com.aeriotv.android.ui.theme.AppearanceMode
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject
import kotlinx.coroutines.flow.first

@AndroidEntryPoint
class MainActivity : ComponentActivity() {

    @Inject lateinit var appPreferences: AppPreferences
    @Inject lateinit var miniPlayerSession: MiniPlayerSession
    @Inject lateinit var exoHolder: AerioExoPlayerHolder
    @Inject lateinit var profileManager: com.aeriotv.android.core.profiles.ProfileManager
    @Inject lateinit var exoWindowState: ExoWindowState
    @Inject lateinit var castReceiver: AerioCastReceiverController
    @Inject lateinit var castSender: com.aeriotv.android.core.cast.AerioCastSender
    @Inject lateinit var companionHost: com.aeriotv.android.core.cast.companion.CompanionHostController
    @Inject lateinit var homeChannelsPublisher: com.aeriotv.android.core.tv.HomeChannelsPublisher
    @Inject lateinit var timeshiftController: com.aeriotv.android.core.timeshift.TimeshiftController

    /**
     * Most recent deep-link target the activity has received from a
     * `aeriotv://channel/<id>` or `aeriotv://vod/<uuid>` Intent. Read by
     * the Compose tree via [DeepLinkTargetHolder] / a CompositionLocal
     * provider so NavHost can pop straight onto the target route once
     * the active playlist is ready. Drained (set null) after consumption
     * so a second tap on the same notification re-fires correctly.
     */
    private val deepLinkTarget = androidx.compose.runtime.mutableStateOf<DeepLinkTarget?>(null)

    /**
     * Flipped true by [onKeyLongPress] when BACK is HELD on Android TV, to
     * surface the "Exit AerioTV?" confirm (also raised by the root Back
     * fallback in onCreate) (issue #16: the
     * 0.3.0 short-Back rework removed the old exit popup). Read by the Compose
     * tree in [onCreate]; Cancel/dismiss sets it back to false, Close calls finish().
     */
    private val showExitConfirm = androidx.compose.runtime.mutableStateOf(false)

    /** Deadline (uptimeMillis) until which a held D-pad Right is swallowed after
     *  it closed the corner mini-player, so the still-held Right can't scroll the
     *  guide once the mini is gone ("hold position until released"). 0 = not
     *  pinning; cleared on Right release, and self-expires after RIGHT_HOLD_PIN_MS
     *  as a backstop if the release event is missed. */
    private var rightHoldPinUntil = 0L

    /** Remote Control initiative: the live button map. @Volatile because
     *  dispatchKeyEvent reads it on the main thread while the DataStore
     *  collector writes from a coroutine. Defaults keep byte-identical
     *  legacy behavior until the user customizes. */
    @Volatile private var remoteMap: com.aeriotv.android.core.remote.RemoteControlMap =
        com.aeriotv.android.core.remote.RemoteControlMap.DEFAULT

    /** Remote Control A2: true once a deferred long Up/Down fired, so the
     *  release doesn't also fire the short action. */
    private var dpadVertLongFired = false

    /** PR #101: same as [dpadVertLongFired], for the custom LEFT/RIGHT split. */
    private var dpadHorizLongFired = false

    /** PR #101: a captured LEFT/RIGHT ACTION_DOWN was seen, so a stray
     *  ACTION_UP (capture can flip between the DOWN and UP of one press)
     *  never fires the short action on its own. */
    private var dpadHorizDownSeen = false

    /** uptimeMillis of the last horizontal short action or skip dispatched
     *  while a key auto-repeats; bounds a held key to one action per
     *  [DPAD_HORIZ_REPEAT_MS] (scrubStep's own held-scrub throttle). */
    private var dpadHorizLastSeekAt = 0L

    /** GH #94: this press's DOWN was consumed as a skip, so its UP is too. */
    private var dpadHorizSkipActive = false

    /** GH #94 Settings > Player > Skip Without Controls (hot for dispatchKeyEvent). */
    @Volatile private var skipWithoutControls = false

    /**
     * Audit task #22 mini-player resume. The Google TV Streamer remote has
     * no dedicated play/pause key, so we repurpose a double-press of D-pad
     * Select (KEYCODE_DPAD_CENTER, also KEYCODE_ENTER on some remotes) as
     * the "bring me back to fullscreen" affordance while the mini-player is
     * Active. We don't consume the FIRST press - it still acts as a normal
     * Compose click on whatever's focused - and only consume the SECOND
     * press when it lands inside the double-press window AND the mini-player
     * is showing. That keeps single-press OK working in all other contexts.
     */
    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (isTelevisionDevice()) {
            com.aeriotv.android.ui.tv.TvFocusTrace.player(
                "window focus=$hasFocus view=${currentFocus?.javaClass?.simpleName ?: "none"}",
            )
        }
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        com.aeriotv.android.core.app.LaunchWorkHold.noteKey()
        // Android#114: the Learn Button dialog takes the next learnable press.
        com.aeriotv.android.core.remote.LearnedButtons.onCapture?.let { capture ->
            if (com.aeriotv.android.core.remote.LearnedButtons.isLearnable(event.keyCode)) {
                if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) capture(event.keyCode)
                return true
            }
        }
        if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0 &&
            (event.keyCode == KeyEvent.KEYCODE_DPAD_CENTER || event.keyCode == KeyEvent.KEYCODE_ENTER) &&
            isTelevisionDevice()
        ) {
            com.aeriotv.android.ui.tv.TvFocusTrace.player(
                "activity key Center view=${currentFocus?.javaClass?.simpleName ?: "none"} windowFocus=${hasWindowFocus()}",
            )
        }
        // The mini-player no longer hijacks OK. Previously, while the mini was
        // Active, EVERY D-pad Select was consumed (double-press = resume), which
        // trapped the user: a single OK on a guide cell did nothing, so they
        // couldn't start a different channel without restarting the app
        // (Coolwolf report). OK now always reaches Compose, so selecting any
        // channel in the guide plays it fullscreen and supersedes the mini.
        // Resume = just select the channel that's playing in the corner.
        //
        // tvOS parity: Play/Pause on the mini EXPANDS to fullscreen (tvOS
        // NowPlayingManager). Intercept it BEFORE the MediaSession would pause
        // playback, but only while the mini is Active on TV. Single BACK also
        // resumes (handled by the mini overlay's BackHandler).
        // Radio Mode on the TV guide (Apple TV parity, the banner's buttons):
        // Play/Pause switches to video, hold Right stops.
        val radioOnGuide = isTelevisionDevice() &&
            com.aeriotv.android.feature.player.RadioMode.isActive &&
            miniPlayerSession.state.value !is MiniPlayerSession.State.Active &&
            exoWindowState.mode.value != ExoWindowState.Mode.Fullscreen
        if (radioOnGuide && event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0 &&
            (event.keyCode == KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE || event.keyCode == KeyEvent.KEYCODE_MEDIA_PLAY)
        ) {
            android.util.Log.i("AerioTV", "[RADIO] Play/Pause on guide -> Switch to Video Mode")
            com.aeriotv.android.feature.player.RadioMode.requestReturn(this)
            return true
        }
        if (radioOnGuide && event.keyCode == KeyEvent.KEYCODE_DPAD_RIGHT && event.action == KeyEvent.ACTION_DOWN) {
            if (android.os.SystemClock.uptimeMillis() < rightHoldPinUntil) return true
            // Press-down of a possible hold: anchor the guide cell before the
            // first Right moves it (restored after the radio stop).
            if (event.repeatCount == 0) com.aeriotv.android.feature.player.RadioMode.captureGuideFocus?.invoke()
            if (event.isLongPress || event.repeatCount >= MINI_CLOSE_HOLD_REPEAT) {
                com.aeriotv.android.feature.player.RadioMode.stop(this, "hold-right")
                rightHoldPinUntil = android.os.SystemClock.uptimeMillis() + RIGHT_HOLD_PIN_MS
                return true
            }
            if (event.repeatCount >= 1) return true // held below threshold: hold position
        }
        if (event.action == KeyEvent.ACTION_DOWN && isTelevisionDevice() &&
            (event.keyCode == KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE ||
                event.keyCode == KeyEvent.KEYCODE_MEDIA_PLAY) &&
            miniPlayerSession.state.value is MiniPlayerSession.State.Active
        ) {
            // Remote Control map: guide-context playPause slot (mini up =
            // guide frontmost). Default = resumePlayer (today's behavior).
            // ALWAYS consumed here regardless of mapping: falling through
            // would let the MediaSession pause the mini's playback.
            when (remoteMap.guideAction(com.aeriotv.android.core.remote.RemoteSlot.PLAY_PAUSE)) {
                com.aeriotv.android.core.remote.GuideRemoteAction.RESUME_PLAYER ->
                    miniPlayerSession.requestResume()
                com.aeriotv.android.core.remote.GuideRemoteAction.CLOSE_MINI_PLAYER ->
                    closeTvMini("play-pause")
                else -> { /* NONE or an action wired in Phase A2: no-op */ }
            }
            return true
        }
        // Hold D-pad RIGHT while the corner mini-player is Active to close it:
        // stop playback and drop back to a clean guide (tvOS parity; the mini
        // otherwise had no close affordance -- Freyguy report). dispatchKeyEvent
        // sees the key BEFORE Compose focus consumes Right. "Hold position until
        // released" is honored (parity with the guide's hold-Left pin): a single
        // tap (repeatCount 0) still navigates the guide, but the moment Right is
        // HELD (repeatCount >= 1) with the mini up we swallow every repeat so
        // guide focus doesn't scroll during the hold, fire the close at the
        // threshold (isLongPress || repeatCount past MINI_CLOSE_HOLD_REPEAT,
        // ~0.5s), and keep swallowing afterwards (rightHoldPinUntil) until the key
        // is RELEASED, so the still-held Right can't fly focus across the guide
        // once the mini is gone. The pin self-expires after RIGHT_HOLD_PIN_MS as a
        // backstop for a missed release. Same teardown as the X-close / PiP dismiss.
        if (event.keyCode == KeyEvent.KEYCODE_DPAD_RIGHT && event.action == KeyEvent.ACTION_UP) {
            rightHoldPinUntil = 0L
        }
        if (event.action == KeyEvent.ACTION_DOWN && isTelevisionDevice() &&
            event.keyCode == KeyEvent.KEYCODE_DPAD_RIGHT
        ) {
            if (android.os.SystemClock.uptimeMillis() < rightHoldPinUntil) {
                return true   // pinned after close: hold position until release
            }
            val rightLongAction =
                remoteMap.guideAction(com.aeriotv.android.core.remote.RemoteSlot.RIGHT_LONG)
            // Only the two mini-player actions run here; any other mapping
            // (Settings > Remote Control) is the guide grid's to dispatch, so
            // the hold must reach Compose untouched.
            if (miniPlayerSession.state.value is MiniPlayerSession.State.Active &&
                (rightLongAction == com.aeriotv.android.core.remote.GuideRemoteAction.CLOSE_MINI_PLAYER ||
                    rightLongAction == com.aeriotv.android.core.remote.GuideRemoteAction.RESUME_PLAYER)
            ) {
                if (event.isLongPress || event.repeatCount >= MINI_CLOSE_HOLD_REPEAT) {
                    // Remote Control map: guide rightLong slot. Default =
                    // closeMiniPlayer (today's behavior). The hold pin stays
                    // for ANY mapped action so a still-held Right can't fly
                    // focus across the guide after the action fires.
                    when (rightLongAction) {
                        com.aeriotv.android.core.remote.GuideRemoteAction.CLOSE_MINI_PLAYER ->
                            closeTvMini("hold-right")
                        com.aeriotv.android.core.remote.GuideRemoteAction.RESUME_PLAYER ->
                            miniPlayerSession.requestResume()
                        else -> Unit
                    }
                    rightHoldPinUntil = android.os.SystemClock.uptimeMillis() + RIGHT_HOLD_PIN_MS
                    return true
                }
                if (event.repeatCount >= 1) {
                    return true   // held below threshold: hold position, don't scroll
                }
                // repeatCount 0 (a tap): fall through so a short Right still navigates.
            }
        }
        // Live channel surf: D-pad UP/DOWN flips prev/next channel while the
        // FULLSCREEN live player is frontmost, even when its controls overlay is
        // visible. Routing here (before Compose focus) is what makes UP/DOWN win
        // over the chrome pill row + the Options DropdownMenu popup, which would
        // otherwise consume the keys. Gated on exoWindowState.mode == Fullscreen
        // (only the live PlayerScreen sets that; VOD owns its own per-screen
        // player and never touches exoWindowState), so this never fires for VOD
        // or on the guide. Auto-repeat delivers repeated ACTION_DOWNs; the hook's
        // own debounce paces them so a held key surfs one channel at a time. If
        // the hook is null / declines (menu open, setting off, single channel) we
        // fall through so nothing else breaks.
        if (isTelevisionDevice() &&
            (event.keyCode == KeyEvent.KEYCODE_DPAD_UP ||
                event.keyCode == KeyEvent.KEYCODE_DPAD_DOWN) &&
            exoWindowState.mode.value == ExoWindowState.Mode.Fullscreen
        ) {
            // Remote Control map: player upShort/downShort + (A2) upLong/
            // downLong. With NO long assignment (the default map), short
            // presses act immediately on every ACTION_DOWN, exactly the
            // legacy auto-repeat surf. With a long assignment (e.g. the
            // hold-Up = previous-channel zap), the short action is
            // DEFERRED to key release so a hold can fire the long action at
            // the standard threshold instead.
            val isUp = event.keyCode == KeyEvent.KEYCODE_DPAD_UP
            val shortAction = remoteMap.playerAction(
                if (isUp) com.aeriotv.android.core.remote.RemoteSlot.UP_SHORT
                else com.aeriotv.android.core.remote.RemoteSlot.DOWN_SHORT,
            )
            val longAction = remoteMap.playerAction(
                if (isUp) com.aeriotv.android.core.remote.RemoteSlot.UP_LONG
                else com.aeriotv.android.core.remote.RemoteSlot.DOWN_LONG,
            )
            if (!exoWindowState.dpadVerticalCaptured) {
                // Chrome / a scrub HUD / an overlay owns vertical focus right
                // now: hand the keys to Compose untouched. Without this the
                // deferred split below consumes UP/DOWN outright and the
                // on-screen controls become unreachable.
            } else if (longAction == com.aeriotv.android.core.remote.PlayerRemoteAction.NONE) {
                if (event.action == KeyEvent.ACTION_DOWN &&
                    dispatchPlayerAction(shortAction)
                ) return true
                // NONE / unconsumed falls through (legacy flip-off chrome nav).
            } else {
                when (event.action) {
                    KeyEvent.ACTION_DOWN -> {
                        if (event.repeatCount == 0) {
                            dpadVertLongFired = false
                        } else if (!dpadVertLongFired &&
                            (event.isLongPress || event.repeatCount >= MINI_CLOSE_HOLD_REPEAT)
                        ) {
                            dpadVertLongFired = true
                            dispatchPlayerAction(longAction)
                        }
                        return true
                    }
                    KeyEvent.ACTION_UP -> {
                        if (!dpadVertLongFired) dispatchPlayerAction(shortAction)
                        dpadVertLongFired = false
                        return true
                    }
                }
            }
        }
        // Live LEFT/RIGHT on bare fullscreen video. Precedence (Logan
        // 2026-10-04): a CUSTOM Left/Right map first (PR #101, the same
        // short/long split as UP/DOWN above), then Skip Without Controls
        // (GH #94), then the default (PlayerScreen's own Left/Right block).
        if (isTelevisionDevice() &&
            (event.keyCode == KeyEvent.KEYCODE_DPAD_LEFT ||
                event.keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) &&
            exoWindowState.mode.value == ExoWindowState.Mode.Fullscreen
        ) {
            val isLeft = event.keyCode == KeyEvent.KEYCODE_DPAD_LEFT
            val shortSlot = if (isLeft) com.aeriotv.android.core.remote.RemoteSlot.LEFT_SHORT
                else com.aeriotv.android.core.remote.RemoteSlot.RIGHT_SHORT
            val longSlot = if (isLeft) com.aeriotv.android.core.remote.RemoteSlot.LEFT_LONG
                else com.aeriotv.android.core.remote.RemoteSlot.RIGHT_LONG
            val shortAction = remoteMap.playerAction(shortSlot)
            val longAction = remoteMap.playerAction(longSlot)
            val defaults = com.aeriotv.android.core.remote.RemoteControlMap.DEFAULT
            val customHoriz = remoteMap.preset == com.aeriotv.android.core.remote.RemotePreset.CUSTOM &&
                (shortAction != defaults.playerAction(shortSlot) || longAction != defaults.playerAction(longSlot))
            if (event.action == KeyEvent.ACTION_UP && dpadHorizSkipActive) {
                dpadHorizSkipActive = false
                return true
            }
            if (customHoriz) {
                if (!exoWindowState.dpadHorizontalCaptured) {
                    // Chrome / a menu / an overlay / catch-up owns Left/Right
                    // now (or PlayerScreen has not published capture): hand the
                    // keys to Compose, where PlayerScreen's block honors the map.
                } else if (longAction == com.aeriotv.android.core.remote.PlayerRemoteAction.NONE) {
                    if (event.action == KeyEvent.ACTION_DOWN &&
                        shortAction != com.aeriotv.android.core.remote.PlayerRemoteAction.NONE
                    ) {
                        val now = android.os.SystemClock.uptimeMillis()
                        if (event.repeatCount == 0 || now - dpadHorizLastSeekAt >= DPAD_HORIZ_REPEAT_MS) {
                            dpadHorizLastSeekAt = now
                            if (dispatchPlayerAction(shortAction)) return true
                        } else {
                            return true // rate-limited repeat
                        }
                    }
                } else {
                    when (event.action) {
                        KeyEvent.ACTION_DOWN -> {
                            if (event.repeatCount == 0) {
                                dpadHorizLongFired = false
                                dpadHorizDownSeen = true
                            } else if (!dpadHorizLongFired &&
                                (event.isLongPress || event.repeatCount >= MINI_CLOSE_HOLD_REPEAT)
                            ) {
                                dpadHorizLongFired = true
                                dispatchPlayerAction(longAction)
                            }
                            return true
                        }
                        KeyEvent.ACTION_UP -> {
                            if (dpadHorizDownSeen && !dpadHorizLongFired) dispatchPlayerAction(shortAction)
                            dpadHorizLongFired = false
                            dpadHorizDownSeen = false
                            return true
                        }
                    }
                }
            } else if (skipWithoutControls &&
                event.action == KeyEvent.ACTION_DOWN &&
                // Chrome hidden, no scrub HUD, no overlay or menu.
                exoWindowState.dpadVerticalCaptured
            ) {
                val skip = exoWindowState.onSkipRequest
                if (skip != null) {
                    val now = android.os.SystemClock.uptimeMillis()
                    if (event.repeatCount > 0 && now - dpadHorizLastSeekAt < DPAD_HORIZ_REPEAT_MS) {
                        dpadHorizSkipActive = true
                        return true
                    }
                    if (skip(!isLeft)) {
                        dpadHorizLastSeekAt = now
                        dpadHorizSkipActive = true
                        return true
                    }
                }
            }
        }
        // Radio Mode (Android#127): Channel Up / Down switch the audio.
        if (event.action == KeyEvent.ACTION_DOWN &&
            (event.keyCode == KeyEvent.KEYCODE_CHANNEL_UP || event.keyCode == KeyEvent.KEYCODE_CHANNEL_DOWN) &&
            com.aeriotv.android.feature.player.RadioMode.isActive &&
            com.aeriotv.android.feature.player.RadioMode.step(
                this, if (event.keyCode == KeyEvent.KEYCODE_CHANNEL_UP) 1 else -1,
            )
        ) return true
        // Remote Control A2: extended media keys while the fullscreen live
        // player is frontmost (BT/Shield/Onn remotes; the stock Google TV
        // remote lacks them). Slots per the plan's default map: FF/RW =
        // seek, Ch+/Ch- = channel flip.
        if (event.action == KeyEvent.ACTION_DOWN && isTelevisionDevice() &&
            exoWindowState.mode.value == ExoWindowState.Mode.Fullscreen
        ) {
            val mediaSlot = when (event.keyCode) {
                KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> com.aeriotv.android.core.remote.RemoteSlot.FFWD
                KeyEvent.KEYCODE_MEDIA_REWIND -> com.aeriotv.android.core.remote.RemoteSlot.REWIND
                KeyEvent.KEYCODE_CHANNEL_UP -> com.aeriotv.android.core.remote.RemoteSlot.CHANNEL_UP
                KeyEvent.KEYCODE_CHANNEL_DOWN -> com.aeriotv.android.core.remote.RemoteSlot.CHANNEL_DOWN
                else -> null
            }
            if (mediaSlot != null &&
                dispatchPlayerAction(remoteMap.playerAction(mediaSlot))
            ) return true
            // Android#114: a learned button's While Watching action.
            com.aeriotv.android.core.remote.LearnedButtons.current[event.keyCode]?.let { b ->
                if (event.repeatCount == 0 && dispatchPlayerAction(b.player)) return true
            }
        }
        return super.dispatchKeyEvent(event)
    }

    /** Remote Control A2: run a mapped player action. Channel flips go
     *  through the dedicated debounced hook; everything else through the
     *  PlayerScreen executor. Returns true when consumed. */
    private fun dispatchPlayerAction(
        action: com.aeriotv.android.core.remote.PlayerRemoteAction,
    ): Boolean = when (action) {
        com.aeriotv.android.core.remote.PlayerRemoteAction.CHANNEL_UP ->
            exoWindowState.onLiveChannelFlip?.invoke(1) == true
        com.aeriotv.android.core.remote.PlayerRemoteAction.CHANNEL_DOWN ->
            exoWindowState.onLiveChannelFlip?.invoke(-1) == true
        com.aeriotv.android.core.remote.PlayerRemoteAction.NONE -> false
        else -> exoWindowState.onPlayerRemoteAction?.invoke(action) == true
    }

    /**
     * Android TV BACK handling. A SHORT back is routed through the
     * OnBackPressedDispatcher (onKeyUp) so every existing BackHandler still
     * fires (mini resume/dismiss, the guide's double-Back-to-top ladder, nav-up).
     * A LONG back (onKeyLongPress) surfaces the "close AerioTV?" confirm (issue
     * #16). onKeyDown must startTracking() for the long-press to fire at all.
     * Predictive back is off, so this legacy key path is authoritative.
     */
    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        if (keyCode == KeyEvent.KEYCODE_BACK && isTelevisionDevice()) {
            // Arm long-press tracking; the action is decided in onKeyLongPress
            // (resume) or onKeyUp (normal short back).
            event.startTracking()
            if (event.repeatCount > 0) promoteArmedHoldToExit(event)
            return true
        }
        return super.onKeyDown(keyCode, event)
    }

    /** downTime of the Back hold that last raised the exit prompt. */
    private var lastHoldBackDownTime = Long.MIN_VALUE

    /** The guide's mapped Hold Back action; set by GuideScreen only while the
     *  guide owns Back on TV and the backLong slot is not "Do nothing". */
    var guideHoldBackAction: (() -> Unit)? = null

    /** downTime of a Back hold armed for [guideHoldBackAction]. */
    private var armedHoldBackDownTime = Long.MIN_VALUE

    /** Raises the exit prompt for an armed hold that reached [EXIT_PROMPT_HOLD_MS]. */
    private fun promoteArmedHoldToExit(event: KeyEvent): Boolean {
        if (event.downTime != armedHoldBackDownTime) return false
        if (event.eventTime - event.downTime < EXIT_PROMPT_HOLD_MS) return false
        armedHoldBackDownTime = Long.MIN_VALUE
        lastHoldBackDownTime = event.downTime
        showExitPrompt("hold")
        return true
    }

    override fun onKeyLongPress(keyCode: Int, event: KeyEvent): Boolean {
        // Issue #16: holding BACK on Android TV surfaces the "close AerioTV?"
        // confirm. The 0.3.0 short-Back rework (double-Back -> top channel, then
        // finish() with no prompt) left exit undiscoverable and easy to trigger
        // by accident; a deliberate hold restores a confirmable exit. Consuming
        // the long-press cancels the follow-up onKeyUp (event.isCanceled), so the
        // short-Back paths (mini resume, guide back-to-top, nav-up) are untouched.
        if (keyCode == KeyEvent.KEYCODE_BACK && isTelevisionDevice()) {
            // Remote Control initiative (Logan 2026-07-20): while the LIVE
            // player is fullscreen, hold-Back STOPS playback outright (no
            // mini promotion) instead of raising the exit confirm - the
            // deliberate "I'm done watching" gesture. Everywhere else the
            // hold keeps its issue #16 exit-confirm role. Fixed behavior,
            // not a map slot: Back is never remappable.
            if (exoWindowState.mode.value ==
                com.aeriotv.android.feature.player.ExoWindowState.Mode.Fullscreen &&
                exoWindowState.onPlayerRemoteAction?.invoke(
                    com.aeriotv.android.core.remote.PlayerRemoteAction.STOP_PLAYBACK,
                ) == true
            ) {
                return true
            }
            // One prompt and one log line per physical hold: the same held
            // press reached this handler twice in the guide (Streamer
            // 2026-10-14, two "source=hold" lines, same timestamp).
            if (event.downTime == lastHoldBackDownTime) return true
            // Guide Hold Back mapped (Logan 2026-10-15): the long-press only
            // ARMS here. Released before EXIT_PROMPT_HOLD_MS it runs the mapped
            // action (onKeyUp); held that long it raises the fixed Exit
            // AerioTV? prompt instead (onKeyDown repeats). One press, one action.
            if (guideHoldBackAction != null &&
                exoWindowState.mode.value != com.aeriotv.android.feature.player.ExoWindowState.Mode.Fullscreen
            ) {
                armedHoldBackDownTime = event.downTime
                return true
            }
            lastHoldBackDownTime = event.downTime
            showExitPrompt("hold")
            return true
        }
        return super.onKeyLongPress(keyCode, event)
    }

    /** Raised by a screen whose own Back ladder has ended (the guide at now
     *  and the top row), so it reaches the same Exit AerioTV? confirm. */
    fun requestExitPrompt(source: String) = showExitPrompt(source)

    private fun showExitPrompt(source: String) {
        if (showExitConfirm.value) return
        android.util.Log.i("AerioTV", "[BACK] exit prompt shown source=$source")
        showExitConfirm.value = true
    }

    override fun onKeyUp(keyCode: Int, event: KeyEvent): Boolean {
        if (keyCode == KeyEvent.KEYCODE_BACK && isTelevisionDevice()) {
            // A handled long-press cancels this up -> ignore it. Otherwise it's
            // a short press: run the normal back through the dispatcher so the
            // existing BackHandlers / nav still work.
            if (event.isCanceled) {
                if (event.downTime == armedHoldBackDownTime && !promoteArmedHoldToExit(event)) {
                    armedHoldBackDownTime = Long.MIN_VALUE
                    android.util.Log.i("AerioTV", "[BACK] guide Hold Back mapped action")
                    guideHoldBackAction?.invoke()
                }
                return true
            }
            onBackPressedDispatcher.onBackPressed()
            return true
        }
        return super.onKeyUp(keyCode, event)
    }

    override fun onPictureInPictureModeChanged(
        isInPictureInPictureMode: Boolean,
        newConfig: Configuration,
    ) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        PipState.inPictureInPicture.value = isInPictureInPictureMode
        // Closing the PiP window with its X must STOP playback. Android only
        // tells us "PiP ended"; the X-dismiss and the expand-back-to-app land
        // in the same callback. They differ by lifecycle state: on expand the
        // activity is on its way to RESUMED (>= STARTED here); on X-dismiss it
        // was already stopped, so we sit at CREATED. Without this the player
        // singleton kept decoding and audio played on in the background until
        // a force-stop (tester report on 0.2.4/0.2.5). Same teardown order as
        // the player's proven X-close path.
        if (!isInPictureInPictureMode &&
            !lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
        ) {
            runCatching { miniPlayerSession.dismiss() }
            runCatching { exoWindowState.hide() }
            runCatching { exoHolder.stop() }
            // VOD/DVR own a screen-local ExoPlayer the live holder above can't
            // reach; the mounted player screen registers a stop hook so closing
            // its PiP with the X stops it too instead of playing on at the
            // launcher (#120).
            runCatching { PipState.onPipDismissed?.invoke() }
            AerioMediaPlaybackService.stop(this)
        }
    }

    override fun onResume() {
        super.onResume()
        // Re-pin on resume so a fold/unfold display switch (the cover and inner
        // panels expose different display-mode ids) keeps the highest rate.
        requestHighestRefreshRate()
        // GH #40: re-match the output resolution when returning to a live
        // player that is still up (onStop restored native for the home screen).
        resMatchPlayer?.videoSize?.let { vs ->
            if (vs.height > 0) applyContentResolutionMode(vs.width, vs.height)
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        // OUR scheme wins. A warm aeriotv:// link must never be swallowed by
        // Cast's MediaManager: when it claimed the intent the app simply did
        // nothing and a force-stop was the only way to make a deep link work
        // again. Cast load intents never carry the aeriotv scheme.
        val isAerioLink = intent.data?.scheme.equals("aeriotv", ignoreCase = true) ||
            intent.data?.scheme.equals("aerio", ignoreCase = true)
        // Cast Connect (GH #33): a Cast LAUNCH arriving while the app is already
        // up lands here (singleTop). Let MediaManager consume it first; if it was
        // a cast load the receiver's load callback fires and drives playback via
        // the loadRequests collector, so we skip deep-link parsing for it.
        if (!isAerioLink && castReceiver.handleIntent(intent)) return
        // singleTop means a second LAUNCH/aeriotv:// intent arrives here
        // instead of recreating the activity. Capture the URI for the
        // Compose tree.
        captureDeepLinkFrom(intent, coldLaunch = false)
    }

    /**
     * Pull a deep-link target out of [intent.data] when the scheme is
     * `aeriotv`. Supported hosts: `channel`, `vod`, `guide`, `settings`. Path is the id /
     * uuid / guideMatchKey. Anything else is ignored.
     */
    private fun captureDeepLinkFrom(intent: Intent?, coldLaunch: Boolean) {
        val data = intent?.data ?: return
        if (!data.scheme.equals("aeriotv", ignoreCase = true)) return
        val host = data.host?.lowercase() ?: return
        if (host == "setup") {
            val link = data.toString()
            // An old link: already sent, or first seen more than 10 minutes ago
            // (the TV's setup session has ended). A rescan of a live code always
            // opens, cold start or not (Z Fold5, 2026-11-11). Never log the link.
            com.aeriotv.android.core.setup.SetupLinkMarker.ignoreReason(this, link)?.let { why ->
                Log.i("AerioSetup", "[SETUP] camera link ignored: $why (cold=$coldLaunch)")
                return
            }
            deepLinkTarget.value = DeepLinkTarget.DeviceSetup(link)
            return
        }
        val path = data.pathSegments?.firstOrNull()?.takeIf { it.isNotBlank() }
            // Screenshot deep link: a bare aeriotv://settings means the root.
            ?: (if (host == "settings") "root" else return)
        val target = when (host) {
            "channel" -> DeepLinkTarget.Channel(path)
            "vod" -> DeepLinkTarget.Vod(path)
            // Audit #47 Watch Next: resume playback directly (the launcher's
            // continue-watching row semantics), not the detail page.
            "vodplay" -> DeepLinkTarget.VodPlay(
                videoId = path,
                isEpisode = data.getQueryParameter("episode") == "1",
            )
            // Screenshot automation: open Settings on one page. Harmless in
            // release -- it only opens a page the user can already reach.
            "settings" -> DeepLinkTarget.Settings(path)
            "guide" -> {
                val start = data.getQueryParameter("start")?.toLongOrNull()
                    ?: return // no start time => cannot anchor; ignore
                DeepLinkTarget.GuideProgram(path, start)
            }
            else -> null
        } ?: return
        deepLinkTarget.value = target
    }

    /**
     * TV leave-app teardown. onUserLeaveHint does NOT reliably fire on every
     * Android TV launcher's HOME press (verified on the Google TV Streamer:
     * the app backgrounded but onUserLeaveHint never ran, so playback kept
     * going). onStop ALWAYS fires when the activity goes invisible (HOME,
     * overview, app switch, screen off), so the TV stop lives here. Guarded by
     * !isChangingConfigurations so a config-change recreation (which also calls
     * onStop) never kills audio, and by isTelevisionDevice so phones keep their
     * background-audio / PiP behavior. Back-to-mini does NOT stop the activity,
     * so the mini-player keeps playing -- only a real leave triggers this.
     */
    override fun onStop() {
        if (isTelevisionDevice() && !isChangingConfigurations &&
            !com.aeriotv.android.feature.player.RadioMode.isActive
        ) {
            android.util.Log.i("AerioLeave", "onStop: TV leave -> stopping playback")
            stopTvPlaybackOnLeave("onStop")
        }
        // Keep Recent Channels Live: a kept channel stays until the user stops
        // it, a newer keep evicts it, the server ends it, or the app exits
        // (Logan 2026-10-04). Merely leaving the app (share sheet, a
        // screenshot hand-off, the app switcher) is not an exit: releasing
        // here dropped a kept channel 6 s after the keep on the Nothing Phone
        // (20:15:34, onAppEnteredBackground from a screenshot share). Only a
        // finishing activity releases; a process the system later kills
        // takes its sockets with it, and a frozen process's connection ends
        // server side, which the kept filler logs as its release reason.
        if (!isChangingConfigurations && isFinishing) {
            runCatching { timeshiftController.shutdown("app exit") }
        }
        // GH #40: never leave the launcher/home screen on a content-matched
        // resolution; onResume re-applies if a live player is still up.
        restoreDisplayMode()
        super.onStop()
    }

    /**
     * Everything audible stops when the app leaves the foreground on a TV:
     * the single live player AND every Multiview tile (Logan 2026-10-08, the
     * Streamer kept a tile AudioTrack in state:started at the launcher; the
     * tiles belong to the Multiview composable, which a stopped activity does
     * not recompose, so they are stopped here synchronously). A running
     * Multiview then exits on return, the same end state as a Cast stop, so
     * the user never comes back to a grid of stopped tiles.
     */
    /**
     * TV mini player close (hold-Right, a Play/Pause mapped to Close mini
     * player, the guide's mapped close). Same teardown as before, then the
     * phone mini X's Keep Recent Channels Live decision
     * ([com.aeriotv.android.core.timeshift.TimeshiftController.onMiniClosed]),
     * AFTER the holder stops so only one connection is open at a time.
     */
    fun closeTvMini(via: String) {
        android.util.Log.i("AerioTV", "[RETAIN] TV mini close via $via")
        runCatching { miniPlayerSession.dismiss() }
        runCatching { exoWindowState.hide() }
        runCatching { exoHolder.stop() }
        AerioMediaPlaybackService.stop(this)
        runCatching { timeshiftController.onMiniClosed(via) }
    }

    private fun stopTvPlaybackOnLeave(from: String) {
        val miniWasActive = miniPlayerSession.state.value is MiniPlayerSession.State.Active
        runCatching { miniPlayerSession.dismiss() }
        runCatching { exoWindowState.hide() }
        runCatching { exoHolder.stop() }
        // Leaving the app is not an exit for Keep Recent Channels Live (see
        // onStop): a mini that was up keeps its channel like the mini's close.
        if (miniWasActive) runCatching { timeshiftController.onMiniClosed("tv-leave ($from)") }
        if (!com.aeriotv.android.feature.multiview.MultiviewTilePlayers.isEmpty) {
            com.aeriotv.android.feature.multiview.MultiviewTilePlayers.stopAll("TV leave ($from)")
            deepLinkTarget.value = DeepLinkTarget.ExitPlayer
        }
        AerioMediaPlaybackService.stop(this)
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        when {
            // Android TV / leanback: there is no PiP and no music-app
            // background-audio expectation, so leaving the app (HOME / overview)
            // must STOP playback. Without this the live holder + foreground
            // media service keep decoding and audio plays on at the launcher
            // (jonzee222 report): syncAutoEnterPip no-ops with no PiP feature,
            // the API<31 branch never runs on a modern TV, so the old when{}
            // matched nothing and nothing tore down. onUserLeaveHint fires only
            // on a genuine user leave -- never on config-change/fold recreation
            // -- so this cannot kill audio on a recreation. stop() (not
            // destroy()) so a quick relaunch reuses the holder. Same teardown
            // order as the X-close path. Must be FIRST so it short-circuits the
            // audio-only + API<31 video branches on TV.
            // Radio Mode on TV stops when the app leaves the foreground, the
            // same as Apple TV (owner decision 2026-10-14). Phones and tablets
            // keep playing in the background with the media notification
            // (Android#127).
            com.aeriotv.android.feature.player.RadioMode.isActive && isTelevisionDevice() ->
                com.aeriotv.android.feature.player.RadioMode.stop(this, "app backgrounded, TV")
            com.aeriotv.android.feature.player.RadioMode.isActive ->
                AerioMediaPlaybackService.startBackground(this)
            isTelevisionDevice() -> stopTvPlaybackOnLeave("onUserLeaveHint")
            // Audio-only: never enter PiP. Keep a foreground media notification
            // alive so audio continues with status-bar + lock-screen controls.
            PipState.audioPlaybackActive.value -> {
                // MediaSession picks up title / subtitle / artwork from
                // MediaItem.mediaMetadata automatically; no extras needed.
                AerioMediaPlaybackService.startBackground(this)
            }
            // Video on API < 31 has no setAutoEnterEnabled, so trigger PiP here.
            // API 31+ auto-enters via the params synced in syncAutoEnterPip.
            PipState.videoPlaybackActive.value &&
                Build.VERSION.SDK_INT < Build.VERSION_CODES.S -> enterPip16x9()
        }
    }

    override fun onDestroy() {
        com.aeriotv.android.feature.player.DisplayFrameRateMatcher.onRateRequested = null
        com.aeriotv.android.feature.player.DisplayFrameRateMatcher.onVodDetached = null
        // Explicit app exit (Back -> Exit dialog -> finish) must stop playback.
        // The ExoPlayer holder + media session are process-scoped singletons, so
        // without this they keep decoding audio after the activity is gone (the
        // "audio still plays after Exit" report). Gated on isFinishing so a
        // config-change recreation doesn't kill playback; HOME / leave keeps
        // playing via onUserLeaveHint, which does NOT finish the activity.
        if (isFinishing) {
            runCatching { com.aeriotv.android.feature.player.RadioMode.stop(this, "app exit") }
            runCatching { miniPlayerSession.dismiss() }
            runCatching { exoWindowState.hide() }
            runCatching { exoHolder.destroy() }
            runCatching { timeshiftController.shutdown("activity destroy") }
            AerioMediaPlaybackService.stop(this)
        }
        super.onDestroy()
    }

    /**
     * Mirror [PipState.videoPlaybackActive] into the window's PiP params so the
     * system auto-enters Picture-in-Picture on leave (API 31+). No-op on older
     * versions (handled by onUserLeaveHint) and on devices without PiP.
     */
    private fun syncAutoEnterPip(videoActive: Boolean) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return
        if (!packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE)) return
        // Modern Google TV / Android TV DOES support PiP (the Google TV
        // Streamer auto-entered PiP on HOME), which kept audio + video playing
        // at the launcher -- the "audio keeps playing after leaving" report.
        // tvOS parity is: leaving the app STOPS playback (done in onStop). So
        // never auto-enter PiP on a TV; phones keep auto-PiP.
        val enable = videoActive && !isTelevisionDevice()
        runCatching {
            setPictureInPictureParams(
                PictureInPictureParams.Builder()
                    .setAspectRatio(Rational(16, 9))
                    .setAutoEnterEnabled(enable)
                    .build(),
            )
        }
    }

    /**
     * Opt the window into the display's highest-refresh-rate mode at the current
     * resolution (e.g. 120Hz on the Z Fold panels) so the UI renders at the full
     * panel rate instead of being held at 60Hz. Samsung One UI in particular runs
     * apps that don't request a mode at 60Hz, and Android's frame-rate "category"
     * keeps non-voting surfaces low; pinning preferredDisplayModeId is the
     * documented opt-in. Filters to the current resolution so we never switch the
     * panel's pixel size, only its refresh rate. No-op when one mode exists.
     */
    /**
     * True for Android TV / leanback set-top boxes (Mecool, Shield, Google TV
     * Streamer, etc). FEATURE_LEANBACK is the canonical TV signal; the uiMode
     * check is a belt-and-braces fallback for boxes that under-report it.
     */
    private fun isTelevisionDevice(): Boolean {
        if (packageManager.hasSystemFeature(PackageManager.FEATURE_LEANBACK)) return true
        val mode = resources.configuration.uiMode and Configuration.UI_MODE_TYPE_MASK
        return mode == Configuration.UI_MODE_TYPE_TELEVISION
    }

    private fun requestHighestRefreshRate() {
        // User report (v0.1.6, Mecool KM2 Plus / Amlogic S905X4): "the screen
        // goes black when opening the app." Pinning preferredDisplayModeId
        // forces an HDMI display-mode switch, and TV boxes (Amlogic especially)
        // do a full black-screen re-handshake on ANY mode change. This routine
        // exists for Samsung Z Fold panels, where 60->120Hz switching is
        // seamless and worthwhile; on a TV the panel is already at its native
        // rate, so the only effect is a black flash on every resume for zero
        // gain. Skip it on TV/leanback devices; keep it for phones + foldables.
        if (isTelevisionDevice()) return
        val disp = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            display
        } else {
            @Suppress("DEPRECATION") windowManager.defaultDisplay
        } ?: return
        val current = disp.mode ?: return
        val best = disp.supportedModes
            .filter {
                it.physicalWidth == current.physicalWidth &&
                    it.physicalHeight == current.physicalHeight
            }
            .maxByOrNull { it.refreshRate } ?: return
        if (window.attributes.preferredDisplayModeId != best.modeId) {
            window.attributes = window.attributes.apply {
                preferredDisplayModeId = best.modeId
            }
        }
    }

    // ------------------------------------------------------------------
    // GH #38 / #40: user-opted display-mode control (TV boxes).
    //
    // Both features deliberately pin `preferredDisplayModeId`, which on a TV
    // box is a real HDMI mode change (brief black flash). That is exactly what
    // the user opted into: #38 does ONE switch at launch so the display is
    // already on their content rate before the first tune; #40 switches to the
    // content's resolution class so the TV does the upscaling. Distinct from
    // the FORBIDDEN frame-rate-matching pin (25Hz-override regression): these
    // are explicit user choices, default off. Match Frame Rate (Android#134)
    // pins only the 50 / 59.94 / 60 class at the CURRENT size; it never
    // requests a sub-mode rate. The framework-arbitrated Surface.setFrameRate
    // hint (API 31+) still runs alongside.
    // ------------------------------------------------------------------

    /** True while GH #40 matching is enabled in Settings. */
    private var matchContentResolutionEnabled = false
    /** Android#134: the app's own same-resolution mode pick, independent of
     *  resolution. True only for Match Frame Rate = Always (#168). */
    private var matchFrameRateEnabled = false
    /** Non-zero once #40 switched the mode; cleared on restore. */
    private var resolutionModeApplied = false
    private var resMatchListener: androidx.media3.common.Player.Listener? = null
    private var resMatchPlayer: androidx.media3.exoplayer.ExoPlayer? = null

    private fun currentDisplay(): android.view.Display? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) display
        else @Suppress("DEPRECATION") windowManager.defaultDisplay

    /** GH #38: pin the startup refresh rate (current resolution preserved).
     *  Once per PROCESS, not per Activity: a display-mode switch can still
     *  recreate the Activity (density is in configChanges, but OEMs vary),
     *  and re-pinning mid-session would fight the GH #40 restore. */
    private fun applyStartupRefreshRate(wire: String) {
        if (startupRefreshApplied) return
        startupRefreshApplied = true
        if (!isTelevisionDevice() || wire == "off") return
        val target = wire.toFloatOrNull() ?: return
        val disp = currentDisplay() ?: return
        val current = disp.mode ?: return
        val best = disp.supportedModes
            .filter {
                it.physicalWidth == current.physicalWidth &&
                    it.physicalHeight == current.physicalHeight
            }
            // 59.94 vs 60 need tolerance; pick the closest within half a hertz.
            .filter { kotlin.math.abs(it.refreshRate - target) < 0.5f }
            .minByOrNull { kotlin.math.abs(it.refreshRate - target) } ?: return
        if (current.modeId == best.modeId) return
        Log.i(TAG, "GH#38 startup refresh: ${current.refreshRate} -> ${best.refreshRate}")
        window.attributes = window.attributes.apply { preferredDisplayModeId = best.modeId }
    }

    /** Frankie B. freeze (Discord, logs 2026-08-04): post-switch wedge
     *  watchdog. Cancelled on player swap so it can never act on a
     *  different stream than the one it observed. */
    private var resModeWatchdogJob: kotlinx.coroutines.Job? = null

    /** How long after a mid-playback HDMI mode change the watchdog waits
     *  before checking that video frames are flowing again. Long enough
     *  to cover the mode change plus a normal post-switch re-buffer
     *  (his log shows healthy recoveries at 5-7s). */
    private val resModeWedgeCheckMs = 8000L

    /** Content rate class the frame-rate matcher last requested (0 = unknown). */
    private var lastContentRate = 0f
    private var lastModeSwitchAt = 0L

    /** The matcher measured a new content rate class. When the resolution
     *  matcher is on and the current mode's refresh does not match, pick the
     *  same-size mode that does (2160p50 for 50 fps content on a 60 Hz mode:
     *  the seamless path cannot do that switch, and 50-on-60 plays with a
     *  3:2 cadence that reads as slow motion - Logan, Streamer 2026-09-02). */
    private fun onContentRateRequested(rate: Float) {
        lastContentRate = rate
        // Android#134: gated by Match Frame Rate alone (Always only; Follow
        // System Setting leaves the switch to the framework-arbitrated vote,
        // #168). The mode pick below keeps the current physical size, so
        // this never changes resolution.
        if (!matchFrameRateEnabled || !isTelevisionDevice()) return
        // The player the matcher measured (VOD builds its own), else live.
        val player = com.aeriotv.android.feature.player.DisplayFrameRateMatcher.attachedPlayer
            ?: resMatchPlayer ?: return
        if (!player.playWhenReady) return
        val disp = currentDisplay() ?: return
        val current = disp.mode ?: return
        // The request is a snapped standard rate (50 / 59.94 / 60), so 60 vs
        // 59.94 is a real difference: a 0.5 tolerance left a 59.94 request
        // sitting on the 60 Hz mode.
        if (kotlin.math.abs(current.refreshRate - rate) <= 0.03f) return
        // Too soon after the resolution switch: defer, never drop (the
        // Streamer measured 50 fps 2.93s after the 2160p switch and the
        // request was lost to a 3s guard).
        val sinceSwitch = android.os.SystemClock.elapsedRealtime() - lastModeSwitchAt
        if (sinceSwitch < 3000L) {
            window.decorView.postDelayed({ if (lastContentRate == rate) onContentRateRequested(rate) }, 3000L - sinceSwitch + 100L)
            return
        }
        val best = disp.supportedModes
            .filter { it.physicalWidth == current.physicalWidth && it.physicalHeight == current.physicalHeight }
            .filter { kotlin.math.abs(it.refreshRate - rate) <= 0.5f }
            .minByOrNull { kotlin.math.abs(it.refreshRate - rate) } ?: return
        if (best.modeId == current.modeId) return
        Log.i(TAG, "GH#40 content rate match: ${"%.2f".format(rate)}fps -> mode ${best.physicalWidth}x${best.physicalHeight}@${best.refreshRate}")
        lastModeSwitchAt = android.os.SystemClock.elapsedRealtime()
        com.aeriotv.android.feature.player.DisplayModeSwitchSignal.raise()
        window.attributes = window.attributes.apply { preferredDisplayModeId = best.modeId }
        resolutionModeApplied = true
    }

    /** GH #40: switch the display to the content's resolution class. */
    private fun applyContentResolutionMode(videoW: Int, videoH: Int) {
        if (!matchContentResolutionEnabled || !isTelevisionDevice()) return
        if (resolutionMatchUnsupported) return
        if (videoH <= 0) return
        val disp = currentDisplay() ?: return
        val current = disp.mode ?: return
        // Content -> output class. Anything below 720p still outputs 720p
        // (the issue's "min" rule: never output below the smallest class).
        val targetH = when {
            videoH >= 1600 -> 2160
            videoH >= 900 -> 1080
            else -> 720
        }
        if (current.physicalHeight == targetH) return
        // Refresh class: keep the CURRENT class here (the matcher's last
        // rate belongs to the previous channel); onContentRateRequested
        // moves to the content's rate once it has been measured.
        val wantRate = current.refreshRate
        val best = disp.supportedModes
            .filter { it.physicalHeight == targetH }
            .sortedWith(
                compareBy(
                    { kotlin.math.abs(it.refreshRate - wantRate) > 0.5f },
                    { -it.refreshRate },
                ),
            )
            .firstOrNull() ?: return
        Log.i(TAG, "GH#40 content res match: ${videoW}x$videoH -> mode ${best.physicalWidth}x${best.physicalHeight}@${best.refreshRate} (want ${"%.2f".format(wantRate)}Hz)")
        lastModeSwitchAt = android.os.SystemClock.elapsedRealtime()
        val widthDpBefore = resources.configuration.screenWidthDp
        com.aeriotv.android.feature.player.DisplayModeSwitchSignal.raise()
        window.attributes = window.attributes.apply { preferredDisplayModeId = best.modeId }
        resolutionModeApplied = true
        // GH #113: catch boxes that resize the display without rescaling it.
        verifyDisplayScaleAfterModeSwitch(widthDpBefore)
        // Frankie B.'s Chromecast logs (2026-08-04): onVideoSizeChanged fires
        // at first frame, so this switch lands UNDER the active decode. The
        // HDMI re-handshake tears the codec's output surface (SurfaceUtils
        // reconnect + ACodec re-init in his log); most devices ride through
        // with a brief re-buffer, but Amlogic decoders sometimes wedge video
        // output entirely ("freezes completely on 4K footage") with no error
        // event, so nothing recovers. Playback is deliberately NOT paused
        // (Logan 2026-08-16) - healthy devices pay nothing. Instead a
        // watchdog samples the video decoder's rendered-frame counter and,
        // if no frame has rendered by the check, re-prepares at the live
        // edge - the same recovery a manual channel re-tap performs.
        val player = resMatchPlayer
        if (player != null && player.playWhenReady) {
            val countersBefore = player.videoDecoderCounters
            val renderedBefore = countersBefore?.renderedOutputBufferCount ?: 0
            resModeWatchdogJob?.cancel()
            resModeWatchdogJob = lifecycleScope.launch {
                kotlinx.coroutines.delay(resModeWedgeCheckMs)
                // Same instance only: a channel change during the window
                // swaps players, and the new one manages itself.
                val p = resMatchPlayer ?: return@launch
                if (p !== player || !p.playWhenReady) return@launch
                val countersNow = p.videoDecoderCounters ?: return@launch
                // The reconfigure may re-init the codec, replacing the
                // counters object and resetting its totals - a NEW object
                // with rendered frames is a healthy recovery, so the
                // baseline only carries over when the object survived.
                val baseline =
                    if (countersNow === countersBefore) renderedBefore else 0
                if (countersNow.renderedOutputBufferCount > baseline) return@launch
                Log.w(
                    TAG,
                    "GH#40 video wedged after mode switch " +
                        "(rendered=${countersNow.renderedOutputBufferCount} " +
                        "baseline=$baseline state=${p.playbackState}); re-preparing",
                )
                p.seekToDefaultPosition()
                p.prepare()
            }
        }
    }

    /**
     * GH #113 (Google TV Streamer, Android 14): some TV boxes change the
     * display's pixel size for an app-pinned mode but do NOT re-derive the
     * display density with it. The UI's dp space then halves (960dp wide at
     * 2160p/640dpi becomes 480dp at 1080p/640dpi) and every pixel of the app,
     * player chrome and guide alike, is drawn at double size and clipped by
     * the screen edges. Nothing in the app can fix the box's density, so the
     * only safe answer is to notice it and hand the mode back.
     *
     * Detection: a display whose density tracks the mode keeps the SAME
     * screenWidthDp across the switch; a display whose density is frozen
     * reports a screenWidthDp that moved with the pixels. When that happens
     * the pin is released and resolution matching stays off for the rest of
     * the process (re-enabling it would just flash the same broken layout).
     */
    private var resolutionMatchUnsupported = false
    private var resModeScaleCheckJob: kotlinx.coroutines.Job? = null

    private fun verifyDisplayScaleAfterModeSwitch(widthDpBefore: Int) {
        if (widthDpBefore <= 0) return
        resModeScaleCheckJob?.cancel()
        resModeScaleCheckJob = lifecycleScope.launch {
            // The HDMI re-handshake plus the configuration delivery take a
            // couple of seconds on these boxes; sample once it has settled.
            kotlinx.coroutines.delay(3000L)
            if (!resolutionModeApplied) return@launch
            val widthDpNow = resources.configuration.screenWidthDp
            if (widthDpNow <= 0) return@launch
            val drift = kotlin.math.abs(widthDpNow - widthDpBefore).toFloat() / widthDpBefore
            if (drift <= 0.15f) return@launch
            Log.w(
                TAG,
                "GH#113 display density did not follow the mode change " +
                    "(screenWidthDp $widthDpBefore -> $widthDpNow); " +
                    "disabling resolution matching for this session",
            )
            resolutionMatchUnsupported = true
            restoreDisplayMode()
        }
    }

    /** GH #40: hand the mode choice back to the system (native/UI mode). */
    private fun restoreDisplayMode() {
        if (!resolutionModeApplied) return
        Log.i(TAG, "GH#40 restore display mode")
        resModeScaleCheckJob?.cancel()
        resModeScaleCheckJob = null
        window.attributes = window.attributes.apply { preferredDisplayModeId = 0 }
        resolutionModeApplied = false
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Root Back fallback (Logan 2026-10-14): registered FIRST and without
        // a lifecycle owner, so it sits at the bottom of the dispatcher stack
        // for the Activity's life. Every Compose BackHandler (tab ladders,
        // sheets, the guide's back-to-top, the player minimize) and the
        // NavHost pop run before it; a Back that none of them consumes lands
        // here and raises the Exit AerioTV? confirm instead of the default
        // finish. Phone, tablet, and TV alike.
        onBackPressedDispatcher.addCallback(object : androidx.activity.OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                showExitPrompt("back")
            }
        })
        // Fresh launch only: hold tab content off focus until the top bar's
        // cold-start pull lands on the landing tab's pill.
        com.aeriotv.android.ui.tv.TvColdStartFocus.pending = savedInstanceState == null
        // GH#40 rate match: the seamless matcher reports the content rate
        // class; pick a same-size display mode at that rate when needed.
        com.aeriotv.android.feature.player.DisplayFrameRateMatcher.onRateRequested = { rate ->
            runOnUiThread { onContentRateRequested(rate) }
        }
        com.aeriotv.android.feature.player.DisplayFrameRateMatcher.onVodDetached = {
            // VOD left: drop its rate pin unless live playback is active.
            val live = resMatchPlayer
            if (live == null || !live.playWhenReady || live.mediaItemCount == 0) {
                lastContentRate = 0f
                restoreDisplayMode()
            }
        }
        enableEdgeToEdge()
        // Remote Control initiative: keep the button map hot for
        // dispatchKeyEvent (which cannot suspend).
        lifecycleScope.launch {
            appPreferences.effectiveRemoteControlMap.collect { map ->
                remoteMap = map
                // Same "custom Left/Right" test as the live dispatch below.
                val defaults = com.aeriotv.android.core.remote.RemoteControlMap.DEFAULT
                val slots = listOf(
                    com.aeriotv.android.core.remote.RemoteSlot.LEFT_SHORT,
                    com.aeriotv.android.core.remote.RemoteSlot.LEFT_LONG,
                    com.aeriotv.android.core.remote.RemoteSlot.RIGHT_SHORT,
                    com.aeriotv.android.core.remote.RemoteSlot.RIGHT_LONG,
                )
                val custom = map.preset == com.aeriotv.android.core.remote.RemotePreset.CUSTOM &&
                    slots.any { map.playerAction(it) != defaults.playerAction(it) }
                com.aeriotv.android.feature.player.VodHiddenChromeScrub.customLeftShort =
                    if (custom) map.playerAction(com.aeriotv.android.core.remote.RemoteSlot.LEFT_SHORT) else null
                com.aeriotv.android.feature.player.VodHiddenChromeScrub.customRightShort =
                    if (custom) map.playerAction(com.aeriotv.android.core.remote.RemoteSlot.RIGHT_SHORT) else null
            }
        }
        lifecycleScope.launch {
            appPreferences.learnedRemoteButtons.collect {
                com.aeriotv.android.core.remote.LearnedButtons.current = it
            }
        }
        lifecycleScope.launch {
            appPreferences.skipWithoutControls.collect {
                skipWithoutControls = it
                com.aeriotv.android.feature.player.VodHiddenChromeScrub.skipWithoutControls = it
            }
        }
        // Audit #47: keep the Android TV launcher's channel row + Watch Next
        // in sync. No-op on phones/tablets (FEATURE_LEANBACK gate inside).
        homeChannelsPublisher.start(lifecycleScope)
        // Auto-Rotate (Logan 2026-08-07): phones/tablets follow the sensor
        // by default; when disabled, freeze the activity in its current
        // orientation. TVs never rotate - skip entirely. The player's
        // forced-landscape toggle overrides this while engaged and restores
        // through AutoRotateState.restingOrientation.
        if (!isTelevisionDevice()) {
            lifecycleScope.launch {
                appPreferences.autoRotate.collect { enabled ->
                    com.aeriotv.android.core.preferences.AutoRotateState.enabled = enabled
                    val forcedLandscape = requestedOrientation ==
                        android.content.pm.ActivityInfo.SCREEN_ORIENTATION_USER_LANDSCAPE
                    if (!forcedLandscape) {
                        requestedOrientation =
                            com.aeriotv.android.core.preferences.AutoRotateState.restingOrientation
                    }
                }
            }
        }
        // GH #38: one-shot startup refresh-rate pin (first emitted value only -
        // changing the setting later applies on next launch, avoiding a live
        // HDMI re-handshake underneath a playing stream).
        lifecycleScope.launch {
            applyStartupRefreshRate(appPreferences.startupRefreshRate.first())
        }
        // GH #40: watch the live player for video-size changes and match the
        // output resolution while enabled. Restores on player teardown, on
        // disable, and in onStop (don't leave the home screen at 1080p).
        lifecycleScope.launch {
            appPreferences.matchContentResolution.collect { enabled ->
                matchContentResolutionEnabled = enabled
                if (!enabled) {
                    restoreDisplayMode()
                    // Rate matching survives on its own (Android#134).
                    if (lastContentRate > 0f) onContentRateRequested(lastContentRate)
                } else resMatchPlayer?.videoSize?.let { vs ->
                    if (vs.height > 0) applyContentResolutionMode(vs.width, vs.height)
                }
            }
        }
        lifecycleScope.launch {
            appPreferences.matchFrameRateMode.collect { mode ->
                val enabled = mode == com.aeriotv.android.core.preferences.MatchFrameRateMode.ALWAYS
                matchFrameRateEnabled = enabled
                // jonzey231/AerioTV-Android#168: the Surface.setFrameRate vote
                // runs for Follow System Setting and Always, never for Off
                // (switching to Off clears any vote in place).
                com.aeriotv.android.feature.player.DisplayFrameRateMatcher.setUserMatchEnabled(mode.votes)
                if (!enabled) {
                    restoreDisplayMode()
                    // Resolution matching survives on its own.
                    resMatchPlayer?.videoSize?.let { vs ->
                        if (vs.height > 0) applyContentResolutionMode(vs.width, vs.height)
                    }
                } else if (lastContentRate > 0f) {
                    onContentRateRequested(lastContentRate)
                }
            }
        }
        lifecycleScope.launch {
            exoHolder.playerInstance.collect { p ->
                resMatchPlayer?.let { old -> resMatchListener?.let(old::removeListener) }
                resMatchListener = null
                resModeWatchdogJob?.cancel()
                resModeWatchdogJob = null
                resMatchPlayer = p
                if (p == null) {
                    restoreDisplayMode()
                    return@collect
                }
                val listener = object : androidx.media3.common.Player.Listener {
                    override fun onVideoSizeChanged(videoSize: androidx.media3.common.VideoSize) {
                        if (videoSize.height > 0) {
                            applyContentResolutionMode(videoSize.width, videoSize.height)
                        }
                    }
                    override fun onPlaybackStateChanged(playbackState: Int) {
                        // The holder's stop() (mini-close, 3rd-Back dismiss) keeps
                        // the player instance for reuse, so the null-instance
                        // restore above never sees it. A deliberate stop is
                        // IDLE + cleared media items, but ExoPlayer delivers this
                        // callback synchronously INSIDE stop(), before the holder's
                        // clearMediaItems() has run (observed items=1 here). Defer
                        // one main-loop hop so the playlist state has settled;
                        // reloads re-set an item before/at prepare, so they still
                        // never match idle-with-no-items.
                        if (playbackState == androidx.media3.common.Player.STATE_IDLE) {
                            window.decorView.post {
                                val pl = resMatchPlayer ?: return@post
                                if (pl.playbackState == androidx.media3.common.Player.STATE_IDLE &&
                                    pl.mediaItemCount == 0
                                ) {
                                    restoreDisplayMode()
                                }
                            }
                        }
                    }
                }
                p.addListener(listener)
                resMatchListener = listener
                // Initial-size catch-up ONLY for a player that is actually
                // playing something. A stopped holder player retains its last
                // videoSize; re-applying it on Activity recreate re-pinned the
                // content mode with nothing on screen (00:29 recreate loop).
                if (p.mediaItemCount > 0 &&
                    p.playbackState != androidx.media3.common.Player.STATE_IDLE
                ) {
                    p.videoSize.let { vs ->
                        if (vs.height > 0) applyContentResolutionMode(vs.width, vs.height)
                    }
                }
            }
        }
        // TV soft-input mode history (GH #1 and two user reports):
        //  - RESIZE originally fed a per-frame recompose + bring-into-view
        //    loop (the onboarding jiggle) -> switched to PAN.
        //  - PAN slid the whole window up and exposed black behind the
        //    keyboard -> switched to ADJUST_NOTHING.
        //  - ADJUST_NOTHING left the keyboard COVERING lower form fields
        //    (no insets, so nothing scrolls them clear).
        // RESIZE is correct again now that both root causes are fixed at the
        // source: TvImeNoJitterBringIntoViewSpec deadbands the 1px scroll
        // oscillation, and the keyboard-on-OK gate means the IME only opens
        // on a deliberate click, so the focused field is scrolled above the
        // keyboard by ordinary inset handling and is never covered.
        if (isTelevisionDevice()) {
            @Suppress("DEPRECATION")
            window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        }
        // Keep the window's PiP params in sync with player video state so the
        // system auto-enters Picture-in-Picture when the user leaves the app while
        // video is playing (API 31+). Audio-only is excluded -- onUserLeaveHint
        // surfaces a background media notification for that case instead.
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                PipState.videoPlaybackActive.collect { syncAutoEnterPip(it) }
            }
        }
        // Debug-only auto-load hook so dev iteration on emulators doesn't have to fight
        // Gboard's stylus tutorial when typing test URLs. Hard-gated behind BuildConfig.DEBUG
        // so release builds NEVER accept a URL via intent extra. Production deep-link
        // handling will introduce its own intent-filter when needed, not this path.
        val initialUrl = if (BuildConfig.DEBUG) intent?.getStringExtra("url") else null
        val initialEpgUrl = if (BuildConfig.DEBUG) intent?.getStringExtra("epg") else null
        val initialApiKey = if (BuildConfig.DEBUG) intent?.getStringExtra("apikey") else null
        // Cast Connect (GH #33) SENDER: warm CastContext so the phone/tablet can
        // discover cast devices and show the Cast button. No-op on a Cast-disabled
        // build (no App ID) or a device without Google Play services.
        // Skipped on TV: the TV is a Cast Connect RECEIVER (CastReceiverContext), never a sender.
        if (!isTelevisionDevice()) runCatching { castSender.warm(this) }
        // Cast Connect (GH #33): observe validated cast loads and route each into
        // the SAME deep-link path a channel/vod tap uses, so the fullscreen player
        // mounts the persistent surface and plays the raw TS with video enabled.
        // Starting the media service guarantees the MediaSession exists so the
        // sender gets play/pause + now-playing status back. No-op off Android TV.
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                castReceiver.loadRequests.collect { req ->
                    deepLinkTarget.value = when (req.kind) {
                        AerioCastReceiverController.Kind.LIVE ->
                            DeepLinkTarget.Channel(req.mediaId)
                        AerioCastReceiverController.Kind.VOD ->
                            DeepLinkTarget.Vod(req.mediaId)
                    }
                    runCatching { AerioMediaPlaybackService.startBackground(this@MainActivity) }
                }
            }
        }
        // Cast card X / STOP (2026-09-13): the sender stopped playback, so leave
        // the player and land on Live TV, the same end state the companion
        // remote's stop produces. Playback itself is already stopped by the
        // receiver controller; this is navigation only. No-op off Android TV.
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                castReceiver.exitRequests.collect {
                    deepLinkTarget.value = DeepLinkTarget.ExitPlayer
                }
            }
        }
        // GH #178 follow-up: a media session STOP (notification, lock screen,
        // Bluetooth) closed the full-screen player, possibly while the app
        // was in the background. Leave the player route the way the chrome X
        // does, so the app never comes back to a black player with no card.
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                exoHolder.sessionStopExits.collect {
                    deepLinkTarget.value = DeepLinkTarget.ExitPlayer
                }
            }
        }
        // Multiview over Cast Connect: the receiver already staged the
        // channels; navigate to Multiview. No-op off Android TV.
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                castReceiver.multiviewRequests.collect {
                    deepLinkTarget.value = DeepLinkTarget.OpenMultiview
                }
            }
        }
        // GH #33 companion VOD/DVR: a paired phone asked this TV to play a movie /
        // episode / recording. Route through the same deep-link navigation the
        // cast loads use; the VodPlay/RecordingPlay targets AUTOPLAY (straight to
        // the VOD player, not the detail screen).
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                companionHost.playRequests.collect { req ->
                    deepLinkTarget.value = when (req) {
                        is com.aeriotv.android.core.cast.companion.CompanionHostController.PlayRequest.Vod ->
                            DeepLinkTarget.VodPlay(req.videoId, req.isEpisode)
                        is com.aeriotv.android.core.cast.companion.CompanionHostController.PlayRequest.Recording ->
                            DeepLinkTarget.RecordingPlay(req.url, req.title)
                        // The phone card's X: not a play, an exit back to Live TV.
                        com.aeriotv.android.core.cast.companion.CompanionHostController.PlayRequest.Exit ->
                            DeepLinkTarget.ExitPlayer
                    }
                }
            }
        }
        // Cast Connect: the initial LAUNCH that started the activity as a receiver
        // arrives as the launch intent. Hand it to MediaManager before deep-link
        // parsing; if consumed, the load callback drives navigation above.
        val castLaunch = castReceiver.handleIntent(intent)
        // Audit task #47: parse the launching intent's data URI for a
        // aeriotv:// deep link. The Compose tree consumes deepLinkTarget
        // via a top-level effect, navigates, then clears it.
        // A launch intent the system rebuilt (from Recents, or a restore with
        // saved state) is not a new request: replaying its link reopened an
        // old Set up sheet after the process was killed (Nothing Phone,
        // 2026-11-10). SetupLinkMarker covers the launcher case, which
        // carries no such flag: a link already sent, or first seen more than
        // 10 minutes ago, is ignored.
        val replayed = savedInstanceState != null ||
            (intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY) != 0
        if (!castLaunch && !replayed) captureDeepLinkFrom(intent, coldLaunch = true)
        setContent {
            val theme by appPreferences.displayedTheme.collectAsState(initial = AppTheme.Aerio)
            // DEFAULT MUST be Dark: the initial (pre-first-emission) value AND
            // the persisted-absence value both resolve to Dark, so an existing
            // install sees zero visual change on upgrade.
            val appearanceMode by appPreferences.appearanceMode.collectAsState(initial = AppearanceMode.Dark)
            val trueBlack by appPreferences.trueBlack.collectAsState(initial = false)
            val useCustomAccent by appPreferences.useCustomAccent.collectAsState(initial = false)
            val customAccentHex by appPreferences.customAccentHex.collectAsState(initial = "")
            // Custom theme base color: AppTheme.Custom reads the derived
            // palette from CustomThemeState (snapshot state), so the whole
            // tree recomposes when it changes.
            val customThemeHex by appPreferences.customThemeHex.collectAsState(
                initial = com.aeriotv.android.ui.theme.CustomThemePalette.DEFAULT_HEX,
            )
            // Written during composition, BEFORE AerioTVTheme reads the
            // palette below. A SideEffect ran after this pass had already
            // built the color scheme from the old palette, so a new Custom
            // color showed only after the next unrelated recomposition
            // (measured 2026-11-07: 7C3AED stayed green until another
            // appearance change). setBaseHex is a no-op when unchanged.
            com.aeriotv.android.ui.theme.CustomThemeState.setBaseHex(customThemeHex)
            val customAccent = if (useCustomAccent && customAccentHex.length == 6) {
                runCatching {
                    val n = customAccentHex.toLong(16)
                    androidx.compose.ui.graphics.Color(
                        red = ((n shr 16) and 0xFF).toInt(),
                        green = ((n shr 8) and 0xFF).toInt(),
                        blue = (n and 0xFF).toInt(),
                    )
                }.getOrNull()
            } else null
            // App-wide Text Size (Appearance > Text Size): one fontScale
            // multiplier for every sp in this window. Dialogs / sheets / menus
            // re-apply it in their own windows (see ui/scale/AppTextScale.kt).
            val textScale by appPreferences.textScale.collectAsState(initial = 1f)
            // Subtext Size + Text Contrast (Appearance): plain locals, so they
            // cross Dialog / sheet / menu windows without a shim. The theme
            // reads LocalTextContrast to build its text color tokens.
            val subtextScale by appPreferences.subtextScale.collectAsState(initial = 1f)
            val textContrast by appPreferences.textContrast.collectAsState(initial = 0f)
            // Appearance > Rounded corners on logos and artwork. One local,
            // read by every logo / program-art surface (core/ui/ArtworkCorners.kt).
            val roundedArtwork by appPreferences.roundedArtwork.collectAsState(initial = true)
            val roundedArtworkGuide by appPreferences.roundedArtworkGuide.collectAsState(initial = false)
            val roundedProgramCells by appPreferences.roundedProgramCells.collectAsState(initial = false)
            val guideStyle by appPreferences.guideStyle.collectAsState(initial = com.aeriotv.android.core.preferences.GuideStyle.CLASSIC)
            val guideColors by appPreferences.guideColors.collectAsState(initial = com.aeriotv.android.core.preferences.GuideColors.AUTO)
            CompositionLocalProvider(
                LocalAppTextScale provides textScale,
                com.aeriotv.android.ui.scale.LocalSubtextScale provides subtextScale,
                com.aeriotv.android.ui.theme.LocalTextContrast provides textContrast,
                com.aeriotv.android.core.ui.LocalGuideStyle provides guideStyle,
                com.aeriotv.android.core.ui.LocalGuideColors provides guideColors,
                com.aeriotv.android.core.ui.LocalRoundedArtwork provides
                    com.aeriotv.android.core.ui.RoundedArtwork(
                        list = roundedArtwork,
                        guide = roundedArtworkGuide,
                        programCells = roundedProgramCells,
                    ),
            ) {
            ProvideAppTextScale {
            AerioTVTheme(
                appTheme = theme,
                customAccent = customAccent,
                appearanceMode = appearanceMode,
                // True Black is a Mode choice now: honored only with Dark
                // (a stored System or Light plus trueBlack reads as plain).
                trueBlack = trueBlack && appearanceMode == AppearanceMode.Dark,
            ) {
                Surface(
                    // Root key interceptor for the staged resume: every key
                    // that reaches the Compose tree (D-pad focus moves
                    // included) marks input as active. dispatchKeyEvent
                    // below covers the activity window as well.
                    modifier = Modifier.fillMaxSize().onPreviewKeyEvent {
                        com.aeriotv.android.core.app.LaunchWorkHold.noteKey()
                        false
                    },
                    color = MaterialTheme.colorScheme.background
                ) {
                    NotificationPermissionGate()
                    com.aeriotv.android.feature.qrscan.ImportSourceDeletePrompt()
                    SplashGate {
                        // Phase 165/167: PersistentMpvWindow lives as a
                        // SIBLING of NavHost inside an outer Box. The
                        // video SurfaceView is mounted ONCE at this scope
                        // and never changes parents -- only its modifier
                        // (Hidden / Fullscreen / Mini) flips.
                        //
                        // ORDER MATTERS: PersistentMpvWindow is declared
                        // FIRST so it draws at the BOTTOM of the Box's
                        // z-stack. NavHost (containing PlayerScreen's
                        // chrome overlay) is declared SECOND so its
                        // children draw ON TOP, occluding the
                        // PersistentMpvWindow's black backing wherever
                        // chrome controls are visible. Without this
                        // ordering, PersistentMpvWindow's
                        // fillMaxSize+black background paints over the
                        // chrome and the user only sees the SurfaceView
                        // punch-through (video) -- chrome IS in state
                        // but never reaches the pixels.
                        Box(modifier = Modifier.fillMaxSize()) {
                            // PersistentExoWindow is declared FIRST so it
                            // sits at the bottom of the z-stack. Fullscreen
                            // mode = NavHost (containing PlayerScreen
                            // chrome) paints OVER the video; Mini mode
                            // lifts via zIndex(1f) (Phase 175 fix). Live
                            // TV mounts here; VOD owns its own per-screen
                            // PlayerView; multiview owns per-tile
                            // PlayerViews.
                            PersistentExoWindow(
                                holder = exoHolder,
                                state = exoWindowState,
                            )
                            AerioTVNavHost(
                                initialUrl = initialUrl,
                                initialEpgUrl = initialEpgUrl,
                                initialApiKey = initialApiKey,
                                deepLinkTarget = deepLinkTarget.value,
                                onDeepLinkConsumed = { deepLinkTarget.value = null },
                            )
                            // Profiles: while a switch is in flight nothing may
                            // start playback. A non-dismissable dialog eats every
                            // touch and key until the new profile has loaded.
                            val profileSwitching by profileManager.switching.collectAsState()
                            if (profileSwitching) {
                                androidx.compose.ui.window.Dialog(
                                    onDismissRequest = {},
                                    properties = androidx.compose.ui.window.DialogProperties(
                                        dismissOnBackPress = false,
                                        dismissOnClickOutside = false,
                                        usePlatformDefaultWidth = false,
                                    ),
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .fillMaxSize()
                                            .background(androidx.compose.ui.graphics.Color.Black.copy(alpha = 0.55f)),
                                        contentAlignment = androidx.compose.ui.Alignment.Center,
                                    ) {
                                        androidx.compose.material3.CircularProgressIndicator()
                                    }
                                }
                            }
                            // Profiles PIN: a locked restored profile covers
                            // everything until its PIN is entered.
                            com.aeriotv.android.feature.settings.ProfileLaunchGate(profileManager)
                            // Profiles phase 2b: Android TV "Who is watching?" picker.
                            com.aeriotv.android.feature.settings.TvLaunchProfilePicker(profileManager)
                            // A picked profile whose sign-in is held after its playlist's
                            // server address changed: the sign-in form, above the picker.
                            com.aeriotv.android.feature.settings.HeldProfileSignInHost(profileManager)
                            // Exit AerioTV? confirm (Logan 2026-10-14): raised by the
                            // root Back fallback registered in onCreate (any Back no
                            // screen consumed, every form factor) and by a held Back
                            // on Android TV (issue #16). Sibling of the NavHost so it
                            // overlays every screen. Cancel (appended by the dialog,
                            // initial D-pad focus) dismisses; Exit finishes.
                            // Exit Prompt Starts on Exit (Remote Control settings) opens with
                            // focus on Exit instead; the per-row OK latch still
                            // ignores the release of the press that opened it.
                            val exitFocusExit by appPreferences.exitDialogFocusExit
                                .collectAsState(initial = false)
                            if (showExitConfirm.value) {
                                val exitGuard = rememberTvMenuGuard()
                                TvActionMenuDialog(
                                    title = "Exit AerioTV?",
                                    guard = exitGuard,
                                    focusCancel = !exitFocusExit,
                                    focusFirstAction = exitFocusExit,
                                    onDismiss = {
                                        // The dialog calls onDismiss before an action's
                                        // onClick, so decide "cancelled" a frame later.
                                        if (showExitConfirm.value) {
                                            window.decorView.post {
                                                if (!isFinishing) android.util.Log.i("AerioTV", "[BACK] exit cancelled")
                                            }
                                        }
                                        showExitConfirm.value = false
                                    },
                                    actions = listOf(
                                        TvMenuAction(
                                            label = "Exit",
                                            icon = Icons.Outlined.Close,
                                            destructive = true,
                                            onClick = {
                                                android.util.Log.i("AerioTV", "[BACK] exit confirmed")
                                                finish()
                                            },
                                        ),
                                    ),
                                )
                            }
                            // GH #33 companion remote: while a phone is pairing, show
                            // its 6-digit code over everything on the TV. Clears itself
                            // when the phone pairs (the host nulls the code). Never
                            // non-null on phones (the host advertises on TV only).
                            val companionCode by companionHost.pairingCode.collectAsState()
                            companionCode?.let {
                                com.aeriotv.android.feature.cast.companion.CompanionPairingOverlay(it)
                            }
                        }
                    }
                }
            }
            }
            }
        }
    }

    private companion object {
        const val TAG = "MainActivity"

        /** GH #38 pin fired this process (survives Activity recreation). */
        var startupRefreshApplied = false

        /** D-pad Right auto-repeat count that counts as a deliberate "hold" to
         *  close the corner mini-player. Mirrors the guide's
         *  HOLD_LEFT_ALL_PILL_REPEAT (Android starts auto-repeating ~400ms after
         *  the press, so 4 repeats is ~0.5s -- a hold, not a tap). */
        const val MINI_CLOSE_HOLD_REPEAT = 4

        /** With the guide's Hold Back mapped, the Exit AerioTV? prompt moves
         *  to this longer hold; the mapped action runs on a shorter one. */
        const val EXIT_PROMPT_HOLD_MS = 1_500L

        /** How long (ms) a held D-pad Right stays pinned after it closed the mini
         *  player, so the still-held Right holds guide focus in place until the
         *  key is released. Backstop only -- the release event normally clears the
         *  pin first; this bounds a missed release. Mirrors the guide hold-Left
         *  pin's 2.5s safety timeout. */
        const val RIGHT_HOLD_PIN_MS = 2_500L

        /** Floor (ms) between horizontal short actions / skips while a key
         *  auto-repeats; mirrors scrubStep's 250 ms held-scrub throttle. */
        const val DPAD_HORIZ_REPEAT_MS = 250L
    }
}
