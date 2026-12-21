package com.aeriotv.android.core.media.jellyfin

import com.aeriotv.android.BuildConfig
import com.aeriotv.android.core.media.MediaServerRepository
import com.aeriotv.android.core.media.MediaServerStore
import com.aeriotv.android.core.media.server.ServerAddress
import com.aeriotv.android.core.media.server.ServerKind
import com.aeriotv.android.core.media.server.ServerLibrary
import com.aeriotv.android.core.media.server.ServerTransport
import com.aeriotv.android.core.media.server.ServerUser
import com.aeriotv.android.core.media.server.UserServer
import com.aeriotv.android.core.media.server.UserSignIn
import kotlinx.coroutines.flow.first
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Setting up Jellyfin: finding a server, signing in (a Quick Connect code, or a user and
 * password), choosing libraries and signing out. The screens call this; library, watch and
 * playback use the session from [MediaServerRepository] instead.
 */
@Singleton
class JellyfinAccess @Inject constructor(
    private val repository: MediaServerRepository,
    private val transport: ServerTransport,
    private val finder: JellyfinFinder,
) {
    private val store get() = repository.store

    suspend fun client() = client(store, transport)

    /** Servers on the home network. */
    suspend fun find(): List<UserServer> = finder.find()

    /**
     * The server at an address the person typed: no scheme means http, and no port means
     * Jellyfin's 8096. Null when nothing there answers as such a server.
     */
    suspend fun serverAt(typed: String): UserServer? {
        val address = ServerAddress.normalize(typed) ?: return null
        val info = client().serverInfo(address) ?: return null
        return UserServer(info.id, info.name, address)
    }

    /** The users the server shows, often none: Jellyfin hides them unless its owner chose otherwise. Null when it did not answer. */
    suspend fun users(server: UserServer): List<ServerUser>? = client().publicUsers(server.address)

    /** Signs in as [userName]; the password is sent once and not kept. False when it was refused. */
    suspend fun signIn(server: UserServer, userName: String, password: String): Boolean =
        keep(server, client().signIn(server.address, userName, password))

    /** Whether the server lets a device sign in with a code; null when it did not answer. */
    suspend fun offersCode(server: UserServer): Boolean? = client().quickConnectOffered(server.address)

    /** A code to approve in a Jellyfin app the person is signed in to; null when the server gives none. */
    suspend fun newCode(server: UserServer): JellyfinCode? = client().newCode(server.address)

    /** What became of [code]; ask every few seconds while it is shown. */
    suspend fun codeState(server: UserServer, code: JellyfinCode): JellyfinCodeState = client().codeState(server.address, code)

    /** Signs in with an approved [code]. False when the server refused it. */
    suspend fun signIn(server: UserServer, code: JellyfinCode): Boolean = keep(server, client().signIn(server.address, code))

    private suspend fun keep(server: UserServer, signIn: UserSignIn?): Boolean {
        signIn ?: return false
        store.signInTo(ServerKind.JELLYFIN, server.copy(id = signIn.serverId), signIn)
        return true
    }

    /** The libraries of the server signed in to; null when it did not answer or none is. */
    suspend fun libraries(): List<ServerLibrary>? {
        val setup = store.account(ServerKind.JELLYFIN).first() ?: return null
        val client = client()
        return client.libraries(client.base(setup.server.address), setup.token, setup.userId)
    }

    suspend fun setLibraries(keys: Set<String>?) = store.setLibraries(ServerKind.JELLYFIN, keys)

    suspend fun signOut() = repository.signOut(ServerKind.JELLYFIN)

    companion object {
        internal suspend fun client(store: MediaServerStore, transport: ServerTransport) =
            JellyfinClient(transport, store.clientId(), BuildConfig.VERSION_NAME)
    }
}
