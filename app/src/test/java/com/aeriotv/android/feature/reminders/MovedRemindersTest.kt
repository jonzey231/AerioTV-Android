package com.aeriotv.android.feature.reminders

import com.aeriotv.android.core.data.db.dao.ReminderShowing
import com.aeriotv.android.core.data.db.entity.ReminderEntity
import com.aeriotv.android.core.data.db.entity.reminderKey
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** When a reminder follows its program to a new time, and when it is left alone. */
class MovedRemindersTest {
    private val minute = 60_000L
    private val start = 1_800_000_000_000L
    private val now = start - 180 * minute
    private val wholeGuide = start + 24 * 60 * minute

    private fun reminder(at: Long = start, title: String = "Match") = ReminderEntity(
        reminderKey = reminderKey("One", title, at), channelName = "One", programTitle = title,
        startMillis = at, endMillis = at + 30 * minute, alarmRequestCode = 1, playlistId = "p", profileScope = "",
    )

    private fun show(title: String, offsetMinutes: Long, length: Long = 30) = ReminderShowing(
        title, start + offsetMinutes * minute, start + (offsetMinutes + length) * minute,
    )

    private fun target(
        vararg channels: List<ReminderShowing>,
        r: ReminderEntity = reminder(),
        until: Long = wholeGuide,
        at: Long = now,
        taken: (ReminderShowing) -> Boolean = { false },
    ) = MovedReminders.target(r, channels.toList(), until, at, taken)

    @Test
    fun followsAProgramThatMovedLaterOrEarlier() {
        val later = show("Match", 20)
        assertEquals(later, target(listOf(show("News", 0), later)))
        val earlier = show("Match", -45)
        assertEquals(earlier, target(listOf(earlier, show("News", 0))))
    }

    @Test
    fun aProgramStillThereIsNeverSwappedForARepeat() {
        assertNull(target(listOf(show("Match", 0), show("Match", 30))))
    }

    @Test
    fun aSavedTimeWithoutMillisecondsIsTheSameShowing() {
        val r = reminder(at = start + 400)
        assertNull(target(listOf(show("Match", 0), show("Match", 30)), r = r))
    }

    @Test
    fun anHourIsTheLimit() {
        assertEquals(show("Match", 60), target(listOf(show("News", 0), show("Match", 60))))
        assertNull(target(listOf(show("News", 0), show("Match", 61))))
    }

    @Test
    fun theNearestShowingWins() {
        assertEquals(show("Match", 15), target(listOf(show("Match", -30), show("Match", 15), show("Match", 50))))
    }

    @Test
    fun twoEquallyNearIsNoGuess() {
        assertNull(target(listOf(show("Match", -30), show("Match", 30))))
    }

    @Test
    fun oneShowingStoredUnderTwoKeysIsNotATie() {
        assertEquals(show("Match", 30), target(listOf(show("Match", 30), show("Match", 30))))
    }

    @Test
    fun aShowingThatHasAReminderIsNotTaken() {
        val rows = listOf(show("Match", 10), show("Match", 40))
        assertNull(target(rows, taken = { it == rows[0] }))
    }

    @Test
    fun waitsWhenTheGuideStopsBeforeANearerShowingCouldBe() {
        val rows = listOf(show("Match", -40), show("News", 0))
        assertNull(target(rows, until = start + 39 * minute))
        assertEquals(rows[0], target(rows, until = start + 40 * minute))
    }

    @Test
    fun aShowingThatIsOverIsNotFollowed() {
        assertNull(target(listOf(show("Match", -50, length = 10), show("News", 0)), at = start - 30 * minute))
    }

    @Test
    fun anotherTitleOrNoGuideLeavesItAlone() {
        assertNull(target(listOf(show("News", 0), show("Match Highlights", 30))))
        assertNull(target(emptyList()))
        assertNull(target())
    }

    @Test
    fun aLongTitleShortenedBySyncIsStillTheSameProgram() {
        val full = "The Championship Final, Live From The Riverside Stadium, With Studio Guests"
        val r = reminder(title = full.take(60))
        assertNull(target(listOf(show(full, 0), show(full, 30)), r = r))
        assertEquals(show(full, 20), target(listOf(show("News", 0), show(full, 20)), r = r))
        assertNull(target(listOf(show("News", 0), show("Match of the Day", 20))))
    }

    @Test
    fun channelsWithTheSameNameMustAgree() {
        val moved = listOf(show("News", 0), show("Match", 20))
        assertEquals(show("Match", 20), target(moved, emptyList()))
        assertEquals(show("Match", 20), target(moved, moved))
        assertNull(target(moved, listOf(show("Match", 0))))
        assertNull(target(moved, listOf(show("Match", 40))))
        assertNull(target(moved, listOf(show("News", 0))))
    }

    @Test
    fun aReminderWhoseAlertWasGivenStaysPut() {
        assertTrue(MovedReminders.waiting(reminder(), start - 6 * minute))
        assertFalse(MovedReminders.waiting(reminder(), start - 5 * minute))
    }
}
