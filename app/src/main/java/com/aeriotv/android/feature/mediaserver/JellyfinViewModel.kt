package com.aeriotv.android.feature.mediaserver

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.aeriotv.android.core.media.MediaServerStore
import com.aeriotv.android.core.media.jellyfin.JellyfinAccess
import com.aeriotv.android.core.media.jellyfin.JellyfinCode
import com.aeriotv.android.core.media.jellyfin.JellyfinCodeState
import com.aeriotv.android.core.media.seerr.SeerrRepository
import com.aeriotv.android.core.media.server.ServerKind
import com.aeriotv.android.core.media.server.ServerLibrary
import com.aeriotv.android.core.media.server.ServerPlayback
import com.aeriotv.android.core.media.server.ServerRoute
import com.aeriotv.android.core.media.server.ServerUser
import com.aeriotv.android.core.media.server.UserServer
import com.aeriotv.android.core.media.server.UserServerSetup
import com.aeriotv.android.core.media.share.MediaServerShare
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * Settings > Media Server Integration, the Jellyfin part: find a server on the home network or type
 * its address, then sign in with a Quick Connect code or a user and password. Nothing is asked of
 * any server until the person starts. A password is sent once and never kept.
 */
@HiltViewModel
class JellyfinViewModel @Inject constructor(
    private val access: JellyfinAccess,
    store: MediaServerStore,
    private val share: MediaServerShare,
    private val seerr: SeerrRepository,
) : ViewModel() {
    /** Where the sign-in stands. [Idle] is signed out, or signed in when [setup] is set. */
    sealed interface Step {
        data object Idle : Step
        data class Choosing(val found: List<UserServer>, val searching: Boolean) : Step
        data object Address : Step
        data class Code(val server: UserServer, val code: String) : Step
        data class Users(val server: UserServer, val users: List<ServerUser>) : Step
        data class Password(val server: UserServer, val userName: String?) : Step
    }

    data class Ui(
        val step: Step = Step.Idle,
        val busy: Boolean = false,
        val error: String? = null,
        val libraries: List<ServerLibrary> = emptyList(),
    )

    private val _ui = MutableStateFlow(Ui())
    val ui: StateFlow<Ui> = _ui.asStateFlow()

    val setup: StateFlow<UserServerSetup?> =
        store.account(ServerKind.JELLYFIN).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    private var job: Job? = null

    /** The route of the server signed in to, from its address. */
    fun route(setup: UserServerSetup): ServerRoute = ServerPlayback.route(setup.server.address)

    /** "Sign In to Jellyfin": look on the home network first. */
    fun start() = run(Step.Choosing(emptyList(), searching = true)) {
        val found = access.find()
        _ui.update { it.copy(step = Step.Choosing(found, searching = false)) }
    }

    fun typeAddress() = show(Step.Address)

    fun submitAddress(typed: String) = run(busy = true) {
        val server = access.serverAt(typed)
            ?: return@run fail("No Jellyfin server answered at that address. Check it and try again.")
        signInTo(server)
    }

    fun choose(server: UserServer) = run(busy = true) { signInTo(server) }

    /** A code where the server offers one: nothing to type here. Otherwise a user and password. */
    private suspend fun signInTo(server: UserServer) {
        val code = if (access.offersCode(server) == true) access.newCode(server) else null
        if (code != null) return waitFor(server, code)
        val users = access.users(server)
            ?: return fail("Could not reach ${server.name}. Check that it is on, then try again.")
        showUsers(server, users)
    }

    /** Jellyfin hides its users unless the owner shows them: with none to pick, the name is asked for. */
    private fun showUsers(server: UserServer, users: List<ServerUser>) = _ui.update {
        it.copy(
            step = if (users.isEmpty()) Step.Password(server, null) else Step.Users(server, users),
            busy = false,
            error = null,
        )
    }

    private suspend fun waitFor(server: UserServer, first: JellyfinCode) {
        var code = first
        var shown = 1
        _ui.update { it.copy(step = Step.Code(server, code.code), busy = false, error = null) }
        while (true) {
            delay(POLL_MS)
            when (access.codeState(server, code)) {
                JellyfinCodeState.APPROVED -> break
                // Expired, or the server restarted: a new code takes its place.
                JellyfinCodeState.GONE -> {
                    if (shown++ == MAX_CODES) {
                        showUsers(server, access.users(server).orEmpty())
                        return fail("That code expired. Sign in with a password, or start again for a new code.")
                    }
                    code = access.newCode(server) ?: return showUsers(server, access.users(server).orEmpty())
                    _ui.update { it.copy(step = Step.Code(server, code.code)) }
                }
                // No answer: keep waiting; the person may still be typing it in.
                JellyfinCodeState.WAITING, JellyfinCodeState.UNREACHABLE -> Unit
            }
        }
        _ui.update { it.copy(busy = true) }
        if (access.signIn(server, code)) return finish()
        // The code is used up, so there is nothing left on that step to try again with.
        showUsers(server, access.users(server).orEmpty())
        fail("Jellyfin did not finish signing in with that code. Sign in with a password instead.")
    }

    /** "Use a Password Instead": the code on screen is dropped. */
    fun usePassword(server: UserServer) = run(busy = true) { showUsers(server, access.users(server).orEmpty()) }

    /** A user with no password signs in at once; otherwise the password is asked for. */
    fun pick(server: UserServer, user: ServerUser) {
        if (user.hasPassword) show(Step.Password(server, user.name)) else signIn(server, user.name, "")
    }

    fun anotherUser(server: UserServer) = show(Step.Password(server, null))

    fun signIn(server: UserServer, userName: String, password: String) = run(busy = true) {
        if (userName.isBlank()) return@run fail("Enter a user name.")
        if (!access.signIn(server, userName.trim(), password)) {
            return@run fail("Jellyfin did not accept that name and password. Check them and try again.")
        }
        finish()
    }

    private fun finish() {
        _ui.update { Ui() }
        // Not the sign-in's job: leaving the page must not stop this half way.
        viewModelScope.launch {
            // Other devices pick the sign-in up, and what they shared that waited for Jellyfin is taken.
            share.serverChanged(ServerKind.JELLYFIN)
            share.applyWaiting(ServerKind.JELLYFIN)
            loadLibraries()
        }
    }

    fun cancel() {
        job?.cancel()
        _ui.update { Ui(libraries = it.libraries) }
    }

    fun signOut() {
        job?.cancel()
        _ui.update { it.copy(busy = true, error = null) }
        // Not the sign-in's job: leaving the page must not stop a sign-out half way.
        viewModelScope.launch { forget() }
    }

    private suspend fun forget() {
        // The request server signed in with the Jellyfin account goes too.
        if (seerr.store.setup.first()?.serverKind == ServerKind.JELLYFIN.label) {
            share.seerrRemoved()
            seerr.disconnect()
        }
        share.serverRemoved(ServerKind.JELLYFIN)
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
        share.serverChanged(ServerKind.JELLYFIN)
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
        /** How often to ask whether the code was approved. */
        const val POLL_MS = 5_000L

        /** Codes shown one after another before a forgotten screen stops asking for more. */
        const val MAX_CODES = 3
    }
}
