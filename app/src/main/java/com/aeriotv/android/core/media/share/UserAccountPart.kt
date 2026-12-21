package com.aeriotv.android.core.media.share

import com.aeriotv.android.core.media.server.ServerKind
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull

/**
 * One AerioTV profile's sign-in to a server other than Plex as it travels, `embyAccount` and so on:
 * a part of Dispatcharr Sync's `mediaServerAccounts` category, sealed at rest
 * ([com.aeriotv.android.core.sync.dsync.DsyncAtRest]), and in the Google Drive file only with
 * credential sync. It never goes into the stored shared setup.
 *
 * It holds the token the server returned (never a password), the server's address, and the
 * request server's session when that server was signed in to with this account, so another
 * device asks for the password only once that session ends.
 */
object UserAccountPart {
    /** The part's name for [kind]. Shared with other apps: never change one. */
    fun part(kind: ServerKind): String = "${kind.id}Account"

    const val TOKEN = "token"
    const val SEERR_SESSION = "seerrSession"

    /** The fields nobody else may read. */
    val SECRETS = listOf(TOKEN, "address", SEERR_SESSION)

    /** Every field, for [SharedSetup]'s merge. */
    val FIELDS = setOf(
        TOKEN, "userId", "userName", "serverId", "serverName", "address", "libraries", SEERR_SESSION,
        "removed", "changedAt",
    )

    data class Account(
        val token: String,
        val userId: String,
        val userName: String,
        val serverId: String,
        val serverName: String,
        val address: String,
        val libraries: Set<String>?,
        val seerrSession: String? = null,
    ) {
        /** Never print the token, the address or the session. */
        override fun toString() = "Account(server=$serverId)"
    }

    /** [account] null says this profile signed out. */
    fun encode(account: Account?, changedAt: Long): JsonObject = JsonObject(
        buildMap {
            if (account == null) {
                put("removed", JsonPrimitive(true))
            } else {
                put(TOKEN, JsonPrimitive(account.token))
                put("userId", JsonPrimitive(account.userId))
                put("userName", JsonPrimitive(account.userName))
                put("serverId", JsonPrimitive(account.serverId))
                put("serverName", JsonPrimitive(account.serverName))
                put("address", JsonPrimitive(account.address))
                account.libraries?.let { keys -> put("libraries", JsonArray(keys.sorted().map(::JsonPrimitive))) }
                account.seerrSession?.let { put(SEERR_SESSION, JsonPrimitive(it)) }
            }
            put("changedAt", JsonPrimitive(changedAt))
        },
    )

    fun of(doc: JsonObject, kind: ServerKind): JsonObject? = doc[part(kind)] as? JsonObject

    fun changedAt(part: JsonObject): Long = (part["changedAt"] as? JsonPrimitive)?.longOrNull ?: 0L

    fun isRemoved(part: JsonObject): Boolean = (part["removed"] as? JsonPrimitive)?.booleanOrNull == true

    /** Null for a sign-out, or a part missing what a sign-in needs. */
    fun account(part: JsonObject, kind: ServerKind): Account? {
        if (isRemoved(part)) return null
        fun text(name: String) = (part[name] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
        return Account(
            token = text(TOKEN) ?: return null,
            userId = text("userId") ?: return null,
            userName = text("userName").orEmpty(),
            serverId = text("serverId") ?: return null,
            serverName = text("serverName") ?: kind.label,
            address = text("address") ?: return null,
            libraries = (part["libraries"] as? JsonArray)
                ?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }?.toSet(),
            seerrSession = text(SEERR_SESSION),
        )
    }
}
