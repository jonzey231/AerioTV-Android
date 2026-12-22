package com.aeriotv.android.core.media

import com.aeriotv.android.core.media.plex.PlexEndpoints
import com.aeriotv.android.core.media.plex.PlexResponse
import com.aeriotv.android.core.media.testing.FakePlexTransport
import com.aeriotv.android.core.media.testing.MediaTesting
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class MediaServerRepositoryTest {
    private val transport = FakePlexTransport()
    private lateinit var store: MediaServerStore
    private lateinit var repo: MediaServerRepository
    private val endpoints = PlexEndpoints("https://acct", "https://res", "https://disc")

    private val oldUri = "https://old.plex.direct:32400"
    private val newUri = "https://new.plex.direct:32400"

    @Before fun setUp() {
        MediaTesting.resetGlobals()
        store = MediaTesting.store()
        repo = MediaServerRepository(store, transport, endpoints)
    }

    @After fun tearDown() = MediaTesting.resetGlobals()

    private fun probes(uri: String) = transport.calls.count { it.second == "$uri/" }
    private fun resourceCalls() = transport.calls.count { it.second.startsWith("https://res/") }

    private fun answering(vararg up: String, resources: String? = null) {
        transport.answer = { _, url ->
            when {
                url.startsWith("https://res/") -> resources?.let { PlexResponse(200, it) }
                up.any { url == "$it/" } -> PlexResponse(200, """{"MediaContainer":{"myPlexSubscription":true}}""")
                else -> null
            }
        }
    }

    @Test fun noSessionWhenSignedOutOrNoServerPicked() = runBlocking {
        assertNull(repo.sessionForTag("plex"))
        store.signIn("acct", "n", false)
        assertNull(repo.sessionForTag("plex"))
        assertTrue("nothing is asked of the network", transport.calls.isEmpty())
    }

    @Test fun aSessionCarriesTheServerAndItsChoices() = runBlocking {
        store.signIn("acct", "n", false)
        store.setServer(MediaTesting.server(uris = listOf(oldUri)))
        store.setLibraries(setOf("1"))
        answering(oldUri)
        val session = repo.sessionForTag("plex")!!
        assertEquals("srv1", session.serverId)
        assertEquals(setOf("1"), session.libraryKeys)
        assertTrue(session.serverHasPass)
        assertEquals("server-token", session.playbackHeaders()["X-Plex-Token"])
    }

    @Test fun theLinkIsKeptUntilAReconnectIsAskedFor() = runBlocking {
        store.signIn("acct", "n", false)
        store.setServer(MediaTesting.server(uris = listOf(oldUri)))
        answering(oldUri)
        assertNotNull(repo.sessionForTag("plex"))
        assertNotNull(repo.sessionForTag("plex"))
        assertEquals(1, probes(oldUri))
        assertNotNull(repo.sessionForTag("plex", reconnect = true))
        assertEquals(2, probes(oldUri))
    }

    @Test fun anotherServerIsNotServedTheOldLink() = runBlocking {
        store.signIn("acct", "n", false)
        store.setServer(MediaTesting.server(uris = listOf(oldUri)))
        answering(oldUri, newUri)
        repo.sessionForTag("plex")
        store.setServer(MediaTesting.server(id = "srv2", uris = listOf(newUri)))
        assertEquals("srv2", repo.sessionForTag("plex")!!.serverId)
        assertEquals(1, probes(newUri))
    }

    @Test fun movedAddressesAreAskedOfPlexAndKept() = runBlocking {
        store.signIn("acct", "n", false)
        store.setServer(MediaTesting.server(uris = listOf(oldUri)))
        val moved = MediaTesting.server(uris = listOf(newUri))
        answering(newUri, resources = MediaTesting.resourcesBody(moved, MediaTesting.server(id = "other")))
        val session = repo.sessionForTag("plex")!!
        assertEquals("srv1", session.serverId)
        assertEquals(moved, store.plex.first()!!.server)
        assertEquals(1, resourceCalls())
        assertTrue(transport.calls.any { it.second.startsWith("https://res/") })
    }

    /** Plex takes a while to say where the server moved to; by then another person is signed in to it. */
    @Test fun movedAddressesFoundForTheLastAccountAreNotKeptForTheNextOne() = runBlocking {
        store.signIn("mom", "n", false)
        store.setServer(MediaTesting.server(token = "moms", uris = listOf(oldUri)))
        val dads = MediaTesting.server(token = "dads", uris = listOf(oldUri))
        val moved = MediaTesting.resourcesBody(MediaTesting.server(token = "moms", uris = listOf(newUri)))
        transport.answer = { _, url ->
            when {
                url.startsWith("https://res/") -> {
                    runBlocking { store.signOut(); store.signIn("dad", "n", false); store.setServer(dads) }
                    PlexResponse(200, moved)
                }
                url == "$newUri/" -> PlexResponse(200, """{"MediaContainer":{}}""")
                else -> null
            }
        }
        repo.sessionForTag("plex")
        assertEquals(dads, store.plex.first()!!.server)
    }

    @Test fun nullWhenTheServerIsGoneFromTheAccount() = runBlocking {
        store.signIn("acct", "n", false)
        val server = MediaTesting.server(uris = listOf(oldUri))
        store.setServer(server)
        answering(resources = MediaTesting.resourcesBody(MediaTesting.server(id = "other", uris = listOf(newUri))))
        assertNull(repo.sessionForTag("plex"))
        assertEquals("the picked server stays as it was", server, store.plex.first()!!.server)
    }

    @Test fun nullWhenPlexIsAlsoUnreachable() = runBlocking {
        store.signIn("acct", "n", false)
        store.setServer(MediaTesting.server(uris = listOf(oldUri)))
        answering()
        assertNull(repo.sessionForTag("plex"))
        assertEquals(1, resourceCalls())
    }

    @Test fun theSameAddressesAreNotTriedTwice() = runBlocking {
        store.signIn("acct", "n", false)
        val server = MediaTesting.server(uris = listOf(oldUri))
        store.setServer(server)
        answering(resources = MediaTesting.resourcesBody(server))
        assertNull(repo.sessionForTag("plex"))
        assertEquals(1, probes(oldUri))
    }

    @Test fun newAddressesThatAlsoFailAreNotKept() = runBlocking {
        store.signIn("acct", "n", false)
        val server = MediaTesting.server(uris = listOf(oldUri))
        store.setServer(server)
        answering(resources = MediaTesting.resourcesBody(MediaTesting.server(uris = listOf(newUri))))
        assertNull(repo.sessionForTag("plex"))
        assertEquals(server, store.plex.first()!!.server)
    }

    @Test fun signOutDropsTheLinkAndTheSignIn() = runBlocking {
        store.signIn("acct", "n", false)
        store.setServer(MediaTesting.server(uris = listOf(oldUri)))
        answering(oldUri)
        repo.sessionForTag("plex")
        repo.signOut()
        assertNull(store.plex.first())
        store.signIn("acct", "n", false)
        store.setServer(MediaTesting.server(uris = listOf(oldUri)))
        repo.sessionForTag("plex")
        assertEquals("a new sign-in connects again", 2, probes(oldUri))
    }

    @Test fun callersAtOnceShareOneConnect() = runBlocking {
        store.signIn("acct", "n", false)
        store.setServer(MediaTesting.server(uris = listOf(oldUri)))
        answering(oldUri)
        val sessions = (1..8).map { async(kotlinx.coroutines.Dispatchers.IO) { repo.sessionForTag("plex") } }.awaitAll()
        assertTrue(sessions.all { it?.serverId == "srv1" })
        assertEquals(1, probes(oldUri))
    }

    @Test fun clientCarriesTheInstallId() = runBlocking {
        val id = store.clientId()
        transport.answer = { _, _ -> PlexResponse(200, "[]") }
        repo.client().servers("acct")
        assertTrue(transport.calls.isNotEmpty())
        assertEquals(id, store.clientId())
    }
}
