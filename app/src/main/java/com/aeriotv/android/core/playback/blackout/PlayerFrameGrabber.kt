package com.aeriotv.android.core.playback.blackout

import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import android.view.PixelCopy
import android.view.SurfaceView
import java.lang.ref.WeakReference
import kotlin.coroutines.resume
import kotlinx.coroutines.suspendCancellableCoroutine

/**
 * Takes a still of what the player is showing right now.
 *
 * The player draws straight into a SurfaceView through the hardware decoder, so
 * the picture is not in any View's bitmap: [PixelCopy] is the supported way to
 * read it back. [PersistentExoWindow] registers its SurfaceView here when it is
 * built and clears it when it is torn down.
 *
 * A grab fails (null) when there is no surface, the view has no size (the window
 * is hidden or a mini player of zero size), or the device refuses the copy. The
 * blackout check treats that as "can't read this picture", never as a blackout.
 */
object PlayerFrameGrabber {
    private var ref: WeakReference<SurfaceView>? = null
    private val mainHandler by lazy { Handler(Looper.getMainLooper()) }

    fun attach(view: SurfaceView) {
        ref = WeakReference(view)
    }

    /** Clears the registration, but only when [view] is still the registered one
     *  (a replacement view may already have attached). */
    fun detach(view: SurfaceView) {
        if (ref?.get() === view) ref = null
    }

    /** True when a grab has a chance of working right now. */
    fun isReady(): Boolean {
        val v = ref?.get() ?: return false
        return v.width > 0 && v.height > 0 && v.holder.surface?.isValid == true
    }

    /**
     * A copy of the current picture, [width] pixels wide and as tall as the
     * view's own shape needs, or null when it cannot be read. Call on any thread.
     */
    suspend fun grab(width: Int): Bitmap? {
        val v = ref?.get() ?: return null
        if (v.width <= 0 || v.height <= 0 || v.holder.surface?.isValid != true) return null
        val height = (width.toLong() * v.height / v.width).toInt().coerceAtLeast(1)
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        return suspendCancellableCoroutine { cont ->
            try {
                PixelCopy.request(v, bitmap, { result ->
                    if (result == PixelCopy.SUCCESS) {
                        if (cont.isActive) cont.resume(bitmap) else bitmap.recycle()
                    } else {
                        bitmap.recycle()
                        if (cont.isActive) cont.resume(null)
                    }
                }, mainHandler)
            } catch (t: Throwable) {
                // IllegalArgumentException when the surface dies mid-request.
                bitmap.recycle()
                if (cont.isActive) cont.resume(null)
            }
            // No recycle on cancellation: a copy into the bitmap may still be in
            // flight. The callback above recycles it when the caller is gone.
        }
    }

    /** Shrinks [bitmap] to [width] x [height] grayscale for comparison. */
    fun toLuma(bitmap: Bitmap, width: Int = LUMA_WIDTH, height: Int = LUMA_HEIGHT): LumaFrame {
        val small = Bitmap.createScaledBitmap(bitmap, width, height, true)
        val px = IntArray(width * height)
        small.getPixels(px, 0, width, 0, 0, width, height)
        if (small !== bitmap) small.recycle()
        val luma = ByteArray(px.size) { i ->
            val p = px[i]
            val r = (p shr 16) and 0xFF
            val g = (p shr 8) and 0xFF
            val b = p and 0xFF
            ((299 * r + 587 * g + 114 * b) / 1000).toByte()
        }
        return LumaFrame(width, height, luma)
    }

    const val LUMA_WIDTH = 96
    const val LUMA_HEIGHT = 54
}
