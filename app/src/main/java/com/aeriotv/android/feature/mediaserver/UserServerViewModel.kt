package com.aeriotv.android.feature.mediaserver

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.aeriotv.android.core.media.MediaServerStore
import com.aeriotv.android.core.media.seerr.SeerrRepository
import com.aeriotv.android.core.media.server.ServerKind
import com.aeriotv.android.core.media.server.ServerLibrary
import com.aeriotv.android.core.media.server.UserServerSetup
import com.aeriotv.android.core.media.share.MediaServerShare
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** What a server's settings section draws. [S] is that server's own sign-in steps. */
data class UserServerUi<S>(
    val step: S,
    val busy: Boolean = false,
    val error: String? = null,
    val libraries: List<ServerLibrary> = emptyList(),
    /** The libraries are being read, which is not a sign-in step. */
    val reading: Boolean = false,
)

/**
 * What the settings of every server with its own users share: the account signed in to, its
 * libraries, signing out, and the running of one sign-in step at a time. How to sign in is each
 * server's own.
 */
abstract class UserServerViewModel<S>(
    private val kind: ServerKind,
    private val idle: S,
    private val store: MediaServerStore,
    protected val share: MediaServerShare,
    private val seerr: SeerrRepository,
) : ViewModel() {
    protected val state = MutableStateFlow(UserServerUi(idle))
    val ui: StateFlow<UserServerUi<S>> = state.asStateFlow()

    val setup: StateFlow<UserServerSetup?> = store.account(kind).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    protected var job: Job? = null
    private var reading: Job? = null
    private val choosing = Mutex()

    /** The signed-in server's libraries; null when it did not answer or refused. */
    protected abstract suspend fun readLibraries(): List<ServerLibrary>?

    /** Whether the server at [address] answers at all, signed in or not. */
    protected abstract suspend fun answers(address: String): Boolean

    protected abstract suspend fun forgetSignIn()

    protected fun finish() {
        state.update { UserServerUi(idle) }
        // Not the sign-in's job: leaving the page must not stop this half way.
        viewModelScope.launch {
            // Other devices pick the sign-in up, and what they shared that waited for it is taken.
            share.serverChanged(kind)
            share.applyWaiting(kind)
            refresh()
        }
    }

    open fun cancel() {
        job?.cancel()
        state.update { UserServerUi(idle, libraries = it.libraries) }
    }

    fun signOut() {
        job?.cancel()
        reading?.cancel()
        state.update { it.copy(busy = true, reading = false, error = null) }
        // Not the sign-in's job: leaving the page must not stop a sign-out half way.
        viewModelScope.launch {
            // The request server signed in with this account goes too.
            if (seerr.store.setup.first()?.serverKind == kind.label) {
                share.seerrRemoved()
                seerr.disconnect()
            }
            share.serverRemoved(kind)
            forgetSignIn()
            state.update { UserServerUi(idle) }
        }
    }

    /** Reads the server's libraries for the choice below the sign-in; nothing when signed out. */
    fun refresh() {
        reading?.cancel()
        reading = viewModelScope.launch {
            val address = store.account(kind).first()?.server?.address ?: return@launch
            state.update { it.copy(reading = true, error = if (it.step == idle) null else it.error) }
            val libraries = readLibraries()
            val error = when {
                libraries != null -> null
                answers(address) -> "${kind.label} answered, but did not accept this sign-in. Choose Change Server to sign in again."
                else -> "The ${kind.label} server cannot be reached right now."
            }
            state.update {
                it.copy(
                    libraries = libraries ?: it.libraries, reading = false,
                    // A sign-in started meanwhile has its own message.
                    error = if (it.step == idle) error else it.error,
                )
            }
        }
    }

    /** One change at a time, each on what the last one stored: two quick presses both count. */
    fun toggleLibrary(key: String) = viewModelScope.launch {
        choosing.withLock {
            val all = state.value.libraries.map { it.key }.toSet()
            val current = store.account(kind).first()?.libraryKeys ?: all
            val next = if (key in current) current - key else current + key
            // The library reads the new choice from the setup; all chosen is stored as "all".
            store.setLibraries(kind, next.takeUnless { it == all })
            share.serverChanged(kind)
        }
    }

    protected fun show(step: S) {
        job?.cancel()
        state.update { it.copy(step = step, busy = false, error = null) }
    }

    protected fun fail(message: String) {
        state.update { it.copy(busy = false, error = message) }
    }

    protected fun run(step: S? = null, busy: Boolean = false, block: suspend () -> Unit) {
        job?.cancel()
        state.update { it.copy(step = step ?: it.step, busy = busy, error = null) }
        job = viewModelScope.launch { block() }
    }

    override fun onCleared() {
        job?.cancel()
    }
}
