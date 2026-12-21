package com.aeriotv.android.core.media.share

import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import com.aeriotv.android.core.media.MediaServerRepository
import com.aeriotv.android.core.media.MediaServerStore
import com.aeriotv.android.core.media.plex.PlexEndpoints
import com.aeriotv.android.core.media.seerr.SeerrStore
import com.aeriotv.android.core.media.server.ServerKind
import com.aeriotv.android.core.media.server.UserServer
import com.aeriotv.android.core.media.server.UserSignIn
import com.aeriotv.android.core.media.testing.FakePlexTransport
import com.aeriotv.android.core.media.testing.MediaTesting
import com.aeriotv.android.core.sync.dsync.DsyncAtRest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** Several servers with sign-ins of their own, side by side: each kind's stored and shared data is its own. */
class ServerKindsShareTest {
    private val ds = MediaTesting.dataStore()
    private lateinit var store: MediaServerStore
    private lateinit var seerr: SeerrStore
    private lateinit var sync: UserAccountSync

    private fun server(kind: ServerKind) = UserServer("id-${kind.id}", "Home ${kind.label}", "http://${kind.id}.test")
    private fun signIn(kind: ServerKind) = UserSignIn("token-${kind.id}", "user-${kind.id}", "alex", "id-${kind.id}")

    @Before fun setUp() {
        MediaTesting.resetGlobals()
        store = MediaTesting.store(ds)
        seerr = SeerrStore(MediaTesting.dataStore(), MediaTesting.cipher())
        sync = UserAccountSync(MediaServerRepository(store, FakePlexTransport(), PlexEndpoints("https://acct", "https://res")), seerr)
    }

    @After fun tearDown() = MediaTesting.resetGlobals()

    /** Written on people's devices and read by the Apple and Roku apps: a change here loses their sign-ins. */
    @Test fun storedAndSharedNamesNeverChange() {
        assertEquals(listOf("plex", "emby", "jellyfin"), ServerKind.entries.map { it.id })
        assertEquals(listOf("emby", "jellyfin"), ServerKind.USER_KINDS.map(SharedSetup::part))
        assertEquals(listOf("embyAccount", "jellyfinAccount"), ServerKind.USER_KINDS.map(UserAccountPart::part))
        assertEquals("emby-8d3c", ServerKind.EMBY.tag("8D3C"))
        assertEquals("jellyfin-8d3c", ServerKind.JELLYFIN.tag("8D3C"))
        assertEquals("plex", ServerKind.PLEX.tag("anything"))
        val file = DriveAccountsFile.encode(DriveAccountsFile(ServerKind.USER_KINDS.associateWith(::account)))
        assertEquals(setOf("v", "embySignIn", "jellyfinSignIn"), Json.parseToJsonElement(file).jsonObject.keys)
    }

    private fun account(kind: ServerKind) =
        UserAccountPart.Account("token-${kind.id}", "user-${kind.id}", "alex", "id-${kind.id}", "Home ${kind.label}", "http://${kind.id}.test", null)

    @Test fun eachKindKeepsItsOwnStoredKeys() = runBlocking {
        for (kind in ServerKind.USER_KINDS) store.signInTo(kind, server(kind), signIn(kind))
        val names = ds.data.first().asMap().keys.map { it.name }
        for (kind in ServerKind.USER_KINDS) {
            assertEquals(
                setOf("token", "server", "user_id", "user_name", "account_changed").map { "${kind.id}_$it" }.toSet(),
                names.filter { it.startsWith("${kind.id}_") }.toSet(),
            )
        }
    }

    /** The raw keys the first version with Emby wrote: an update must not sign anyone out. */
    @Test fun anEmbySignInStoredByTheFirstVersionIsStillRead() = runBlocking {
        val cipher = MediaTesting.cipher()
        ds.edit {
            it[stringPreferencesKey("emby_token")] = cipher.encrypt("old-token")!!
            it[stringPreferencesKey("emby_server")] = cipher.encrypt("""{"id":"8d3c","name":"Home Emby","address":"http://192.168.1.20:8096"}""")!!
            it[stringPreferencesKey("emby_user_id")] = "user-1"
            it[stringPreferencesKey("emby_user_name")] = "alex"
            it[stringSetPreferencesKey("emby_libraries")] = setOf("lib-movies")
            it[longPreferencesKey("emby_account_changed")] = 42L
        }
        val setup = store.account(ServerKind.EMBY).first()!!
        assertEquals(UserServer("8d3c", "Home Emby", "http://192.168.1.20:8096"), setup.server)
        assertEquals(listOf("old-token", "user-1", "alex", setOf("lib-movies")), listOf(setup.token, setup.userId, setup.userName, setup.libraryKeys))
        assertEquals(42L, store.accountStamp(ServerKind.EMBY))
        assertEquals(setOf(ServerKind.EMBY), store.accountStates().keys)
    }

    @Test fun theDriveFileCarriesEverySignInAndGivesEachBack() {
        val all = ServerKind.USER_KINDS.associateWith(::account)
        assertEquals(all, DriveAccountsFile.decode(DriveAccountsFile.encode(DriveAccountsFile(all)))!!.accounts)
    }

    @Test fun aSignInTakenForOneKindLeavesTheOthersAlone() = runBlocking {
        for (kind in ServerKind.USER_KINDS) {
            store.signInTo(kind, server(kind), signIn(kind))
            store.setAccountStamp(kind, 10)
        }
        for (kind in ServerKind.USER_KINDS) {
            val others = store.accounts.first() - kind
            val newer = account(kind).copy(token = "newer-${kind.id}")
            assertTrue(sync.receive(kind, UserAccountPart.encode(newer, 99), isBase = true, separateOff = false).signedIn)
            assertEquals("newer-${kind.id}", store.account(kind).first()!!.token)
            assertEquals(others, store.accounts.first() - kind)
            sync.receive(kind, UserAccountPart.encode(null, 100), isBase = true, separateOff = false)
            assertNull(store.account(kind).first())
            assertEquals(others, store.accounts.first() - kind)
            store.signInTo(kind, server(kind), signIn(kind))
        }
    }

    @Test fun theRequestSessionTravelsOnlyWithTheKindItWasSignedInToWith() = runBlocking {
        for (kind in ServerKind.USER_KINDS) store.signInTo(kind, server(kind), signIn(kind))
        for (kind in ServerKind.USER_KINDS) {
            seerr.connect("https://requests.test", "connect.sid=${kind.id}", null, kind.label)
            for (other in ServerKind.USER_KINDS) {
                val sent = UserAccountPart.account(sync.outgoing(isBase = true).getValue(other), other)!!.seerrSession
                assertEquals("${other.label} with ${kind.label} requests", if (other == kind) "connect.sid=${kind.id}" else null, sent)
            }
        }
    }

    @Test fun everyKindsSecretsAreSealedAtRest() {
        val parts = ServerKind.USER_KINDS.associate { UserAccountPart.part(it) to UserAccountPart.encode(account(it).copy(seerrSession = "session-${it.id}"), 5) }
        val bucket = JsonObject(mapOf("categories" to JsonObject(mapOf("mediaServerAccounts" to JsonObject(mapOf("data" to JsonObject(parts)))))))
        val sealed = DsyncAtRest.sealBucket(bucket) { "sealed:" + it.reversed() }
        for (kind in ServerKind.USER_KINDS) {
            for (secret in listOf("token-${kind.id}", "http://${kind.id}.test", "session-${kind.id}")) assertFalse(secret, secret in sealed.toString())
        }
        val opened = DsyncAtRest.openBucket(sealed) { if (it.startsWith("sealed:")) it.removePrefix("sealed:").reversed() else it }
        assertEquals(bucket, opened)
    }
}
