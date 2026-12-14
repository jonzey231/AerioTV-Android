package com.aeriotv.android.feature.player

import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester

/**
 * Focuses on the first frame the target exists, in place of a fixed 100 ms wait, so the remote
 * lands sooner after the controls change. The plain requestFocus() only logs a warning when the
 * node is not attached yet, so this uses the overload that reports success and retries frame by
 * frame. After [MAX_FOCUS_FRAMES] it gives up, as a single early request did before.
 */
internal suspend fun FocusRequester.requestFocusWhenAttached() {
    repeat(MAX_FOCUS_FRAMES) {
        withFrameNanos { }
        if (runCatching { requestFocus(FocusDirection.Enter) }.getOrDefault(false)) return
    }
}

private const val MAX_FOCUS_FRAMES = 12
