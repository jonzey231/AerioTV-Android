package com.aeriotv.android.core.media.emby

import com.aeriotv.android.BuildConfig
import com.aeriotv.android.core.media.MediaServerRepository
import com.aeriotv.android.core.media.server.ServerLibrary
import kotlinx.coroutines.flow.first
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Setting up Emby: finding a server, signing in (a user and password, or an Emby Connect code),
 * choosing libraries and signing out. The screens call this; library, watch and playback use
 * the session from [MediaServerRepository] instead.
 */
@Singleton
class EmbyAccess internal constructor(
    private val repository: MediaServerRepository,
    private val transport: EmbyTransport,
    private val finder: EmbyFinder,
    private val connectService: String,
) {
    @Inject constructor(repository: MediaServerRepository, transport: EmbyTransport, finder: EmbyFinder) :
        this(repository, transport, finder, EmbyConnect.SERVICE)

    private val store get() = repository.store

    suspend fun client() = EmbyClient(transport, store.clientId(), BuildConfig.VERSION_NAME)

    suspend fun connect() = EmbyConnect(transport, store.clientId(), BuildConfig.VERSION_NAME, connectService)

    /** Servers on the home network. */
    suspend fun find(): List<EmbyServer> = finder.find()

    /**
     * The server at an address the person typed, read as Emby's own clients do: no scheme means
     * http, and no port means Emby's 8096. Null when nothing there answers as an Emby server.
     */
    suspend fun serverAt(typed: String): EmbyServer? {
        val address = normalize(typed) ?: return null
        val info = client().serverInfo(address) ?: return null
        return EmbyServer(info.id, info.name, address)
    }

    /** The users the server shows; null when it did not answer. */
    suspend fun users(server: EmbyServer): List<EmbyUser>? = client().publicUsers(server.address)

    /** Signs in as [userName]; the password is sent once and not kept. False when it was refused. */
    suspend fun signIn(server: EmbyServer, userName: String, password: String): Boolean {
        val signIn = client().signIn(server.address, userName, password) ?: return false
        store.signInEmby(server.copy(id = signIn.serverId.ifBlank { server.id }), signIn)
        return true
    }

    /**
     * Joins a server of an Emby Connect account: the home address first, then the one away from
     * home, each checked to be that server. False when neither answered or the server refused.
     */
    suspend fun join(server: EmbyConnectServer, account: EmbyConnectAccount): Boolean {
        val client = client()
        for (address in listOfNotNull(server.localAddress, server.remoteAddress).mapNotNull(::normalize).distinct()) {
            val info = client.serverInfo(address) ?: continue
            if (!info.id.equals(server.id, ignoreCase = true)) continue
            val signIn = client.connectExchange(address, server, account) ?: return false
            store.signInEmby(EmbyServer(server.id, server.name, address), signIn)
            return true
        }
        return false
    }

    /** The libraries of the server signed in to; null when it did not answer or none is. */
    suspend fun libraries(): List<ServerLibrary>? {
        val setup = store.emby.first() ?: return null
        val client = client()
        return client.libraries(client.base(setup.server.address), setup.token, setup.userId)
    }

    suspend fun setLibraries(keys: Set<String>?) = store.setEmbyLibraries(keys)

    suspend fun signOut() = repository.signOutEmby()

    companion object {
        /** "192.168.1.20" to "http://192.168.1.20:8096"; null for something that is not an address. */
        fun normalize(typed: String): String? {
            val trimmed = typed.trim().trimEnd('/').removeSuffix("/emby").removeSuffix("/Emby").trimEnd('/')
            if (trimmed.isEmpty() || trimmed.any { it.isWhitespace() }) return null
            val withScheme = if ("://" in trimmed) trimmed else "http://$trimmed"
            val uri = runCatching { java.net.URI(withScheme) }.getOrNull() ?: return null
            val host = uri.host ?: return null
            if (uri.scheme != "http" && uri.scheme != "https") return null
            val port = if (uri.port != -1 || "://" in trimmed) uri.port else DEFAULT_PORT
            val path = uri.rawPath.orEmpty().trimEnd('/')
            val hostPart = if (':' in host && !host.startsWith("[")) "[$host]" else host
            return "${uri.scheme}://$hostPart" + (if (port != -1) ":$port" else "") + path
        }

        const val DEFAULT_PORT = 8096
    }
}
