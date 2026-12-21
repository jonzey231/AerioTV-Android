package com.aeriotv.android.feature.mediaserver

import com.aeriotv.android.core.media.seerr.SeerrRepository
import com.aeriotv.android.core.media.share.MediaServerShare
import com.aeriotv.android.core.media.MediaServerStore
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
import com.aeriotv.android.core.media.server.ServerRoute
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.update
import javax.inject.Inject

/**
 * Settings > Media Server Integration, the Emby part: find a server on the home network, type an
 * address, or use an Emby Connect code; then pick who is watching. A password is sent once and
 * never kept.
 */
@HiltViewModel
class EmbyViewModel @Inject constructor(
    private val access: EmbyAccess,
    store: MediaServerStore,
    share: MediaServerShare,
    seerr: SeerrRepository,
) : UserServerViewModel<EmbyViewModel.Step>(ServerKind.EMBY, Step.Idle, store, share, seerr) {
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

    private var account: EmbyConnectAccount? = null

    /** The route of the server signed in to, from its address. */
    fun route(setup: EmbySetup): ServerRoute = EmbyPlayback.route(setup.server.address)

    /** "Sign In to Emby": look on the home network first. */
    fun start() = run(Step.Choosing(emptyList(), searching = true)) {
        val found = access.find()
        state.update { it.copy(step = Step.Choosing(found, searching = false)) }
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
        state.update { it.copy(step = if (users.isEmpty()) Step.Password(server, null) else Step.Users(server, users), busy = false, error = null) }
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
        state.update { it.copy(step = Step.Code(pin.code), busy = false, error = null) }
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
        state.update { it.copy(busy = true) }
        val signedIn = connect.account(pin) ?: return fail("Emby Connect did not finish signing in. Try again.")
        account = signedIn
        val servers = connect.servers(signedIn) ?: return fail("Could not get your servers from Emby Connect.")
        when (servers.size) {
            0 -> fail("This Emby Connect account has no server it can use.")
            1 -> join(servers.single())
            else -> state.update { it.copy(step = Step.ConnectServers(servers), busy = false, error = null) }
        }
    }

    fun pickConnectServer(server: EmbyConnectServer) = run(busy = true) { join(server) }

    private suspend fun join(server: EmbyConnectServer) {
        val signedIn = account ?: return fail("Start again for a new code.")
        if (!access.join(server, signedIn)) return fail("Could not reach ${server.name}. Check that it is on, then try again.")
        account = null
        finish()
    }

    override fun cancel() {
        super.cancel()
        account = null
    }

    override suspend fun readLibraries() = access.libraries()

    override suspend fun answers(address: String) = access.serverAt(address) != null

    override suspend fun forgetSignIn() = access.signOut()

    companion object {
        /** How often to ask whether the code has been entered. Emby's clients set no interval. */
        const val POLL_MS = 5_000L
    }
}
