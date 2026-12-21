package com.aeriotv.android.core.media

import com.aeriotv.android.BuildConfig
import com.aeriotv.android.core.media.emby.EmbyClient
import com.aeriotv.android.core.media.emby.EmbyProvider
import com.aeriotv.android.core.media.jellyfin.JellyfinAccess
import com.aeriotv.android.core.media.jellyfin.JellyfinProvider
import com.aeriotv.android.core.media.server.ServerKind
import com.aeriotv.android.core.media.plex.PlexClient
import com.aeriotv.android.core.media.plex.PlexEndpoints
import com.aeriotv.android.core.media.plex.PlexProvider
import com.aeriotv.android.core.media.plex.PlexTransport
import com.aeriotv.android.core.media.server.MediaServerProvider
import com.aeriotv.android.core.media.server.MediaServerSession
import com.aeriotv.android.core.media.server.ServerRef
import com.aeriotv.android.core.media.server.ServerSetup
import com.aeriotv.android.core.media.server.ServerTransport
import com.aeriotv.android.core.media.server.TaggedSession
import com.aeriotv.android.core.media.server.UserServer
import com.aeriotv.android.core.media.server.UserSignIn
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The media server connections, one per server kind signed in. Nothing here runs until a screen
 * asks for it, so a user who has not signed in pays nothing.
 *
 * A server title is named by its [ServerRef] global key; [sessionFor] finds the server it is on.
 */
@Singleton
class MediaServerRepository internal constructor(
    val store: MediaServerStore,
    private val transport: PlexTransport,
    private val endpoints: PlexEndpoints,
    others: List<MediaServerProvider> = emptyList(),
) {
    @Inject constructor(store: MediaServerStore, transport: PlexTransport, endpoints: PlexEndpoints, servers: ServerTransport) :
        this(
            store, transport, endpoints,
            listOf(EmbyProvider(store) { embyClient(store, servers) }, JellyfinProvider(store) { JellyfinAccess.client(store, servers) }),
        )

    private val plex = PlexProvider(store) { client() }

    /** Every server kind, Plex first. */
    val providers: List<MediaServerProvider> = listOf(plex) + others

    private companion object {
        suspend fun embyClient(store: MediaServerStore, transport: ServerTransport) =
            EmbyClient(transport, store.clientId(), BuildConfig.VERSION_NAME)
    }

    /** The Plex account's own calls (sign-in, server list, watchlist). */
    suspend fun client(): PlexClient = PlexClient(transport, endpoints, store.clientId())

    /** Every server set up for the active profile. Empty when none is. */
    val setups: Flow<List<ServerSetup>> =
        combine(providers.map { it.setup }) { all -> all.filterNotNull() }.distinctUntilChanged()

    /**
     * A session for every server set up and reachable, in [ServerRef.order] of their tags. Asked
     * at once, so one slow server does not hold up the others.
     */
    suspend fun sessions(reconnect: Boolean = false): List<TaggedSession> = coroutineScope {
        providers.map { p -> async { connect(p, reconnect) } }.awaitAll()
            .filterNotNull()
            .sortedWith(compareBy(ServerRef.order) { ServerRef.global(it.tag, "") })
    }

    /**
     * Like [sessions], but only servers not of [kind]: those are never connected, so asking for
     * the other servers costs the left-out kind nothing.
     */
    suspend fun sessionsBut(kind: ServerKind): List<TaggedSession> = coroutineScope {
        providers.filter { it.kind != kind }.map { p -> async { connect(p, false) } }.awaitAll()
            .filterNotNull()
            .sortedWith(compareBy(ServerRef.order) { ServerRef.global(it.tag, "") })
    }

    /** The session of the server a global key belongs to; null when it is not set up or unreachable. */
    suspend fun sessionFor(key: String, reconnect: Boolean = false): TaggedSession? =
        sessionForTag(ServerRef.tagOf(key), reconnect)

    /** The session of the server tagged [tag]; null when it is not set up or unreachable. */
    suspend fun sessionForTag(tag: String, reconnect: Boolean = false): TaggedSession? {
        for (p in providers) {
            if (p.setup.first()?.tag != tag) continue
            return connect(p, reconnect)
        }
        return null
    }

    private suspend fun connect(p: MediaServerProvider, reconnect: Boolean): TaggedSession? =
        runCatching { p.session(reconnect) }
            .onFailure { if (it is kotlinx.coroutines.CancellationException) throw it }
            .getOrNull()?.let(::TaggedSession)

    /** Signs out of the server of [kind] on this profile, keeping the others. [at] as in [MediaServerStore.CHANGED_HERE]. */
    suspend fun signOut(kind: ServerKind, at: Long? = MediaServerStore.CHANGED_HERE) {
        forget(kind)
        store.signOut(kind, at)
    }

    /** Takes another device's sign-in to [kind]: one write, no request. A new token or server drops the cached session. */
    suspend fun adopt(kind: ServerKind, server: UserServer, signIn: UserSignIn, libraries: Set<String>?, stamp: Long) {
        val here = store.account(kind).first()
        if (here?.token != signIn.token || here.server != server) forget(kind)
        store.adopt(kind, server, signIn, libraries, stamp)
    }

    /** The settings page just heard from the server of [kind]: its titles are asked for again at once. */
    fun answered(kind: ServerKind) = providers.filter { it.kind == kind }.forEach { it.answered() }

    private fun forget(kind: ServerKind) = providers.filter { it.kind == kind }.forEach { it.forget() }

    /** Signs out of Plex on this profile. [at] as in [MediaServerStore.CHANGED_HERE]. */
    suspend fun signOut(at: Long? = MediaServerStore.CHANGED_HERE) {
        plex.forget()
        store.signOut(at)
    }
}
