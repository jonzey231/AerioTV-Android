package com.aeriotv.android.core.media.requests

import android.app.Application
import android.content.Context
import android.content.pm.PackageManager
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.ListenableWorker
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.impl.WorkManagerImpl
import com.aeriotv.android.core.media.seerr.SeerrRepository
import com.aeriotv.android.core.media.seerr.SeerrSetup
import com.aeriotv.android.core.media.seerr.SeerrStore
import com.aeriotv.android.core.media.testing.MediaTesting
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.util.concurrent.Executors

/** When requests are looked at, what the person is told, and the background check's schedule. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [36])
class RequestWatcherTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val clock = MediaTesting.Clock()

    private val dune = RequestedTitle(1, true, "Dune")
    private val severance = RequestedTitle(2, false, "Severance")

    private var newly: List<RequestedTitle> = emptyList()
    private var waiting = false
    private var downloading = false
    @Volatile private var checks = 0
    private var failCheck = false
    private val board = MutableStateFlow(ReadyBoard(ready = listOf(dune)))
    private val repository = mockk<RequestRepository>(relaxed = true) {
        coEvery { check() } answers { checks++; if (failCheck) error("boom") else newly }
        coEvery { waiting() } answers { waiting }
        every { downloading() } answers { downloading }
        every { this@mockk.board } returns this@RequestWatcherTest.board
        every { checkedAtMs } returns 0L
    }
    private val setup = MutableStateFlow<SeerrSetup?>(SeerrSetup("https://seerr", "s"))
    private val requested = MutableStateFlow(0)
    private val seerrStore = mockk<SeerrStore> { every { this@mockk.setup } returns this@RequestWatcherTest.setup }
    private val seerr = mockk<SeerrRepository> {
        every { store } returns seerrStore
        every { this@mockk.requested } returns this@RequestWatcherTest.requested
    }
    private val notify = MutableStateFlow(true)
    private val store = mockk<RequestStore>(relaxed = true) {
        every { this@mockk.notify } returns this@RequestWatcherTest.notify
        coEvery { setNotify(any()) } answers { this@RequestWatcherTest.notify.value = firstArg() }
    }
    private val notifier = mockk<ReadyNotifier>(relaxed = true)
    private val owner = object : LifecycleOwner {
        val registry = LifecycleRegistry.createUnsafe(this)
        override val lifecycle: Lifecycle get() = registry
    }

    @Before fun setUp() {
        com.aeriotv.android.core.media.MediaScope.setPerProfile(false)
        WorkManagerImpl.setDelegate(null)
        val executor = Executors.newSingleThreadExecutor()
        WorkManager.initialize(context, Configuration.Builder().setExecutor(executor).setTaskExecutor(executor).build())
        WorkManager.getInstance(context).cancelAllWork().result.get()
        WorkManager.getInstance(context).pruneWork().result.get()
        shadowOf(context.packageManager).setSystemFeature(PackageManager.FEATURE_LEANBACK, false)
    }

    private fun TestScope.watcher() =
        RequestWatcher(context, repository, seerr, store, notifier, backgroundScope, clock) { owner.registry }

    private fun checkState(): WorkInfo.State? =
        WorkManager.getInstance(context).getWorkInfosForUniqueWork("request_check").get().lastOrNull()?.state

    @Test fun noRequestServerChecksNothing() = runTest {
        setup.value = null
        watcher().checkNow()
        assertEquals(0, checks)
        assertNull(checkState())
    }

    @Test fun arrivalsAreToldAndTheBackgroundCheckRunsWhileWaiting() = runTest {
        newly = listOf(dune)
        waiting = true
        watcher().checkNow()
        coVerify { notifier.notify(listOf(dune)) }
        coVerify { notifier.syncHome(listOf(dune)) }
        assertEquals(WorkInfo.State.ENQUEUED, checkState())
    }

    @Test fun nothingWaitingStopsTheBackgroundCheck() = runTest {
        val w = watcher()
        waiting = true
        w.checkNow()
        waiting = false
        w.checkNow()
        assertEquals(WorkInfo.State.CANCELLED, checkState())
    }

    @Test fun withNotificationsOffNothingIsToldAndTheHomeRowEmpties() = runTest {
        notify.value = false
        newly = listOf(dune)
        waiting = true
        watcher().checkNow()
        coVerify(exactly = 0) { notifier.notify(any()) }
        coVerify { notifier.syncHome(emptyList()) }
        assertTrue(checkState() == null || checkState() == WorkInfo.State.CANCELLED)
    }

    @Test fun aFailedCheckTellsOfNothing() = runTest {
        failCheck = true
        watcher().checkNow()
        coVerify { notifier.notify(emptyList()) }
    }

    @Test fun aTvInFrontShowsABannerForAWhile() = runTest {
        shadowOf(context.packageManager).setSystemFeature(PackageManager.FEATURE_LEANBACK, true)
        setup.value = null
        val w = watcher()
        w.start()
        owner.registry.currentState = Lifecycle.State.RESUMED
        runCurrent()
        setup.value = SeerrSetup("https://seerr", "s")
        newly = listOf(dune)
        w.checkNow()
        assertEquals("Dune is ready to watch", w.banner.value)
        newly = listOf(dune, severance)
        w.checkNow()
        assertEquals("2 requests are ready to watch", w.banner.value)
        advanceTimeBy(8_001); runCurrent()
        assertNull(w.banner.value)
    }

    @Test fun aPhoneShowsNoBanner() = runTest {
        val w = watcher()
        w.start()
        owner.registry.currentState = Lifecycle.State.RESUMED
        newly = listOf(dune)
        w.checkNow()
        assertNull(w.banner.value)
    }

    @Test fun inFrontItChecksAfterTheLaunchThenEveryFewMinutesWhileWaiting() = runTest {
        waiting = true
        val w = watcher()
        w.start()
        w.start()
        owner.registry.currentState = Lifecycle.State.RESUMED
        runCurrent()
        advanceTimeBy(11_999); runCurrent()
        assertEquals(0, checks)
        advanceTimeBy(2); runCurrent()
        assertEquals(1, checks)
        advanceTimeBy(3 * 60_000L); runCurrent()
        assertEquals(2, checks)
        downloading = true
        advanceTimeBy(3 * 60_000L); runCurrent()
        assertEquals(3, checks)
        advanceTimeBy(60_000L); runCurrent()
        assertEquals("a download is checked every minute", 4, checks)
        waiting = false
        advanceTimeBy(60_000L); runCurrent()
        advanceTimeBy(10 * 60_000L); runCurrent()
        assertEquals("nothing waiting: the loop ends", 4, checks)
    }

    @Test fun inTheBackgroundItDoesNotLoop() = runTest {
        waiting = true
        val w = watcher()
        w.start()
        advanceTimeBy(60 * 60_000L); runCurrent()
        assertEquals(0, checks)
    }

    @Test fun aNewRequestChecksAgainAtOnce() = runTest {
        val w = watcher()
        w.start()
        owner.registry.currentState = Lifecycle.State.RESUMED
        advanceTimeBy(12_001); runCurrent()
        assertEquals(1, checks)
        requested.value = 1
        runCurrent()
        assertEquals(2, checks)
    }

    @Test fun removingTheServerForgetsTheRequests() = runTest {
        val w = watcher()
        w.start()
        runCurrent()
        setup.value = null
        runCurrent()
        coVerify { repository.forget() }
        coVerify { notifier.syncHome(emptyList()) }
    }

    @Test fun aTabChecksOnlyWhenTheLastAnswerIsOld() = runTest {
        every { repository.checkedAtMs } returns clock() - 30_000
        val w = watcher()
        w.checkIfStale(); runCurrent()
        assertEquals(0, checks)
        clock.advance(30_000)
        w.checkIfStale(); runCurrent()
        assertEquals(1, checks)
    }

    @Test fun dismissingUpdatesTheHomeRow() = runTest {
        watcher().dismiss("movie:1")
        coVerify { repository.dismiss("movie:1") }
        coVerify { notifier.syncHome(listOf(dune)) }
    }

    @Test fun turningNotificationsOffChecksAgain() = runTest {
        val w = watcher()
        w.setNotify(false); runCurrent()
        coVerify { store.setNotify(false) }
        assertEquals(1, checks)
        coVerify { notifier.syncHome(emptyList()) }
    }

    /** The constructor the app uses: its own scope, the real clock and the process lifecycle. */
    @Test fun theAppsWatcherChecksAndForgetsOnItsOwnScope() = runBlocking {
        val w = RequestWatcher(context, repository, seerr, store, notifier)
        w.checkIfStale()
        withTimeout(5_000) { while (checks == 0) delay(10) }
        w.start()
        delay(300)
        setup.value = null
        withTimeout(5_000) {
            while (runCatching { coVerify { repository.forget() } }.isFailure) delay(20)
        }
        coVerify { notifier.syncHome(emptyList()) }
        assertNull(w.banner.value)
    }

    @Test fun theBackgroundJobRunsACheck() = runBlocking {
        val watcher = mockk<RequestWatcher>(relaxed = true)
        val params = mockk<WorkerParameters>(relaxed = true)
        val result = RequestCheckWorker(context, params, watcher).doWork()
        assertEquals(ListenableWorker.Result.success(), result)
        coVerify { watcher.checkNow() }
    }

    @Test fun theBackgroundJobSucceedsEvenWhenTheCheckFails() = runBlocking {
        val watcher = mockk<RequestWatcher> { coEvery { checkNow() } throws IllegalStateException("x") }
        assertEquals(ListenableWorker.Result.success(), RequestCheckWorker(context, mockk(relaxed = true), watcher).doWork())
    }
}
