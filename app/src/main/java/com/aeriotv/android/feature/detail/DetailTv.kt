package com.aeriotv.android.feature.detail

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.MoreHoriz
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.aeriotv.android.core.tv.TvActionMenuDialog
import com.aeriotv.android.core.tv.TvMenuAction
import com.aeriotv.android.core.tv.rememberTvMenuGuard
import com.aeriotv.android.feature.ondemand.TvHeroActionButton

/**
 * The TV hero's buttons: the play buttons (the first takes focus), or Request when nothing can play;
 * a request's status where its button was; the actions marked for the row; then More, which opens
 * the rest in the house action menu. Drawn inside the hero's button row.
 */
@Composable
fun TvDetailButtons(
    plays: List<DetailPlay>,
    request: DetailAction?,
    status: DetailStatus?,
    actions: List<DetailAction>,
    menuTitle: String,
    firstFocus: FocusRequester,
    firstModifier: Modifier = Modifier,
) {
    val (row, more) = DetailLayout.tv(actions)
    var focusGiven = false
    fun first(): Modifier = if (focusGiven) Modifier else firstModifier.focusRequester(firstFocus).also { focusGiven = true }

    plays.forEachIndexed { index, play ->
        TvHeroActionButton(
            title = play.detail?.let { "${play.label} · $it" } ?: play.label,
            icon = Icons.Filled.PlayArrow,
            primary = index == 0,
            modifier = first(),
            onClick = play.onClick,
        )
    }
    if (plays.isEmpty() && request != null) {
        TvHeroActionButton(title = request.label, icon = Icons.Filled.Download, primary = true, modifier = first(), onClick = request.onClick)
    }
    status?.let { TvStatusPill(it) }
    row.forEach { action ->
        TvHeroActionButton(title = action.label, icon = action.icon.vector(), modifier = first(), onClick = action.onClick)
    }
    if (more.isNotEmpty()) {
        var open by remember { mutableStateOf(false) }
        TvHeroActionButton(title = "More", icon = Icons.Filled.MoreHoriz, modifier = first(), onClick = { open = true })
        if (open) {
            TvActionMenuDialog(
                title = menuTitle,
                actions = more.map { TvMenuAction(label = it.label, icon = it.icon.vector(), destructive = it.danger, onClick = it.onClick) },
                guard = rememberTvMenuGuard(),
                onDismiss = { open = false },
            )
        }
    }
}

/** A request on its way, in the button row. Not focusable: there is nothing to press. */
@Composable
private fun TvStatusPill(status: DetailStatus) {
    val t = statusTone(downloading = status.percent != null)
    Column(
        Modifier.heightIn(min = 30.dp).width(190.dp).clip(CircleShape).background(t.fill)
            .border(1.dp, t.ink.copy(alpha = 0.4f), CircleShape)
            .padding(horizontal = 12.dp, vertical = 5.dp),
        verticalArrangement = Arrangement.spacedBy(3.dp, Alignment.CenterVertically),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(status.title, color = t.ink, fontSize = 9.sp, fontWeight = FontWeight.Bold, maxLines = 1, modifier = Modifier.weight(1f))
            status.percent?.let { Text("$it%", color = t.ink, fontSize = 9.sp, fontWeight = FontWeight.Bold) }
        }
        status.percent?.let { p ->
            Box(Modifier.fillMaxWidth().height(3.dp).clip(CircleShape).background(MaterialTheme.colorScheme.onBackground.copy(alpha = 0.14f))) {
                Box(Modifier.fillMaxHeight().fillMaxWidth(p / 100f).background(t.ink))
            }
        }
    }
}
