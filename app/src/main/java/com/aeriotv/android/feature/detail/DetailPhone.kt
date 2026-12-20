package com.aeriotv.android.feature.detail

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.MoreHoriz
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Replay
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.PlayCircle
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material.icons.outlined.Tv
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage

/** The icon each action draws, on the phone and in the TV menu. */
internal fun DetailIcon.vector(): ImageVector = when (this) {
    DetailIcon.WATCHLIST_ADD -> Icons.Filled.Add
    DetailIcon.WATCHLIST_ON -> Icons.Filled.Check
    DetailIcon.TRAILER -> Icons.Outlined.PlayCircle
    DetailIcon.START_OVER -> Icons.Filled.Replay
    DetailIcon.REQUEST -> Icons.Filled.Download
    DetailIcon.VERSION -> Icons.Outlined.Tune
    DetailIcon.INFO -> Icons.Outlined.Info
    DetailIcon.REMOVE -> Icons.Filled.Close
    DetailIcon.EPISODES -> Icons.Outlined.Tv
}

private val HERO_HEIGHT = 300.dp
private val POSTER_WIDTH = 116.dp
private val POSTER_OVERLAP = 84.dp

/**
 * The top of every phone title page: the backdrop, the poster overlapping its bottom edge, and
 * beside the poster the title, the facts line and the badges. [backdrop] and [poster] are anything
 * the image loader takes; a missing backdrop falls back to the poster.
 */
@Composable
fun DetailPhoneHero(
    backdrop: Any?,
    poster: Any?,
    title: String,
    meta: List<String>,
    rating: String?,
    ratingLabel: String?,
    badges: List<String>,
) {
    val background = MaterialTheme.colorScheme.background
    Box(Modifier.fillMaxWidth().statusBarsPadding()) {
        Box(Modifier.fillMaxWidth().height(HERO_HEIGHT)) {
            val art = backdrop ?: poster
            if (art != null) {
                AsyncImage(model = art, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
            } else {
                Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surface))
            }
            Box(
                Modifier.fillMaxSize().background(
                    Brush.verticalGradient(
                        0f to background.copy(alpha = 0.35f),
                        0.3f to Color.Transparent,
                        0.5f to Color.Transparent,
                        1f to background,
                    ),
                ),
            )
        }
        Row(
            Modifier.fillMaxWidth().padding(top = HERO_HEIGHT - POSTER_OVERLAP).padding(horizontal = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(16.dp),
            verticalAlignment = Alignment.Bottom,
        ) {
            Box(
                Modifier.width(POSTER_WIDTH).aspectRatio(2f / 3f)
                    .shadow(14.dp, RoundedCornerShape(10.dp))
                    .clip(RoundedCornerShape(10.dp))
                    .background(MaterialTheme.colorScheme.surface)
                    .border(1.dp, MaterialTheme.colorScheme.onBackground.copy(alpha = 0.12f), RoundedCornerShape(10.dp)),
            ) {
                if (poster != null) {
                    AsyncImage(model = poster, contentDescription = title, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                }
            }
            Column(Modifier.weight(1f).padding(bottom = 2.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    title,
                    fontSize = 24.sp,
                    lineHeight = 28.sp,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onBackground,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                )
                if (meta.isNotEmpty()) {
                    Text(
                        meta.joinToString("  ·  "),
                        fontSize = 13.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                    )
                }
                DetailBadgeRow(rating = rating, ratingLabel = ratingLabel, badges = badges)
            }
        }
    }
}

/**
 * The whole top of a phone title page: the hero, then the play buttons (or, with nothing to play,
 * the big Request button), where a request stands, and the round actions.
 */
@Composable
fun DetailPhoneHeader(
    backdrop: Any?,
    poster: Any?,
    title: String,
    meta: List<String>,
    rating: String?,
    ratingLabel: String?,
    badges: List<String>,
    plays: List<DetailPlay>,
    status: DetailStatus?,
    actions: List<DetailAction>,
    request: DetailAction? = null,
    requestHint: String? = null,
) {
    Column(verticalArrangement = Arrangement.spacedBy(18.dp)) {
        DetailPhoneHero(backdrop, poster, title, meta, rating, ratingLabel, badges)
        if (plays.isNotEmpty()) {
            DetailPlayButtons(plays)
        } else if (request != null) {
            DetailRequestButton(request.label, requestHint, request.onClick)
        }
        status?.let { DetailStatusCard(it) }
        DetailActionRow(actions)
    }
}

/**
 * The play buttons, one per place the title plays from. The first is the big filled one; a resume
 * draws its progress along the bottom edge. Nothing is drawn without any.
 */
@Composable
fun DetailPlayButtons(plays: List<DetailPlay>, modifier: Modifier = Modifier) {
    if (plays.isEmpty()) return
    Column(modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        plays.forEachIndexed { index, play ->
            val main = index == 0
            val colors = MaterialTheme.colorScheme
            Surface(
                onClick = play.onClick,
                shape = RoundedCornerShape(if (main) 28.dp else 24.dp),
                color = if (main) colors.primary else colors.onBackground.copy(alpha = 0.08f),
                contentColor = if (main) colors.onPrimary else colors.onBackground,
                modifier = Modifier.fillMaxWidth().heightIn(min = if (main) 56.dp else 48.dp),
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Row(
                        Modifier.padding(horizontal = 18.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Icon(Icons.Filled.PlayArrow, contentDescription = null, modifier = Modifier.size(if (main) 22.dp else 20.dp))
                        Text(
                            play.label,
                            fontSize = if (main) 16.sp else 15.sp,
                            fontWeight = if (main) FontWeight.Bold else FontWeight.Medium,
                            textAlign = TextAlign.Center,
                            maxLines = 2,
                        )
                        play.detail?.let {
                            Text("· $it", fontSize = 13.sp, fontWeight = FontWeight.Medium, maxLines = 1)
                        }
                    }
                    play.progress?.let { p ->
                        Box(Modifier.align(Alignment.BottomStart).fillMaxWidth(p).height(4.dp).background(if (main) colors.onPrimary.copy(alpha = 0.35f) else colors.primary))
                    }
                }
            }
        }
    }
}

/** The big Request button, for a title nothing here can play yet, with a line saying what happens. */
@Composable
fun DetailRequestButton(label: String, hint: String?, onClick: () -> Unit) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Surface(
            onClick = onClick,
            shape = RoundedCornerShape(28.dp),
            color = Color(0xFF3B9BFF),
            contentColor = Color(0xFF04182F),
            modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp),
        ) {
            Row(horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Filled.Download, contentDescription = null, modifier = Modifier.size(22.dp))
                Spacer(Modifier.width(10.dp))
                Text(label, fontSize = 16.sp, fontWeight = FontWeight.Bold)
            }
        }
        hint?.let {
            Text(it, fontSize = 13.sp, lineHeight = 18.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth())
        }
    }
}

/** Where the Request button was, once asked for: what is happening and, while it downloads, how far. */
@Composable
fun DetailStatusCard(status: DetailStatus, modifier: Modifier = Modifier) {
    val t = statusTone(downloading = status.percent != null)
    Column(
        modifier.fillMaxWidth().padding(horizontal = 16.dp)
            .clip(RoundedCornerShape(16.dp))
            .background(t.fill)
            .border(1.dp, t.ink.copy(alpha = 0.35f), RoundedCornerShape(16.dp))
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(status.title, color = t.ink, fontSize = 16.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
            status.percent?.let { Text("$it%", color = t.ink, fontSize = 15.sp, fontWeight = FontWeight.Bold) }
        }
        status.percent?.let { p ->
            Box(Modifier.fillMaxWidth().height(6.dp).clip(CircleShape).background(MaterialTheme.colorScheme.onBackground.copy(alpha = 0.12f))) {
                Box(Modifier.fillMaxHeight().fillMaxWidth(p / 100f).clip(CircleShape).background(t.ink))
            }
        }
        status.detail?.let { Text(it, fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant) }
    }
}

/**
 * The round buttons under the play buttons. Up to four fit; with more, the fourth is More and the
 * rest open in a sheet.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DetailActionRow(actions: List<DetailAction>, modifier: Modifier = Modifier) {
    if (actions.isEmpty()) return
    val (round, more) = DetailLayout.phone(actions)
    var showMore by remember { mutableStateOf(false) }
    Row(modifier.fillMaxWidth().padding(horizontal = 12.dp), horizontalArrangement = Arrangement.SpaceEvenly) {
        round.forEach { RoundAction(it.label, it.icon.vector(), it.accent, it.danger, it.onClick) }
        if (more.isNotEmpty()) RoundAction("More", Icons.Filled.MoreHoriz, accent = false, danger = false) { showMore = true }
    }
    if (showMore) {
        ModalBottomSheet(onDismissRequest = { showMore = false }) {
            Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(bottom = 12.dp)) {
                more.forEach { action ->
                    val ink = if (action.danger) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface
                    Row(
                        Modifier.fillMaxWidth().heightIn(min = 52.dp)
                            .clickable { showMore = false; action.onClick() }
                            .padding(horizontal = 24.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(16.dp),
                    ) {
                        Icon(action.icon.vector(), contentDescription = null, tint = ink)
                        Text(action.label, color = ink, fontSize = 16.sp)
                    }
                }
            }
        }
    }
}

@Composable
private fun RoundAction(label: String, icon: ImageVector, accent: Boolean, danger: Boolean, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val request = requestTone()
    val ink = when {
        danger -> colors.error
        accent -> request.ink
        else -> colors.onBackground
    }
    Column(
        Modifier.width(80.dp).clip(RoundedCornerShape(12.dp)).clickable(onClick = onClick).padding(vertical = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Box(
            Modifier.size(44.dp).clip(CircleShape).background(if (accent) request.fill else colors.onBackground.copy(alpha = 0.08f)),
            contentAlignment = Alignment.Center,
        ) {
            Icon(icon, contentDescription = null, tint = ink, modifier = Modifier.size(22.dp))
        }
        Text(label, fontSize = 12.sp, lineHeight = 14.sp, color = ink, textAlign = TextAlign.Center, maxLines = 2)
    }
}
