package com.aeriotv.android.core.playback.blackout

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BlackoutAutoWatchTest {

    private fun still(value: Int, seed: Int = 0): List<LumaFrame> = List(4) { n ->
        val w = 16; val h = 9
        LumaFrame(w, h, ByteArray(w * h) { i -> (value + ((i * 31 + (seed + n) * 17) % 3) - 1).coerceIn(0, 255).toByte() })
    }

    private fun moving(): List<LumaFrame> = List(4) { step ->
        val w = 16; val h = 9
        LumaFrame(w, h, ByteArray(w * h) { i -> (((i * 7 + step * 53) % 200) + 20).toByte() })
    }

    private val slate = still(40)
    private val blank = still(4)
    private val otherCard = still(200)

    private fun walk(step: AutoStep) = step as? AutoStep.Walk

    @Test fun movingPictureIsNeverActedOn() {
        val w = BlackoutAutoWatch()
        repeat(5) { assertTrue(w.observe(moving(), "Not available in your region", it * 10_000L) is AutoStep.Keep) }
    }

    @Test fun noticeWordsWalkAtOnce() {
        val step = walk(BlackoutAutoWatch().observe(slate, "This program is not available in your region", 0))
        assertEquals(false, step?.requireMotion)
    }

    @Test fun frozenWithNoWordsWaitsForASecondLookThenWalksMotionOnly() {
        // The TSN 3 miss: a slate whose words could not be read.
        val w = BlackoutAutoWatch()
        assertTrue(w.observe(slate, null, 0) is AutoStep.Keep)
        val step = walk(w.observe(slate, null, 10_000))
        assertEquals(true, step?.requireMotion)
    }

    @Test fun blankPictureAlsoNeedsTwoLooksAndMotion() {
        val w = BlackoutAutoWatch()
        assertTrue(w.observe(blank, null, 0) is AutoStep.Keep)
        assertEquals(true, walk(w.observe(blank, null, 10_000))?.requireMotion)
    }

    @Test fun aDifferentStillPictureStartsTheCountAgain() {
        val w = BlackoutAutoWatch()
        w.observe(slate, null, 0)
        assertTrue(w.observe(otherCard, null, 10_000) is AutoStep.Keep)
        assertTrue(w.observe(otherCard, null, 20_000) is AutoStep.Walk)
    }

    @Test fun motionInBetweenStartsTheCountAgain() {
        val w = BlackoutAutoWatch()
        w.observe(slate, null, 0)
        w.observe(moving(), null, 10_000)
        assertTrue(w.observe(slate, null, 20_000) is AutoStep.Keep)
    }

    @Test fun aNewFeedStartsTheCountAgain() {
        val w = BlackoutAutoWatch()
        w.observe(slate, null, 0)
        w.reset()
        assertTrue(w.observe(slate, null, 10_000) is AutoStep.Keep)
    }

    @Test fun afterAFoundWalkItWaitsAMinute() {
        val w = BlackoutAutoWatch()
        w.onWalkDone(found = true, nowMs = 0)
        assertTrue(w.isCoolingDown(59_999))
        assertTrue(w.observe(slate, "not available", 30_000) is AutoStep.Keep)
        assertFalse(w.isCoolingDown(60_000))
        assertTrue(w.observe(slate, "not available", 60_000) is AutoStep.Walk)
    }

    @Test fun afterNothingBetterItWaitsTenMinutes() {
        val w = BlackoutAutoWatch()
        w.onWalkDone(found = false, nowMs = 0)
        assertTrue(w.observe(slate, "not available", 9 * 60_000L) is AutoStep.Keep)
        assertTrue(w.observe(slate, "not available", 10 * 60_000L) is AutoStep.Walk)
    }

    @Test fun cooldownDoesNotCountTowardTheSecondLook() {
        val w = BlackoutAutoWatch()
        w.onWalkDone(found = true, nowMs = 0)
        w.observe(slate, null, 30_000)
        assertTrue("first look after the wait", w.observe(slate, null, 60_000) is AutoStep.Keep)
        assertTrue(w.observe(slate, null, 70_000) is AutoStep.Walk)
    }

    @Test fun anUnchangedPictureWithNoNoticeIsReadOncePerMinute() {
        val w = BlackoutAutoWatch()
        assertTrue(w.shouldRead(slate, 0))
        w.noteRead(slate, null, 0)
        assertFalse(w.shouldRead(slate, 10_000))
        assertFalse(w.shouldRead(slate, 59_999))
        assertTrue(w.shouldRead(slate, 60_000))
    }

    @Test fun aChangedPictureIsReadAtOnce() {
        val w = BlackoutAutoWatch()
        w.noteRead(slate, null, 0)
        assertTrue(w.shouldRead(otherCard, 10_000))
    }

    @Test fun aPictureThatShowedANoticeIsReadEveryTime() {
        val w = BlackoutAutoWatch()
        w.noteRead(slate, "Not available in your region", 0)
        assertTrue(w.shouldRead(slate, 10_000))
    }

    @Test fun movingPicturesAndCooldownsAreNeverRead() {
        val w = BlackoutAutoWatch()
        assertFalse(w.shouldRead(moving(), 0))
        w.onWalkDone(found = true, nowMs = 0)
        assertFalse(w.shouldRead(slate, 30_000))
    }

    @Test fun aNewFeedForgetsTheLastRead() {
        val w = BlackoutAutoWatch()
        w.noteRead(slate, null, 0)
        w.reset()
        assertTrue(w.shouldRead(slate, 10_000))
    }

    @Test fun neverCooledDownBeforeAnyWalk() {
        assertFalse(BlackoutAutoWatch().isCoolingDown(0))
        assertFalse(BlackoutAutoWatch().isCoolingDown(Long.MIN_VALUE))
    }
}
