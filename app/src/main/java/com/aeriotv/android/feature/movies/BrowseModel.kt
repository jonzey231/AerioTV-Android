package com.aeriotv.android.feature.movies

import java.util.Calendar

/**
 * Browse: collections, studios and networks live on a page of their own instead of rows in the
 * For You scroll, where they were hard to find. The View row also carries the holiday in season,
 * one press from the top, and Library has a "Browse by" picker whose pick shows as a chip.
 */
object BrowseModel {
    const val BROWSE_BY = "Browse by"
    const val THIS_SEASON = "This season"
    const val CLEAR = "Clear, show the whole library"

    /**
     * The holiday in season for [month] (1-12), for the shortcut pill: the in-season collection
     * with the shortest season, so November is Thanksgiving and December is Christmas. Null in a
     * month with no holiday.
     */
    fun seasonal(month: Int = Calendar.getInstance().get(Calendar.MONTH) + 1): SeasonalCollection? =
        SeasonalCollection.entries.filter { month in it.months }.minByOrNull { it.months.size }

    /** Whether [collection] is in season for [month], for the "This season" tag on its tile. */
    fun inSeason(collection: SeasonalCollection, month: Int = Calendar.getInstance().get(Calendar.MONTH) + 1): Boolean =
        month in collection.months

    /** The View row: the three views, then the holiday in season when there is one. */
    fun viewChoices(seasonal: SeasonalCollection?): List<ViewChoice> =
        MediaSubTab.entries.map { ViewChoice.Tab(it) } + listOfNotNull(seasonal?.let { ViewChoice.Season(it) })

    /** The chip for a picked collection, studio or network: its name and how many titles it holds. */
    fun chipLabel(label: String, count: Int?): String = if (count == null) label else "$label  $count"

    /** "Studios" on Movies, "Networks" on TV Shows. */
    fun brandsTitle(isMovies: Boolean): String = if (isMovies) "Studios" else "Networks"
}

/** One entry of the View row. */
sealed interface ViewChoice {
    val key: String
    data class Tab(val tab: MediaSubTab) : ViewChoice { override val key get() = tab.name }
    data class Season(val collection: SeasonalCollection) : ViewChoice { override val key get() = "season:" + collection.id }
}
