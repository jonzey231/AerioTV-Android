package com.aeriotv.android.feature.mediaserver

import androidx.navigation.NavController
import androidx.navigation.NavGraphBuilder
import androidx.navigation.compose.composable
import com.aeriotv.android.core.media.seerr.SeerrTitle

/** The page of a title that comes from the request server. */
object SeerrRoutes {
    const val KIND = "seerrKind"
    const val ID = "tmdbId"
    const val MOVIE = "movie"
    private const val TITLE = "media/seerr/{$KIND}/{$ID}"

    fun title(title: SeerrTitle) = title(title.tmdbId, title.isMovie)

    fun title(tmdbId: Int, isMovie: Boolean) = "media/seerr/${if (isMovie) MOVIE else "tv"}/$tmdbId"

    fun register(graph: NavGraphBuilder, navController: NavController) {
        graph.composable(TITLE) { SeerrTitleScreen(onOpen = { navController.navigate(it) }) }
    }
}
