package com.aeriotv.android.core.playback

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Before
import org.junit.Test

class AudioSyncOffsetTest {

    private class MemoryStore : AudioSyncOffset.Store {
        val saved = mutableMapOf<String, Long>()
        override fun load(key: String): Long = saved[key] ?: 0L
        override fun save(key: String, ms: Long) {
            if (ms == 0L) saved.remove(key) else saved[key] = ms
        }
    }

    private lateinit var store: MemoryStore

    @Before fun setUp() {
        AudioSyncOffset.resetForTest()
        store = MemoryStore()
        AudioSyncOffset.store = store
    }

    @After fun tearDown() = AudioSyncOffset.resetForTest()

    @Test fun `a value set on a channel is saved for that channel`() {
        AudioSyncOffset.tuned("disp:tsn3")
        AudioSyncOffset.channelMs = 450L
        assertEquals(450L, store.saved["disp:tsn3"])
    }

    @Test fun `each channel gets its own value back when tuned`() {
        AudioSyncOffset.tuned("disp:tsn3")
        AudioSyncOffset.channelMs = 450L
        AudioSyncOffset.tuned("disp:ctv")
        assertEquals(0L, AudioSyncOffset.channelMs)
        AudioSyncOffset.channelMs = -200L
        AudioSyncOffset.tuned("disp:tsn3")
        assertEquals(450L, AudioSyncOffset.channelMs)
        AudioSyncOffset.tuned("disp:ctv")
        assertEquals(-200L, AudioSyncOffset.channelMs)
    }

    @Test fun `a value saved in an earlier run comes back`() {
        store.saved["disp:tsn3"] = 800L
        AudioSyncOffset.tuned("disp:tsn3")
        assertEquals(800L, AudioSyncOffset.offsetFor(perChannel = true))
    }

    @Test fun `the player stopping between tunes keeps the channel's value`() {
        AudioSyncOffset.tuned("disp:tsn3")
        AudioSyncOffset.channelMs = 300L
        AudioSyncOffset.tuned(null)
        assertEquals(300L, AudioSyncOffset.channelMs)
        AudioSyncOffset.tuned("disp:tsn3")
        assertEquals(300L, AudioSyncOffset.channelMs)
    }

    @Test fun `setting a channel back to zero forgets it`() {
        AudioSyncOffset.tuned("disp:tsn3")
        AudioSyncOffset.channelMs = 300L
        AudioSyncOffset.channelMs = 0L
        assertFalse(store.saved.containsKey("disp:tsn3"))
    }

    @Test fun `on-demand playback uses the session value and saves nothing`() {
        AudioSyncOffset.tuned("disp:tsn3")
        AudioSyncOffset.channelMs = 300L
        AudioSyncOffset.sessionMs = -150L
        assertEquals(-150L, AudioSyncOffset.offsetFor(perChannel = false))
        assertEquals(300L, AudioSyncOffset.offsetFor(perChannel = true))
        assertEquals(mapOf("disp:tsn3" to 300L), store.saved)
    }

    @Test fun `values are clamped, saved ones included`() {
        store.saved["disp:old"] = 5_000L
        AudioSyncOffset.tuned("disp:old")
        assertEquals(AudioSyncOffset.MAX_MS, AudioSyncOffset.channelMs)
        AudioSyncOffset.channelMs = -9_000L
        assertEquals(AudioSyncOffset.MIN_MS, store.saved["disp:old"])
        AudioSyncOffset.sessionMs = 9_000L
        assertEquals(AudioSyncOffset.MAX_MS, AudioSyncOffset.sessionMs)
    }
}
