package com.aeriotv.android.core.media

import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import com.aeriotv.android.core.media.testing.MediaTesting
import com.aeriotv.android.core.media.testing.MediaTesting.activateProfile
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** The titles hidden from the media server's Continue Watching row: kept, cleared, per profile. */
class ServerContinueStoreTest {
    private val ds = MediaTesting.dataStore()
    private val store = ServerContinueStore(ds)

    @Before fun setUp() {
        MediaTesting.resetGlobals()
        MediaScope.setPerProfile(false)
    }

    @After fun tearDown() = MediaTesting.resetGlobals()

    @Test fun hiddenTitlesAreKeptAndCleared() = runBlocking {
        assertTrue(store.hidden.first().isEmpty())
        store.hide("m:1", 100)
        store.hide("s:2", 200)
        assertEquals(mapOf("m:1" to 100L, "s:2" to 200L), store.hidden.first())
        store.hide("m:1", 300)
        assertEquals(300L, store.hidden.first()["m:1"])
        store.clear()
        assertTrue(store.hidden.first().isEmpty())
    }

    @Test fun hiddenTitlesAreReadAsNothingWhenUnreadable() = runBlocking {
        ds.edit { it[stringPreferencesKey("hidden")] = "[1,2" }
        assertTrue(store.hidden.first().isEmpty())
    }

    @Test fun hiddenTitlesFollowTheProfileWithItsOwnAccount() = runBlocking {
        store.hide("m:1", 1)
        MediaScope.setPerProfile(true)
        activateProfile("p")
        assertTrue(store.hidden.first().isEmpty())
        activateProfile("")
        assertEquals(setOf("m:1"), store.hidden.first().keys)
    }
}
