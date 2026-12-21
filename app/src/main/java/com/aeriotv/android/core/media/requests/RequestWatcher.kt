package com.aeriotv.android.core.media.requests

import com.aeriotv.android.core.media.MediaScope
import android.content.Context
import android.content.pm.PackageManager
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import com.aeriotv.android.core.media.seerr.SeerrRepository
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Decides when to look at the requests: when the app comes to the front, after a request is made,
 * every few minutes while something is waited for, and from a background job in between. With
 * nothing waiting there is no repeat check, and with no request server there is none at all.
 */
@Singleton
class RequestWatcher internal constructor(
    private val context: Context,
    private val repository: RequestRepository,
    private val seerr: SeerrRepository,
    private val store: RequestStore,
    private val notifier: ReadyNotifier,
    private val scope: CoroutineScope,
    private val clock: () -> Long,
    private val appLifecycle: () -> Lifecycle,
) {
    @Inject constructor(
        @ApplicationContext context: Context,
        repository: RequestRepository,
        seerr: SeerrRepository,
        store: RequestStore,
        notifier: ReadyNotifier,
    ) : this(
        context, repository, seerr, store, notifier,
        CoroutineScope(SupervisorJob() + Dispatchers.IO),
        System::currentTimeMillis,
        { ProcessLifecycleOwner.get().lifecycle },
    )

    private val foreground = MutableStateFlow(false)
    private var started = false

    private val _banner = MutableStateFlow<String?>(null)
    /** A TV shows this over whatever is on screen, without taking focus. */
    val banner = _banner.asStateFlow()

    /** Call once, on the main thread. */
    fun start() {
        if (started) return
        started = true
        appLifecycle().addObserver(object : DefaultLifecycleObserver {
            override fun onStart(owner: LifecycleOwner) { foreground.value = true }
            override fun onStop(owner: LifecycleOwner) { foreground.value = false }
        })
        scope.launch {
            var wasConnected = false
            var first = true
            // With the profile beside it: another profile's requests on the same server are other requests.
            val server = combine(seerr.store.setup, MediaScope.changes) { setup, profile -> setup?.let { it.baseUrl to profile } }.distinctUntilChanged()
            combine(foreground, server, seerr.requested) { front, url, asked -> Triple(front, url, asked) }
                .collectLatest { (front, url, _) ->
                    if (url == null) {
                        if (wasConnected) disconnected()
                        wasConnected = false
                        return@collectLatest
                    }
                    wasConnected = true
                    if (!front) return@collectLatest
                    // Out of the way of the launch work.
                    if (first) delay(START_DELAY_MS)
                    first = false
                    do {
                        checkNow()
                        delay(if (repository.downloading()) STALE_MS else REPEAT_MS)
                    } while (repository.waiting())
                }
        }
    }

    /** A tab was opened: look again if the last answer is not fresh. */
    fun checkIfStale() {
        if (clock() - repository.checkedAtMs < STALE_MS) return
        scope.launch { checkNow() }
    }

    suspend fun checkNow() {
        if (seerr.store.setup.first() == null) return
        val newly = runCatching { repository.check() }.getOrDefault(emptyList())
        val tell = store.notify.first()
        notifier.syncHome(if (tell) repository.board.first().ready else emptyList())
        if (tell) {
            notifier.notify(newly)
            announce(newly)
        }
        background(if (tell && repository.waiting()) (if (repository.downloading()) Background.OFTEN else Background.HOURLY) else Background.OFF)
    }

    private enum class Background { OFF, HOURLY, OFTEN }

    /** What the background check was last set to; null until this process has set it. */
    private var background: Background? = null

    /** The system stores each change, so it is told only when there is one. */
    @Synchronized
    private fun background(wanted: Background) {
        if (background == wanted) return
        background = wanted
        if (wanted == Background.OFF) RequestCheckWorker.cancel(context)
        else RequestCheckWorker.schedule(context, downloading = wanted == Background.OFTEN)
    }

    suspend fun dismiss(key: String) {
        repository.dismiss(key)
        notifier.syncHome(if (store.notify.first()) repository.board.first().ready else emptyList())
    }

    fun setNotify(on: Boolean) {
        scope.launch {
            store.setNotify(on)
            checkNow()
        }
    }

    private suspend fun disconnected() {
        repository.forget()
        notifier.syncHome(emptyList())
        RequestCheckWorker.cancel(context)
    }

    private fun announce(newly: List<RequestedTitle>) {
        if (newly.isEmpty() || !foreground.value) return
        if (!context.packageManager.hasSystemFeature(PackageManager.FEATURE_LEANBACK)) return
        val text = if (newly.size == 1) "${newly.first().title} is ready to watch"
        else "${newly.size} requests are ready to watch"
        _banner.value = text
        scope.launch {
            delay(BANNER_MS)
            _banner.compareAndSet(text, null)
        }
    }

    private companion object {
        const val START_DELAY_MS = 12_000L
        const val REPEAT_MS = 3 * 60_000L
        const val STALE_MS = 60_000L
        const val BANNER_MS = 8_000L
    }
}
