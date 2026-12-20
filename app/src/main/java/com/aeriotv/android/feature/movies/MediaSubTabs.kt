package com.aeriotv.android.feature.movies

import androidx.compose.ui.focus.focusRequester
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.Dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.aeriotv.android.core.media.MediaServerLibrary
import com.aeriotv.android.core.media.seerr.SeerrRepository
import com.aeriotv.android.feature.movies.tv.TvShelf
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn

/** The views of the Movies and TV Shows tabs. */
enum class MediaSubTab(val label: String) {
    FOR_YOU("For You"),
    LIBRARY("Library"),
    /** Collections, then studios or networks, as tiles (see BrowseModel). */
    BROWSE("Browse"),
}

/** The sub-tabs exist only with a media server or request server connected; without one the tab is as before. */
@HiltViewModel
class MediaSubTabViewModel @Inject constructor(library: MediaServerLibrary, seerr: SeerrRepository) : ViewModel() {
    val enabled = combine(library.serverConnected, seerr.store.available) { server, setup -> server || setup != null }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), false)

    /** Whether there is a request server, which the studio and network rows need. */
    val requests = seerr.store.available.map { it != null }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), false)
}

/**
 * The switcher on TV: a shelf, so D-pad focus and the return from a detail page work as for any
 * other row, drawn compact (no title) as text tabs with the holiday shortcut at the end (see
 * ViewTabs). Pressing the shortcut opens that collection in Library.
 */
fun subTabShelf(
    selected: MediaSubTab,
    onSelect: (MediaSubTab) -> Unit,
    season: SeasonalCollection? = null,
    onSeason: (SeasonalCollection) -> Unit = {},
    seasonOn: Boolean = false,
    /** Lets the page move the remote to the holiday chip. */
    seasonFocus: androidx.compose.ui.focus.FocusRequester? = null,
): TvShelf<ViewChoice> = TvShelf(
    title = "View",
    items = BrowseModel.viewChoices(season),
    key = { it.key },
    cardWidth = Dp.Unspecified,
    compact = true,
) { choice, modifier ->
    when (choice) {
        is ViewChoice.Tab -> TvViewTab(choice.tab.label, selected == choice.tab, onClick = { onSelect(choice.tab) }, modifier = modifier)
        is ViewChoice.Season -> TvSeasonChip(
            choice.collection, on = seasonOn, onClick = { onSeason(choice.collection) },
            modifier = if (seasonFocus != null) modifier.then(androidx.compose.ui.Modifier.focusRequester(seasonFocus)) else modifier,
        )
    }
}

/** The switcher on phones, with the holiday shortcut after the views. */
@Composable
fun SubTabRow(
    selected: MediaSubTab,
    onSelect: (MediaSubTab) -> Unit,
    season: SeasonalCollection? = null,
    onSeason: (SeasonalCollection) -> Unit = {},
    seasonOn: Boolean = false,
) {
    PhoneViewTabs(selected, onSelect, season, onSeason, seasonOn)
}
