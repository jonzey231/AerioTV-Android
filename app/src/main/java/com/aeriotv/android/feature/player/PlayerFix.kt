package com.aeriotv.android.feature.player

import androidx.media3.common.PlaybackException
import androidx.media3.common.MediaItem
import androidx.media3.datasource.HttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import java.util.concurrent.ConcurrentHashMap

/** What a screen that owns a stream asks the player to do after a playback error. */
sealed interface PlayerFix {
    /** Play this address instead, from the same spot. */
    data class Alternate(val url: String) : PlayerFix

    /** Stop and show this line. */
    data class Say(val text: String) : PlayerFix
}

/**
 * Lets the screen that owns a stream decide what an error means for it, keyed by the stream's
 * address. Kept out of VODPlayerScreen's parameters: that composable sits at the verifier limit.
 */
internal object StreamFixes {
    private val handlers = ConcurrentHashMap<String, (errorCode: Int, httpStatus: Int) -> PlayerFix?>()

    fun register(url: String, handler: (errorCode: Int, httpStatus: Int) -> PlayerFix?) {
        handlers[url] = handler
    }

    fun unregister(url: String) {
        handlers.remove(url)
    }

    /**
     * Null when nobody has a fix (the usual error card follows). An empty line means the player
     * was pointed at another address; any other line is for the error card.
     */
    fun handle(url: String, error: PlaybackException, player: ExoPlayer): String? {
        val handler = handlers[url] ?: return null
        val status = generateSequence<Throwable>(error) { it.cause }
            .filterIsInstance<HttpDataSource.InvalidResponseCodeException>().firstOrNull()?.responseCode ?: 0
        return when (val fix = handler(error.errorCode, status)) {
            is PlayerFix.Alternate -> {
                player.setMediaItem(MediaItem.fromUri(fix.url), player.currentPosition.coerceAtLeast(0L))
                player.prepare()
                player.playWhenReady = true
                ""
            }
            is PlayerFix.Say -> fix.text
            null -> null
        }
    }
}
