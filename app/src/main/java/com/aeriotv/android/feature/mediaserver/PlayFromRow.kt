package com.aeriotv.android.feature.mediaserver

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp

/** One play button: where it plays from is in [label]. */
data class PlayFrom(val label: String, val onClick: () -> Unit)

/**
 * The phone's play buttons, side by side and alike: the playlist's first, then the media server's.
 * A missing one leaves the other the full width.
 */
@Composable
fun PlayFromRow(playlist: PlayFrom?, server: PlayFrom?) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        listOfNotNull(playlist, server).forEach {
            Button(onClick = it.onClick, modifier = Modifier.weight(1f)) {
                Text(it.label, textAlign = TextAlign.Center, maxLines = 2)
            }
        }
    }
}
