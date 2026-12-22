package com.aeriotv.android.core.media

import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import com.aeriotv.android.core.data.db.dao.MediaServerDao
import com.aeriotv.android.core.data.db.entity.MediaServerItemEntity
import com.aeriotv.android.core.data.db.entity.WatchProgressEntity
import com.aeriotv.android.core.media.state.PendingReports
import com.aeriotv.android.core.media.testing.FakeSession
import com.aeriotv.android.core.media.testing.FakeSession.Timeline
import com.aeriotv.android.core.media.testing.MediaTesting
import com.aeriotv.android.core.media.testing.MediaTesting.foreground
import com.aeriotv.android.core.media.testing.MediaTesting.activateProfile
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class MediaServerWatchTest {
    private val clock = MediaTesting.Clock()
    private val setup = MutableStateFlow<PlexSetup?>(PlexSetup("acct", "n", false, MediaTesting.server(), null))
    private var pending = emptyList<PendingReports.Report>()
    /** Held for another profile's own account, by its key suffix. */
    private val heldFor = HashMap<String, List<PendingReports.Report>>()
    private var reportsPlaylist = true
    private var session: FakeSession? = FakeSession()
    private var sessionCalls = 0

    private val store = mockk<MediaServerStore> {
        every { plex } returns setup
        coEvery { pendingReports(any()) } answers { if (firstArg<String>().isEmpty()) pending else heldFor[firstArg()].orEmpty() }
        coEvery { updatePending(any(), any()) } answers {
            val change = firstArg<(List<PendingReports.Report>) -> List<PendingReports.Report>>()
            val suffix = secondArg<String>()
            if (suffix.isEmpty()) pending = change(pending) else heldFor[suffix] = change(heldFor[suffix].orEmpty())
        }
        coEvery { serverIdOf(any(), any()) } returns "srv1"
        coEvery { reportsPlaylistWatch() } answers { reportsPlaylist }
    }
    private val repository = mockk<MediaServerRepository> {
        every { store } returns this@MediaServerWatchTest.store
        MediaTesting.stubSessions(this, this@MediaServerWatchTest.store.plex, onCall = { sessionCalls++ }) { session }
    }
    private var connected = true
    private val links = HashMap<Pair<String, String>, String>()
    private val library = mockk<MediaServerLibrary> {
        every { connected } answers { this@MediaServerWatchTest.connected }
        every { serverCount } returns 1
        every { playlistKey } returns MutableStateFlow("pl")
        coEvery { playlistItemKey(any(), any()) } answers {
            links.entries.firstOrNull { it.key.first == firstArg<String>() && it.value == secondArg<String>() }?.key?.second
        }
        coEvery { ratingKeyFor(any(), any()) } answers { links[firstArg<String>() to secondArg<String>()] }
        coEvery { resolveCopy(any(), any(), any()) } answers { links[firstArg<String>() to secondArg<String>()] }
        coEvery { ratingKeysFor(any(), any()) } answers { listOfNotNull(links[firstArg<String>() to secondArg<String>()]) }
        coEvery { resolveCopies(any(), any(), any()) } answers { listOfNotNull(links[firstArg<String>() to secondArg<String>()]) }
    }
    private val rows = HashMap<String, MediaServerItemEntity>()
    private val dao = mockk<MediaServerDao> {
        coEvery { item(any()) } answers { rows[firstArg()] }
    }
    private val owner = object : LifecycleOwner {
        val registry = LifecycleRegistry.createUnsafe(this)
        override val lifecycle: Lifecycle get() = registry
    }

    @Before fun setUp() {
        MediaTesting.resetGlobals()
        MediaScope.setPerProfile(false)
    }

    @After fun tearDown() = MediaTesting.resetGlobals()

    private fun TestScope.watch() =
        MediaServerWatch(repository, library, dao, foreground(), clock) { owner.registry }

    private fun row(key: String, durationMs: Long = 6_000_000, offsetMs: Long = 0, seenSec: Long = 0) =
        MediaServerItemEntity(key, "m", "T", null, null, null, durationMs, offsetMs, 0, seenSec).also { rows[key] = it }

    // Server titles

    @Test fun aServerTitleReportsPlayingEveryTenSeconds() = runTest {
        val w = watch()
        val id = w.opening("42", 0, 6_000_000)
        assertEquals("plex://42", id)
        w.progress(id, 1_000, 6_000_000, null, 0, 0); advanceUntilIdle()
        clock.advance(9_999)
        w.progress(id, 2_000, 6_000_000, null, 0, 0); advanceUntilIdle()
        clock.advance(1)
        w.progress(id, 3_000, 6_000_000, null, 0, 0); advanceUntilIdle()
        assertEquals(listOf(Timeline("42", "playing", 1_000, 6_000_000), Timeline("42", "playing", 3_000, 6_000_000)), session!!.timelines)
    }

    @Test fun passingNinetyPercentMarksItWatchedOnce() = runTest {
        val w = watch()
        val id = w.opening("42", 0, 1_000)
        w.progress(id, 950, 1_000, null, 0, 0); advanceUntilIdle()
        clock.advance(20_000)
        w.progress(id, 990, 1_000, null, 0, 0); advanceUntilIdle()
        assertEquals(listOf("42" to true), session!!.marks)
        assertTrue("a watched title is not sent a resume point", session!!.timelines.isEmpty())
    }

    @Test fun stoppingSendsThePositionAndForgetsTheTitle() = runTest {
        val w = watch()
        val id = w.opening("42", 0, 6_000_000)
        w.stopped(id, 0, 6_000_000)
        w.stopped(id, 60_000, 6_000_000); advanceUntilIdle()
        assertEquals(listOf(Timeline("42", "stopped", 60_000, 6_000_000)), session!!.timelines)
        w.stopped(id, 70_000, 6_000_000); advanceUntilIdle()
        assertEquals("a second stop has no title to report", 1, session!!.timelines.size)
    }

    /** The player saves its position once more as it closes, just before it says it stopped. */
    @Test fun thePositionSavedOnClosingDoesNotStartItAgain() = runTest {
        val w = watch()
        val id = w.opening("42", 0, 6_000_000)
        w.progress(id, 5_000, 6_000_000, null, 0, 0); advanceUntilIdle()
        clock.advance(30_000)
        w.progress(id, 60_000, 6_000_000, null, 0, 0)
        w.stopped(id, 60_000, 6_000_000); advanceUntilIdle()
        assertEquals(listOf("playing", "stopped"), session!!.timelines.map { it.state })
        assertEquals("the server ends on the last position", 60_000L, session!!.timelines.last().positionMs)

        w.opening("42", 60_000, 6_000_000)
        clock.advance(30_000)
        w.progress(id, 90_000, 6_000_000, null, 0, 0); advanceUntilIdle()
        assertEquals("watching it again reports again", "playing", session!!.timelines.last().state)
    }

    @Test fun thePositionSavedOnClosingDoesNotStartAPlaylistTitleAgain() = runTest {
        val w = watch()
        links["m" to "uuid-1"] = "42"
        row("42", durationMs = 6_000_000)
        w.progress("uuid-1", 60_000, 6_000_000, null, 0, 0)
        w.stopped("uuid-1", 60_000, 6_000_000); advanceUntilIdle()
        assertTrue("closed before the server's copy was found", session!!.timelines.isEmpty())
        w.progress("uuid-1", 70_000, 6_000_000, null, 0, 0); advanceUntilIdle()
        assertEquals(listOf("playing"), session!!.timelines.map { it.state })
    }

    @Test fun finishingAsThePlayerClosesStillMarksItWatched() = runTest {
        val w = watch()
        val id = w.opening("42", 0, 1_000)
        w.progress(id, 950, 1_000, null, 0, 0)
        w.stopped(id, 950, 1_000); advanceUntilIdle()
        assertEquals(listOf("42" to true), session!!.marks)
        assertTrue(session!!.timelines.isEmpty())
    }

    @Test fun stoppingAWatchedTitleSendsNoPosition() = runTest {
        val w = watch()
        val id = w.opening("42", 0, 1_000)
        w.stopped(id, 950, 1_000); advanceUntilIdle()
        assertTrue(session!!.timelines.isEmpty())
    }

    @Test fun noPositionIsNotAReport() = runTest {
        val w = watch()
        val id = w.opening("42", 0, 1_000)
        w.progress(id, 0, 1_000, null, 0, 0)
        w.progress(id, 10, 0, null, 0, 0); advanceUntilIdle()
        assertEquals(0, sessionCalls)
    }

    @Test fun resumeOfAServerTitleIsWhereTheServerSaid() = runTest {
        val w = watch()
        val id = w.opening("42", 120_000, 6_000_000)
        val resumed = w.resume(id, null)!!
        assertEquals(120_000, resumed.positionMs)
        assertEquals(6_000_000, resumed.durationMs)
        w.opening("43", 0, 6_000_000)
        assertNull("from the start", w.resume("plex://43", null))
        w.progress(id, 300_000, 6_000_000, null, 0, 0)
        assertEquals("the latest position this playback reached", 300_000, w.resume(id, null)!!.positionMs)
    }

    // Held reports

    @Test fun aReportTheServerMissedIsHeldAndSentWhenItIsBack() = runTest {
        val w = watch()
        val id = w.opening("42", 0, 6_000_000)
        session = null
        w.stopped(id, 60_000, 6_000_000); advanceUntilIdle()
        assertEquals(1, pending.size)
        assertEquals("42", pending.single().ratingKey)

        session = FakeSession().apply { items["42"] = FakeSession.movie("42", "T", seenSec = 0) }
        clock.advance(1_000)
        w.opening("7", 0, 6_000_000)
        w.stopped("plex://7", 5_000, 6_000_000); advanceUntilIdle()
        assertTrue(pending.isEmpty())
        assertEquals(listOf(Timeline("7", "stopped", 5_000, 6_000_000), Timeline("42", "stopped", 60_000, 6_000_000)), session!!.timelines)
    }

    @Test fun aRefusedReportIsHeldToo() = runTest {
        val w = watch()
        session!!.accepts = false
        val id = w.opening("42", 0, 1_000)
        w.progress(id, 950, 1_000, null, 0, 0); advanceUntilIdle()
        assertEquals(true, pending.single().watched)
    }

    @Test fun aHeldReportTheServerHasSeenSinceIsDropped() = runTest {
        val w = watch()
        pending = listOf(PendingReports.Report("srv1", "42", 60_000, 6_000_000, null, clock() - 5_000))
        session!!.items["42"] = FakeSession.movie("42", "T", seenSec = clock() / 1000)
        w.opening("7", 0, 6_000_000)
        w.stopped("plex://7", 5_000, 6_000_000); advanceUntilIdle()
        assertTrue(pending.isEmpty())
        assertEquals(listOf("7"), session!!.timelines.map { it.ratingKey })
    }

    @Test fun heldReportsForAnotherServerOrTooOldAreDropped() = runTest {
        val w = watch()
        pending = listOf(
            PendingReports.Report("other", "1", 1, 2, null, clock()),
            PendingReports.Report("srv1", "2", 1, 2, null, clock() - 31L * 24 * 3600 * 1000),
        )
        w.opening("7", 0, 6_000_000)
        w.stopped("plex://7", 5_000, 6_000_000); advanceUntilIdle()
        assertTrue(pending.isEmpty())
        assertEquals(listOf("7"), session!!.timelines.map { it.ratingKey })
    }

    @Test fun aHeldReportWhoseTitleCannotBeReadIsKept() = runTest {
        val w = watch()
        val held = PendingReports.Report("srv1", "42", 60_000, 6_000_000, null, clock())
        pending = listOf(held)
        session!!.itemsReadable = false
        w.opening("7", 0, 6_000_000)
        w.stopped("plex://7", 5_000, 6_000_000); advanceUntilIdle()
        assertEquals(listOf(held), pending)
    }

    @Test fun aNewerReportReplacesTheHeldOneForTheSameTitle() = runTest {
        val w = watch()
        pending = listOf(PendingReports.Report("srv1", "42", 1, 6_000_000, null, clock() - 1))
        session!!.items["42"] = FakeSession.movie("42", "T")
        val id = w.opening("42", 0, 6_000_000)
        w.stopped(id, 90_000, 6_000_000); advanceUntilIdle()
        assertTrue(pending.isEmpty())
        assertEquals(listOf(Timeline("42", "stopped", 90_000, 6_000_000)), session!!.timelines)
    }

    @Test fun heldReportsGoWhenTheAppComesBack() = runTest {
        val w = watch()
        pending = listOf(PendingReports.Report("srv1", "42", 60_000, 6_000_000, false, clock()))
        session!!.items["42"] = FakeSession.movie("42", "T")
        w.start()
        w.start()
        owner.registry.currentState = Lifecycle.State.STARTED
        runCurrent()
        advanceTimeBy(7_999); runCurrent()
        assertTrue("out of the way of the launch work", session!!.marks.isEmpty())
        advanceTimeBy(1); runCurrent(); advanceUntilIdle()
        assertEquals(listOf("42" to false), session!!.marks)
        assertTrue(pending.isEmpty())
    }

    @Test fun nothingIsSentWithoutAServer() = runTest {
        val w = watch()
        setup.value = PlexSetup("acct", "n", false, null, null)
        val id = w.opening("42", 0, 6_000_000)
        w.stopped(id, 60_000, 6_000_000); advanceUntilIdle()
        assertTrue(pending.isEmpty())
        assertEquals(0, sessionCalls)
    }

    // Playlist titles

    @Test fun aPlaylistMovieTheServerHasIsReportedWhenTheLengthsAgree() = runTest {
        val w = watch()
        links["m" to "uuid-1"] = "42"
        row("42", durationMs = 6_000_000)
        w.progress("uuid-1", 60_000, 6_050_000, null, 0, 0); advanceUntilIdle()
        assertEquals(listOf(Timeline("42", "playing", 60_000, 6_050_000)), session!!.timelines)
    }

    @Test fun aPlaylistCopyOfAnotherLengthIsNotGivenAPosition() = runTest {
        val w = watch()
        links["m" to "uuid-1"] = "42"
        row("42", durationMs = 6_000_000)
        w.progress("uuid-1", 60_000, 3_000_000, null, 0, 0); advanceUntilIdle()
        w.stopped("uuid-1", 70_000, 3_000_000); advanceUntilIdle()
        assertTrue(session!!.timelines.isEmpty())
        w.progress("uuid-1", 2_900_000, 3_000_000, null, 0, 0); advanceUntilIdle()
        assertEquals("watched still counts", listOf("42" to true), session!!.marks)
    }

    @Test fun aPlaylistTitleTheServerLacksIsLookedUpOnce() = runTest {
        val w = watch()
        w.progress("uuid-x", 60_000, 6_000_000, null, 0, 0); advanceUntilIdle()
        clock.advance(20_000)
        w.progress("uuid-x", 70_000, 6_000_000, null, 0, 0); advanceUntilIdle()
        coVerify(exactly = 1) { library.ratingKeysFor("m", "uuid-x") }
        assertNull("opening it again looks again", w.resume("uuid-x", null))
        w.progress("uuid-x", 80_000, 6_000_000, null, 0, 0); advanceUntilIdle()
        coVerify(exactly = 3) { library.ratingKeysFor("m", "uuid-x") }
    }

    @Test fun playlistReportingOffSendsNothing() = runTest {
        val w = watch()
        reportsPlaylist = false
        links["m" to "uuid-1"] = "42"
        row("42")
        w.progress("uuid-1", 60_000, 6_000_000, null, 0, 0); advanceUntilIdle()
        assertTrue(session!!.timelines.isEmpty())
    }

    @Test fun notConnectedSendsNothingForPlaylistTitles() = runTest {
        val w = watch()
        connected = false
        links["m" to "uuid-1"] = "42"
        w.progress("uuid-1", 60_000, 6_000_000, null, 0, 0); advanceUntilIdle()
        assertEquals(0, sessionCalls)
        val local = WatchProgressEntity("uuid-1", "", null, 5, 10, 1)
        assertSame(local, w.resume("uuid-1", local))
    }

    @Test fun anotherProfileOnASharedAccountIsNotReported() = runTest {
        val w = watch()
        activateProfile("kid")
        val id = w.opening("42", 100, 6_000_000)
        w.progress(id, 60_000, 6_000_000, null, 0, 0)
        w.stopped(id, 60_000, 6_000_000); advanceUntilIdle()
        assertEquals(0, sessionCalls)
    }

    @Test fun anEpisodeIsFoundInItsShowOnTheServer() = runTest {
        val w = watch()
        links["s" to "77"] = "500"
        session!!.episodes["500"] = listOf(FakeSession.episode("501", "500", 1, 1), FakeSession.episode("502", "500", 1, 2))
        w.progress("ep-2", 60_000, 2_400_000, "77", 1, 2); advanceUntilIdle()
        assertEquals(listOf(Timeline("502", "playing", 60_000, 2_400_000)), session!!.timelines)
        w.progress("ep-9", 60_000, 2_400_000, "77", 1, 9); advanceUntilIdle()
        assertEquals(1, session!!.timelines.size)
    }

    @Test fun resumeTakesTheServersNewerPosition() = runTest {
        val w = watch()
        links["m" to "uuid-1"] = "42"
        row("42", offsetMs = 500_000, seenSec = 2_000)
        val older = WatchProgressEntity("uuid-1", "t", null, 100_000, 6_000_000, updatedAt = 1_000_000)
        assertEquals(500_000, w.resume("uuid-1", older)!!.positionMs)
        val newer = older.copy(updatedAt = 3_000_000)
        assertSame(newer, w.resume("uuid-1", newer))
        assertEquals("nothing here: the server's", 500_000, w.resume("uuid-1", null)!!.positionMs)
    }

    @Test fun showOpenedReadsEpisodesForMarksAndResume() = runTest {
        val w = watch()
        links["s" to "77"] = "500"
        session!!.episodes["500"] = listOf(
            FakeSession.episode("501", "500", 1, 1, offsetMs = 0, viewCount = 1, seenSec = 50),
            FakeSession.episode("502", "500", 1, 2, offsetMs = 600_000, seenSec = 5_000),
        )
        w.showOpened("77", listOf(MediaServerWatch.EpisodeRef("ep-1", 1, 1), MediaServerWatch.EpisodeRef("ep-2", 1, 2), MediaServerWatch.EpisodeRef("ep-3", 1, 3)), "1")
        advanceUntilIdle()
        assertEquals(setOf("ep-1", "ep-2"), w.marks.value.keys)
        assertTrue(w.marks.value.getValue("ep-1").watched)
        assertEquals(600_000, w.resume("ep-2", null)!!.positionMs)
        val otherCut = WatchProgressEntity("ep-2", "t", null, 1, 1_000_000, 1)
        assertSame("another cut keeps its own place", otherCut, w.resume("ep-2", otherCut))
        // The position read is used for the report too, with no second episode read.
        w.progress("ep-2", 700_000, 2_400_000, "77", 1, 2); advanceUntilIdle()
        assertEquals("502", session!!.timelines.single().ratingKey)
    }

    // The playlist's copy of a server title being played

    @Test fun aServerEpisodeNamesThePlaylistsCopyAndWhatFollowsIt() = runTest {
        val w = watch()
        links["s" to "77"] = "500"
        w.showOpened("77", season(3, 1, 2)); advanceUntilIdle()
        val id = w.opening("502", 0, 2_400_000, MediaServerWatch.EpisodeOf("500", 1, 2))
        val copy = w.playlistCopy(id)!!
        assertEquals(listOf("ep-2", "77", 1, 2), listOf(copy.videoId, copy.seriesId, copy.season, copy.episode))
        assertEquals(listOf("ep-3"), copy.later.map { it.videoId })
    }

    @Test fun aShowNotOpenedYetIsStillNamed() = runTest {
        val w = watch()
        links["s" to "77"] = "500"
        val copy = w.playlistCopy(w.opening("502", 0, 2_400_000, MediaServerWatch.EpisodeOf("500", 1, 2)))!!
        assertNull(copy.videoId)
        assertEquals("77", copy.seriesId)
    }

    @Test fun aServerMovieNamesThePlaylistsCopyUnlessTheTwoAreKeptApart() = runTest {
        val w = watch()
        links["m" to "uuid-1"] = "42"
        assertEquals("uuid-1", w.playlistCopy(w.opening("42", 0, 6_000_000))!!.videoId)
        assertNull("only on the server", w.playlistCopy(w.opening("43", 0, 6_000_000)))
        assertNull("a playlist title is its own", w.playlistCopy("uuid-1"))
        reportsPlaylist = false
        assertNull(w.playlistCopy("plex://42"))
    }

    @Test fun movieOpenedReadsTheServerElseTheLastSync() = runTest {
        val w = watch()
        links["m" to "uuid-1"] = "42"
        session!!.items["42"] = FakeSession.movie("42", "T", offsetMs = 1_000, seenSec = 9)
        w.movieOpened("uuid-1", "5"); advanceUntilIdle()
        assertEquals(1_000, w.marks.value.getValue("uuid-1").positionMs)
        session = null
        links["m" to "uuid-2"] = "43"
        row("43", offsetMs = 2_000)
        w.movieOpened("uuid-2"); advanceUntilIdle()
        assertEquals(2_000, w.marks.value.getValue("uuid-2").positionMs)
        w.movieOpened("uuid-3"); advanceUntilIdle()
        assertEquals(2, w.marks.value.size)
    }

    @Test fun markingAnEpisodeTellsTheServerAndDropsItsMark() = runTest {
        val w = watch()
        links["s" to "77"] = "500"
        session!!.episodes["500"] = listOf(FakeSession.episode("501", "500", 1, 1, offsetMs = 10, seenSec = 5))
        w.showOpened("77", listOf(MediaServerWatch.EpisodeRef("ep-1", 1, 1))); advanceUntilIdle()
        w.episodeMarked("ep-1", "77", 1, 1, watched = true); advanceUntilIdle()
        assertEquals(listOf("501" to true), session!!.marks)
        assertTrue(w.marks.value.isEmpty())
        w.episodeMarked("ep-1", null, 1, 1, watched = false); advanceUntilIdle()
        assertEquals(1, session!!.marks.size)
    }

    private fun season(vararg e: Int) = e.map { MediaServerWatch.EpisodeRef("ep-$it", 1, it) }

    @Test fun markingASeasonReadsTheShowOnceAndSendsOnlyWhatDiffers() = runTest {
        val w = watch()
        links["s" to "77"] = "500"
        session!!.episodes["500"] = listOf(
            FakeSession.episode("501", "500", 1, 1, viewCount = 1, seenSec = 5),
            FakeSession.episode("502", "500", 1, 2, offsetMs = 10, seenSec = 6),
            FakeSession.episode("503", "500", 1, 3),
            FakeSession.episode("504", "500", 1, 4),
            FakeSession.episode("601", "500", 2, 1),
        )
        w.showOpened("77", season(1, 2, 3)); advanceUntilIdle()
        session!!.calls.clear()
        w.seasonMarked("77", season(1, 2, 3), watched = true); advanceUntilIdle()
        assertEquals("episode 4 is not in the playlist and season 2 was not marked",
            listOf("502" to true, "503" to true), session!!.marks)
        assertEquals(mapOf("episodes" to 1, "markWatched" to 2), session!!.calls.toMap())
        assertEquals("the server's own watched mark stands", setOf("ep-1"), w.marks.value.keys)
    }

    @Test fun unmarkingASeasonClearsWatchedAndPartWay() = runTest {
        val w = watch()
        links["s" to "77"] = "500"
        session!!.episodes["500"] = listOf(
            FakeSession.episode("501", "500", 1, 1, viewCount = 1, seenSec = 5),
            FakeSession.episode("502", "500", 1, 2, offsetMs = 10, seenSec = 6),
            FakeSession.episode("503", "500", 1, 3),
        )
        w.showOpened("77", season(1, 2, 3)); advanceUntilIdle()
        w.seasonMarked("77", season(1, 2, 3), watched = false); advanceUntilIdle()
        assertEquals(listOf("501" to false, "502" to false), session!!.marks)
        assertTrue(w.marks.value.isEmpty())
    }

    @Test fun aSeasonMarkedWhileTheServerIsAwayIsHeldWithoutTryingEachEpisode() = runTest {
        val w = watch()
        links["s" to "77"] = "500"
        val all = (1..60).toList().toIntArray()
        session!!.episodes["500"] = all.map { FakeSession.episode("${500 + it}", "500", 1, it) }
        w.showOpened("77", season(*all)); advanceUntilIdle()
        session!!.episodes.clear()
        session!!.accepts = false
        session!!.calls.clear()
        w.seasonMarked("77", season(*all), watched = true); advanceUntilIdle()
        assertEquals(2, session!!.calls["markWatched"])
        assertEquals((1..60).map { "${500 + it}" }.toSet(), pending.map { it.ratingKey }.toSet())
        assertTrue(pending.all { it.watched == true })
    }

    @Test fun anEpisodeMarkedRightAfterItsSeasonKeepsTheLastChoice() = runTest {
        val w = watch()
        links["s" to "77"] = "500"
        session!!.episodes["500"] = listOf(FakeSession.episode("501", "500", 1, 1), FakeSession.episode("502", "500", 1, 2))
        w.seasonMarked("77", season(1, 2), watched = true)
        w.episodeMarked("ep-2", "77", 1, 2, watched = false); advanceUntilIdle()
        assertEquals(listOf("501" to true, "502" to true, "502" to false), session!!.marks)
    }

    @Test fun aSeasonIsNotSentWhenPlaylistReportingIsOffOrNothingIsConnected() = runTest {
        val w = watch()
        links["s" to "77"] = "500"
        session!!.episodes["500"] = listOf(FakeSession.episode("501", "500", 1, 1))
        reportsPlaylist = false
        w.seasonMarked("77", season(1), watched = true); advanceUntilIdle()
        reportsPlaylist = true
        connected = false
        w.seasonMarked("77", season(1), watched = true); advanceUntilIdle()
        assertEquals(0, session!!.totalCalls)
    }

    @Test fun anotherProfileStartsWithNothingReadForTheLastOne() = runTest {
        val w = watch()
        w.start(); runCurrent()
        links["m" to "uuid-1"] = "42"
        session!!.items["42"] = FakeSession.movie("42", "T", offsetMs = 1_000, seenSec = 9)
        w.movieOpened("uuid-1"); advanceUntilIdle()
        assertEquals(1, w.marks.value.size)
        MediaScope.setPerProfile(true)
        activateProfile("p2")
        runCurrent()
        assertTrue(w.marks.value.isEmpty())
    }

    /** With shared accounts the server's marks are the default profile's: another profile does not see them. */
    @Test fun anotherProfileOnTheSameAccountDoesNotSeeTheMarks() = runTest {
        val w = watch()
        w.start(); runCurrent()
        links["m" to "uuid-1"] = "42"
        session!!.items["42"] = FakeSession.movie("42", "T", offsetMs = 1_000, seenSec = 9)
        w.movieOpened("uuid-1"); advanceUntilIdle()
        assertEquals(1, w.marks.value.size)
        activateProfile("p2")
        runCurrent()
        assertTrue(w.marks.value.isEmpty())
    }

    @Test fun anAnswerForTheLastProfileIsNotKeptForTheNextOne() = runTest {
        MediaScope.setPerProfile(true)
        val w = watch()
        w.start(); runCurrent()
        links["m" to "uuid-1"] = "42"
        links["s" to "77"] = "500"
        session!!.items["42"] = FakeSession.movie("42", "T", offsetMs = 1_000, seenSec = 9)
        session!!.episodes["500"] = listOf(FakeSession.episode("501", "500", 1, 1, offsetMs = 600_000, seenSec = 9))
        val answer = CompletableDeferred<Unit>()
        session!!.before = { answer.await() }
        w.movieOpened("uuid-1")
        w.showOpened("77", listOf(MediaServerWatch.EpisodeRef("ep-1", 1, 1))); runCurrent()
        activateProfile("p2"); runCurrent()
        answer.complete(Unit); advanceUntilIdle()
        assertTrue(w.marks.value.isEmpty())
        assertNull("nor is its place resumed at", w.resume("ep-1", null))
    }

    /** A switch closes the player, but its last position and its stop come after the switch. */
    @Test fun aPlayerClosedByTheSwitchStillStopsForItsOwnProfile() = runTest {
        MediaScope.setPerProfile(true)
        val w = watch()
        w.start(); runCurrent()
        val left = w.opening("42", 0, 6_000_000)
        val seen = w.opening("43", 0, 6_000_000)
        session = FakeSession()
        activateProfile("p2"); runCurrent()
        w.progress(left, 90_000, 6_000_000, null, 0, 0); w.stopped(left, 90_000, 6_000_000)
        w.progress(seen, 5_900_000, 6_000_000, null, 0, 0); w.stopped(seen, 5_900_000, 6_000_000)
        advanceUntilIdle()
        assertEquals("the next profile's account hears nothing", 0, session!!.totalCalls)
        assertTrue(heldFor.isEmpty())
        assertEquals(listOf("42" to null, "43" to true), pending.map { it.ratingKey to it.watched }.sortedBy { it.first })
    }

    /** With one account for everybody only the default profile's watching is the account's. */
    @Test fun aPlayerClosedByTheSwitchReportsAsWhoeverOpenedIt() = runTest {
        val w = watch()
        w.start(); runCurrent()
        val mine = w.opening("42", 0, 6_000_000)
        activateProfile("p2"); runCurrent()
        w.stopped(mine, 90_000, 6_000_000); advanceUntilIdle()
        assertEquals(listOf(Timeline("42", "stopped", 90_000, 6_000_000)), session!!.timelines)
        val theirs = w.opening("43", 0, 6_000_000)
        activateProfile(""); runCurrent()
        w.progress(theirs, 60_000, 6_000_000, null, 0, 0); w.stopped(theirs, 60_000, 6_000_000); advanceUntilIdle()
        assertEquals(1, session!!.timelines.size)
    }

    /** A mark waiting its turn at the switch goes by what was read before it, not by the next account's server. */
    @Test fun aMarkWaitingAtTheSwitchIsHeldForItsOwnProfile() = runTest {
        MediaScope.setPerProfile(true)
        val w = watch()
        w.start(); runCurrent()
        links["s" to "77"] = "500"
        session!!.episodes["500"] = listOf(FakeSession.episode("501", "500", 1, 1), FakeSession.episode("502", "500", 1, 2))
        w.showOpened("77", season(1, 2)); advanceUntilIdle()
        val answer = CompletableDeferred<Unit>()
        session!!.before = { answer.await() }
        w.episodeMarked("ep-1", "77", 1, 1, watched = true)
        w.episodeMarked("ep-2", "77", 1, 2, watched = true); runCurrent()
        session = FakeSession().also { it.episodes["500"] = listOf(FakeSession.episode("999", "500", 1, 2)) }
        activateProfile("p2"); runCurrent()
        answer.complete(Unit); advanceUntilIdle()
        assertEquals(0, session!!.totalCalls)
        assertTrue(heldFor.isEmpty())
        assertEquals(listOf("502" to true), pending.map { it.ratingKey to it.watched })
    }

    @Test fun aReportOnItsWayIsNotSentToTheNextProfilesAccount() = runTest {
        MediaScope.setPerProfile(true)
        val w = watch()
        w.start(); runCurrent()
        val answer = CompletableDeferred<Unit>()
        session!!.before = { answer.await() }
        val id = w.opening("42", 0, 6_000_000)
        w.progress(id, 60_000, 6_000_000, null, 0, 0); runCurrent()
        // The server is slow, so the stop waits its turn; meanwhile the profile changes.
        w.stopped(id, 90_000, 6_000_000); runCurrent()
        val first = session!!
        session = FakeSession()
        activateProfile("p2"); runCurrent()
        answer.complete(Unit); advanceUntilIdle()
        assertEquals(listOf(Timeline("42", "playing", 60_000, 6_000_000)), first.timelines)
        assertTrue("nothing for the next profile's account", session!!.timelines.isEmpty())
        assertEquals("the stop is held for the account it was made with", listOf("42" to 90_000L), pending.map { it.ratingKey to it.positionMs })
        assertTrue(heldFor.isEmpty())
        // Back on the first profile it is sent.
        session = first.also { it.before = {} }
        first.items["42"] = FakeSession.movie("42", "T")
        activateProfile(""); advanceUntilIdle()
        assertTrue(Timeline("42", "stopped", 90_000, 6_000_000) in first.timelines)
        assertTrue(pending.isEmpty())
    }
}
