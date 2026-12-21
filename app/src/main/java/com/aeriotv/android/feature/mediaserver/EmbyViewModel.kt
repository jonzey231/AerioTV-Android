package com.aeriotv.android.feature.mediaserver

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.flow.first
import com.aeriotv.android.core.media.emby.EmbyAccess
import com.aeriotv.android.core.media.emby.EmbyConnect
import com.aeriotv.android.core.media.emby.EmbyConnectAccount
import com.aeriotv.android.core.media.emby.EmbyConnectServer
import com.aeriotv.android.core.media.emby.EmbyPin
import com.aeriotv.android.core.media.emby.EmbyPlayback
import com.aeriotv.android.core.media.emby.EmbyServer
import com.aeriotv.android.core.media.emby.EmbySetup
import com.aeriotv.android.core.media.emby.EmbyUser
import com.aeriotv.android.core.media.server.ServerKind
import com.aeriotv.android.core.media.server.ServerLibrary
import com.aeriotv.android.core.media.server.ServerRoute
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * Settings > Media Server Integration, the Emby part: find a server on the home network, type an
 * address, or use an Emby Connect code; then pick who is watching. A password is sent once and
 * never kept.
 */
@HiltViewModel
class EmbyViewModel @Inject constructor(
    private val access: EmbyAccess,
    store: com.aeriotv.android.core.media.MediaServerStore,
    private val share: com.aeriotv.android.core.media.share.MediaServerShare,
    private val seerr: com.aeriotv.android.core.media.seerr.SeerrRepository,
) : ViewModel() {
    /** Where the sign-in stands. [Idle] is signed out, or signed in when [setup] is set. */
    sealed interface Step {
        data object Idle : Step
        data class Choosing(val found: List<EmbyServer>, val searching: Boolean) : Step
        data object Address : Step
        data class Users(val server: EmbyServer, val users: List<EmbyUser>) : Step
        data class Password(val server: EmbyServer, val userName: String?) : Step
        data class Code(val code: String) : Step
        data class ConnectServers(val servers: List<EmbyConnectServer>) : Step
    }

    data class Ui(
        val step: Step = Step.Idle,
        val busy: Boolean = false,
        val error: String? = null,
        val libraries: List<ServerLibrary> = emptyList(),
    )

    private val _ui = MutableStateFlow(Ui())
    val ui: StateFlow<Ui> = _ui.asStateFlow()

    val setup: StateFlow<EmbySetup?> = store.account(ServerKind.EMBY).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    private var job: Job? = null
    private var account: EmbyConnectAccount? = null

    /** The route of the server signed in to, from its address. */
    fun route(setup: EmbySetup): ServerRoute = EmbyPlayback.route(setup.server.address)

    /** "Sign In to Emby": look on the home network first. */
    fun start() = run(Step.Choosing(emptyList(), searching = true)) {
        val found = access.find()
        _ui.update { it.copy(step = Step.Choosing(found, searching = false)) }
    }

    fun typeAddress() = show(Step.Address)

    fun submitAddress(typed: String) = run(busy = true) {
        val server = access.serverAt(typed) ?: return@run fail("No Emby server answered at that address. Check it and try again.")
        loadUsers(server)
    }

    fun choose(server: EmbyServer) = run(busy = true) { loadUsers(server) }

    private suspend fun loadUsers(server: EmbyServer) {
        // A server that hides its user list still signs in by name.
        val users = access.users(server).orEmpty()
        _ui.update { it.copy(step = if (users.isEmpty()) Step.Password(server, null) else Step.Users(server, users), busy = false, error = null) }
    }

    /** A user with no password signs in at once; otherwise the password is asked for. */
    fun pick(server: EmbyServer, user: EmbyUser) {
        if (user.hasPassword) show(Step.Password(server, user.name)) else signIn(server, user.name, "")
    }

    fun anotherUser(server: EmbyServer) = show(Step.Password(server, null))

    fun signIn(server: EmbyServer, userName: String, password: String) = run(busy = true) {
        if (userName.isBlank()) return@run fail("Enter a user name.")
        if (!access.signIn(server, userName.trim(), password)) {
            return@run fail("Emby did not accept that name and password. Check them and try again.")
        }
        finish()
    }

    /** "Sign In with Emby Connect": show a code, then wait for it to be entered. */
    fun startConnect() = run(busy = true) {
        val connect = access.connect()
        val pin = connect.createPin() ?: return@run fail("Could not reach Emby Connect. Check the connection and try again.")
        _ui.update { it.copy(step = Step.Code(pin.code), busy = false, error = null) }
        waitFor(connect, pin)
    }

    private suspend fun waitFor(connect: EmbyConnect, pin: EmbyPin) {
        while (true) {
            delay(POLL_MS)
            when (connect.check(pin)) {
                EmbyConnect.PinState.CONFIRMED -> break
                EmbyConnect.PinState.EXPIRED -> return fail("That code expired. Start again for a new one.")
                // No answer: keep waiting; the person may still be typing it in.
                EmbyConnect.PinState.WAITING, null -> Unit
            }
        }
        _ui.update { it.copy(busy = true) }
        val signedIn = connect.account(pin) ?: return fail("Emby Connect did not finish signing in. Try again.")
        account = signedIn
        val servers = connect.servers(signedIn) ?: return fail("Could not get your servers from Emby Connect.")
        when (servers.size) {
            0 -> fail("This Emby Connect account has no server it can use.")
            1 -> join(servers.single())
            else -> _ui.update { it.copy(step = Step.ConnectServers(servers), busy = false, error = null) }
        }
    }

    fun pickConnectServer(server: EmbyConnectServer) = run(busy = true) { join(server) }

    private suspend fun join(server: EmbyConnectServer) {
        val signedIn = account ?: return fail("Start again for a new code.")
        if (!access.join(server, signedIn)) return fail("Could not reach ${server.name}. Check that it is on, then try again.")
        account = null
        finish()
    }

    private fun finish() {
        _ui.update { Ui() }
        // Not the sign-in's job: leaving the page must not stop this half way.
        viewModelScope.launch {
            // Other devices pick the sign-in up, and what they shared that waited for Emby is taken.
            share.serverChanged(ServerKind.EMBY)
            share.applyWaiting(ServerKind.EMBY)
            loadLibraries()
        }
    }

    fun cancel() {
        job?.cancel()
        account = null
        _ui.update { Ui(libraries = it.libraries) }
    }

    fun signOut() {
        job?.cancel()
        _ui.update { it.copy(busy = true, error = null) }
        // Not the sign-in's job: leaving the page must not stop a sign-out half way.
        viewModelScope.launch { forget() }
    }

    private suspend fun forget() {
        // The request server signed in with the Emby account goes too.
        val viaEmby = seerr.store.setup.first()?.serverKind == ServerKind.EMBY.label
        if (viaEmby) {
            share.seerrRemoved()
            seerr.disconnect()
        }
        share.serverRemoved(ServerKind.EMBY)
        access.signOut()
        _ui.update { Ui() }
    }

    /** Reads the server's libraries for the choice below the sign-in; nothing when signed out. */
    fun refresh() = viewModelScope.launch { loadLibraries() }

    private suspend fun loadLibraries() {
        val libraries = access.libraries() ?: return
        _ui.update { it.copy(libraries = libraries) }
    }

    fun toggleLibrary(key: String) = viewModelScope.launch {
        val all = _ui.value.libraries.map { it.key }.toSet()
        val current = setup.value?.libraryKeys ?: all
        val next = if (key in current) current - key else current + key
        // The library reads the new choice from the setup; all chosen is stored as "all".
        access.setLibraries(next.takeUnless { it == all })
        share.serverChanged(ServerKind.EMBY)
    }

    private fun show(step: Step) {
        job?.cancel()
        _ui.update { it.copy(step = step, busy = false, error = null) }
    }

    private fun fail(message: String) {
        _ui.update { it.copy(busy = false, error = message) }
    }

    private fun run(step: Step? = null, busy: Boolean = false, block: suspend () -> Unit) {
        job?.cancel()
        _ui.update { it.copy(step = step ?: it.step, busy = busy, error = null) }
        job = viewModelScope.launch { block() }
    }

    override fun onCleared() {
        job?.cancel()
    }

    companion object {
        /** How often to ask whether the code has been entered. Emby's clients set no interval. */
        const val POLL_MS = 5_000L
    }
}
