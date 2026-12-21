package com.aeriotv.android.feature.mediaserver

import android.app.Application
import androidx.lifecycle.SavedStateHandle
import com.aeriotv.android.core.media.MediaServerLibrary
import com.aeriotv.android.core.media.requests.OpenRequest
import com.aeriotv.android.core.media.requests.ReadyBoard
import com.aeriotv.android.core.media.requests.RequestRepository
import com.aeriotv.android.core.media.requests.RequestState
import com.aeriotv.android.core.media.requests.RequestWatcher
import com.aeriotv.android.core.media.requests.RequestedTitle
import com.aeriotv.android.core.media.seerr.SeerrDetail
import com.aeriotv.android.core.media.seerr.SeerrDownload
import com.aeriotv.android.core.media.seerr.SeerrRepository
import com.aeriotv.android.core.media.seerr.SeerrRequestResult
import com.aeriotv.android.core.media.seerr.SeerrSeason
import com.aeriotv.android.core.media.seerr.SeerrStatus
import com.aeriotv.android.core.media.state.TitleAction
import com.aeriotv.android.testing.MainDispatcherRule
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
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
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = Application::class)
class SeerrTitleViewModelTest {
    @get:Rule val main = MainDispatcherRule()

    private val board = MutableStateFlow(ReadyBoard())
    private val all = MutableStateFlow<List<OpenRequest>>(emptyList())
    private val repository = mockk<SeerrRepository>(relaxed = true)
    private val library = mockk<MediaServerLibrary>(relaxed = true) {
        coEvery { copiesOf(any(), any(), any(), any()) } returns MediaServerLibrary.Copies(null, emptyList())
    }
    private val requests = mockk<RequestRepository> {
        every { board } returns this@SeerrTitleViewModelTest.board
        every { all } returns this@SeerrTitleViewModelTest.all
    }
    private val watcher = mockk<RequestWatcher>(relaxed = true)

    private fun viewModel(movie: Boolean, id: String = "42") = SeerrTitleViewModel(
        repository, library, requests, watcher,
        SavedStateHandle(mapOf(SeerrRoutes.KIND to if (movie) SeerrRoutes.MOVIE else "tv", SeerrRoutes.ID to id)),
    )

    private val show = SeerrDetail(
        seerrTitle(42, movie = false, status = SeerrStatus.PARTIALLY_AVAILABLE, title = "Lost"),
        listOf(SeerrSeason(1, available = true, requested = false), SeerrSeason(2, false, true), SeerrSeason(3, false, false), SeerrSeason(4, false, false)),
    )
    private val movie = SeerrDetail(seerrTitle(42, status = SeerrStatus.UNKNOWN, title = "Heat"), emptyList())

    @Test
    fun `a title the server cannot read says so`() = runTest(main.dispatcher) {
        coEvery { repository.detail(42, true) } returns null
        val vm = viewModel(movie = true)
        advanceUntilIdle()
        assertFalse(vm.state.value.loading)
        assertNull(vm.state.value.detail)
        assertEquals("The server cannot be reached right now.", vm.state.value.message)
        // Nothing to send without the details.
        vm.request(null)
        advanceUntilIdle()
        coVerify(exactly = 0) { repository.request(any(), any()) }
    }

    @Test
    fun `a movie only the playlist has can still be requested and links to the playlist page`() = runTest(main.dispatcher) {
        coEvery { repository.detail(42, true) } returns movie
        coEvery { library.copiesOf("m", 42, "Heat", 2020) } returns MediaServerLibrary.Copies("uuid-1", emptyList())
        val vm = viewModel(movie = true)
        advanceUntilIdle()
        val s = vm.state.value
        assertEquals(TitleAction.Request, s.action)
        assertEquals("movie_detail/uuid-1", s.playlistRoute)
        assertNull(s.serverRoute)
        assertFalse(s.loading)
    }

    @Test
    fun `the server's own copy turns the page into Play with its route`() = runTest(main.dispatcher) {
        coEvery { repository.detail(42, false) } returns show
        coEvery { library.copiesOf("s", 42, "Lost", 2020) } returns MediaServerLibrary.Copies("77", listOf("srv/9"))
        val vm = viewModel(movie = false)
        advanceUntilIdle()
        val s = vm.state.value
        assertEquals(TitleAction.Play(canRequestMore = true), s.action)
        assertEquals("series_detail/77", s.playlistRoute)
        assertEquals("media/plex/item/srv%2F9", s.serverRoute)
    }

    @Test
    fun `asking for a show with no seasons picked asks for every season still open`() = runTest(main.dispatcher) {
        coEvery { repository.detail(42, false) } returns show
        coEvery { repository.request(any(), any()) } returns SeerrRequestResult.SENT
        val vm = viewModel(movie = false)
        advanceUntilIdle()
        vm.request(null)
        advanceUntilIdle()
        coVerify { repository.request(show.title, listOf(3, 4)) }
        assertEquals("Request sent.", vm.state.value.message)
        assertFalse(vm.state.value.sending)
        // The page is read again after the request.
        coVerify(exactly = 2) { repository.detail(42, false) }
    }

    @Test
    fun `picked seasons are sent as picked, an empty pick as none`() = runTest(main.dispatcher) {
        coEvery { repository.detail(42, false) } returns show
        coEvery { repository.request(any(), any()) } returns SeerrRequestResult.ALREADY_REQUESTED
        val vm = viewModel(movie = false)
        advanceUntilIdle()
        vm.request(listOf(4))
        advanceUntilIdle()
        coVerify { repository.request(show.title, listOf(4)) }
        assertEquals("This has already been requested.", vm.state.value.message)
        vm.request(emptyList())
        advanceUntilIdle()
        coVerify { repository.request(show.title, null) }
    }

    @Test
    fun `a movie is requested without seasons, and each refusal reads plainly`() = runTest(main.dispatcher) {
        coEvery { repository.detail(42, true) } returns movie
        val vm = viewModel(movie = true)
        advanceUntilIdle()
        val expected = mapOf(
            SeerrRequestResult.NOT_ALLOWED to "This account is not allowed to make that request.",
            SeerrRequestResult.SIGNED_OUT to "The request could not be sent. Try again.",
            SeerrRequestResult.FAILED to "The request could not be sent. Try again.",
        )
        for ((result, text) in expected) {
            coEvery { repository.request(any(), any()) } returns result
            vm.request(listOf(1, 2))
            advanceUntilIdle()
            assertEquals(text, vm.state.value.message)
        }
        coVerify(exactly = 3) { repository.request(movie.title, null) }
    }

    @Test
    fun `a second press while sending is ignored`() = runTest(main.dispatcher) {
        coEvery { repository.detail(42, true) } returns movie
        val gate = CompletableDeferred<SeerrRequestResult>()
        coEvery { repository.request(any(), any()) } coAnswers { gate.await() }
        val vm = viewModel(movie = true)
        advanceUntilIdle()
        vm.request(null)
        assertTrue(vm.state.value.sending)
        assertNull(vm.state.value.message)
        vm.request(null)
        gate.complete(SeerrRequestResult.SENT)
        advanceUntilIdle()
        coVerify(exactly = 1) { repository.request(any(), any()) }
    }

    @Test
    fun `a download in progress shows as Downloading`() = runTest(main.dispatcher) {
        coEvery { repository.detail(42, true) } returns
            SeerrDetail(seerrTitle(42, status = SeerrStatus.PROCESSING, download = SeerrDownload(100, 25)), emptyList())
        val vm = viewModel(movie = true)
        advanceUntilIdle()
        assertEquals(TitleAction.Downloading(75), vm.state.value.action)
    }

    @Test
    fun `arrived and clearable follow the ready board and the request list`() = runTest(main.dispatcher) {
        coEvery { repository.detail(any(), any()) } returns movie
        val vm = viewModel(movie = true)
        backgroundScope.launch { vm.arrived.collect {} }
        backgroundScope.launch { vm.clearable.collect {} }
        runCurrent()
        assertFalse(vm.arrived.value)
        assertFalse(vm.clearable.value)

        board.value = ReadyBoard(ready = listOf(RequestedTitle(42, false, "Other kind"), RequestedTitle(42, true, "Heat")))
        all.value = listOf(OpenRequest(RequestedTitle(42, true, "Heat"), RequestState.DECLINED))
        runCurrent()
        assertTrue(vm.arrived.value)
        assertTrue(vm.clearable.value)

        all.value = listOf(OpenRequest(RequestedTitle(42, true, "Heat"), RequestState.DOWNLOADING))
        runCurrent()
        assertFalse(vm.clearable.value)

        vm.dismissArrival()
        advanceUntilIdle()
        coVerify { watcher.dismiss("movie:42") }
    }

    @Test
    fun `a bad id reads as zero`() = runTest(main.dispatcher) {
        viewModel(movie = false, id = "abc")
        advanceUntilIdle()
        coVerify { repository.detail(0, false) }
    }
}
