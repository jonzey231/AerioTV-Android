package com.aeriotv.android.feature.player

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import com.aeriotv.android.core.media.MediaServerRepository
import com.aeriotv.android.core.media.ServerKeys
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.delay

/** Reads where the intro is from the media server. Only its own copies have that. */
@HiltViewModel
class SkipIntroViewModel @Inject constructor(private val repository: MediaServerRepository) : ViewModel() {
    suspend fun intro(videoId: String): Pair<Long, Long>? {
        val ratingKey = ServerKeys.videoRatingKey(videoId) ?: return null
        val session = repository.sessionFor(ratingKey) ?: return null
        return session.introMarker(ratingKey)
    }
}

/** Where to jump to while the intro is playing, else null. */
@Composable
fun rememberIntroEnd(videoId: String?, positionMs: () -> Long, viewModel: SkipIntroViewModel = hiltViewModel()): Long? {
    var end by remember(videoId) { mutableStateOf<Long?>(null) }
    LaunchedEffect(videoId) {
        // A server that does not answer only means no button.
        val (from, to) = videoId?.let { runCatching { viewModel.intro(it) }.getOrNull() } ?: return@LaunchedEffect
        while (true) {
            // Not offered for the last moments, where the jump would be nothing.
            end = to.takeIf { positionMs() in from until (to - 1_500) }
            delay(500)
        }
    }
    return end
}

/** On TV the remote's OK presses it, so it is drawn as already selected. */
@Composable
fun BoxScope.SkipIntroButton(onSkip: () -> Unit) {
    Text(
        "Skip Intro",
        color = Color.Black,
        fontSize = 14.sp,
        fontWeight = FontWeight.Bold,
        modifier = Modifier.align(Alignment.BottomEnd).padding(end = 48.dp, bottom = 120.dp)
            .clip(RoundedCornerShape(50)).background(Color.White).clickable(onClick = onSkip)
            .padding(horizontal = 22.dp, vertical = 12.dp),
    )
}
