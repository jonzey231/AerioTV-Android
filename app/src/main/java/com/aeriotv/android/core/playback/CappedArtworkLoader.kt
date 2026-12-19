package com.aeriotv.android.core.playback

import android.graphics.Bitmap
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.util.BitmapLoader
import androidx.media3.common.util.UnstableApi
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.MoreExecutors

/**
 * Scales the media session's artwork down so its longest side is at most
 * [maxSide] pixels.
 *
 * On Android TV the Cast Connect receiver reads the session's metadata every
 * few seconds while a channel plays, and every read unparcels the artwork
 * Bitmap again. A full-size channel logo made that about half of everything
 * the app allocated during playback (heapprofd on a Chromecast HD), which
 * kept the garbage collector busy for nothing. Only the TV session uses this;
 * a phone's notification keeps full-size artwork.
 */
@OptIn(UnstableApi::class)
internal class CappedArtworkLoader(
    private val delegate: BitmapLoader,
    private val maxSide: Int = TV_MAX_SIDE,
) : BitmapLoader {
    override fun supportsMimeType(mimeType: String) = delegate.supportsMimeType(mimeType)

    override fun decodeBitmap(data: ByteArray): ListenableFuture<Bitmap> =
        Futures.transform(delegate.decodeBitmap(data), ::cap, MoreExecutors.directExecutor())

    override fun loadBitmap(uri: Uri): ListenableFuture<Bitmap> =
        Futures.transform(delegate.loadBitmap(uri), ::cap, MoreExecutors.directExecutor())

    private fun cap(src: Bitmap): Bitmap {
        val (w, h) = cappedSize(src.width, src.height, maxSide) ?: return src
        return Bitmap.createScaledBitmap(src, w, h, true)
    }

    companion object {
        /** Big enough for the TV's now-playing card, a fraction of a full logo's bytes. */
        const val TV_MAX_SIDE = 256

        /**
         * The size to scale a [width] x [height] image to so its longest side is
         * at most [maxSide], keeping the aspect ratio; null when it already fits.
         */
        fun cappedSize(width: Int, height: Int, maxSide: Int): Pair<Int, Int>? {
            if (width <= 0 || height <= 0) return null
            val longest = maxOf(width, height)
            if (longest <= maxSide) return null
            val scale = maxSide.toDouble() / longest
            val w = (width * scale).toInt().coerceIn(1, maxSide)
            val h = (height * scale).toInt().coerceIn(1, maxSide)
            return w to h
        }
    }
}
