package com.aeriotv.android.feature.mediaserver

import kotlinx.coroutines.flow.map
import com.aeriotv.android.core.media.server.ServerKind
import com.aeriotv.android.core.media.requests.OpenRequest
import com.aeriotv.android.core.media.requests.ReadyBoard
import com.aeriotv.android.core.media.requests.RequestRepository
import com.aeriotv.android.core.media.requests.RequestState
import com.aeriotv.android.core.media.requests.RequestStore
import com.aeriotv.android.core.media.requests.RequestWatcher
import com.aeriotv.android.core.media.requests.RequestedTitle
import com.aeriotv.android.core.media.seerr.SeerrConnect
import com.aeriotv.android.core.media.seerr.SeerrDownload
import com.aeriotv.android.core.media.seerr.SeerrList
import com.aeriotv.android.core.media.seerr.SeerrPage
import com.aeriotv.android.core.media.seerr.SeerrRepository
import com.aeriotv.android.core.media.seerr.SeerrSetup
import com.aeriotv.android.core.media.seerr.SeerrStatus
import com.aeriotv.android.core.media.seerr.SeerrStore
import com.aeriotv.android.core.media.seerr.SeerrTitle
import com.aeriotv.android.core.media.share.MediaServerShare
import com.aeriotv.android.testing.MainDispatcherRule
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

internal fun seerrTitle(
    id: Int,
    movie: Boolean = true,
    status: SeerrStatus = SeerrStatus.UNKNOWN,
    download: SeerrDownload? = null,
    title: String = "Title $id",
    year: Int? = 2020,
) = SeerrTitle(id, movie, title, year, "/p$id.jpg", null, status, download)

class SeerrSettingsViewModelTest {
    @get:Rule val main = MainDispatcherRule()

    private val setup = MutableStateFlow<SeerrSetup?>(null)
    private val store = mockk<SeerrStore> { every { setup } returns this@SeerrSettingsViewModelTest.setup }
    private val repository = mockk<SeerrRepository>(relaxed = true) { every { store } returns this@SeerrSettingsViewModelTest.store }
    private val requestStore = mockk<RequestStore> { every { notify } returns flowOf(false) }
    private val watcher = mockk<RequestWatcher>(relaxed = true)
    private val share = mockk<MediaServerShare>(relaxed = true)

    private val plexSetup = kotlinx.coroutines.flow.MutableStateFlow<com.aeriotv.android.core.media.PlexSetup?>(null)
    private val embySetup = kotlinx.coroutines.flow.MutableStateFlow<com.aeriotv.android.core.media.emby.EmbySetup?>(null)
    private val servers = mockk<com.aeriotv.android.core.media.MediaServerStore> {
        every { plex } returns plexSetup
        every { accounts } returns embySetup.map { listOfNotNull(it?.let { e -> ServerKind.EMBY to e }).toMap() }
    }

    private fun viewModel() = SeerrSettingsViewModel(repository, requestStore, watcher, share, servers)

    @Test
    fun `a good connect shares the server and clears the state`() = runTest(main.dispatcher) {
        val answer = CompletableDeferred<SeerrConnect>()
        coEvery { repository.connect("seerr.home", "10.0.0.5") } coAnswers { answer.await() }
        val vm = viewModel()
        vm.connect("seerr.home", "10.0.0.5")
        runCurrent()
        assertTrue(vm.ui.value.busy)
        // A second press while busy is ignored.
        vm.connect("other", "")
        answer.complete(SeerrConnect.Ok)
        advanceUntilIdle()
        assertEquals(SeerrSettingsState(), vm.ui.value)
        coVerify(exactly = 1) { repository.connect(any(), any()) }
        coVerify { share.seerrChanged() }
    }

    @Test
    fun `a failed connect shows the server's reason and shares nothing`() = runTest(main.dispatcher) {
        coEvery { repository.connect(any(), any()) } returns SeerrConnect.Failed("Sign in to Plex first.")
        val vm = viewModel()
        vm.connect("seerr.home")
        advanceUntilIdle()
        assertEquals(SeerrSettingsState(error = "Sign in to Plex first."), vm.ui.value)
        coVerify(exactly = 0) { share.seerrChanged() }
        coVerify { repository.connect("seerr.home", "") }
    }

    @Test
    fun `a request server that uses another server than Plex asks for that password next`() = runTest(main.dispatcher) {
        plexSetup.value = mockk()
        embySetup.value = mockk()
        coEvery { repository.connect(any(), any()) } returns SeerrConnect.Failed("Enter it.", needs = ServerKind.EMBY)
        val vm = viewModel()
        backgroundScope.launch { vm.passwordKind.collect {} }
        runCurrent()
        assertEquals(null, vm.passwordKind.value)
        vm.connect("seerr.home")
        advanceUntilIdle()
        assertEquals(ServerKind.EMBY, vm.passwordKind.value)
        assertEquals("Enter it.", vm.ui.value.error)
        vm.disconnect()
        advanceUntilIdle()
        assertEquals(null, vm.passwordKind.value)
    }

    @Test
    fun `disconnect tells the household first, then forgets the server`() = runTest(main.dispatcher) {
        coEvery { repository.connect(any(), any()) } returns SeerrConnect.Failed("x")
        val vm = viewModel()
        vm.connect("a")
        advanceUntilIdle()
        vm.disconnect()
        advanceUntilIdle()
        coVerify(ordering = io.mockk.Ordering.ORDERED) {
            share.seerrRemoved()
            repository.disconnect()
        }
        assertEquals(SeerrSettingsState(), vm.ui.value)
    }

    @Test
    fun `notify and setup read through, and notify goes to the watcher`() = runTest(main.dispatcher) {
        val vm = viewModel()
        backgroundScope.launch { vm.notify.collect {} }
        backgroundScope.launch { vm.setup.collect {} }
        setup.value = SeerrSetup("http://seerr", "s")
        runCurrent()
        assertFalse(vm.notify.value)
        assertEquals("http://seerr", vm.setup.value?.baseUrl)
        vm.setNotify(true)
        verify { watcher.setNotify(true) }
    }
}

class DiscoverViewModelTest {
    @get:Rule val main = MainDispatcherRule()

    private val available = MutableStateFlow<SeerrSetup?>(null)
    private val requested = MutableStateFlow(0)
    private val board = MutableStateFlow(ReadyBoard())
    private val open = MutableStateFlow<List<OpenRequest>>(emptyList())
    private val store = mockk<SeerrStore> { every { available } returns this@DiscoverViewModelTest.available }
    private val repository = mockk<SeerrRepository>(relaxed = true) {
        every { store } returns this@DiscoverViewModelTest.store
        every { requested } returns this@DiscoverViewModelTest.requested
        every { cached(any()) } returns null
    }
    private val requests = mockk<RequestRepository> {
        every { board } returns this@DiscoverViewModelTest.board
        every { open } returns this@DiscoverViewModelTest.open
    }
    private val watcher = mockk<RequestWatcher>(relaxed = true)

    private fun viewModel() = DiscoverViewModel(repository, requests, watcher)

    private fun page(vararg titles: SeerrTitle) = SeerrPage(titles.toList(), 1, 1)

    @Test
    fun `rows show the cached page first, then the fresh one, each kind kept to its own tab`() = runTest(main.dispatcher) {
        available.value = SeerrSetup("http://seerr", "s")
        every { repository.cached(SeerrList.TRENDING) } returns page(seerrTitle(1, title = "Cached"))
        val fresh = CompletableDeferred<Unit>()
        coEvery { repository.list(SeerrList.TRENDING) } coAnswers {
            fresh.await()
            page(seerrTitle(1), seerrTitle(1), seerrTitle(2, movie = false), seerrTitle(3, status = SeerrStatus.AVAILABLE))
        }
        coEvery { repository.list(SeerrList.POPULAR_MOVIES) } returns page(seerrTitle(4, status = SeerrStatus.PENDING))
        coEvery { repository.list(SeerrList.UPCOMING_MOVIES) } returns page()

        val vm = viewModel()
        vm.load(movies = true)
        runCurrent()
        assertEquals(listOf("Cached"), vm.rows.value[true]!!.single().items.map { it.title })
        verify { watcher.checkIfStale() }

        // A second load while the first runs starts nothing new.
        vm.load(movies = true)
        fresh.complete(Unit)
        advanceUntilIdle()
        coVerify(exactly = 1) { repository.list(SeerrList.TRENDING) }

        val rows = vm.rows.value[true]!!
        assertEquals(listOf("Trending Movies", "Popular Movies"), rows.map { it.title })
        assertEquals(listOf(1, 3), rows[0].items.map { it.tmdbId })
        assertEquals(mapOf(1 to "Request", 3 to SourceBadge.SERVER), rows[0].notes)
        assertEquals(mapOf(4 to "Requested"), rows[1].notes)
        assertNull(vm.rows.value[false])
    }

    @Test
    fun `no fresh rows keeps what was there`() = runTest(main.dispatcher) {
        available.value = SeerrSetup("http://seerr", "s")
        coEvery { repository.list(any()) } returns null
        val vm = viewModel()
        vm.load(movies = false)
        advanceUntilIdle()
        assertTrue(vm.rows.value.isEmpty())
    }

    @Test
    fun `losing the server empties rows and results, and a new request reloads the loaded tabs`() = runTest(main.dispatcher) {
        available.value = SeerrSetup("http://seerr", "s")
        coEvery { repository.list(any()) } returns page(seerrTitle(1, movie = false))
        coEvery { repository.search(any()) } returns page(seerrTitle(9, movie = false))
        val vm = viewModel()
        advanceUntilIdle()
        vm.load(movies = false)
        vm.search(movies = false, query = "the office")
        advanceUntilIdle()
        assertTrue(vm.rows.value[false]!!.isNotEmpty())
        assertEquals(listOf(9), vm.results.value[false]!!.map { it.tmdbId })

        requested.value = 1
        advanceUntilIdle()
        coVerify(exactly = 2) { repository.list(SeerrList.POPULAR_SHOWS) }

        available.value = null
        advanceUntilIdle()
        assertTrue(vm.rows.value.isEmpty())
        assertTrue(vm.results.value.isEmpty())
    }

    @Test
    fun `search waits for a pause in typing, and a newer search replaces the older`() = runTest(main.dispatcher) {
        coEvery { repository.search("star") } returns page(seerrTitle(1, title = "Old"))
        coEvery { repository.search("star wars") } returns page(seerrTitle(2, title = "New"))
        val vm = viewModel()
        vm.search(movies = true, query = " star ")
        advanceTimeBy(300)
        vm.search(movies = true, query = "star wars")
        advanceTimeBy(499)
        runCurrent()
        coVerify(exactly = 0) { repository.search(any()) }
        advanceUntilIdle()
        coVerify(exactly = 0) { repository.search("star") }
        assertEquals(listOf("New"), vm.results.value[true]!!.map { it.title })
    }

    @Test
    fun `search keeps only requestable titles of the tab's kind`() = runTest(main.dispatcher) {
        coEvery { repository.search("x y") } returns page(
            seerrTitle(1, status = SeerrStatus.UNKNOWN),
            seerrTitle(2, status = SeerrStatus.AVAILABLE),
            seerrTitle(3, status = SeerrStatus.BLOCKLISTED),
            seerrTitle(4, status = SeerrStatus.PENDING),
            seerrTitle(5, movie = false),
            seerrTitle(6, status = SeerrStatus.PROCESSING, download = SeerrDownload(10, 5)),
        )
        val vm = viewModel()
        vm.search(movies = true, query = "x y")
        advanceUntilIdle()
        assertEquals(listOf(1, 4, 6), vm.results.value[true]!!.map { it.tmdbId })
    }

    @Test
    fun `a short query clears that tab's results and cancels the wait`() = runTest(main.dispatcher) {
        coEvery { repository.search(any()) } returns page(seerrTitle(1))
        val vm = viewModel()
        vm.search(movies = true, query = "ab")
        advanceUntilIdle()
        assertEquals(1, vm.results.value[true]!!.size)
        vm.search(movies = true, query = "abc")
        vm.search(movies = true, query = " a ")
        advanceUntilIdle()
        assertNull(vm.results.value[true])
        coVerify(exactly = 1) { repository.search(any()) }
    }

    @Test
    fun `no search answer gives an empty list`() = runTest(main.dispatcher) {
        coEvery { repository.search(any()) } returns null
        val vm = viewModel()
        vm.search(movies = false, query = "nothing")
        advanceUntilIdle()
        assertEquals(emptyList<SeerrTitle>(), vm.results.value[false])
    }

    @Test
    fun `my requests appear only with a request server`() = runTest(main.dispatcher) {
        val ready = RequestedTitle(1, true, "Heat", 1995)
        board.value = ReadyBoard(ready = listOf(ready))
        open.value = listOf(OpenRequest(RequestedTitle(2, false, "Lost"), RequestState.SEARCHING))
        val vm = viewModel()
        backgroundScope.launch { vm.mine.collect {} }
        runCurrent()
        assertTrue(vm.mine.value.isEmpty())
        available.value = SeerrSetup("http://seerr", "s")
        runCurrent()
        assertEquals(listOf("Ready to Watch"), vm.mine.value[true]!!.map { it.title })
        assertEquals(mapOf(2 to "Searching"), vm.mine.value[false]!!.single().notes)
        vm.checkRequests()
        verify { watcher.checkIfStale() }
    }
}
