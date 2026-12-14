package com.aeriotv.android.core.network

import android.util.Log
import java.util.concurrent.ConcurrentHashMap

/**
 * Remembers that /proxy/ts/status refuses a key, so the player stops asking. Dispatcharr allows
 * that endpoint to admins only; for any other account every read was a 401/403, a key check and a
 * "enter a new key" warning, every 12 s for as long as a channel played (measured 2026-12-14).
 *
 * The memory is per playlist and key, so a new key asks again. It lasts until the app restarts.
 */
object RefusedStatusGate {
    private val refusals = ConcurrentHashMap<String, Int>()

    fun isRefused(playlistId: String, apiKey: String): Boolean =
        (refusals[slot(playlistId, apiKey)] ?: 0) >= REFUSALS_TO_STOP

    fun noteAnswered(playlistId: String, apiKey: String) {
        refusals.remove(slot(playlistId, apiKey))
    }

    /** Counts only a refusal of the endpoint: a rejected key is the key recovery's business. */
    fun noteFailure(playlistId: String, apiKey: String, error: Throwable) {
        if (error !is DispatcharrError.Unauthorized || error is DispatcharrError.KeyRejected) return
        val count = refusals.merge(slot(playlistId, apiKey), 1, Int::plus)
        if (count == REFUSALS_TO_STOP) {
            // Guarded: plain unit tests have no Android logger.
            runCatching { Log.i("RefusedStatusGate", "channel status is not available to this account; no longer asking") }
        }
    }

    private fun slot(playlistId: String, apiKey: String) = "$playlistId|$apiKey"

    /** More than one, so a single refusal from a proxy hiccup does not switch the feature off. */
    private const val REFUSALS_TO_STOP = 3
}
