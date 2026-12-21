package com.aeriotv.android.core.media.server

import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/** The titles being played on one server, each with its play session id. Thread-safe. */
class ServerPlays {
    class Play(val id: String) {
        @Volatile var started = false
        @Volatile var transcoding = false
    }

    private val byKey = ConcurrentHashMap<String, Play>()

    fun of(ratingKey: String): Play = byKey.computeIfAbsent(ratingKey) { Play(UUID.randomUUID().toString().replace("-", "")) }

    /** The play session of [ratingKey] when there is one; never makes one. */
    fun open(ratingKey: String): Play? = byKey[ratingKey]

    fun end(ratingKey: String) {
        byKey.remove(ratingKey)
    }

    fun clear() = byKey.clear()
}
