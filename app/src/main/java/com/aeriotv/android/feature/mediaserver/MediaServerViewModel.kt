package com.aeriotv.android.feature.mediaserver

import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.Mutex
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.aeriotv.android.core.media.MediaServerRepository
import com.aeriotv.android.core.media.PlexSetup
import com.aeriotv.android.core.media.share.MediaServerShare
import com.aeriotv.android.core.media.share.SharedSetup
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import com.aeriotv.android.core.media.server.ServerLibrary
import com.aeriotv.android.core.media.server.ServerRoute
import com.aeriotv.android.core.media.plex.PlexServer
import com.aeriotv.android.core.media.plex.PlexAccess
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

data class MediaServerUiState(
    /** The code to enter at plex.tv/link while a sign-in is waiting. */
    val code: String? = null,
    val busy: Boolean = false,
    val error: String? = null,
    /** Servers to choose from, when there is a choice to make. */
    val servers: List<PlexServer> = emptyList(),
    val libraries: List<ServerLibrary> = emptyList(),
    val route: ServerRoute? = null,
    val serverHasPass: Boolean = false,
)

@HiltViewModel
class MediaServerViewModel @Inject constructor(
    private val repository: MediaServerRepository,
    private val library: com.aeriotv.android.core.media.MediaServerLibrary,
    private val seerr: com.aeriotv.android.core.media.seerr.SeerrRepository,
    private val share: MediaServerShare,
    private val profileStore: com.aeriotv.android.core.profiles.ProfileStore,
) : ViewModel() {
    /** Another device's setup is here, waiting for a sign-in. */
    val waitingForSignIn = share.document
        .map { SharedSetup.plexOf(share.current()) != null }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), false)
    val setup = repository.store.plex.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null as PlexSetup?)

    private val _ui = MutableStateFlow(MediaServerUiState())
    val ui = _ui.asStateFlow()

    private var signInJob: Job? = null
    private var refreshJob: Job? = null
    private val choosing = Mutex()

    fun signIn() {
        signInJob?.cancel()
        signInJob = viewModelScope.launch {
            _ui.value = MediaServerUiState(busy = true)
            val client = repository.client()
            val pin = client.createPin() ?: return@launch fail("Could not reach Plex. Check the connection and try again.")
            _ui.value = MediaServerUiState(code = pin.code)
            var token: String? = null
            var tries = 0
            while (token == null && tries++ < PIN_TRIES) {
                delay(PIN_INTERVAL_MS)
                token = client.checkPin(pin)
            }
            if (token == null) return@launch fail("The code expired. Try again to get a new one.")
            _ui.value = MediaServerUiState(busy = true)
            val account = client.account(token) ?: return@launch fail("Signed in, but Plex did not return the account. Try again.")
            repository.store.signIn(token, account.name, account.subscriptionActive)
            share.applyWaiting(com.aeriotv.android.core.media.server.ServerKind.PLEX)
            val picked = repository.store.plex.first()?.server
            if (picked == null) loadServers(token, pickOnlyOne = true) else refresh()
        }
    }

    fun cancelSignIn() {
        signInJob?.cancel()
        _ui.update { it.copy(code = null, busy = false) }
    }

    fun chooseServer() {
        viewModelScope.launch {
            val token = setup.value?.accountToken ?: return@launch
            loadServers(token, pickOnlyOne = false)
        }
    }

    fun pick(server: PlexServer) {
        viewModelScope.launch { use(server) }
    }

    /** Connects to the saved server and lists its libraries. */
    fun refresh() {
        refreshJob?.cancel()
        refreshJob = viewModelScope.launch {
            _ui.update { it.copy(busy = true, error = null) }
            // This is the Plex settings screen: its own server, not every one set up.
            val session = repository.sessionForTag(com.aeriotv.android.core.media.server.ServerRef.PLEX_TAG, reconnect = true)
            if (session == null) {
                _ui.update { it.copy(busy = false, route = null, error = UNREACHABLE) }
                return@launch
            }
            val libraries = session.libraries()
            _ui.update {
                it.copy(
                    busy = false,
                    libraries = libraries.orEmpty(),
                    route = session.route,
                    serverHasPass = session.serverHasPass,
                    error = if (libraries == null) "Connected, but the libraries could not be read." else null,
                )
            }
        }
    }

    fun toggleLibrary(key: String) {
        viewModelScope.launch {
            // One change at a time, each on what the last one stored: two quick presses both count.
            choosing.withLock {
                val all = _ui.value.libraries.map { it.key }.toSet()
                val chosen = repository.store.plex.first()?.libraryKeys ?: all
                repository.store.setLibraries(if (key in chosen) chosen - key else chosen + key)
                share.plexChanged()
            }
        }
    }

    val perProfile = repository.store.perProfile
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), false)

    /** Each profile signs in on its own (on), or all share the one sign-in (off). */
    fun setPerProfile(on: Boolean) {
        viewModelScope.launch {
            repository.store.setPerProfile(on)
            share.perProfileChanged(on)
        }
    }

    /** Whether there is more than one profile, so "Apply to all profiles" has someone to apply to. */
    val hasOtherProfiles = profileStore.profiles
        .map { list -> list.any { !it.isDefault } }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), false)

    /** Copies this profile's Plex sign-in to every other profile. "" is the default profile. */
    fun applyToAllProfiles() {
        viewModelScope.launch {
            repository.store.applyToProfiles(listOf("") + profileStore.profiles.value.filter { !it.isDefault }.map { it.id })
        }
    }

    val playlistWatch = repository.store.playlistWatch
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), true)

    fun setPlaylistWatch(enabled: Boolean) {
        viewModelScope.launch { repository.store.setReportsPlaylistWatch(enabled) }
    }

    fun signOut() {
        signInJob?.cancel()
        // An answer still on its way would draw the libraries of the account that just left.
        refreshJob?.cancel()
        viewModelScope.launch {
            // The request server signed in with the Plex account goes too; one signed in with
            // another server stays.
            val request = seerr.store.setup.first()
            if (request?.viaPlex == true) share.seerrRemoved()
            if (setup.value?.server != null) share.plexRemoved()
            if (request?.viaPlex != false) seerr.disconnect()
            repository.signOut()
            library.clear()
            _ui.value = MediaServerUiState()
        }
    }

    private suspend fun loadServers(token: String, pickOnlyOne: Boolean) {
        _ui.update { it.copy(busy = true, error = null, code = null) }
        val servers = repository.client().servers(token)
        when {
            servers == null -> fail("Could not get your servers from Plex.")
            servers.isEmpty() -> fail("This Plex account has no server it can use.")
            servers.size == 1 && pickOnlyOne -> use(servers.first())
            else -> _ui.update { it.copy(busy = false, servers = servers) }
        }
    }

    private suspend fun use(server: PlexServer) {
        _ui.update { it.copy(busy = true, error = null) }
        repository.store.setServer(server)
        share.plexChanged()
        _ui.update { it.copy(servers = emptyList(), libraries = emptyList()) }
        refresh()
    }

    private fun fail(message: String) {
        _ui.update { it.copy(busy = false, code = null, error = message) }
    }

    private companion object {
        const val PIN_INTERVAL_MS = 2_000L
        const val PIN_TRIES = 150
        const val UNREACHABLE = "The server cannot be reached right now."
    }
}
