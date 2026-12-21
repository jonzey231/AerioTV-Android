package com.aeriotv.android.core.media.seerr

import com.aeriotv.android.core.media.MediaServerStore
import com.aeriotv.android.core.media.server.ServerKind
import com.aeriotv.android.core.media.server.UserServer
import com.aeriotv.android.core.media.server.UserSignIn
import com.aeriotv.android.core.media.testing.MediaTesting
import com.aeriotv.android.feature.mediaserver.requestPasswordKind
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized

/**
 * Every mix of servers a home is signed in to, against a request server set up for each of them (or
 * an Overseerr, which only knows Plex). It connects whenever the home has the account the request
 * server uses, asking for a password at most twice, and otherwise says what is missing.
 */
@RunWith(Parameterized::class)
class SeerrMixTest(@Suppress("unused") private val name: String, private val home: Set<ServerKind>, private val uses: ServerKind?) {
    companion object {
        @JvmStatic
        @Parameterized.Parameters(name = "{0}")
        fun mixes(): List<Array<Any?>> {
            val all = ServerKind.entries
            return (1 until (1 shl all.size)).flatMap { bits ->
                val home = all.filterIndexed { i, _ -> bits shr i and 1 == 1 }.toSet()
                (all + null).map { uses ->
                    arrayOf(home.joinToString(" + ") { it.label } + ", requests with " + (uses?.label ?: "Overseerr"), home, uses)
                }
            }
        }

        private const val BASE = "https://seerr.example.com"
        private const val PASSWORD = "hunter2-pass"
        private val TYPE = mapOf(ServerKind.PLEX to 1, ServerKind.JELLYFIN to 2, ServerKind.EMBY to 3)
    }

    private val sent = java.util.Collections.synchronizedList(mutableListOf<Pair<String, String?>>())
    private val account = uses ?: ServerKind.PLEX

    /** Answers as Seerr does: each sign-in is off unless the server is set up for it. */
    private val transport = object : SeerrTransport {
        override suspend fun send(method: String, url: String, headers: Map<String, String>, json: String?, timeoutMs: Long): SeerrResponse? {
            val path = url.removePrefix("$BASE/api/v1")
            sent += path to json
            return when (path) {
                "/settings/public" -> SeerrResponse(200, if (uses == null) "{}" else """{"mediaServerType":${TYPE.getValue(uses)}}""")
                "/auth/plex" -> if (account == ServerKind.PLEX) SeerrResponse(200, "{}", "connect.sid=ok") else SeerrResponse(500, """{"error":"off"}""")
                "/auth/jellyfin" -> when {
                    account == ServerKind.PLEX -> SeerrResponse(500, """{"error":"off"}""")
                    "\"${userOf(account)}\"" in json!! && PASSWORD in json -> SeerrResponse(200, "{}", "connect.sid=ok")
                    else -> SeerrResponse(403, "{}")
                }
                else -> SeerrResponse(404, "{}")
            }
        }
    }

    /** One person's name and password on all of their servers: the request server cannot tell them apart. */
    private fun userOf(kind: ServerKind) = if ((home - ServerKind.PLEX).size > 1) "alex" else "user-${kind.id}"

    private lateinit var servers: MediaServerStore
    private lateinit var store: SeerrStore
    private lateinit var repo: SeerrRepository
    private val asked = MutableStateFlow<ServerKind?>(null)

    @Before fun setUp() = runBlocking {
        MediaTesting.resetGlobals()
        servers = MediaTesting.store()
        store = SeerrStore(MediaTesting.dataStore(), MediaTesting.cipher())
        repo = SeerrRepository(transport, store, servers) { 0L }
        for (kind in home) {
            if (kind == ServerKind.PLEX) servers.signIn("plex-acct", "Nick", false)
            else servers.signInTo(kind, UserServer("id-${kind.id}", "Home", "http://${kind.id}.test"), UserSignIn("t", "u", userOf(kind), "id-${kind.id}"))
        }
    }

    @After fun tearDown() = MediaTesting.resetGlobals()

    private suspend fun passwordKind() = requestPasswordKind(servers, repo, asked).first()

    /** One press of the button, as the screens do it. */
    private suspend fun press(): SeerrConnect {
        val kind = passwordKind()
        val result = if (kind == null) repo.connect(BASE) else repo.connectWithPassword(kind, BASE, "", PASSWORD)
        (result as? SeerrConnect.Failed)?.needs?.let { asked.value = it }
        return result
    }

    @Test fun `it connects with the account the request server uses, or says what is missing`() = runBlocking {
        val before = passwordKind()
        assertEquals("Plex first, which needs no password", ServerKind.PLEX in home, before == null)
        var result = press()
        if ((result as? SeerrConnect.Failed)?.needs != null) {
            assertEquals(account, passwordKind())
            assertTrue(result.message, account.label in result.message)
            result = press()
        }
        if (account in home) {
            assertEquals(SeerrConnect.Ok, result)
            val setup = store.setup.first()!!
            assertEquals(account.label, setup.serverKind)
            assertEquals(account.takeIf { it != ServerKind.PLEX }, passwordKind())
        } else {
            assertTrue("$result", result is SeerrConnect.Failed)
            assertNull(store.setup.first())
            assertEquals("no other password is asked for", before, passwordKind())
        }
        // The Plex token goes only to the Plex sign-in, the password only to the other one.
        assertTrue(sent.none { (path, body) -> "plex-acct" in body.orEmpty() && path != "/auth/plex" })
        assertTrue(sent.none { (path, body) -> PASSWORD in path || (PASSWORD in body.orEmpty() && path != "/auth/jellyfin") })
        // A home with Plex alone asks the server exactly what it always did.
        if (home == setOf(ServerKind.PLEX)) assertEquals(listOf("/auth/plex"), sent.map { it.first })
        assertFalse(sent.size > 6)
    }
}
