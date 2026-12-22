package com.aeriotv.android.feature.reminders

import android.content.Context
import android.util.Log
import com.aeriotv.android.core.data.M3UChannel
import com.aeriotv.android.core.data.db.dao.ReminderChannelRow
import com.aeriotv.android.core.data.db.dao.ReminderDao
import com.aeriotv.android.core.data.db.dao.ReminderShowing
import com.aeriotv.android.core.data.db.entity.ReminderEntity
import com.aeriotv.android.core.data.db.entity.reminderKey
import com.aeriotv.android.core.guide.guideChannelId
import com.aeriotv.android.core.sync.SyncStamps
import com.aeriotv.android.core.sync.dsync.DsyncLimits
import com.aeriotv.android.core.sync.dsync.truncateUtf8
import kotlin.math.abs

/**
 * Where a reminder goes when its program moved (docs/guide-semantics.md,
 * section 4a; Roku has the same rule in ReminderModel.brs).
 */
object MovedReminders {
    /** The furthest a program is followed from its saved start. */
    const val REACH_MS = 60 * 60 * 1000L

    /**
     * True while [r] still has its alert to give. Later than that the alarm has
     * gone off, and moving the reminder would alert twice.
     */
    fun waiting(r: ReminderEntity, now: Long): Boolean = r.startMillis - ReminderVisibility.LEAD_MS > now

    /**
     * The showing [r] should follow, or null to leave it alone: its program is
     * still there, nothing with its title is within [REACH_MS], two showings
     * are equally near, the nearest is over or already has a reminder
     * ([taken]), or the guide load stopped ([loadedUntil], a start time) before
     * the point where a nearer one could be.
     *
     * [channels]: the stored showings of each channel with the reminder's
     * channel name. A reminder keeps only the name, so when several channels
     * share it they must agree.
     */
    fun target(
        r: ReminderEntity,
        channels: List<List<ReminderShowing>>,
        loadedUntil: Long,
        now: Long,
        taken: (ReminderShowing) -> Boolean,
    ): ReminderShowing? {
        val listed = channels.filter { it.isNotEmpty() }
            .map { rows -> rows.filter { sameTitle(r.programTitle, it.title) } }
        // Whole seconds: a reminder that came through sync has no milliseconds.
        if (listed.any { rows -> rows.any { it.startMillis / 1000 == r.startMillis / 1000 } }) return null
        val nearest = listed.map { nearest(it, r.startMillis) ?: return null }.distinctBy { it.startMillis }
        val found = nearest.singleOrNull() ?: return null
        val away = abs(found.startMillis - r.startMillis)
        if (r.startMillis + away > loadedUntil) return null
        if (found.endMillis <= now || taken(found)) return null
        return found
    }

    /** Dispatcharr Sync shortens a reminder's title to [DsyncLimits.REMINDER_TITLE_BYTES]. */
    private fun sameTitle(saved: String, guide: String): Boolean =
        saved.trim() == guide.trim() || saved == truncateUtf8(guide, DsyncLimits.REMINDER_TITLE_BYTES)

    /** The one showing nearest to [start], or null with none in reach or two equally near. */
    private fun nearest(rows: List<ReminderShowing>, start: Long): ReminderShowing? {
        val inReach = rows.filter { abs(it.startMillis - start) <= REACH_MS }
        val away = inReach.minOfOrNull { abs(it.startMillis - start) } ?: return null
        return inReach.filter { abs(it.startMillis - start) == away }.distinctBy { it.startMillis }.singleOrNull()
    }

    /**
     * After a guide load for [playlistId] was stored: move every reminder
     * whose program moved, in every profile, with its alarm. Returns how many.
     */
    suspend fun follow(
        context: Context,
        dao: ReminderDao,
        playlistId: String,
        loadedUntil: Long,
        now: Long = System.currentTimeMillis(),
    ): Int {
        val all = dao.allVisibleScopesOnce()
        val waiting = all.filter { (it.playlistId == playlistId || it.playlistId == null) && waiting(it, now) }
        if (waiting.isEmpty()) return 0
        val channels = waiting.map { it.channelName }.distinct().chunked(500)
            .flatMap { dao.channelsNamed(it) }.groupBy { it.name }
        val keys = all.mapTo(HashSet()) { it.profileScope to it.reminderKey }
        var moved = 0
        for (r in waiting) {
            val named = channels[r.channelName].orEmpty()
            val own = named.filter { it.basePlaylistId == playlistId }
            // A reminder with no playlist is this one's only when no other playlist has the channel.
            if (own.isEmpty() || (r.playlistId == null && own.size != named.size)) continue
            val stored = own.map { it.storeKeys() }.distinct().map { store ->
                dao.showingsNear(playlistId, store, r.startMillis - REACH_MS, r.startMillis + REACH_MS)
            }
            val to = target(r, stored, loadedUntil, now) {
                (r.profileScope to reminderKey(r.channelName, it.title, it.startMillis)) in keys
            } ?: continue
            val key = reminderKey(r.channelName, to.title, to.startMillis)
            val next = r.copy(
                reminderKey = key, programTitle = to.title, startMillis = to.startMillis,
                endMillis = to.endMillis, alarmRequestCode = key.hashCode(),
            )
            // False when it was cancelled while this ran.
            if (!dao.move(r, next)) continue
            keys -= r.profileScope to r.reminderKey
            keys += r.profileScope to key
            // Profiles share the alarm of one program: the last to leave cancels it.
            if (dao.visibleAnyScope(r.reminderKey) == null) ReminderAlarms.cancel(context, r)
            ReminderAlarms.schedule(context, next, now, own.first().channelId)
            if (r.profileScope.isEmpty()) stamp(r.reminderKey, key)
            moved++
        }
        if (moved > 0) Log.i("MovedReminders", "[REMINDER] $moved reminder(s) followed their program to a new time")
        return moved
    }

    /**
     * Drive sync: the old time is gone and the new one is this device's
     * change. "settle", because this runs whichever profile is active.
     */
    private fun stamp(old: String, new: String) {
        val at = SyncStamps.now()
        SyncStamps.settleRemoved(SyncStamps.Cat.Reminders, old, at)
        SyncStamps.settleTouched(SyncStamps.Cat.Reminders, new, at)
        SyncStamps.clearRemoved(SyncStamps.Cat.Reminders, new)
    }

    /** Programmes are stored under the canonical id, or as the grid sent them: tvg-id or uuid. */
    private fun ReminderChannelRow.storeKeys(): List<String> = listOf(
        M3UChannel(id = channelId, name = name, url = url).guideChannelId().value,
        tvgID,
        if (channelId.startsWith("disp:")) channelId.removePrefix("disp:") else "",
    ).filter { it.isNotBlank() }.distinct()
}
