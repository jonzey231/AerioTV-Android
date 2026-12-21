package com.aeriotv.android.core.media.testing

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import com.aeriotv.android.core.media.MediaScope
import com.aeriotv.android.core.media.MediaServerStore
import com.aeriotv.android.core.media.plex.PlexConnection
import com.aeriotv.android.core.media.plex.PlexServer
import com.aeriotv.android.core.media.plex.PlexServerCodec
import com.aeriotv.android.core.media.plex.PlexTransport
import com.aeriotv.android.core.media.plex.PlexResponse
import com.aeriotv.android.core.media.seerr.SeerrResponse
import com.aeriotv.android.core.media.seerr.SeerrTransport
import com.aeriotv.android.core.profiles.ProfileRoles
import com.aeriotv.android.core.profiles.ProfileScope
import com.aeriotv.android.core.security.CredentialCipher
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import androidx.datastore.preferences.core.emptyPreferences
import kotlinx.coroutines.runBlocking
import java.util.concurrent.atomic.AtomicLong

/** Shared pieces for the media server state tests: plain DataStores, a readable cipher, the global objects put back. */
object MediaTesting {
    const val ENC = "enc:"

    /** A cipher that marks what it sealed, so a test can see a value was sealed before it was stored. */
    fun cipher(failOpen: Boolean = false): CredentialCipher = mockk {
        every { encrypt(any()) } answers {
            val v = firstArg<String?>()
            if (v.isNullOrEmpty()) v else ENC + v
        }
        every { decrypt(any()) } answers {
            val v = firstArg<String?>()
            when {
                v == null -> null
                v.startsWith(ENC) -> if (failOpen) null else v.removePrefix(ENC)
                else -> v
            }
        }
        every { isEncrypted(any()) } answers { firstArg<String?>()?.startsWith(ENC) == true }
    }

    /**
     * A preferences store held in memory. A file-backed one cannot replace its file on Windows while
     * it is open, so a second write would fail there; what is under test is the keys, not the file.
     */
    fun dataStore(): DataStore<Preferences> = MemoryDataStore()

    class MemoryDataStore : DataStore<Preferences> {
        private val state = MutableStateFlow(emptyPreferences())
        private val lock = Mutex()
        override val data: Flow<Preferences> = state
        override suspend fun updateData(transform: suspend (t: Preferences) -> Preferences): Preferences =
            lock.withLock { transform(state.value).toPreferences().also { state.value = it } }
    }

    /**
     * A scope on the test's scheduler whose work [kotlinx.coroutines.test.advanceUntilIdle] runs
     * (work in backgroundScope it skips). Never joined by the test, so a collector left running is fine.
     */
    fun TestScope.foreground(): CoroutineScope = CoroutineScope(StandardTestDispatcher(testScheduler) + SupervisorJob())

    /** A clock a test moves by hand. */
    class Clock(start: Long = 1_700_000_000_000L) : () -> Long {
        private val now = AtomicLong(start)
        override fun invoke(): Long = now.get()
        fun advance(ms: Long) { now.addAndGet(ms) }
        fun set(ms: Long) { now.set(ms) }
    }

    /** Puts every process-wide object these classes read back to a fresh install's state. */
    fun resetGlobals() {
        MediaScope.resetForTest()
        ProfileScope.held = emptySet()
        ProfileScope.sealed = emptySet()
        ProfileScope.activate(null)
        ProfileRoles.set(null)
        com.aeriotv.android.core.media.state.ServerNaming.resetForTest()
    }

    /** Makes [id] the active profile ("" for the default one). */
    fun activateProfile(id: String) {
        if (id.isEmpty()) {
            ProfileScope.activate(null)
            return
        }
        ProfileScope.activate(
            ProfileScope.Overlay(
                playlistId = "playlist", profileId = id, apiKey = null, username = null, password = null,
                userLevel = 0, dvrAccess = "", catchupEnabled = false, vodMoviesEnabled = false,
                vodSeriesEnabled = false, accountProfileIds = "", isStaff = false, isSuperuser = false,
                customProperties = "", capabilitiesFetchedAt = 0L, capabilitiesSchema = 0, capabilitiesStale = false,
            ),
        )
    }

    /** A store on a fresh DataStore, returned once it has read its per-profile setting. */
    fun store(
        ds: DataStore<Preferences> = dataStore(),
        cipher: CredentialCipher = cipher(),
        clock: () -> Long = Clock(),
    ): MediaServerStore {
        val store = MediaServerStore(ds, cipher, clock)
        runBlocking { MediaScope.changes.first() }
        return store
    }

    fun server(
        id: String = "srv1",
        name: String = "Home",
        token: String = "server-token",
        uris: List<String> = listOf("https://10-0-0-2.abc.plex.direct:32400"),
    ) = PlexServer(id, name, owned = true, accessToken = token, connections = uris.map { PlexConnection(it, local = false, relay = false) })

    /** The plex.tv resources answer for [servers], in the shape the parser reads. */
    fun resourcesBody(vararg servers: PlexServer): String =
        "[" + servers.joinToString(",") { PlexServerCodec.encode(it).removePrefix("[").removeSuffix("]") } + "]"
    /**
     * Stubs a mocked repository's sessions with one server, [session] (read on every call, so a test
     * can swap or null it). [plex], when given, also drives [MediaServerRepository.setups] the way the
     * real repository does from the Plex setup. [onCall] runs once per connection asked for.
     */
    fun stubSessions(
        repository: com.aeriotv.android.core.media.MediaServerRepository,
        plex: Flow<com.aeriotv.android.core.media.PlexSetup?>? = null,
        onCall: () -> Unit = {},
        session: () -> com.aeriotv.android.core.media.server.MediaServerSession?,
    ) {
        fun tagged() = session()?.let { s ->
            // A mocked session the test did not give a kind is a Plex one, as every session was.
            if (runCatching { s.kind }.getOrNull() != com.aeriotv.android.core.media.server.ServerKind.PLEX && s !is FakeSession) {
                runCatching { every { s.kind } returns com.aeriotv.android.core.media.server.ServerKind.PLEX }
            }
            com.aeriotv.android.core.media.server.TaggedSession(s)
        }
        io.mockk.coEvery { repository.sessions(any()) } answers { onCall(); listOfNotNull(tagged()) }
        io.mockk.coEvery { repository.sessionsBut(any()) } answers {
            onCall(); listOfNotNull(tagged()).filter { it.kind != firstArg<com.aeriotv.android.core.media.server.ServerKind>() }
        }
        io.mockk.coEvery { repository.sessionFor(any(), any()) } answers {
            onCall(); tagged()?.takeIf { it.owns(firstArg()) }
        }
        io.mockk.coEvery { repository.sessionForTag(any(), any()) } answers {
            onCall(); tagged()?.takeIf { it.tag == firstArg<String>() }
        }
        if (plex != null) {
            every { repository.setups } returns plex.map { setup ->
                val server = setup?.server ?: return@map emptyList()
                listOf(
                    com.aeriotv.android.core.media.server.ServerSetup(
                        com.aeriotv.android.core.media.server.ServerRef.PLEX_TAG,
                        com.aeriotv.android.core.media.server.ServerKind.PLEX,
                        server.id, setup.libraryKeys, setup.accountToken.hashCode().toString(),
                    ),
                )
            }
        }
    }
}

/** A Plex network seam answering from a function, recording every request. */
class FakePlexTransport(var answer: (method: String, url: String) -> PlexResponse? = { _, _ -> null }) : PlexTransport {
    val calls = java.util.Collections.synchronizedList(ArrayList<Pair<String, String>>())
    override suspend fun send(method: String, url: String, headers: Map<String, String>, timeoutMs: Long): PlexResponse? {
        calls += method to url
        return answer(method, url)
    }
}

/** A Seerr network seam answering from a function, recording every request. */
class FakeSeerrTransport(var answer: (method: String, url: String, headers: Map<String, String>) -> SeerrResponse? = { _, _, _ -> null }) : SeerrTransport {
    val calls = java.util.Collections.synchronizedList(ArrayList<Pair<String, String>>())
    override suspend fun send(method: String, url: String, headers: Map<String, String>, json: String?, timeoutMs: Long): SeerrResponse? {
        calls += method to url
        return answer(method, url, headers)
    }

}
