package com.aeriotv.android.feature.player

import android.util.Log
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.aeriotv.android.core.playback.AerioExoPlayerHolder
import com.aeriotv.android.core.playback.FailureNoun
import com.aeriotv.android.core.playback.PrePlayFailure
import com.aeriotv.android.ui.settings.dpadFocusRing
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive

/**
 * The movie and episode routes resolve a playback session before
 * [VODPlayerScreen] has a URL to play. When that step fails (offline, server
 * unreachable, access refused) the route shows the same Playback Problem card
 * a failure after playback started shows: the plain sentence, the retry
 * status, Retry Now, and Close, retrying on the same 5 s, 10 s, 20 s, 30 s
 * ladder, so the title starts by itself once the network returns. The
 * exception text never reaches the screen; it is logged, masked, with its
 * category. Kept out of VODPlayerScreen, which sits at the ART verifier's
 * register limit.
 */
@Stable
internal class VodPrePlay {
    /** The card line, or null while nothing has failed (or after success). */
    var message by mutableStateOf<String?>(null)
        private set

    /** Resolve attempts after the first; each Retry (manual or automatic) adds one. */
    var attempt by mutableIntStateOf(0)
        private set

    /** A resolve is in flight. */
    var resolving by mutableStateOf(false)
        private set

    /** The last failure, for a rate-limit wait. */
    var lastError: Throwable? = null
        private set

    /** Starts the next attempt (the route's resolve effect is keyed on [attempt]). */
    fun retry() {
        attempt += 1
    }

    /**
     * Runs one resolve. Returns the value on success; on failure records the
     * card line, logs the raw detail (hosts masked) with its category, and
     * returns null. Cancellation propagates (the route left, or a newer
     * attempt started).
     */
    suspend fun <T> run(what: String, context: android.content.Context, resolve: suspend () -> Result<T>): T? {
        resolving = true
        val result = try {
            resolve()
        } finally {
            resolving = false
        }
        val error = result.exceptionOrNull()
        if (error == null) {
            message = null
            lastError = null
            return result.getOrNull()
        }
        if (error is CancellationException) throw error
        currentCoroutineContext().ensureActive()
        val online = AerioExoPlayerHolder.deviceOnline(context)
        val category = PrePlayFailure.category(error, online)
        Log.w("VODPlayerScreen", PrePlayFailure.logLine(what, error, category) + " attempt=$attempt")
        lastError = error
        message = PrePlayFailure.text(error, FailureNoun.TITLE, online)
        return null
    }
}

/** One [VodPrePlay] per route entry and item. */
@Composable
internal fun rememberVodPrePlay(key: String): VodPrePlay = remember(key) { VodPrePlay() }

/**
 * The Playback Problem card for a failed resolve, covering the route's
 * loading screen. Nothing is drawn until a resolve has failed.
 */
@Composable
internal fun VodPrePlayFailureCard(state: VodPrePlay, isTv: Boolean, onClose: () -> Unit) {
    val message = state.message ?: return
    var countdown by remember { mutableIntStateOf(0) }
    // Device runs 2026-12-09 (Z Fold 5): the chain stopped after an attempt
    // whose resolve failed within about 11 ms. The effect read the LIVE
    // `state.resolving` instead of its key: the route's resolve effect
    // (relaunched by the same attempt bump) had already set it true, so this
    // effect returned; the resolve then failed before the next frame, the
    // composition never saw `true`, the key stayed `false`, and the effect
    // never relaunched (empty retry line, no further attempt). Using the
    // composed values makes the effect act on the state it is keyed on; any
    // in-flight resolve a frame observes relaunches it.
    val attempt = state.attempt
    val resolving = state.resolving
    LaunchedEffect(attempt, resolving) {
        countdown = 0
        var left = PrePlayFailure.autoRetrySeconds(resolving, state.lastError, attempt)
            ?: return@LaunchedEffect
        while (left > 0) {
            countdown = left
            delay(1_000L)
            left -= 1
        }
        countdown = 0
        Log.i("VODPlayerScreen", "[RETRY] pre-play auto-retry attempt=${state.attempt + 1}")
        state.retry()
    }
    val retryFocus = remember { FocusRequester() }
    if (isTv) {
        // TV: nothing else on this card is focusable; focus Retry Now so the
        // remote reaches both buttons (same as the in-player card).
        LaunchedEffect(message) {
            repeat(5) {
                if (runCatching { retryFocus.requestFocus() }.isSuccess) return@LaunchedEffect
                delay(50)
            }
        }
    }
    // Device run 2026-12-09 (Z Fold 5): over the route's loading screen the
    // 85 percent scrim let its spinner, "Loading…", and "Connecting to
    // server" show through behind the card's text. The in-player card sits
    // over a stopped (black) video, so an opaque black backing under the same
    // scrim draws this card exactly like that one. The backing also swallows
    // taps, so the loading screen's hidden X is not reachable; the card's
    // Close is the way out (TV has no X there). Taps only: no focus target,
    // so TV focus still lands on Retry Now.
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
            .pointerInput(Unit) { detectTapGestures { } }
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
            text = message,
            style = MaterialTheme.typography.bodySmall,
            color = Color.White.copy(alpha = 0.85f),
            textAlign = TextAlign.Center,
        )
        Text(
            text = when {
                state.resolving -> "Reconnecting…"
                countdown > 0 -> "Retrying in ${countdown}s"
                else -> " "
            },
            style = MaterialTheme.typography.bodyMedium,
            color = Color.White.copy(alpha = 0.72f),
        )
        // Streamer 2026-12-13: on TV the focused button was only a slightly
        // darker teal than the other, hard to tell apart from the couch. The
        // TV dialogs' convention (AlertPrompt): a white ring on a filled
        // button. Touch never focuses these, so phones look unchanged. One
        // call per button: the ring remembers its own focus state.
        @Composable
        fun tvRing(): Modifier = if (isTv) Modifier.dpadFocusRing(RoundedCornerShape(50), onFilled = true) else Modifier
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Button(
                onClick = {
                    Log.i("VODPlayerScreen", "[RETRY] pre-play manual retry attempt=${state.attempt + 1}")
                    state.retry()
                },
                modifier = Modifier.focusRequester(retryFocus).then(tvRing()),
            ) {
                Text("Retry Now")
            }
            Button(onClick = onClose, modifier = tvRing()) {
                Text("Close")
            }
        }
    }
}
