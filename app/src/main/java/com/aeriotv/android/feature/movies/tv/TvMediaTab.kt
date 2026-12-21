package com.aeriotv.android.feature.movies.tv

import com.aeriotv.android.feature.mediaserver.RequestNote
import com.aeriotv.android.ui.scale.subtext
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.height
import androidx.compose.ui.graphics.Color
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Replay
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.aeriotv.android.core.tv.TvMenuAction
import com.aeriotv.android.feature.movies.MediaHeroPage
import com.aeriotv.android.feature.movies.MediaItem
import com.aeriotv.android.feature.movies.MediaKind
import com.aeriotv.android.feature.movies.MediaSortOrder
import com.aeriotv.android.feature.movies.MediaSubTab
import com.aeriotv.android.feature.movies.subTabShelf
import com.aeriotv.android.feature.movies.SeasonalCollection
import com.aeriotv.android.core.media.seerr.Brand
import com.aeriotv.android.feature.movies.formatRating
import com.aeriotv.android.ui.tv.TvPill

/** Poster column width on the 960 dp Streamer canvas: (960 - 70 - 48 - 6 * 12) / 7. */
internal val TV_POSTER_WIDTH = 110.dp

/**
 * Movies / TV Shows on Android TV: the shared [TvMediaPage] fed by the same
 * data MediaTabContent builds for the phone (Continue Watching hero pages,
 * Watchlist, the sorted library, search hits and provider pills). tvOS
 * MoviesView legacyContent is the reference: hero carousel, Watchlist
 * shelf, library header with search / sort / filter circles, genre pills,
 * seven-column poster grid, alphabet rail.
 */
@Composable
internal fun TvMediaTab(
    kind: MediaKind,
    gridState: LazyGridState,
    heroPages: List<MediaHeroPage>,
    watchlistPages: List<MediaHeroPage>,
    /** Resolved poster per item: the cached TMDB art first, the provider's
     *  otherwise. Re-created by the tab on each art-cache version bump. */
    posterUrlFor: (MediaItem) -> String?,
    /** TMDB-first year and rating per card (identity when TMDB is off). */
    metaFor: (MediaItem) -> MediaItem = { it },
    heroMetaFor: (MediaHeroPage) -> MediaHeroPage = { it },
    library: List<MediaItem>,
    gridItems: List<MediaItem>,
    available: Set<Char>,
    /** First grid index for a rail letter (the catalog window's bucket index). */
    railIndexOf: (Char) -> Int,
    /** Grid index of an item key without walking [gridItems]; null for a plain list. */
    gridIndexOfKey: ((Any) -> Int)? = null,
    isSearching: Boolean,
    /** "Recommended for You" titles (empty hides the shelf). */
    recommended: List<MediaItem> = emptyList(),
    /** Holiday collections offered on the Movies tab (empty hides the shelf). */
    collections: List<SeasonalCollection> = emptyList(),
    /** A collection, studio or network is picked rather than text searched for; [isSearching] is true for both. */
    filtered: Boolean = false,
    /** The selected collection; [isSearching] is true while one is selected. */
    activeCollection: SeasonalCollection? = null,
    onCollection: (SeasonalCollection?) -> Unit = {},
    /** For You: what the media server added lately, below the discovery rows. */
    newArrivals: List<MediaItem> = emptyList(),
    /** Studios or networks to filter by (empty hides the shelf). */
    brands: List<Brand> = emptyList(),
    brandsTitle: String = "Studios",
    activeBrand: Brand? = null,
    onBrand: (Brand?) -> Unit = {},
    /** The selected collection's titles are still being found. */
    collectionLoading: Boolean = false,
    /** A TMDB key is set, so the footer leaves out the line asking for one. */
    tmdbKeySet: Boolean = true,
    /** The holiday in season, for its pill in the View row. */
    season: SeasonalCollection? = null,
    onSeason: (SeasonalCollection) -> Unit = {},
    searchActive: Boolean,
    query: String,
    onQueryChange: (String) -> Unit,
    onSearchToggle: () -> Unit,
    onClearSearch: () -> Unit,
    personMatchName: String?,
    showProviderPills: Boolean,
    providerIds: List<Int>,
    providerNames: Map<Int, String>,
    selectedProviderId: Int?,
    onSelectProvider: (Int?) -> Unit,
    genrePills: List<String>,
    selectedGenre: String?,
    onGenre: (String?) -> Unit,
    sortOrder: MediaSortOrder,
    onSort: (MediaSortOrder) -> Unit,
    onFilter: () -> Unit,
    filterActive: Boolean,
    /** The Filter sheet is open over the page: focus returns to the circle on close. */
    filterOpen: Boolean,
    watchlistKeys: Set<String>,
    onToggleWatchlist: (MediaItem) -> Unit,
    /** Titles the user hid; a hidden title only appears under "Hidden". */
    hiddenKeys: Set<String>,
    /** Long-press Hide / Unhide (Logan 2026-09-14). */
    onToggleHidden: (MediaItem) -> Unit,
    onRemoveWatchlist: (String) -> Unit,
    /** Rows after the Watchlist, such as the request server's. */
    extraShelves: List<TvShelf<*>> = emptyList(),
    /** Which sub-tab is showing; null when the tab has no sub-tabs. */
    subTab: MediaSubTab? = null,
    onSubTab: (MediaSubTab) -> Unit = {},
    /** For You: what has arrived, shown right after Continue Watching. */
    readyShelves: List<TvShelf<*>> = emptyList(),
    /** "Sign in to Plex", while this profile has not. */
    promptShelf: TvShelf<*>? = null,
    /** For You: trending and the like, shown after Recommended. */
    discoverShelves: List<TvShelf<*>> = emptyList(),
    onRemoveProgress: (String) -> Unit,
    onPlay: (videoId: String, title: String) -> Unit,
    /** "Play from Beginning": start at 0 and KEEP the Continue Watching row. */
    onPlayFromStart: (videoId: String, title: String) -> Unit,
    onOpen: (MediaItem) -> Unit,
    /** Hero label for a SERIES whose target episode is known ("Play S1 E1" /
     *  "Resume S2 E3"); null while the episode list is still loading. */
    seriesPlayLabel: (MediaItem) -> String? = { null },
    /** Play a series hero: resolves the target episode instead of opening
     *  Details (Apple tvSeriesTarget, VODDetailView.swift:731-751). */
    onPlaySeries: (MediaItem) -> Unit = {},
    isLoading: Boolean,
    libraryPending: Boolean,
    isSearchBusy: Boolean,
) {
    val pageId = kind.name
    // Come back at the exact offset AND on the exact focusable that opened
    // the detail (hero button, shelf card or grid cell): arm() freezes both
    // (tvOS never disposes the tab, MoviesView.swift:221, 259-279).
    /** Arm the return state for an action that opens a ROUTE but not an item
     *  detail (the hero Play buttons): the page's focused source is frozen,
     *  so Back lands on the button that was pressed. */
    val armHero: () -> Unit = { TvReturnMemory.arm(pageId, null, gridState) }
    val open: (MediaItem) -> Unit = { item ->
        TvReturnMemory.arm(pageId, item.key, gridState)
        onOpen(item)
    }

    // Continue Watching is a poster shelf like Watchlist (Nick 2026-12-15): the
    // old banner took a whole screen per title. A click opens Details, where
    // Resume and Play from Beginning live; nothing starts by itself.
    val continueShelf = TvShelf(
        title = "Continue Watching",
        items = heroPages,
        key = { it.key },
        cardWidth = TV_POSTER_WIDTH,
    ) { rawPage, modifier ->
        val page = heroMetaFor(rawPage)
        val item = page.item
        val videoId = page.key.removePrefix("cw:")
        val fraction = if (page.durationMs > 0L) (page.positionMs.toFloat() / page.durationMs).coerceIn(0f, 1f) else 0f
        val tag = item?.let { com.aeriotv.android.feature.mediaserver.posterTag(it) }
        TvPosterCard(
            title = page.title, year = page.year,
            posterUrl = item?.let(posterUrlFor) ?: page.artUrl,
            rating = "",
            onClick = { item?.let(open) },
            modifier = modifier,
            overlay = if (fraction > 0f || tag != null) ({
                tag?.let { RequestNote(it) }
                if (fraction > 0f) androidx.compose.foundation.layout.Box(
                    modifier = Modifier
                        .align(androidx.compose.ui.Alignment.BottomStart)
                        .fillMaxWidth()
                        .height(3.dp)
                        .background(Color.Black.copy(alpha = 0.6f)),
                ) {
                    androidx.compose.foundation.layout.Box(
                        modifier = Modifier
                            .fillMaxHeight()
                            .fillMaxWidth(fraction)
                            .background(MaterialTheme.colorScheme.primary),
                    )
                }
            }) else null,
            longPressActions = listOfNotNull(
                item?.let { TvMenuAction("Details") { open(it) } },
                TvMenuAction(com.aeriotv.android.feature.mediaserver.PlayLabels.continueWatching(videoId, page.hasProgress, named = subTab != null)) { armHero(); onPlay(videoId, page.title) },
                if (page.hasProgress) TvMenuAction(com.aeriotv.android.feature.mediaserver.PlayLabels.fromBeginning(videoId, named = subTab != null)) { armHero(); onPlayFromStart(videoId, page.title) } else null,
                item?.let { TvMenuAction(if (it.key in watchlistKeys) "Remove from Watchlist" else "Add to Watchlist") { onToggleWatchlist(it) } },
                TvMenuAction("Remove from Continue Watching", destructive = true) { onRemoveProgress(videoId) },
            ),
        )
    }
    val watchlistShelf = TvShelf(
        title = "Watchlist",
        items = watchlistPages,
        key = { it.key },
        cardWidth = TV_POSTER_WIDTH,
    ) { page, modifier ->
        val item = page.item
        TvPosterCard(
            title = page.title, year = item?.let { metaFor(it).year } ?: page.year,
            posterUrl = item?.let(posterUrlFor) ?: page.artUrl,
            rating = formatRating(item?.let { metaFor(it).rating } ?: page.rating),
            onClick = { item?.let(open) }, modifier = modifier,
            overlay = item?.let { com.aeriotv.android.feature.mediaserver.posterTag(it) }?.let { note -> { RequestNote(note) } },
            longPressActions = listOfNotNull(
                item?.let { TvMenuAction("Details") { open(it) } },
                item?.let { TvMenuAction(if (it.key in hiddenKeys) "Unhide" else "Hide") { onToggleHidden(it) } },
                item?.let { TvMenuAction("Remove from Watchlist", destructive = true) { onRemoveWatchlist(it.key) } },
            ),
        )
    }
    val recommendedShelf = TvShelf(
        title = "Recommended for You",
        items = recommended,
        key = { it.key },
        cardWidth = TV_POSTER_WIDTH,
    ) { item, modifier ->
        TvPosterCard(
            title = item.title, year = metaFor(item).year, posterUrl = posterUrlFor(item),
            rating = formatRating(metaFor(item).rating),
            onClick = { open(item) }, modifier = modifier,
            overlay = com.aeriotv.android.feature.mediaserver.posterTag(item)?.let { note -> { RequestNote(note) } },
            longPressActions = if (item.note != null) listOf(TvMenuAction("Details") { open(item) }) else listOf(
                TvMenuAction("Details") { open(item) },
                TvMenuAction(if (item.key in watchlistKeys) "Remove from Watchlist" else "Add to Watchlist") { onToggleWatchlist(item) },
                TvMenuAction(if (item.key in hiddenKeys) "Unhide" else "Hide") { onToggleHidden(item) },
            ),
        )
    }
    val brandShelf = TvShelf(
        title = brandsTitle,
        items = brands,
        key = { it.label },
        cardWidth = 150.dp,
    ) { picked, modifier ->
        TvPill(picked.label, activeBrand == picked, onClick = { onBrand(if (activeBrand == picked) null else picked) }, modifier = modifier)
    }
    val newShelf = TvShelf(
        title = "New in Your Library",
        items = newArrivals,
        key = { it.key },
        cardWidth = TV_POSTER_WIDTH,
    ) { item, modifier ->
        TvPosterCard(
            title = item.title, year = item.year, posterUrl = item.posterUrl, rating = "",
            onClick = { open(item) }, modifier = modifier,
            overlay = com.aeriotv.android.feature.mediaserver.posterTag(item)?.let { note -> { RequestNote(note) } },
            longPressActions = listOf(TvMenuAction("Details") { open(item) }),
        )
    }
    // Pills in a shelf: the shelf machinery already owns D-pad focus, the
    // return-from-detail memory and the scroll anchors, so the Collections
    // row rides on it. Select a pill to filter, select it again to clear.
    val collectionsShelf = TvShelf(
        title = "Collections",
        items = collections,
        key = { it.id },
        cardWidth = 118.dp,
    ) { c, modifier ->
        TvPill("${c.emoji} ${c.label}", activeCollection == c, onClick = { onCollection(if (activeCollection == c) null else c) }, modifier = modifier)
    }
    val sortActions = MediaSortOrder.entries.map { order ->
        TvMenuAction(if (order == sortOrder) order.label + "  ✓" else order.label) { onSort(order) }
    }
    val extras = buildList<@Composable () -> Unit> {
        if (personMatchName != null) add {
            Text(
                "Includes titles with $personMatchName", fontSize = 10.sp.subtext(),
                color = MaterialTheme.colorScheme.tertiary, maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
        }
        if (showProviderPills) add {
            LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp), contentPadding = PaddingValues(end = 8.dp), modifier = Modifier.fillMaxWidth()) {
                item(key = "all") { TvPill("All Providers", selectedProviderId == null, onClick = { onSelectProvider(null) }) }
                items(providerIds.size, key = { providerIds[it] }) { i ->
                    val pid = providerIds[i]
                    TvPill(providerNames[pid] ?: "Provider $pid", selectedProviderId == pid, onClick = { onSelectProvider(if (selectedProviderId == pid) null else pid) })
                }
            }
        }
    }

    val isMovies = kind == MediaKind.Movies
    // While the holiday in season is the filter its chip in the views row is lit and clears
    // it, and the header shows its name and count, so no second chip sits over the grid.
    val seasonOn = season != null && activeCollection == season
    val seasonFocus = androidx.compose.runtime.remember { androidx.compose.ui.focus.FocusRequester() }
    val viewShelf = subTab?.let {
        subTabShelf(it, onSubTab, season, onSeason, seasonOn = seasonOn, seasonFocus = seasonFocus)
    }
    val pickLabel = activeCollection?.label ?: activeBrand?.label
    // Counts picks made from the Browse tiles, so the page moves focus to the pick's chip.
    var browsePicks by androidx.compose.runtime.saveable.rememberSaveable { androidx.compose.runtime.mutableIntStateOf(0) }
    // A holiday picked from its Browse tile: the remote goes to its lit chip in the views row.
    androidx.compose.runtime.LaunchedEffect(browsePicks, seasonOn) {
        if (browsePicks == 0 || !seasonOn) return@LaunchedEffect
        repeat(60) {
            androidx.compose.runtime.withFrameNanos { }
            if (runCatching { seasonFocus.requestFocus() }.getOrNull() == true) return@LaunchedEffect
        }
    }
    val clearPick = { onCollection(null); onBrand(null) }
    val browseByState = androidx.compose.runtime.saveable.rememberSaveable { androidx.compose.runtime.mutableStateOf(false) }
    val browseGuard = com.aeriotv.android.core.tv.rememberTvMenuGuard()
    if (browseByState.value) {
        com.aeriotv.android.core.tv.TvActionMenuDialog(
            title = com.aeriotv.android.feature.movies.BrowseModel.BROWSE_BY,
            actions = com.aeriotv.android.feature.movies.browseByActions(
                isMovies, collections, brands, pickLabel,
                onCollection = { onCollection(it) }, onBrand = { onBrand(it) }, onClear = clearPick,
            ),
            guard = browseGuard,
            onDismiss = { browseByState.value = false },
            width = 300.dp,
        )
    }

    TvMediaPage(
        gridState = gridState,
        heroPages = emptyList(),
        heroSectionTitle = null,
        // Collections, studios and networks have their own view (Browse) once there are views;
        // without them the rows stay here so nothing is lost.
        shelves = when (subTab) {
            null -> listOfNotNull(promptShelf, continueShelf, collectionsShelf, brandShelf, watchlistShelf, recommendedShelf) + extraShelves
            MediaSubTab.FOR_YOU -> listOfNotNull(viewShelf, promptShelf, continueShelf) + readyShelves +
                recommendedShelf + discoverShelves + newShelf + watchlistShelf + extraShelves
            MediaSubTab.LIBRARY -> listOfNotNull(viewShelf, promptShelf)
            MediaSubTab.BROWSE -> listOfNotNull(viewShelf, promptShelf) + com.aeriotv.android.feature.movies.browseTvShelves(
                isMovies, collections, brands,
                onCollection = { onCollection(it); browsePicks++ }, onBrand = { onBrand(it); browsePicks++ },
            )
        }.filter { it.items.isNotEmpty() },
        showLibrary = subTab == null || subTab == MediaSubTab.LIBRARY,
        headerLead = if (subTab != null && pickLabel != null && !seasonOn) ({
            // No count until the titles are in: "0" would read as none found.
            com.aeriotv.android.feature.movies.BrowseChip(pickLabel, gridItems.size.takeUnless { collectionLoading }, onClear = clearPick, isTv = true)
        }) else null,
        focusLeadOn = browsePicks.takeIf { it > 0 && !seasonOn },
        headerActions = {
            if (subTab != null && (collections.isNotEmpty() || brands.isNotEmpty())) {
                TvPill(
                    com.aeriotv.android.feature.movies.BrowseModel.BROWSE_BY, selected = false,
                    onClick = { browseGuard.arm(); browseByState.value = true },
                    icon = com.aeriotv.android.feature.movies.BrowseIcon,
                )
            }
        },
        headerTitle = when {
            activeCollection != null -> "${activeCollection.emoji} ${activeCollection.label}"
            activeBrand != null -> activeBrand.label
            isSearching -> "Results"
            else -> kind.libraryTitle
        },
        // A search counts what is here to play. A picked collection counts all it shows, like its chip;
        // it can be the windowed library, where looking at every title reads it from the database.
        headerCount = if (isSearching && !filtered) gridItems.count { it.note == null } else gridItems.size,
        columns = 7,
        gridRowSpacing = 24.dp,
        sortActions = sortActions,
        onFilter = onFilter,
        filterActive = filterActive,
        filterOpen = filterOpen,
        searchEnabled = true,
        searchActive = searchActive,
        query = query,
        onQueryChange = onQueryChange,
        onSearchToggle = onSearchToggle,
        onClearSearch = onClearSearch,
        searchPlaceholder = if (kind == MediaKind.Movies) "Search movies" else "Search TV shows",
        isSearching = isSearching,
        searchExtras = extras,
        pills = genrePills,
        selectedPill = selectedGenre,
        onPill = onGenre,
        gridItems = gridItems,
        gridKey = { it.key },
        gridLabel = { it.title },
        cell = { item, scope ->
            TvPosterCard(
                title = item.title, year = metaFor(item).year, posterUrl = posterUrlFor(item), rating = formatRating(metaFor(item).rating),
                onClick = { open(item) }, modifier = scope.modifier,
                overlay = com.aeriotv.android.feature.mediaserver.posterTag(item)?.let { note -> { RequestNote(note) } },
                longPressActions = if (item.note != null) emptyList() else listOf(
                    TvMenuAction("Details") { open(item) },
                    TvMenuAction(if (item.key in watchlistKeys) "Remove from Watchlist" else "Add to Watchlist") { onToggleWatchlist(item) },
                    TvMenuAction(if (item.key in hiddenKeys) "Unhide" else "Hide") { onToggleHidden(item) },
                ),
            )
        },
        emptyContent = {
            if (activeCollection != null || activeBrand != null) {
                if (collectionLoading) com.aeriotv.android.ui.tv.TvGatedSpinner()
                else Text("No ${activeCollection?.label ?: activeBrand?.label} titles found", color = MaterialTheme.colorScheme.onSurfaceVariant)
            } else if (isLoading || (!isSearching && libraryPending) || (isSearching && isSearchBusy)) com.aeriotv.android.ui.tv.TvGatedSpinner()
            else Text(if (isSearching) "No results" else kind.emptyTitle, color = MaterialTheme.colorScheme.onSurfaceVariant)
        },
        isLoading = isLoading,
        railLetters = available,
        railIndexOf = railIndexOf,
        indexOfKey = gridIndexOfKey,
        // Snapshot at composition start: the click that ARMS the key must not
        // restart the restore while the page is still up (it would clear the
        // key before the detail even opened).
        returnKey = remember { TvReturnMemory.pending[pageId] },
        returnOffset = remember { TvReturnMemory.pendingOffset[pageId] },
        returnSource = remember { TvReturnMemory.pendingSource[pageId] },
        onReturnHandled = { TvReturnMemory.clear(pageId) },
        pageId = pageId,
        // TMDB's terms ask for the logo and wording wherever their data and
        // images are shown; the posters in this grid are TMDB art.
        // Under the titles only: not under a spinner or an empty page.
        footer = if (gridItems.isEmpty()) null else ({ com.aeriotv.android.ui.TmdbAttribution(long = true, isTv = true, keyHint = !tmdbKeySet) }),
    )
}
