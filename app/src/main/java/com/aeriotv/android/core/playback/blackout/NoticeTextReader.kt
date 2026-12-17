package com.aeriotv.android.core.playback.blackout

import android.graphics.Bitmap
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import kotlin.coroutines.resume
import kotlinx.coroutines.suspendCancellableCoroutine

/**
 * Reads the words off a still picture, on the device (the text model ships inside
 * the app, so it needs neither Play Services nor a network). Used only on a frame
 * [BlackoutJudge.isStill] found frozen; see [BlackoutText] for what the words mean.
 *
 * Any failure (a device without the native library, a refused image) reads as "no
 * words", which the judge treats as nothing to go on, never as a blackout.
 */
object NoticeTextReader {
    private val recognizer by lazy {
        TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
    }

    suspend fun read(bitmap: Bitmap): String? = try {
        suspendCancellableCoroutine { cont ->
            recognizer.process(InputImage.fromBitmap(bitmap, 0))
                .addOnSuccessListener { if (cont.isActive) cont.resume(it.text) }
                .addOnFailureListener { if (cont.isActive) cont.resume(null) }
        }
    } catch (t: Throwable) {
        null
    }
}
