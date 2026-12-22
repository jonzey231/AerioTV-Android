package com.aeriotv.android.core.data.db.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import com.aeriotv.android.core.data.db.entity.ReminderEntity
import com.aeriotv.android.core.profiles.ProfileScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flatMapLatest

@Dao
interface ReminderDao {
    // Profiles (DB v37): scoped to ProfileScope.current(); see FavoriteChannelDao.
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entity: ReminderEntity)

    @Query("DELETE FROM reminder WHERE reminderKey = :reminderKey AND profileScope = :scope")
    suspend fun deleteIn(reminderKey: String, scope: String)
    suspend fun delete(reminderKey: String) = deleteIn(reminderKey, ProfileScope.current())

    @Query("SELECT * FROM reminder WHERE reminderKey = :reminderKey AND profileScope = :scope LIMIT 1")
    suspend fun getOnceIn(reminderKey: String, scope: String): ReminderEntity?
    suspend fun getOnce(reminderKey: String): ReminderEntity? = getOnceIn(reminderKey, ProfileScope.current())

    // Lists and badges show only reminders whose playlist is on this device
    // (ReminderVisibility): an orphan's playlist was deleted here.
    @Query("SELECT * FROM reminder WHERE profileScope = :scope AND $VISIBLE ORDER BY startMillis ASC")
    fun observeAllIn(scope: String): Flow<List<ReminderEntity>>
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    fun observeAll(): Flow<List<ReminderEntity>> = ProfileScope.token.flatMapLatest { observeAllIn(it) }

    @Query("SELECT EXISTS(SELECT 1 FROM reminder WHERE reminderKey = :reminderKey AND profileScope = :scope AND $VISIBLE)")
    fun observeIsSetIn(reminderKey: String, scope: String): Flow<Boolean>
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    fun observeIsSet(reminderKey: String): Flow<Boolean> =
        ProfileScope.token.flatMapLatest { observeIsSetIn(reminderKey, it) }

    @Query("SELECT * FROM reminder WHERE profileScope = :scope ORDER BY startMillis ASC")
    suspend fun allOnceIn(scope: String): List<ReminderEntity>
    suspend fun allOnce(): List<ReminderEntity> = allOnceIn(ProfileScope.current())

    /** Every profile's reminders: the alarm scheduler must re-arm all of them. */
    @Query("SELECT * FROM reminder ORDER BY startMillis ASC")
    suspend fun allScopesOnce(): List<ReminderEntity>

    @Query("DELETE FROM reminder WHERE profileScope = :scope")
    suspend fun deleteScope(scope: String)

    /** Every visible reminder, any profile (alarms after an app update). */
    @Query("SELECT * FROM reminder WHERE $VISIBLE ORDER BY startMillis ASC")
    suspend fun allVisibleScopesOnce(): List<ReminderEntity>

    /** Every reminder set on [playlistId], any profile. */
    @Query("SELECT * FROM reminder WHERE playlistId = :playlistId")
    suspend fun allForPlaylist(playlistId: String): List<ReminderEntity>

    /** Reminders whose playlist is not on this device (any profile). */
    @Query("SELECT * FROM reminder WHERE NOT $VISIBLE")
    suspend fun orphansOnce(): List<ReminderEntity>

    /** [reminderKey] in any profile, visible only. Null when absent or orphaned. */
    @Query("SELECT * FROM reminder WHERE reminderKey = :reminderKey AND $VISIBLE LIMIT 1")
    suspend fun visibleAnyScope(reminderKey: String): ReminderEntity?

    /** An orphan comes back on [playlistId], which has its channel. */
    @Query("UPDATE reminder SET playlistId = :playlistId WHERE reminderKey = :reminderKey AND profileScope = :scope")
    suspend fun rehome(reminderKey: String, scope: String, playlistId: String)

    /** [from] becomes [to] in one step. False, and nothing written, when [from] is gone. */
    @Transaction
    suspend fun move(from: ReminderEntity, to: ReminderEntity): Boolean {
        if (getOnceIn(from.reminderKey, from.profileScope) == null) return false
        deleteIn(from.reminderKey, from.profileScope)
        upsert(to)
        return true
    }

    /** Every playlist's stored channels with one of [names] (MovedReminders). Reads the whole table: it
     *  runs only after a guide load, and only while a reminder is waiting. */
    @Query("SELECT playlistId, channelId, url, name, tvgID FROM channel_snapshot WHERE name IN (:names)")
    suspend fun channelsNamed(names: List<String>): List<ReminderChannelRow>

    /** One channel's stored showings that start in [fromMillis]..[toMillis] (MovedReminders). */
    @Query(
        "SELECT title, startMillis, endMillis FROM epg_programme WHERE playlistId = :playlistId " +
            "AND channelId IN (:storeKeys) AND startMillis BETWEEN :fromMillis AND :toMillis"
    )
    suspend fun showingsNear(
        playlistId: String,
        storeKeys: List<String>,
        fromMillis: Long,
        toMillis: Long,
    ): List<ReminderShowing>

    companion object {
        /** SQL: the reminder's playlist is on this device (or it predates playlist ids). */
        const val VISIBLE = "(playlistId IS NULL OR playlistId IN (SELECT id FROM playlists))"
    }
    suspend fun clear() = deleteScope(ProfileScope.current())
}

/** Projection for [ReminderDao.channelsNamed]. */
data class ReminderChannelRow(
    val playlistId: String,
    val channelId: String,
    val url: String,
    val name: String,
    val tvgID: String,
) {
    /** The snapshot key is "<playlistId>@<profileId>" for a profile (ProfileScope.cacheKey). */
    val basePlaylistId: String get() = playlistId.substringBefore('@')
}

/** Projection for [ReminderDao.showingsNear]. */
data class ReminderShowing(val title: String, val startMillis: Long, val endMillis: Long)
