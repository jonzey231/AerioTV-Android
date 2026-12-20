package com.aeriotv.android.core.media.requests

import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import com.aeriotv.android.core.media.MediaScope
import com.aeriotv.android.core.media.testing.MediaTesting
import com.aeriotv.android.core.media.testing.MediaTesting.activateProfile
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

/** The ready board and the notify setting as stored on the device. */
@RunWith(RobolectricTestRunner::class)
class RequestStoreTest {
    private val ds = MediaTesting.dataStore()
    private val store = RequestStore(ds)

    @Before fun setUp() {
        MediaTesting.resetGlobals()
        MediaScope.setPerProfile(false)
    }

    @After fun tearDown() = MediaTesting.resetGlobals()

    @Test fun boardIsEmptyThenEditedThenCleared() = runBlocking {
        assertEquals(ReadyBoard(), store.board.first())
        val title = RequestedTitle(1, true, "Dune", 2021, "/p.png", readyAtMs = 5)
        store.edit { it.copy(waiting = setOf("tv:2"), ready = listOf(title)) }
        store.edit { it.copy(dismissed = it.dismissed + "movie:3") }
        assertEquals(ReadyBoard(setOf("tv:2"), listOf(title), setOf("movie:3")), store.board.first())
        store.clearBoard()
        assertEquals(ReadyBoard(), store.board.first())
    }

    @Test fun anUnreadableBoardStartsOver() = runBlocking {
        ds.edit { it[stringPreferencesKey("ready_board")] = "{not json" }
        assertEquals(ReadyBoard(), store.board.first())
    }

    @Test fun aBoardFromANewerBuildKeepsWhatItKnows() = runBlocking {
        ds.edit { it[stringPreferencesKey("ready_board")] = """{"waiting":["tv:2"],"future":1}""" }
        assertEquals(setOf("tv:2"), store.board.first().waiting)
    }

    @Test fun notifyIsOnUntilTurnedOffAndKeptPerProfile() = runBlocking {
        assertTrue(store.notify.first())
        store.setNotify(false)
        assertFalse(store.notify.first())
        MediaScope.setPerProfile(true)
        activateProfile("p")
        assertTrue(store.notify.first())
        store.edit { it.copy(waiting = setOf("x")) }
        activateProfile("")
        assertTrue(store.board.first().waiting.isEmpty())
    }

    /** The constructor the app uses, on the app's own preferences file. */
    @Test fun theAppsStoreKeepsTheBoard() = runBlocking {
        val app = RequestStore(RuntimeEnvironment.getApplication())
        app.clearBoard()
        app.edit { it.copy(waiting = setOf("movie:1")) }
        assertEquals(setOf("movie:1"), app.board.first().waiting)
        app.clearBoard()
        assertEquals(ReadyBoard(), app.board.first())
    }
}
