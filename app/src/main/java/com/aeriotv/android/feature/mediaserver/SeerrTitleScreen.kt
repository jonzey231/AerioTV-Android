package com.aeriotv.android.feature.mediaserver

import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.foundation.focusable
import com.aeriotv.android.core.media.state.ServerNaming
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.compose.AsyncImage
import com.aeriotv.android.core.media.seerr.SeerrSeason
import com.aeriotv.android.core.media.state.DownloadEta
import com.aeriotv.android.core.media.state.TitleAction
import com.aeriotv.android.feature.detail.DetailAction
import com.aeriotv.android.feature.detail.DetailCopy
import com.aeriotv.android.feature.detail.DetailHeader
import com.aeriotv.android.feature.detail.DetailIcon
import com.aeriotv.android.feature.detail.DetailPlay
import com.aeriotv.android.feature.detail.DetailStatus
import com.aeriotv.android.ui.settings.dpadFocusRing
import com.aeriotv.android.ui.settings.rememberIsTvDevice

fun seerrPosterUrl(path: String?): String? = path?.let { "https://image.tmdb.org/t/p/w342$it" }

@Composable
fun SeerrTitleScreen(onOpen: (String) -> Unit, viewModel: SeerrTitleViewModel = hiltViewModel()) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val arrived by viewModel.arrived.collectAsStateWithLifecycle()
    val clearable by viewModel.clearable.collectAsStateWithLifecycle()
    val isTv = rememberIsTvDevice()
    val firstAction = remember { FocusRequester() }
    // The season whose Request was pressed: its button turns into a label, and the remote stays on that row.
    var askedSeason by remember { mutableStateOf<Int?>(null) }
    val seasonFocus = remember { FocusRequester() }
    val openSeasons = state.detail?.seasons?.count { it.requestable }
    LaunchedEffect(state.loading, state.action, state.playlistRoute, state.serverRoute, openSeasons) {
        if (isTv && !state.loading) {
            // The button that had focus may just have been replaced.
            withFrameNanos {}
            if (askedSeason == null || runCatching { seasonFocus.requestFocus() }.isFailure) {
                runCatching { firstAction.requestFocus() }
            }
        }
    }

    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).safeDrawingPadding()) {
        val inset = if (isTv) 40.dp else 16.dp
        val detail = state.detail
        if (detail == null) {
            Box(Modifier.fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) {
                if (state.loading) CircularProgressIndicator()
                else Text(state.message.orEmpty(), color = MaterialTheme.colorScheme.onBackground)
            }
            return@Column
        }
        val title = detail.title
        val missing = detail.seasons.filter { it.requestable }
        // Every place this can be watched from.
        val plays = listOfNotNull(
            state.serverRoute?.let { route -> DetailPlay(PlayLabels.server(resuming = false)) { onOpen(ServerRoutes.playing(route, title.isMovie)) } },
            state.playlistRoute?.let { route -> DetailPlay(PlayLabels.playlist("Play")) { onOpen(com.aeriotv.android.Routes.playing(route)) } },
        )
        val canRequest = (state.action == TitleAction.Request ||
            (state.action as? TitleAction.Play)?.canRequestMore == true) && (title.isMovie || missing.isNotEmpty())
        val requestLabel = when {
            state.sending -> "Requesting..."
            !title.isMovie && missing.size == detail.seasons.size -> "Request All Seasons"
            !title.isMovie -> "Request Missing Seasons"
            plays.isNotEmpty() -> DetailCopy.GET
            else -> DetailCopy.REQUEST
        }
        val request = if (canRequest) {
            DetailAction(requestLabel, DetailIcon.REQUEST, accent = true, tvRow = true) { viewModel.request(null) }
        } else null
        val actions = listOfNotNull(
            // With nothing to play the request is the big button; otherwise it joins the round ones.
            request?.takeIf { plays.isNotEmpty() },
            state.playlistRoute?.takeIf { !title.isMovie }?.let { route ->
                DetailAction(PlayLabels.PLAYLIST_EPISODES, DetailIcon.EPISODES, tvRow = true) { onOpen(route) }
            },
            state.serverRoute?.takeIf { !title.isMovie }?.let { route ->
                DetailAction(PlayLabels.serverEpisodes(), DetailIcon.EPISODES, tvRow = true) { onOpen(route) }
            },
            if (arrived) DetailAction("Remove from Ready to Watch", DetailIcon.REMOVE) { viewModel.dismissArrival() } else null,
            if (clearable) DetailAction("Remove from My Requests", DetailIcon.REMOVE) { viewModel.dismissArrival() } else null,
        ).toMutableList()
        val card = DetailCopy.statusCard(state.action, System.currentTimeMillis())
            ?: statusLabel(state.action)?.takeIf { plays.isEmpty() && request == null }?.let { DetailStatus(it, null, null) }
        // A remote needs somewhere to stand: with nothing to press, the status takes the focus.
        val status = if (isTv && plays.isEmpty() && request == null && actions.isEmpty() && card != null) {
            actions += DetailAction(card.title, DetailIcon.INFO, tvRow = true) {}
            null
        } else card
        val onServer = state.serverRoute != null
        val inPlaylist = state.playlistRoute != null
        LazyColumn(contentPadding = PaddingValues(bottom = 12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            item(key = "header") {
                DetailHeader(
                    isTv = isTv,
                    art = seerrPosterUrl(title.posterPath),
                    title = title.title,
                    meta = listOfNotNull(title.year?.toString(), if (title.isMovie) "Movie" else "Series"),
                    rating = title.rating?.takeIf { it > 0 }?.let { String.format("%.1f", it) },
                    plot = title.overview,
                    badges = listOfNotNull(
                        if (onServer || inPlaylist || canRequest) DetailCopy.sourceBadge(onServer, inPlaylist) else null,
                        DetailCopy.statusBadge(state.action),
                    ),
                    plays = plays,
                    status = status,
                    actions = actions,
                    firstFocus = firstAction,
                    request = request?.takeIf { plays.isEmpty() },
                    requestHint = DetailCopy.REQUEST_HINT.takeIf { plays.isEmpty() && request != null && title.isMovie },
                )
                state.message?.let { Text(it, color = MaterialTheme.colorScheme.tertiary, modifier = Modifier.padding(horizontal = inset, vertical = 8.dp)) }
            }
            items(detail.seasons, key = { it.number }) { season ->
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = inset, vertical = 4.dp)
                        .then(if (season.number == askedSeason) Modifier.focusRequester(seasonFocus) else Modifier)
                        // A row with nothing to press still takes the remote, or the list below it cannot be reached.
                        .then(if (isTv && !season.requestable) Modifier.dpadFocusRing(RoundedCornerShape(8.dp)).focusable() else Modifier),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("Season ${season.number}", Modifier.width(140.dp), color = MaterialTheme.colorScheme.onBackground)
                    if (season.requestable) Action("Request") { askedSeason = season.number; viewModel.request(listOf(season.number)) }
                    else Text(seasonLabel(season), color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }
}

@Composable
private fun Action(label: String, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Button(onClick = onClick, modifier = modifier.dpadFocusRing(RoundedCornerShape(50))) { Text(label) }
}

private fun statusLabel(action: TitleAction): String? = when (action) {
    is TitleAction.Play -> null
    TitleAction.Request -> "Nothing Left to Request"
    TitleAction.Requested -> "Requested"
    is TitleAction.Downloading -> DownloadEta.label(action.percent, action.finishesAtMs, System.currentTimeMillis())
    TitleAction.NotInLibraryYet -> "Not in ${ServerNaming.requests} Yet"
    TitleAction.Unavailable -> "Not Available"
}

private fun seasonLabel(season: SeerrSeason): String = if (season.available) SourceBadge.SERVER else "Requested"
