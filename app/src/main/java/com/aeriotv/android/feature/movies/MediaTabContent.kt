package com.aeriotv.android.feature.movies

import com.aeriotv.android.core.data.vod.readAround
import com.aeriotv.android.ui.scale.subtext
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Cancel
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.FilterList
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.SwapVert
import androidx.compose.material3.CircularProgressIndicator
import com.aeriotv.android.ui.scale.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.layout
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.compose.AsyncImage
import com.aeriotv.android.feature.livetv.ManageGroupsSheet
import com.aeriotv.android.feature.livetv.rememberLiveTvFormFactor
import com.aeriotv.android.feature.ondemand.OnDemandViewModel
import com.aeriotv.android.feature.settings.SettingsViewModel
import com.aeriotv.android.ui.adaptive.LocalTabBarBottomInset
import androidx.compose.material3.windowsizeclass.WindowWidthSizeClass
import kotlinx.coroutines.launch

/**
 * Movies / TV Shows tab, phone and tablet (media-center redesign, Apple
 * parity with MoviesView on iPhone). Top to bottom: 22 dp room, library
 * header (title + count, search / sort / filter circles), genre pills, the
 * poster grid (3 columns on compact width, adaptive wider), and an alphabet
 * rail on the right once the header has scrolled off. Pull to refresh sweeps
 * the provider. The hero deck lands above the header in a later pass.
 */
@Composable
fun MediaTabContent(
    kind: MediaKind,
    onMovieClick: (String) -> Unit,
    onSeriesClick: (Int) -> Unit,
    onEpisodeResume: (String) -> Unit,
    onResumeMovie: (String) -> Unit,
    onPlayMovie: (String) -> Unit = onResumeMovie,
    /** Hero "Play from Beginning": start at 0 and KEEP the Continue Watching
     *  row (tvOS MoviesView:1507-1511 plays with resumePositionMs 0). */
    onPlayMovieFromStart: (String) -> Unit = onPlayMovie,
    onEpisodeResumeFromStart: (String) -> Unit = onEpisodeResume,
    viewModel: OnDemandViewModel = hiltViewModel(),
    settingsVm: SettingsViewModel = hiltViewModel(),
    watchVm: com.aeriotv.android.feature.watchprogress.WatchProgressViewModel = hiltViewModel(),
    watchlistVm: WatchlistViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    // Hidden titles (Logan 2026-09-14): long press hides a title everywhere,
    // and the Filter list gains a "Hidden" category while anything is hidden.
    val hiddenTitles by viewModel.hiddenTitles.collectAsStateWithLifecycle()
    // Watchlist (Apple parity): a second deck under Continue Watching, and
    // Add / Remove entries on every poster and hero menu.
    val watchlistEntries by watchlistVm.entries.collectAsStateWithLifecycle(initialValue = emptyList())
    val watchlistKeys = remember(watchlistEntries) { watchlistEntries.map { it.key }.toSet() }
    val watchlistPages: List<MediaHeroPage> = remember(watchlistEntries, state.catalogMovies, state.catalogSeries, state.resolvedMovies, state.resolvedSeries, kind, hiddenTitles) {
        watchlistEntries.filter { it.isMovie == (kind == MediaKind.Movies) && it.key !in hiddenTitles }.map { e ->
            // Indexed lookups (Logan 2026-09-11): the per-entry scan over the
            // whole library cost 185 ms on the main thread at every Movies open.
            val m = if (e.isMovie) viewModel.movieByUuid(e.key.removePrefix("m:")) else null
            val sr = if (!e.isMovie) e.key.removePrefix("s:").toIntOrNull()?.let { viewModel.seriesById(it) } else null
            val item = m?.toMediaItem() ?: sr?.toMediaItem() ?: MediaItem(
                key = e.key, title = e.title, year = e.year, rating = e.rating, posterUrl = e.posterUrl, category = null,
                movieUuid = if (e.isMovie) e.key.removePrefix("m:") else null,
                seriesId = if (!e.isMovie) e.key.removePrefix("s:").toIntOrNull() else null,
            )
            MediaHeroPage(
                key = "wl:" + e.key, title = item.title, artUrl = item.posterUrl, year = item.year, season = null, episode = null,
                durationSecs = m?.durationSeconds, genre = m?.genre ?: sr?.genre, rating = item.rating,
                positionMs = 0L, durationMs = 0L, item = item, tmdbId = m?.tmdbId ?: sr?.tmdbId, isMovie = e.isMovie,
                plot = m?.plot ?: sr?.plot,
            )
        }
    }
    // Continue Watching (Apple parity, heroPages): unfinished progress rows,
    // newest first, movies for the Movies tab and one page per series for
    // TV Shows (the newest episode row wins), at most 12.
    // Remembered: a call per recomposition built a new Room flow (and a new
    // collector) on every rebuild of the tab (perf 2026-10-03).
    val recentFlow = remember(watchVm) { watchVm.observeRecent(40) }
    val recentProgress by recentFlow.collectAsStateWithLifecycle(initialValue = emptyList())
    val heroPages: List<MediaHeroPage> = remember(recentProgress, state.catalogMovies, state.catalogSeries, state.resolvedMovies, state.resolvedSeries, kind, hiddenTitles) {
        val rows = recentProgress.filter { r ->
            r.positionMs > 0L && !r.isFinished && (r.durationMs <= 0L || r.positionMs < r.durationMs - 5 * 60_000L)
        }
        if (kind == MediaKind.Movies) {
            rows.filter { it.vodType == "movie" }.mapNotNull { r ->
                val m = viewModel.movieByUuid(r.videoId)
                // A row the player saved before the title was known reads
                // "On Demand"; without the movie loaded there is nothing to show.
                if (m == null && (r.title.isBlank() || r.title == "On Demand")) return@mapNotNull null
                MediaHeroPage(
                    key = "cw:" + r.videoId, title = m?.let { displayTitle(it.displayName, it.year) } ?: displayTitle(r.title, null),
                    artUrl = m?.posterUrl ?: r.posterUrl, year = m?.year, season = null, episode = null,
                    durationSecs = m?.durationSeconds ?: (r.durationMs / 1000L).toInt().takeIf { it > 0 },
                    genre = m?.genre, rating = m?.rating, positionMs = r.positionMs, durationMs = r.durationMs,
                    item = m?.toMediaItem() ?: MediaItem(key = "m:" + r.videoId, title = r.title, year = null, rating = null,
                        posterUrl = r.posterUrl, category = null, movieUuid = r.videoId),
                    tmdbId = m?.tmdbId, isMovie = true, plot = m?.plot,
                )
            }.filter { it.item?.key !in hiddenTitles }.take(12)
        } else {
            rows.filter { it.vodType == "episode" && it.seriesId != null }
                .distinctBy { it.seriesId }
                .mapNotNull { r ->
                    val sId = r.seriesId?.toIntOrNull() ?: return@mapNotNull null
                    val series = viewModel.seriesById(sId) ?: return@mapNotNull null
                    MediaHeroPage(
                        key = "cw:" + r.videoId, title = displayTitle(series.displayName, series.year),
                        artUrl = series.posterUrl ?: r.posterUrl, year = series.year,
                        season = r.seasonNumber, episode = r.episodeNumber,
                        durationSecs = (r.durationMs / 1000L).toInt().takeIf { it > 0 },
                        genre = series.genre, rating = series.rating, positionMs = r.positionMs, durationMs = r.durationMs,
                        item = series.toMediaItem(), tmdbId = series.tmdbId, isMovie = false, plot = series.plot,
                    )
                }.filter { it.item?.key !in hiddenTitles }.take(12)
        }
    }
    // The keys the TV hero hold is allowed to keep alive: the Continue
    // Watching progress rows themselves, before the library resolves them.
    // A row the user removes leaves this set at once, so the held hero
    // cannot outlive it (removal is a user action, not a load transition).
    val progressKeys: Set<String> = remember(recentProgress, state.catalogMovies, state.catalogSeries, state.resolvedMovies, state.resolvedSeries, kind, hiddenTitles) {
        val rows = recentProgress.filter { r ->
            r.positionMs > 0L && !r.isFinished && (r.durationMs <= 0L || r.positionMs < r.durationMs - 5 * 60_000L)
        }
        if (kind == MediaKind.Movies) {
            rows.filter { it.vodType == "movie" }
                .filterNot { r -> (viewModel.movieByUuid(r.videoId)?.toMediaItem()?.key ?: ("m:" + r.videoId)) in hiddenTitles }
                .map { "cw:" + it.videoId }.toSet()
        } else {
            rows.filter { it.vodType == "episode" && it.seriesId != null }
                .distinctBy { it.seriesId }
                .filterNot { r ->
                    val s = r.seriesId?.toIntOrNull()?.let { viewModel.seriesById(it) }
                    s != null && s.toMediaItem().key in hiddenTitles
                }
                .map { "cw:" + it.videoId }.toSet()
        }
    }
    LaunchedEffect(Unit) { viewModel.ensureLoaded() }
    // Tell the sweep the library is on screen: a foreground sweep then runs
    // unpaced with a few pages in flight, and falls back to the paced walk as
    // soon as the user leaves (Logan 2026-09-16). Keyed on LocalTabIsActive,
    // NOT on composition: MainScaffold keeps every visited tab composed and
    // merely hides it, so a DisposableEffect(Unit) here would report the tab
    // as on screen for the rest of the session.
    val tabIsActive = com.aeriotv.android.feature.main.LocalTabIsActive.current
    androidx.compose.runtime.DisposableEffect(tabIsActive) {
        if (tabIsActive) viewModel.setLibraryVisible(true)
        onDispose { if (tabIsActive) viewModel.setLibraryVisible(false) }
    }
    val compact = rememberLiveTvFormFactor().widthClass == WindowWidthSizeClass.Compact
    val hiddenGroups by (if (kind == MediaKind.Movies) settingsVm.hiddenMovieGroups else settingsVm.hiddenSeriesGroups)
        .collectAsStateWithLifecycle(initialValue = emptySet())
    val sortWire by (if (kind == MediaKind.Movies) settingsVm.moviesSortOrder else settingsVm.seriesSortOrder)
        .collectAsStateWithLifecycle(initialValue = "titleAZ")
    val sortOrder = MediaSortOrder.fromWire(sortWire)

    // Genre pill selection lives in the view model with the built list, so a
    // tab return finds the same page it left (tvos_movies_spec 1.3).
    val selectedGenre by viewModel.selectedGenre(kind == MediaKind.Movies).collectAsStateWithLifecycle()
    // Deliberately NOT rememberSaveable: a search left open must not be
    // restored when this tab re-mounts (the minimize / PiP return path), or
    // the field's focus effect runs again and the keyboard pops up.
    var searchActive by remember { mutableStateOf(false) }
    var query by remember { mutableStateOf("") }
    com.aeriotv.android.ui.search.CloseSearchOnLeave(searchActive) {
        searchActive = false
        query = ""
    }
    var showSort by remember { mutableStateOf(false) }
    var showManageGroups by remember { mutableStateOf(false) }

    val groupNames = if (kind == MediaKind.Movies) state.movieGroupNames else state.seriesGroupNames
    // The Hidden category is a normal Filter row: offered only while
    // something is hidden, unchecked by default, and its pill (and its
    // titles) appear only once the user checks it.
    val hiddenCategoryOffered = hiddenTitles.isNotEmpty()
    val hiddenCategoryShown by viewModel.hiddenCategoryShown(kind == MediaKind.Movies).collectAsStateWithLifecycle()
    val genrePills = remember(groupNames, hiddenGroups, hiddenCategoryOffered, hiddenCategoryShown) {
        val groups = groupNames.filterNot { it in hiddenGroups }
        if (hiddenCategoryOffered && hiddenCategoryShown) listOf(com.aeriotv.android.feature.ondemand.HIDDEN_CATEGORY) + groups else groups
    }
    // Unhiding the last title takes the category away: drop the selection
    // with it so the page does not sit on a pill that no longer exists.
    val showingHidden = selectedGenre == com.aeriotv.android.feature.ondemand.HIDDEN_CATEGORY
    LaunchedEffect(hiddenCategoryOffered, hiddenCategoryShown, showingHidden) {
        if (showingHidden && !(hiddenCategoryOffered && hiddenCategoryShown)) {
            viewModel.setSelectedGenre(kind == MediaKind.Movies, null)
        }
    }
    // The Filter list gets "Hidden" as its FIRST row; the dialogs speak in
    // hidden groups, so an unchecked Hidden row is the category sitting in
    // that set. Persisted separately (per playlist), never in the group set.
    val filterGroups = remember(groupNames, hiddenCategoryOffered) {
        if (hiddenCategoryOffered) listOf(com.aeriotv.android.feature.ondemand.HIDDEN_CATEGORY) + groupNames else groupNames
    }
    val filterHidden = remember(hiddenGroups, hiddenCategoryOffered, hiddenCategoryShown) {
        if (hiddenCategoryOffered && !hiddenCategoryShown) hiddenGroups + com.aeriotv.android.feature.ondemand.HIDDEN_CATEGORY else hiddenGroups
    }
    val onFilterChange: (Set<String>) -> Unit = { next ->
        if (hiddenCategoryOffered) {
            viewModel.setHiddenCategoryShown(kind == MediaKind.Movies, com.aeriotv.android.feature.ondemand.HIDDEN_CATEGORY !in next)
        }
        val groupsOnly = next - com.aeriotv.android.feature.ondemand.HIDDEN_CATEGORY
        if (kind == MediaKind.Movies) settingsVm.setHiddenMovieGroups(groupsOnly) else settingsVm.setHiddenSeriesGroups(groupsOnly)
    }
    // "Updating" is driven by the SWEEP, not just the first-page load: on both
    // the phone (the pull-to-refresh spinner) and TV (the "Updating" line) the
    // indicator is up for as long as the sweep is walking the server
    // (Logan 2026-09-16).
    val isLoading = if (kind == MediaKind.Movies) {
        state.isLoading || state.sweepingMovies
    } else {
        state.isLoadingSeries || state.sweepingSeries
    }
    val isSearching = query.isNotBlank()

    // The library build (title cleanup, diacritic folding and the sort over
    // tens of thousands of rows) runs off the main thread; the previous list
    // stays on screen until the new one lands. Built inline it stalled the
    // first open of Movies for ~3 s and TV Shows for ~1 s on the Nothing
    // Phone (Logan 2026-09-09, "switching tabs freezes for a couple seconds").
    val gridState = if (com.aeriotv.android.ui.settings.rememberIsTvDevice()) com.aeriotv.android.ui.tv.rememberTvMediaGridState() else rememberLazyGridState()
    // Re-tap of the Movies / TV Shows tab you are already on: the grid goes
    // back to the top. A detail is a route of its own (the bar is not up
    // there), so there is nothing to pop first. Phone and tablet only.
    com.aeriotv.android.feature.main.OnTabReselect(
        if (kind == MediaKind.Movies) {
            com.aeriotv.android.feature.main.AppTab.Movies
        } else {
            com.aeriotv.android.feature.main.AppTab.TVShows
        },
    ) { gridState.animateScrollToItem(0) }
    // The filtered + sorted list and its rail letters are BUILT AND CACHED in
    // OnDemandViewModel, keyed by the source list identity plus the hidden
    // groups, the genre pill and the sort order. It runs in the background
    // while another tab is showing, so the first open of Movies no longer
    // waits out the 5.7 s build it used to start here, and a re-open with an
    // unchanged key is free (tvOS never rebuilds on return).
    val builtLibrary by viewModel.library(kind == MediaKind.Movies).collectAsStateWithLifecycle()
    val libraryPending by viewModel.libraryPending(kind == MediaKind.Movies).collectAsStateWithLifecycle()
    var libraryBuilt by remember { mutableStateOf(builtLibrary) }
    // The provider sweep republishes every few seconds, and applying a
    // multi-thousand-item rebuild mid-scroll reads as stutter, so tvOS HOLDS
    // a recomputed library until the scroll rests (MoviesView.swift:536-551,
    // 1782-1791). The first population publishes at once.
    LaunchedEffect(builtLibrary, gridState.isScrollInProgress) {
        if (builtLibrary === libraryBuilt) return@LaunchedEffect
        if (libraryBuilt.items.isEmpty() || !gridState.isScrollInProgress) {
            // The rows the grid is about to ask for, read before it can: a miss reads on main.
            builtLibrary.items.readAround(gridState.firstVisibleItemIndex)
            libraryBuilt = builtLibrary
        }
    }
    val library: List<MediaItem> = libraryBuilt.items
    // Search hits (iOS searchHits / filteredMovies): the server results plus
    // the TMDB person's titles found in the library, deduped by key and
    // sorted by the tab's sort order. A provider pick re-runs the server
    // search with the account filter; person hits carry no provider, so only
    // the server's answer counts then.
    val personMatchName = if (kind == MediaKind.Movies) state.personMatchName else state.seriesPersonMatchName
    val selectedProviderId = if (kind == MediaKind.Movies) state.selectedProviderId else state.seriesSelectedProviderId
    val results: List<MediaItem> = remember(
        state.searchResults, state.seriesSearchResults, state.personMatches, state.seriesPersonMatches,
        selectedProviderId, kind, sortOrder,
    ) {
        val server = if (kind == MediaKind.Movies) state.searchResults.map { it.toMediaItem() } else state.seriesSearchResults.map { it.toMediaItem() }
        val people = when {
            selectedProviderId != null -> emptyList()
            kind == MediaKind.Movies -> state.personMatches.map { it.toMediaItem() }
            else -> state.seriesPersonMatches.map { it.toMediaItem() }
        }
        val seen = HashSet<String>()
        (server + people).filter { seen.add(it.key) }.sortedBy(sortOrder)
    }
    // Search never surfaces a hidden title; while the Hidden category is
    // selected it searches the hidden titles instead.
    val visibleResults = remember(results, hiddenTitles, showingHidden) {
        if (showingHidden) results.filter { it.key in hiddenTitles } else results.filterNot { it.key in hiddenTitles }
    }
    // Provider pills (iOS providerPills): Dispatcharr Direct Connect only,
    // shown while searching when the account list has two or more providers.
    val providerIds = remember(state.providerNames) { state.providerNames.keys.sorted() }
    val showProviderPills = isSearching && providerIds.size >= 2
    val gridItems = if (isSearching) visibleResults else library
    val available: Set<Char> = libraryBuilt.letters

    // Persistent TMDB art (Logan 2026-09-04: TMDB first when a key is set,
    // the provider's poster as the fallback). ONE observer per tab: the
    // version bump hands out a fresh resolver, which re-reads the cache for
    // the cards that recompose, instead of an observer on every card.
    // Only the ACTIVE tab follows the bumps (perf 2026-10-03): the art pass
    // bumps every ~2 s for minutes, and MainScaffold keeps hidden tabs
    // composed, so collecting here rebuilt both hidden poster grids on every
    // bump. A hidden tab keeps its last value and catches up to the latest
    // the moment it becomes active, so what the user sees is unchanged.
    var artVersion by remember { androidx.compose.runtime.mutableIntStateOf(0) }
    LaunchedEffect(tabIsActive, viewModel) {
        if (!tabIsActive) return@LaunchedEffect
        viewModel.artVersion.collect { artVersion = it }
    }
    val posterUrlFor: (MediaItem) -> String? = remember(artVersion, viewModel) {
        { item -> viewModel.artPosterUrl(item.artKey) ?: item.posterUrl }
    }
    // TMDB-first year and rating per card, re-read on the same art bumps
    // (Logan 2026-11-03). Applied per cell, never to the whole catalog.
    val metaFor: (MediaItem) -> MediaItem = remember(artVersion, viewModel) {
        { item -> viewModel.withTmdbMeta(item) }
    }
    val heroMetaFor: (MediaHeroPage) -> MediaHeroPage = remember(artVersion, viewModel) {
        { page -> viewModel.withTmdbMeta(page) }
    }

    // Hero backdrops (Apple parity: TMDB backdrop per hero page when a key is
    // set); the cropped poster shows until one arrives. Cached per page key.
    // Held in the view model, not in a remember that dies with the tab: a
    // return finds the resolved art already there.
    val backdrops by viewModel.heroBackdrops.collectAsStateWithLifecycle()
    LaunchedEffect(heroPages.map { it.key } + watchlistPages.map { it.key }) {
        for (page in heroPages + watchlistPages) {
            if (viewModel.heroBackdropResolved(page.key)) continue
            val artKey = page.item?.artKey ?: tmdbArtKey(page.title, page.isMovie)
            viewModel.putHeroBackdrop(page.key, viewModel.heroBackdropUrl(artKey, page.tmdbId, tmdbSearchTitle(page.title, page.year), page.isMovie))
        }
    }

    // The tab knows which titles are on screen first, so the art pass runs the
    // hero carousel ahead of the rest of the library (Apple MoviesView:145).
    LaunchedEffect(heroPages.map { it.key }, kind) {
        if (heroPages.isEmpty()) return@LaunchedEffect
        val priority = heroPages.mapNotNull { page ->
            val t = searchTitle(page.title)
            if (t.isBlank()) null else (page.item?.artKey ?: tmdbArtKey(t, page.isMovie)) to tmdbSearchTitle(t, page.year)
        }
        if (priority.isNotEmpty()) viewModel.enrichArt(priority, kind == MediaKind.Movies)
    }

    // A hero title the background pass resolves after the effect above ran:
    // re-read the cache on the next version bump so the carousel catches up.
    LaunchedEffect(artVersion) {
        if (artVersion == 0) return@LaunchedEffect
        for (page in heroPages + watchlistPages) {
            if (backdrops[page.key] != null) continue
            val artKey = page.item?.artKey ?: tmdbArtKey(page.title, page.isMovie)
            viewModel.artBackdropUrl(artKey)?.let { viewModel.putHeroBackdrop(page.key, it) }
        }
    }

    fun submitQuery(v: String) {
        query = v
        if (kind == MediaKind.Movies) viewModel.setSearchQuery(v) else viewModel.setSeriesSearchQuery(v)
    }

    val heroCard: @Composable (MediaHeroPage) -> Unit = { page ->
        val videoId = page.key.removePrefix("cw:")
        val play: () -> Unit = {
            if (kind == MediaKind.Movies) { viewModel.noteMovieTitle(videoId, page.title); onPlayMovie(videoId) }
            else onEpisodeResume(videoId)
        }
        // tvOS keeps the WatchProgress row here: no watchVm.delete.
        val playFromStart: () -> Unit = {
            if (kind == MediaKind.Movies) { viewModel.noteMovieTitle(videoId, page.title); onPlayMovieFromStart(videoId) }
            else onEpisodeResumeFromStart(videoId)
        }
        MediaHeroCard(
            page = heroMetaFor(backdrops[page.key]?.let { page.copy(artUrl = it) } ?: page),
            onPrimary = play,
            onPlayFromStart = playFromStart,
            onDetails = { page.item?.movieUuid?.let { u -> viewModel.noteMovieTitle(u, page.title); onMovieClick(u) } ?: page.item?.seriesId?.let(onSeriesClick) },
            onRemove = { watchVm.delete(videoId) },
            isOnWatchlist = page.item?.key in watchlistKeys,
            onToggleWatchlist = page.item?.let { item -> { watchlistVm.toggle(item) } },
            isHidden = page.item?.key in hiddenTitles,
            onToggleHidden = page.item?.let { item -> { viewModel.toggleHidden(item.key) } },
        )
    }
    val wlCard: @Composable (MediaHeroPage) -> Unit = { page ->
        val item = page.item
        MediaHeroCard(
            page = heroMetaFor(backdrops[page.key]?.let { page.copy(artUrl = it) } ?: page),
            onPrimary = {
                item?.movieUuid?.let { u -> viewModel.noteMovieTitle(u, page.title); onPlayMovie(u) } ?: item?.seriesId?.let(onSeriesClick)
            },
            onPlayFromStart = {},
            onDetails = { item?.movieUuid?.let { u -> viewModel.noteMovieTitle(u, page.title); onMovieClick(u) } ?: item?.seriesId?.let(onSeriesClick) },
            onRemove = { item?.let { watchlistVm.remove(it.key) } },
            removeLabel = "Remove from Watchlist",
            isHidden = item?.key in hiddenTitles,
            onToggleHidden = item?.let { m -> { viewModel.toggleHidden(m.key) } },
        )
    }
    val searchExtras = buildList {
        if (personMatchName != null) add(PageRow("person") {
            Text(
                "Includes titles with $personMatchName",
                style = MaterialTheme.typography.labelMedium.subtext(),
                color = MaterialTheme.colorScheme.tertiary,
                maxLines = 1, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.fillMaxWidth(),
            )
        })
        if (showProviderPills) add(PageRow("providers") {
            EdgeToEdgePillRow {
                item(key = "all") {
                    GenrePill("All Providers", selectedProviderId == null) { viewModel.selectProvider(null, kind == MediaKind.Movies) }
                }
                items(providerIds.size, key = { providerIds[it] }) { i ->
                    val pid = providerIds[i]
                    GenrePill(state.providerNames[pid] ?: "Provider $pid", selectedProviderId == pid) {
                        viewModel.selectProvider(if (selectedProviderId == pid) null else pid, kind == MediaKind.Movies)
                    }
                }
            }
        })
    }

    val isTv = rememberLiveTvFormFactor().isTv
    // TV hero "Play" for a SERIES: the library / watchlist hero used to fall
    // through to Details because a series carries no movieUuid. Resolve the
    // same target episode the series detail page does (Apple tvSeriesTarget,
    // VODDetailView.swift:731-751) and play it, labelled "Play S1 E1" /
    // "Resume S2 E3". Only the hero's own series is prefetched.
    val heroSeriesId = if (kind == MediaKind.TVShows && isTv) {
        (heroPages.firstOrNull()?.item ?: library.firstOrNull())?.seriesId
    } else null
    LaunchedEffect(heroSeriesId) {
        heroSeriesId?.let {
            // Launch job: waits out a PIN pad / picker and its resume stage
            // (Streamer 2026-10-27: this fetched episodes under the pad).
            com.aeriotv.android.core.app.LaunchWorkHold.awaitVod("hero series episodes")
            viewModel.loadEpisodes(it)
        }
    }
    val heroSeriesProgress by remember(heroSeriesId) {
        heroSeriesId?.let { watchVm.observeSeriesEpisodes(it.toString()) }
            ?: kotlinx.coroutines.flow.flowOf(emptyList())
    }.collectAsStateWithLifecycle(initialValue = emptyList())
    val heroSeriesEpisodes = heroSeriesId?.let { state.episodesBySeries[it] }.orEmpty()
    val heroSeriesTarget = remember(heroSeriesEpisodes, heroSeriesProgress) {
        com.aeriotv.android.feature.ondemand.seriesTarget(heroSeriesEpisodes, heroSeriesProgress)
    }
    if (isTv) {
        com.aeriotv.android.feature.movies.tv.TvMediaTab(
            kind = kind, gridState = gridState, heroPages = heroPages, progressKeys = progressKeys, watchlistPages = watchlistPages,
            backdrops = backdrops, library = library, gridItems = gridItems, available = available,
            railIndexOf = libraryBuilt.indexOfLetter,
            // Search hits are a plain list; only the catalog window needs the
            // indexed key lookup for the return-from-detail restore.
            gridIndexOfKey = if (isSearching) null else libraryBuilt.indexOfKey,
            posterUrlFor = posterUrlFor,
            metaFor = metaFor,
            heroMetaFor = heroMetaFor,
            isSearching = isSearching, searchActive = searchActive, query = query,
            onQueryChange = { submitQuery(it) },
            onSearchToggle = { searchActive = !searchActive; if (!searchActive) submitQuery("") },
            onClearSearch = { submitQuery("") },
            personMatchName = personMatchName, showProviderPills = showProviderPills, providerIds = providerIds,
            providerNames = state.providerNames, selectedProviderId = selectedProviderId,
            onSelectProvider = { viewModel.selectProvider(it, kind == MediaKind.Movies) },
            genrePills = genrePills, selectedGenre = selectedGenre, onGenre = { viewModel.setSelectedGenre(kind == MediaKind.Movies, it) },
            sortOrder = sortOrder,
            onSort = { if (kind == MediaKind.Movies) settingsVm.setMoviesSortOrder(it.wire) else settingsVm.setSeriesSortOrder(it.wire) },
            onFilter = { showManageGroups = true }, filterActive = hiddenGroups.isNotEmpty(),
            filterOpen = showManageGroups,
            watchlistKeys = watchlistKeys, onToggleWatchlist = { watchlistVm.toggle(it) }, onRemoveWatchlist = { watchlistVm.remove(it) },
            hiddenKeys = hiddenTitles, onToggleHidden = { viewModel.toggleHidden(it.key) },
            onRemoveProgress = { watchVm.delete(it) },
            onPlay = { videoId, title ->
                if (kind == MediaKind.Movies) { viewModel.noteMovieTitle(videoId, title); onPlayMovie(videoId) } else onEpisodeResume(videoId)
            },
            onPlayFromStart = { videoId, title ->
                if (kind == MediaKind.Movies) { viewModel.noteMovieTitle(videoId, title); onPlayMovieFromStart(videoId) } else onEpisodeResumeFromStart(videoId)
            },
            onOpen = { item -> item.movieUuid?.let { u -> viewModel.noteMovieTitle(u, item.title); onMovieClick(u) } ?: item.seriesId?.let(onSeriesClick) },
            seriesPlayLabel = { item ->
                if (item.seriesId != null && item.seriesId == heroSeriesId) heroSeriesTarget?.label else null
            },
            onPlaySeries = { item ->
                val target = heroSeriesTarget?.takeIf { item.seriesId == heroSeriesId }
                val sid = item.seriesId
                if (target != null) onEpisodeResume(target.episode.uuid) else if (sid != null) onSeriesClick(sid)
            },
            isLoading = isLoading, libraryPending = libraryPending,
            isSearchBusy = state.isSearching || state.isSearchingSeries,
        )
        if (showManageGroups && groupNames.isNotEmpty()) {
            // Native tvOS Filter page on TV (the phone branch below keeps the
            // bottom sheet).
            com.aeriotv.android.ui.tv.TvFilterPage(
                groups = filterGroups,
                hiddenGroups = filterHidden,
                onChange = { next ->
                    onFilterChange(next)
                    // tvOS drops a genre selection once its group is hidden.
                    selectedGenre?.let { g -> if (g in next) viewModel.setSelectedGenre(kind == MediaKind.Movies, null) }
                },
                onDismiss = { showManageGroups = false },
            )
        }
        return
    }

    MediaPageScaffold(
        gridState = gridState,
        compact = compact,
        decks = listOf(
            PageDeck("Continue Watching", heroPages, { it.key }, heroCard),
            PageDeck("Watchlist", watchlistPages, { it.key }, wlCard),
        ),
        headerTitle = if (isSearching) "Results" else kind.libraryTitle,
        headerCount = gridItems.size,
        sortMenu = {
            DropdownMenu(expanded = showSort, onDismissRequest = { showSort = false }) {
                MediaSortOrder.entries.forEach { order ->
                    DropdownMenuItem(
                        text = { Text(order.label) },
                        trailingIcon = { if (order == sortOrder) Icon(Icons.Filled.Check, contentDescription = null) },
                        onClick = {
                            showSort = false
                            if (kind == MediaKind.Movies) settingsVm.setMoviesSortOrder(order.wire)
                            else settingsVm.setSeriesSortOrder(order.wire)
                        },
                    )
                }
            }
        },
        onSort = { showSort = true },
        onFilter = { showManageGroups = true },
        searchEnabled = true,
        searchActive = searchActive,
        query = query,
        onQueryChange = { submitQuery(it) },
        onSearchToggle = { searchActive = !searchActive; if (!searchActive) submitQuery("") },
        searchPlaceholder = if (kind == MediaKind.Movies) "Search movies" else "Search TV shows",
        isSearching = isSearching,
        searchExtras = searchExtras,
        pills = genrePills,
        selectedPill = selectedGenre,
        onPill = { viewModel.setSelectedGenre(kind == MediaKind.Movies, it) },
        gridItems = gridItems,
        gridKey = { it.key },
        cell = { item ->
            val open = { item.movieUuid?.let(onMovieClick) ?: item.seriesId?.let(onSeriesClick); Unit }
            MediaPosterCard(
                item = metaFor(item),
                posterUrl = posterUrlFor(item),
                onClick = open,
                menu = { close ->
                    DropdownMenuItem(text = { Text("Details") }, onClick = { close(); open() })
                    DropdownMenuItem(
                        text = { Text(if (item.key in watchlistKeys) "Remove from Watchlist" else "Add to Watchlist") },
                        onClick = { close(); watchlistVm.toggle(item) },
                    )
                    DropdownMenuItem(
                        text = { Text(if (item.key in hiddenTitles) "Unhide" else "Hide") },
                        onClick = { close(); viewModel.toggleHidden(item.key) },
                    )
                },
            )
        },
        emptyContent = {
            if (isLoading || (!isSearching && libraryPending) || (isSearching && (state.isSearching || state.isSearchingSeries))) CircularProgressIndicator()
            else Text(if (isSearching) "No results" else kind.emptyTitle, color = MaterialTheme.colorScheme.onSurfaceVariant)
        },
        railLetters = available,
        // The library is a window over the catalog (GH #109): the rail index
        // comes from its bucket array, never from walking the rows.
        railIndexOf = libraryBuilt.indexOfLetter,
        isRefreshing = isLoading && gridItems.isNotEmpty(),
        onRefresh = { if (kind == MediaKind.Movies) viewModel.refresh() else viewModel.refreshSeries() },
        // TMDB's terms ask for the logo and wording wherever their data and
        // images are shown; the posters in this grid are TMDB art.
        footer = { com.aeriotv.android.ui.TmdbAttribution(long = true, isTv = false) },
    )

    if (showManageGroups && groupNames.isNotEmpty()) {
        ManageGroupsSheet(
            allGroups = filterGroups,
            hiddenGroups = filterHidden,
            onSave = onFilterChange,
            onDismiss = { showManageGroups = false },
        )
    }
}

@Composable
internal fun EdgeToEdgePillRow(content: androidx.compose.foundation.lazy.LazyListScope.() -> Unit) {
    val compact = rememberLiveTvFormFactor().widthClass == WindowWidthSizeClass.Compact
    // The grid pads 18 dp each side; widen over both so the pills reach the
    // screen edges, and the row's own 16 dp lead keeps the first pill at 16.
    Box(modifier = Modifier.layout { measurable, constraints ->
        val extra = 18.dp.roundToPx() + 18.dp.roundToPx()
        val placeable = measurable.measure(constraints.copy(maxWidth = constraints.maxWidth + extra, minWidth = 0))
        layout(constraints.maxWidth, placeable.height) { placeable.placeRelative(-18.dp.roundToPx(), 0) }
    }) {
        LazyRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp),
            content = content,
        )
    }
}

@Composable
internal fun GenrePill(label: String, selected: Boolean, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .clip(CircleShape)
            .background(if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surface)
            .clickable(onClick = onClick)
            .padding(horizontal = 18.dp, vertical = 7.dp),
    ) {
        // iPhone pill: 15pt medium, 33pt tall. Roboto's default line box is
        // taller than SF's, so the line height is pinned (Logan 2026-09-09).
        Text(
            label, fontSize = 15.sp, lineHeight = 19.sp, fontWeight = FontWeight.Medium, maxLines = 1,
            color = if (selected) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/** 2:3 poster, 8 dp corners, rating badge bottom-end, two-line title, year line. Long press opens [menu]. */
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
fun MediaPosterCard(
    item: MediaItem,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    /** Resolved art: the cached TMDB poster when there is one, the provider's
     *  otherwise. Passed in as a plain String so the card keeps recomposing on
     *  its own inputs only. */
    posterUrl: String? = item.posterUrl,
    menu: (@Composable (close: () -> Unit) -> Unit)? = null,
) {
    var menuOpen by remember { mutableStateOf(false) }
    Column(
        modifier = modifier.combinedClickable(onClick = onClick, onLongClick = { if (menu != null) menuOpen = true }),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(2f / 3f)
                .clip(RoundedCornerShape(8.dp))
                .background(MaterialTheme.colorScheme.surface),
        ) {
            // Anchored inside the poster Box: as a direct Column child the
            // zero-size popup anchor still collected a spacedBy gap and nudged
            // the card down while the menu was open.
            if (menu != null) {
                DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) { menu { menuOpen = false } }
            }
            // A small spinner where the poster will be while the art is
            // missing or still loading; the title is under the box (Logan
            // 2026-09-09, both platforms).
            var artLoaded by remember(posterUrl) { mutableStateOf(false) }
            if (!artLoaded) {
                CircularProgressIndicator(
                    modifier = Modifier.align(Alignment.Center).size(22.dp),
                    strokeWidth = 2.dp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f),
                )
            }
            if (!posterUrl.isNullOrBlank()) {
                AsyncImage(
                    model = posterUrl,
                    contentDescription = item.title,
                    contentScale = ContentScale.Crop,
                    onSuccess = { artLoaded = true },
                    modifier = Modifier.fillMaxSize(),
                )
            }
            // One decimal like iOS ("5.851" -> "5.9"); blank when not a number.
            val rating = formatRating(item.rating)
            if (rating.isNotEmpty()) {
                Text(
                    rating, fontSize = 9.sp, fontWeight = FontWeight.Bold, color = Color.White,
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(4.dp)
                        .clip(RoundedCornerShape(4.dp))
                        .background(Color.Black.copy(alpha = 0.7f))
                        .padding(horizontal = 5.dp, vertical = 3.dp),
                )
            }
        }
        // Centered under the poster (Logan 2026-09-10, all platforms).
        Text(
            item.title, fontSize = 11.sp, color = MaterialTheme.colorScheme.onBackground,
            maxLines = 2, overflow = TextOverflow.Ellipsis, lineHeight = 14.sp,
            textAlign = androidx.compose.ui.text.style.TextAlign.Center,
            // Two 14sp lines (+2dp): sp-derived so the grid stays aligned at every Text Size.
            modifier = Modifier.fillMaxWidth().height(with(androidx.compose.ui.platform.LocalDensity.current) { 28.sp.toDp() } + 2.dp),
        )
        Text(
            item.year?.toString() ?: " ", fontSize = 10.sp.subtext(),
            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
            textAlign = androidx.compose.ui.text.style.TextAlign.Center,
            modifier = Modifier.fillMaxWidth().padding(bottom = 4.dp),
        )
    }
}
