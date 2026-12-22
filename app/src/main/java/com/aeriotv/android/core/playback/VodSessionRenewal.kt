package com.aeriotv.android.core.playback

import android.net.Uri
import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.TransferListener
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import kotlin.random.Random

/**
 * Moves a movie stuck at a [VodDeadSpot] to a new Dispatcharr session.
 *
 * Dispatcharr keeps the provider address it was redirected to for the life of
 * a session, so every reopen on that session asks the same provider server for
 * the part it will not send. A new session follows the provider's redirect
 * again and may land elsewhere. The ID must be new: the address without one
 * hands back the viewer's previous session.
 *
 * A server that refuses the extra session (stream limit, no provider slot)
 * gets the old address in the same open, so a refusal never reaches the
 * player. This sits under StreamGate, which would otherwise pause the server.
 */
@OptIn(UnstableApi::class)
class VodSessionRenewal(
    private val spot: VodDeadSpot,
    private val newId: () -> String = { "vod_${System.currentTimeMillis()}_${Random.nextInt(1_000, 10_000)}" },
    private val log: (String) -> Unit = { Log.w("AerioTrace", it) },
) {
    /** The player's address to the one its session moved to. */
    private val moved = ConcurrentHashMap<String, String>()

    fun wrap(base: DataSource.Factory): DataSource.Factory =
        DataSource.Factory { Source(base.createDataSource()) }

    private inner class Source(private val upstream: DataSource) : DataSource {
        override fun open(dataSpec: DataSpec): Long {
            val original = dataSpec.uri.toString()
            spot.onOpen(original, dataSpec.position)
            val current = moved[original] ?: original
            val fresh = if (spot.takeRenewal()) renewed(current, newId()) else null
            if (fresh != null) {
                log("[RECOVER] same spot failed again; new server session at @${dataSpec.position}")
                try {
                    val length = watched { upstream.open(dataSpec.at(fresh)) }
                    moved[original] = fresh
                    return length
                } catch (e: HttpDataSource.InvalidResponseCodeException) {
                    log("[RECOVER] new server session refused (${e.responseCode}); staying on the old one")
                    runCatching { upstream.close() }
                }
            }
            return watched { upstream.open(dataSpec.at(current)) }
        }

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            val read = watched { upstream.read(buffer, offset, length) }
            if (read != C.RESULT_END_OF_INPUT && read > 0) spot.onBytes(read)
            return read
        }

        override fun addTransferListener(transferListener: TransferListener) =
            upstream.addTransferListener(transferListener)
        override fun getUri(): Uri? = upstream.uri
        override fun getResponseHeaders(): Map<String, List<String>> = upstream.responseHeaders
        override fun close() = upstream.close()

        private fun DataSpec.at(url: String): DataSpec =
            if (url == uri.toString()) this else withUri(Uri.parse(url))
    }

    private inline fun <T> watched(block: () -> T): T = try {
        block()
    } catch (e: IOException) {
        if (isServerSilence(e)) spot.onSilence()
        throw e
    }

    companion object {
        private val SESSION = Regex("(/proxy/vod/(?:movie|episode)/[^/?]+/)vod_\\d+_\\d+")

        /** [url] on session [id], or null when it is not a Dispatcharr session address. */
        internal fun renewed(url: String, id: String): String? =
            if (SESSION.containsMatchIn(url)) SESSION.replace(url) { it.groupValues[1] + id } else null

        /** Silence after connecting. A connect timeout means the server or the
         *  network is gone, which no other part of the file would cure. */
        internal fun isServerSilence(error: Throwable?): Boolean =
            VodStallGuard.isSilence(error) &&
                generateSequence(error) { it.cause }.take(8)
                    .none { it.message?.contains("connect", ignoreCase = true) == true }
    }
}
