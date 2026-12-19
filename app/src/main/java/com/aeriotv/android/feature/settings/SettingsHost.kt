// SettingsHost.kt
//
// Settings redesign Phase B3 (SettingsUIRedesign.md B3): the tablet list-detail
// host. A 320dp touch sidebar of selected-tonal rows on the left, the selected
// pane on the right, and a hairline between them.
//
// Hand-rolled rather than material3-adaptive, per the plan's decision: the
// library's NavigableListDetailPaneScaffold owns its own back stack, which
// would fight the one B2 just built, and it buys nothing this layout needs.
//
// Rev 2, SELECTION IS NOT THE STACK. The sidebar mutates `selection` and never
// pushes, so Back can never replay sidebar browsing. `SettingsNavState` holds
// only what was pushed ABOVE the selected pane. The posture mapping in
// [rememberSettingsPaneSelection] translates between the two when the window
// crosses the two-pane threshold (rotation, fold, resizable-window drag).

package com.aeriotv.android.feature.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.ui.focus.FocusRequester
import kotlinx.coroutines.launch
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.RadioButtonChecked
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.VerticalDivider
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.material.icons.outlined.ManageAccounts
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.foundation.focusGroup
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.aeriotv.android.ui.settings.LocalSettingsInPane
import com.aeriotv.android.ui.settings.SettingsNavRow
import com.aeriotv.android.ui.settings.SettingsSectionHeader
import com.aeriotv.android.ui.settings.TvSettingsMetrics
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.material.icons.filled.ManageAccounts
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.BugReport
import androidx.compose.material.icons.filled.SystemUpdate
import androidx.compose.material.icons.filled.Cloud
import androidx.compose.material.icons.filled.SettingsRemote
import androidx.compose.material.icons.filled.ToggleOn
import androidx.compose.material.icons.filled.Brush
import androidx.compose.material.icons.filled.LocalMovies
import androidx.compose.material.icons.filled.SmartDisplay
import androidx.compose.material.icons.filled.Tv
import androidx.compose.material.icons.filled.Layers
import androidx.compose.material.icons.filled.Search
import androidx.compose.ui.layout.positionInWindow

/**
 * Fallback touch sidebar width (plan B3) for callers that do not pass one.
 * Live callers hand in `Viewport.settingsSidebarWidth` (280dp on a medium
 * window, 320dp expanded) or, on a foldable, the hinge position.
 */
private val SidebarWidth = 320.dp

/**
 * How the two-pane host divides its window, decided by the caller from the
 * viewport and the OS-reported folding feature.
 *
 * One value rather than three parameters because the fields only make sense
 * together: they all describe the same boundary.
 */
data class SettingsPaneSplit(
    /** Sidebar width. */
    val sidebarExtent: Dp = SidebarWidth,
    /** Extent of the crease, left blank between the panes. */
    val gap: Dp = 0.dp,
    /** Hairline between the panes; suppressed when the crease takes the space. */
    val drawDivider: Boolean = true,
)

/**
 * Pane-swap crossfade (plan B5: "about 150ms crossfade on pane content swaps;
 * no shared-element transitions").
 *
 * Short on purpose. The rail commits a selection through its own debounce, so
 * a longer fade would still be running when a fast scroll lands on the next
 * row and the pane would visibly lag the highlight.
 */
private const val SettingsPaneCrossfadeMs = 150

/** Where a fresh two-pane host lands. Canon puts Playlists first. */
val DefaultSettingsPaneSelection: SettingsRoute = SettingsRoute.Playlists

/**
 * The pane selection, kept across process death and mapped across posture
 * changes.
 *
 * [twoPane] is the CURRENT layout. When it flips, the mapping runs once:
 *
 *  - two-pane -> stacked: the selection is inserted UNDER any existing pushes,
 *    so the stacked view shows exactly the page the pane was showing and Back
 *    walks out through it into the root list.
 *  - stacked -> two-pane: if the bottom of the stack is a page a pane can host
 *    (a section, Playlists, or About) it becomes the selection and is removed
 *    from the stack; deeper pushes stay, so a playlist detail opened on a phone
 *    is still open after unfolding.
 */
@Composable
fun rememberSettingsPaneSelection(
    nav: SettingsNavState,
    twoPane: Boolean,
    /** TV rail starts with NOTHING selected (Logan 2026-09-03: landing on the
     *  Settings pill must not open Playlists); tablets keep the canon default. */
    initial: SettingsRoute = DefaultSettingsPaneSelection,
): MutableState<SettingsRoute> {
    val selection = rememberSaveable(stateSaver = SettingsRouteSaver) {
        mutableStateOf(initial)
    }
    // Tracks the posture the mapping last ran for. Saveable so a process death
    // in one posture does not replay the mapping on restore. Starts null and is
    // seeded on first composition WITHOUT mapping: at that point the stack and
    // the selection were saved together and already agree.
    var lastTwoPane by rememberSaveable { mutableStateOf<Boolean?>(null) }
    androidx.compose.runtime.LaunchedEffect(twoPane) {
        val previous = lastTwoPane
        lastTwoPane = twoPane
        if (previous == null || previous == twoPane) return@LaunchedEffect
        if (twoPane) {
            val baseline = nav.stack.firstOrNull()
            if (baseline != null && baseline.isPaneBaseline) {
                nav.removeBaseline()
                selection.value = baseline
            }
        } else if (selection.value !is SettingsRoute.Playlists && selection.value !is SettingsRoute.Root) {
            nav.insertAtBaseline(selection.value)
        }
        // Playlists is the exception: as a PANE it renders the root's playlist
        // block, and the stacked root already leads with that same block. Push
        // nothing, so collapsing shows the user the content they were looking
        // at instead of the Manage Playlists page, which is a different screen.
    }
    return selection
}

/**
 * Tablet list-detail Settings. [detail] renders the route it is handed; the
 * host decides which route that is (the selected pane, or whatever was pushed
 * above it) and whether it is a pane or a full-screen takeover.
 *
 * [takeover] returning true for a route means it fills the window and the
 * sidebar is hidden. Per plan B3 that is the log viewer only on tablet: its
 * lines want the width.
 */
@Composable
fun SettingsTwoPaneHost(
    selection: SettingsRoute,
    onSelect: (SettingsRoute) -> Unit,
    pushed: SettingsRoute?,
    sections: List<SettingsSectionGroupSpec>,
    activePlaylistName: String?,
    /** Drives the Sync row's On / Off subtitle; see settingsSectionSubtitle. */
    syncEnabled: String,
    takeover: (SettingsRoute) -> Boolean,
    /**
     * How to divide the window. On a foldable the boundary sits ON the crease,
     * so no pane is bent; otherwise it is the viewport's fixed width for this
     * size class. See [SettingsPaneSplit].
     */
    split: SettingsPaneSplit = SettingsPaneSplit(),
    detail: @Composable (SettingsRoute) -> Unit,
) {
    // See the TV host: a takeover removes this whole subtree, so each pane's
    // scroll offset has to be retained outside it to survive the round trip.
    val paneStateHolder = rememberSaveableStateHolder()

    if (pushed != null && takeover(pushed)) {
        detail(pushed)
        return
    }
    // Declared once and placed by whichever arm runs, so the two postures can
    // never drift apart in what the detail pane actually shows.
    val paneBody: @Composable () -> Unit = {
        if (pushed != null) {
            // A push keeps its own back affordance: the sidebar is beside or
            // above it, not replacing it, so system Back is not the only way
            // out.
            detail(pushed)
        } else {
            // Same crossfade as the TV host; see SettingsPaneCrossfadeMs.
            Crossfade(
                targetState = selection,
                animationSpec = tween(SettingsPaneCrossfadeMs),
                label = "settingsPane",
            ) { paneRoute ->
                paneStateHolder.SaveableStateProvider(encodeSettingsRoute(paneRoute)) {
                    CompositionLocalProvider(LocalSettingsInPane provides true) {
                        detail(paneRoute)
                    }
                }
            }
        }
    }

    Row(modifier = Modifier.fillMaxSize()) {
        SettingsSidebar(
            selection = selection,
            onSelect = onSelect,
            sections = sections,
            activePlaylistName = activePlaylistName,
            syncEnabled = syncEnabled,
            modifier = Modifier.width(split.sidebarExtent),
        )
        if (split.gap > 0.dp) {
            Spacer(Modifier.width(split.gap).fillMaxHeight())
        } else if (split.drawDivider) {
            VerticalDivider(
                modifier = Modifier.fillMaxHeight(),
                thickness = 1.dp,
                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f),
            )
        }
        Box(modifier = Modifier.weight(1f).fillMaxHeight()) { paneBody() }
    }
}

@Composable
private fun SettingsSidebar(
    selection: SettingsRoute,
    onSelect: (SettingsRoute) -> Unit,
    sections: List<SettingsSectionGroupSpec>,
    activePlaylistName: String?,
    syncEnabled: String,
    modifier: Modifier = Modifier,
) {
    val sidebarRole by com.aeriotv.android.core.profiles.ProfileRoles.active.collectAsState()
    val sidebarChild = sidebarRole == com.aeriotv.android.core.profiles.ProfileRole.Child
    LazyColumn(
        modifier = modifier.fillMaxHeight(),
        // Status bar inset: on the unfolded Fold the "Settings" title sat under
        // the clock (Logan's emulator 2026-09-09).
        contentPadding = PaddingValues(
            start = 12.dp, end = 12.dp,
            // Tab-pill reserve: the sidebar reached foldables in Settings phase
            // 2, and those keep the FLOATING bottom pill, which overlays
            // content. Without this the last rows (Updates, About) sit under
            // it. On a tablet the pill is at the top and the provided inset is
            // already small, so this is a no-op there.
            bottom = 12.dp + com.aeriotv.android.ui.adaptive.LocalTabBarBottomInset.current,
            top = 12.dp + androidx.compose.foundation.layout.WindowInsets.statusBars.asPaddingValues().calculateTopPadding(),
        ),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        item("title") {
            Text(
                text = "Settings",
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onBackground,
                modifier = Modifier.padding(start = 6.dp, top = 8.dp, bottom = 10.dp),
            )
        }
        item("search") {
            SettingsNavRow(
                title = "Search",
                subtitle = null,
                icon = Icons.Filled.Search,
                onClick = { onSelect(SettingsRoute.Search) },
                selected = selection is SettingsRoute.Search,
                trailingChevron = false,
                flat = true,
            )
        }
        // Canon order: Playlists first, then the section groups (About is the
        // last row of the closing group). A Child has no Playlists row and
        // gets Manage Profiles at the bottom instead (phase 2b).
        if (!sidebarChild) item("playlists") {
            SettingsNavRow(
                title = "Playlists",
                subtitle = activePlaylistName,
                icon = Icons.AutoMirrored.Filled.List,
                onClick = { onSelect(SettingsRoute.Playlists) },
                selected = selection is SettingsRoute.Playlists,
                trailingChevron = false,
                flat = true,
            )
        }
        sections.forEach { group ->
            // A blank header means an unlabeled group (the closing Developer /
            // About group); keep the spacing, drop the eyebrow.
            item("header-${group.key}") {
                Column {
                    Spacer(Modifier.height(10.dp))
                    if (group.header.isNotBlank()) SettingsSectionHeader(group.header)
                }
            }
            items(items = group.sections, key = { "row-${it.name}" }) { section ->
                SettingsNavRow(
                    title = section.title,
                    subtitle = settingsSectionSubtitle(section, syncEnabled),
                    icon = section.icon,
                    onClick = { onSelect(SettingsRoute.Section(section)) },
                    selected = selection is SettingsRoute.Section &&
                        selection.section == section,
                    trailingChevron = false,
                    flat = true,
                )
            }
        }
        if (sidebarChild) item("manage-profiles") {
            Column {
                Spacer(Modifier.height(10.dp))
                SettingsNavRow(
                    title = "Manage Profiles",
                    subtitle = com.aeriotv.android.core.profiles.PinCopy.MANAGE_PROFILES_ROW,
                    icon = androidx.compose.material.icons.Icons.Outlined.ManageAccounts,
                    onClick = { onSelect(SettingsRoute.ManageProfiles) },
                    selected = selection is SettingsRoute.ManageProfiles,
                    trailingChevron = false,
                    flat = true,
                )
            }
        }
    }
}

// MARK: - TV rail (plan B2/B4)

/**
 * Rail width and overscan-safe start inset for the 10-foot host.
 *
 * Sized as a FRACTION of the canvas, not by copying tvOS's point value.
 * A 1080p panel gives Android 960x540dp (1920x1080 at density 320) where
 * tvOS gets 1920x1080pt, so an identical number is twice the physical size
 * here. tvOS's rail is 430pt of 1920 = 22.4%; 220dp of 960 = 22.9%, which
 * lands the two rails at the same size on the same TV. The plan's "~300dp"
 * predated this measurement and read as 36% of the screen on the Streamer.
 *
 * The type ladder already scales correctly by the same logic (tvOS 30pt of
 * 1920 = 1.56%; bodyLarge 16sp at the 0.9 TV scale = 14.4dp of 960 = 1.5%),
 * so the narrower rail fits its labels exactly as tvOS's does.
 */
private val TvRailWidth = 220.dp

/**
 * The rail's left inset. Aliases the shared metric so full-screen takeovers
 * (which have no rail to align against) start at the exact same edge.
 */
private val TvOverscanStart = TvSettingsMetrics.overscanStart

/**
 * Debounce before a focused rail row becomes the SELECTED one.
 *
 * Focus-follows-selection means holding DOWN through the rail would
 * otherwise rebuild the detail pane once per row. The same 150ms as the
 * tvOS rail (plan A3), so the two TV apps feel identical. DPAD_RIGHT
 * FLUSHES a pending selection before moving focus, so entering the pane
 * never lands on the previous row's content.
 */
private const val RailSelectDebounceMs = 150L

/**
 * Android TV Settings: a persistent rail of categories on the left, the
 * selected pane on the right.
 *
 * Focus contract, mirroring `GroupSidebarPanel` (the proven in-app TV rail):
 *  - focusing a rail row selects it after [RailSelectDebounceMs]
 *  - DPAD_RIGHT flushes that pending selection, then moves focus into the pane
 *  - Back with focus in the pane returns it to the rail rather than exiting
 *  - Back with focus on the rail falls through to the tab bar, unchanged
 */
@Composable
@OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)
fun SettingsTvRailHost(
    /**
     * Bumped by the screenshot deep link when it changes [selection] without a
     * push. The rail's own focus effect only fires on a push, so without this
     * a deep-linked pane would render with focus still on the tab pill.
     * 0 means "never", and is ignored.
     */
    focusPaneSignal: Int = 0,
    selection: SettingsRoute,
    onSelect: (SettingsRoute) -> Unit,
    pushed: SettingsRoute?,
    sections: List<SettingsSectionGroupSpec>,
    activePlaylistName: String?,
    /** Drives the Sync row's On / Off subtitle; see settingsSectionSubtitle. */
    syncEnabled: String,
    takeover: (SettingsRoute) -> Boolean,
    detail: @Composable (SettingsRoute) -> Unit,
) {
    // Retains each pane's own UI state (crucially its LazyColumn scroll
    // offset) while that pane is out of composition. The takeover below
    // REMOVES the whole rail+pane subtree, so without this the pane is rebuilt
    // from scratch on the way back and lands at the top: open Add More
    // Categories from the bottom of Appearance, press Back, and you are
    // returned to the Theme list having lost your place. Declared before the
    // early return so the holder itself survives the takeover.
    val paneStateHolder = rememberSaveableStateHolder()

    if (pushed != null && takeover(pushed)) {
        // Edit / Add-playlist / log viewer / category editors replace the whole
        // host, exactly as they do today, so all the TV keyboard and IME
        // plumbing on those screens is untouched.
        detail(pushed)
        return
    }

    val railFocus = remember { FocusRequester() }
    // Profiles: Manage Profiles -> Admin moves the rail to Playlists; once the
    // switch scrim drops, focus lands on that rail row (never a tab pill).
    val profileScrimReleased by com.aeriotv.android.core.profiles.ProfileSwitchFocus.released.collectAsState()
    androidx.compose.runtime.LaunchedEffect(profileScrimReleased) {
        if (!com.aeriotv.android.core.profiles.ProfileSwitchFocus.consume(com.aeriotv.android.core.profiles.ProfileSwitchFocus.Target.Rail)) return@LaunchedEffect
        kotlinx.coroutines.delay(150L)
        repeat(8) {
            runCatching { railFocus.requestFocus() }
            kotlinx.coroutines.delay(100L)
        }
        android.util.Log.i("AerioProfiles", "[PROFILE] focus restored to settings rail row ${encodeSettingsRoute(selection)}")
    }
    val detailFocus = remember { FocusRequester() }
    var railHasFocus by remember { mutableStateOf(false) }
    var detailHasFocus by remember { mutableStateOf(false) }
    val railRightScope = androidx.compose.runtime.rememberCoroutineScope()
    var hostHasFocus by remember { mutableStateOf(false) }
    var pending by remember { mutableStateOf<SettingsRoute?>(null) }
    // Bumped on EVERY rail focus. Keying the commit on the route alone missed
    // re-focusing the same route after the selection moved elsewhere without
    // touching `pending` (deep link, posture remap): the effect never
    // restarted, so the row read as selected while the pane kept the old page
    // (Player highlighted over the Live TV pane).
    var pendingSeq by remember { mutableStateOf(0) }
    // The effect outlives the composition it launched in; read the CURRENT
    // selection and callback when the debounce fires, not the launch-time ones.
    val currentSelection by androidx.compose.runtime.rememberUpdatedState(selection)
    val currentOnSelect by androidx.compose.runtime.rememberUpdatedState(onSelect)

    // Debounced commit. Each new focus restarts the timer and a fast scroll
    // through the rail commits only where it stops.
    androidx.compose.runtime.LaunchedEffect(pendingSeq) {
        val next = pending ?: return@LaunchedEffect
        kotlinx.coroutines.delay(RailSelectDebounceMs)
        // `pending` is cleared when the selection moves from outside the rail
        // (deep link); a commit launched before that must not undo it.
        if (pending == next && next != currentSelection) currentOnSelect(next)
    }
    // A selection that changed without the rail (deep link, posture remap)
    // makes any pending rail focus stale. Left in place, a later flush or
    // debounce re-applied it and the pane landed one page behind the link
    // (aeriotv://settings/livetv showed Playlists).
    androidx.compose.runtime.LaunchedEffect(selection) {
        if (pending != null && pending != selection) pending = null
    }
    val flushPending = {
        pending?.let { if (it != selection) onSelect(it) }
    }

    // A pane-level push (playlist detail, Manage Playlists, a section's own
    // sub-page) swaps the PANE's content while the rail stays on screen. Focus
    // has to follow it in, or Compose falls back to the first focusable in the
    // tree - the rail's top row - and the user is silently back on the rail
    // with a push they can no longer see. The next D-pad move then reads as a
    // rail selection and popToRoot() throws the push away. Takeovers are
    // excluded: they replace the whole host and bring their own focus.
    //
    // POPPING one is the mirror case, and it needs handling here too. In a
    // two-pane host MainScaffold's `subScreenKey` is null for a pane push AND
    // for its pop, so its focus pull never fires on either edge; without this,
    // Back left focus to Compose's fallback, which parked it on the top tab
    // bar's Live TV pill (observed on the Streamer 2026-08-05). Logan's call is
    // that Back returns to the SIDEBAR, so aim at `railFocus` - which is
    // attached to the SELECTED rail row, landing the user exactly where they
    // pushed from. Takeovers are excluded on this edge too: MainScaffold's
    // exiting-to-root branch already focuses them out correctly.
    var prevPushed by remember { mutableStateOf<SettingsRoute?>(null) }
    androidx.compose.runtime.LaunchedEffect(pushed) {
        val previous = prevPushed
        if (pushed != null && pushed != previous) {
            com.aeriotv.android.ui.tv.TvFocusTrace.settingsLifecycle("push", encodeSettingsRoute(pushed))
        }
        if (pushed == null && previous != null) {
            com.aeriotv.android.ui.tv.TvFocusTrace.settingsLifecycle("pop", encodeSettingsRoute(previous))
        }
        if (pushed != null && !takeover(pushed)) {
            com.aeriotv.android.ui.tv.TvFocusTrace.settingsRequest("detailFocus", "push", detailFocus)
        } else if (pushed == null && previous != null && !takeover(previous)) {
            com.aeriotv.android.ui.tv.TvFocusTrace.settingsRequest("railFocus", "pop", railFocus)
        }
        prevPushed = pushed
    }

    androidx.compose.runtime.LaunchedEffect(focusPaneSignal) {
        if (focusPaneSignal == 0) return@LaunchedEffect
        // One frame for the new pane content to compose before aiming at it.
        kotlinx.coroutines.delay(RailSelectDebounceMs)
        com.aeriotv.android.ui.tv.TvFocusTrace.settingsRequest("detailFocus", "deeplink", detailFocus)
    }

    // Back in the pane returns focus to the rail instead of leaving Settings.
    // Disabled while something is pushed so the nav stack's own handler pops
    // first, and while the rail already holds focus so Back reaches the tabs.
    // Two-step Back, the same as DVR / Movies / TV Shows (Logan 2026-10-04):
    // Back anywhere in the Settings page (rail or pane, nothing pushed) parks
    // focus on the Settings pill and the page stays; a second Back on the
    // pill reaches the scaffold's "Back goes to the home tab" rule.
    val requestTabPill = com.aeriotv.android.feature.main.LocalTvRequestCurrentTabPill.current
    androidx.activity.compose.BackHandler(enabled = com.aeriotv.android.feature.main.LocalTabIsActive.current && pushed == null && hostHasFocus && requestTabPill != null) {
        val landed = requestTabPill?.invoke() == true
        com.aeriotv.android.ui.tv.TvFocusTrace.key("Back", landed, "settings-to-tab-pill")
        if (!landed) com.aeriotv.android.ui.tv.TvFocusTrace.settingsRequest("railFocus", "back", railFocus)
    }

    Row(modifier = Modifier.fillMaxSize().onFocusChanged { hostHasFocus = it.hasFocus }) {
        SettingsTvRail(
            selection = selection,
            sections = sections,
            activePlaylistName = activePlaylistName,
            syncEnabled = syncEnabled,
            onFocusRoute = { pending = it; pendingSeq++ },
            onClickRoute = { route ->
                pending = route
                if (route != selection) onSelect(route)
                com.aeriotv.android.ui.tv.TvFocusTrace.settingsRequest("detailFocus", "rail click", detailFocus)
            },
            railFocus = railFocus,
            modifier = Modifier
                .width(TvSettingsMetrics.railColumnWidth)
                .onFocusChanged { railHasFocus = it.hasFocus }
                .onPreviewKeyEvent { event ->
                    val right = event.key == Key.DirectionRight &&
                        event.type == KeyEventType.KeyDown
                    if (right) {
                        // Apply the pending selection BEFORE crossing the
                        // boundary, or the pane the user just entered would
                        // still be showing the previously committed route.
                        val changed = pending != null && pending != selection
                        flushPending()
                        if (!changed) {
                            com.aeriotv.android.ui.tv.TvFocusTrace.settingsRequest("detailFocus", "rail right", detailFocus)
                        } else {
                            // The pane is about to recompose with the new page:
                            // aiming now would land on the OLD page's row, which
                            // is then disposed and focus falls to the tab pill.
                            // Aim after the new page has composed, and retry
                            // until focus is inside the pane.
                            railRightScope.launch {
                                repeat(10) { i ->
                                    kotlinx.coroutines.delay(if (i == 0) 64L else 50L)
                                    if (detailHasFocus) return@launch
                                    com.aeriotv.android.ui.tv.TvFocusTrace.settingsRequest("detailFocus", "rail right (after select, try ${i + 1})", detailFocus)
                                }
                            }
                        }
                        true
                    } else {
                        false
                    }
                },
        )
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxHeight()
                // Apple TV's detail column (TvSettingsMetrics.paneInset*).
                .padding(start = TvSettingsMetrics.paneInsetStart, top = TvSettingsMetrics.paneInsetTop, end = TvSettingsMetrics.paneInsetEnd)
                .focusRequester(detailFocus)
                .onFocusChanged { detailHasFocus = it.hasFocus }
                // Left out of any page lands on the SELECTED rail row (the
                // geometric search picked whichever row was level with the
                // focused pane row, one row off).
                .focusProperties {
                    exit = { dir ->
                        if (dir == androidx.compose.ui.focus.FocusDirection.Left) {
                            android.util.Log.i("AerioFocus", "[SETTINGS] pane left -> rail row ${encodeSettingsRoute(selection)}")
                            railFocus
                        } else {
                            FocusRequester.Default
                        }
                    }
                }
                .focusGroup(),
        ) {
            if (pushed != null) {
                CompositionLocalProvider(
                    com.aeriotv.android.ui.settings.LocalSettingsTracePage provides encodeSettingsRoute(pushed),
                ) { detail(pushed) }
            } else if (selection is SettingsRoute.Root) {
                // Nothing picked yet (fresh TV host): a quiet placeholder until
                // the user moves into the rail. Focusing a row selects it.
                SettingsPanePlaceholder()
            } else {
                // Plan B5: a short crossfade on pane swaps, so walking the rail
                // does not hard-cut the whole right half of the screen. Content
                // only; explicitly NOT a shared-element transition.
                Crossfade(
                    targetState = selection,
                    animationSpec = tween(SettingsPaneCrossfadeMs),
                    label = "settingsPane",
                ) { paneRoute ->
                    // Keyed per pane so each section keeps its OWN scroll
                    // offset; switching rail rows still starts at the top.
                    paneStateHolder.SaveableStateProvider(encodeSettingsRoute(paneRoute)) {
                        CompositionLocalProvider(
                            LocalSettingsInPane provides true,
                            com.aeriotv.android.ui.settings.LocalSettingsTracePage provides encodeSettingsRoute(paneRoute),
                        ) {
                            detail(paneRoute)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SettingsTvRail(
    selection: SettingsRoute,
    sections: List<SettingsSectionGroupSpec>,
    activePlaylistName: String?,
    syncEnabled: String,
    onFocusRoute: (SettingsRoute) -> Unit,
    onClickRoute: (SettingsRoute) -> Unit,
    railFocus: FocusRequester,
    modifier: Modifier = Modifier,
) {
    // Flatten to one list so the selected index (for initial scroll + focus) is
    // a simple lookup rather than a per-section calculation. About arrives from
    // the closing section group like any other row.
    val railRole by com.aeriotv.android.core.profiles.ProfileRoles.active.collectAsState()
    val railChild = railRole == com.aeriotv.android.core.profiles.ProfileRole.Child
    val rows = remember(sections, activePlaylistName, syncEnabled, railChild) {
        buildList {
            add(Triple(SettingsRoute.Search as SettingsRoute, "Search", null as String?))
            // Phase 2b: a Child has no Playlists row; Manage Profiles closes the rail.
            if (!railChild) add(Triple(SettingsRoute.Playlists as SettingsRoute, "Playlists", activePlaylistName))
            sections.forEach { group ->
                group.sections.forEach { section ->
                    add(
                        Triple(
                            SettingsRoute.Section(section),
                            section.title,
                            settingsSectionSubtitle(section, syncEnabled, isTv = true),
                        ),
                    )
                }
            }
            if (railChild) add(Triple(SettingsRoute.ManageProfiles as SettingsRoute, "Manage Profiles", com.aeriotv.android.core.profiles.PinCopy.MANAGE_PROFILES_ROW))
        }
    }
    val selectedIndex = rows.indexOfFirst { it.first == selection }.coerceAtLeast(0)
    val listState = androidx.compose.foundation.lazy.rememberLazyListState()
    androidx.compose.runtime.LaunchedEffect(Unit) {
        // Keep the selected row in view. Focus is NOT pulled here any more
        // (Logan 2026-09-03): landing on the Settings pill used to yank focus
        // into the rail, which selected Playlists. Down from the pill lands
        // on the rail through the tab-entry contract below.
        runCatching { listState.scrollToItem(selectedIndex) }
    }
    val tabEntry = com.aeriotv.android.feature.main.LocalTvTabEntryFocus.current
    // Published only while Settings is the ACTIVE tab: Settings composes warm
    // after a cold launch, and an unconditional publish replaced the landing
    // tab's entry, so Down from that tab's pill requested the hidden rail
    // (Streamer 2026-10-04, DVR landing: [SETTINGS] rail focus on Down).
    val railTabActive = com.aeriotv.android.feature.main.LocalTabIsActive.current
    androidx.compose.runtime.DisposableEffect(railFocus, railTabActive) {
        if (railTabActive) tabEntry.value = railFocus
        onDispose { if (tabEntry.value === railFocus) tabEntry.value = null }
    }
    // Read through rememberUpdatedState so the focus callback sees the live
    // value: a GMS or other overlay activity takes the window, Compose parks
    // focus on the first rail row, and that gain must not become a selection.
    val windowFocused = androidx.compose.runtime.rememberUpdatedState(
        androidx.compose.ui.platform.LocalWindowInfo.current.isWindowFocused,
    )
    // Apple TV's rail geometry (08c1be8, TvSettingsMetrics): the first row's
    // top rests at y 98.5 dp on screen, level with the detail card's top,
    // and 12 rows fit above the bottom safe edge, so the rail never scrolls
    // at the default text size. The column's top is measured on screen; the
    // offset to the resting top sits OUTSIDE the list, so a rail that does
    // scroll (a large system font scale) clips there, never in the tab bar's
    // band, with 1 dp inside the clip for the focus ring.
    val density = androidx.compose.ui.platform.LocalDensity.current
    var columnTopDp by remember { mutableStateOf<Float?>(null) }
    val restingOffset = columnTopDp?.let {
        (TvSettingsMetrics.railRestingTop.value - it - TvSettingsMetrics.railRingRoom.value).coerceAtLeast(0f).dp
    } ?: 0.dp
    LazyColumn(
        state = listState,
        modifier = modifier
            .fillMaxHeight()
            .onGloballyPositioned { c ->
                if (columnTopDp == null) columnTopDp = with(density) { c.positionInWindow().y.toDp().value }
            }
            .padding(top = restingOffset),
        contentPadding = PaddingValues(
            start = TvSettingsMetrics.railRowStart,
            end = TvSettingsMetrics.railTrailing,
            top = TvSettingsMetrics.railRingRoom,
            bottom = TvSettingsMetrics.railRingRoom,
        ),
        verticalArrangement = Arrangement.spacedBy(TvSettingsMetrics.railRowGap),
    ) {
        itemsIndexed(rows, key = { _, row -> encodeSettingsRoute(row.first) }) { index, row ->
            val (route, title, subtitle) = row
            // onFocusChanged re-reports the CURRENT state whenever the row's
            // modifier chain changes (the railFocus requester moves to the
            // newly selected row on a deep link). Counting only real focus
            // GAINS keeps that echo from queuing the old row as a selection.
            var wasFocused by remember { mutableStateOf(false) }
            SettingsNavRow(
                title = title,
                subtitle = subtitle,
                icon = tvRailIcon(route),
                railIconGlyph = tvRailIconBox(route),
                // tvOS tints: DVR's record.circle red, Developer's ladybug the
                // secondary accent, every other glyph the accent.
                iconTint = when (route) {
                    SettingsRoute.Section(SettingsSection.DvrSettings) -> TvDvrRecordRed
                    SettingsRoute.Section(SettingsSection.Developer) -> MaterialTheme.colorScheme.secondary
                    else -> null
                },
                onClick = { onClickRoute(route) },
                selected = route == selection,
                trailingChevron = false,
                flat = true,
                railMinHeight = TvSettingsMetrics.railRowHeight,
                modifier = Modifier
                    .onFocusChanged {
                        if (it.isFocused && !wasFocused) {
                            val key = encodeSettingsRoute(route)
                            if (!windowFocused.value) {
                                // An overlay activity (GMS account picker,
                                // consent) took the window and Compose's
                                // fallback parked focus here. Never commit
                                // that as a rail selection.
                                com.aeriotv.android.ui.tv.TvFocusTrace.settings(
                                    "rail focus ignored (window unfocused) row=$key",
                                )
                            } else {
                                com.aeriotv.android.ui.tv.TvFocusTrace.settings("rail focus row=$key")
                                com.aeriotv.android.ui.tv.TvFocusTrace.settingsRailFocused(key)
                                onFocusRoute(route)
                            }
                        }
                        wasFocused = it.isFocused
                    }
                    .then(
                        if (index == selectedIndex) Modifier.focusRequester(railFocus)
                        else Modifier,
                    ),
            )
        }
    }
}

/**
 * The Apple TV rail's filled SF Symbols, as Material equivalents
 * (SettingsView.swift allTVRailItems): rectangle.stack.fill, tv.fill,
 * play.rectangle.fill, film.fill, record.circle, paintbrush.fill, switch.2,
 * av.remote, icloud.fill, ladybug.fill, info.circle.fill.
 */
private fun tvRailIcon(route: SettingsRoute): androidx.compose.ui.graphics.vector.ImageVector = when (route) {
    SettingsRoute.Playlists -> Icons.Filled.Layers
    SettingsRoute.Section(SettingsSection.LiveTV) -> Icons.Filled.Tv
    SettingsRoute.Section(SettingsSection.Player) -> Icons.Filled.SmartDisplay
    SettingsRoute.Section(SettingsSection.MoviesAndTvShows) -> Icons.Filled.LocalMovies
    SettingsRoute.Section(SettingsSection.DvrSettings) -> Icons.Outlined.RadioButtonChecked
    SettingsRoute.Section(SettingsSection.Appearance) -> Icons.Filled.Brush
    SettingsRoute.Section(SettingsSection.General) -> Icons.Filled.ToggleOn
    SettingsRoute.Section(SettingsSection.RemoteControl) -> Icons.Filled.SettingsRemote
    SettingsRoute.Section(SettingsSection.Sync) -> Icons.Filled.Cloud
    SettingsRoute.Section(SettingsSection.AppUpdates) -> Icons.Filled.SystemUpdate
    SettingsRoute.Section(SettingsSection.Developer) -> Icons.Filled.BugReport
    SettingsRoute.Section(SettingsSection.About), SettingsRoute.About -> Icons.Filled.Info
    SettingsRoute.ManageProfiles -> Icons.Filled.ManageAccounts
    SettingsRoute.Search -> Icons.Filled.Search
    else -> settingsRouteIcon(route)
}

/**
 * Each rail glyph's box, so the drawn glyph is Apple TV's size (measured on
 * the Apple TV, settings-compare/atv4, 2026-11-13: tv.fill 15 dp wide,
 * film.fill 14, info.circle.fill 12.2 across...). Material icons pad their
 * glyphs differently, so one box size drew them about two-thirds as large
 * on the Streamer; each box here scales its glyph's larger side to Apple's.
 */
private fun tvRailIconBox(route: SettingsRoute): androidx.compose.ui.unit.TextUnit = when (route) {
    SettingsRoute.Playlists -> 17.7.sp
    SettingsRoute.Section(SettingsSection.LiveTV) -> 16.0.sp
    SettingsRoute.Section(SettingsSection.Player) -> 17.5.sp
    SettingsRoute.Section(SettingsSection.MoviesAndTvShows) -> 19.2.sp
    SettingsRoute.Section(SettingsSection.DvrSettings) -> 15.3.sp
    SettingsRoute.Section(SettingsSection.Appearance) -> 18.6.sp
    SettingsRoute.Section(SettingsSection.General) -> 14.4.sp
    SettingsRoute.Section(SettingsSection.RemoteControl) -> 14.6.sp
    SettingsRoute.Section(SettingsSection.Sync) -> 14.9.sp
    SettingsRoute.Section(SettingsSection.Developer) -> 19.2.sp
    SettingsRoute.Section(SettingsSection.About), SettingsRoute.About -> 15.3.sp
    else -> 16.0.sp
}

/** The system red Apple uses for the tvOS DVR rail glyph (UIColor.systemRed, dark). */
private val TvDvrRecordRed = androidx.compose.ui.graphics.Color(0xFFFF453A)

/** Rail/sidebar glyph for a route. Sections carry their own. */
private fun settingsRouteIcon(route: SettingsRoute) = when (route) {
    // tvOS record.circle: a ring around a dot. FiberManualRecord (the phone
    // glyph) is only the dot.
    SettingsRoute.Section(SettingsSection.DvrSettings) -> Icons.Outlined.RadioButtonChecked
    is SettingsRoute.Section -> route.section.icon
    is SettingsRoute.About -> Icons.Outlined.Info
    is SettingsRoute.ManageProfiles -> Icons.Outlined.ManageAccounts
    else -> Icons.AutoMirrored.Filled.List
}

/** Right pane before any rail row is picked. */
@Composable
private fun SettingsPanePlaceholder() {
    Box(modifier = Modifier.fillMaxSize(), contentAlignment = androidx.compose.ui.Alignment.Center) {
        androidx.compose.material3.Text(
            text = "Select a setting",
            style = androidx.compose.material3.MaterialTheme.typography.titleMedium,
            color = androidx.compose.material3.MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}
