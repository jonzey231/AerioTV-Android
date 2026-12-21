package com.aeriotv.android.feature.mediaserver

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.aeriotv.android.core.data.repository.PlaylistRepository
import com.aeriotv.android.core.media.MediaServerRepository
import com.aeriotv.android.core.media.seerr.SeerrClient
import com.aeriotv.android.core.media.seerr.SeerrConnect
import com.aeriotv.android.core.media.seerr.SeerrFinder
import com.aeriotv.android.core.media.seerr.SeerrRepository
import com.aeriotv.android.core.media.seerr.SeerrTransport
import com.aeriotv.android.core.media.server.ServerKind
import com.aeriotv.android.core.media.share.MediaServerShare
import com.aeriotv.android.core.media.share.SharedSetup
import com.aeriotv.android.core.profiles.ProfileRole
import com.aeriotv.android.core.profiles.ProfileStore
import com.aeriotv.android.core.profiles.effectiveRole
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * The setup step after Add Profiles: whether to show it, the request server search once Plex or
 * Emby is signed in, and the shared-account question. The Plex sign-in itself is [MediaServerViewModel]'s.
 */
@HiltViewModel
class ServerSetupViewModel @Inject constructor(
    private val plex: MediaServerRepository,
    private val seerr: SeerrRepository,
    private val transport: SeerrTransport,
    private val share: MediaServerShare,
    private val playlists: PlaylistRepository,
    private val profiles: ProfileStore,
) : ViewModel() {

    data class Opening(val kind: ServerStepKind, val sharedServerName: String?, val asksAboutAccounts: Boolean)

    private val _opening = MutableStateFlow<Opening?>(null)
    /** Null until read. */
    val opening = _opening.asStateFlow()

    private val _find = MutableStateFlow<RequestFind>(RequestFind.Idle)
    val find = _find.asStateFlow()

    private val _error = MutableStateFlow<String?>(null)
    val error = _error.asStateFlow()

    val perProfile = plex.store.perProfile.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), false)

    /** The server whose account signs in to the request server: Plex's, unless [requestsViaEmby]. */
    val requestsKind = requestsViaEmby(plex.store, seerr)
        .map { if (it) ServerKind.EMBY.label else ServerKind.PLEX.label }
        .stateIn(viewModelScope, SharingStarted.Eagerly, ServerKind.PLEX.label)

    fun open(playlistId: String, childOnly: Boolean) {
        if (_opening.value != null) return
        viewModelScope.launch {
            val signedIn = plex.store.plex.first()?.server != null
            val shared = SharedSetup.plexOf(share.current())
            val adults = profiles.forPlaylist(playlistId).count { it.effectiveRole() != ProfileRole.Child }
            _opening.value = Opening(
                kind = ServerSetupRule.kind(childOnly, signedIn, shared != null),
                sharedServerName = shared?.serverName,
                asksAboutAccounts = ServerSetupRule.asksAboutAccounts(adults),
            )
        }
    }

    /** After a sign-in: a request server another device uses was connected already, or one is looked for. */
    fun findRequests(playlistId: String) {
        if (_find.value != RequestFind.Idle) return
        viewModelScope.launch {
            _find.value = RequestFind.Looking
            // The sign-in applies another device's request server; give it a moment to land.
            if (seerr.store.setup.first() != null) {
                _find.value = RequestFind.Connected
                return@launch
            }
            val server = plex.store.plex.first()?.server
            val plexUris = server?.connections.orEmpty().sortedByDescending { it.local }.map { it.uri }
            val embyUrl = plex.store.emby.first()?.server?.address
            val dispatcharr = playlists.playlistById(playlistId)?.let { row ->
                runCatching { playlists.effectiveBaseUrl(row) }.getOrNull()
            }
            val finder = SeerrFinder { url -> SeerrClient(transport, url).reachable() }
            val url = finder.find(SeerrFinder.candidates(plexUris + listOfNotNull(embyUrl), listOfNotNull(dispatcharr)))
            if (seerr.store.setup.first() != null) {
                _find.value = RequestFind.Connected
                return@launch
            }
            _find.value = if (url != null) RequestFind.Found(url) else RequestFind.NotFound
        }
    }

    /** "Use It", or Connect with a typed address. [password] is Emby's, sent once and not kept; Plex needs none. */
    fun connect(address: String, password: String) {
        viewModelScope.launch {
            val before = _find.value
            _error.value = null
            _find.value = RequestFind.Looking
            val viaEmby = requestsViaEmby(plex.store, seerr).first()
            when (val result = if (viaEmby) seerr.connectWithEmby(address, "", password) else seerr.connect(address)) {
                SeerrConnect.Ok -> {
                    share.seerrChanged()
                    _find.value = RequestFind.Connected
                }
                is SeerrConnect.Failed -> {
                    _error.value = result.message
                    _find.value = before
                }
            }
        }
    }

    /** "Each Their Own" turns on a Plex sign-in for each profile; "Same Account" keeps the one. */
    fun setPerProfile(on: Boolean) {
        viewModelScope.launch {
            plex.store.setPerProfile(on)
            share.perProfileChanged(on)
        }
    }
}
