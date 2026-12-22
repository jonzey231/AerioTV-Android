package com.aeriotv.android.feature.player

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import com.aeriotv.android.ui.settings.dpadFocusRing
import com.aeriotv.android.ui.settings.rememberIsTvDevice

/**
 * The TV focus ring for a button on a playback failure or notice card
 * (Channel Unavailable, Catch-up Unavailable, Channel Not Available, No Stream
 * Assigned, the connection limit notice, a multiview tile's Retry).
 *
 * A plain Material button shows focus only as a slightly darker fill, which
 * cannot be read from the couch (Streamer 2026-12-13, fixed first on the
 * on-demand Playback Problem card). Every card button uses the same
 * convention as the TV dialogs: a white ring on the focused filled button.
 * TV only, so the touch look does not change. One call per button: the ring
 * remembers its own focus state. Focus order and what takes focus first are
 * not touched here.
 */
@Composable
internal fun Modifier.failureCardFocusRing(): Modifier =
    if (rememberIsTvDevice()) dpadFocusRing(RoundedCornerShape(50), onFilled = true) else this
