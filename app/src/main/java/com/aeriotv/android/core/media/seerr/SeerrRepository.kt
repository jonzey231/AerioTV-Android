package com.aeriotv.android.core.media.seerr

import com.aeriotv.android.core.media.server.ServerKind
import com.aeriotv.android.core.media.MediaServerStore
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import javax.inject.Inject
import javax.inject.Singleton

sealed interface SeerrConnect {
    data object Ok : SeerrConnect
    data class Failed(val message: String) : SeerrConnect
}

/**
 * The request server, when one is set up. With none, every call returns at once without touching the
 * network. The sign-in is the Plex account's, and is renewed with it when the server ends a session.
 */
@Singleton
class SeerrRepository internal constructor(
    private val transport: SeerrTransport,
    val store: SeerrStore,
    private val plex: MediaServerStore,
    private val clock: () -> Long,
) {
    @Inject constructor(transport: SeerrTransport, store: SeerrStore, plex: MediaServerStore) :
        this(transport, store, plex, System::currentTimeMillis)

    private data class Cached(val page: SeerrPage, val atMs: Long)

    private val cache = HashMap<SeerrList, Cached>()
    private val reach = SeerrReach(clock)

    private val _requested = MutableStateFlow(0)
    /** Counts requests made here, so screens showing a status read it again. */
    val requested = _requested.asStateFlow()

    /**
     * [typed] is the address that works from anywhere; [localTyped] is an optional second address for
     * the same server on the home network, tried first. Either may be left empty, not both.
     */
    suspend fun connect(typed: String, localTyped: String = ""): SeerrConnect {
        val token = plex.plex.first()?.accountToken
            ?: return SeerrConnect.Failed("Sign in to Plex first.")
        return connectWith(typed, localTyped, "Plex") { it.signIn(token) }
    }

    /**
     * Connects with the Emby account signed in to, for a home with Emby and no Plex. The request
     * server must be Seerr or Jellyseerr set up for Emby; [password] is sent once and never kept.
     */
    suspend fun connectWithEmby(typed: String, localTyped: String, password: String): SeerrConnect {
        val userName = plex.emby.first()?.userName?.takeIf { it.isNotBlank() }
            ?: return SeerrConnect.Failed("Sign in to Emby first.")
        return connectWith(typed, localTyped, "Emby", ::embyAccepted) { it.signInEmby(userName, password) }
    }

    /**
     * Keeps a request server another device signed in to with Emby, with no session yet: the Emby
     * sign-in may bring one, else settings asks for the Emby password. Makes no request.
     */
    suspend fun adoptEmby(url: String) {
        forget()
        store.connect(url, "", null, ServerKind.EMBY.label)
        store.endSession()
        com.aeriotv.android.core.media.state.ServerNaming.requestsGoTo(ServerKind.EMBY)
    }

    /** Signs in again with Emby on the request server already connected, when its sign-in has ended. */
    suspend fun renewWithEmby(password: String): SeerrConnect {
        val setup = store.setup.first() ?: return SeerrConnect.Failed("Connect a request server first.")
        val userName = plex.emby.first()?.userName ?: return SeerrConnect.Failed("Sign in to Emby first.")
        val client = SeerrClient(transport, addressFor(setup))
        return when (val result = client.signInEmby(userName, password)) {
            is SeerrSignIn.Ok -> {
                forget()
                store.renewSession(result.session)
                SeerrConnect.Ok
            }
            else -> failedSignIn(result, "Emby")
        }
    }

    /** Why a request server cannot take an Emby sign-in, or null when it can. */
    private suspend fun embyAccepted(client: SeerrClient): String? = when (client.mediaServerType()) {
        EMBY -> null
        PLEX -> "This request server uses Plex. Sign in to Plex to use it."
        JELLYFIN -> "This request server uses Jellyfin, not Emby."
        NOT_SET_UP -> "Finish setting up the request server first."
        // No answer from an address that does answer, or Overseerr, which has no Emby sign-in.
        else -> "This request server cannot sign in with Emby. It needs Seerr or Jellyseerr."
    }

    private suspend fun connectWith(
        typed: String,
        localTyped: String,
        kind: String,
        accepts: suspend (SeerrClient) -> String? = { null },
        signIn: suspend (SeerrClient) -> SeerrSignIn,
    ): SeerrConnect {
        val remote = when (val address = parse(typed)) {
            is Parsed.Url -> address.url
            Parsed.Empty -> null
            is Parsed.Bad -> return SeerrConnect.Failed(address.message)
        }
        val local = when (val address = parse(localTyped)) {
            is Parsed.Url -> address.url
            Parsed.Empty -> null
            is Parsed.Bad -> return SeerrConnect.Failed(address.message)
        }
        if (remote == null && local == null) return SeerrConnect.Failed("That does not look like a server address.")
        val base = remote ?: local!!
        val extra = local?.takeIf { remote != null && it != remote }
        // The home address is tried first; the sign-in works on either, as both reach the same server.
        var failure: SeerrSignIn = SeerrSignIn.Unreachable
        for (url in listOfNotNull(extra, base)) {
            val client = SeerrClient(transport, url)
            val result = signIn(client)
            if (result is SeerrSignIn.Refused) {
                // Say why a server of the wrong kind refused, rather than blaming the account.
                accepts(client)?.let { return SeerrConnect.Failed(it) }
            }
            when (result) {
                is SeerrSignIn.Ok -> {
                    forget()
                    reach.answered()
                    store.connect(base, result.session, extra, kind)
                    com.aeriotv.android.core.media.state.ServerNaming.requestsGoTo(ServerKind.ofLabel(kind))
                    return SeerrConnect.Ok
                }
                SeerrSignIn.Unreachable -> failure = result
                else -> return failedSignIn(result, kind)
            }
        }
        return failedSignIn(failure, kind)
    }

    private fun failedSignIn(result: SeerrSignIn, kind: String = "Plex") = when (result) {
        SeerrSignIn.Refused -> SeerrConnect.Failed("The server did not accept this $kind account.")
        SeerrSignIn.Blocked -> SeerrConnect.Failed("A protection service in front of the server blocked the sign-in.")
        else -> SeerrConnect.Failed("The server cannot be reached right now.")
    }

    private sealed interface Parsed {
        data class Url(val url: String) : Parsed
        data object Empty : Parsed
        data class Bad(val message: String) : Parsed
    }

    private fun parse(typed: String): Parsed = if (typed.isBlank()) Parsed.Empty else when (val address = SeerrAddress.parse(typed)) {
        is SeerrAddress.Ok -> Parsed.Url(address.baseUrl)
        SeerrAddress.NeedsHttps -> Parsed.Bad("An address on the internet must start with https://.")
        SeerrAddress.Invalid -> Parsed.Bad("That does not look like a server address.")
    }

    suspend fun disconnect() {
        forget()
        store.disconnect()
        com.aeriotv.android.core.media.state.ServerNaming.requestsGoTo(null)
    }

    /** The last list read, however old. Never calls the server. */
    fun cached(list: SeerrList): SeerrPage? =
        if (com.aeriotv.android.core.profiles.ProfileRoles.isChild()) null else synchronized(cache) { cache[list]?.page }

    suspend fun list(list: SeerrList): SeerrPage? {
        synchronized(cache) { cache[list] }
            ?.takeIf { clock() - it.atMs < STALE_MS }
            ?.let { return it.page }
        val page = signedIn { client, session -> client.list(list, session) } ?: return cached(list)
        synchronized(cache) { cache[list] = Cached(page, clock()) }
        return page
    }

    suspend fun search(query: String): SeerrPage? = signedIn { client, session -> client.search(query, session) }

    suspend fun recommendations(tmdbId: Int, isMovie: Boolean): SeerrPage? =
        signedIn { client, session -> client.recommendations(tmdbId, isMovie, session) }

    suspend fun keywordId(name: String): Int? = signedIn { client, session -> client.keywordId(name, session) }

    suspend fun moviesByKeyword(keywordId: Int): SeerrPage? =
        signedIn { client, session -> client.moviesByKeyword(keywordId, session) }

    suspend fun companyId(name: String): Int? = signedIn { client, session -> client.companyId(name, session) }

    suspend fun byBrand(brand: Brand, page: Int): SeerrPage? =
        signedIn { client, session -> client.byBrand(brand, page, session) }

    suspend fun detail(tmdbId: Int, isMovie: Boolean): SeerrDetail? =
        signedIn { client, session -> client.detail(tmdbId, isMovie, session) }

    suspend fun myRequests(): List<SeerrRequestItem>? = signedIn { client, session -> client.myRequests(session) }

    suspend fun request(title: SeerrTitle, seasons: List<Int>?): SeerrRequestResult {
        val result = signedIn { client, session ->
            client.request(title.tmdbId, title.isMovie, seasons, session)
                .takeIf { it != SeerrRequestResult.SIGNED_OUT }
        } ?: SeerrRequestResult.FAILED
        if (result == SeerrRequestResult.SENT) {
            forget()
            _requested.value++
        }
        return result
    }

    private fun forget() = synchronized(cache) { cache.clear() }

    /**
     * Runs [call] with the current session, signing in again once if the server has ended it.
     * [call] returns null to say it did not work.
     */
    private suspend fun <T> signedIn(call: suspend (SeerrClient, String) -> T?): T? {
        val setup = store.available.first() ?: return null
        com.aeriotv.android.core.media.state.ServerNaming.requestsGoTo(setup.serverKind?.let(ServerKind::ofLabel))
        val client = SeerrClient(transport, addressFor(setup))
        val session = setup.session
        if (session != null) {
            call(client, session)?.let { return it }
            if (!client.signedOut(session)) return null
            store.endSession()
        }
        // Only a request server connected with Plex signs in again on its own; another kind asks for
        // its own sign-in again, even once Plex is added later. No kind is one from before they were kept.
        if (setup.serverKind != null && setup.serverKind != ServerKind.PLEX.label) return null
        val token = plex.plex.first()?.accountToken ?: return null
        val fresh = (client.signIn(token) as? SeerrSignIn.Ok)?.session ?: return null
        store.renewSession(fresh)
        return call(client, fresh)
    }

    /** The home address when there is one and it answers, otherwise the one that works from anywhere. */
    private suspend fun addressFor(setup: SeerrSetup): String {
        val local = setup.localUrl ?: return setup.baseUrl
        if (!reach.worthTrying()) return setup.baseUrl
        return if (SeerrClient(transport, local).reachable()) {
            reach.answered()
            local
        } else {
            reach.silent()
            setup.baseUrl
        }
    }

    private companion object {
        const val STALE_MS = 15 * 60_000L
        /** Seerr's `MediaServerType` numbers. */
        const val PLEX = 1
        const val JELLYFIN = 2
        const val EMBY = 3
        const val NOT_SET_UP = 4
    }
}
