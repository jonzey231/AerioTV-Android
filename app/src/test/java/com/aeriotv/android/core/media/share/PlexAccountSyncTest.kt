package com.aeriotv.android.core.media.share

import com.aeriotv.android.core.media.MediaScope
import com.aeriotv.android.core.media.MediaServerLibrary
import com.aeriotv.android.core.media.MediaServerRepository
import com.aeriotv.android.core.media.MediaServerStore
import com.aeriotv.android.core.media.plex.PlexEndpoints
import com.aeriotv.android.core.media.plex.PlexResponse
import com.aeriotv.android.core.media.testing.FakePlexTransport
import com.aeriotv.android.core.media.testing.MediaTesting
import com.aeriotv.android.core.media.testing.MediaTesting.activateProfile
import io.mockk.coVerify
import io.mockk.mockk
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** A profile's Plex sign-in carried through Dispatcharr Sync. */
class PlexAccountSyncTest {
    private val transport = FakePlexTransport()
    private val clock = MediaTesting.Clock(2_000_000_000L)
    private lateinit var store: MediaServerStore
    private lateinit var repo: MediaServerRepository
    private val library = mockk<MediaServerLibrary>(relaxed = true)
    private lateinit var sync: PlexAccountSync

    private val server = MediaTesting.server()

    @Before fun setUp() {
        MediaTesting.resetGlobals()
        store = MediaTesting.store(clock = clock)
        repo = MediaServerRepository(store, transport, PlexEndpoints("https://acct", "https://res"))
        sync = PlexAccountSync(repo, library)
        transport.answer = { _, url -> if (url.startsWith("https://res/")) PlexResponse(200, MediaTesting.resourcesBody(server)) else null }
    }

    @After fun tearDown() = MediaTesting.resetGlobals()

    private fun part(token: String? = "remote", at: Long = 3_000_000L, serverId: String? = "srv1", libraries: Set<String>? = setOf("1")) =
        PlexAccountPart.encode(token?.let { PlexAccountPart.Account(it, "Remote", true, serverId, libraries) }, at)

    // outgoing

    @Test fun nothingToSayWhenNeverSignedIn() = runBlocking {
        assertNull(sync.outgoing(isBase = true))
    }

    @Test fun aSignInIsSentWithItsServerAndTime() = runBlocking {
        store.signIn("tok", "Nick", true)
        store.setServer(server)
        store.setLibraries(setOf("2"))
        val out = sync.outgoing(isBase = true)!!
        assertEquals(PlexAccountPart.Account("tok", "Nick", true, "srv1", setOf("2")), PlexAccountPart.account(out))
        assertEquals(2_000_000L, PlexAccountPart.changedAt(out))
    }

    @Test fun aSignOutIsSentAsARemoval() = runBlocking {
        store.signIn("tok", "Nick", true)
        store.signOut()
        val out = sync.outgoing(isBase = true)!!
        assertTrue(PlexAccountPart.isRemoved(out))
        assertNull(PlexAccountPart.account(out))
    }

    @Test fun anotherProfileSendsNothingWhileAccountsAreShared() = runBlocking {
        store.signIn("tok", "Nick", true)
        assertNull(sync.outgoing(isBase = false))
        MediaScope.setPerProfile(true)
        activateProfile("p")
        store.signIn("p-tok", "P", false)
        assertEquals("p-tok", PlexAccountPart.account(sync.outgoing(isBase = false)!!)!!.token)
    }

    // receive

    @Test fun aSignInArrivesOnADeviceThatNeverHadOne() = runBlocking {
        val result = sync.receive(part(at = 0), isBase = true, separateOff = false)
        assertTrue(result.signedIn)
        val setup = store.plex.first()!!
        assertEquals("remote", setup.accountToken)
        assertEquals("Remote", setup.accountName)
        assertEquals(server, setup.server)
        assertEquals(setOf("1"), setup.libraryKeys)
        coVerify { library.clear() }
    }

    @Test fun aNewerSignInReplacesTheOneHere() = runBlocking {
        store.signIn("local", "L", false)
        val result = sync.receive(part(at = 3_000_000), isBase = true, separateOff = false)
        assertTrue(result.signedIn)
        assertEquals("remote", store.plex.first()!!.accountToken)
        assertEquals(3_000_000L, store.accountStamp())
    }

    @Test fun anOlderSignInIsRefusedAndOursIsNewer() = runBlocking {
        store.signIn("local", "L", false)
        val result = sync.receive(part(at = 1_000), isBase = true, separateOff = false)
        assertFalse(result.signedIn)
        assertTrue(result.localIsNewer)
        assertEquals("local", store.plex.first()!!.accountToken)
    }

    @Test fun theSameTimeIsNeitherTakenNorSentBack() = runBlocking {
        store.signIn("local", "L", false)
        val result = sync.receive(part(at = 2_000_000), isBase = true, separateOff = false)
        assertEquals(PlexAccountSync.Result(), result)
    }

    @Test fun aNewerSignOutSignsOutHere() = runBlocking {
        store.signIn("local", "L", false)
        sync.receive(part(token = null, at = 3_000_000), isBase = true, separateOff = false)
        assertNull(store.plex.first())
        assertEquals(3_000_000L, store.accountStamp())
        coVerify { library.clear() }
    }

    @Test fun aSignOutWhenAlreadySignedOutDoesNothing() = runBlocking {
        val result = sync.receive(part(token = null, at = 3_000_000), isBase = true, separateOff = false)
        assertEquals(PlexAccountSync.Result(), result)
        assertEquals(0L, store.accountStamp())
    }

    @Test fun aPartWithNoTokenAndNoRemovalIsIgnored() = runBlocking {
        store.signIn("local", "L", false)
        val broken = kotlinx.serialization.json.JsonObject(mapOf("changedAt" to kotlinx.serialization.json.JsonPrimitive(9_000_000_000L)))
        assertEquals(PlexAccountSync.Result(), sync.receive(broken, isBase = true, separateOff = false))
        assertEquals("local", store.plex.first()!!.accountToken)
    }

    @Test fun aServerPlexCannotNameIsTriedAgainLater() = runBlocking {
        transport.answer = { _, _ -> null }
        val result = sync.receive(part(), isBase = true, separateOff = false)
        assertFalse(result.signedIn)
        assertNull(store.plex.first())
        assertEquals(0L, store.accountStamp())
    }

    @Test fun theSameAccountAndServerKeepsTheSignInAndTakesTheLibraries() = runBlocking {
        store.signIn("remote", "Remote", true)
        store.setServer(server)
        transport.calls.clear()
        sync.receive(part(at = 3_000_000, libraries = setOf("7")), isBase = true, separateOff = false)
        assertTrue("no need to ask Plex", transport.calls.isEmpty())
        assertEquals(setOf("7"), store.plex.first()!!.libraryKeys)
        coVerify(exactly = 0) { library.clear() }
    }

    @Test fun aSignInWithNoServerPickedIsTaken() = runBlocking {
        sync.receive(part(serverId = null, libraries = null), isBase = true, separateOff = false)
        val setup = store.plex.first()!!
        assertNull(setup.server)
        assertNull(setup.libraryKeys)
    }

    @Test fun anotherProfilesSignInTurnsOnSeparateAccounts() = runBlocking {
        activateProfile("p")
        val result = sync.receive(part(), isBase = false, separateOff = false)
        assertTrue(result.signedIn)
        assertTrue(MediaScope.perProfile.value)
        assertEquals("remote", store.plex.first()!!.accountToken)
        activateProfile("")
        assertNull("the default profile is not signed in by it", store.plex.first())
    }

    @Test fun anotherProfilesSignInIsLeftAloneWhenSeparateAccountsWereTurnedOff() = runBlocking {
        activateProfile("p")
        assertEquals(PlexAccountSync.Result(), sync.receive(part(), isBase = false, separateOff = true))
        assertFalse(MediaScope.perProfile.value)
        assertEquals(PlexAccountSync.Result(), sync.receive(part(token = null), isBase = false, separateOff = false))
    }
}
