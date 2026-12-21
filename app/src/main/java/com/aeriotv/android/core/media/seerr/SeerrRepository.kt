package com.aeriotv.android.core.media.seerr

import com.aeriotv.android.core.media.MediaScope
import com.aeriotv.android.core.media.server.ServerKind
import com.aeriotv.android.core.media.MediaServerStore
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import javax.inject.Inject
import javax.inject.Singleton

sealed interface SeerrConnect {
    data object Ok : SeerrConnect
    /** [needs] is the server whose password to ask for, when the request server uses that one instead. */
    data class Failed(val message: String, val needs: ServerKind? = null, val unreachable: Boolean = false) : SeerrConnect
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
    private var cachedFor = ""

    /** The lists, emptied when they were read for another profile or account. Call holding [cache]. */
    private fun ownLists() = cache.also {
        val owner = MediaScope.ownerNow()
        if (cachedFor != owner) { it.clear(); cachedFor = owner }
    }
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
        // With Plex alone a refusal is the account's: nothing more is asked of the server.
        val accepts: suspend (SeerrClient) -> SeerrConnect.Failed? = {
            if (plex.accounts.first().isEmpty()) null else accepted(it.mediaServerType(), ServerKind.PLEX)
        }
        return connectWith(typed, localTyped, "Plex", accepts) { it.signIn(token) }
    }

    /**
     * Connects with the account of the [kind] of server signed in to. The request server must be
     * Seerr or Jellyseerr set up for that kind; one that uses Plex is signed in to with Plex when
     * that is signed in to here too. [password] is sent once and never kept.
     */
    suspend fun connectWithPassword(kind: ServerKind, typed: String, localTyped: String, password: String): SeerrConnect {
        val userName = plex.account(kind).first()?.userName?.takeIf { it.isNotBlank() }
            ?: return SeerrConnect.Failed("Sign in to ${kind.label} first.")
        // Two servers may share a name and password, and the request server takes either at the same
        // address: with several signed in to, it is asked which one it uses before the password goes.
        val several = plex.accounts.first().size > 1
        val before: suspend (SeerrClient) -> SeerrConnect.Failed? = { client ->
            client.takeIf { several }?.mediaServerType()?.takeIf { it in TYPES }?.let { accepted(it, kind) }
        }
        val result = connectWith(typed, localTyped, kind.label, { accepted(it.mediaServerType(), kind) }, before) { it.signInWithPassword(userName, password) }
        return if ((result as? SeerrConnect.Failed)?.needs == ServerKind.PLEX) connect(typed, localTyped) else result
    }

    /**
     * Keeps a request server another device signed in to with [kind], with no session yet: that
     * server's sign-in may bring one, else settings asks for its password. Makes no request.
     */
    suspend fun adopt(kind: ServerKind, url: String) {
        forget()
        store.connect(url, "", null, kind.label)
        store.endSession()
        com.aeriotv.android.core.media.state.ServerNaming.requestsGoTo(kind)
    }

    /** Signs in again with [kind] on the request server already connected, when its sign-in has ended. */
    suspend fun renewWithPassword(kind: ServerKind, password: String): SeerrConnect {
        val setup = store.setup.first() ?: return SeerrConnect.Failed("Connect a request server first.")
        val userName = plex.account(kind).first()?.userName ?: return SeerrConnect.Failed("Sign in to ${kind.label} first.")
        val client = SeerrClient(transport, addressFor(setup))
        return when (val result = client.signInWithPassword(userName, password)) {
            is SeerrSignIn.Ok -> {
                forget()
                store.renewSession(result.session)
                SeerrConnect.Ok
            }
            else -> failedSignIn(result, kind.label)
        }
    }

    /** Why a request server of [type] cannot take a sign-in with [kind], or null when it can. */
    private suspend fun accepted(type: Int?, kind: ServerKind): SeerrConnect.Failed? {
        if (type == NOT_SET_UP) return SeerrConnect.Failed("Finish setting up the request server first.")
        val withPlex = plex.plex.first() != null
        // Overseerr names no server: it only knows Plex.
        val uses = TYPES[type] ?: ServerKind.PLEX.takeIf { withPlex }
        return when {
            uses == kind -> null
            uses == null -> SeerrConnect.Failed("This request server cannot sign in with ${kind.label}. It needs Seerr or Jellyseerr.")
            uses == ServerKind.PLEX -> SeerrConnect.Failed("This request server uses Plex. Sign in to Plex to use it.", needs = uses.takeIf { withPlex })
            plex.account(uses).first() != null ->
                SeerrConnect.Failed("This request server uses ${uses.label}. Enter your ${uses.label} password to sign in.", needs = uses)
            else -> SeerrConnect.Failed("This request server uses ${uses.label}, not ${kind.label}.")
        }
    }

    private suspend fun connectWith(
        typed: String,
        localTyped: String,
        kind: String,
        accepts: suspend (SeerrClient) -> SeerrConnect.Failed?,
        before: suspend (SeerrClient) -> SeerrConnect.Failed? = { null },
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
            before(client)?.let { return it }
            val result = signIn(client)
            if (result is SeerrSignIn.Refused) {
                // Say why a server of the wrong kind refused, rather than blaming the account.
                accepts(client)?.let { return it }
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
        else -> SeerrConnect.Failed("The server cannot be reached right now.", unreachable = true)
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
        if (com.aeriotv.android.core.profiles.ProfileRoles.isChild()) null else synchronized(cache) { ownLists()[list]?.page }

    suspend fun list(list: SeerrList): SeerrPage? {
        val owner = MediaScope.ownerNow()
        synchronized(cache) { ownLists()[list] }
            ?.takeIf { clock() - it.atMs < STALE_MS }
            ?.let { return it.page }
        val page = signedIn { client, session -> client.list(list, session) } ?: return cached(list)
        synchronized(cache) { if (MediaScope.ownerNow() == owner) ownLists()[list] = Cached(page, clock()) }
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
        if (!setup.viaPlex) return null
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
        val TYPES = mapOf(1 to ServerKind.PLEX, 2 to ServerKind.JELLYFIN, 3 to ServerKind.EMBY)
        const val NOT_SET_UP = 4
    }
}
