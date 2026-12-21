package com.aeriotv.android.core.media.requests

import android.content.Context
import androidx.hilt.work.HiltWorker
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import java.util.concurrent.TimeUnit

/** The check while the app is closed. Scheduled only while something is waited for. */
@HiltWorker
class RequestCheckWorker @AssistedInject constructor(
    @Assisted appContext: Context,
    @Assisted params: WorkerParameters,
    private val watcher: RequestWatcher,
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        runCatching { watcher.checkNow() }
        return Result.success()
    }

    companion object {
        private const val NAME = "request_check"

        /**
         * Every 15 minutes while something downloads, else every hour: a film not out yet can be waited
         * for over months. Scheduling the same again keeps the time of the next check.
         */
        fun schedule(context: Context, downloading: Boolean) {
            val request = PeriodicWorkRequestBuilder<RequestCheckWorker>(if (downloading) 15 else 60, TimeUnit.MINUTES)
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .build()
            WorkManager.getInstance(context)
                .enqueueUniquePeriodicWork(NAME, ExistingPeriodicWorkPolicy.UPDATE, request)
        }

        fun cancel(context: Context) {
            WorkManager.getInstance(context).cancelUniqueWork(NAME)
        }
    }
}
