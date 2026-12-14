package com.aeriotv.android.feature.livetv

import com.aeriotv.android.ui.scale.subtext
import com.aeriotv.android.ui.theme.textAccent
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable

import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.foundation.shape.CircleShape
import com.aeriotv.android.feature.playlist.PlaylistViewModel
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CalendarMonth
import androidx.compose.material.icons.filled.FiberSmartRecord
import androidx.compose.material.icons.filled.SwapVert
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.ViewList
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material.icons.outlined.ViewSidebar
import com.aeriotv.android.ui.scale.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import com.aeriotv.android.ui.tv.tvFocusScale
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.aeriotv.android.core.data.ChannelCollection
import com.aeriotv.android.feature.playlist.SortMode

/**
 * GH #57 (Logan 2026-08-10): the TV Guide's round Manage Groups control.
 *
 * The TV guide cleanup stripped the leading control circles off the guide's
 * pill row, and the comment left behind said Manage Groups stayed reachable
 * from the List view's Tune circle. That is a view switch to reach a setting
 * about the view you are already in, and for anyone whose default Live TV
 * view is the Guide the feature simply looks absent. Logan's placement: a
 * round button AFTER the last group when pills are showing, and beside the
 * "Groups" header in sidebar mode.
 *
 * Styled off the guide's own TV pill (30dp tall, soft surfaceVariant fill, a
 * 2dp white focus ring - the same ring a programme cell draws) rather than
 * the phone circle, so it reads as part of the pill row instead of a
 * Material chip dropped into it.
 */
@Composable
internal fun TvManageGroupsCircle(
    hiddenGroupsCount: Int,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    // tvOS TVManageGroupsButtonStyle (ManageGroupsSheet.swift): a 30 pt
    // accent glyph with 7 pt padding on the elevated fill, white glyph +
    // accent 2 pt ring + 1.05 scale on focus, 0.85 alpha at rest. Halved.
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    val colors = MaterialTheme.colorScheme
    Box(
        modifier = modifier
            .alpha(if (focused) 1f else 0.85f)
            .tvFocusScale(focused, focusedScale = 1.05f)
            .size(22.dp)
            .clip(CircleShape)
            .background(colors.surfaceVariant)
            .border(2.dp, if (focused) colors.primary else Color.Transparent, CircleShape)
            .clickable(interactionSource = interaction, indication = null, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = Icons.Outlined.Tune,
            contentDescription = if (hiddenGroupsCount == 0) "Manage groups"
            else "Manage groups ($hiddenGroupsCount hidden)",
            tint = if (focused) Color.White else colors.primary,
            modifier = Modifier.size(14.dp),
        )
        if (hiddenGroupsCount > 0) {
            Box(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(top = 1.dp, end = 1.dp)
                    .size(5.dp)
                    .clip(CircleShape)
                    .background(Color(0xFFFFA502)),
            )
        }
    }
}

/**
 * Keep Recent Channels Live: TV pill-row indicator circle, shown only
 * while background channel buffers exist. Same 30dp capsule + focus-ring
 * treatment as [TvManageGroupsCircle] so it reads as part of the row.
 */
@Composable
internal fun TvRetainedChannelsCircle(
    count: Int,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    com.aeriotv.android.ui.tv.TvActionCircle(
        icon = Icons.Filled.FiberSmartRecord,
        contentDescription = "$count channels kept live",
        onClick = onClick,
        modifier = modifier,
        accentGlyph = true,
    )
}

/**
 * Centered "Live TV" title bar whose trailing actions SHRINK on narrow
 * screens so the title stays truly screen-centered (user report: on the
 * Fold's cover display the title sat left of center). Material's
 * CenterAlignedTopAppBar cannot do this: with an empty leading slot and
 * three or four default 48dp actions it squeezes the title box and the
 * text re-aligns toward the leading edge. Here the title is absolutely
 * centered in the bar and the action cluster sizes itself to whatever
 * width is left BESIDE the centered title: 48dp buttons where they fit,
 * scaling down to a 32dp floor, stepping the title from titleLarge down
 * to titleMedium before accepting a tight fit. Measured with
 * TextMeasurer, so the math follows font scale too.
 *
 * [actions] receives the resolved per-button and glyph sizes; build each
 * action as `IconButton(modifier = Modifier.size(buttonSize)) {
 * Icon(modifier = Modifier.size(iconSize)) }` so the whole cluster obeys
 * the fit.
 */
@Composable
fun LiveTvTopBar(
    actionCount: Int,
    modifier: Modifier = Modifier,
    actions: @Composable (buttonSize: Dp, iconSize: Dp) -> Unit,
) {
    BoxWithConstraints(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .background(MaterialTheme.colorScheme.background),
    ) {
        val textMeasurer = rememberTextMeasurer()
        val density = LocalDensity.current
        val titleLarge = MaterialTheme.typography.titleLarge
        val titleMedium = MaterialTheme.typography.titleMedium
        val barWidth = maxWidth
        val fit = remember(barWidth, actionCount, titleLarge, titleMedium, density) {
            fun tryFit(style: TextStyle): Pair<TextStyle, Dp>? {
                val titleWidth = with(density) {
                    textMeasurer.measure(
                        text = "Live TV",
                        style = style.copy(fontWeight = FontWeight.Bold),
                    ).size.width.toDp()
                }
                // Space beside the centered title on ONE side, minus a small
                // breathing gap so icons never kiss the text.
                val side = (barWidth - titleWidth) / 2 - 8.dp
                if (actionCount == 0) return style to 48.dp
                val perAction = side / actionCount
                return when {
                    perAction >= 48.dp -> style to 48.dp
                    perAction >= 32.dp -> style to perAction
                    else -> null
                }
            }
            tryFit(titleLarge) ?: tryFit(titleMedium) ?: (titleMedium to 32.dp)
        }
        val (titleStyle, buttonSize) = fit
        val iconSize = (buttonSize - 14.dp).coerceIn(18.dp, 24.dp)
        Text(
            text = "Live TV",
            style = titleStyle,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.onBackground,
            modifier = Modifier.align(Alignment.Center),
        )
        Row(
            modifier = Modifier
                .align(Alignment.CenterEnd)
                .padding(end = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            actions(buttonSize, iconSize)
        }
    }
}

/**
 * Phone filter + group-pills row shared by the List and Guide views so the
 * two render pixel-identically (user reports: first the pill shape, then a
 * positional shift when toggling views). Geometry is the List view's
 * original: one 56dp LazyRow, 16dp/8dp content padding, 8dp item spacing,
 * with the Manage Groups circle scrolling as the first item. Phone-only;
 * both TV paths keep their own tvOS-style rows.
 */
@Composable
fun LiveTvPillsRow(
    groups: List<String>,
    selectedGroup: String,
    onSelectGroup: (String) -> Unit,
    collections: List<ChannelCollection>,
    hiddenGroupsCount: Int,
    onManageGroups: () -> Unit,
    collectionPillItem: @Composable (ChannelCollection) -> Unit,
) {
    val pillListState = rememberLazyListState()
    // GH #55 polish: whenever the selection changes (pill tap OR a list
    // group-swipe), glide the row so the selected pill sits about a third
    // in from the left edge - the pills visibly follow the swipe.
    LaunchedEffect(selectedGroup, groups, collections) {
        val idx = groups.indexOf(selectedGroup)
        if (idx >= 0) {
            val item = 1 +
                collections.count { it.placement == ChannelCollection.PLACEMENT_BEGINNING } +
                idx
            val viewport = pillListState.layoutInfo.viewportEndOffset
            pillListState.animateScrollToItem(item, scrollOffset = -(viewport / 3))
        }
    }
    LazyRow(
        state = pillListState,
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (!com.aeriotv.android.core.profiles.ProfileRoles.isChild()) item {
            Box(
                modifier = Modifier
                    .size(36.dp)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f))
                    .clickable(onClick = onManageGroups),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Outlined.Tune,
                    contentDescription = if (hiddenGroupsCount == 0) "Manage groups"
                    else "Manage groups ($hiddenGroupsCount hidden)",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(18.dp),
                )
                // iOS parity: warning dot flags that at least one group is
                // hidden (ManageGroupsSheet.swift's ManageGroupsButton).
                if (hiddenGroupsCount > 0) {
                    Box(
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .padding(top = 6.dp, end = 6.dp)
                            .size(8.dp)
                            .clip(CircleShape)
                            .background(Color(0xFFFFA502)),
                    )
                }
            }
        }
        // #45: collection pills join the group row -- placement "beginning"
        // renders before All, "end" after the last group.
        items(
            collections.filter { it.placement == ChannelCollection.PLACEMENT_BEGINNING },
            key = { "coll_${it.id}" },
            contentType = { "collection" },
        ) { c -> collectionPillItem(c) }
        items(groups, key = { "grp_$it" }, contentType = { "group" }) { group ->
            FilterChip(
                selected = selectedGroup == group,
                onClick = { onSelectGroup(group) },
                label = { Text(groupSidebarLabel(group), style = MaterialTheme.typography.labelLarge) },
                shape = CircleShape,
                colors = FilterChipDefaults.filterChipColors(
                    containerColor = Color.Transparent,
                    labelColor = MaterialTheme.colorScheme.onSurfaceVariant,
                    selectedContainerColor = MaterialTheme.colorScheme.primary,
                    selectedLabelColor = MaterialTheme.colorScheme.onPrimary,
                ),
                border = FilterChipDefaults.filterChipBorder(
                    enabled = true,
                    selected = selectedGroup == group,
                ),
            )
        }
        items(
            collections.filter { it.placement != ChannelCollection.PLACEMENT_BEGINNING },
            key = { "coll_${it.id}" },
            contentType = { "collection" },
        ) { c -> collectionPillItem(c) }
    }
}

/**
 * Phone header button (Apple `phoneCircle`, ChannelListView.swift:822-829):
 * a 38dp circle filled with onBackground at 8% and an 18dp glyph (the 17pt
 * semibold SF symbol). [badgeCount] draws the hidden-groups count pill at the
 * top-trailing corner the way the Manage Groups control does on iOS.
 */
@Composable
fun LiveTvPhoneCircle(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    contentDescription: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    active: Boolean = false,
    badgeCount: Int = 0,
) {
    Box(
        modifier = modifier
            .size(38.dp)
            .clip(CircleShape)
            .background(
                if (active) MaterialTheme.colorScheme.primary
                else MaterialTheme.colorScheme.onBackground.copy(alpha = 0.08f),
            )
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = contentDescription,
            tint = if (active) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onBackground,
            modifier = Modifier.size(18.dp),
        )
        if (badgeCount > 0) {
            Text(
                text = badgeCount.toString(),
                fontSize = 9.sp,
                fontWeight = FontWeight.Bold,
                color = Color.White,
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .offset(x = 4.dp, y = (-4).dp)
                    .clip(CircleShape)
                    .background(Color(0xFFFFA502))
                    .padding(horizontal = 4.dp, vertical = 1.dp),
            )
        }
    }
}

/**
 * Phone header row (Apple `phoneHeaderRow`, ChannelListView.swift:755-820,
 * Logan 2026-09-05 mockup "Phone - Live TV"). No title bar above it: the tab
 * bar already says where we are. Left to right: the groups control (drawer
 * button in sidebar mode, Manage Groups in pills mode), then either the pill
 * strip or the active group name + channel count, then ONE overflow button.
 * 16dp horizontal / 6dp vertical padding, 8dp gaps.
 *
 * The trailing actions (Search, Sort, Jump to day, List / Guide) used to be
 * three or four circles side by side, which ate so much of the row that the
 * pill strip was clipped to about one and a half pills and the second pill
 * read as "Loca..." under the Search button (user report 2026-09-13). They now
 * collapse behind a single three-dot circle WHENEVER THE PILLS ARE SHOWING, so
 * the pills get that width back; tapping it expands the circles back in place
 * (they are not a dropdown), and any other tap in the header collapses them.
 * With no pills to compete with (sidebar mode) the circles are simply inline
 * and there is no three-dot at all.
 * The pill strip is still CLIPPED so it never runs under the trailing buttons.
 * Shared by the List and the Guide so the two views match exactly.
 */
@Composable
fun LiveTvPhoneHeaderRow(
    sidebarMode: Boolean,
    activeGroupLabel: String,
    channelCount: Int,
    onOpenGroups: () -> Unit,
    hiddenGroupsCount: Int,
    onManageGroups: () -> Unit,
    showPills: Boolean,
    groups: List<String>,
    selectedGroup: String,
    onSelectGroup: (String) -> Unit,
    /** Per-playlist default group token; blank means All Channels is the
     *  effective default. The pinned pill is the only indicator. */
    defaultToken: String = "",
    /** Long press on a pill sets it as the default, or clears the default
     *  when it is already the pinned one (Logan 2026-09-17: no menu). */
    onSetDefault: ((String) -> Unit)? = null,
    collections: List<ChannelCollection>,
    collectionPillItem: @Composable (ChannelCollection) -> Unit,
    searchActive: Boolean,
    onToggleSearch: () -> Unit,
    sortMode: SortMode,
    onSortModeChange: (SortMode) -> Unit,
    modifier: Modifier = Modifier,
    /** Guide only: opens the jump-to-day sheet. Null hides the menu item. */
    onJumpToDay: (() -> Unit)? = null,
    canToggleViewMode: Boolean,
    showingGuide: Boolean,
    onToggleViewMode: () -> Unit,
) {
    // The three-dot only exists when the pills are competing for the row.
    val collapsible = !sidebarMode && showPills
    var actionsExpanded by remember { mutableStateOf(false) }
    if (!collapsible && actionsExpanded) actionsExpanded = false
    // Tablets: the docked corner mini sits over the header's trailing end;
    // shift the action circles left of it with the mini's own spring (iPad
    // parity). Always 0 on phones and TV.
    val miniReserve by androidx.compose.animation.core.animateDpAsState(
        targetValue = com.aeriotv.android.feature.player.PhoneMiniChrome
            .tabletHeaderReserveDp.floatValue.dp,
        animationSpec = com.aeriotv.android.feature.player.PhoneMiniChrome.frameSpring(),
        label = "miniHeaderReserve",
    )
    Row(
        modifier = modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.background)
            .padding(start = 16.dp, end = 16.dp + miniReserve, top = 6.dp, bottom = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (sidebarMode) {
            LiveTvPhoneCircle(
                icon = Icons.Outlined.ViewSidebar,
                contentDescription = "Channel Groups",
                onClick = onOpenGroups,
            )
            // Name takes all the leftover width (a sibling spacer used to
            // split it in half and ellipsised "All Channels" at "All Cha").
            Row(
                modifier = Modifier.weight(1f),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = activeGroupLabel,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onBackground,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                Text(
                    text = channelCount.toString(),
                    style = MaterialTheme.typography.labelSmall.subtext(),
                    color = MaterialTheme.colorScheme.tertiary,
                    maxLines = 1,
                )
            }
        } else {
            if (!com.aeriotv.android.feature.settings.rememberIsChildProfile()) LiveTvPhoneCircle(
                icon = Icons.Outlined.Tune,
                contentDescription = if (hiddenGroupsCount == 0) "Manage groups"
                else "Manage groups ($hiddenGroupsCount hidden)",
                onClick = { actionsExpanded = false; onManageGroups() },
                badgeCount = hiddenGroupsCount,
            )
            if (showPills) {
                LiveTvHeaderPillStrip(
                    groups = groups,
                    selectedGroup = selectedGroup,
                    onSelectGroup = { actionsExpanded = false; onSelectGroup(it) },
                    defaultToken = defaultToken,
                    onSetDefault = onSetDefault,
                    collections = collections,
                    collectionPillItem = collectionPillItem,
                    modifier = Modifier.weight(1f).clipToBounds(),
                )
            } else {
                Spacer(Modifier.weight(1f).widthIn(min = 4.dp))
            }
        }
        if (collapsible) {
            // Pills are showing, so the row cannot afford four circles. The
            // three-dot EXPANDS IN PLACE into them (no dropdown), and any tap
            // in the header collapses it again.
            if (actionsExpanded) {
                LiveTvHeaderActions(
                    searchActive = searchActive,
                    onToggleSearch = onToggleSearch,
                    sortMode = sortMode,
                    onSortModeChange = onSortModeChange,
                    onJumpToDay = onJumpToDay,
                    canToggleViewMode = canToggleViewMode,
                    showingGuide = showingGuide,
                    onToggleViewMode = onToggleViewMode,
                    onActionTaken = { actionsExpanded = false },
                )
            }
            LiveTvPhoneCircle(
                icon = Icons.Filled.MoreVert,
                contentDescription = if (actionsExpanded) "Hide options" else "More options",
                onClick = { actionsExpanded = !actionsExpanded },
                active = actionsExpanded,
            )
        } else {
            // Sidebar mode (and any other pill-less header): the row has the
            // width for the original inline circles, so no three-dot at all.
            LiveTvHeaderActions(
                searchActive = searchActive,
                onToggleSearch = onToggleSearch,
                sortMode = sortMode,
                onSortModeChange = onSortModeChange,
                onJumpToDay = onJumpToDay,
                canToggleViewMode = canToggleViewMode,
                showingGuide = showingGuide,
                onToggleViewMode = onToggleViewMode,
                onActionTaken = {},
            )
        }
        // Profiles: avatar switcher, drawn only when the active Dispatcharr
        // playlist has 2+ profiles (renders nothing otherwise).
        com.aeriotv.android.feature.settings.ProfileSwitcherButton()
    }
}

/**
 * The phone header's trailing action circles: Search, Sort, Jump to day and
 * the List / Guide toggle, laid out inline.
 *
 * These are the circles the header always had. When the group pills are
 * showing they are hidden behind a three-dot circle that reveals them in
 * place (no dropdown); [onActionTaken] is what collapses that back. Sort
 * still opens its own small menu, checkmarking the active mode exactly as the
 * old standalone sort menu did.
 */
@Composable
private fun LiveTvHeaderActions(
    searchActive: Boolean,
    onToggleSearch: () -> Unit,
    sortMode: SortMode,
    onSortModeChange: (SortMode) -> Unit,
    onJumpToDay: (() -> Unit)?,
    canToggleViewMode: Boolean,
    showingGuide: Boolean,
    onToggleViewMode: () -> Unit,
    onActionTaken: () -> Unit,
) {
    var sortOpen by remember { mutableStateOf(false) }
    LiveTvPhoneCircle(
        icon = Icons.Outlined.Search,
        contentDescription = if (searchActive) "Close search" else "Search",
        onClick = { onActionTaken(); onToggleSearch() },
        active = searchActive,
    )
    Box {
        LiveTvPhoneCircle(
            icon = Icons.Filled.SwapVert,
            contentDescription = "Sort: ${sortMode.label}",
            onClick = { sortOpen = true },
            active = sortOpen,
        )
        DropdownMenu(
            expanded = sortOpen,
            onDismissRequest = { sortOpen = false },
            containerColor = MaterialTheme.colorScheme.surface,
        ) {
            SortMode.entries.forEach { mode ->
                DropdownMenuItem(
                    leadingIcon = if (mode == sortMode) {
                        {
                            Icon(
                                imageVector = Icons.Filled.Check,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                            )
                        }
                    } else null,
                    text = {
                        Text(
                            text = mode.label,
                            color = if (mode == sortMode) MaterialTheme.colorScheme.textAccent
                            else MaterialTheme.colorScheme.onSurface,
                            fontWeight = if (mode == sortMode) FontWeight.SemiBold
                            else FontWeight.Normal,
                        )
                    },
                    onClick = { sortOpen = false; onActionTaken(); onSortModeChange(mode) },
                )
            }
        }
    }
    // Jump to day lives on the clock long press; a separate calendar
    // button here duplicated it (Logan 2026-09-16).
    if (canToggleViewMode) {
        LiveTvPhoneCircle(
            icon = if (showingGuide) Icons.Filled.ViewList else Icons.Filled.CalendarMonth,
            contentDescription = if (showingGuide) "Show List" else "Show Guide",
            onClick = { onActionTaken(); onToggleViewMode() },
        )
    }
}

/**
 * The group pills inside the phone header (Apple `groupFilterBar` clipped
 * into `phoneHeaderRow`). Same capsules as [LiveTvPillsRow] minus the Manage
 * Groups circle (that is the header's own leading button) and minus the
 * 56dp band: the strip is exactly as tall as the header buttons.
 */
@Composable
private fun LiveTvHeaderPillStrip(
    groups: List<String>,
    selectedGroup: String,
    onSelectGroup: (String) -> Unit,
    defaultToken: String,
    onSetDefault: ((String) -> Unit)?,
    collections: List<ChannelCollection>,
    collectionPillItem: @Composable (ChannelCollection) -> Unit,
    modifier: Modifier = Modifier,
) {
    val pillListState = rememberLazyListState()
    LaunchedEffect(selectedGroup, groups, collections) {
        val idx = groups.indexOf(selectedGroup)
        if (idx >= 0) {
            val item = collections.count { it.placement == ChannelCollection.PLACEMENT_BEGINNING } + idx
            val viewport = pillListState.layoutInfo.viewportEndOffset
            pillListState.animateScrollToItem(item, scrollOffset = -(viewport / 3))
        }
    }
    LazyRow(
        state = pillListState,
        modifier = modifier.heightIn(min = 38.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        items(
            collections.filter { it.placement == ChannelCollection.PLACEMENT_BEGINNING },
            key = { "coll_${it.id}" },
            contentType = { "collection" },
        ) { c -> collectionPillItem(c) }
        items(groups, key = { "grp_$it" }, contentType = { "group" }) { group ->
            val isDefault = group == defaultToken ||
                (group == PlaylistViewModel.ALL_GROUPS && defaultToken.isBlank())
            Box {
                FilterChip(
                    selected = selectedGroup == group,
                    onClick = { onSelectGroup(group) },
                    label = {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Text(groupSidebarLabel(group), style = MaterialTheme.typography.labelLarge)
                            // Thumbtack on the default group, same 11dp
                            // tertiary mark the phone drawer draws.
                            if (isDefault) {
                                Icon(
                                    imageVector = Icons.Filled.PushPin,
                                    contentDescription = "Default group",
                                    tint = MaterialTheme.colorScheme.tertiary,
                                    modifier = Modifier.size(11.dp),
                                )
                            }
                        }
                    },
                    shape = CircleShape,
                    colors = FilterChipDefaults.filterChipColors(
                        containerColor = Color.Transparent,
                        labelColor = MaterialTheme.colorScheme.onSurfaceVariant,
                        selectedContainerColor = MaterialTheme.colorScheme.primary,
                        selectedLabelColor = MaterialTheme.colorScheme.onPrimary,
                    ),
                    border = FilterChipDefaults.filterChipBorder(
                        enabled = true,
                        selected = selectedGroup == group,
                    ),
                )
                // FilterChip has no long-press hook, so an overlay exactly
                // the size of the pill takes both gestures: tap selects the
                // group, hold sets or clears the default.
                if (onSetDefault != null) {
                    Box(
                        modifier = Modifier
                            .matchParentSize()
                            .clip(CircleShape)
                            .combinedClickable(
                                onClick = { onSelectGroup(group) },
                                onLongClick = { onSetDefault(group) },
                            ),
                    )
                }
            }
        }
        items(
            collections.filter { it.placement != ChannelCollection.PLACEMENT_BEGINNING },
            key = { "coll_${it.id}" },
            contentType = { "collection" },
        ) { c -> collectionPillItem(c) }
    }
}
