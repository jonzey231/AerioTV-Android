package com.aeriotv.android.bench

import com.aeriotv.android.core.media.server.ServerKind
import android.os.Bundle
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.lifecycle.lifecycleScope
import com.aeriotv.android.core.data.SourceType
import com.aeriotv.android.core.data.repository.PlaylistRepository
import com.aeriotv.android.core.media.MediaServerRepository
import com.aeriotv.android.core.media.emby.EmbyServer
import com.aeriotv.android.core.media.emby.EmbySignIn
import com.aeriotv.android.core.media.plex.PlexConnection
import com.aeriotv.android.core.media.plex.PlexServer
import com.aeriotv.android.core.preferences.AppPreferences
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/**
 * Benchmark build only. Sets the app up the way a person would end up, through the app's own
 * repositories, against the fake servers the benchmark module runs on this device: the Xtream
 * playlist, the Plex and Emby sign-ins, and a quiet start. Then tells the fake it is done
 * (GET <report>/_setup?ok=...) and closes. Running it again on a set-up app changes nothing.
 *
 * Extras: xtream (base address), pms and emby (server addresses; one left out is not set up), report (where to say it is done).
 * Fake credentials only; nothing real is ever passed in.
 */
class BenchSetupActivity : ComponentActivity() {

    @EntryPoint
    @InstallIn(SingletonComponent::class)
    interface Hooks {
        fun playlists(): PlaylistRepository
        fun mediaServer(): MediaServerRepository
        fun preferences(): AppPreferences
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val xtream = intent.getStringExtra("xtream")
        val pms = intent.getStringExtra("pms")
        val emby = intent.getStringExtra("emby")
        val report = intent.getStringExtra("report")
        lifecycleScope.launch {
            val result = runCatching {
                require(xtream != null) { "missing xtream extra" }
                setUp(xtream, pms, emby)
            }
            result.exceptionOrNull()?.let { Log.e(TAG, "setup failed", it) }
            if (report != null) tell(report, result.exceptionOrNull()?.let { "${it.javaClass.simpleName}: ${it.message}" })
            finish()
        }
    }

    private suspend fun setUp(xtream: String, pms: String?, emby: String?) {
        val hooks = EntryPointAccessors.fromApplication(applicationContext, Hooks::class.java)
        hooks.preferences().setSkipLoadingScreen(true)
        val playlists = hooks.playlists()
        if (playlists.activePlaylist() == null) {
            playlists.loadAndPersist(
                PlaylistRepository.SaveRequest(
                    sourceType = SourceType.XtreamCodes,
                    name = "Benchmark Playlist",
                    url = xtream,
                    username = "bench",
                    password = "bench",
                ),
            ).getOrThrow()
        }
        val store = hooks.mediaServer().store
        if (pms != null && store.plex.first()?.server == null) {
            store.signIn("bench-account-token", "Benchmark", hasPass = true)
            store.setServer(
                PlexServer(
                    id = "bench-pms",
                    name = "Benchmark Plex",
                    owned = true,
                    accessToken = "bench-server-token",
                    connections = listOf(PlexConnection(pms, local = true, relay = false)),
                ),
            )
        }
        if (emby != null && store.account(ServerKind.EMBY).first() == null) {
            store.signInTo(ServerKind.EMBY, EmbyServer("bench-emby", "Benchmark Emby", emby),
                EmbySignIn("bench-emby-token", "bench-emby-user", "Benchmark", "bench-emby"),
            )
        }
    }

    private suspend fun tell(report: String, error: String?) = withContext(Dispatchers.IO) {
        runCatching {
            val q = if (error == null) "ok=1" else "ok=0&error=" + URLEncoder.encode(error.take(300), "UTF-8")
            (URL("$report/_setup?$q").openConnection() as HttpURLConnection).apply {
                connectTimeout = 5_000
                readTimeout = 5_000
                inputStream.close()
                disconnect()
            }
        }
    }

    private companion object {
        const val TAG = "BenchSetup"
    }
}
