package com.aeriotv.android.core.media.share

import android.content.Context
import com.aeriotv.android.core.media.MediaServerLibrary
import com.aeriotv.android.core.media.MediaServerRepository
import com.aeriotv.android.core.media.plex.PlexEndpoints
import com.aeriotv.android.core.media.seerr.SeerrRepository
import com.aeriotv.android.core.media.seerr.SeerrStore
import com.aeriotv.android.core.media.server.ServerKind
import com.aeriotv.android.core.media.server.UserServer
import com.aeriotv.android.core.media.server.UserSignIn
import com.aeriotv.android.core.media.testing.FakePlexTransport
import com.aeriotv.android.core.media.testing.FakeSeerrTransport
import com.aeriotv.android.core.media.testing.MediaTesting
import com.aeriotv.android.core.preferences.AppPreferences
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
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
 * Two devices of one home, with every mix of servers: what is signed in to, chosen and signed out of
 * on one is so on the other, with no request to those servers and nothing sent back and forth. The
 * playlist is not part of this: it syncs on its own whatever servers there are.
 */
@RunWith(Parameterized::class)
class ShareMixTest(@Suppress("unused") private val name: String, private val kinds: Set<ServerKind>) {
    companion object {
        @JvmStatic
        @Parameterized.Parameters(name = "{0}")
        fun mixes(): List<Array<Any>> = (0 until (1 shl ServerKind.entries.size)).map { bits ->
            val kinds = ServerKind.entries.filterIndexed { i, _ -> bits shr i and 1 == 1 }.toSet()
            arrayOf(kinds.joinToString(" + ") { it.label }.ifEmpty { "nothing" }, kinds)
        }

        private const val REQUESTS = "https://requests.example.test"
    }

    private val clock = MediaTesting.Clock(5_000_000_000L)
    private val others = kinds - ServerKind.PLEX

    private inner class Device {
        val store = MediaTesting.store(clock = clock)
        val repo = MediaServerRepository(store, FakePlexTransport(), PlexEndpoints("https://acct", "https://res"))
        val seerrStore = SeerrStore(MediaTesting.dataStore(), MediaTesting.cipher())
        private val requests = FakeSeerrTransport()
        val calls get() = requests.calls
        private val seerr = SeerrRepository(requests, seerrStore, store, clock)
        private val library = mockk<MediaServerLibrary>(relaxed = true)
        val share = MediaServerShare(
            mockk<Context>(relaxed = true), MediaTesting.dataStore(), repo, library, seerr,
            mockk<AppPreferences> { every { syncMasterEnabled } returns MutableStateFlow(false) },
            PlexAccountSync(repo, library), UserAccountSync(repo, seerrStore), clock,
        ) {}

        /** Takes in both categories as Dispatcharr Sync brings them; true when it would send its own back. */
        suspend fun takes(from: Device): Boolean {
            val setup = from.share.outgoing(null, isBase = true)
            val accounts = from.share.accountsOutgoing(null, isBase = true)
            val a = setup != null && share.receiveSync(setup, isBase = true).sendBack
            val b = accounts != null && share.receiveAccounts(accounts, isBase = true)
            return a || b
        }
    }

    private lateinit var tv: Device
    private lateinit var phone: Device

    @Before fun setUp() = runBlocking {
        MediaTesting.resetGlobals()
        tv = Device()
        phone = Device()
        for (kind in kinds) {
            if (kind == ServerKind.PLEX) {
                tv.store.signIn("plex-acct", "Nick", false)
            } else {
                tv.store.signInTo(kind, UserServer("id-${kind.id}", "Home ${kind.label}", "http://${kind.id}.test"), UserSignIn("token-${kind.id}", "u", "alex", "id-${kind.id}"))
                tv.share.serverChanged(kind)
            }
        }
    }

    @After fun tearDown() = MediaTesting.resetGlobals()

    @Test fun `the other device ends up with the same servers, and has nothing to send back`() = runBlocking {
        assertFalse(phone.takes(tv))
        assertEquals(tv.store.accounts.first(), phone.store.accounts.first())
        assertEquals(others, phone.store.accounts.first().keys)
        assertEquals("plex-acct".takeIf { ServerKind.PLEX in kinds }, phone.store.plex.first()?.accountToken)
        assertTrue(phone.calls.toString(), phone.calls.isEmpty())
        // And back: nothing changes on the first one.
        val before = tv.store.accounts.first()
        assertFalse(tv.takes(phone))
        assertEquals(before, tv.store.accounts.first())
    }

    @Test fun `libraries chosen for one server later leave the others as they were`() = runBlocking {
        phone.takes(tv)
        for (kind in others) {
            clock.advance(10_000)
            tv.store.setLibraries(kind, setOf("lib-of-${kind.id}"))
            tv.share.serverChanged(kind)
            phone.takes(tv)
            assertEquals(tv.store.accounts.first(), phone.store.accounts.first())
            assertEquals(setOf("lib-of-${kind.id}"), phone.store.account(kind).first()!!.libraryKeys)
        }
    }

    @Test fun `signing out of one server signs out of that one alone`() = runBlocking {
        phone.takes(tv)
        for (kind in others) {
            clock.advance(10_000)
            tv.share.serverRemoved(kind)
            tv.repo.signOut(kind)
            phone.takes(tv)
            assertNull(phone.store.account(kind).first())
            assertEquals(tv.store.accounts.first(), phone.store.accounts.first())
            assertEquals(ServerKind.PLEX in kinds, phone.store.plex.first() != null)
        }
    }

    @Test fun `requests signed in to with one server work on the other device with no password`() = runBlocking {
        for (kind in others) {
            clock.advance(10_000)
            tv.seerrStore.connect(REQUESTS, "connect.sid=${kind.id}", null, kind.label)
            tv.share.seerrChanged()
            // The address stays the same while the server behind it changes. The sign-ins may arrive before the setup, or after.
            repeat(2) { phone.takes(tv) }
            val got = phone.seerrStore.setup.first()
            assertEquals(listOf(REQUESTS, kind.label, "connect.sid=${kind.id}"), listOf(got?.baseUrl, got?.serverKind, got?.session))
            assertTrue(phone.calls.toString(), phone.calls.isEmpty())
        }
    }

    @Test fun `a sign-out that arrives ends the requests signed in to with it`() = runBlocking {
        for (kind in others) {
            clock.advance(10_000)
            tv.seerrStore.connect(REQUESTS, "connect.sid=${kind.id}", null, kind.label)
            tv.share.seerrChanged()
            repeat(2) { phone.takes(tv) }
            clock.advance(10_000)
            // Only the sign-in part, as for a profile with its own account.
            tv.repo.signOut(kind)
            phone.share.receiveAccounts(tv.share.accountsOutgoing(null, isBase = true)!!, isBase = true)
            assertNull(phone.seerrStore.setup.first())
            assertEquals(others.drop(others.indexOf(kind) + 1).toSet(), phone.store.accounts.first().keys)
        }
    }

    /** An app from before a server type drops nothing it does not know, but one that did is told again. */
    @Test fun `a sign-in missing from what arrives is sent back`() = runBlocking {
        val all = tv.share.accountsOutgoing(null, isBase = true) ?: JsonObject(emptyMap())
        for (kind in others) {
            val without = JsonObject(all - UserAccountPart.part(kind))
            assertTrue(tv.share.receiveAccounts(without, isBase = true))
            assertEquals(others, tv.store.accounts.first().keys)
        }
    }
}
