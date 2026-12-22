package com.aeriotv.android.core.media.share

import android.content.Context
import com.aeriotv.android.core.media.MediaScope
import com.aeriotv.android.core.media.MediaServerLibrary
import com.aeriotv.android.core.media.MediaServerRepository
import com.aeriotv.android.core.media.MediaServerStore
import com.aeriotv.android.core.media.server.ServerKind
import com.aeriotv.android.core.media.plex.PlexEndpoints
import com.aeriotv.android.core.media.plex.PlexResponse
import com.aeriotv.android.core.media.seerr.SeerrRepository
import com.aeriotv.android.core.media.seerr.SeerrResponse
import com.aeriotv.android.core.media.seerr.SeerrStore
import com.aeriotv.android.core.media.testing.FakePlexTransport
import com.aeriotv.android.core.media.testing.FakeSeerrTransport
import com.aeriotv.android.core.media.testing.MediaTesting
import com.aeriotv.android.core.media.testing.MediaTesting.activateProfile
import com.aeriotv.android.core.preferences.AppPreferences
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** This device's side of the shared media server setup: what it records, sends and takes in. */
class MediaServerShareTest {
    private val clock = MediaTesting.Clock(5_000_000_000L)
    private val plexTransport = FakePlexTransport()
    private val seerrTransport = FakeSeerrTransport()
    private lateinit var store: MediaServerStore
    private lateinit var repo: MediaServerRepository
    private lateinit var seerrStore: SeerrStore
    private lateinit var seerr: SeerrRepository
    private val library = mockk<MediaServerLibrary>(relaxed = true)
    private val master = MutableStateFlow(false)
    private val preferences = mockk<AppPreferences> { every { syncMasterEnabled } returns master }
    private var pushes = 0
    private lateinit var share: MediaServerShare

    private val home = MediaTesting.server()
    private val cabin = MediaTesting.server(id = "srv2", name = "Cabin")
    private val seerrUrl = "https://requests.example.test"

    @Before fun setUp() {
        MediaTesting.resetGlobals()
        store = MediaTesting.store(clock = clock)
        repo = MediaServerRepository(store, plexTransport, PlexEndpoints("https://acct", "https://res"))
        seerrStore = SeerrStore(MediaTesting.dataStore(), MediaTesting.cipher())
        seerr = SeerrRepository(seerrTransport, seerrStore, store, clock)
        plexTransport.answer = { _, url -> if (url.startsWith("https://res/")) PlexResponse(200, MediaTesting.resourcesBody(home, cabin)) else null }
        seerrTransport.answer = { method, url, _ -> if (method == "POST" && url.endsWith("/auth/plex")) SeerrResponse(200, "{}", "connect.sid=s") else null }
        share = MediaServerShare(
            mockk<Context>(relaxed = true), MediaTesting.dataStore(), repo, library, seerr, preferences,
            PlexAccountSync(repo, library), UserAccountSync(repo, seerrStore), clock,
        ) { pushes++ }
    }

    @After fun tearDown() = MediaTesting.resetGlobals()

    private fun doc(text: String) = Json.parseToJsonElement(text).jsonObject

    private suspend fun signedInOn(server: com.aeriotv.android.core.media.plex.PlexServer? = home) {
        store.signIn("acct", "Nick", false)
        server?.let { store.setServer(it) }
    }

    /** Plex is slow to list the servers; by then another person is signed in here. */
    @Test fun aSharedServerFoundWithTheLastAccountIsNotKeptForTheNextOne() = runBlocking {
        signedInOn()
        plexTransport.answer = { _, url ->
            if (url.startsWith("https://res/")) {
                runBlocking { store.signOut(); store.signIn("other", "Dad", false); store.setServer(home) }
                PlexResponse(200, MediaTesting.resourcesBody(home, cabin))
            } else null
        }
        share.receive(doc("""{"plex":{"serverId":"srv2","serverName":"Cabin","changedAt":9000000}}"""))
        assertEquals(home, store.plex.first()!!.server)
    }

    // What this device has

    @Test fun nothingSetUpIsAnEmptyDocument() = runBlocking {
        assertEquals(JsonObject(emptyMap()), share.current())
        assertNull(share.outgoing(null, isBase = true))
    }

    @Test fun aSetupFromBeforeSharingIsSentAsOldest() = runBlocking {
        signedInOn()
        store.setLibraries(setOf("1"))
        seerrStore.connect(seerrUrl, "s")
        store.setPerProfile(true)
        val doc = share.current()
        assertEquals(SharedSetup.Plex("srv1", "Home", setOf("1")), SharedSetup.plexOf(doc))
        assertEquals(seerrUrl, SharedSetup.seerrUrl(doc))
        assertEquals(true, SharedSetup.flagOf(doc, SharedSetup.PER_PROFILE))
        assertEquals(JsonPrimitive(0), doc[SharedSetup.PLEX]!!.jsonObject["changedAt"])
    }

    @Test fun pickingAServerIsRecordedWithItsTimeAndToldToDrive() = runBlocking {
        signedInOn()
        master.value = true
        share.plexChanged()
        val part = share.current()[SharedSetup.PLEX]!!.jsonObject
        assertEquals(JsonPrimitive(5_000_000L), part["changedAt"])
        assertEquals(1, pushes)
        assertNotNull(share.document.first())
    }

    @Test fun driveIsNotToldWhenSyncIsOff() = runBlocking {
        signedInOn()
        share.plexChanged()
        share.perProfileChanged(true)
        assertEquals(0, pushes)
        assertEquals(true, SharedSetup.flagOf(share.current(), SharedSetup.PER_PROFILE))
    }

    @Test fun nothingIsRecordedWithoutAServer() = runBlocking {
        share.plexChanged()
        signedInOn(server = null)
        share.plexChanged()
        share.seerrChanged()
        assertNull(share.document.first())
    }

    @Test fun aProfileWithItsOwnAccountRecordsNothingShared() = runBlocking {
        store.setPerProfile(true)
        activateProfile("p")
        signedInOn()
        share.plexChanged()
        share.plexRemoved()
        seerrStore.connect(seerrUrl, "s")
        share.seerrChanged()
        share.seerrRemoved()
        assertNull(share.document.first())
    }

    @Test fun removalsAreRecorded() = runBlocking {
        signedInOn()
        seerrStore.connect(seerrUrl, "s")
        share.seerrChanged()
        assertEquals(seerrUrl, SharedSetup.seerrUrl(share.current()))
        clock.advance(1_000)
        share.plexRemoved()
        share.seerrRemoved()
        val doc = share.current()
        assertTrue(SharedSetup.isRemoved(doc, SharedSetup.PLEX))
        assertTrue(SharedSetup.isRemoved(doc, SharedSetup.SEERR))
    }

    // Outgoing through Dispatcharr Sync

    @Test fun theDefaultProfileSendsTheSetupAndItsSignIn() = runBlocking {
        signedInOn()
        share.plexChanged()
        val base = doc("""{"future":{"x":1,"changedAt":1}}""")
        val out = share.outgoing(base, isBase = true)!!
        assertEquals("srv1", SharedSetup.plexOf(out)!!.serverId)
        assertEquals("acct", PlexAccountPart.account(PlexAccountPart.of(out)!!)!!.token)
        assertEquals("the server's unknown parts are kept", base["future"], out["future"])
    }

    @Test fun anotherProfileSendsOnlyItsOwnSignIn() = runBlocking {
        signedInOn()
        share.plexChanged()
        store.setPerProfile(true)
        activateProfile("p")
        store.signIn("p-acct", "P", false)
        val out = share.outgoing(null, isBase = false)!!
        assertNull(out[SharedSetup.PLEX])
        assertEquals("p-acct", PlexAccountPart.account(PlexAccountPart.of(out)!!)!!.token)
        MediaScope.setPerProfile(false)
        assertNull(share.outgoing(null, isBase = false))
    }

    @Test fun theStoredDocumentNeverHoldsASignIn() = runBlocking {
        signedInOn()
        val remote = SharedSetup.with(
            doc("""{"seerr":{"removed":true,"changedAt":1}}"""),
            PlexAccountPart.PART, PlexAccountPart.encode(PlexAccountPart.Account("leak", "x", false, null, null), 1),
        )
        share.receive(remote)
        assertFalse(share.document.first()!!.contains("leak"))
        assertNull(share.current()[PlexAccountPart.PART])
    }

    // Incoming

    @Test fun aNewerServerChoiceIsTakenWhenThisAccountCanSeeIt() = runBlocking {
        signedInOn()
        val remote = doc("""{"plex":{"serverId":"srv2","serverName":"Cabin","libraries":["4"],"changedAt":9000000}}""")
        assertFalse("nothing here is newer", share.receive(remote))
        val setup = store.plex.first()!!
        assertEquals(cabin, setup.server)
        assertEquals(setOf("4"), setup.libraryKeys)
    }

    @Test fun aServerThisAccountCannotSeeIsNotTaken() = runBlocking {
        signedInOn()
        share.receive(doc("""{"plex":{"serverId":"nope","serverName":"X","changedAt":9000000}}"""))
        assertEquals(home, store.plex.first()!!.server)
    }

    @Test fun theSameServerTakesTheNewerLibraryChoiceOnly() = runBlocking {
        signedInOn()
        plexTransport.calls.clear()
        share.receive(doc("""{"plex":{"serverId":"srv1","serverName":"Home","libraries":["2"],"changedAt":9000000}}"""))
        assertEquals(setOf("2"), store.plex.first()!!.libraryKeys)
        assertTrue(plexTransport.calls.isEmpty())
    }

    @Test fun anOlderPartIsNotTakenAndOursIsSentBack() = runBlocking {
        signedInOn()
        share.plexChanged()
        assertTrue(share.receive(doc("""{"plex":{"serverId":"srv2","serverName":"Cabin","changedAt":1}}""")))
        assertEquals(home, store.plex.first()!!.server)
    }

    @Test fun aRemovalSignsOutAndClears() = runBlocking {
        signedInOn()
        seerrStore.connect(seerrUrl, "s")
        share.receive(doc("""{"plex":{"removed":true,"changedAt":9000000}}"""))
        assertNull(store.plex.first())
        assertNull(seerrStore.setup.first())
        coVerify { library.clear() }
    }

    @Test fun arrivingSettingsWaitForASignInThenApply() = runBlocking {
        val remote = doc(
            """{"plex":{"serverId":"srv2","serverName":"Cabin","changedAt":9000000},"seerr":{"url":"$seerrUrl","changedAt":9000000}}""",
        )
        share.receive(remote)
        assertNull("arriving settings never sign anyone in", store.plex.first())
        assertNull(seerrStore.setup.first())
        store.signIn("acct", "Nick", false)
        share.applyWaiting()
        assertEquals(cabin, store.plex.first()!!.server)
        assertEquals(seerrUrl, seerrStore.setup.first()!!.baseUrl)
    }

    @Test fun aRemovalFromBeforeTheSignInIsNotApplied() = runBlocking {
        share.receive(doc("""{"plex":{"removed":true,"changedAt":9000000},"seerr":{"removed":true,"changedAt":9000000}}"""))
        store.signIn("acct", "Nick", false)
        share.applyWaiting()
        assertNotNull(store.plex.first())
    }

    @Test fun aSeerrRemovalDisconnects() = runBlocking {
        signedInOn()
        seerrStore.connect(seerrUrl, "s")
        share.receive(doc("""{"seerr":{"removed":true,"changedAt":9000000}}"""))
        assertNull(seerrStore.setup.first())
    }

    @Test fun theSameSeerrAddressIsNotConnectedAgain() = runBlocking {
        signedInOn()
        seerrStore.connect(seerrUrl, "s")
        share.receive(doc("""{"seerr":{"url":"$seerrUrl","changedAt":9000000}}"""))
        assertTrue(seerrTransport.calls.isEmpty())
    }

    @Test fun separateAccountsArriveAsASetting() = runBlocking {
        share.receive(doc("""{"perProfile":{"on":true,"changedAt":9000000}}"""))
        assertTrue(store.perProfile.first())
        assertTrue(MediaScope.perProfile.value)
    }

    @Test fun olderBuildsPartsAreKeptButNotApplied() = runBlocking {
        val remote = doc("""{"notifyReady":{"on":false,"changedAt":9000000},"playlistWatch":{"on":false,"changedAt":9000000},"jellyfin":{"servers":[1],"changedAt":2}}""")
        share.receive(remote)
        assertTrue("playlist reporting stays per device", store.reportsPlaylistWatch())
        val stored = share.current()
        assertEquals(remote["notifyReady"], stored["notifyReady"])
        assertEquals(remote["jellyfin"], stored["jellyfin"])
    }

    @Test fun aFailingApplyDoesNotFailTheReceive() = runBlocking {
        signedInOn()
        plexTransport.answer = { _, _ -> throw IllegalStateException("boom") }
        share.receive(doc("""{"plex":{"serverId":"srv2","serverName":"Cabin","changedAt":9000000}}"""))
        assertEquals(home, store.plex.first()!!.server)
        assertEquals("srv2", SharedSetup.plexOf(share.current())!!.serverId)
    }

    // Dispatcharr Sync

    @Test fun aPayloadFromAnOlderBuildWithNoSignInIsTakenIn() = runBlocking {
        signedInOn()
        val newer = share.receiveSync(doc("""{"plex":{"serverId":"srv2","serverName":"Cabin","changedAt":9000000}}"""), isBase = true).sendBack
        assertTrue("our sign-in is sent back", newer)
        assertEquals(cabin, store.plex.first()!!.server)
    }

    @Test fun anEmptyPayloadOnASignedOutDeviceAsksForNothing() = runBlocking {
        assertFalse(share.receiveSync(JsonObject(emptyMap()), isBase = true).sendBack)
    }

    @Test fun anotherProfilesPayloadLeavesTheSharedSetupAlone() = runBlocking {
        activateProfile("p")
        assertFalse(share.receiveSync(doc("""{"plex":{"serverId":"srv2","serverName":"Cabin","changedAt":9000000}}"""), isBase = false).sendBack)
        assertNull(share.document.first())
    }

    @Test fun anArrivingSignInConnectsTheWaitingRequestServer() = runBlocking {
        share.receive(doc("""{"seerr":{"url":"$seerrUrl","changedAt":9000000}}"""))
        val remote = SharedSetup.with(
            JsonObject(emptyMap()), PlexAccountPart.PART,
            PlexAccountPart.encode(PlexAccountPart.Account("acct", "Nick", false, "srv1", null), 9_000_000),
        )
        share.receiveSync(remote, isBase = true)
        assertEquals("acct", store.plex.first()!!.accountToken)
        assertEquals(seerrUrl, seerrStore.setup.first()!!.baseUrl)
    }

    @Test fun separateAccountsTurnedOffHereLeavesAnotherProfilesSignIn() = runBlocking {
        share.perProfileChanged(false)
        activateProfile("p")
        val remote = SharedSetup.with(
            JsonObject(emptyMap()), PlexAccountPart.PART,
            PlexAccountPart.encode(PlexAccountPart.Account("p-acct", "P", false, null, null), 9_000_000),
        )
        assertFalse(share.receiveSync(remote, isBase = false).sendBack)
        assertNull(store.plex.first())
    }

    @Test fun syncSourceMovesWithTheDocumentAndTheAccount() = runBlocking {
        val before = share.syncSource.first()
        signedInOn()
        share.plexChanged()
        val after = share.syncSource.first()
        assertTrue(before != after)
        assertNotNull(after.first)
    }

    /** Another device's side of the same sync, on its own store. */
    private inner class Device {
        val store = MediaTesting.store(clock = clock)
        val repo = MediaServerRepository(store, plexTransport, PlexEndpoints("https://acct", "https://res"))
        private val requests = SeerrStore(MediaTesting.dataStore(), MediaTesting.cipher())
        val share = MediaServerShare(
            mockk<Context>(relaxed = true), MediaTesting.dataStore(), repo, library,
            SeerrRepository(seerrTransport, requests, store, clock), preferences,
            PlexAccountSync(repo, library), UserAccountSync(repo, requests), clock,
        ) { }
    }

    @Test fun `taking in shared libraries does not make a device's old sign-in the newest`() = runBlocking {
        val tv = Device()
        signedInOn()
        store.setLibraries(setOf("1"))
        share.plexChanged()
        clock.advance(60_000)
        tv.share.receiveSync(share.outgoing(null, true)!!, isBase = true)
        assertEquals("acct", tv.store.plex.first()?.accountToken)
        // While the TV is off, this device signs out and in again: a new token, all libraries.
        clock.advance(3_600_000)
        store.signOut()
        share.plexRemoved()
        clock.advance(10_000)
        store.signIn("new", "Nick", false)
        store.setServer(home)
        share.plexChanged()
        clock.advance(3_600_000)
        tv.share.receiveSync(share.outgoing(null, true)!!, isBase = true)
        assertEquals("new", tv.store.plex.first()?.accountToken)
        tv.share.outgoing(share.outgoing(null, true), true)?.let { share.receiveSync(it, isBase = true) }
        assertEquals("new", store.plex.first()?.accountToken)
    }

    @Test fun `a sign-in taken in while Plex does not answer is tried again`() = runBlocking {
        val tv = Device()
        signedInOn()
        share.plexChanged()
        val sent = share.outgoing(null, true)!!
        val answer = plexTransport.answer
        plexTransport.answer = { _, _ -> null }
        assertTrue(tv.share.receiveSync(sent, isBase = true).tryAgain)
        assertNull(tv.store.plex.first())
        plexTransport.answer = answer
        assertFalse(tv.share.receiveSync(sent, isBase = true).tryAgain)
        assertEquals("srv1", tv.store.plex.first()?.server?.id)
    }

    @Test fun `a request server that does not answer holds nothing up and is tried again later`() = runBlocking {
        signedInOn()
        val sent = doc("""{"seerr":{"url":"$seerrUrl","changedAt":9000000}}""")
        val answer = seerrTransport.answer
        seerrTransport.answer = { _, _, _ -> null }
        val received = share.receiveSync(sent, isBase = true)
        assertFalse("this device's own changes can still be sent", received.tryAgain)
        assertTrue(received.sendBack)
        assertNull(seerrStore.setup.first())
        share.retryUnapplied()
        assertNull(seerrStore.setup.first())
        seerrTransport.answer = answer
        share.retryUnapplied()
        assertEquals(seerrUrl, seerrStore.setup.first()?.baseUrl)
        val asked = seerrTransport.calls.size
        share.retryUnapplied()
        assertEquals("nothing is left to try", asked, seerrTransport.calls.size)
    }

    @Test fun `a change left over for the shared account is not applied to a profile's own`() = runBlocking {
        signedInOn()
        val answer = plexTransport.answer
        plexTransport.answer = { _, _ -> null }
        share.receive(doc("""{"plex":{"serverId":"srv2","serverName":"Cabin","changedAt":9000000}}"""))
        assertEquals(home, store.plex.first()?.server)
        plexTransport.answer = answer
        store.setPerProfile(true)
        activateProfile("p")
        store.signIn("p-acct", "P", false)
        store.setServer(home)
        share.applyWaiting(ServerKind.EMBY)
        share.retryUnapplied()
        assertEquals("the profile's own server stays", home, store.plex.first()?.server)
        activateProfile("")
        share.retryUnapplied()
        assertEquals("the default profile gets its change", cabin, store.plex.first()?.server)
    }

    @Test fun `a change made here is newer than one from a device whose clock runs ahead`() = runBlocking {
        val ahead = clock() / 1000 + 9_000
        signedInOn()
        store.setAccountStamp(ahead)
        store.signOut()
        assertTrue(store.accountStamp() > ahead)
    }
}
