package com.aeriotv.android.feature.mediaserver

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.aeriotv.android.core.media.state.BadgeKind

/** A colored pill in the top corner of a poster saying where a title stands. */
@Composable
fun BoxScope.StatusBadge(note: String) {
    val (fill, ink) = when (BadgeKind.of(note)) {
        BadgeKind.REQUEST -> Color(0xFF3B9BFF) to Color.White
        BadgeKind.REQUESTED -> Color(0xFFFFB020) to Color(0xFF231600)
        BadgeKind.DOWNLOADING -> Color(0xFF8B5CF6) to Color.White
        BadgeKind.AVAILABLE -> Color(0xFF22A861) to Color.White
        BadgeKind.PLAYLIST -> Color(0xFF0FB5AE) to Color(0xFF00201F)
        BadgeKind.OTHER -> Color(0xE6202733) to Color.White
    }
    val shape = RoundedCornerShape(50)
    Text(
        note,
        fontSize = 8.sp,
        lineHeight = 10.sp,
        fontWeight = FontWeight.Bold,
        color = ink,
        maxLines = 1,
        modifier = Modifier.align(Alignment.TopEnd).padding(5.dp).shadow(3.dp, shape)
            .background(fill, shape).padding(horizontal = 7.dp, vertical = 2.dp),
    )
}
