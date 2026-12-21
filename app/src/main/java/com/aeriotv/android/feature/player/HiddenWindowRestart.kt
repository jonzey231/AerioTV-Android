package com.aeriotv.android.feature.player

import androidx.lifecycle.Lifecycle

/**
 * Tells a real return from the background from the launch itself. A lifecycle observer is sent the
 * events it missed as soon as it is added, so every launch delivers ON_START too; taking that one
 * for a return built the hidden player view twice inside the first frame.
 */
internal class HiddenWindowRestart {
    private var stopped = false

    /** True when the activity window came back while the player was hidden, so its view must be rebuilt. */
    fun needsNewView(event: Lifecycle.Event, hidden: Boolean): Boolean = when (event) {
        Lifecycle.Event.ON_STOP -> {
            stopped = true
            false
        }
        Lifecycle.Event.ON_START -> (stopped && hidden).also { stopped = false }
        else -> false
    }
}
