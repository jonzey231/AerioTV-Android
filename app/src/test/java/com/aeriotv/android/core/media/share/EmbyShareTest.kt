package com.aeriotv.android.core.media.share

import android.content.Context
import com.aeriotv.android.core.media.MediaScope
import com.aeriotv.android.core.media.MediaServerLibrary
import com.aeriotv.android.core.media.MediaServerRepository
import com.aeriotv.android.core.media.MediaServerStore
import com.aeriotv.android.core.media.emby.EmbyServer
import com.aeriotv.android.core.media.emby.EmbySignIn
import com.aeriotv.android.core.media.plex.PlexEndpoints
import com.aeriotv.android.core.media.seerr.SeerrRepository
import com.aeriotv.android.core.media.seerr.SeerrResponse
import com.aeriotv.android.core.media.seerr.SeerrStore
import com.aeriotv.android.core.media.state.ServerNaming
import com.aeriotv.android.core.media.testing.FakePlexTransport
import com.aeriotv.android.core.media.testing.FakeSeerrTransport
import com.aeriotv.android.core.media.testing.MediaTesting
import com.aeriotv.android.core.media.testing.MediaTesting.activateProfile
import com.aeriotv.android.core.preferences.AppPreferences
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Emby between devices: the setup part, the sign-in in its own category, and the request server
 * signed in to with Emby. A sign-in taken in makes no request.
 */
class EmbyShareTest {
    private val clock = MediaTesting.Clock(5_000_000_000L)
    private val plexTransport = FakePlexTransport()
    private val seerrTransport = FakeSeerrTransport()
    private val seerrCalls = ArrayList<String>()
    private lateinit var store: MediaServerStore
    private lateinit var repo: MediaServerRepository
    private lateinit var seerrStore: SeerrStore
    private lateinit var seerr: SeerrRepository
    private lateinit var embySync: EmbyAccountSync
    private val library = mockk<MediaServerLibrary>(relaxed = true)
    private val preferences = mockk<AppPreferences> { every { syncMasterEnabled } returns MutableStateFlow(false) }
    private lateinit var share: MediaServerShare

    private val home = EmbyServer("8d3c2f6a9b1e4c7d", "Home Emby", "http://192.168.1.20:8096")
    private val signIn = EmbySignIn("emby-token", "user-1", "alex", home.id)
    private val seerrUrl = "https://requests.example.test"
    private val account = EmbyAccountPart.Account(
        "emby-token", "user-1", "alex", home.id, home.name, home.address, setOf("lib-movies"),
    )

    @Before fun setUp() {
        MediaTesting.resetGlobals()
        store = MediaTesting.store(clock = clock)
        repo = MediaServerRepository(store, plexTransport, PlexEndpoints("https://acct", "https://res"))
        seerrStore = SeerrStore(MediaTesting.dataStore(), MediaTesting.cipher())
        seerr = SeerrRepository(seerrTransport, seerrStore, store, clock)
        seerrTransport.answer = { method, url, _ ->
            seerrCalls += "$method $url"
            if (method == "POST" && url.endsWith("/auth/plex")) SeerrResponse(200, "{}", "connect.sid=p") else null
        }
        embySync = EmbyAccountSync(repo, seerrStore)
        share = MediaServerShare(
            mockk<Context>(relaxed = true), MediaTesting.dataStore(), repo, library, seerr, preferences,
            PlexAccountSync(repo, library), embySync, clock,
        ) {}
    }

    @After fun tearDown() = MediaTesting.resetGlobals()

    private fun doc(text: String) = Json.parseToJsonElement(text).jsonObject

    private fun accounts(a: EmbyAccountPart.Account?, at: Long) =
        JsonObject(mapOf(EmbyAccountPart.PART to EmbyAccountPart.encode(a, at)))

    // The sign-in part

    @Test fun anEmbySignInRoundTripsAndNeverPrintsItsSecrets() {
        val withSession = account.copy(seerrSession = "connect.sid=e")
        assertEquals(withSession, EmbyAccountPart.account(EmbyAccountPart.encode(withSession, 5)))
        assertFalse(withSession.toString().contains("emby-token"))
        assertFalse(withSession.toString().contains("192.168"))
        assertNull(EmbyAccountPart.account(EmbyAccountPart.encode(null, 5)))
        assertNull(EmbyAccountPart.account(doc("""{"token":"t","userId":"u","serverId":"s"}""")))
    }

    @Test fun nothingSignedInSendsNothing() = runBlocking {
        assertNull(share.accountsOutgoing(null, isBase = true))
    }

    @Test fun theDefaultProfileSendsItsEmbySignInInItsOwnCategory() = runBlocking {
        store.signInEmby(home, signIn)
        store.setEmbyLibraries(setOf("lib-movies"))
        val base = doc("""{"future":{"x":1,"changedAt":1}}""")
        val out = share.accountsOutgoing(base, isBase = true)!!
        assertEquals(account, EmbyAccountPart.account(EmbyAccountPart.of(out)!!))
        assertEquals(base["future"], out["future"])
        // The shared setup carries the server, never the sign-in.
        share.embyChanged()
        val setup = share.outgoing(null, isBase = true)!!
        assertEquals(home.id, SharedSetup.embyOf(setup)!!.serverId)
        assertNull(setup[EmbyAccountPart.PART])
        assertFalse(setup.toString().contains("emby-token"))
    }

    @Test fun signingOutSendsTheSignOut() = runBlocking {
        store.signInEmby(home, signIn)
        repo.signOutEmby()
        val part = EmbyAccountPart.of(share.accountsOutgoing(null, isBase = true)!!)!!
        assertTrue(EmbyAccountPart.isRemoved(part))
    }

    @Test fun anotherDevicesSignInIsTakenWithNoRequest() = runBlocking {
        assertFalse(share.receiveAccounts(accounts(account, 9_000_000), isBase = true))
        val here = store.emby.first()!!
        assertEquals(home, here.server)
        assertEquals("emby-token", here.token)
        assertEquals(setOf("lib-movies"), here.libraryKeys)
        assertEquals(9_000_000L, store.embyAccountStamp())
        assertTrue(seerrCalls.isEmpty())
        assertTrue(plexTransport.calls.isEmpty())
    }

    @Test fun anOlderSignInIsNotTakenAndOursIsSentBack() = runBlocking {
        store.signInEmby(home, signIn.copy(token = "mine"))
        assertTrue(share.receiveAccounts(accounts(account, 1), isBase = true))
        assertEquals("mine", store.emby.first()!!.token)
    }

    @Test fun aNewerSignOutSignsOutHere() = runBlocking {
        store.signInEmby(home, signIn)
        share.receiveAccounts(accounts(null, 9_000_000_000), isBase = true)
        assertNull(store.emby.first())
    }

    @Test fun anotherProfilesSignInIsLeftAloneWhenSeparateAccountsAreOff() = runBlocking {
        share.perProfileChanged(false)
        activateProfile("p")
        assertFalse(share.receiveAccounts(accounts(account, 9_000_000), isBase = false))
        assertNull(store.emby.first())
        MediaScope.setPerProfile(false)
    }

    @Test fun theAccountsSourceMovesWhenTheEmbySignInChanges() = runBlocking {
        val before = share.accountsSource.first()
        store.signInEmby(home, signIn)
        assertTrue(before != share.accountsSource.first())
    }

    // The setup part

    @Test fun theSameServerTakesTheNewerLibraryChoice() = runBlocking {
        store.signInEmby(home, signIn)
        share.receive(doc("""{"emby":{"serverId":"${home.id}","serverName":"Home Emby","libraries":["lib-tv"],"changedAt":9000000000}}"""))
        assertEquals(setOf("lib-tv"), store.emby.first()!!.libraryKeys)
        share.receive(doc("""{"emby":{"serverId":"other","serverName":"Cabin","libraries":["x"],"changedAt":9000000001}}"""))
        assertEquals("another server's choice is not taken", setOf("lib-tv"), store.emby.first()!!.libraryKeys)
    }

    @Test fun anEmbyRemovalSignsOutAndTakesTheEmbyRequestServer() = runBlocking {
        store.signInEmby(home, signIn)
        seerrStore.connect(seerrUrl, "connect.sid=e", null, "Emby")
        share.receive(doc("""{"emby":{"removed":true,"changedAt":9000000000}}"""))
        assertNull(store.emby.first())
        assertNull(seerrStore.setup.first())
    }

    // The request server

    @Test fun anEmbyRequestServerIsKeptWithoutPlexAndAsksForThePassword() = runBlocking {
        store.signInEmby(home, signIn)
        store.signIn("plex-acct", "Nick", false)
        share.receive(doc("""{"seerr":{"url":"$seerrUrl","changedAt":9000000},"seerrSignIn":{"kind":"Emby","changedAt":9000000}}"""))
        val here = seerrStore.setup.first()!!
        assertEquals(seerrUrl, here.baseUrl)
        assertEquals("Emby", here.serverKind)
        assertNull("no session until the Emby sign-in brings one", here.session)
        assertTrue("Plex is never tried", seerrCalls.none { it.contains("/auth/") })
        assertEquals("Emby", ServerNaming.requests)
    }

    @Test fun theRequestSessionTravelsWithTheEmbySignIn() = runBlocking {
        share.receive(doc("""{"seerr":{"url":"$seerrUrl","changedAt":9000000},"seerrSignIn":{"kind":"Emby","changedAt":9000000}}"""))
        assertNull("waits for an Emby sign-in", seerrStore.setup.first())
        share.receiveAccounts(accounts(account.copy(seerrSession = "connect.sid=e"), 9_000_000), isBase = true)
        val here = seerrStore.setup.first()!!
        assertEquals(seerrUrl, here.baseUrl)
        assertEquals("connect.sid=e", here.session)
    }

    @Test fun anEmbyRequestSessionIsSentAndAPlexOneIsNot() = runBlocking {
        store.signInEmby(home, signIn)
        seerrStore.connect(seerrUrl, "connect.sid=e", null, "Emby")
        val sent = EmbyAccountPart.account(EmbyAccountPart.of(share.accountsOutgoing(null, isBase = true)!!)!!)!!
        assertEquals("connect.sid=e", sent.seerrSession)
        seerrStore.connect(seerrUrl, "connect.sid=p", null, "Plex")
        val again = EmbyAccountPart.account(EmbyAccountPart.of(share.accountsOutgoing(null, isBase = true)!!)!!)!!
        assertNull(again.seerrSession)
    }

    @Test fun aNewEmbyRequestSessionMovesTheSignInStamp() = runBlocking {
        store.signInEmby(home, signIn)
        store.setEmbyAccountStamp(1)
        seerrStore.connect(seerrUrl, "connect.sid=e", null, "Emby")
        share.seerrChanged()
        assertTrue(store.embyAccountStamp() > 1)
        assertEquals("Emby", SharedSetup.seerrKindOf(share.current()))
    }

    @Test fun aRequestServerSharedWithoutAKindStillUsesPlex() = runBlocking {
        store.signIn("plex-acct", "Nick", false)
        share.receive(doc("""{"seerr":{"url":"$seerrUrl","changedAt":9000000}}"""))
        assertNotNull(seerrStore.setup.first())
        assertTrue(seerrCalls.any { it.endsWith("/auth/plex") })
    }

    @Test fun aPlexRemovalKeepsARequestServerSignedInWithEmby() = runBlocking {
        store.signIn("plex-acct", "Nick", false)
        seerrStore.connect(seerrUrl, "connect.sid=e", null, "Emby")
        share.receive(doc("""{"plex":{"removed":true,"changedAt":9000000000}}"""))
        assertNull(store.plex.first())
        assertEquals("Emby", seerrStore.setup.first()!!.serverKind)
    }

    @Test fun theMediaServersCategoryNeverKeepsAnEmbySignIn() = runBlocking {
        val remote = SharedSetup.with(doc("""{"seerr":{"removed":true,"changedAt":1}}"""), EmbyAccountPart.PART, EmbyAccountPart.encode(account, 1))
        share.receive(remote)
        assertFalse(share.document.first()!!.contains("emby-token"))
        assertNull(store.emby.first())
    }

    // Review cases: profiles, stale parts and held reports

    @Test fun aProfilesOwnSignInIsNotUndoneByTheDefaultProfilesEmbyRemoval() = runBlocking {
        share.receive(doc("""{"emby":{"removed":true,"changedAt":9000000000}}"""))
        share.perProfileChanged(true)
        activateProfile("kid")
        share.receiveAccounts(accounts(account.copy(libraries = setOf("kid-lib")), 9_000_000), isBase = false)
        val kid = store.emby.first()!!
        assertEquals("emby-token", kid.token)
        assertEquals(setOf("kid-lib"), kid.libraryKeys)
        MediaScope.setPerProfile(false)
    }

    @Test fun aSignInOverAnOlderEmbyRemovalStays() = runBlocking {
        share.receive(doc("""{"emby":{"removed":true,"changedAt":1000}}"""))
        share.receiveAccounts(accounts(account, 9_000_000), isBase = true)
        assertNotNull(store.emby.first())
    }

    @Test fun aNewTokenForTheSameServerAndUserKeepsHeldReports() = runBlocking {
        store.signInEmby(home, signIn.copy(token = "old-token"))
        val tag = com.aeriotv.android.core.media.emby.EmbyTag.of(home.id)
        val report = com.aeriotv.android.core.media.state.PendingReports.Report(tag, "$tag:101", 1, 2, null, 3)
        store.updatePending { it + report }
        store.setEmbyAccountStamp(1)
        share.receiveAccounts(accounts(account, 9_000_000), isBase = true)
        assertEquals("emby-token", store.emby.first()!!.token)
        assertEquals(listOf(report), store.pendingReports())
    }

    @Test fun anotherServersSignInDropsTheOldServersHeldReports() = runBlocking {
        val cabin = EmbyServer("cabin", "Cabin", "http://10.0.0.9:8096")
        store.signInEmby(cabin, signIn.copy(serverId = cabin.id))
        val tag = com.aeriotv.android.core.media.emby.EmbyTag.of(cabin.id)
        store.updatePending { it + com.aeriotv.android.core.media.state.PendingReports.Report(tag, "$tag:101", 1, 2, null, 3) }
        store.setEmbyAccountStamp(1)
        share.receiveAccounts(accounts(account, 9_000_000), isBase = true)
        assertEquals(home, store.emby.first()!!.server)
        assertTrue(store.pendingReports().isEmpty())
    }

    @Test fun aRequestServerKindOlderThanTheRequestServerIsIgnored() = runBlocking {
        store.signIn("plex-acct", "Nick", false)
        store.signInEmby(home, signIn)
        share.receive(doc("""{"seerr":{"url":"$seerrUrl","changedAt":9000000},"seerrSignIn":{"kind":"Emby","changedAt":1000}}"""))
        assertTrue("written for an earlier request server: Plex is used", seerrCalls.any { it.endsWith("/auth/plex") })
    }

    @Test fun aRequestServerOfAKindThisVersionDoesNotKnowIsNotTriedWithPlex() = runBlocking {
        store.signIn("plex-acct", "Nick", false)
        share.receive(doc("""{"seerr":{"url":"$seerrUrl","changedAt":9000000},"seerrSignIn":{"kind":"Future","changedAt":9000000}}"""))
        assertTrue(seerrCalls.isEmpty())
        assertNull(seerrStore.setup.first())
        assertEquals("kept for other devices", "Future", SharedSetup.seerrKindOf(share.current()))
    }

    @Test fun takingASignInWritesTheStoreOnce() = runBlocking {
        var writes = 0
        val job = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Unconfined).launch {
            store.embyAccountStamps.collect { writes++ }
        }
        val before = writes
        share.receiveAccounts(accounts(account, 9_000_000), isBase = true)
        job.cancel()
        assertEquals("the stamp moves once", 1, writes - before)
    }

    @Test fun aPlexChangeDoesNotMoveTheEmbySource() = runBlocking {
        val before = share.accountsSource.first()
        store.signIn("plex-acct", "Nick", false)
        assertEquals(before, share.accountsSource.first())
    }
}
