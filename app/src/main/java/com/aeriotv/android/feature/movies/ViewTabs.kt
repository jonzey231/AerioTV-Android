package com.aeriotv.android.feature.movies

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.aeriotv.android.ui.tv.TvChrome
import com.aeriotv.android.ui.tv.tvFocusScale

/*
 * The View switcher: For You, Library and Browse as text tabs with an underline, the usual
 * pattern for sections under a top bar, and the holiday in season as a small outlined shortcut
 * at the end. The shortcut is never "selected" like a tab: pressing it opens Library with that
 * collection, so only Library is underlined. It replaced a row of four filled pills under a
 * "View" title, which took twice the height and, with a collection picked, lit two pills at once.
 */

/** The shortcut's text: "🎄 Christmas". */
internal fun seasonChipLabel(season: SeasonalCollection): String = "${season.emoji} ${season.label}"

/** The arrow that opens the holiday, or the cross that clears it while it is the filter. */
internal fun seasonChipMark(on: Boolean): String = if (on) "×" else "→"

/** One TV tab: the label, lifted and washed when focused, with a 2 dp underline when selected. */
@Composable
internal fun TvViewTab(label: String, selected: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    val colors = MaterialTheme.colorScheme
    val ink = when {
        focused -> colors.onSurface
        selected -> colors.onBackground
        else -> colors.onSurfaceVariant
    }
    Column(
        modifier = modifier
            .tvFocusScale(focused, focusedScale = 1.05f)
            .clip(RoundedCornerShape(8.dp))
            .background(if (focused) colors.onSurface.copy(alpha = 0.12f).compositeOver(colors.background) else Color.Transparent)
            .clickable(interactionSource = interaction, indication = null, role = Role.Tab, onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 5.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            label, fontSize = 13.sp, lineHeight = 16.sp, maxLines = 1, color = ink,
            fontWeight = if (selected || focused) FontWeight.SemiBold else FontWeight.Medium,
        )
        Spacer(Modifier.height(4.dp))
        TabUnderline(selected, width = 20.dp)
    }
}

/**
 * The TV shortcut to the holiday in season: a small outlined chip with an arrow. While that
 * holiday is the library's filter ([on]) it fills in and shows a cross, and pressing it again
 * clears the filter, so it reads as the filter's switch rather than a second copy of it.
 */
@Composable
internal fun TvSeasonChip(season: SeasonalCollection, on: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    val colors = MaterialTheme.colorScheme
    Row(
        modifier = modifier
            .padding(start = 6.dp)
            .tvFocusScale(focused, focusedScale = 1.05f)
            .clip(CircleShape)
            .background(
                when {
                    focused -> colors.onSurface.copy(alpha = 0.12f).compositeOver(colors.background)
                    on -> colors.primary.copy(alpha = 0.18f).compositeOver(colors.background)
                    else -> Color.Transparent
                },
            )
            .border(
                width = if (focused) TvChrome.ringWidth else 1.dp,
                color = if (focused || on) colors.primary else colors.onSurfaceVariant.copy(alpha = 0.45f),
                shape = CircleShape,
            )
            .clickable(interactionSource = interaction, indication = null, role = Role.Button, onClick = onClick)
            .padding(horizontal = 11.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        Text(seasonChipLabel(season), fontSize = TvChrome.pillFontSize, maxLines = 1, color = if (focused || on) colors.onSurface else colors.onSurfaceVariant)
        Text(seasonChipMark(on), fontSize = TvChrome.pillFontSize, color = colors.primary)
    }
}

/**
 * The phone switcher: a slim segmented control (one rounded track, the picked view filled) with
 * the holiday shortcut beside it.
 */
@Composable
internal fun PhoneViewTabs(
    selected: MediaSubTab,
    onSelect: (MediaSubTab) -> Unit,
    season: SeasonalCollection?,
    onSeason: (SeasonalCollection) -> Unit,
    seasonOn: Boolean = false,
) {
    val colors = MaterialTheme.colorScheme
    Row(
        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(
            modifier = Modifier
                .weight(1f)
                .clip(CircleShape)
                .background(colors.surface)
                .padding(3.dp),
        ) {
            MediaSubTab.entries.forEach { tab ->
                val on = tab == selected
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .clip(CircleShape)
                        .background(if (on) colors.primary else Color.Transparent)
                        .clickable(role = Role.Tab) { onSelect(tab) }
                        .padding(vertical = 6.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        tab.label, fontSize = 14.sp, lineHeight = 18.sp, maxLines = 1,
                        fontWeight = if (on) FontWeight.SemiBold else FontWeight.Medium,
                        color = if (on) colors.onPrimary else colors.onSurfaceVariant,
                    )
                }
            }
        }
        if (season != null) {
            Row(
                modifier = Modifier
                    .clip(CircleShape)
                    .background(if (seasonOn) colors.primary.copy(alpha = 0.18f) else Color.Transparent)
                    .border(1.dp, if (seasonOn) colors.primary else colors.onSurfaceVariant.copy(alpha = 0.45f), CircleShape)
                    .clickable(role = Role.Button) { onSeason(season) }
                    .padding(horizontal = 12.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(seasonChipLabel(season), fontSize = 14.sp, lineHeight = 18.sp, maxLines = 1, color = if (seasonOn) colors.onSurface else colors.onSurfaceVariant)
                Text(seasonChipMark(seasonOn), fontSize = 14.sp, lineHeight = 18.sp, color = colors.primary)
            }
        }
    }
}

@Composable
private fun TabUnderline(visible: Boolean, width: androidx.compose.ui.unit.Dp) {
    Box(
        Modifier
            .width(width)
            .height(2.dp)
            .clip(CircleShape)
            .background(if (visible) MaterialTheme.colorScheme.primary else Color.Transparent),
    )
}
