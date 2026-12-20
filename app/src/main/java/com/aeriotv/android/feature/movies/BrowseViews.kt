package com.aeriotv.android.feature.movies

import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.GridView
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.aeriotv.android.core.media.seerr.Brand
import com.aeriotv.android.core.tv.TvMenuAction
import com.aeriotv.android.feature.movies.tv.TvShelf
import com.aeriotv.android.ui.tv.TvPill
import com.aeriotv.android.ui.tv.tvFocusScale

/** Tile tints, picked by name so a tile keeps its color. */
private val tileHues = listOf(
    Color(0xFF7A2E2E), Color(0xFF2E5A7A), Color(0xFF5A3E7A), Color(0xFF2E6A55),
    Color(0xFF7A5A2E), Color(0xFF3E4D7A), Color(0xFF6E3E5E), Color(0xFF3E6E6E),
)

private fun hueOf(name: String) = tileHues[Math.floorMod(name.hashCode(), tileHues.size)]

/** A Browse tile: a tinted card with the name, an emoji for a holiday and an optional tag. */
@Composable
fun BrowseTile(
    title: String,
    emoji: String?,
    tag: String?,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    isTv: Boolean = false,
    width: Dp = 150.dp,
    /** A collection's backdrop, or with [logo] a studio's or network's logo; null shows the color alone. */
    art: String? = null,
    logo: Boolean = false,
    /** Draw the logo in white; off for logos that would turn into a blank shape. */
    logoWhite: Boolean = true,
) {
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    val hue = hueOf(title)
    val shape = RoundedCornerShape(if (isTv) 10.dp else 12.dp)
    Box(
        modifier = modifier
            .width(width)
            .height(if (isTv) 84.dp else 92.dp)
            .then(if (isTv) Modifier.tvFocusScale(focused, focusedScale = 1.06f) else Modifier)
            .background(Brush.linearGradient(listOf(hue, hue.copy(alpha = 0.55f))), shape)
            .border(
                width = if (focused || selected) 2.dp else 0.dp,
                color = when {
                    focused -> MaterialTheme.colorScheme.primary
                    selected -> Color.White
                    else -> Color.Transparent
                },
                shape = shape,
            )
            .clip(shape)
            .clickable(interactionSource = interaction, indication = if (isTv) null else androidx.compose.foundation.LocalIndication.current, onClick = onClick)
            .semantics { contentDescription = title },
    ) {
        if (art != null && !logo) {
            coil3.compose.AsyncImage(
                model = art, contentDescription = null, contentScale = androidx.compose.ui.layout.ContentScale.Crop,
                modifier = Modifier.matchParentSize(),
            )
            // Dark at the bottom so the name reads over any picture.
            Box(Modifier.matchParentSize().background(Brush.verticalGradient(listOf(Color.Black.copy(alpha = 0.15f), Color.Black.copy(alpha = 0.78f)))))
        }
        if (art != null && logo) {
            // Logos come in every color; drawn in white they all read on the tile and match.
            coil3.compose.AsyncImage(
                model = art, contentDescription = null, contentScale = androidx.compose.ui.layout.ContentScale.Fit,
                colorFilter = if (logoWhite) androidx.compose.ui.graphics.ColorFilter.tint(Color.White) else null,
                modifier = Modifier.matchParentSize().padding(horizontal = if (isTv) 22.dp else 24.dp, vertical = if (isTv) 18.dp else 20.dp),
            )
        }
        Box(Modifier.matchParentSize().padding(10.dp)) {
        if (tag != null) {
            Text(
                tag, fontSize = if (isTv) 8.sp else 10.sp, fontWeight = FontWeight.Bold, color = Color(0xFFFFC24D),
                modifier = Modifier.align(Alignment.TopStart)
                    .background(Color.Black.copy(alpha = 0.45f), RoundedCornerShape(5.dp))
                    .padding(horizontal = 5.dp, vertical = 1.dp),
            )
        }
        if (emoji != null) {
            Text(emoji, fontSize = if (isTv) 20.sp else 24.sp, modifier = Modifier.align(Alignment.TopEnd))
        }
        if (!(art != null && logo)) {
            Text(
                title, fontSize = if (isTv) 12.sp else 14.sp, fontWeight = FontWeight.SemiBold, color = Color.White,
                maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.align(Alignment.BottomStart),
            )
        }
        }
    }
}

/** The Browse page on phones: holiday collections (Movies), then studios or networks. */
fun browsePhoneRows(
    isMovies: Boolean,
    collections: List<SeasonalCollection>,
    brands: List<Brand>,
    onCollection: (SeasonalCollection) -> Unit,
    onBrand: (Brand) -> Unit,
): List<PageRow> {
    val collectionsRow = if (isMovies && collections.isNotEmpty()) PageRow("browse:collections") {
        Column {
            PageSectionTitle("Collections")
            EdgeToEdgePillRow {
                items(collections.size, key = { collections[it].id }) { i ->
                    val c = collections[i]
                    BrowseTile(c.label, c.emoji, BrowseModel.THIS_SEASON.takeIf { BrowseModel.inSeason(c) }, false, { onCollection(c) }, art = rememberCollectionArt(c))
                }
            }
        }
    } else null
    val brandsRow = if (brands.isNotEmpty()) PageRow("browse:brands") {
        Column {
            PageSectionTitle(BrowseModel.brandsTitle(isMovies))
            EdgeToEdgePillRow {
                items(brands.size, key = { brands[it].label }) { i ->
                    BrowseTile(brands[i].label, null, null, false, { onBrand(brands[i]) }, art = rememberBrandArt(brands[i]), logo = true,
                        logoWhite = com.aeriotv.android.core.network.BrowseArtParse.drawsWhite(brands[i]))
                }
            }
        }
    } else null
    // TV Shows: networks first.
    return if (isMovies) listOfNotNull(collectionsRow, brandsRow) else listOfNotNull(brandsRow, collectionsRow)
}

/** The Browse page on TV, as shelves so focus and the return from a title work as anywhere else. */
fun browseTvShelves(
    isMovies: Boolean,
    collections: List<SeasonalCollection>,
    brands: List<Brand>,
    onCollection: (SeasonalCollection) -> Unit,
    onBrand: (Brand) -> Unit,
): List<TvShelf<*>> {
    val collectionsShelf = TvShelf(
        title = "Collections",
        items = if (isMovies) collections else emptyList(),
        key = { it.id },
        cardWidth = 150.dp,
    ) { c, modifier ->
        BrowseTile(c.label, c.emoji, BrowseModel.THIS_SEASON.takeIf { BrowseModel.inSeason(c) }, false, { onCollection(c) }, modifier, isTv = true, art = rememberCollectionArt(c))
    }
    val brandsShelf = TvShelf(
        title = BrowseModel.brandsTitle(isMovies),
        items = brands,
        key = { it.label },
        cardWidth = 150.dp,
    ) { b, modifier ->
        BrowseTile(b.label, null, null, false, { onBrand(b) }, modifier, isTv = true, art = rememberBrandArt(b), logo = true,
            logoWhite = com.aeriotv.android.core.network.BrowseArtParse.drawsWhite(b))
    }
    return (if (isMovies) listOf(collectionsShelf, brandsShelf) else listOf(brandsShelf, collectionsShelf))
        .filter { it.items.isNotEmpty() }
}

/** The picked collection, studio or network with its count; pressing it clears the pick. */
@Composable
fun BrowseChip(label: String, count: Int?, onClear: () -> Unit, isTv: Boolean = false, modifier: Modifier = Modifier) {
    if (isTv) {
        TvPill(BrowseModel.chipLabel(label, count) + "  ×", selected = true, onClick = onClear, modifier = modifier)
        return
    }
    Row(
        modifier = modifier
            .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.18f), CircleShape)
            .clickable(onClick = onClear)
            .padding(start = 12.dp, end = 6.dp, top = 5.dp, bottom = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(label, fontSize = 14.sp, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
        if (count != null) Text(count.toString(), fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Box(
            Modifier.size(20.dp).background(MaterialTheme.colorScheme.onSurface.copy(alpha = 0.14f), CircleShape),
            contentAlignment = Alignment.Center,
        ) { Icon(Icons.Filled.Close, contentDescription = "Clear $label", modifier = Modifier.size(12.dp)) }
    }
}

/** The "Browse by" button's icon, shared by the phone header circle and the TV pill. */
val BrowseIcon = Icons.Filled.GridView

/** "Browse by" on TV: one menu with the collections, then the studios or networks, then Clear. */
fun browseByActions(
    isMovies: Boolean,
    collections: List<SeasonalCollection>,
    brands: List<Brand>,
    active: String?,
    onCollection: (SeasonalCollection) -> Unit,
    onBrand: (Brand) -> Unit,
    onClear: () -> Unit,
): List<TvMenuAction> {
    val check = "  ✓"
    val c = if (isMovies) collections.map { col ->
        val season = if (BrowseModel.inSeason(col)) "  ·  " + BrowseModel.THIS_SEASON.lowercase() else ""
        TvMenuAction("${col.emoji} ${col.label}$season" + if (active == col.label) check else "") { onCollection(col) }
    } else emptyList()
    val b = brands.map { br -> TvMenuAction(br.label + if (active == br.label) check else "") { onBrand(br) } }
    return (if (isMovies) c + b else b + c) + listOfNotNull(active?.let { TvMenuAction(BrowseModel.CLEAR) { onClear() } })
}

/** "Browse by" on phones: a sheet with Collections and Studios (or Networks) as tabs. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BrowseBySheet(
    isMovies: Boolean,
    collections: List<SeasonalCollection>,
    brands: List<Brand>,
    active: String?,
    onCollection: (SeasonalCollection) -> Unit,
    onBrand: (Brand) -> Unit,
    onClear: () -> Unit,
    onDismiss: () -> Unit,
) {
    val hasCollections = isMovies && collections.isNotEmpty()
    var showBrands by rememberSaveable { mutableStateOf(!hasCollections) }
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp).padding(bottom = 24.dp)) {
            Text(BrowseModel.BROWSE_BY, fontSize = 20.sp, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(12.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (hasCollections) GenrePill("Collections", !showBrands) { showBrands = false }
                if (brands.isNotEmpty()) GenrePill(BrowseModel.brandsTitle(isMovies), showBrands) { showBrands = true }
            }
            Spacer(Modifier.height(8.dp))
            val rows: List<Pair<String, () -> Unit>> = if (showBrands) brands.map { it.label to { onBrand(it) } }
                else collections.map { "${it.emoji} ${it.label}" to { onCollection(it) } }
            androidx.compose.foundation.lazy.LazyColumn(Modifier.fillMaxWidth().height(320.dp)) {
                items(rows.size) { i ->
                    val (label, pick) = rows[i]
                    val picked = active != null && label.endsWith(active)
                    Row(
                        Modifier.fillMaxWidth().clickable { pick(); onDismiss() }.padding(vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(label, fontSize = 16.sp, fontWeight = if (picked) FontWeight.Bold else FontWeight.Normal, modifier = Modifier.weight(1f))
                        if (picked) Icon(Icons.Filled.Check, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                    }
                }
            }
            if (active != null) {
                TextButton(onClick = { onClear(); onDismiss() }, modifier = Modifier.fillMaxWidth()) { Text(BrowseModel.CLEAR) }
            }
        }
    }
}
