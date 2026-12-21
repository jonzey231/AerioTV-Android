package com.aeriotv.android.core.media.share

import com.aeriotv.android.core.media.MediaScope
import com.aeriotv.android.core.media.MediaServerRepository
import com.aeriotv.android.core.media.emby.EmbyServer
import com.aeriotv.android.core.media.emby.EmbySignIn
import com.aeriotv.android.core.media.seerr.SeerrStore
import com.aeriotv.android.core.media.server.ServerKind
import kotlinx.coroutines.flow.first
import kotlinx.serialization.json.JsonObject
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Keeps the active profile's Emby sign-in in step with its Dispatcharr Sync data, the way
 * [PlexAccountSync] does for Plex: the default profile carries the shared sign-in, another profile
 * one only while each has its own. Taking a sign-in in makes no request; the server is first asked
 * when a screen needs it.
 */
@Singleton
class EmbyAccountSync @Inject constructor(
    private val servers: MediaServerRepository,
    private val seerr: SeerrStore,
) {
    private fun carries(isBase: Boolean) = isBase || MediaScope.perProfile.value

    /** This profile's part to send, or null when it has nothing to say. */
    suspend fun outgoing(isBase: Boolean): JsonObject? {
        if (!carries(isBase)) return null
        val at = servers.store.embyAccountStamp()
        val setup = servers.store.emby.first()
        if (setup == null) return if (at > 0L) EmbyAccountPart.encode(null, at) else null
        val account = EmbyAccountPart.Account(
            token = setup.token,
            userId = setup.userId,
            userName = setup.userName,
            serverId = setup.server.id,
            serverName = setup.server.name,
            address = setup.server.address,
            libraries = setup.libraryKeys,
            seerrSession = embySeerrSession(),
        )
        return EmbyAccountPart.encode(account, at)
    }

    /** The request server's session, when it was signed in to with Emby. */
    private suspend fun embySeerrSession(): String? =
        seerr.setup.first()?.takeIf { it.serverKind == ServerKind.EMBY.label }?.session

    /**
     * Takes in [part] from another device. [separateOff] is true when separate accounts are off, so
     * another profile's sign-in is left alone. Returns true when this device holds the newer change,
     * and true in [Result.signedIn] when a sign-in was taken.
     */
    suspend fun receive(part: JsonObject, isBase: Boolean, separateOff: Boolean): PlexAccountSync.Result {
        if (!carries(isBase)) {
            if (separateOff || EmbyAccountPart.account(part) == null) return PlexAccountSync.Result()
            servers.store.setPerProfile(true)
        }
        val localAt = servers.store.embyAccountStamp()
        val here = servers.store.emby.first()
        val remoteAt = EmbyAccountPart.changedAt(part)
        val account = EmbyAccountPart.account(part)
        if (!PlexAccountPart.takes(remoteAt, localAt, here != null)) {
            // A request session the other device has and this one lost is still worth taking.
            account?.let { takeSeerrSession(it) }
            return PlexAccountSync.Result(localIsNewer = localAt > remoteAt)
        }
        if (account == null) {
            if (here == null || !EmbyAccountPart.isRemoved(part)) return PlexAccountSync.Result()
            servers.signOutEmby()
            servers.store.setEmbyAccountStamp(remoteAt)
            return PlexAccountSync.Result()
        }
        adopt(account, remoteAt)
        takeSeerrSession(account)
        return PlexAccountSync.Result(signedIn = true)
    }

    /**
     * Fills in the request server's session when it is the Emby-signed one and has none here. Called
     * again once the shared request server has been set up, which may come after the sign-in.
     */
    suspend fun takeSeerrSession(account: EmbyAccountPart.Account) {
        val session = account.seerrSession ?: return
        val here = seerr.setup.first() ?: return
        if (here.serverKind == ServerKind.EMBY.label && here.session == null) seerr.renewSession(session)
    }

    /** The sign-in the Drive file carries, from this profile; null when signed out. */
    suspend fun driveSignIn(): EmbyAccountPart.Account? = servers.store.emby.first()?.let { setup ->
        EmbyAccountPart.Account(
            setup.token, setup.userId, setup.userName, setup.server.id, setup.server.name,
            setup.server.address, setup.libraryKeys, embySeerrSession(),
        )
    }

    /** Takes a sign-in from the Drive file when this device has none. No request is made. */
    suspend fun takeFromDrive(account: EmbyAccountPart.Account) {
        if (servers.store.emby.first() != null) return
        // The Drive file holds no time: kept as oldest, so this device sends nothing and any synced
        // copy of the same sign-in wins.
        adopt(account, 0L)
    }

    private suspend fun adopt(account: EmbyAccountPart.Account, stamp: Long) = servers.adoptEmby(
        EmbyServer(account.serverId, account.serverName, account.address),
        EmbySignIn(account.token, account.userId, account.userName, account.serverId),
        account.libraries,
        stamp,
    )
}
