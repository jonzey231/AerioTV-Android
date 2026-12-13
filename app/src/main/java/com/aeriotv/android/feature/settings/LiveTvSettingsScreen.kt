package com.aeriotv.android.feature.settings

import com.aeriotv.android.ui.settings.settingsPaneTopEdge
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ViewAgenda
import androidx.compose.material.icons.automirrored.outlined.ViewSidebar
import androidx.compose.material.icons.automirrored.filled.FormatListBulleted
import androidx.compose.material.icons.automirrored.filled.Subject
import androidx.compose.material.icons.automirrored.filled.ViewSidebar
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Block
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Sensors
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.filled.CalendarMonth
import androidx.compose.material.icons.filled.FilterNone
import androidx.compose.material.icons.filled.GridOn
import androidx.compose.material.icons.filled.RoundedCorner
import androidx.compose.material.icons.filled.Numbers
import androidx.compose.material.icons.filled.Sell
import androidx.compose.material.icons.filled.Palette
import androidx.compose.material.icons.filled.SmartButton
import androidx.compose.material.icons.filled.TextFields
import androidx.compose.material.icons.filled.Tv
import androidx.compose.material.icons.filled.ViewAgenda
import androidx.compose.material.icons.filled.Web
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.aeriotv.android.core.category.CategoryPaletteState
import com.aeriotv.android.core.category.ProgramCategory
import com.aeriotv.android.ui.adaptive.LocalTabBarBottomInset
import com.aeriotv.android.core.preferences.GuideProgramInfoButton
import com.aeriotv.android.ui.settings.SettingsActionRow
import com.aeriotv.android.ui.settings.SettingsDetailTopBar
import com.aeriotv.android.ui.settings.SettingsPickerOption
import com.aeriotv.android.ui.settings.SettingsPickerRow
import com.aeriotv.android.ui.settings.SettingsSection
import com.aeriotv.android.ui.settings.SettingsSelectionRow
import com.aeriotv.android.ui.settings.SettingsSubGroup
import com.aeriotv.android.ui.settings.SettingsSubPageHost
import com.aeriotv.android.ui.settings.SettingsToggleRow
import com.aeriotv.android.ui.settings.settingsCountSummary
import com.aeriotv.android.ui.settings.settingsFormWidth
import com.aeriotv.android.ui.settings.settingsRowFocusCard
import com.aeriotv.android.ui.settings.rememberIsTvDevice
import com.aeriotv.android.ui.theme.textAccent

/**
 * Settings > Live TV. Everything that shapes the guide and the channel list:
 * presentation toggles, the List view choice, the TV guide layout, groups,
 * program badges, the Live TV display scale, and the category colors.
 *
 * Settings phase 1 regroup: the rows here came from App Behaviors (default
 * view, groups, guide layout, badges), Appearance (presentation, artwork,
 * display scale, category colors and palette) and, on TV, the Group Selection
 * row that used to sit under Remote Control. Every persisted key, control type
 * and string is carried over unchanged.
 */
@Composable
fun LiveTvSettingsScreen(
    onBack: () -> Unit,
    onOpenAddMoreCategories: () -> Unit,
    viewModel: SettingsViewModel = hiltViewModel(),
) {
    val isTv = rememberIsTvDevice()
    // TV has no Live TV List view (Logan 2026-09-16, see core.ui.TvListView),
    // so the list-only options are hidden and the list-facing copy is written
    // for the Guide's channel column instead. The keys keep their values.
    val listViewShown = !isTv || com.aeriotv.android.core.ui.TvListView.ENABLED

    val showChannelLogos by viewModel.showChannelLogos.collectAsStateWithLifecycle(initialValue = true)
    val channelLogoSize by viewModel.channelLogoSize.collectAsStateWithLifecycle(initialValue = 100)
    val showChannelNumbers by viewModel.showChannelNumbers.collectAsStateWithLifecycle(initialValue = true)
    val showChannelNames by viewModel.showChannelNames.collectAsStateWithLifecycle(initialValue = true)
    val showProgramSubtitles by viewModel.showProgramSubtitles.collectAsStateWithLifecycle(initialValue = true)
    val roundedArtwork by viewModel.roundedArtwork.collectAsStateWithLifecycle(initialValue = true)
    val roundedArtworkGuide by viewModel.roundedArtworkGuide.collectAsStateWithLifecycle(initialValue = false)
    val roundedProgramCells by viewModel.roundedProgramCells.collectAsStateWithLifecycle(initialValue = false)
    val guideStyle by viewModel.guideStyle.collectAsStateWithLifecycle(initialValue = com.aeriotv.android.core.preferences.GuideStyle.CLASSIC)
    val guideColors by viewModel.guideColors.collectAsStateWithLifecycle(initialValue = com.aeriotv.android.core.preferences.GuideColors.AUTO)
    val defaultLiveTVView by viewModel.defaultLiveTVView.collectAsStateWithLifecycle(initialValue = "")
    val liveTvLayout by viewModel.liveTvLayout.collectAsStateWithLifecycle(initialValue = "basic")
    val phoneGroupSelector by viewModel.phoneGroupSelector.collectAsStateWithLifecycle(initialValue = "sidebar")
    val edgeSwipeOpensSidebar by viewModel.liveTvEdgeSwipeOpensSidebar.collectAsStateWithLifecycle(initialValue = false)
    val guideGroupSelector by viewModel.guideGroupSelector.collectAsStateWithLifecycle(initialValue = "pills")
    val showEpgBadges by viewModel.showEpgBadges(isTv).collectAsStateWithLifecycle(initialValue = true)
    val hiddenEpgBadges by viewModel.hiddenEpgBadges.collectAsStateWithLifecycle(initialValue = emptySet())
    val scaleLiveTV by viewModel.displayScaleLiveTV.collectAsStateWithLifecycle(initialValue = 1.0f)
    val programInfoButton by viewModel.guideProgramInfoButton
        .collectAsStateWithLifecycle(initialValue = GuideProgramInfoButton.OFF)
    val pibGuide by viewModel.programInfoButtonGuide.collectAsStateWithLifecycle(initialValue = false)
    val pibList by viewModel.programInfoButtonList.collectAsStateWithLifecycle(initialValue = false)
    var confirmClearRecents by remember { mutableStateOf(false) }
    val palette by viewModel.categoryPalette.collectAsStateWithLifecycle(initialValue = CategoryPaletteState.Default)

    var pickerTarget by remember { mutableStateOf<ProgramCategory?>(null) }

    SettingsSubPageHost {
    Column(modifier = Modifier.fillMaxSize()) {
        SettingsDetailTopBar(title = "Live TV", onBack = onBack)

        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
            val paneList = androidx.compose.foundation.lazy.rememberLazyListState()
            LazyColumn(
                state = paneList,
                modifier = Modifier.settingsFormWidth().settingsPaneTopEdge(paneList),
                contentPadding = PaddingValues(
                    start = 16.dp,
                    end = 16.dp,
                    top = 12.dp,
                    bottom = LocalTabBarBottomInset.current,
                ),
                verticalArrangement = Arrangement.spacedBy(com.aeriotv.android.ui.settings.settingsSectionSpacing(com.aeriotv.android.ui.settings.SettingsCardMetrics.sectionSpacing)),
            ) {
                // Recently Watched, placed per form factor below.
                fun androidx.compose.foundation.lazy.LazyListScope.recentlyWatched() {
                    if (com.aeriotv.android.core.profiles.ProfileRoles.active.value != com.aeriotv.android.core.profiles.ProfileRole.Child) item("recently-watched") {
                        SettingsSection(header = "Recently Watched") {
                            SettingsActionRow(
                                label = "Clear Recently Watched",
                                leadingIcon = Icons.Filled.History,
                                destructive = true,
                                onClick = { confirmClearRecents = true },
                            )
                        }
                    }
                }
                // MARK: Guide Presentation
                //
                // Copy is Apple's word for word. `listViewShown` stands in
                // for Apple's split: iOS (and tvOS with TVListView on) uses
                // the "Live TV list" strings, tvOS with the list removed uses
                // the Guide-column strings. Leading glyphs and the section
                // footer exist only in Apple's tvOS body; the iOS List rows
                // carry neither, so both are TV only here.
                item("guide-presentation") {
                    SettingsSection(
                        header = "Guide Presentation",
                        footer = if (isTv) {
                            "Turn logos or numbers off to give long channel names more room in the Guide's channel column."
                        } else {
                            null
                        },
                    ) {
                        SettingsToggleRow(
                            title = "Show Channel Logos",
                            subtitle = if (listViewShown) {
                                "Turn off to hide channel logos so longer channel names get the full row width."
                            } else {
                                "Display each channel's logo in the Guide's channel column."
                            },
                            leadingIcon = if (isTv) Icons.Filled.Tv else null,
                            checked = showChannelLogos,
                            onCheckedChange = viewModel::setShowChannelLogos,
                        )
                        // Same row, ladder and labels as Settings > Multiview >
                        // Logo Size; shown only while Show Channel Logos is on.
                        if (showChannelLogos) {
                            SteppedSliderRow(
                                label = "Logo Size",
                                values = com.aeriotv.android.core.ui.LIVE_TV_LOGO_SIZES,
                                selected = channelLogoSize,
                                format = { com.aeriotv.android.core.ui.liveTvLogoSizeLabel(it) },
                                onSelect = viewModel::setChannelLogoSize,
                                footer = "Size of the channel logos in the guide, the channel list and the player's channel list.",
                            )
                        }
                        SettingsToggleRow(
                            title = "Show Channel Numbers",
                            subtitle = if (listViewShown) {
                                "Turn off to hide channel numbers in the Live TV list and Guide."
                            } else {
                                "Display each channel's number in the Guide's channel column."
                            },
                            leadingIcon = if (isTv) Icons.Filled.Numbers else null,
                            checked = showChannelNumbers,
                            onCheckedChange = viewModel::setShowChannelNumbers,
                        )
                        SettingsToggleRow(
                            title = "Show Channel Names",
                            subtitle = if (listViewShown) {
                                "Turn off to hide channel names in the Live TV list and the Guide's channel column."
                            } else {
                                "Turn off to hide channel names in the Guide's channel column."
                            },
                            leadingIcon = if (isTv) Icons.Filled.TextFields else null,
                            checked = showChannelNames,
                            onCheckedChange = viewModel::setShowChannelNames,
                        )
                        SettingsToggleRow(
                            title = "Show Program Subtitles",
                            subtitle = if (listViewShown) {
                                "Turn off to hide the episode or match name under each program title in the Guide and Live TV list, for EPGs that repeat the description there."
                            } else {
                                "Turn off to hide the episode or match name under each program title in the Guide, for EPGs that repeat the description there."
                            },
                            leadingIcon = if (isTv) Icons.AutoMirrored.Filled.Subject else null,
                            checked = showProgramSubtitles,
                            onCheckedChange = viewModel::setShowProgramSubtitles,
                        )
                        SettingsPickerRow(
                            title = "Guide Style",
                            inlineTitle = true,
                            options = listOf(
                                SettingsPickerOption(com.aeriotv.android.core.preferences.GuideStyle.CLASSIC, "Classic", icon = Icons.Filled.GridOn),
                                SettingsPickerOption(com.aeriotv.android.core.preferences.GuideStyle.BROADCAST, "Broadcast", icon = Icons.Filled.RoundedCorner),
                            ),
                            selected = guideStyle,
                            onSelect = viewModel::setGuideStyle,
                        )
                        SettingsPickerRow(
                            title = "Guide Colors",
                            inlineTitle = true,
                            options = listOf(
                                SettingsPickerOption(com.aeriotv.android.core.preferences.GuideColors.AUTO, "Auto", icon = Icons.Filled.GridOn),
                                SettingsPickerOption(com.aeriotv.android.core.preferences.GuideColors.THEME, "App Theme", icon = Icons.Filled.GridOn),
                                SettingsPickerOption(com.aeriotv.android.core.preferences.GuideColors.STUDIO, "Studio", icon = Icons.Filled.RoundedCorner),
                            ),
                            selected = guideColors,
                            onSelect = viewModel::setGuideColors,
                        )
                        SettingsToggleRow(
                            title = "Rounded Guide Logos",
                            subtitle = "Round the channel logos in the guide.",
                            leadingIcon = if (isTv) Icons.Filled.GridOn else null,
                            checked = roundedArtworkGuide,
                            onCheckedChange = viewModel::setRoundedArtworkGuide,
                        )
                        SettingsToggleRow(
                            title = "Rounded Program Cells",
                            subtitle = "Round the program cells in the guide to match the logos.",
                            leadingIcon = if (isTv) Icons.Filled.RoundedCorner else null,
                            checked = roundedProgramCells,
                            onCheckedChange = viewModel::setRoundedProgramCells,
                        )
                        // GH #127 (Apple d051505): phone and tablet only; TV
                        // reaches Program Info from the long-press menu.
                        if (!isTv) SettingsPickerRow(
                            title = "Program Info Button",
                            inlineTitle = true,
                            options = listOf(
                                SettingsPickerOption(GuideProgramInfoButton.OFF, "Off", icon = Icons.Filled.Block),
                                SettingsPickerOption(GuideProgramInfoButton.CURRENT, "Current Programs", icon = Icons.Filled.Sensors),
                                SettingsPickerOption(GuideProgramInfoButton.ALL, "All Programs", icon = Icons.Outlined.Info),
                            ),
                            selected = programInfoButton,
                            onSelect = viewModel::setGuideProgramInfoButton,
                            leadingIcon = Icons.Outlined.Info,
                            // Apple parity (2026-10-13): where the button
                            // shows comes first on the picker's own page.
                            headerContent = {
                                SettingsToggleRow(
                                    title = "Guide View",
                                    subtitle = "Program Info button on guide program cells.",
                                    checked = pibGuide,
                                    onCheckedChange = viewModel::setProgramInfoButtonGuide,
                                )
                                SettingsToggleRow(
                                    title = "List View",
                                    subtitle = "Program Info button on channel list rows.",
                                    checked = pibList,
                                    onCheckedChange = viewModel::setProgramInfoButtonList,
                                )
                            },
                            footer = "Adds an info button that opens Program Info in one tap. Guide View puts it on guide program cells; List View puts it on channel list rows. Current Programs shows it on programs airing now; All Programs shows it on every cell wide enough for it.",
                        )
                    }
                }

                // MARK: List view
                //
                // Hidden on TV under the TvListView gate, exactly as the two
                // source screens gated these rows before the regroup. Apple
                // has no section footer here: the Default Live TV View copy
                // lives on the picker's own page (iOS only; tvOS passes none).
                if (listViewShown) item("list-view") {
                    SettingsSection(header = "List view") {
                        SettingsToggleRow(
                            title = "Rounded List Logos and Artwork",
                            subtitle = "Round the channel logos and program artwork in the channel list and on the app's cards.",
                            leadingIcon = if (isTv) Icons.Filled.FilterNone else null,
                            checked = roundedArtwork,
                            onCheckedChange = viewModel::setRoundedArtwork,
                        )
                        SettingsPickerRow(
                            title = "Default Live TV View",
                            inlineTitle = true,
                            options = DEFAULT_LIVE_TV_VIEW_OPTIONS.map {
                                SettingsPickerOption(it.first, it.second, icon = liveTvViewIcon(it.first))
                            },
                            selected = defaultLiveTVView.lowercase(),
                            onSelect = viewModel::setDefaultLiveTVView,
                            // Apple rectangle.grid.1x2: two outlined stacked rows.
                            leadingIcon = Icons.Outlined.ViewAgenda,
                            footer = if (isTv) {
                                null
                            } else {
                                "The layout Live TV opens in. Automatic uses List on compact, portrait phones and Guide on regular width (unfolded foldable, iPad, Apple TV). You can still switch anytime with the List / Guide button; that switch lasts for the current session and does not change this default."
                            },
                        )
                    }
                }

                // MARK: Guide Layout (TV)
                if (isTv) item("guide-layout") {
                    SettingsSection(header = "Guide Layout") {
                        SettingsSelectionRow(
                            label = "Basic",
                            // Apple rectangle.grid.1x2: two outlined stacked rows.
                            leadingIcon = Icons.Outlined.ViewAgenda,
                            subtitle = "Full program details in every guide cell",
                            selected = liveTvLayout != "preview",
                            onClick = { viewModel.setLiveTvLayout("basic") },
                        )
                        SettingsSelectionRow(
                            label = "Channel Preview",
                            leadingIcon = Icons.Filled.Web,
                            subtitle = "A banner shows the highlighted program; cells keep the title and tags",
                            selected = liveTvLayout == "preview",
                            onClick = { viewModel.setLiveTvLayout("preview") },
                        )
                    }
                }

                // MARK: Groups
                //
                // The Default Group picker moved to Live TV's Manage Groups
                // sheet (Logan 2026-09-17, Apple parity): the group list, the
                // hide/show checks and the default all live in one place now.
                // Group Selection below is all this section carries.
                item("group-selection") {
                    // Phase 3: one picker on both inputs. TV used to open a
                    // TvActionMenuDialog from a value row and touch listed the
                    // two choices inline; the shared picker renders inline on
                    // TV and pushes a choice page on touch. Same keys.
                    if (isTv) {
                        // tvOS: one choice row; its sheet carries the footer.
                        SettingsSection(header = "Group Selection") {
                            SettingsPickerRow(
                                title = "Group Selection",
                                options = listOf(
                                    SettingsPickerOption("pills", "Top Group Pills"),
                                    SettingsPickerOption("sidebar", "Sidebar Menu"),
                                ),
                                selected = if (guideGroupSelector == "sidebar") "sidebar" else "pills",
                                onSelect = viewModel::setGuideGroupSelector,
                                leadingIcon = Icons.AutoMirrored.Outlined.ViewSidebar,
                                footer = "How channel groups are picked in the guide. Top Group Pills keep the group row above the grid; Sidebar Menu hides that row and opens by holding Left in the grid (unless Left (Hold) is reassigned in Remote Control). Only one is active at a time.",
                                tvChoiceSheet = true,
                            )
                        }
                    } else {
                        SettingsSection(
                            header = "Group Selection",
                            footer = "How Live TV picks a channel group. Sidebar Menu " +
                                "opens a group list from the header button, where a long " +
                                "press also reorders groups. Top Group Pills put the " +
                                "groups in a strip across the header. Long press a pill " +
                                "to set the default group.",
                        ) {
                            SettingsPickerRow(
                                title = "Group Selection",
                                options = listOf(
                                    SettingsPickerOption("sidebar", "Sidebar Menu", icon = Icons.AutoMirrored.Filled.ViewSidebar),
                                    SettingsPickerOption("pills", "Top Group Pills", icon = Icons.Filled.SmartButton),
                                ),
                                // iOS: icon "sidebar.leading" on the row and
                                // on each choice (tvOS lists them bare).
                                // Apple sidebar.leading is an outlined frame with
                                // a side panel; the outlined glyph reads closer
                                // than the solid one.
                                leadingIcon = Icons.AutoMirrored.Outlined.ViewSidebar,
                                selected = if (phoneGroupSelector == "pills") "pills" else "sidebar",
                                onSelect = viewModel::setPhoneGroupSelector,
                            )
                            // Apple issue #102 parity: only with Sidebar Menu,
                            // in the Group Selection section as on iOS.
                            if (phoneGroupSelector != "pills") {
                                SettingsToggleRow(
                                    title = "Swipe from Left Edge Opens Sidebar",
                                    subtitle = "A swipe in from the left edge opens the group sidebar. " +
                                        "Swiping left or right to change groups is off while this is on.",
                                    checked = edgeSwipeOpensSidebar,
                                    onCheckedChange = viewModel::setLiveTvEdgeSwipeOpensSidebar,
                                )
                            }
                        }
                    }
                }

                // MARK: Badges
                item("badges") {
                    SettingsSection(
                        header = "Badges",
                        footer = if (isTv) {
                            "Show the LIVE, NEW, and season/episode pills on the guide, channel list, and program info. Remembered separately for Android TV and phone or tablet, and synced across your TVs."
                        } else "Program badges are the LIVE, NEW, PREMIERE, FINALE, " +
                            "REPEAT, and season/episode pills on the guide and channel " +
                            "list. Remembered separately for " +
                            (if (isTv) "TVs" else "phones and tablets") +
                            " and synced across your " +
                            (if (isTv) "TVs" else "mobile devices") + ".",
                    ) {
                        SettingsToggleRow(
                            title = "Show Program Badges",
                            subtitle = "LIVE, NEW, and season/episode pills on the guide",
                            // tvOS "tag" glyph; the iOS toggle has none.
                            leadingIcon = if (isTv) Icons.Filled.Sell else null,
                            checked = showEpgBadges,
                            onCheckedChange = { viewModel.setShowEpgBadges(isTv, it) },
                        )
                        if (showEpgBadges) {
                            // Phase 3, item 4: the five per-badge toggles
                            // collapse under one master row whose subtitle says
                            // how many are on. TV keeps them inline.
                            val badges = listOf("NEW", "REPEAT", "LIVE", "PREMIERE", "FINALE")
                            val shown = badges.count { it !in hiddenEpgBadges }
                            SettingsSubGroup(
                                title = "Badge Types",
                                summary = settingsCountSummary(shown, badges.size),
                                leadingIcon = Icons.Filled.Sell,
                                footer = "Which badges appear. Turning one off hides it everywhere badges are shown.",
                                tvOptionsSheet = true,
                            ) {
                                badges.forEach { badge ->
                                    SettingsToggleRow(
                                        title = "${badge.first()}${badge.drop(1).lowercase()} Badge",
                                        checked = badge !in hiddenEpgBadges,
                                        onCheckedChange = { on ->
                                            viewModel.setBadgeHidden(badge, hidden = !on)
                                        },
                                    )
                                }
                            }
                        }
                    }
                }

                // Apple: Recently Watched between Badges and Display Scale
                // (iOS and tvOS).
                recentlyWatched()

                // MARK: Display Scale
                settingsCard(
                    header = "Display Scale",
                    // tvOS prints no footer under the Guide scale row.
                    footer = if (isTv && !listViewShown) null else if (listViewShown) {
                        "Independent scale for the Live TV List. 100% matches the default; 85-150% lets you trade density for readability (larger steps show fewer, bigger items - handy on a TV across the room). Changes apply live."
                    } else {
                        "Independent scale for Live TV. 100% matches the default; 85-150% lets you trade density for readability (larger steps show fewer, bigger items - handy on a TV across the room). Changes apply live."
                    },
                ) {
                    ScaleSliderRow(
                        label = if (listViewShown) "Live TV List" else "Guide",
                        value = scaleLiveTV,
                        onValueChange = viewModel::setDisplayScaleLiveTV,
                    )
                }

                // MARK: Colors
                //
                // tvOS: the master toggle only; the palette is edited on the
                // phone or tablet, as Apple's tvOS page points to iPhone/iPad.
                if (isTv) settingsCard(header = "Colors", footer = null) {
                    SettingsToggleRow(
                        title = "Color Programs by Category",
                        subtitle = "Tint guide cells by program type. Customize the palette on phone or tablet in Settings > Live TV.",
                        leadingIcon = Icons.Filled.Palette,
                        checked = palette.masterEnabled,
                        onCheckedChange = viewModel::setCategoryColorsEnabled,
                    )
                } else settingsCard(
                    header = "Colors",
                    footer = "Tint EPG cells and channel cards by program category. Select a category below to override its hex.",
                ) {
                    ToggleRow(
                        title = "Color Programs by Category",
                        subtitle = "Apply category tints to the guide and channel rows.",
                        checked = palette.masterEnabled,
                        onCheckedChange = viewModel::setCategoryColorsEnabled,
                    )
                    DividerRow()
                    BoxWithConstraints {
                        val dim = if (palette.masterEnabled) 1f else 0.4f
                        if (twoUpInPane(maxWidth)) {
                            Column {
                                ProgramCategory.defaultBuckets.chunked(2)
                                    .forEachIndexed { rowIndex, pair ->
                                        if (rowIndex > 0) DividerRow()
                                        Row(modifier = Modifier.fillMaxWidth()) {
                                            pair.forEach { bucket ->
                                                Box(
                                                    modifier = Modifier
                                                        .weight(1f)
                                                        .alpha(dim),
                                                ) {
                                                    CategoryPaletteRow(
                                                        bucket = bucket,
                                                        hex = palette.hexFor(bucket),
                                                        enabled = palette.masterEnabled,
                                                        onClick = { pickerTarget = bucket },
                                                    )
                                                }
                                            }
                                            if (pair.size == 1) Spacer(Modifier.weight(1f))
                                        }
                                    }
                            }
                        } else {
                            Column {
                                ProgramCategory.defaultBuckets.forEachIndexed { idx, bucket ->
                                    if (idx > 0) DividerRow()
                                    Box(modifier = Modifier.alpha(dim)) {
                                        CategoryPaletteRow(
                                            bucket = bucket,
                                            hex = palette.hexFor(bucket),
                                            enabled = palette.masterEnabled,
                                            onClick = { pickerTarget = bucket },
                                        )
                                    }
                                }
                            }
                        }
                    }
                    DividerRow()
                    // iOS: Add more categories, then Reset Colors to Defaults.
                    Box(modifier = Modifier.alpha(if (palette.masterEnabled) 1f else 0.4f)) {
                        AddMoreCategoriesRow(
                            extraOn = ProgramCategory.additionalBuckets.count { palette.isBucketEnabled(it) },
                            customCount = palette.custom.size,
                            enabled = palette.masterEnabled,
                            onClick = onOpenAddMoreCategories,
                        )
                    }
                    DividerRow()
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .settingsRowFocusCard()
                            .clickable(enabled = palette.masterEnabled) { viewModel.resetCategoryPalette() }
                            .alpha(if (palette.masterEnabled) 1f else 0.4f)
                            .padding(horizontal = com.aeriotv.android.ui.settings.settingsRowInsetH(), vertical = 14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = "Reset Colors to Defaults",
                            style = MaterialTheme.typography.bodyMedium,
                            // Phase 3: the app's destructive/reset token (the
                            // same one Playlist Detail's Danger Zone and DVR's
                            // Reset to Default use), not a hardcoded orange.
                            color = MaterialTheme.colorScheme.error,
                            fontWeight = FontWeight.Medium,
                        )
                    }
                }

            }
        }
    }

    }

    if (confirmClearRecents) {
        com.aeriotv.android.ui.settings.AlertPrompt(
            onDismissRequest = { confirmClearRecents = false },
            title = "Clear Recently Watched?",
            message = "Removes every channel from Recently Watched.",
            actions = listOf(
                com.aeriotv.android.ui.settings.AlertAction("Clear", com.aeriotv.android.ui.settings.AlertRole.Destructive) {
                    confirmClearRecents = false
                    viewModel.clearRecentChannels()
                },
                com.aeriotv.android.ui.settings.AlertAction("Cancel", com.aeriotv.android.ui.settings.AlertRole.Cancel) { confirmClearRecents = false },
            ),
        )
    }

    pickerTarget?.let { bucket ->
        HexPickerDialog(
            bucket = bucket,
            currentHex = palette.hexFor(bucket),
            onDismiss = { pickerTarget = null },
            onSave = { hex ->
                viewModel.setCategoryBucketHex(bucket, hex)
                pickerTarget = null
            },
            onReset = {
                viewModel.setCategoryBucketHex(bucket, null)
                pickerTarget = null
            },
        )
    }

}

/** Default Live TV View choices. Empty string = "Automatic" (form-factor
 *  default: List on compact phones, Guide on tablets / TV). "list" / "guide"
 *  are explicit overrides. Written to the same [defaultLiveTVView] pref the
 *  Live TV screen reads; the in-screen List / Guide button is session-only and
 *  never writes here. */
/** Apple's liveTVViewIcon: wand.and.stars / list.bullet / calendar. */
private fun liveTvViewIcon(value: String): ImageVector = when (value) {
    "list" -> Icons.AutoMirrored.Filled.FormatListBulleted
    "guide" -> Icons.Filled.CalendarMonth
    else -> Icons.Filled.AutoAwesome
}

private val DEFAULT_LIVE_TV_VIEW_OPTIONS = listOf(
    "" to "Automatic",
    "list" to "List",
    "guide" to "Guide",
)
