package com.aeriotv.android.feature.detail

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.aeriotv.android.core.media.state.BadgeKind

/** The fill and ink of one badge on a title page, readable on the dark and the light theme. */
internal data class BadgeTone(val fill: Color, val ink: Color)

internal enum class Tone { RATING, AVAILABLE, PLAYLIST, REQUEST, REQUESTED, DOWNLOADING, OTHER }

internal fun toneOf(text: String): Tone = when {
    text.startsWith("Not on") -> Tone.REQUEST
    else -> when (BadgeKind.of(text)) {
        BadgeKind.REQUEST -> Tone.REQUEST
        BadgeKind.REQUESTED -> Tone.REQUESTED
        BadgeKind.DOWNLOADING -> Tone.DOWNLOADING
        BadgeKind.AVAILABLE -> Tone.AVAILABLE
        BadgeKind.PLAYLIST -> Tone.PLAYLIST
        BadgeKind.OTHER -> Tone.OTHER
    }
}

@Composable
private fun tone(t: Tone): BadgeTone {
    val light = MaterialTheme.colorScheme.background.luminance() > 0.5f
    // Dark theme: a tint of the poster badge's color with a pale ink. Light theme: the same tint
    // with a deep ink, since the pale ones do not read on white.
    val (hue, darkInk, lightInk) = when (t) {
        Tone.RATING -> Triple(Color(0xFFFFA502), Color(0xFFFFC24D), Color(0xFF7A4C00))
        Tone.AVAILABLE -> Triple(Color(0xFF22A861), Color(0xFF5BE39A), Color(0xFF14653A))
        Tone.PLAYLIST -> Triple(Color(0xFF0FB5AE), Color(0xFF5FE0D9), Color(0xFF0B6662))
        Tone.REQUEST -> Triple(Color(0xFF3B9BFF), Color(0xFF8CC4FF), Color(0xFF1B5BA8))
        Tone.REQUESTED -> Triple(Color(0xFFFFB020), Color(0xFFFFC24D), Color(0xFF7A4C00))
        Tone.DOWNLOADING -> Triple(Color(0xFF8B5CF6), Color(0xFFC4B0FF), Color(0xFF5530B0))
        Tone.OTHER -> Triple(MaterialTheme.colorScheme.onSurface, MaterialTheme.colorScheme.onSurface, MaterialTheme.colorScheme.onSurface)
    }
    return BadgeTone(hue.copy(alpha = if (light) 0.16f else 0.2f), if (light) lightInk else darkInk)
}

/** The tone for a request on its way: purple while it downloads, amber while it waits. */
@Composable
internal fun statusTone(downloading: Boolean): BadgeTone = tone(if (downloading) Tone.DOWNLOADING else Tone.REQUESTED)

/** The request blue, for the Request button and the Get on Plex action. */
@Composable
internal fun requestTone(): BadgeTone = tone(Tone.REQUEST)

/**
 * The rating chip and the badges: where it plays from, then any request status. [large] is the TV
 * size. Nothing is drawn when there is nothing to say.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun DetailBadgeRow(rating: String?, ratingLabel: String?, badges: List<String>, modifier: Modifier = Modifier, large: Boolean = false) {
    if (rating.isNullOrBlank() && badges.isEmpty()) return
    val size: TextUnit = if (large) 10.sp else 12.sp
    val gap: Dp = if (large) 5.dp else 6.dp
    FlowRow(modifier = modifier, horizontalArrangement = Arrangement.spacedBy(gap), verticalArrangement = Arrangement.spacedBy(gap)) {
        if (!rating.isNullOrBlank()) {
            val t = tone(Tone.RATING)
            Row(
                Modifier.background(t.fill, RoundedCornerShape(6.dp)).padding(horizontal = 8.dp, vertical = 3.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Icon(Icons.Filled.Star, contentDescription = null, tint = t.ink, modifier = Modifier.size(if (large) 9.dp else 11.dp))
                Text(listOfNotNull(ratingLabel, rating).joinToString(" "), color = t.ink, fontSize = size, fontWeight = FontWeight.Bold, maxLines = 1)
            }
        }
        badges.forEach { text ->
            val t = tone(toneOf(text))
            Text(
                text,
                color = t.ink,
                fontSize = size,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                modifier = Modifier.background(t.fill, RoundedCornerShape(6.dp)).padding(horizontal = 8.dp, vertical = 3.dp),
            )
        }
    }
}
