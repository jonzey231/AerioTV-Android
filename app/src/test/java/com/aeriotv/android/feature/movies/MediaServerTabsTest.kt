package com.aeriotv.android.feature.movies

import androidx.lifecycle.SavedStateHandle
import com.aeriotv.android.core.data.db.entity.PlaylistEntity
import com.aeriotv.android.core.data.repository.PlaylistRepository
import com.aeriotv.android.core.media.MediaServerLibrary
import com.aeriotv.android.core.media.PlexWatchlist
import com.aeriotv.android.core.media.seerr.Brand
import com.aeriotv.android.core.media.seerr.SeerrRepository
import com.aeriotv.android.core.media.seerr.SeerrSetup
import com.aeriotv.android.core.media.seerr.SeerrStore
import com.aeriotv.android.core.preferences.WatchlistStore
import com.aeriotv.android.testing.MainDispatcherRule
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class MediaSubTabViewModelTest {
    @get:Rule val main = MainDispatcherRule()

    @Test
    fun `sub tabs show with either server, and the brand rows need the request server`() = runTest(main.dispatcher) {
        val connected = MutableStateFlow(false)
        val available = MutableStateFlow<SeerrSetup?>(null)
        val library = mockk<MediaServerLibrary> { every { serverConnected } returns connected }
        val seerr = mockk<SeerrRepository> { every { store } returns mockk<SeerrStore> { every { this@mockk.available } returns available } }
        val vm = MediaSubTabViewModel(library, seerr)
        backgroundScope.launch { vm.enabled.collect {} }
        backgroundScope.launch { vm.requests.collect {} }
        runCurrent()
        assertFalse(vm.enabled.value)
        assertFalse(vm.requests.value)

        connected.value = true
        runCurrent()
        assertTrue(vm.enabled.value)
        assertFalse(vm.requests.value)

        connected.value = false
        available.value = SeerrSetup("http://seerr", "s")
        runCurrent()
        assertTrue(vm.enabled.value)
        assertTrue(vm.requests.value)
        assertEquals(listOf("For You", "Library", "Browse"), MediaSubTab.entries.map { it.label })
    }
}

class FilterMemoryTest {
    @Test
    fun `the picked collection and brand survive in saved state`() {
        val saved = SavedStateHandle()
        val memory = FilterMemory(saved)
        assertNull(memory.collection)
        assertNull(memory.brand)

        val season = SeasonalCollection.entries.first()
        memory.collection = season
        memory.brand = Brand.networks.first { it.label == "HBO" }
        assertEquals(season.name, saved.get<String>("collection"))
        assertEquals(49, saved.get<Int>("brand"))
        assertEquals(false, saved.get<Boolean>("brandIsStudio"))

        val restored = FilterMemory(saved)
        assertEquals(season, restored.collection)
        assertEquals("HBO", restored.brand?.label)

        // A studio and a network can share an id; the saved kind picks the right one.
        restored.brand = Brand.studios.first { it.id == 2 }
        assertEquals("Disney", FilterMemory(saved).brand?.label)

        restored.collection = null
        restored.brand = null
        val cleared = FilterMemory(saved)
        assertNull(cleared.collection)
        assertNull(cleared.brand)
    }

    @Test
    fun `an unknown saved collection or brand reads as none`() {
        val memory = FilterMemory(SavedStateHandle(mapOf("collection" to "GONE", "brand" to 123456, "brandIsStudio" to true)))
        assertNull(memory.collection)
        assertNull(memory.brand)
    }
}

class SeasonChipTest {
    @Test
    fun `the holiday chip shows its emoji and label, an arrow to open and a cross to clear`() {
        val season = SeasonalCollection.entries.first()
        assertEquals("${season.emoji} ${season.label}", seasonChipLabel(season))
        assertEquals("→", seasonChipMark(on = false))
        assertEquals("×", seasonChipMark(on = true))
    }
}

class WatchlistPlexTest {
    @get:Rule val main = MainDispatcherRule()

    private val entries = MutableStateFlow<List<WatchlistStore.Entry>>(emptyList())
    private val store = mockk<WatchlistStore>(relaxed = true) {
        every { observe(any()) } returns entries
    }
    private val playlist = mockk<PlaylistEntity>(relaxed = true)
    private val playlists = mockk<PlaylistRepository> {
        every { observeActiveId() } returns flowOf("p")
        coEvery { activePlaylist() } returns null
    }
    private val plex = mockk<PlexWatchlist>(relaxed = true) { every { items } returns MutableStateFlow(emptyList()) }
    private val serverList = mockk<com.aeriotv.android.core.media.ServerWatchlist>(relaxed = true) {
        every { items } returns MutableStateFlow(emptyList())
        every { owns(any()) } answers { firstArg<String>().contains(':') && !firstArg<String>().startsWith("m:") && !firstArg<String>().startsWith("s:") }
    }
    // Built inside the test: made any earlier, its scope would miss the test's clock and run on a real thread.
    private val vm by lazy { WatchlistViewModel(store, playlists, plex, serverList) }

    private val heat = MediaItem(key = "m:uuid", title = "Heat", year = 1995, rating = null, posterUrl = null, category = null, movieUuid = "uuid")
    private val lost = MediaItem(key = "s:4", title = "Lost", year = 2004, rating = null, posterUrl = null, category = null, seriesId = 4)

    @Test
    fun `adding a title also adds it to the Plex watchlist, and taking it off takes it off Plex`() = runTest(main.dispatcher) {
        vm.toggle(heat)
        advanceUntilIdle()
        coVerify { store.toggle(match { it.key == "m:uuid" && it.isMovie }) }
        coVerify { plex.set(true, "Heat", 1995, true) }

        entries.value = listOf(WatchlistStore.Entry("s:4", "Lost", year = 2004, isMovie = false))
        vm.toggle(lost)
        advanceUntilIdle()
        coVerify { plex.set(false, "Lost", 2004, false) }
    }

    @Test
    fun `a title listed because Plex has it comes off Plex by its catalog id`() = runTest(main.dispatcher) {
        vm.setPlexResolved(mapOf("m:uuid" to "plex-cat-1"))
        vm.toggle(heat)
        advanceUntilIdle()
        coVerify(exactly = 0) { store.toggle(any()) }
        coVerify(exactly = 0) { store.remove(any(), any()) }
        coVerify { plex.set(false, "Heat", 1995, true, "plex-cat-1") }

        entries.value = listOf(WatchlistStore.Entry("m:uuid", "Heat", year = 1995))
        vm.toggle(heat)
        advanceUntilIdle()
        coVerify { store.remove("m:uuid", null) }
    }

    @Test
    fun `remove takes the title off here and off Plex`() = runTest(main.dispatcher) {
        entries.value = listOf(WatchlistStore.Entry("s:4", "Lost", year = 2004, isMovie = false))
        vm.remove("s:4")
        advanceUntilIdle()
        coVerify { store.remove("s:4", null) }
        coVerify { plex.set(false, "Lost", 2004, false) }

        vm.setPlexResolved(mapOf("m:gone" to "plex-cat-2"))
        vm.remove("m:gone")
        advanceUntilIdle()
        coVerify { plex.set(false, "", null, true, "plex-cat-2") }

        vm.remove("s:nothing")
        advanceUntilIdle()
        coVerify(exactly = 2) { plex.set(any(), any(), any(), any(), any()) }

        vm.refreshPlex()
        advanceUntilIdle()
        coVerify { plex.refresh() }
    }
}
