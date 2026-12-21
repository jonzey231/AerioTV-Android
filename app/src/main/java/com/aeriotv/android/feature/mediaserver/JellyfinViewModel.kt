package com.aeriotv.android.feature.mediaserver

import com.aeriotv.android.core.media.MediaServerStore
import com.aeriotv.android.core.media.jellyfin.JellyfinAccess
import com.aeriotv.android.core.media.jellyfin.JellyfinCode
import com.aeriotv.android.core.media.jellyfin.JellyfinCodeState
import com.aeriotv.android.core.media.seerr.SeerrRepository
import com.aeriotv.android.core.media.server.ServerKind
import com.aeriotv.android.core.media.server.ServerPlayback
import com.aeriotv.android.core.media.server.ServerRoute
import com.aeriotv.android.core.media.server.ServerUser
import com.aeriotv.android.core.media.server.UserServer
import com.aeriotv.android.core.media.server.UserServerSetup
import com.aeriotv.android.core.media.share.MediaServerShare
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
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
    share: MediaServerShare,
    seerr: SeerrRepository,
) : UserServerViewModel<JellyfinViewModel.Step>(ServerKind.JELLYFIN, Step.Idle, store, share, seerr) {
    /** Where the sign-in stands. [Idle] is signed out, or signed in when [setup] is set. */
    sealed interface Step {
        data object Idle : Step
        data class Choosing(val found: List<UserServer>, val searching: Boolean) : Step
        data object Address : Step
        data class Code(val server: UserServer, val code: String) : Step
        data class Users(val server: UserServer, val users: List<ServerUser>) : Step
        data class Password(val server: UserServer, val userName: String?) : Step
    }

    /** The route of the server signed in to, from its address. */
    fun route(setup: UserServerSetup): ServerRoute = ServerPlayback.route(setup.server.address)

    /** "Sign In to Jellyfin": look on the home network first. */
    fun start() = run(Step.Choosing(emptyList(), searching = true)) {
        val found = access.find()
        state.update { it.copy(step = Step.Choosing(found, searching = false)) }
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
    private fun showUsers(server: UserServer, users: List<ServerUser>) = state.update {
        it.copy(
            step = if (users.isEmpty()) Step.Password(server, null) else Step.Users(server, users),
            busy = false,
            error = null,
        )
    }

    private suspend fun waitFor(server: UserServer, first: JellyfinCode) {
        var code = first
        var shown = 1
        state.update { it.copy(step = Step.Code(server, code.code), busy = false, error = null) }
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
                    state.update { it.copy(step = Step.Code(server, code.code)) }
                }
                // No answer: keep waiting; the person may still be typing it in.
                JellyfinCodeState.WAITING, JellyfinCodeState.UNREACHABLE -> Unit
            }
        }
        state.update { it.copy(busy = true) }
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

    override suspend fun readLibraries() = access.libraries()

    override suspend fun answers(address: String) = access.serverAt(address) != null

    override suspend fun forgetSignIn() = access.signOut()

    companion object {
        /** How often to ask whether the code was approved. */
        const val POLL_MS = 5_000L

        /** Codes shown one after another before a forgotten screen stops asking for more. */
        const val MAX_CODES = 3
    }
}
