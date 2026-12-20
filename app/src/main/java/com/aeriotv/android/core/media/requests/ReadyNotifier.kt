package com.aeriotv.android.core.media.requests

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.tvprovider.media.tv.TvContractCompat
import androidx.tvprovider.media.tv.WatchNextProgram
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton

/** Tells the person outside the app: a notification on phones, the home screen row on TVs. */
@Singleton
class ReadyNotifier @Inject constructor(@ApplicationContext private val context: Context) {
    private val isTv: Boolean
        get() = context.packageManager.hasSystemFeature(PackageManager.FEATURE_LEANBACK)

    fun notify(titles: List<RequestedTitle>) {
        if (isTv || titles.isEmpty()) return
        val manager = NotificationManagerCompat.from(context)
        if (!manager.areNotificationsEnabled()) return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            manager.createNotificationChannel(
                NotificationChannel(CHANNEL, "Ready to Watch", NotificationManager.IMPORTANCE_DEFAULT),
            )
        }
        for (title in titles) {
            val open = PendingIntent.getActivity(
                context, title.key.hashCode(),
                Intent(Intent.ACTION_VIEW, link(title)).setPackage(context.packageName),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
            val notification = NotificationCompat.Builder(context, CHANNEL)
                .setSmallIcon(android.R.drawable.stat_sys_download_done)
                .setContentTitle(title.title)
                .setContentText("Ready to watch")
                .setContentIntent(open)
                .setAutoCancel(true)
                .build()
            try {
                manager.notify(title.key.hashCode(), notification)
            } catch (e: SecurityException) {
                Log.i(TAG, "notification not allowed")
                return
            }
        }
    }

    /** Makes the TV home screen's entries match [ready]. */
    suspend fun syncHome(ready: List<RequestedTitle>) {
        if (!isTv) return
        withContext(Dispatchers.IO) {
            runCatching { publish(ready) }.onFailure { Log.w(TAG, "home row failed: ${it.javaClass.simpleName}") }
        }
    }

    private fun publish(ready: List<RequestedTitle>) {
        val existing = HashMap<String, Long>()
        context.contentResolver.query(
            TvContractCompat.WatchNextPrograms.CONTENT_URI, WatchNextProgram.PROJECTION, null, null, null,
        )?.use { cursor ->
            while (cursor.moveToNext()) {
                val program = WatchNextProgram.fromCursor(cursor)
                val id = program.internalProviderId ?: continue
                if (id.startsWith(HOME_PREFIX)) existing[id] = program.id
            }
        }
        val wanted = ready.associateBy { HOME_PREFIX + it.key }
        existing.filterKeys { it !in wanted }.values.forEach {
            context.contentResolver.delete(TvContractCompat.buildWatchNextProgramUri(it), null, null)
        }
        Log.d(TAG, "home row: wanted=${wanted.size} present=${existing.size}")
        // An entry already there is left alone, so one the person removed by hand is not moved up.
        for ((id, title) in wanted) {
            if (id in existing) continue
            val builder = WatchNextProgram.Builder()
                .setType(
                    if (title.isMovie) TvContractCompat.WatchNextPrograms.TYPE_MOVIE
                    else TvContractCompat.WatchNextPrograms.TYPE_TV_SERIES,
                )
                .setWatchNextType(TvContractCompat.WatchNextPrograms.WATCH_NEXT_TYPE_NEW)
                .setLastEngagementTimeUtcMillis(title.readyAtMs)
                .setTitle(title.title)
                .setPosterArtAspectRatio(TvContractCompat.PreviewPrograms.ASPECT_RATIO_2_3)
                .setIntentUri(link(title))
                .setInternalProviderId(id)
            title.posterPath?.let { builder.setPosterArtUri(Uri.parse("https://image.tmdb.org/t/p/w342$it")) }
            val added = context.contentResolver.insert(
                TvContractCompat.WatchNextPrograms.CONTENT_URI, builder.build().toContentValues(),
            )
            Log.i(TAG, "home row entry added=${added != null}")
        }
    }

    private fun link(title: RequestedTitle): Uri =
        Uri.parse("aeriotv://request/${if (title.isMovie) "movie" else "tv"}/${title.tmdbId}")

    companion object {
        const val HOME_PREFIX = "ready:"
        private const val CHANNEL = "ready_to_watch"
        private const val TAG = "ReadyNotifier"
    }
}
