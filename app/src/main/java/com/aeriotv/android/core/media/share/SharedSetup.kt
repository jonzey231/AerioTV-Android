package com.aeriotv.android.core.media.share

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull

/**
 * The media server setup that travels between devices: the `mediaServers` category of Dispatcharr
 * Sync and its Google Drive file. No sign-ins and nothing platform-specific: Dispatcharr Sync adds a
 * profile's Plex sign-in beside it ([PlexAccountPart]), which is never stored here. Each part carries the
 * time it was last changed, so the newest change wins part by part and a disconnect stays
 * disconnected. Fields this version does not know are kept.
 */
object SharedSetup {
    const val PLEX = "plex"
    const val SEERR = "seerr"
    const val NOTIFY = "notifyReady"
    const val PLAYLIST_WATCH = "playlistWatch"
    const val PER_PROFILE = "perProfile"

    private const val CHANGED = "changedAt"
    private const val REMOVED = "removed"
    private val KNOWN = mapOf(
        PLEX to setOf("serverId", "serverName", "libraries", REMOVED, CHANGED),
        SEERR to setOf("url", REMOVED, CHANGED),
        NOTIFY to setOf("on", CHANGED),
        PLAYLIST_WATCH to setOf("on", CHANGED),
        PER_PROFILE to setOf("on", CHANGED),
        PlexAccountPart.PART to setOf(PlexAccountPart.TOKEN, "name", "hasPass", "serverId", "libraries", REMOVED, CHANGED),
    )

    data class Plex(val serverId: String, val serverName: String, val libraries: Set<String>?)

    fun plex(value: Plex, changedAt: Long): JsonObject = entry(
        changedAt,
        "serverId" to JsonPrimitive(value.serverId),
        "serverName" to JsonPrimitive(value.serverName),
        "libraries" to value.libraries?.let { keys -> JsonArray(keys.sorted().map(::JsonPrimitive)) },
    )

    fun seerr(url: String, changedAt: Long): JsonObject = entry(changedAt, "url" to JsonPrimitive(url))

    fun flag(on: Boolean, changedAt: Long): JsonObject = entry(changedAt, "on" to JsonPrimitive(on))

    fun removed(changedAt: Long): JsonObject = entry(changedAt, REMOVED to JsonPrimitive(true))

    private fun entry(changedAt: Long, vararg fields: Pair<String, JsonElement?>): JsonObject = JsonObject(
        buildMap {
            fields.forEach { (name, value) -> if (value != null) put(name, value) }
            put(CHANGED, JsonPrimitive(changedAt))
        },
    )

    fun with(doc: JsonObject, part: String, value: JsonObject): JsonObject =
        merge(doc, JsonObject(mapOf(part to value)))

    /** The newer change of each part. The order of the two documents does not matter. */
    fun merge(a: JsonObject, b: JsonObject): JsonObject = JsonObject(
        (a.keys + b.keys).associateWith { name ->
            val left = a[name]
            val right = b[name]
            when {
                left == null -> right!!
                right == null -> left
                left !is JsonObject || right !is JsonObject -> newer(left, right)
                else -> {
                    val winner = newer(left, right) as JsonObject
                    val loser = if (winner === left) right else left
                    // Unknown fields survive; a known field the winner lacks is gone.
                    JsonObject(loser.filterKeys { it !in KNOWN[name].orEmpty() } + winner)
                }
            }
        },
    )

    private fun newer(left: JsonElement, right: JsonElement): JsonElement {
        val l = changedAt(left)
        val r = changedAt(right)
        return when {
            l != r -> if (l > r) left else right
            else -> if (left.toString() >= right.toString()) left else right
        }
    }

    private fun changedAt(e: JsonElement?): Long = ((e as? JsonObject)?.get(CHANGED) as? JsonPrimitive)?.longOrNull ?: 0L

    fun isRemoved(doc: JsonObject, part: String): Boolean =
        ((doc[part] as? JsonObject)?.get(REMOVED) as? JsonPrimitive)?.booleanOrNull == true

    fun plexOf(doc: JsonObject): Plex? {
        if (isRemoved(doc, PLEX)) return null
        val o = doc[PLEX] as? JsonObject ?: return null
        val id = o.text("serverId") ?: return null
        val libraries = (o["libraries"] as? JsonArray)
            ?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }?.toSet()
        return Plex(id, o.text("serverName").orEmpty(), libraries)
    }

    fun seerrUrl(doc: JsonObject): String? =
        if (isRemoved(doc, SEERR)) null else (doc[SEERR] as? JsonObject)?.text("url")

    fun flagOf(doc: JsonObject, part: String): Boolean? =
        ((doc[part] as? JsonObject)?.get("on") as? JsonPrimitive)?.booleanOrNull

    private fun JsonObject.text(name: String): String? =
        (this[name] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
}
