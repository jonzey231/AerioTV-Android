package com.aeriotv.android.core.media.share

import com.aeriotv.android.core.media.MediaScope
import com.aeriotv.android.core.media.MediaServerRepository
import com.aeriotv.android.core.media.seerr.SeerrStore
import com.aeriotv.android.core.media.server.ServerKind
import com.aeriotv.android.core.media.server.UserServer
import com.aeriotv.android.core.media.server.UserServerSetup
import com.aeriotv.android.core.media.server.UserSignIn
import com.aeriotv.android.core.media.state.ServerNaming
import kotlinx.coroutines.flow.first
import kotlinx.serialization.json.JsonObject
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Keeps the active profile's sign-ins to servers other than Plex in step with its Dispatcharr Sync
 * data, the way [PlexAccountSync] does for Plex: the default profile carries the shared sign-in,
 * another profile one only while each has its own. Each kind of server is on its own. Taking a
 * sign-in in makes no request; the server is first asked when a screen needs it.
 */
@Singleton
class UserAccountSync @Inject constructor(
    private val servers: MediaServerRepository,
    private val seerr: SeerrStore,
) {
    private fun carries(isBase: Boolean) = isBase || MediaScope.perProfile.value

    /** This profile's part to send for each kind that has something to say. */
    suspend fun outgoing(isBase: Boolean): Map<ServerKind, JsonObject> {
        if (!carries(isBase)) return emptyMap()
        return servers.store.accountStates().mapValues { (kind, state) ->
            UserAccountPart.encode(state.setup?.let { travelling(kind, it) }, state.changedAt)
        }
    }

    /** The sign-in to [kind] here, as it travels; null when signed out. */
    suspend fun signedIn(kind: ServerKind): UserAccountPart.Account? =
        servers.store.account(kind).first()?.let { travelling(kind, it) }

    private suspend fun travelling(kind: ServerKind, setup: UserServerSetup) =
        UserAccountPart.Account(
            token = setup.token,
            userId = setup.userId,
            userName = setup.userName,
            serverId = setup.server.id,
            serverName = setup.server.name,
            address = setup.server.address,
            libraries = setup.libraryKeys,
            // The request server's session, when it was signed in to with this account.
            seerrSession = seerr.setup.first()?.takeIf { it.serverKind == kind.label }?.session,
        )

    /**
     * Takes in [part] from another device. [separateOff] is true when separate accounts are off, so
     * another profile's sign-in is left alone. Returns true when this device holds the newer change,
     * and true in [PlexAccountSync.Result.signedIn] when a sign-in was taken.
     */
    suspend fun receive(kind: ServerKind, part: JsonObject, isBase: Boolean, separateOff: Boolean): PlexAccountSync.Result {
        val account = UserAccountPart.account(part, kind)
        if (!carries(isBase)) {
            if (separateOff || account == null) return PlexAccountSync.Result()
            servers.store.setPerProfile(true)
        }
        val localAt = servers.store.accountStamp(kind)
        val here = servers.store.account(kind).first()
        val remoteAt = UserAccountPart.changedAt(part)
        if (!PlexAccountPart.takes(remoteAt, localAt, here != null)) {
            // A request session the other device has and this one lost is still worth taking.
            account?.let { takeSeerrSession(kind, it) }
            return PlexAccountSync.Result(localIsNewer = localAt > remoteAt)
        }
        if (account == null) {
            if (here == null || !UserAccountPart.isRemoved(part)) return PlexAccountSync.Result()
            // Requests signed in to with that account end with it.
            if (seerr.setup.first()?.serverKind == kind.label) {
                seerr.disconnect()
                ServerNaming.requestsGoTo(null)
            }
            servers.signOut(kind)
            servers.store.setAccountStamp(kind, remoteAt)
            return PlexAccountSync.Result()
        }
        adopt(kind, account, remoteAt)
        takeSeerrSession(kind, account)
        return PlexAccountSync.Result(signedIn = true)
    }

    /**
     * Fills in the request server's session when it is signed in to with [kind] and has none here.
     * Called again once the shared request server has been set up, which may come after the sign-in.
     */
    suspend fun takeSeerrSession(kind: ServerKind, account: UserAccountPart.Account) {
        val session = account.seerrSession ?: return
        val here = seerr.setup.first() ?: return
        if (here.serverKind == kind.label && here.session == null) seerr.renewSession(session)
    }

    /** Takes a sign-in from the Drive file when this device has none. No request is made. */
    suspend fun takeFromDrive(kind: ServerKind, account: UserAccountPart.Account) {
        if (servers.store.account(kind).first() != null) return
        // The Drive file holds no time: kept as oldest, so this device sends nothing and any synced
        // copy of the same sign-in wins.
        adopt(kind, account, 0L)
    }

    private suspend fun adopt(kind: ServerKind, account: UserAccountPart.Account, stamp: Long) = servers.adopt(
        kind,
        UserServer(account.serverId, account.serverName, account.address),
        UserSignIn(account.token, account.userId, account.userName, account.serverId),
        account.libraries,
        stamp,
    )
}
