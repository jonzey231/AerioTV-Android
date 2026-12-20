package com.aeriotv.android.core.playback.blackout

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

private fun flat(value: Int, noise: Int = 0, seed: Int = 0): LumaFrame {
    val w = 16; val h = 9
    return LumaFrame(w, h, ByteArray(w * h) { i ->
        val wobble = if (noise == 0) 0 else ((i * 31 + seed * 17) % (2 * noise + 1)) - noise
        (value + wobble).coerceIn(0, 255).toByte()
    })
}

private fun moving(step: Int): LumaFrame {
    val w = 16; val h = 9
    return LumaFrame(w, h, ByteArray(w * h) { i -> (((i * 7 + step * 53) % 200) + 20).toByte() })
}

class BlackoutWalkerTest {

    private val a = BlackoutFeed(1, "TSN 3 FHD", "hashA")
    private val b = BlackoutFeed(2, "TSN 3 Alternate", "hashB")
    private val c = BlackoutFeed(3, "TSN 3 Backup", "hashC")

    /** What each feed shows when played. GAME_SAYS_UNAVAILABLE is real motion
     *  that happens to carry the word (a player-status graphic on a live game). */
    private enum class Shows { SLATE, GAME, WONT_PLAY, SLATE_WITH_TEXT_ONLY, GAME_SAYS_UNAVAILABLE, STILL_CARD }

    private class Fake(val shows: Map<Int, Shows>) : BlackoutWalkPorts {
        val played = mutableListOf<Int>()
        val progress = mutableListOf<Triple<Int, Int, Int>>()
        var capturable = true
        var textReads = 0
        private var current = -1

        override suspend fun sample(): FrameSample? {
            if (!capturable) return null
            return when (shows[current]) {
                Shows.GAME -> FrameSample(listOf(moving(0), moving(1), moving(2))) { null }
                Shows.SLATE -> FrameSample(listOf(flatF(40, 1), flatF(40, 2), flatF(40, 3))) { null }
                Shows.SLATE_WITH_TEXT_ONLY ->
                    // A different, brighter slate: only its words give it away.
                    FrameSample(listOf(flatF(120, 1), flatF(120, 2), flatF(120, 3))) {
                        textReads++
                        "Programming unavailable"
                    }
                Shows.GAME_SAYS_UNAVAILABLE ->
                    FrameSample(listOf(moving(0), moving(1), moving(2))) {
                        textReads++
                        "Player unavailable"
                    }
                // A pre-game card: frozen and bright, with no notice words.
                Shows.STILL_CARD ->
                    FrameSample(listOf(flatF(200, 1), flatF(200, 2), flatF(200, 3))) {
                        textReads++
                        "Tonight 7:30 PM"
                    }
                else -> null
            }
        }

        override suspend fun play(feed: BlackoutFeed): Boolean {
            played += feed.id
            current = feed.id
            return shows[feed.id] != Shows.WONT_PLAY
        }

        override fun progress(position: Int, total: Int, feed: BlackoutFeed) {
            progress += Triple(position, total, feed.id)
        }

        private fun flatF(v: Int, seed: Int): LumaFrame {
            val w = 16; val h = 9
            return LumaFrame(w, h, ByteArray(w * h) { i ->
                (v + ((i * 31 + seed * 17) % 3) - 1).coerceIn(0, 255).toByte()
            })
        }
    }

    private val slateRef get() = flat(40, noise = 1)

    @Test fun secondFeedIsGoodStopsThere() = runBlocking {
        val tracker = BlackoutFeedTracker()
        val ports = Fake(mapOf(2 to Shows.GAME, 3 to Shows.GAME))
        val result = BlackoutWalker(tracker, ports).walk("ch", listOf(a, b, c), 1, slateRef)
        assertTrue(result is BlackoutWalkResult.Found)
        assertEquals(b, (result as BlackoutWalkResult.Found).feed)
        assertEquals(listOf(a), result.skipped)
        assertEquals("never plays a feed it does not need to", listOf(2), ports.played)
        assertTrue(tracker.isBlackedOut("ch", 1))
        assertFalse(tracker.isBlackedOut("ch", 2))
    }

    @Test fun skipsBlackedOutFeedsUntilOneIsGood() = runBlocking {
        val tracker = BlackoutFeedTracker()
        val ports = Fake(mapOf(2 to Shows.SLATE, 3 to Shows.GAME))
        val result = BlackoutWalker(tracker, ports).walk("ch", listOf(a, b, c), 1, slateRef)
        assertEquals(c, (result as BlackoutWalkResult.Found).feed)
        assertEquals(listOf(a, b), result.skipped)
        assertEquals(listOf(2, 3), ports.played)
        assertEquals(setOf(1, 2), tracker.blackedOut("ch"))
        assertEquals(listOf(Triple(1, 2, 2), Triple(2, 2, 3)), ports.progress)
    }

    @Test fun everyFeedBlackedOutSaysSo() = runBlocking {
        val tracker = BlackoutFeedTracker()
        val ports = Fake(mapOf(2 to Shows.SLATE, 3 to Shows.SLATE))
        val result = BlackoutWalker(tracker, ports).walk("ch", listOf(a, b, c), 1, slateRef)
        assertTrue(result is BlackoutWalkResult.AllBlackedOut)
        assertEquals(setOf(1, 2, 3), tracker.blackedOut("ch"))
    }

    @Test fun aDifferentSlateIsCaughtByItsWords() = runBlocking {
        val tracker = BlackoutFeedTracker()
        val ports = Fake(mapOf(2 to Shows.SLATE_WITH_TEXT_ONLY, 3 to Shows.GAME))
        val result = BlackoutWalker(tracker, ports).walk("ch", listOf(a, b, c), 1, slateRef)
        assertEquals(c, (result as BlackoutWalkResult.Found).feed)
        assertEquals(1, ports.textReads)
    }

    @Test fun aFeedThatWontPlayIsSkipped() = runBlocking {
        val tracker = BlackoutFeedTracker()
        val ports = Fake(mapOf(2 to Shows.WONT_PLAY, 3 to Shows.GAME))
        val result = BlackoutWalker(tracker, ports).walk("ch", listOf(a, b, c), 1, slateRef)
        assertEquals(c, (result as BlackoutWalkResult.Found).feed)
        assertTrue(tracker.isBlackedOut("ch", 2))
    }

    @Test fun walkWrapsAroundFromALaterFeed() = runBlocking {
        val tracker = BlackoutFeedTracker()
        // Playing feed 2 (blacked out); next is 3, then wraps to 1.
        val ports = Fake(mapOf(3 to Shows.SLATE, 1 to Shows.GAME))
        val result = BlackoutWalker(tracker, ports).walk("ch", listOf(a, b, c), 2, slateRef)
        assertEquals(a, (result as BlackoutWalkResult.Found).feed)
        assertEquals(listOf(3, 1), ports.played)
    }

    // --- moving picture only (frozen start, no readable notice) ----------

    @Test fun motionOnlyPassesAStillCardForAMovingFeed() = runBlocking {
        val tracker = BlackoutFeedTracker()
        val ports = Fake(mapOf(2 to Shows.STILL_CARD, 3 to Shows.GAME))
        val result = BlackoutWalker(tracker, ports)
            .walk("ch", listOf(a, b, c), 1, slateRef, requireMotion = true)
        assertEquals(c, (result as BlackoutWalkResult.Found).feed)
        assertEquals(listOf(2, 3), ports.played)
        assertFalse("a still card is not proof of a blackout", tracker.isBlackedOut("ch", 2))
        assertFalse("the frozen start is not proof either", tracker.isBlackedOut("ch", 1))
    }

    @Test fun motionOnlyWithNothingMovingSaysSoAndMarksNothing() = runBlocking {
        val tracker = BlackoutFeedTracker()
        val ports = Fake(mapOf(2 to Shows.STILL_CARD, 3 to Shows.STILL_CARD))
        val result = BlackoutWalker(tracker, ports)
            .walk("ch", listOf(a, b, c), 1, slateRef, requireMotion = true)
        assertEquals(BlackoutWalkResult.NoneMoving(listOf(b, c)), result)
        assertEquals(emptySet<Int>(), tracker.blackedOut("ch"))
    }

    @Test fun motionOnlyStillMarksAFeedShowingTheSameSlate() = runBlocking {
        val tracker = BlackoutFeedTracker()
        val ports = Fake(mapOf(2 to Shows.SLATE, 3 to Shows.GAME))
        val result = BlackoutWalker(tracker, ports)
            .walk("ch", listOf(a, b, c), 1, slateRef, requireMotion = true)
        assertEquals(c, (result as BlackoutWalkResult.Found).feed)
        assertTrue(tracker.isBlackedOut("ch", 2))
    }

    @Test fun knownBlackoutStillAcceptsAStillCard() = runBlocking {
        // Unchanged default: once the start is a known blackout, a pre-game card is programming.
        val tracker = BlackoutFeedTracker()
        val ports = Fake(mapOf(2 to Shows.STILL_CARD, 3 to Shows.GAME))
        val result = BlackoutWalker(tracker, ports).walk("ch", listOf(a, b, c), 1, slateRef)
        assertEquals(b, (result as BlackoutWalkResult.Found).feed)
    }

    // --- the words are only ever read off a STILL picture ---------------

    @Test fun movingPictureIsNeverReadForTextEvenIfItSaysUnavailable() = runBlocking {
        // A live game with a "player unavailable" graphic: real motion, so the
        // reader must not even run, and the feed must be kept.
        val tracker = BlackoutFeedTracker()
        val ports = Fake(mapOf(2 to Shows.GAME_SAYS_UNAVAILABLE))
        val result = BlackoutWalker(tracker, ports).walk("ch", listOf(a, b), 1, slateRef)
        assertEquals(b, (result as BlackoutWalkResult.Found).feed)
        assertEquals("text reader must not run on a moving picture", 0, ports.textReads)
        assertFalse(tracker.isBlackedOut("ch", 2))
    }

    @Test fun aStillCardWithoutNoticeWordsIsKept() = runBlocking {
        // Still, so the words ARE read; they say nothing about a blackout, and
        // it is bright and unlike the slate we started from: play it.
        val tracker = BlackoutFeedTracker()
        val ports = Fake(mapOf(2 to Shows.STILL_CARD))
        val result = BlackoutWalker(tracker, ports).walk("ch", listOf(a, b), 1, slateRef)
        assertEquals(b, (result as BlackoutWalkResult.Found).feed)
        assertEquals(1, ports.textReads)
    }

    @Test fun unreadablePictureStopsWithoutMarkingTheFeed() = runBlocking {
        val tracker = BlackoutFeedTracker()
        val ports = Fake(mapOf(2 to Shows.GAME)).also { it.capturable = false }
        val result = BlackoutWalker(tracker, ports).walk("ch", listOf(a, b), 1, slateRef)
        assertTrue(result is BlackoutWalkResult.NotCheckable)
        assertFalse(tracker.isBlackedOut("ch", 2))
    }

    @Test fun aSingleFeedHasNothingToTry() = runBlocking {
        val result = BlackoutWalker(BlackoutFeedTracker(), Fake(emptyMap()))
            .walk("ch", listOf(a), 1, slateRef)
        assertTrue(result is BlackoutWalkResult.NotCheckable)
    }

    @Test fun earlierMarksAreSkippedOnTheNextPress() = runBlocking {
        val tracker = BlackoutFeedTracker()
        tracker.markBlackedOut("ch", 2)
        val ports = Fake(mapOf(3 to Shows.GAME, 2 to Shows.GAME))
        val result = BlackoutWalker(tracker, ports).walk("ch", listOf(a, b, c), 1, slateRef)
        assertEquals(c, (result as BlackoutWalkResult.Found).feed)
        assertEquals("feed 2 was already known blacked out", listOf(3), ports.played)
    }

    @Test fun whenEverythingIsMarkedAPressLooksAgain() = runBlocking {
        val tracker = BlackoutFeedTracker()
        tracker.markBlackedOut("ch", 2)
        tracker.markBlackedOut("ch", 3)
        // The blackout ended: feed 2 shows the game now.
        val ports = Fake(mapOf(2 to Shows.GAME))
        val result = BlackoutWalker(tracker, ports).walk("ch", listOf(a, b, c), 1, slateRef)
        assertEquals(b, (result as BlackoutWalkResult.Found).feed)
        assertFalse(tracker.isBlackedOut("ch", 2))
    }

    @Test fun unknownCurrentFeedStartsFromTheTop() = runBlocking {
        val ports = Fake(mapOf(2 to Shows.GAME))
        val result = BlackoutWalker(BlackoutFeedTracker(), ports)
            .walk("ch", listOf(a, b, c), null, slateRef)
        assertEquals(b, (result as BlackoutWalkResult.Found).feed)
        assertNull(null)
    }

    // --- tracker -------------------------------------------------------

    @Test fun marksExpireAfterTheTtl() {
        var now = 0L
        val tracker = BlackoutFeedTracker(clock = { now }, ttlMs = 1_000L)
        tracker.markBlackedOut("ch", 1)
        now = 999L
        assertTrue(tracker.isBlackedOut("ch", 1))
        now = 1_001L
        assertFalse(tracker.isBlackedOut("ch", 1))
        assertTrue(tracker.blackedOut("ch").isEmpty())
    }

    @Test fun marksAreKeptPerChannel() {
        val tracker = BlackoutFeedTracker()
        tracker.markBlackedOut("ch1", 1)
        assertFalse(tracker.isBlackedOut("ch2", 1))
        tracker.reset("ch1")
        assertFalse(tracker.isBlackedOut("ch1", 1))
    }

    // --- url -----------------------------------------------------------

    @Test fun urlSwapsTheChannelUuidForTheHash() {
        assertEquals(
            "http://192.168.1.5:9191/proxy/ts/stream/abc123",
            BlackoutFeedUrl.forHash("http://192.168.1.5:9191/proxy/ts/stream/bca8f197-9b76-4d5e-aa2a-f4335879bb20", "abc123"),
        )
    }

    @Test fun urlKeepsTheQueryAndBase() {
        assertEquals(
            "https://tv.example.com/proxy/ts/stream/abc123?output_profile=3",
            BlackoutFeedUrl.forHash("https://tv.example.com/proxy/ts/stream/bca8f197?output_profile=3", "abc123"),
        )
    }

    @Test fun urlThatIsNotAProxyStreamIsRefused() {
        assertNull(BlackoutFeedUrl.forHash("http://host/live/user/pass/1.ts", "abc"))
        assertNull(BlackoutFeedUrl.forHash("http://host/proxy/ts/stream/", "abc"))
        assertNull(BlackoutFeedUrl.forHash("http://host/proxy/ts/stream/uuid", " "))
    }
}
