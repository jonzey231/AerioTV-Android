package com.aeriotv.android.feature.player

import androidx.lifecycle.Lifecycle.Event
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HiddenWindowRestartTest {
    private val restart = HiddenWindowRestart()

    @Test
    fun `the start sent at launch does not rebuild the view`() {
        assertFalse(restart.needsNewView(Event.ON_CREATE, hidden = true))
        assertFalse(restart.needsNewView(Event.ON_START, hidden = true))
        assertFalse(restart.needsNewView(Event.ON_RESUME, hidden = true))
    }

    @Test
    fun `every return from the background while hidden rebuilds it`() {
        restart.needsNewView(Event.ON_START, hidden = true)
        repeat(2) {
            assertFalse(restart.needsNewView(Event.ON_STOP, hidden = true))
            assertTrue(restart.needsNewView(Event.ON_START, hidden = true))
        }
    }

    @Test
    fun `a visible player keeps its view, and that return is not remembered`() {
        restart.needsNewView(Event.ON_STOP, hidden = false)
        assertFalse(restart.needsNewView(Event.ON_START, hidden = false))
        assertFalse(restart.needsNewView(Event.ON_START, hidden = true))
    }
}
