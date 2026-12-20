package com.aeriotv.android.core.media.seerr

import androidx.datastore.preferences.core.stringPreferencesKey
import com.aeriotv.android.core.media.MediaScope
import com.aeriotv.android.core.media.testing.MediaTesting
import com.aeriotv.android.core.media.testing.MediaTesting.activateProfile
import com.aeriotv.android.core.profiles.ProfileRole
import com.aeriotv.android.core.profiles.ProfileRoles
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

/** The request server's addresses and sign-in as stored on the device: sealed, per profile, hidden from Kids. */
@RunWith(RobolectricTestRunner::class)
class SeerrStoreTest {
    private val ds = MediaTesting.dataStore()
    private val store = SeerrStore(ds, MediaTesting.cipher())

    @Before fun setUp() {
        MediaTesting.resetGlobals()
        MediaScope.setPerProfile(false)
    }

    @After fun tearDown() = MediaTesting.resetGlobals()

    private fun raw(name: String) = runBlocking { ds.data.first()[stringPreferencesKey(name)] }

    @Test fun nothingIsSetUpUntilConnected() = runBlocking {
        assertNull(store.setup.first())
        assertNull(store.available.first())
    }

    @Test fun connectSealsAddressAndSession() = runBlocking {
        store.connect("https://seerr.example.com", "connect.sid=abc", "http://192.168.1.5:5055")
        assertEquals(SeerrSetup("https://seerr.example.com", "connect.sid=abc", "http://192.168.1.5:5055"), store.setup.first())
        assertEquals(MediaTesting.ENC + "connect.sid=abc", raw("seerr_session"))
        assertEquals(MediaTesting.ENC + "https://seerr.example.com", raw("seerr_url"))
        assertEquals(MediaTesting.ENC + "http://192.168.1.5:5055", raw("seerr_local_url"))
    }

    @Test fun connectWithoutAHomeAddressDropsTheOldOne() = runBlocking {
        store.connect("https://a", "s", "http://10.0.0.2")
        store.connect("https://b", "s2")
        assertEquals(SeerrSetup("https://b", "s2", null), store.setup.first())
    }

    @Test fun theSessionEndsAndRenewsKeepingTheAddresses() = runBlocking {
        store.connect("https://a", "s1", "http://10.0.0.2")
        store.endSession()
        assertEquals(SeerrSetup("https://a", null, "http://10.0.0.2"), store.setup.first())
        store.renewSession("s2")
        assertEquals(SeerrSetup("https://a", "s2", "http://10.0.0.2"), store.setup.first())
        store.disconnect()
        assertNull(store.setup.first())
        assertNull(raw("seerr_local_url"))
    }

    @Test fun hiddenFromAKidsProfileButNotFromSettings() = runBlocking {
        store.connect("https://a", "s")
        assertEquals("https://a", store.available.first()!!.baseUrl)
        ProfileRoles.set(ProfileRole.Child)
        assertNull(store.available.first())
        assertEquals("https://a", store.setup.first()!!.baseUrl)
        ProfileRoles.set(null)
        assertEquals("https://a", store.available.first()!!.baseUrl)
    }

    @Test fun keptPerProfileWhenEachHasItsOwnAccount() = runBlocking {
        store.connect("https://default", "s")
        MediaScope.setPerProfile(true)
        activateProfile("p")
        assertNull(store.setup.first())
        store.connect("https://mine", "s")
        assertEquals("https://mine", store.setup.first()!!.baseUrl)
        activateProfile("")
        assertEquals("https://default", store.setup.first()!!.baseUrl)
    }

    /** The constructor the app uses, on the app's own preferences file. */
    @Test fun theAppsStoreKeepsWhatIsConnected() = runBlocking {
        val app = SeerrStore(RuntimeEnvironment.getApplication(), MediaTesting.cipher())
        app.disconnect()
        app.connect("https://seerr.example.com", "connect.sid=a")
        assertEquals(SeerrSetup("https://seerr.example.com", "connect.sid=a", null), app.setup.first())
        app.disconnect()
        assertNull(app.setup.first())
    }
}
