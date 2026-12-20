package com.aeriotv.android.core.media.share

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull

/**
 * One AerioTV profile's Plex sign-in as it travels through Dispatcharr Sync, under that profile's
 * own Dispatcharr user. It never goes into the stored shared setup or the Google Drive setup file.
 */
object PlexAccountPart {
    const val PART = "plexAccount"
    const val TOKEN = "token"

    data class Account(
        val token: String,
        val name: String,
        val hasPass: Boolean,
        val serverId: String?,
        val libraries: Set<String>?,
    )

    /** [account] null says this profile signed out. */
    fun encode(account: Account?, changedAt: Long): JsonObject = JsonObject(
        buildMap {
            if (account == null) {
                put("removed", JsonPrimitive(true))
            } else {
                put(TOKEN, JsonPrimitive(account.token))
                put("name", JsonPrimitive(account.name))
                put("hasPass", JsonPrimitive(account.hasPass))
                account.serverId?.let { put("serverId", JsonPrimitive(it)) }
                account.libraries?.let { keys -> put("libraries", JsonArray(keys.sorted().map(::JsonPrimitive))) }
            }
            put("changedAt", JsonPrimitive(changedAt))
        },
    )

    fun of(doc: JsonObject): JsonObject? = doc[PART] as? JsonObject

    fun without(doc: JsonObject): JsonObject = JsonObject(doc - PART)

    fun changedAt(part: JsonObject): Long = (part["changedAt"] as? JsonPrimitive)?.longOrNull ?: 0L

    fun isRemoved(part: JsonObject): Boolean = (part["removed"] as? JsonPrimitive)?.booleanOrNull == true

    /** Null for a sign-out or a part with no token. */
    fun account(part: JsonObject): Account? {
        if (isRemoved(part)) return null
        fun text(name: String) = (part[name] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
        return Account(
            token = text(TOKEN) ?: return null,
            name = text("name").orEmpty(),
            hasPass = (part["hasPass"] as? JsonPrimitive)?.booleanOrNull == true,
            serverId = text("serverId"),
            libraries = (part["libraries"] as? JsonArray)
                ?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }?.toSet(),
        )
    }

    /**
     * Whether what arrived replaces what is here: a newer change, or anything at all on a device
     * where this profile has never signed in or out.
     */
    fun takes(remoteAt: Long, localAt: Long, signedInHere: Boolean): Boolean =
        remoteAt > localAt || (!signedInHere && localAt == 0L)
}
