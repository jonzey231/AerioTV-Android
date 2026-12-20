package com.aeriotv.android.core.sync.dsync

import com.aeriotv.android.core.media.share.PlexAccountPart
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * The TMDB key at rest (schema section 4.13; hardening 2026-11-13). The
 * manager keeps the server's copy of each category in its state file
 * (aerio_dsync) to merge, compare, and round-trip it, and the tmdbKey
 * category carries the user's key. Before a copy is written there the key
 * is sealed with the device's key ([seal], CredentialCipher, which also
 * encrypts it in the settings store), and a read opens it again ([open]),
 * so every reader sees the server's value and the file never holds it in
 * plain text. A copy whose key cannot be sealed or opened loses its tmdbKey
 * category (or, for the category's own entries, is not kept), so a failure
 * never writes the key in the clear and never sends a sealed value or an
 * empty key to the server. Pure, so the unit test pins it.
 */
object DsyncAtRest {
    /** The categories that carry a secret: the tmdbKey's key and a profile's Plex token. */
    val SECRET = setOf(DsyncKey.TmdbKey, DsyncKey.MediaServers)

    private const val API_KEY = "apiKey"
    private const val DATA = "data"

    /** The tmdbKey data with its key sealed; null when it cannot be. No key or "" is nothing secret. */
    fun sealData(data: JsonObject, seal: (String) -> String?, key: DsyncKey = DsyncKey.TmdbKey): JsonObject? =
        mapSecret(data, seal, key)

    /** The tmdbKey data with its key opened; null when it cannot be. A plain value (an older build's) reads as is. */
    fun openData(data: JsonObject, open: (String) -> String?, key: DsyncKey = DsyncKey.TmdbKey): JsonObject? =
        mapSecret(data, open, key)

    /** A tmdbKey category sub-object ({updatedAt, deviceId, data}) with its key sealed, or null. */
    fun sealCategory(sub: JsonObject, seal: (String) -> String?, key: DsyncKey = DsyncKey.TmdbKey): JsonObject? =
        mapData(sub, seal, key)

    /** A tmdbKey category sub-object with its key opened, or null. */
    fun openCategory(sub: JsonObject, open: (String) -> String?, key: DsyncKey = DsyncKey.TmdbKey): JsonObject? =
        mapData(sub, open, key)

    /** A whole saved bucket with the tmdbKey category's key sealed; the category is left out when it cannot be. */
    fun sealBucket(raw: JsonObject, seal: (String) -> String?): JsonObject = mapBucket(raw, seal)

    /** A whole saved bucket with the tmdbKey category's key opened; the category is left out when it cannot be. */
    fun openBucket(raw: JsonObject, open: (String) -> String?): JsonObject = mapBucket(raw, open)

    private fun mapSecret(data: JsonObject, f: (String) -> String?, key: DsyncKey): JsonObject? {
        if (key != DsyncKey.MediaServers) return mapField(data, API_KEY, f)
        val part = data[PlexAccountPart.PART] as? JsonObject ?: return data
        val mapped = mapField(part, PlexAccountPart.TOKEN, f) ?: return null
        return JsonObject(LinkedHashMap(data).apply { put(PlexAccountPart.PART, mapped) })
    }

    private fun mapField(data: JsonObject, name: String, f: (String) -> String?): JsonObject? {
        val v = (data[name] as? JsonPrimitive)?.takeIf { it.isString }?.content ?: return data
        if (v.isEmpty()) return data
        val out = f(v) ?: return null
        return JsonObject(LinkedHashMap(data).apply { put(name, JsonPrimitive(out)) })
    }

    private fun mapData(sub: JsonObject, f: (String) -> String?, key: DsyncKey): JsonObject? {
        val data = sub[DATA] as? JsonObject ?: return sub
        val mapped = mapSecret(data, f, key) ?: return null
        return JsonObject(LinkedHashMap(sub).apply { put(DATA, mapped) })
    }

    private fun mapBucket(raw: JsonObject, f: (String) -> String?): JsonObject {
        val cats = raw[DsyncV2.CATEGORIES] as? JsonObject ?: return raw
        val newCats = LinkedHashMap(cats)
        for (key in SECRET) {
            val sub = cats[key.suffix] as? JsonObject ?: continue
            val mapped = mapData(sub, f, key)
            if (mapped == null) newCats.remove(key.suffix) else newCats[key.suffix] = mapped
        }
        return JsonObject(LinkedHashMap(raw).apply { put(DsyncV2.CATEGORIES, JsonObject(newCats)) })
    }
}
