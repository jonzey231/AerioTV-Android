package com.aeriotv.android.core.media

import com.aeriotv.android.BuildConfig
import com.aeriotv.android.core.media.emby.EmbyClient
import com.aeriotv.android.core.media.emby.EmbyProvider
import com.aeriotv.android.core.media.emby.EmbyTransport
import com.aeriotv.android.core.media.emby.EmbyServer
import com.aeriotv.android.core.media.emby.EmbySignIn
import com.aeriotv.android.core.media.server.ServerKind
import com.aeriotv.android.core.media.plex.PlexClient
import com.aeriotv.android.core.media.plex.PlexEndpoints
import com.aeriotv.android.core.media.plex.PlexProvider
import com.aeriotv.android.core.media.plex.PlexTransport
import com.aeriotv.android.core.media.server.MediaServerProvider
import com.aeriotv.android.core.media.server.MediaServerSession
import com.aeriotv.android.core.media.server.ServerRef
import com.aeriotv.android.core.media.server.ServerSetup
import com.aeriotv.android.core.media.server.TaggedSession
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
    @Inject constructor(store: MediaServerStore, transport: PlexTransport, endpoints: PlexEndpoints, emby: EmbyTransport) :
        this(store, transport, endpoints, listOf(EmbyProvider(store) { embyClient(store, emby) }))

    private val plex = PlexProvider(store) { client() }

    /** Every server kind, Plex first. */
    val providers: List<MediaServerProvider> = listOf(plex) + others

    private companion object {
        suspend fun embyClient(store: MediaServerStore, transport: EmbyTransport) =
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

    /** Signs out of Emby on this profile, keeping Plex. */
    suspend fun signOutEmby() {
        providers.filter { it.kind == ServerKind.EMBY }.forEach { it.forget() }
        store.signOutEmby()
    }

    /** Takes another device's Emby sign-in: one write, no request. A new token or server drops the cached session. */
    suspend fun adoptEmby(server: EmbyServer, signIn: EmbySignIn, libraries: Set<String>?, stamp: Long) {
        val here = store.emby.first()
        if (here?.token != signIn.token || here.server != server) {
            providers.filter { it.kind == ServerKind.EMBY }.forEach { it.forget() }
        }
        store.adoptEmby(server, signIn, libraries, stamp)
    }

    /** Signs out of Plex on this profile. */
    suspend fun signOut() {
        plex.forget()
        store.signOut()
    }
}
