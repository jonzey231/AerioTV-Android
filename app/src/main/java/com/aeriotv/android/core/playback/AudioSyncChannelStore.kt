package com.aeriotv.android.core.playback

import android.content.Context
import android.content.SharedPreferences
import android.util.Log

/**
 * Keeps the live player's Audio Sync value per channel ([AudioSyncOffset.channelMs]),
 * keyed by channel id, across launches. Device-local like the other per-channel
 * playback memories (AudioOnlyChannelMemory): a feed's offset is a property of the
 * feed, but how it sounds depends on this device's output, so it is not synced.
 * Only non-zero values are stored; setting a channel back to 0 removes its entry.
 */
object AudioSyncChannelStore : AudioSyncOffset.Store {
    private const val TAG = "AudioSyncChannel"
    private const val PREFS = "aerio_audio_sync_channels"

    @Volatile private var prefs: SharedPreferences? = null

    fun init(context: Context) {
        if (prefs != null) return
        prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        AudioSyncOffset.store = this
    }

    override fun load(key: String): Long {
        val ms = prefs?.getLong(key, 0L) ?: 0L
        if (ms != 0L) Log.i(TAG, "restoring audio sync $ms ms for ch=$key")
        return ms
    }

    override fun save(key: String, ms: Long) {
        val p = prefs ?: return
        if (ms == 0L) p.edit().remove(key).apply() else p.edit().putLong(key, ms).apply()
        Log.i(TAG, "audio sync $ms ms saved for ch=$key")
    }
}
