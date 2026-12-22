package com.aeriotv.android.feature.movies

import com.aeriotv.android.core.media.state.ListedHere
import com.aeriotv.android.feature.mediaserver.RequestNote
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
import com.aeriotv.android.core.preferences.WatchlistStore
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import kotlinx.coroutines.flow.first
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
import kotlinx.coroutines.async
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Movies / TV Shows tab, phone and tablet (media-center redesign, Apple
 * parity with MoviesView on iPhone). Top to bottom: 22 dp room, library
 * header (title + count, search / sort / filter circles), genre pills, the
 * poster grid (3 columns on compact width, adaptive wider), and an alphabet
 * rail on the right once the header has scrolled off. Pull to refresh sweeps
 * the provider. The hero deck lands above the header in a later pass.
 */
private const val RECOMMEND_OTHERS = 20
private const val COLLECTION_OTHERS = 40
private const val BRAND_TYPING_PAUSE_MS = 600L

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
    val localWatchlist by watchlistVm.entries.collectAsStateWithLifecycle(initialValue = emptyList())
    // Titles on the Plex watchlist that the library holds (playlist, server or both) join the
    // same row, once each. Matched by TMDB id only, so a look-alike name never lands there.
    val plexWatch by watchlistVm.plexItems.collectAsStateWithLifecycle()
    var plexResolved by remember { mutableStateOf<List<Pair<WatchlistStore.Entry, String>>>(emptyList()) }
    // Read again when another profile or media server account takes over: their lists are not these.
    val serverOwner by com.aeriotv.android.core.media.MediaScope.owner
        .collectAsStateWithLifecycle(com.aeriotv.android.core.media.MediaScope.ownerNow())
    LaunchedEffect(serverOwner) { watchlistVm.refreshPlex() }
    LaunchedEffect(plexWatch, state.catalogMovies.size, state.catalogSeries.size) {
        plexResolved = if (plexWatch.isEmpty()) emptyList() else listOf(true, false).flatMap { isMovie ->
            val wanted = plexWatch.filter { it.isMovie == isMovie && it.tmdbId?.toIntOrNull() != null }
            val copies = viewModel.playlistCopies(isMovie, wanted.associate { it.tmdbId!!.toInt() to it.title })
            wanted.mapNotNull { w ->
                val copy = copies[w.tmdbId!!.toInt()]?.takeIf { it.byId } ?: return@mapNotNull null
                val i = copy.item
                WatchlistStore.Entry(
                    key = i.key, title = i.title, posterUrl = i.posterUrl, year = i.year, rating = i.rating,
                    isMovie = isMovie, addedAt = 0L,
                ) to w.discoverKey
            }
        }
        watchlistVm.setPlexResolved(plexResolved.associate { it.first.key to it.second })
    }
    val watchlistEntries = remember(localWatchlist, plexResolved) {
        val have = localWatchlist.map { it.key }.toSet()
        localWatchlist + plexResolved.map { it.first }.filter { it.key !in have }
    }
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
    // Movies the media server has partly watched join the row. Empty when none is connected.
    val plexContinue = androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel<com.aeriotv.android.feature.mediaserver.ServerContinueViewModel>()
    val plexStarted by plexContinue.movies.collectAsStateWithLifecycle()
    val plexEpisodes by plexContinue.episodes.collectAsStateWithLifecycle()
    if (kind == MediaKind.TVShows) {
        // Each time the tab is shown, not only the first: a visited tab stays composed while hidden.
        val shown = com.aeriotv.android.feature.main.LocalTabIsActive.current
        LaunchedEffect(shown, serverOwner) { if (shown) plexContinue.showsTabShown() }
    }
    val heroPages: List<MediaHeroPage> = remember(recentProgress, plexStarted, plexEpisodes, state.catalogMovies, state.catalogSeries, state.resolvedMovies, state.resolvedSeries, kind, hiddenTitles) {
        val rows = com.aeriotv.android.feature.watchprogress.continueWatching(recentProgress)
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
                    tmdbId = m?.tmdbId, isMovie = true, plot = m?.plot, watchedAtMs = r.updatedAt,
                )
            }.filter { it.item?.key !in hiddenTitles }.let { local ->
                val listed = local.mapNotNull { p -> p.item?.movieUuid?.let { it to ListedHere(p.watchedAtMs) } }.toMap()
                val fromServer = com.aeriotv.android.core.media.state.ServerContinue.choose(plexStarted, listed).mapNotNull { p ->
                    val m = if (p.onlyOnServer) null else viewModel.movieByUuid(p.movieId)
                    val id = if (p.onlyOnServer || m != null) p.movieId else com.aeriotv.android.core.media.ServerKeys.movieId(p.row.ratingKey)
                    val poster = p.row.thumb?.let { com.aeriotv.android.core.media.ServerKeys.poster(com.aeriotv.android.core.media.server.ServerRef.tagOf(p.row.ratingKey), it) }
                    MediaHeroPage(
                        key = "cw:$id", title = m?.let { displayTitle(it.displayName, it.year) } ?: displayTitle(p.row.title, null),
                        artUrl = m?.posterUrl ?: poster, year = m?.year ?: p.row.year, season = null, episode = null,
                        durationSecs = m?.durationSeconds ?: (p.row.durationMs / 1000L).toInt().takeIf { it > 0 },
                        genre = m?.genre, rating = m?.rating, positionMs = p.row.viewOffsetMs, durationMs = p.row.durationMs,
                        item = m?.toMediaItem() ?: MediaItem(key = "m:$id", title = p.row.title, year = p.row.year, rating = null,
                            posterUrl = poster, category = null, movieUuid = id),
                        tmdbId = m?.tmdbId ?: p.row.tmdbId, isMovie = true, plot = m?.plot,
                        watchedAtMs = p.row.lastViewedAt * 1000L,
                    )
                }.filter { it.item?.key !in hiddenTitles }
                (fromServer + local).distinctBy { it.item?.key ?: it.key }.sortedByDescending { it.watchedAtMs }.take(12)
            }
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
                        watchedAtMs = r.updatedAt,
                    )
                }.filter { it.item?.key !in hiddenTitles }.let { local ->
                    val listed = local.mapNotNull { p -> p.item?.seriesId?.let { it.toString() to ListedHere(p.watchedAtMs, p.season, p.episode) } }.toMap()
                    val fromServer = com.aeriotv.android.core.media.state.ServerContinue.chooseEpisodes(plexEpisodes, listed).mapNotNull { e ->
                        val series = e.linkedSeriesKey?.toIntOrNull()?.let { viewModel.seriesById(it) }
                        val sid = e.seriesId.toIntOrNull()
                        val poster = e.showThumb?.let { com.aeriotv.android.core.media.ServerKeys.poster(com.aeriotv.android.core.media.server.ServerRef.tagOf(e.episodeKey), it) }
                        MediaHeroPage(
                            key = "cw:" + com.aeriotv.android.core.media.ServerKeys.movieId(e.episodeKey),
                            title = series?.let { displayTitle(it.displayName, it.year) } ?: displayTitle(e.showTitle, null),
                            artUrl = series?.posterUrl ?: poster, year = series?.year, season = e.season, episode = e.episode,
                            durationSecs = (e.durationMs / 1000L).toInt().takeIf { it > 0 },
                            genre = series?.genre, rating = series?.rating, positionMs = e.viewOffsetMs, durationMs = e.durationMs,
                            item = series?.toMediaItem() ?: MediaItem(key = "s:$sid", title = e.showTitle, year = null, rating = null,
                                posterUrl = poster, category = null, seriesId = sid),
                            tmdbId = series?.tmdbId, isMovie = false, plot = series?.plot,
                            watchedAtMs = e.lastViewedAt * 1000L,
                        )
                    }.filter { it.item?.key !in hiddenTitles }
                    (fromServer + local).distinctBy { it.item?.key ?: it.key }.sortedByDescending { it.watchedAtMs }.take(12)
                }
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
    // rememberSaveable so a detail route pushed over this tab (which disposes
    // it) returns to the same search. Leaving the tab or entering the
    // fullscreen player still closes it via CloseSearchOnLeave, and the
    // scaffold only focuses the field when it is newly opened, so a restored
    // search does not re-summon the keyboard.
    var searchActive by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(false) }
    var query by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf("") }
    com.aeriotv.android.ui.search.CloseSearchOnLeave(searchActive, keepOnDispose = true) {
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
    val tmdbKeySet by androidx.compose.runtime.produceState(true) {
        viewModel.tmdbKeySet().collect { value = it }
    }

    // Holiday collections (Movies only): a filter across the whole library,
    // built in SQL off the main thread. The built list is kept with the
    // collection it was built for, so switching collections never shows the
    // previous one's titles, and a rebuild (sort change, sweep publish) keeps
    // the old list up until the new one lands.
    val collectionOptions = remember { SeasonalCollection.orderedFor() }
    // Held outside this composable: opening a title disposes the tab, and the pick has to be there on the way back.
    val memory = androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel<FilterMemory>(key = "filter-${kind.name}")
    var collection by memory::collection
    var collectionBuilt by memory.collectionBuilt
    // TMDB keyword ids for the collection, fetched once per collection (its
    // own effect, so a sweep publish never cancels the network walk). Empty
    // without a TMDB key or when TMDB is unreachable: the build then falls
    // back to title and group keywords.
    var collectionIds by memory.collectionIds
    var collectionTagged by memory.collectionTagged
    LaunchedEffect(collection, kind) {
        val c = collection
        if (collectionIds?.first != c) collectionIds = null
        if (c == null || kind != MediaKind.Movies) return@LaunchedEffect
        collectionIds = c to viewModel.collectionTmdbIds(c)
    }
    // The catalog count and the request server's tagged titles change while the sweep runs. With
    // TMDB ids a build reads the whole movie table, which takes longer on a TV than the sweep takes
    // to publish again, so restarting on every change meant no build ever finished and the
    // collection spun forever. A build now runs to the end, and the next one starts only if the
    // count or the tagged titles moved meanwhile.
    val latestCount by rememberUpdatedState(state.totalCount)
    val latestTagged by rememberUpdatedState(collectionTagged)
    LaunchedEffect(collection, collectionIds, sortOrder, hiddenGroups, hiddenTitles) {
        val c = collection
        if (c == null || kind != MediaKind.Movies) { collectionBuilt = null; return@LaunchedEffect }
        val ids = collectionIds?.takeIf { it.first == c }?.second ?: return@LaunchedEffect
        val inputs = androidx.compose.runtime.snapshotFlow {
            latestCount to latestTagged?.takeIf { it.first == c }?.second.orEmpty()
        }
        var built: Pair<Int, Set<String>>? = null
        while (true) {
            val now = inputs.first { it != built }
            // With TMDB tags the group-word pass is skipped: on a 133,000 movie library it read
            // every row for 28 s, found nothing, and held the database while posters waited.
            collectionBuilt = c to viewModel.buildCollection(c, sortOrder, hiddenGroups, ids + now.second, words = ids.isEmpty())
            built = now
        }
    }
    // Build the holiday in season in the background while nothing is picked, so its pill or tile
    // opens at once: a cold build takes about 6 s on a TV with 130,000 movies, and the result is
    // kept (memory and disk) until the catalog changes. Any screen may be showing, but never
    // alongside playback: it waits while a player exists and stops within half a second when one
    // starts, then tries again once playback ends.
    LaunchedEffect(kind, collection == null, sortOrder, hiddenGroups, hiddenTitles, state.totalCount > 0) {
        if (kind != MediaKind.Movies || collection != null || state.totalCount == 0) return@LaunchedEffect
        val month = java.util.Calendar.getInstance().get(java.util.Calendar.MONTH) + 1
        val season = SeasonalCollection.orderedFor(month).firstOrNull { month in it.months } ?: return@LaunchedEffect
        val playing = { com.aeriotv.android.core.playback.PlaybackActivityTracker.isPlaybackActive }
        kotlinx.coroutines.delay(5_000)
        while (true) {
            while (playing()) kotlinx.coroutines.delay(2_000)
            val done = kotlinx.coroutines.coroutineScope {
                val build = async {
                    val ids = viewModel.collectionTmdbIds(season)
                    // Without TMDB ids (no key, or TMDB unreachable) the build is a word scan of the
                    // whole catalog, minutes on a TV, and it is not kept: only a pick runs that.
                    if (ids.isEmpty()) {
                        android.util.Log.d("MediaTabContent", "warm-up of ${season.id} skipped: no TMDB ids")
                    } else {
                        viewModel.buildCollection(season, sortOrder, hiddenGroups, ids, words = false)
                    }
                }
                val watch = launch {
                    while (true) { kotlinx.coroutines.delay(500); if (playing()) build.cancel() }
                }
                try {
                    build.await(); true
                } catch (e: kotlinx.coroutines.CancellationException) {
                    if (!kotlinx.coroutines.currentCoroutineContext().isActive) throw e
                    android.util.Log.d("MediaTabContent", "warm-up of ${season.id} paused: playback started")
                    false
                } finally {
                    watch.cancel()
                }
            }
            if (done) break
        }
        android.util.Log.d("MediaTabContent", "warmed ${season.id}")
    }
    val activeCollection = collection?.takeIf { kind == MediaKind.Movies && !isSearching }
    // A studio (movies) or network (shows) filter, from the request server.
    var brand by memory::brand
    val activeBrand = brand?.takeIf { !isSearching }
    val filtered = activeCollection != null || activeBrand != null
    val filterLabel = activeCollection?.label ?: activeBrand?.label
    // The holiday's titles the playlist does not have, from the request server, mixed into the library's order.
    val suggestions = androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel<com.aeriotv.android.feature.mediaserver.SuggestionsViewModel>()
    var collectionOthers by memory.collectionOthers
    LaunchedEffect(collection) {
        val c = collection
        if (collectionOthers?.first != c) collectionOthers = null
        if (c == null || kind != MediaKind.Movies) return@LaunchedEffect
        val lists = suggestions.tagged(c.tmdbKeywords)
        val copies = viewModel.playlistCopies(true, lists.flatten().associate { it.tmdbId to it.title })
        // Copies known by id join the library's part of the collection; ones known only by name
        // are added here, and the rest can be requested.
        val others = com.aeriotv.android.feature.mediaserver.Suggestions.rank(lists, copies.keys, COLLECTION_OTHERS)
        val byName = copies.values.filterNot { it.byId }.map { it.item }.distinctBy { it.key }
        collectionTagged = c to copies.filterValues { it.byId }.keys.map { it.toString() }.toSet()
        collectionOthers = c to byName + com.aeriotv.android.feature.mediaserver.RequestableResults.cards(others)
    }
    val sortedOthers = remember(collectionOthers, sortOrder) {
        collectionOthers?.let { it.first to it.second.sortedBy(sortOrder) }
    }
    val collectionMine = activeCollection?.let { c -> collectionBuilt?.takeIf { it.first == c }?.second?.items }
    val collectionExtras = activeCollection?.let { c -> sortedOthers?.takeIf { it.first == c }?.second }.orEmpty()
    // The merge reads the windowed list, and each read can be a database query: off the main
    // thread. The collection shows without the request server's titles until it lands.
    val mergedFor = remember { arrayOfNulls<Any>(1) }
    val collectionItems: List<MediaItem>? by androidx.compose.runtime.produceState(collectionMine, collectionMine, collectionExtras, sortOrder) {
        val mine = collectionMine
        if (mine == null || collectionExtras.isEmpty()) {
            value = mine
            mergedFor[0] = mine
            return@produceState
        }
        if (mergedFor[0] !== mine) value = mine
        value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            com.aeriotv.android.feature.mediaserver.Suggestions.merged(mine, collectionExtras, sortOrder.comparator)
        }
        mergedFor[0] = mine
    }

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
        if (libraryBuilt.items.isEmpty() || !gridState.isScrollInProgress) libraryBuilt = builtLibrary
    }
    val library: List<MediaItem> = libraryBuilt.items
    // Search hits (iOS searchHits / filteredMovies): the server results plus
    // the TMDB person's titles found in the library, deduped by key and
    // sorted by the tab's sort order. A provider pick re-runs the server
    // search with the account filter; person hits carry no provider, so only
    // the server's answer counts then.
    val personMatchName = if (kind == MediaKind.Movies) state.personMatchName else state.seriesPersonMatchName
    val selectedProviderId = if (kind == MediaKind.Movies) state.selectedProviderId else state.seriesSelectedProviderId
    // Titles only the media server has; empty when none is connected.
    val mediaRevision by viewModel.mediaRevision.collectAsStateWithLifecycle()
    val serverOnly by androidx.compose.runtime.produceState(emptyList<MediaItem>(), query, kind, selectedProviderId, mediaRevision,
        state.searchResults, state.seriesSearchResults) {
        value = if (query.isBlank() || selectedProviderId != null) emptyList()
        else {
            // Typing restarts this; only a pause in typing reaches the database.
            kotlinx.coroutines.delay(SERVER_SEARCH_PAUSE_MS)
            viewModel.searchMediaServer(kind == MediaKind.Movies, query)
        }
    }
    com.aeriotv.android.feature.mediaserver.KeepMatchesCurrent(viewModel::mediaServerTabShown)
    val results: List<MediaItem> = remember(
        state.searchResults, state.seriesSearchResults, state.personMatches, state.seriesPersonMatches,
        selectedProviderId, kind, sortOrder, serverOnly,
    ) {
        val server = if (kind == MediaKind.Movies) state.searchResults.map { it.toMediaItem() } else state.seriesSearchResults.map { it.toMediaItem() }
        val people = when {
            selectedProviderId != null -> emptyList()
            kind == MediaKind.Movies -> state.personMatches.map { it.toMediaItem() }
            else -> state.seriesPersonMatches.map { it.toMediaItem() }
        }
        val seen = HashSet<String>()
        (server + people + serverOnly).filter { seen.add(it.key) }.sortedBy(sortOrder)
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
    // Titles the request server offers sit after the playable results, unless a provider or
    // category filter is on (they belong to neither). Hidden groups do not remove them.
    val requestable = com.aeriotv.android.feature.mediaserver.rememberRequestableResults(kind == MediaKind.Movies, query)
    val requestCards = remember(visibleResults, requestable, selectedProviderId, selectedGenre) {
        if (selectedProviderId != null || selectedGenre != null) emptyList()
        else com.aeriotv.android.feature.mediaserver.RequestableResults.extras(visibleResults, requestable)
    }
    // A studio's or network's titles: the playlist's copies and the ones to request.
    // Null when the request server did not answer.
    suspend fun titlesOf(picked: com.aeriotv.android.core.media.seerr.Brand): Pair<List<MediaItem>, List<MediaItem>>? {
        val isMovie = kind == MediaKind.Movies
        val titles = suggestions.branded(picked) ?: return null
        val copies = viewModel.playlistCopies(isMovie, titles.associate { it.tmdbId to it.title })
        val mine = titles.mapNotNull { copies[it.tmdbId]?.item }.distinctBy { it.key }.filterNot { it.key in hiddenTitles }
        val others = com.aeriotv.android.feature.mediaserver.RequestableResults.cards(titles.filterNot { it.tmdbId in copies })
        return mine to others
    }
    var brandBuilt by memory.brandBuilt
    LaunchedEffect(brand, hiddenTitles) {
        val picked = brand
        val titles = picked?.let { titlesOf(it) }
        // No answer keeps the titles already shown for it.
        if (picked == null) brandBuilt = null
        else if (titles != null || brandBuilt?.first != picked) brandBuilt = picked to (titles ?: Pair(emptyList(), emptyList()))
    }
    val brandItems: List<MediaItem>? = activeBrand?.let { picked ->
        brandBuilt?.takeIf { it.first == picked }?.second?.let { (mine, others) ->
            // One list in the chosen order: a title to request sits among the playlist's.
            remember(mine, others, sortOrder) { (mine + others).sortedBy(sortOrder) }
        }
    }
    // A search naming a studio or network brings in its titles too.
    var named by memory.named
    val namedCards = named?.takeIf { it.first == query }?.second.orEmpty()
    LaunchedEffect(query, kind) {
        if (query.isBlank()) return@LaunchedEffect
        kotlinx.coroutines.delay(BRAND_TYPING_PAUSE_MS)
        val match = suggestions.brandNamed(query, kind == MediaKind.Movies) ?: return@LaunchedEffect
        val (mine, others) = titlesOf(match) ?: return@LaunchedEffect
        named = query to mine + others
    }
    val searchItems = remember(visibleResults, requestCards, namedCards, selectedProviderId, selectedGenre, sortOrder) {
        val named = if (selectedProviderId != null || selectedGenre != null) emptyList() else namedCards
        // One list in the chosen order, whether a title is already here or has to be requested.
        if (requestCards.isEmpty() && named.isEmpty()) visibleResults
        else (visibleResults + requestCards + named).distinctBy { it.key }.sortedBy(sortOrder)
    }
    val shownItems = when {
        isSearching -> searchItems
        activeCollection != null -> collectionItems ?: emptyList()
        activeBrand != null -> brandItems ?: emptyList()
        else -> library
    }
    val gridItems = com.aeriotv.android.feature.mediaserver.rememberLibraryBadged(shownItems, show = true)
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
        // Searching leaves any holiday collection.
        if (v.isNotBlank()) { collection = null; brand = null }
        if (kind == MediaKind.Movies) viewModel.setSearchQuery(v) else viewModel.setSeriesSearchQuery(v)
    }

    // The X (or closing search) clears everything that narrows the grid: the text, and a picked
    // collection, studio or network, which share the search bar's place on screen.
    fun clearSearch() {
        collection = null
        brand = null
        submitQuery("")
    }

    // Re-sync a restored query (back from a detail route) with the view model.
    LaunchedEffect(Unit) { if (query.isNotBlank()) submitQuery(query) }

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
            onRemove = { watchVm.delete(videoId); plexContinue.hide(videoId) },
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
    val openServerScreen = com.aeriotv.android.feature.mediaserver.LocalOpenServerRoute.current
    val isRequestCard = com.aeriotv.android.feature.mediaserver.RequestableResults::isRequestKey
    val cardPosterUrlFor: (MediaItem) -> String? = { if (isRequestCard(it.key)) it.posterUrl else posterUrlFor(it) }
    val cardMetaFor: (MediaItem) -> MediaItem = { if (isRequestCard(it.key)) it else metaFor(it) }
    val discover = com.aeriotv.android.feature.mediaserver.rememberPlaylistMarked(
        com.aeriotv.android.feature.mediaserver.rememberDiscoverRows(kind == MediaKind.Movies, isSearching, query),
    )
    // Sub-tabs exist only with a media or request server. A search or a picked collection is the
    // library's business, so either one shows that view.
    val subTabsEnabled by androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel<MediaSubTabViewModel>()
        .enabled.collectAsStateWithLifecycle()
    var chosenSubTab by androidx.compose.runtime.saveable.rememberSaveable(kind.name) { mutableStateOf(MediaSubTab.FOR_YOU) }
    val subTab = if (!subTabsEnabled) null
        else if (isSearching || searchActive || filtered) MediaSubTab.LIBRARY
        else chosenSubTab
    val selectSubTab: (MediaSubTab) -> Unit = { next ->
        chosenSubTab = next
        // Leaving Library drops what narrowed it, or the view would stay on Library.
        if (next != MediaSubTab.LIBRARY) {
            collection = null
            brand = null
            if (searchActive) searchActive = false
            submitQuery("")
        }
    }
    // Leaving the tab from the top bar resets the view, so the next visit lands on For You.
    // Moving around inside the tab (views, detail pages, the player) keeps it: those leave
    // LocalTabIsActive true. Reset on the way out so the return shows no frame of the old view.
    LaunchedEffect(tabIsActive) {
        if (!tabIsActive) selectSubTab(MediaSubTab.FOR_YOU)
    }
    val forYou = com.aeriotv.android.feature.mediaserver.rememberPlaylistMarked(
        com.aeriotv.android.feature.mediaserver.rememberForYouRows(kind == MediaKind.Movies, subTab == MediaSubTab.FOR_YOU),
    )
    val newArrivals = com.aeriotv.android.feature.mediaserver.rememberLibraryBadged(
        com.aeriotv.android.feature.mediaserver.rememberNewArrivals(kind == MediaKind.Movies, subTab == MediaSubTab.FOR_YOU),
        show = true,
    )
        .filterNot { it.key in hiddenTitles }
    // What has arrived comes early; what is still waiting goes to the bottom.
    val (waiting, ready) = discover.partition { it.title == "My Requests" }

    // Recommended for You (Movies and TV Shows). Seeds: what was watched
    // (TMDB path) and the watchlist (no-TMDB path); everything watched, in
    // progress, on the watchlist or hidden is excluded. Recomputed when the
    // seeds change or the library first has titles, only while this tab is
    // on screen (MainScaffold keeps hidden tabs composed).
    val historyFlow = remember(watchVm) { watchVm.observeRecent(400) }
    val history by historyFlow.collectAsStateWithLifecycle(initialValue = emptyList())
    val watchedKeys: List<String> = remember(history, kind) {
        history.mapNotNull { r ->
            when {
                kind == MediaKind.Movies && r.vodType == "movie" -> "m:" + r.videoId
                kind == MediaKind.TVShows && r.vodType == "episode" && r.seriesId != null -> "s:" + r.seriesId
                else -> null
            }
        }.distinct()
    }
    val watchlistSeedKeys: List<String> = remember(watchlistEntries, kind) {
        watchlistEntries.filter { it.isMovie == (kind == MediaKind.Movies) }.map { it.key }
    }
    var recommended by remember { mutableStateOf<List<MediaItem>>(emptyList()) }
    val libraryReady = library.isNotEmpty()
    LaunchedEffect(tabIsActive, kind, watchedKeys, watchlistSeedKeys, libraryReady, hiddenTitles) {
        if (!tabIsActive || !libraryReady) return@LaunchedEffect
        if (watchedKeys.isEmpty() && watchlistSeedKeys.isEmpty()) { recommended = emptyList(); return@LaunchedEffect }
        recommended = viewModel.recommendedFor(kind == MediaKind.Movies, watchedKeys, watchlistSeedKeys, hiddenTitles)
    }
    var recommendedOthers by remember { mutableStateOf<List<MediaItem>>(emptyList()) }
    LaunchedEffect(tabIsActive, kind, watchedKeys, watchlistSeedKeys, libraryReady, subTabsEnabled, hiddenTitles) {
        if (!tabIsActive || !subTabsEnabled) return@LaunchedEffect
        val isMovie = kind == MediaKind.Movies
        val seeds = viewModel.seedTmdbIds(isMovie, watchedKeys.ifEmpty { watchlistSeedKeys })
        val lists = suggestions.recommendations(seeds, isMovie)
        val copies = viewModel.playlistCopies(isMovie, lists.flatten().associate { it.tmdbId to it.title })
        val ranked = com.aeriotv.android.feature.mediaserver.Suggestions.rank(lists, emptySet(), RECOMMEND_OTHERS)
        val skip = (watchedKeys + watchlistSeedKeys).toSet() + hiddenTitles
        // A suggestion the playlist has shows as that copy; the rest can be requested.
        recommendedOthers = ranked.mapNotNull { title ->
            val copy = copies[title.tmdbId]?.item
            if (copy == null) com.aeriotv.android.feature.mediaserver.RequestableResults.cards(listOf(title)).first()
            else copy.takeIf { it.key !in skip }
        }.distinctBy { it.key }
    }
    val recommendedRow = com.aeriotv.android.feature.mediaserver.rememberLibraryBadged(
        remember(recommended, recommendedOthers) {
            com.aeriotv.android.feature.mediaserver.Suggestions.alternate(recommended, recommendedOthers).distinctBy { it.key }
        },
        show = true,
    )

    // A household with Plex asks a profile that has not signed in, until it does or says not now.
    val plexPrompt = com.aeriotv.android.feature.mediaserver.plexPromptViewModel()
    val askForPlex by plexPrompt.show.collectAsStateWithLifecycle()
    var signingIn by remember { mutableStateOf(false) }
    if (signingIn) com.aeriotv.android.feature.mediaserver.PlexSignInDialog(onClose = { signingIn = false })

    val openItem: (MediaItem) -> Unit = { item ->
        item.movieUuid?.let { u -> viewModel.noteMovieTitle(u, item.title); onMovieClick(u) } ?: item.seriesId?.let(onSeriesClick)
        Unit
    }
    val hasRequests by androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel<MediaSubTabViewModel>()
        .requests.collectAsStateWithLifecycle()
    val brands = if (hasRequests) com.aeriotv.android.core.media.seerr.Brand.of(kind == MediaKind.Movies) else emptyList()
    val brandsTitle = BrowseModel.brandsTitle(kind == MediaKind.Movies)
    // Browse: the holiday in season for the View row, and the picks the Browse tiles and the
    // "Browse by" picker share. A pick narrows the library, which moves the view to Library.
    val season = remember { BrowseModel.seasonal() }.takeIf { kind == MediaKind.Movies }
    val browseCollections = if (kind == MediaKind.Movies) collectionOptions else emptyList()
    val pickCollection: (SeasonalCollection?) -> Unit = { collection = it; brand = null }
    val pickBrand: (com.aeriotv.android.core.media.seerr.Brand?) -> Unit = { brand = it; collection = null }
    var showBrowseBy by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(false) }
    // Below the discovery rows: useful, but not what the view leads with.
    val newRow = PageRow("new") {
        Column {
            PageSectionTitle("New in Your Library")
            EdgeToEdgePillRow {
                items(newArrivals.size, key = { newArrivals[it].key }) { i ->
                    val item = newArrivals[i]
                    MediaPosterCard(
                        item = item,
                        posterUrl = item.posterUrl,
                        onClick = { openItem(item) },
                        modifier = Modifier.width(112.dp),
                        menu = { close ->
                            DropdownMenuItem(text = { Text("Details") }, onClick = { close(); openItem(item) })
                        },
                    )
                }
            }
        }
    }
    val extraRows = buildList {
        if (recommendedRow.isNotEmpty() && !isSearching && !filtered) add(PageRow("recommended") {
            Column {
                PageSectionTitle("Recommended for You")
                EdgeToEdgePillRow {
                    items(recommendedRow.size, key = { recommendedRow[it].key }) { i ->
                        val item = recommendedRow[i]
                        val request = com.aeriotv.android.feature.mediaserver.RequestableResults.routeOf(item.key)
                        MediaPosterCard(
                            item = cardMetaFor(item),
                            posterUrl = cardPosterUrlFor(item),
                            onClick = { if (request != null) openServerScreen(request) else openItem(item) },
                            modifier = Modifier.width(112.dp),
                            menu = if (request != null) { close ->
                                DropdownMenuItem(text = { Text("Details") }, onClick = { close(); openServerScreen(request) })
                            } else { close ->
                                DropdownMenuItem(text = { Text("Details") }, onClick = { close(); openItem(item) })
                                DropdownMenuItem(
                                    text = { Text(if (item.key in watchlistKeys) "Remove from Watchlist" else "Add to Watchlist") },
                                    onClick = { close(); watchlistVm.toggle(item) },
                                )
                                DropdownMenuItem(text = { Text("Hide") }, onClick = { close(); viewModel.toggleHidden(item.key) })
                            },
                        )
                    }
                }
            }
        })
        if (kind == MediaKind.Movies && !isSearching) add(PageRow("collections") {
            Column {
                PageSectionTitle("Collections")
                EdgeToEdgePillRow {
                    items(collectionOptions.size, key = { collectionOptions[it].id }) { i ->
                        val c = collectionOptions[i]
                        GenrePill("${c.emoji} ${c.label}", collection == c) {
                            collection = if (collection == c) null else c
                            brand = null
                        }
                    }
                }
            }
        })
        if (brands.isNotEmpty() && !isSearching) add(PageRow("brands") {
            Column {
                PageSectionTitle(brandsTitle)
                EdgeToEdgePillRow {
                    items(brands.size, key = { brands[it].label }) { i ->
                        val picked = brands[i]
                        GenrePill(picked.label, brand == picked) {
                            brand = if (brand == picked) null else picked
                            collection = null
                        }
                    }
                }
            }
        })
    }

    // TV hero "Play" for a SERIES: the library / watchlist hero used to fall
    // through to Details because a series carries no movieUuid. Resolve the
    // same target episode the series detail page does (Apple tvSeriesTarget,
    // VODDetailView.swift:731-751) and play it, labelled "Play S1 E1" /
    // "Resume S2 E3". Only the hero's own series is prefetched.
    val heroSeriesId = if (kind == MediaKind.TVShows && isTv) {
        (heroPages.firstOrNull()?.item ?: library.firstOrNull())?.seriesId
            // A show only the media server has is opened through the server, not the playlist.
            ?.takeIf { com.aeriotv.android.core.media.ServerKeys.seriesRatingKey(it) == null }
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
            promptShelf = if (askForPlex) {
                com.aeriotv.android.feature.mediaserver.plexSignInShelf({ signingIn = true }, plexPrompt::notNow)
            } else {
                null
            },
            kind = kind, gridState = gridState,
            heroPages = com.aeriotv.android.feature.mediaserver.rememberBadgedPages(heroPages),
            watchlistPages = com.aeriotv.android.feature.mediaserver.rememberBadgedPages(watchlistPages),
            library = library, gridItems = gridItems, available = available,
            railIndexOf = libraryBuilt.indexOfLetter,
            // Search hits are a plain list; only the catalog window needs the
            // indexed key lookup for the return-from-detail restore.
            // It must be the index of the list on screen: a collection has its own, and one with
            // titles to request mixed in is a plain list, like a studio's.
            gridIndexOfKey = when {
                isSearching || activeBrand != null -> null
                activeCollection != null -> collectionBuilt
                    ?.takeIf { it.first == activeCollection && it.second.items === collectionItems }?.second?.indexOfKey
                else -> libraryBuilt.indexOfKey
            },
            posterUrlFor = cardPosterUrlFor,
            metaFor = cardMetaFor,
            heroMetaFor = heroMetaFor,
            // A collection hides the genre pills and the rail, like a search.
            isSearching = isSearching || filtered, filtered = filtered, searchActive = searchActive, query = query,
            onQueryChange = { submitQuery(it) },
            onSearchToggle = { searchActive = !searchActive; if (!searchActive) clearSearch() },
            onClearSearch = { clearSearch() },
            recommended = if (!filtered && !isSearching) recommendedRow else emptyList(),
            brands = if (isSearching) emptyList() else brands, brandsTitle = brandsTitle, activeBrand = activeBrand,
            onBrand = pickBrand,
            collections = if (kind == MediaKind.Movies && !isSearching) collectionOptions else emptyList(),
            activeCollection = activeCollection,
            onCollection = pickCollection,
            // The chip is the holiday filter's switch: on when off, off when on.
            season = season, onSeason = { pickCollection(if (activeCollection == it) null else it) },
            newArrivals = newArrivals,
            collectionLoading = filtered && collectionItems == null && brandItems == null,
            tmdbKeySet = tmdbKeySet,
            personMatchName = personMatchName, showProviderPills = showProviderPills, providerIds = providerIds,
            providerNames = state.providerNames, selectedProviderId = selectedProviderId,
            onSelectProvider = { viewModel.selectProvider(it, kind == MediaKind.Movies) },
            genrePills = genrePills, selectedGenre = selectedGenre, onGenre = { viewModel.setSelectedGenre(kind == MediaKind.Movies, it) },
            sortOrder = sortOrder,
            onSort = { if (kind == MediaKind.Movies) settingsVm.setMoviesSortOrder(it.wire) else settingsVm.setSeriesSortOrder(it.wire) },
            onFilter = { showManageGroups = true }, filterActive = hiddenGroups.isNotEmpty(),
            filterOpen = showManageGroups,
            extraShelves = com.aeriotv.android.feature.mediaserver.discoverShelves(if (subTab == null) discover else waiting, openServerScreen),
            subTab = subTab, onSubTab = selectSubTab,
            readyShelves = com.aeriotv.android.feature.mediaserver.discoverShelves(ready, openServerScreen),
            discoverShelves = com.aeriotv.android.feature.mediaserver.discoverShelves(forYou, openServerScreen),
            watchlistKeys = watchlistKeys, onToggleWatchlist = { watchlistVm.toggle(it) }, onRemoveWatchlist = { watchlistVm.remove(it) },
            hiddenKeys = hiddenTitles, onToggleHidden = { viewModel.toggleHidden(it.key) },
            onRemoveProgress = { watchVm.delete(it); plexContinue.hide(it) },
            onPlay = { videoId, title ->
                if (kind == MediaKind.Movies) { viewModel.noteMovieTitle(videoId, title); onPlayMovie(videoId) } else onEpisodeResume(videoId)
            },
            onPlayFromStart = { videoId, title ->
                if (kind == MediaKind.Movies) { viewModel.noteMovieTitle(videoId, title); onPlayMovieFromStart(videoId) } else onEpisodeResumeFromStart(videoId)
            },
            onOpen = { item ->
                val request = com.aeriotv.android.feature.mediaserver.RequestableResults.routeOf(item.key)
                if (request != null) openServerScreen(request)
                else item.movieUuid?.let { u -> viewModel.noteMovieTitle(u, item.title); onMovieClick(u) } ?: item.seriesId?.let(onSeriesClick)
            },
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
        top = if (subTab == null && !askForPlex) null else PageRow("subtabs") {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                subTab?.let { SubTabRow(it, selectSubTab, season, { c -> pickCollection(if (activeCollection == c) null else c) }, seasonOn = season != null && activeCollection == season) }
                if (askForPlex) {
                    com.aeriotv.android.feature.mediaserver.PlexSignInCard({ signingIn = true }, plexPrompt::notNow)
                }
            }
        },
        showLibrary = subTab == null || subTab == MediaSubTab.LIBRARY,
        decks = if (subTab == MediaSubTab.LIBRARY || subTab == MediaSubTab.BROWSE) emptyList() else listOf(
            PageDeck("Continue Watching", heroPages, { it.key }, heroCard),
            PageDeck("Watchlist", watchlistPages, { it.key }, wlCard),
        ),
        rows = when (subTab) {
            null -> com.aeriotv.android.feature.mediaserver.discoverPageRows(discover, openServerScreen) + extraRows
            // Collections, studios and networks moved to Browse.
            MediaSubTab.FOR_YOU -> com.aeriotv.android.feature.mediaserver.discoverPageRows(ready, openServerScreen) +
                extraRows.filter { it.key != "collections" && it.key != "brands" } +
                com.aeriotv.android.feature.mediaserver.discoverPageRows(forYou, openServerScreen) +
                listOfNotNull(newRow.takeIf { newArrivals.isNotEmpty() }) +
                com.aeriotv.android.feature.mediaserver.discoverPageRows(waiting, openServerScreen)
            // The pick in use shows as the header chip; "Browse by" switches it.
            MediaSubTab.LIBRARY -> emptyList()
            MediaSubTab.BROWSE -> browsePhoneRows(kind == MediaKind.Movies, browseCollections, brands, { pickCollection(it) }, { pickBrand(it) })
        },
        // The holiday in season clears from its lit chip in the views row, and the header shows
        // its name and count; other picks get this chip, with no count until the titles are in.
        headerLead = if (subTab != null && filterLabel != null && !(season != null && activeCollection == season)) ({
            BrowseChip(filterLabel, gridItems.size.takeUnless { collectionItems == null && brandItems == null }, onClear = { clearSearch() })
        }) else null,
        headerActions = {
            if (subTab != null && (browseCollections.isNotEmpty() || brands.isNotEmpty())) {
                HeaderCircle(BrowseIcon, BrowseModel.BROWSE_BY, { showBrowseBy = true })
            }
        },
        headerTitle = when {
            isSearching -> "Results"
            activeCollection != null -> "${activeCollection.emoji} ${activeCollection.label}"
            activeBrand != null -> activeBrand.label
            else -> kind.libraryTitle
        },
        headerCount = if (isSearching) searchItems.count { it.note == null } else gridItems.size,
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
        onSearchToggle = { searchActive = !searchActive; if (!searchActive) clearSearch() },
        searchPlaceholder = if (kind == MediaKind.Movies) "Search movies" else "Search TV shows",
        // A collection hides the genre pills and the alphabet rail, like a search.
        isSearching = isSearching || filtered,
        searchExtras = searchExtras,
        pills = genrePills,
        selectedPill = selectedGenre,
        onPill = { viewModel.setSelectedGenre(kind == MediaKind.Movies, it) },
        gridItems = gridItems,
        gridKey = { it.key },
        cell = { item ->
            val request = com.aeriotv.android.feature.mediaserver.RequestableResults.routeOf(item.key)
            val open = { if (request != null) openServerScreen(request) else item.movieUuid?.let(onMovieClick) ?: item.seriesId?.let(onSeriesClick); Unit }
            MediaPosterCard(
                item = cardMetaFor(item),
                posterUrl = cardPosterUrlFor(item),
                onClick = open,
                menu = if (request != null) null else ({ close ->
                    DropdownMenuItem(text = { Text("Details") }, onClick = { close(); open() })
                    DropdownMenuItem(
                        text = { Text(if (item.key in watchlistKeys) "Remove from Watchlist" else "Add to Watchlist") },
                        onClick = { close(); watchlistVm.toggle(item) },
                    )
                    DropdownMenuItem(
                        text = { Text(if (item.key in hiddenTitles) "Unhide" else "Hide") },
                        onClick = { close(); viewModel.toggleHidden(item.key) },
                    )
                }),
            )
        },
        emptyContent = {
            if (filtered) {
                if (collectionItems == null && brandItems == null) CircularProgressIndicator()
                else Text("No ${filterLabel} titles found", color = MaterialTheme.colorScheme.onSurfaceVariant)
            } else if (isLoading || (!isSearching && libraryPending) || (isSearching && (state.isSearching || state.isSearchingSeries))) CircularProgressIndicator()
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
        footer = if (gridItems.isEmpty()) null else ({ com.aeriotv.android.ui.TmdbAttribution(long = true, isTv = false, keyHint = !tmdbKeySet) }),
    )

    if (showBrowseBy) {
        BrowseBySheet(
            isMovies = kind == MediaKind.Movies, collections = browseCollections, brands = brands,
            active = filterLabel, onCollection = { pickCollection(it) }, onBrand = { pickBrand(it) },
            onClear = { clearSearch() }, onDismiss = { showBrowseBy = false },
        )
    }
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
            com.aeriotv.android.feature.mediaserver.posterTag(item)?.let { RequestNote(it) }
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

/** How long typing must pause before the media server's own titles are searched. */
private const val SERVER_SEARCH_PAUSE_MS = 300L
