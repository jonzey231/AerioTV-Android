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
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * The setup step after Add Profiles: whether to show it, the request server search once a server is
 * signed in to, and the shared-account question. The Plex sign-in itself is [MediaServerViewModel]'s.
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

    private val asked = MutableStateFlow<ServerKind?>(null)
    private val via = requestPasswordKind(plex.store, seerr, asked)

    /** The server whose password the request server's sign-in takes; null when Plex signs in. */
    val passwordKind = via.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    val perProfile = plex.store.perProfile.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), false)

    fun open(playlistId: String, childOnly: Boolean) {
        if (_opening.value != null) return
        viewModelScope.launch {
            val signedIn = plex.store.plex.first()?.server != null || plex.store.accounts.first().isNotEmpty()
            val shared = SharedSetup.plexOf(share.current())
            val adults = profiles.forPlaylist(playlistId).count { it.effectiveRole() != ProfileRole.Child }
            _opening.value = Opening(
                kind = ServerSetupRule.kind(childOnly, signedIn, shared != null),
                sharedServerName = shared?.serverName,
                asksAboutAccounts = ServerSetupRule.asksAboutAccounts(adults),
            )
        }
    }

    /** The servers signed in to when the request server was last looked for. */
    private var lookedFrom: Set<String>? = null

    /**
     * After a sign-in: a request server another device uses was connected already, or one is looked
     * for. Not finding one stands until another server is signed in to, which is another place to look.
     */
    fun findRequests(playlistId: String) {
        if (_find.value != RequestFind.Idle && _find.value != RequestFind.NotFound) return
        val before = _find.value
        // Set at once, so a second call cannot start a second search.
        _find.value = RequestFind.Looking
        viewModelScope.launch {
            val from = signedInServers()
            if (from == lookedFrom) {
                _find.value = before
                return@launch
            }
            lookedFrom = from
            _error.value = null
            // The sign-in applies another device's request server; give it a moment to land.
            here()?.let {
                _find.value = it
                return@launch
            }
            val server = plex.store.plex.first()?.server
            val plexUris = server?.connections.orEmpty().sortedByDescending { it.local }.map { it.uri }
            val others = plex.store.accounts.first().values.map { it.server.address }
            val dispatcharr = playlists.playlistById(playlistId)?.let { row ->
                runCatching { playlists.effectiveBaseUrl(row) }.getOrNull()
            }
            val finder = SeerrFinder { url -> SeerrClient(transport, url).reachable() }
            val url = finder.find(SeerrFinder.candidates(plexUris + others, listOfNotNull(dispatcharr)))
            here()?.let {
                _find.value = it
                return@launch
            }
            _find.value = if (url != null) RequestFind.Found(url) else RequestFind.NotFound
            // Another server was signed in to while this one was being tried.
            if (url == null && signedInServers() != from) findRequests(playlistId)
        }
    }

    private suspend fun signedInServers(): Set<String> =
        listOfNotNull(plex.store.plex.first()?.server?.id).plus(plex.store.accounts.first().values.map { it.server.id }).toSet()

    /** The request server already set up here; one another device signed in to may still need its password. */
    private suspend fun here(): RequestFind? = seerr.store.setup.first()?.let {
        if (it.session == null && !it.viaPlex) RequestFind.Found(it.baseUrl) else RequestFind.Connected
    }

    /**
     * "Use It", or Connect with a typed address. The sign-in is the Plex account's, else the account
     * [passwordKind] names with its [password], sent once and not kept.
     */
    fun connect(address: String, password: String = "") {
        viewModelScope.launch {
            val before = _find.value
            _error.value = null
            _find.value = RequestFind.Looking
            val kind = via.first()
            val result = when {
                kind == null -> seerr.connect(address)
                seerr.store.setup.first()?.baseUrl == address -> seerr.renewWithPassword(kind, password)
                else -> seerr.connectWithPassword(kind, address, "", password)
            }
            when (result) {
                SeerrConnect.Ok -> {
                    share.seerrChanged()
                    _find.value = RequestFind.Connected
                }
                is SeerrConnect.Failed -> {
                    result.needs?.let { asked.value = it }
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
