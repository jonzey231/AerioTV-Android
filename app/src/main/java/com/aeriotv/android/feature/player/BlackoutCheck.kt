package com.aeriotv.android.feature.player

import android.os.SystemClock
import android.util.Log
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.media3.common.Player
import com.aeriotv.android.core.data.M3UChannel
import com.aeriotv.android.core.playback.AerioExoPlayerHolder
import com.aeriotv.android.core.playback.blackout.BlackoutFeed
import com.aeriotv.android.core.playback.blackout.BlackoutFeedTracker
import com.aeriotv.android.core.playback.blackout.BlackoutFeedUrl
import com.aeriotv.android.core.playback.blackout.BlackoutJudge
import com.aeriotv.android.core.playback.blackout.BlackoutPin
import com.aeriotv.android.core.playback.blackout.BlackoutWalkPorts
import com.aeriotv.android.core.playback.blackout.BlackoutWalkResult
import com.aeriotv.android.core.playback.blackout.BlackoutWalker
import com.aeriotv.android.core.playback.blackout.FrameSample
import com.aeriotv.android.core.playback.blackout.FrameVerdict
import com.aeriotv.android.core.playback.blackout.NoticeTextReader
import com.aeriotv.android.core.playback.blackout.PlayerFrameGrabber
import com.aeriotv.android.feature.settings.SettingsViewModel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Blackout check, the player's side.
 *
 * A channel can carry several feeds, and one of them may show a "not available in
 * your region" slate while another has the game. The server cannot tell: a slate
 * is a healthy stream. This walks the channel's other feeds, looks at the picture
 * of each, and stops on the first that is real programming.
 *
 * It works for every account, not just admins: each feed is played directly by its
 * stream_hash (/proxy/ts/stream/<hash>), which needs no change_stream call and
 * does not move anyone else watching the channel.
 *
 * Nothing here reads words off a picture that is moving: see [BlackoutJudge].
 */
object BlackoutCheck {
    private val _offeredChannelId = MutableStateFlow<String?>(null)

    /** The channel the menu's "Blackout detected" button is offered for: set only
     *  once its feed list is known to hold two or more playable feeds. */
    val offeredChannelId: StateFlow<String?> = _offeredChannelId.asStateFlow()

    private val _busy = MutableStateFlow(false)

    /** A check is walking feeds right now. */
    val busy: StateFlow<Boolean> = _busy.asStateFlow()

    private val requests = MutableSharedFlow<Unit>(extraBufferCapacity = 1)

    /** The menu button: ask the host to run a check on the playing channel. */
    fun request() {
        requests.tryEmit(Unit)
    }

    internal val requestFlow get() = requests
    internal fun offer(channelId: String?) { _offeredChannelId.value = channelId }
    internal fun setBusy(value: Boolean) { _busy.value = value }
}

/** How the player is labelled while a feed plays (lock screen / notification). */
internal class BlackoutPlayMeta(
    val title: String,
    val subtitle: String,
    val artworkUri: android.net.Uri?,
)

/** Does the work. One per player screen; lives as long as the host composable. */
internal class BlackoutRunner(
    private val exoHolder: AerioExoPlayerHolder,
    private val scope: CoroutineScope,
    private val tracker: BlackoutFeedTracker = BlackoutFeedTracker.shared,
) {
    private val _message = MutableStateFlow<String?>(null)
    val message: StateFlow<String?> = _message.asStateFlow()
    private var clearJob: Job? = null

    @Volatile var feeds: List<BlackoutFeed> = emptyList()
    @Volatile private var running = false

    private fun say(text: String?, holdMs: Long = 0L) {
        clearJob?.cancel()
        _message.value = text
        if (text != null && holdMs > 0) {
            clearJob = scope.launch {
                delay(holdMs)
                _message.value = null
            }
        }
    }

    /** A few frames about a second apart, and a lazy text read of the last one. */
    suspend fun sampleNow(): FrameSample? {
        val frames = ArrayList<com.aeriotv.android.core.playback.blackout.LumaFrame>(FRAME_COUNT)
        for (i in 0 until FRAME_COUNT) {
            if (i > 0) delay(FRAME_GAP_MS)
            val bmp = PlayerFrameGrabber.grab(GRAB_WIDTH) ?: return null
            frames += PlayerFrameGrabber.toLuma(bmp)
            bmp.recycle()
        }
        return FrameSample(frames) {
            val bmp = PlayerFrameGrabber.grab(OCR_WIDTH)
            if (bmp == null) null else try {
                NoticeTextReader.read(bmp)
            } finally {
                bmp.recycle()
            }
        }
    }

    /** Waits until the playing source is actually showing picture. */
    private suspend fun awaitPicture(): Boolean {
        delay(PRIME_GRACE_MS)
        val deadline = SystemClock.elapsedRealtime() + START_TIMEOUT_MS
        while (SystemClock.elapsedRealtime() < deadline) {
            if (exoHolder.streamUnavailable.value) return false
            val ready = withContext(Dispatchers.Main.immediate) {
                exoHolder.player?.let {
                    it.playbackState == Player.STATE_READY && it.playWhenReady
                } == true
            }
            if (ready) {
                delay(SETTLE_MS)
                return true
            }
            delay(250)
        }
        return false
    }

    /** True once playback of the current source is up (used before the auto check). */
    private suspend fun isPlayingNow(): Boolean = withContext(Dispatchers.Main.immediate) {
        exoHolder.player?.let { it.playbackState == Player.STATE_READY && it.playWhenReady } == true &&
            !exoHolder.streamUnavailable.value
    }

    private inner class Ports(
        private val channel: M3UChannel,
        private val meta: BlackoutPlayMeta,
    ) : BlackoutWalkPorts {
        override suspend fun sample(): FrameSample? = sampleNow()

        override suspend fun play(feed: BlackoutFeed): Boolean {
            val source = exoHolder.currentPlayUrl?.takeIf { exoHolder.currentChannelId == channel.id }
                ?: channel.url
            val url = BlackoutFeedUrl.forHash(source, feed.hash) ?: return false
            withContext(Dispatchers.Main.immediate) {
                exoHolder.playUrl(
                    url = url,
                    title = meta.title,
                    subtitle = meta.subtitle,
                    artworkUri = meta.artworkUri,
                    channelId = channel.id,
                )
                exoHolder.currentChannelId = channel.id
                BlackoutPin.pin(channel.id, feed.id)
            }
            Log.i(TAG, "[BLACKOUT] playing feed ${feed.id} (${feed.name}) directly")
            return awaitPicture()
        }

        override fun progress(position: Int, total: Int, feed: BlackoutFeed) {
            say("Checking feed $position of $total: ${feed.name}")
        }
    }

    /** Back to the channel's own feed, as a normal tune would play it. */
    private suspend fun restoreDefault(channel: M3UChannel, meta: BlackoutPlayMeta) {
        withContext(Dispatchers.Main.immediate) {
            BlackoutPin.clear()
            exoHolder.playUrl(
                url = channel.url,
                title = meta.title,
                subtitle = meta.subtitle,
                artworkUri = meta.artworkUri,
                channelId = channel.id,
            )
            exoHolder.currentChannelId = channel.id
        }
    }

    /**
     * Walk the feeds. [preSample] is the sample that made the caller sure it is a
     * blackout (the automatic check); the manual button passes null and one is
     * taken here, as the picture to compare every other feed against.
     */
    suspend fun run(channel: M3UChannel, meta: BlackoutPlayMeta, preSample: FrameSample?, auto: Boolean) {
        if (running) return
        val list = feeds
        if (list.size < 2) return
        running = true
        BlackoutCheck.setBusy(true)
        try {
            say(if (auto) "Blackout detected. Trying another feed..." else "Checking the picture...")
            val reference = preSample ?: sampleNow()
            if (reference == null) {
                say("Can't read the picture right now. Try again in a moment.", 6_000L)
                return
            }
            val walker = BlackoutWalker(tracker, Ports(channel, meta))
            val result = walker.walk(
                channelId = channel.id,
                feeds = list,
                currentFeedId = BlackoutPin.feedFor(channel.id),
                reference = reference.frames.first(),
            )
            when (result) {
                is BlackoutWalkResult.Found -> {
                    Log.i(TAG, "[BLACKOUT] ${channel.name}: playing ${result.feed.name} after skipping ${result.skipped.size}")
                    say("Playing ${result.feed.name}", 5_000L)
                }
                is BlackoutWalkResult.AllBlackedOut -> {
                    Log.i(TAG, "[BLACKOUT] ${channel.name}: every feed is blacked out")
                    restoreDefault(channel, meta)
                    say("All streams are blacked out for this channel.", 10_000L)
                }
                is BlackoutWalkResult.NotCheckable -> {
                    Log.i(TAG, "[BLACKOUT] ${channel.name}: not checkable (${result.reason})")
                    say("Can't read the picture right now. Try again in a moment.", 6_000L)
                }
            }
        } finally {
            running = false
            BlackoutCheck.setBusy(false)
        }
    }

    /**
     * Automatic check after a fresh tune: once playback is up, look at the picture;
     * only a picture that does NOT move is read for words, and only a blackout
     * notice (or a blank screen) starts the walk. A game or a movie in motion ends
     * the check at the first comparison.
     */
    suspend fun autoCheck(channel: M3UChannel, meta: BlackoutPlayMeta) {
        if (running || feeds.size < 2) return
        val deadline = SystemClock.elapsedRealtime() + AUTO_PLAYING_TIMEOUT_MS
        while (!isPlayingNow()) {
            if (SystemClock.elapsedRealtime() > deadline) return
            delay(500)
        }
        delay(AUTO_SETTLE_MS)
        val sample = sampleNow() ?: return
        if (!BlackoutJudge.isStill(sample.frames)) return
        val verdict = BlackoutJudge.judge(sample.frames, sample.readText(), reference = null)
        if (verdict is FrameVerdict.Blackout) {
            Log.i(TAG, "[BLACKOUT] ${channel.name}: auto-detected (${verdict.reason})")
            run(channel, meta, preSample = sample, auto = true)
        }
    }

    private companion object {
        const val TAG = "AerioTrace"
        const val FRAME_COUNT = 4
        const val FRAME_GAP_MS = 700L
        const val GRAB_WIDTH = 320
        const val OCR_WIDTH = 960
        const val PRIME_GRACE_MS = 600L
        const val SETTLE_MS = 2_500L
        const val START_TIMEOUT_MS = 15_000L
        const val AUTO_PLAYING_TIMEOUT_MS = 30_000L
        const val AUTO_SETTLE_MS = 4_000L
    }
}

/**
 * Self-contained host for the blackout check, placed beside the live failover
 * overlay: loads the playing channel's feeds, offers the menu button when there
 * are two or more, runs a check on request or (when the setting is on) by itself,
 * and draws the status line.
 */
@Composable
fun BlackoutCheckHost(
    exoHolder: AerioExoPlayerHolder,
    channel: M3UChannel?,
    nowProgrammeTitle: String,
    isCatchup: Boolean,
    isTv: Boolean,
    onLoadChannelStreams: suspend (Int) -> List<StreamOption>,
) {
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    val runner = remember(exoHolder) { BlackoutRunner(exoHolder, scope) }
    val settingsVm: SettingsViewModel = hiltViewModel()
    val autoEnabled by settingsVm.autoDetectBlackout.collectAsStateWithLifecycle(initialValue = false)
    val offered by BlackoutCheck.offeredChannelId.collectAsStateWithLifecycle()
    val message by runner.message.collectAsStateWithLifecycle()
    val channelNow = rememberUpdatedState(channel)
    val titleNow = rememberUpdatedState(nowProgrammeTitle)
    val loadStreams = rememberUpdatedState(onLoadChannelStreams)

    fun metaFor(ch: M3UChannel) = BlackoutPlayMeta(
        title = ch.name,
        subtitle = titleNow.value,
        artworkUri = ch.tvgLogo.takeIf { it.isNotBlank() }
            ?.let { runCatching { android.net.Uri.parse(it) }.getOrNull() },
    )

    // Load this channel's feeds; the button is offered only for two or more.
    LaunchedEffect(channel?.id, isCatchup) {
        BlackoutCheck.offer(null)
        runner.feeds = emptyList()
        val ch = channel ?: return@LaunchedEffect
        val pk = ch.dispatcharrChannelId ?: return@LaunchedEffect
        if (isCatchup || !ch.id.startsWith("disp:")) return@LaunchedEffect
        val list = runCatching { loadStreams.value(pk) }.getOrDefault(emptyList())
            .mapNotNull { s ->
                s.streamHash?.takeIf { it.isNotBlank() }
                    ?.let { BlackoutFeed(s.id, s.name.ifBlank { "Stream ${s.id}" }, it) }
            }
        if (list.size >= 2) {
            runner.feeds = list
            BlackoutCheck.offer(ch.id)
        }
    }

    // A different channel (or leaving the player) ends any pin and the offer.
    DisposableEffect(channel?.id) {
        onDispose {
            BlackoutPin.clear()
            BlackoutCheck.offer(null)
        }
    }

    // The menu button.
    LaunchedEffect(runner) {
        BlackoutCheck.requestFlow.collect {
            val ch = channelNow.value ?: return@collect
            runner.run(ch, metaFor(ch), preSample = null, auto = false)
        }
    }

    // Automatic check, once per tune, only when the setting is on.
    LaunchedEffect(channel?.id, autoEnabled, offered) {
        val ch = channelNow.value ?: return@LaunchedEffect
        if (!autoEnabled || offered != ch.id) return@LaunchedEffect
        runner.autoCheck(ch, metaFor(ch))
    }

    message?.let { text ->
        Box(
            modifier = Modifier.fillMaxSize().padding(top = if (isTv) 48.dp else 72.dp),
            contentAlignment = Alignment.TopCenter,
        ) {
            Text(
                text = text,
                color = Color.White,
                fontSize = if (isTv) 20.sp else 14.sp,
                textAlign = TextAlign.Center,
                modifier = Modifier
                    .background(Color.Black.copy(alpha = 0.72f), RoundedCornerShape(20.dp))
                    .padding(horizontal = 18.dp, vertical = 10.dp),
            )
        }
    }
}
