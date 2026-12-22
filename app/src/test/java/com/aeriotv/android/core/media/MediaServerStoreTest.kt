package com.aeriotv.android.core.media

import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import com.aeriotv.android.core.media.state.PendingReports
import com.aeriotv.android.core.media.testing.MediaTesting
import com.aeriotv.android.core.media.testing.MediaTesting.activateProfile
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class MediaServerStoreTest {
    private val ds = MediaTesting.dataStore()
    private val clock = MediaTesting.Clock(1_000_000_000L)
    private lateinit var store: MediaServerStore

    @Before fun setUp() {
        MediaTesting.resetGlobals()
        store = MediaTesting.store(ds, clock = clock)
    }

    @After fun tearDown() = MediaTesting.resetGlobals()

    private fun raw(name: String) = runBlocking { ds.data.first()[stringPreferencesKey(name)] }

    @Test fun signedOutReadsAsNothing() = runBlocking {
        assertNull(store.plex.first())
        assertFalse(store.defaultSignedIn())
        assertEquals(0L, store.accountStamp())
    }

    @Test fun signInIsReadBackAndSealedAtRest() = runBlocking {
        store.signIn("account-token", "Nick", hasPass = true)
        val setup = store.plex.first()!!
        assertEquals("account-token", setup.accountToken)
        assertEquals("Nick", setup.accountName)
        assertTrue(setup.accountHasPass)
        assertNull(setup.server)
        assertNull(setup.libraryKeys)
        assertEquals(MediaTesting.ENC + "account-token", raw("plex_token"))
        assertTrue(store.defaultSignedIn())
        assertEquals(1_000_000L, store.accountStamp())
    }

    @Test fun serverIsSealedAtRestAndDecodedBack() = runBlocking {
        store.signIn("t", "n", false)
        val server = MediaTesting.server()
        store.setServer(server)
        assertEquals(server, store.plex.first()!!.server)
        assertTrue(raw("plex_server")!!.startsWith(MediaTesting.ENC))
        assertFalse("the server token never sits in plain text", raw("plex_server")!!.removePrefix(MediaTesting.ENC).isEmpty())
    }

    @Test fun aTokenThatCannotBeOpenedReadsAsSignedOut() = runBlocking {
        val locked = MediaTesting.store(ds, cipher = MediaTesting.cipher(failOpen = true))
        store.signIn("t", "n", false)
        assertNull(locked.plex.first())
    }

    @Test fun signingInAgainDropsTheServerAndLibraries() = runBlocking {
        store.signIn("t", "n", false)
        store.setServer(MediaTesting.server())
        store.setLibraries(setOf("1"))
        store.signIn("t2", "n2", false)
        val setup = store.plex.first()!!
        assertNull(setup.server)
        assertNull(setup.libraryKeys)
    }

    @Test fun refreshingTheSameServerKeepsTheLibraryChoiceAndStamp() = runBlocking {
        store.signIn("t", "n", false)
        store.setServer(MediaTesting.server())
        store.setLibraries(setOf("1", "2"))
        val stamp = store.accountStamp()
        clock.advance(60_000)
        val moved = MediaTesting.server(uris = listOf("https://new.plex.direct:32400"))
        store.setServer(moved)
        val setup = store.plex.first()!!
        assertEquals(moved, setup.server)
        assertEquals(setOf("1", "2"), setup.libraryKeys)
        assertEquals("an address refresh is not an account change", stamp, store.accountStamp())
    }

    @Test fun anotherServerDropsTheLibraryChoiceAndMovesTheStamp() = runBlocking {
        store.signIn("t", "n", false)
        store.setServer(MediaTesting.server())
        store.setLibraries(setOf("1"))
        clock.advance(60_000)
        store.setServer(MediaTesting.server(id = "srv2"))
        assertNull(store.plex.first()!!.libraryKeys)
        assertEquals(1_000_060L, store.accountStamp())
    }

    @Test fun theSameLibraryChoiceIsNoChange() = runBlocking {
        store.signIn("t", "n", false)
        store.setLibraries(setOf("1"))
        val stamp = store.accountStamp()
        clock.advance(5_000)
        store.setLibraries(setOf("1"))
        assertEquals(stamp, store.accountStamp())
        store.setLibraries(null)
        assertNull(store.plex.first()!!.libraryKeys)
        assertEquals(stamp + 5, store.accountStamp())
    }

    @Test fun signOutClearsEverythingButTheInstallId() = runBlocking {
        val id = store.clientId()
        store.signIn("t", "n", true)
        store.setServer(MediaTesting.server())
        store.setLibraries(setOf("1"))
        store.updatePending({ listOf(PendingReports.Report("srv1", "1", 5, 10, null, 1)) })
        clock.advance(1_000)
        store.signOut()
        assertNull(store.plex.first())
        assertTrue(store.pendingReports().isEmpty())
        assertNull(raw("plex_token"))
        assertNull(raw("plex_server"))
        assertEquals(id, store.clientId())
        assertEquals("a sign-out is a change other devices hear of", 1_000_001L, store.accountStamp())
    }

    @Test fun clientIdIsMadeOnceAndKept() = runBlocking {
        val first = store.clientId()
        assertEquals(first, store.clientId())
        assertEquals(first, MediaTesting.store(ds).clientId())
        assertNotEquals(first, MediaTesting.store().clientId())
    }

    @Test fun pendingReportsRoundTrip() = runBlocking {
        val r = PendingReports.Report("srv1", "42", 1000, 2000, null, 77)
        store.updatePending({ PendingReports.add(it, r) })
        assertEquals(listOf(r), store.pendingReports())
        store.updatePending({ PendingReports.without(it, "srv1", "42") })
        assertTrue(store.pendingReports().isEmpty())
    }

    /** A report made before the profile changed is held for the account it was made with. */
    @Test fun reportsAreHeldForTheAccountTheyWereMadeWith() = runBlocking {
        MediaScope.setPerProfile(true)
        store.signIn("t", "n", false)
        store.setServer(MediaTesting.server())
        val r = PendingReports.Report("srv1", "42", 5, 10, null, 1)
        activateProfile("p2")
        store.updatePending({ it + r }, "")
        assertTrue(store.pendingReports().isEmpty())
        assertEquals(listOf(r), store.pendingReports(""))
        assertEquals("srv1", store.serverIdOf("plex", ""))
        assertNull("the profile has no server of its own", store.serverIdOf("plex", "@prof:p2"))
        assertNull(store.serverIdOf("emby-8d3c", ""))
    }

    @Test fun playlistWatchIsOnUntilTurnedOff() = runBlocking {
        assertTrue(store.reportsPlaylistWatch())
        store.setReportsPlaylistWatch(false)
        assertFalse(store.reportsPlaylistWatch())
        assertFalse(store.playlistWatch.first())
    }

    @Test fun sharedSignInIsSeenByEveryProfile() = runBlocking {
        store.signIn("shared", "n", false)
        activateProfile("kid")
        assertEquals("shared", store.plex.first()!!.accountToken)
        assertFalse("a shared account is the default profile's to report to", MediaScope.reportsForCurrent())
    }

    @Test fun perProfileGivesEachProfileItsOwnSignIn() = runBlocking {
        store.signIn("default-token", "Default", false)
        store.setPerProfile(true)
        assertTrue(store.perProfile.first())
        activateProfile("p2")
        assertNull("a profile with its own account starts signed out", store.plex.first())
        assertTrue(MediaScope.reportsForCurrent())
        store.signIn("p2-token", "P2", false)
        assertEquals("p2-token", store.plex.first()!!.accountToken)
        assertNotNull(raw("plex_token@prof:p2"))
        store.signOut()
        assertNull(store.plex.first())
        activateProfile("")
        assertEquals("the default profile keeps its own", "default-token", store.plex.first()!!.accountToken)
        assertTrue(store.defaultSignedIn())
    }

    @Test fun theSettingIsReadFromDiskWhenTheStoreStarts() = runBlocking {
        ds.edit { it[booleanPreferencesKey("plex_per_profile")] = true }
        MediaTesting.resetGlobals()
        MediaTesting.store(ds)
        assertTrue(MediaScope.perProfile.value)
    }

    @Test fun applyToProfilesCopiesTheSignInServerAndLibraries() = runBlocking {
        store.setPerProfile(true)
        store.signIn("t", "Nick", hasPass = true)
        store.setServer(MediaTesting.server())
        store.setLibraries(setOf("1"))
        ds.edit { it[stringPreferencesKey("plex_pending_reports@prof:a")] = "[]" }
        clock.advance(3_000)
        store.applyToProfiles(listOf("", "a", "b"))
        for (id in listOf("a", "b")) {
            activateProfile(id)
            val setup = store.plex.first()!!
            assertEquals("t", setup.accountToken)
            assertEquals("Nick", setup.accountName)
            assertTrue(setup.accountHasPass)
            assertEquals("srv1", setup.server!!.id)
            assertEquals(setOf("1"), setup.libraryKeys)
            assertEquals(1_000_003L, store.accountStamp())
        }
        assertNull(raw("plex_pending_reports@prof:a"))
    }

    @Test fun applyToProfilesFromASignedOutProfileSignsThemOut() = runBlocking {
        store.setPerProfile(true)
        activateProfile("a")
        store.signIn("a-token", "A", false)
        store.setLibraries(setOf("9"))
        activateProfile("")
        store.applyToProfiles(listOf("a"))
        activateProfile("a")
        assertNull(store.plex.first())
        assertNull(ds.data.first()[androidx.datastore.preferences.core.stringSetPreferencesKey("plex_libraries@prof:a")])
    }

    @Test fun notNowIsKeptForEachProfile() = runBlocking {
        assertFalse(store.promptDismissed.first())
        store.dismissPrompt()
        assertTrue(store.promptDismissed.first())
        activateProfile("p")
        assertFalse("shared accounts or not, each profile says Not Now for itself", store.promptDismissed.first())
        store.dismissPrompt()
        assertTrue(store.promptDismissed.first())
    }

    @Test fun accountStampsMoveForAnyProfile() = runBlocking {
        val before = store.accountStamps.first()
        store.setPerProfile(true)
        activateProfile("x")
        store.setAccountStamp(99)
        val after = store.accountStamps.first()
        assertNotEquals(before, after)
        assertTrue(after.contains("plex_account_changed@prof:x=99"))
        assertEquals(99L, ds.data.first()[longPreferencesKey("plex_account_changed@prof:x")])
    }
}
