package com.aeriotv.android.benchmark

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import android.util.Log
import androidx.test.platform.app.InstrumentationRegistry
import java.io.ByteArrayOutputStream
import java.io.File

/**
 * Posters and a playable video for the fake servers, made on the device so nothing binary is
 * checked in. Posters are real PNGs of poster size (the app decodes and scales them like real
 * art); the video is a few seconds of H.264 in MP4, made once with the device's own encoder.
 */
object Media {
    private const val VARIANTS = 48
    private val posters = arrayOfNulls<ByteArray>(VARIANTS)

    fun poster(key: String): ByteArray {
        val v = Math.floorMod(key.hashCode(), VARIANTS)
        posters[v]?.let { return it }
        val bmp = Bitmap.createBitmap(300, 450, Bitmap.Config.ARGB_8888)
        val hue = v * 360f / VARIANTS
        val top = Color.HSVToColor(floatArrayOf(hue, 0.6f, 0.35f))
        val bottom = Color.HSVToColor(floatArrayOf((hue + 40) % 360, 0.7f, 0.85f))
        Canvas(bmp).drawPaint(Paint().apply { shader = LinearGradient(0f, 0f, 0f, 450f, top, bottom, Shader.TileMode.CLAMP) })
        val out = ByteArrayOutputStream()
        bmp.compress(Bitmap.CompressFormat.PNG, 100, out)
        bmp.recycle()
        return out.toByteArray().also { posters[v] = it }
    }

    /** Null when the device has no H.264 encoder; the Play benchmark is then skipped. */
    val video: ByteArray? by lazy {
        runCatching { encode() }.onFailure { Log.e("AerioBenchFake", "no test video", it) }.getOrNull()
    }

    private fun encode(): ByteArray {
        val w = 640
        val h = 360
        val fps = 30
        val frames = fps * 4
        val file = File(InstrumentationRegistry.getInstrumentation().context.cacheDir, "bench-video.mp4")
        if (file.length() > 0) return file.readBytes()
        val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, w, h).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible)
            setInteger(MediaFormat.KEY_BIT_RATE, 1_000_000)
            setInteger(MediaFormat.KEY_FRAME_RATE, fps)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
        }
        val codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
        codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        codec.start()
        val tmp = File(file.parentFile, "bench-video.tmp")
        val muxer = MediaMuxer(tmp.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        var track = -1
        var fed = 0
        val info = MediaCodec.BufferInfo()
        var done = false
        while (!done) {
            if (fed <= frames) {
                val inIndex = codec.dequeueInputBuffer(10_000)
                if (inIndex >= 0) {
                    if (fed == frames) {
                        codec.queueInputBuffer(inIndex, 0, 0, fed * 1_000_000L / fps, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                    } else {
                        val image = codec.getInputImage(inIndex)!!
                        // A moving gradient: luma ramps with the frame, chroma stays mid-grey.
                        val y = image.planes[0]
                        for (row in 0 until h) for (col in 0 until w) {
                            y.buffer.put(row * y.rowStride + col * y.pixelStride, ((col + row + fed * 4) and 0xff).toByte())
                        }
                        for (p in 1..2) {
                            val plane = image.planes[p]
                            for (row in 0 until h / 2) for (col in 0 until w / 2) {
                                plane.buffer.put(row * plane.rowStride + col * plane.pixelStride, 128.toByte())
                            }
                        }
                        codec.queueInputBuffer(inIndex, 0, w * h * 3 / 2, fed * 1_000_000L / fps, 0)
                    }
                    fed++
                }
            }
            val outIndex = codec.dequeueOutputBuffer(info, 10_000)
            when {
                outIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                    track = muxer.addTrack(codec.outputFormat)
                    muxer.start()
                }
                outIndex >= 0 -> {
                    val buf = codec.getOutputBuffer(outIndex)!!
                    if (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0 && info.size > 0 && track >= 0) {
                        muxer.writeSampleData(track, buf, info)
                    }
                    codec.releaseOutputBuffer(outIndex, false)
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) done = true
                }
            }
        }
        codec.stop()
        codec.release()
        muxer.stop()
        muxer.release()
        tmp.renameTo(file)
        return file.readBytes()
    }
}
