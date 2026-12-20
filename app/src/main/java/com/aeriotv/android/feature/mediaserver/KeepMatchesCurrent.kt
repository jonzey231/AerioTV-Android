package com.aeriotv.android.feature.mediaserver

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.getValue
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.aeriotv.android.core.media.RECHECK_EVERY_MS
import kotlinx.coroutines.delay

/** Asks for news when the screen opens, when the app comes back to it, and while it stays up. */
@Composable
fun KeepMatchesCurrent(check: () -> Unit) {
    val latest by rememberUpdatedState(check)
    val owner = LocalLifecycleOwner.current
    LaunchedEffect(owner) {
        owner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            while (true) {
                latest()
                delay(RECHECK_EVERY_MS)
            }
        }
    }
}
