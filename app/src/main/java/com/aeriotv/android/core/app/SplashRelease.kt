package com.aeriotv.android.core.app

import android.util.Log
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Ends the launch splash ([com.aeriotv.android.feature.splash.SplashGate]) as soon as there is
 * something to look at, instead of after a fixed 2.8 s: the guide's (or the channel list's) first
 * rows, or any screen that is not the guide (welcome, player, PIN pad, profile picker, another
 * default tab). The splash keeps its 2.8 s timer as the longest it can stay up.
 *
 * Process-wide: once released, a later activity start in the same process shows no splash, since
 * the guide it would wait for is already built.
 */
object SplashRelease {
    private val _released = MutableStateFlow(false)
    val released: StateFlow<Boolean> = _released.asStateFlow()

    fun release(reason: String) {
        if (_released.compareAndSet(expect = false, update = true)) {
            Log.i("AerioTV", "[SPLASH] released: $reason")
        }
    }
}

/** Releases the splash once this is composed. */
@Composable
fun ReleaseSplash(reason: String) {
    LaunchedEffect(Unit) { SplashRelease.release(reason) }
}
