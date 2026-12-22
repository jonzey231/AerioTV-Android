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

/**
 * A media server title opened by its key (the server's library, a request, a deep link): every movie
 * and show has one page, the same as a playlist title's, so this only reads which title it is and
 * hands over to that page ([onOpenPage], in its place). It shows a spinner meanwhile, and the reason
 * with a Retry if the server cannot be read.
 */
@Composable
fun ServerDetailScreen(
    onOpenPage: (String) -> Unit,
    /** Set when "Play from Plex" was pressed for a show on another page: the page plays at once. */
    autoPlay: Boolean = false,
    viewModel: ServerDetailViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val isTv = rememberIsTvDevice()
    val retry = remember { FocusRequester() }
    state.page?.let { page ->
        LaunchedEffect(page) { onOpenPage(if (autoPlay) "$page?play=true" else page) }
    }
    LaunchedEffect(state.loading, state.error) {
        if (isTv && !state.loading && state.error != null) {
            withFrameNanos {}
            runCatching { retry.requestFocus() }
        }
    }
    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).safeDrawingPadding()) {
        Message(
            state.error,
            loading = state.loading || state.page != null,
            modifier = Modifier.padding(horizontal = if (isTv) 40.dp else 16.dp),
            retryFocus = retry,
            onRetry = viewModel::load,
        )
    }
}

private const val PREFETCH = 14
