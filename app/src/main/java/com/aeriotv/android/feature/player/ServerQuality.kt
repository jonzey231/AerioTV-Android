package com.aeriotv.android.feature.player

import android.os.SystemClock
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import com.aeriotv.android.core.media.MediaServerRepository
import com.aeriotv.android.core.media.ServerKeys
import com.aeriotv.android.core.media.server.Quality
import com.aeriotv.android.core.media.server.StallWatch
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@HiltViewModel
class ServerQualityViewModel @Inject constructor(private val repository: MediaServerRepository) : ViewModel() {
    /** The address that plays [ratingKey] at [quality], or null when the server does not answer. */
    suspend fun address(ratingKey: String, quality: Quality): String? {
        val session = repository.sessionFor(ratingKey) ?: return null
        val kbps = quality.maxKbps
        if (kbps == null) {
            val original = session.item(ratingKey)?.partKey?.let(session::playbackUrl) ?: return null
            // The server stops converting what nobody plays any more.
            session.endTranscode(ratingKey)
            return original
        }
        return session.transcodeUrl(ratingKey, kbps)
    }
}

/** The quality a server title is playing at. Null values everywhere else: playlists have one quality. */
class ServerQuality(val available: Boolean, val current: Quality, val note: String?, val pick: (Quality) -> Unit)

/**
 * Lowers a server title's quality by itself when playback keeps stalling, until the viewer picks
 * one. It never raises it again, and the next title starts at the original.
 */
@Composable
fun rememberServerQuality(
    videoId: String?,
    player: ExoPlayer?,
    viewModel: ServerQualityViewModel = hiltViewModel(),
): ServerQuality {
    val ratingKey = videoId?.let(ServerKeys::videoRatingKey)
    var current by remember(videoId) { mutableStateOf(Quality.ORIGINAL) }
    var note by remember(videoId) { mutableStateOf<String?>(null) }
    var chosen by remember(videoId) { mutableStateOf(false) }
    val watch = remember(videoId) { StallWatch() }
    val scope = rememberCoroutineScope()

    suspend fun switch(to: Quality): Boolean {
        val p = player ?: return false
        val key = ratingKey ?: return false
        val url = runCatching { viewModel.address(key, to) }.getOrNull() ?: return false
        val at = p.currentPosition.coerceAtLeast(0L)
        watch.reset(SystemClock.elapsedRealtime(), started = false)
        p.setMediaItem(MediaItem.fromUri(url), at)
        p.prepare()
        current = to
        return true
    }

    DisposableEffect(player, ratingKey) {
        val listener = object : Player.Listener {
            override fun onPositionDiscontinuity(old: Player.PositionInfo, new: Player.PositionInfo, reason: Int) {
                if (reason == Player.DISCONTINUITY_REASON_SEEK) watch.reset(SystemClock.elapsedRealtime())
            }
        }
        if (ratingKey != null) player?.addListener(listener)
        onDispose { player?.removeListener(listener) }
    }
    LaunchedEffect(player, ratingKey, chosen) {
        if (ratingKey == null || player == null || chosen) return@LaunchedEffect
        while (true) {
            delay(1_000)
            val slow = watch.tick(
                SystemClock.elapsedRealtime(),
                buffering = player.playbackState == Player.STATE_BUFFERING,
                wantsToPlay = player.playWhenReady,
            )
            val lower = if (slow) Quality.below(current) else null
            if (lower != null && switch(lower)) note = "Lowered quality to keep playing: ${lower.label}"
        }
    }
    LaunchedEffect(note) {
        if (note != null) {
            delay(6_000)
            note = null
        }
    }
    return ServerQuality(ratingKey != null, current, note) { picked ->
        chosen = true
        note = null
        if (picked != current) {
            scope.launch { if (!switch(picked)) note = "That quality could not be loaded." }
        }
    }
}

@Composable
fun BoxScope.QualityNote(note: String) {
    Text(
        note,
        color = Color.White,
        fontSize = 13.sp,
        modifier = Modifier.align(Alignment.TopCenter).padding(top = 72.dp)
            .background(Color.Black.copy(alpha = 0.75f), RoundedCornerShape(50))
            .padding(horizontal = 16.dp, vertical = 8.dp),
    )
}

@Composable
fun ServerQualitySheet(quality: ServerQuality, onDismiss: () -> Unit) {
    com.aeriotv.android.ui.FormFactorModal(onDismiss = onDismiss) {
        Column(modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp)) {
            Text(
                "Quality",
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onBackground,
                fontWeight = FontWeight.SemiBold,
            )
            Spacer(Modifier.height(8.dp))
            Quality.all.forEach { option ->
                TextButton(onClick = { quality.pick(option); onDismiss() }) {
                    Text(
                        if (option == quality.current) "${option.label}  (playing)" else option.label,
                        color = MaterialTheme.colorScheme.onBackground,
                        fontWeight = if (option == quality.current) FontWeight.Bold else FontWeight.Normal,
                    )
                }
            }
            Spacer(Modifier.height(12.dp))
        }
    }
}
