package com.aeriotv.android.feature.mediaserver

import android.net.Uri
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Text
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavController
import androidx.navigation.NavGraphBuilder
import androidx.navigation.compose.composable
import com.aeriotv.android.feature.player.VODPlayerScreen

/** Lets the settings page open the library, which sits above the tabs. */
val LocalOpenServerLibrary = staticCompositionLocalOf<() -> Unit> { {} }

object ServerRoutes {
    const val KEY = "ratingKey"
    const val BROWSE = "media/plex"
    private const val DETAIL = "media/plex/item/{$KEY}?play={play}"
    private const val FROM_START = "fromStart"
    private const val PLAY = "media/plex/play/{$KEY}?$FROM_START={$FROM_START}"

    /** One title's screen. */
    fun item(key: String) = "media/plex/item/${Uri.encode(key)}"
    /** Plays one title straight away. */
    fun play(key: String) = "media/plex/play/${Uri.encode(key)}"
    /** The route that plays a title from its [item] route: a show's page starts its next episode. */
    fun playing(item: String, movie: Boolean) =
        if (movie) item.replace("media/plex/item/", "media/plex/play/") else "$item?play=true"
    /** Plays one title from the start, whatever Plex remembers. */
    fun playFromStart(key: String) = "media/plex/play/${Uri.encode(key)}?$FROM_START=true"

    /** [beforePlayback] stops whatever else is playing, as the other players do. */
    fun register(graph: NavGraphBuilder, navController: NavController, beforePlayback: @Composable () -> Unit) {
        SeerrRoutes.register(graph, navController)
        graph.composable(BROWSE) {
            ServerBrowseScreen(onOpen = { navController.navigate(item(it.ratingKey)) })
        }
        graph.composable(
            DETAIL,
            arguments = listOf(androidx.navigation.navArgument("play") { type = androidx.navigation.NavType.BoolType; defaultValue = false }),
        ) { entry ->
            ServerDetailScreen(
                autoPlay = entry.arguments?.getBoolean("play") == true,
                onBrowsePlaylist = { navController.navigate(it) },
                onPlay = { navController.navigate(play(it.ratingKey)) },
                onPlayFromStart = { navController.navigate(playFromStart(it.ratingKey)) },
                onOpenPlaylist = { navController.navigate(com.aeriotv.android.Routes.playing(it)) },
            )
        }
        graph.composable(
            PLAY,
            arguments = listOf(androidx.navigation.navArgument(FROM_START) { type = androidx.navigation.NavType.BoolType; defaultValue = false }),
        ) {
            beforePlayback()
            val viewModel: ServerPlayViewModel = hiltViewModel()
            val state by viewModel.state.collectAsStateWithLifecycle()
            val error = state.error
            if (error != null) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { Text(error) }
            } else {
                VODPlayerScreen(
                    streamUrl = state.url,
                    title = state.title,
                    httpHeaders = state.headers,
                    videoId = state.videoId,
                    onClose = { navController.popBackStack() },
                    loadingMessage = if (state.url.isEmpty()) "Loading..." else null,
                )
            }
        }
    }
}
