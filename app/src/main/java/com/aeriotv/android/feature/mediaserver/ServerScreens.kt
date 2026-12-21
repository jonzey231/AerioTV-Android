package com.aeriotv.android.feature.mediaserver

import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.Lifecycle
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.compose.AsyncImage
import coil3.network.NetworkHeaders
import coil3.network.httpHeaders
import coil3.request.ImageRequest
import com.aeriotv.android.core.media.server.ServerItem
import com.aeriotv.android.core.media.server.ServerItemType
import com.aeriotv.android.feature.detail.DetailAction
import com.aeriotv.android.feature.detail.DetailCopy
import com.aeriotv.android.feature.detail.DetailHeader
import com.aeriotv.android.feature.detail.DetailIcon
import com.aeriotv.android.feature.detail.DetailPlay
import com.aeriotv.android.ui.settings.dpadFocusRing
import com.aeriotv.android.ui.settings.rememberIsTvDevice

@Composable
private fun Poster(poster: ServerPoster?, modifier: Modifier) {
    val context = LocalContext.current
    val request = remember(poster) {
        poster?.let {
            val headers = NetworkHeaders.Builder()
            it.headers.forEach { (name, value) -> headers[name] = value }
            ImageRequest.Builder(context).data(it.url).httpHeaders(headers.build()).build()
        }
    }
    AsyncImage(
        model = request,
        contentDescription = null,
        contentScale = ContentScale.Crop,
        modifier = modifier
            .aspectRatio(2f / 3f)
            .clip(RoundedCornerShape(8.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant),
    )
}

@Composable
private fun Message(
    text: String?,
    loading: Boolean,
    modifier: Modifier = Modifier,
    retryFocus: FocusRequester? = null,
    onRetry: (() -> Unit)? = null,
) {
    if (!loading && text == null) return
    Column(modifier.fillMaxWidth().padding(24.dp), Arrangement.spacedBy(12.dp), Alignment.CenterHorizontally) {
        if (loading) {
            CircularProgressIndicator()
            return@Column
        }
        Text(text.orEmpty(), color = MaterialTheme.colorScheme.onBackground)
        if (onRetry != null) {
            Button(
                onClick = onRetry,
                modifier = Modifier
                    .then(if (retryFocus != null) Modifier.focusRequester(retryFocus) else Modifier)
                    .dpadFocusRing(RoundedCornerShape(50)),
            ) { Text("Retry") }
        }
    }
}

@Composable
fun ServerBrowseScreen(onOpen: (ServerItem) -> Unit, viewModel: ServerBrowseViewModel = hiltViewModel()) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val isTv = rememberIsTvDevice()
    val firstChip = remember { FocusRequester() }
    val returnTo = remember { FocusRequester() }
    val retry = remember { FocusRequester() }
    var lastOpened by rememberSaveable { mutableStateOf<String?>(null) }
    LaunchedEffect(state.error != null) {
        // Nothing else to stand on when the libraries themselves could not be read.
        if (isTv && state.error != null && state.libraries.isEmpty()) {
            withFrameNanos {}
            runCatching { retry.requestFocus() }
        }
    }
    LaunchedEffect(state.libraries.isNotEmpty()) {
        if (isTv && state.libraries.isNotEmpty()) {
            // The grid needs a frame to lay the opened poster out again.
            withFrameNanos {}
            if (lastOpened == null || runCatching { returnTo.requestFocus() }.isFailure) {
                runCatching { firstChip.requestFocus() }
            }
        }
    }

    Column(
        Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).safeDrawingPadding()
            .padding(horizontal = if (isTv) 40.dp else 12.dp, vertical = if (isTv) 24.dp else 8.dp),
    ) {
        // Scrolls: a server can have more libraries than fit across.
        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            itemsIndexed(state.libraries, key = { _, library -> library.key }) { index, library ->
                FilterChip(
                    selected = library.key == state.selected,
                    onClick = { viewModel.select(library.key) },
                    label = { Text(library.title) },
                    modifier = Modifier
                        .then(if (index == 0) Modifier.focusRequester(firstChip) else Modifier)
                        .dpadFocusRing(RoundedCornerShape(8.dp)),
                )
            }
        }
        Message(state.error, loading = state.loading && state.items.isEmpty(), retryFocus = retry, onRetry = viewModel::retry)
        LazyVerticalGrid(
            columns = GridCells.Adaptive(if (isTv) 130.dp else 110.dp),
            contentPadding = PaddingValues(vertical = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            items(state.items, key = { it.ratingKey }) { item ->
                // Ask for the next page a couple of rows before the end.
                if (item.ratingKey == state.items.getOrNull(state.items.size - PREFETCH)?.ratingKey) {
                    LaunchedEffect(state.items.size) { viewModel.loadMore() }
                }
                Column(
                    Modifier
                        .then(if (item.ratingKey == lastOpened) Modifier.focusRequester(returnTo) else Modifier)
                        .dpadFocusRing(RoundedCornerShape(8.dp))
                        .clickable {
                            lastOpened = item.ratingKey
                            onOpen(item)
                        }
                        .padding(4.dp),
                ) {
                    Poster(remember(item.ratingKey) { viewModel.poster(item) }, Modifier.fillMaxWidth())
                    Text(
                        text = item.title,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onBackground,
                    )
                }
            }
        }
    }
}

@Composable
fun ServerDetailScreen(
    onPlay: (ServerItem) -> Unit,
    onPlayFromStart: (ServerItem) -> Unit = onPlay,
    onOpenPlaylist: (String) -> Unit = {},
    onBrowsePlaylist: (String) -> Unit = {},
    /** Set when "Play from Plex" was pressed for a show on another page. */
    autoPlay: Boolean = false,
    viewModel: ServerDetailViewModel = hiltViewModel(),
    continueVm: ServerContinueViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val isTv = rememberIsTvDevice()
    val firstAction = remember { FocusRequester() }
    val rowKeys by continueVm.rowKeys.collectAsStateWithLifecycle()
    var lastPlayed by rememberSaveable { mutableStateOf<String?>(null) }
    // From here to the page's first art, for the device benchmarks (PerfMarks).
    LaunchedEffect(Unit) {
        com.aeriotv.android.core.debug.PerfMarks.untilNextImage(com.aeriotv.android.core.debug.PerfMarks.DETAIL)
    }
    val retry = remember { FocusRequester() }
    LaunchedEffect(state.loading) {
        if (isTv && !state.loading) {
            withFrameNanos {}
            val target = if (state.error != null || state.episodesFailed) retry else firstAction
            runCatching { target.requestFocus() }
        }
    }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { viewModel.shownAgain() }

    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).safeDrawingPadding()) {
        Message(state.error, state.loading, Modifier.padding(horizontal = if (isTv) 40.dp else 16.dp), retry, viewModel::load)
        val item = state.item ?: return@Column
        // A show opens on the episode to watch next: the one part way through, else the next unwatched.
        val next = remember(state.episodes) { com.aeriotv.android.core.media.plex.ServerNextEpisode.pick(state.episodes) }
        var autoPlayed by rememberSaveable { mutableStateOf(false) }
        LaunchedEffect(next?.first?.ratingKey) {
            val episode = next?.first ?: return@LaunchedEffect
            if (!autoPlay || autoPlayed) return@LaunchedEffect
            autoPlayed = true
            lastPlayed = episode.ratingKey
            onPlay(episode)
        }
        val movie = item.type == ServerItemType.MOVIE
        val episode = next?.takeIf { item.type == ServerItemType.SHOW }
        val resuming = if (movie) item.viewOffsetMs > 0 && item.viewCount == 0 else episode?.second == true
        // The same title on the other servers set up: one button each, alphabetical, after this one's.
        val openRoute = LocalOpenServerRoute.current
        val others = rememberOtherServerCopies(if (movie) "m" else "s", item.tmdbId, item.ratingKey)
        val otherNext = rememberNextServerEpisodes(if (movie) emptyList() else others)
        val otherPlays = if (movie) {
            others.map { key -> DetailPlay(PlayLabels.server(resuming, PlayLabels.nameOf(key))) { openRoute(ServerRoutes.play(key)) } }
        } else {
            otherNext.map { (ep, started) ->
                DetailPlay(PlayLabels.serverEpisode(started, ep.season, ep.episode, PlayLabels.nameOf(ep.ratingKey))) { openRoute(ServerRoutes.play(ep.ratingKey)) }
            }
        }
        val plays = listOfNotNull(
            if (movie) {
                DetailPlay(
                    label = PlayLabels.server(resuming, PlayLabels.nameOf(item.ratingKey)),
                    detail = if (resuming) DetailCopy.timeLeft(item.viewOffsetMs, item.durationMs) else null,
                    progress = if (resuming) DetailCopy.progress(item.viewOffsetMs, item.durationMs) else null,
                ) { onPlay(item) }
            } else null,
            episode?.let { (ep, started) ->
                DetailPlay(PlayLabels.serverEpisode(started, ep.season, ep.episode, PlayLabels.nameOf(ep.ratingKey))) { lastPlayed = ep.ratingKey; onPlay(ep) }
            },
        ) + otherPlays + listOfNotNull(
            state.playlistRoute?.let { route -> DetailPlay(PlayLabels.playlist("Play")) { onOpenPlaylist(route) } },
        )
        val actions = listOfNotNull(
            state.playlistRoute?.takeIf { !movie }?.let { route ->
                DetailAction(PlayLabels.PLAYLIST_EPISODES, DetailIcon.EPISODES, tvRow = true) { onBrowsePlaylist(route) }
            },
            if (resuming) {
                DetailAction("Start Over", DetailIcon.START_OVER) {
                    val target = if (movie) item else episode?.first
                    if (target != null) {
                        if (!movie) lastPlayed = target.ratingKey
                        onPlayFromStart(target)
                    }
                }
            } else null,
            if (item.ratingKey in rowKeys) {
                DetailAction("Remove from Continue Watching", DetailIcon.REMOVE, danger = true) {
                    continueVm.hideRating(item.ratingKey)
                    runCatching { firstAction.requestFocus() }
                }
            } else null,
        )
        val art = rememberServerArt(state.poster)
        LazyColumn(contentPadding = PaddingValues(bottom = 12.dp)) {
            item(key = "header") {
                DetailHeader(
                    isTv = isTv,
                    art = art,
                    title = item.title,
                    meta = listOfNotNull(item.year?.toString(), item.durationMs.takeIf { movie && it > 0 }?.let { "${(it + 59_999) / 60_000} min" }),
                    rating = null,
                    plot = item.summary,
                    badges = listOf(DetailCopy.sourceBadge(onServer = true, inPlaylist = state.playlistRoute != null)),
                    plays = plays,
                    status = null,
                    actions = actions,
                    firstFocus = firstAction,
                )
                if (item.type == ServerItemType.SHOW && state.episodes.any { it.viewCount > 0 || it.viewOffsetMs > 0 }) {
                    Box(Modifier.padding(horizontal = if (isTv) 40.dp else 16.dp)) { NextEpisodeNote(item.tmdbId, item.title, item.year) }
                }
            }
            if (state.episodesFailed && !state.loading) {
                item(key = "episodes-failed") { Message("The episodes could not be read right now.", loading = false, retryFocus = retry, onRetry = viewModel::load) }
            }
            items(state.episodes, key = { it.ratingKey }) { episode ->
                Text(
                    text = "S${episode.season ?: 0} E${episode.episode ?: 0}  ${episode.title}",
                    color = MaterialTheme.colorScheme.onBackground,
                    modifier = Modifier
                        .padding(horizontal = if (isTv) 40.dp else 16.dp)
                        .fillMaxWidth()
                        .then(
                            if (plays.isEmpty() && actions.isEmpty() &&
                                episode.ratingKey == (lastPlayed ?: state.episodes.first().ratingKey)
                            ) {
                                Modifier.focusRequester(firstAction)
                            } else {
                                Modifier
                            },
                        )
                        .dpadFocusRing(RoundedCornerShape(8.dp))
                        .clickable {
                            lastPlayed = episode.ratingKey
                            onPlay(episode)
                        }
                        .padding(12.dp),
                )
            }
        }
    }
}

/** A media server poster with the headers the server wants, for the page header. */
@Composable
private fun rememberServerArt(poster: ServerPoster?): Any? {
    val context = LocalContext.current
    return remember(poster) {
        poster?.let {
            val headers = NetworkHeaders.Builder()
            it.headers.forEach { (name, value) -> headers[name] = value }
            ImageRequest.Builder(context).data(it.url).httpHeaders(headers.build()).build()
        }
    }
}

private const val PREFETCH = 14
