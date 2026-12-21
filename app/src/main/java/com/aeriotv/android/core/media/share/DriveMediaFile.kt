package com.aeriotv.android.core.media.share

import com.aeriotv.android.core.media.server.ServerKind
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull

/**
 * The Drive file's body: the shared setup and, with credential sync, the Plex sign-in. Fields at
 * the top this version does not know ([extra]) are written back as they came. Other servers'
 * sign-ins are in [DriveAccountsFile], which apps from before them never open or rewrite.
 */
data class DriveMediaFile(
    val data: JsonObject,
    val signIn: SignIn?,
    val extra: JsonObject = JsonObject(emptyMap()),
) {
    data class SignIn(val token: String, val accountName: String, val hasPass: Boolean) {
        /** Never print the token. */
        override fun toString() = "SignIn(...)"
    }

    companion object {
        private const val PLEX = "plexSignIn"
        private val KNOWN = setOf("v", "data", PLEX)

        fun encode(file: DriveMediaFile): String = JsonObject(
            buildMap {
                putAll(file.extra.filterKeys { it !in KNOWN })
                put("v", JsonPrimitive(1))
                put("data", file.data)
                file.signIn?.let {
                    put(
                        PLEX,
                        JsonObject(
                            mapOf(
                                "token" to JsonPrimitive(it.token),
                                "accountName" to JsonPrimitive(it.accountName),
                                "hasPass" to JsonPrimitive(it.hasPass),
                            ),
                        ),
                    )
                }
            },
        ).toString()

        /** Null for a missing or unreadable body, which is then replaced by this device's. */
        fun decode(body: String?): DriveMediaFile? {
            val root = body?.let { runCatching { Json.parseToJsonElement(it) as? JsonObject }.getOrNull() } ?: return null
            val data = root["data"] as? JsonObject ?: return null
            val signIn = (root[PLEX] as? JsonObject)?.let { o ->
                val token = (o["token"] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() } ?: return@let null
                SignIn(
                    token,
                    (o["accountName"] as? JsonPrimitive)?.contentOrNull.orEmpty(),
                    (o["hasPass"] as? JsonPrimitive)?.booleanOrNull == true,
                )
            }
            return DriveMediaFile(data, signIn, JsonObject(root.filterKeys { it !in KNOWN }))
        }
    }
}

/**
 * The Drive file of sign-ins to servers other than Plex, `media_server_accounts.v1.json`, written
 * only with credential sync on: `embySignIn` and so on, each the fields of the synced account part
 * ([UserAccountPart]) without its time. Top-level fields this version does not know are written back
 * as they came.
 */
data class DriveAccountsFile(
    val accounts: Map<ServerKind, UserAccountPart.Account>,
    val extra: JsonObject = JsonObject(emptyMap()),
) {
    companion object {
        const val FILE = "media_server_accounts.v1.json"
        /** Shared with other apps: never change one. */
        private fun field(kind: ServerKind) = "${kind.id}SignIn"
        private val KNOWN = ServerKind.USER_KINDS.map(::field).toSet() + "v"

        fun encode(file: DriveAccountsFile): String = JsonObject(
            buildMap {
                putAll(file.extra.filterKeys { it !in KNOWN })
                put("v", JsonPrimitive(1))
                file.accounts.forEach { (kind, it) -> put(field(kind), JsonObject(UserAccountPart.encode(it, 0L) - "changedAt")) }
            },
        ).toString()

        /** Null for a missing or unreadable body. */
        fun decode(body: String?): DriveAccountsFile? {
            val root = body?.let { runCatching { Json.parseToJsonElement(it) as? JsonObject }.getOrNull() } ?: return null
            val accounts = buildMap {
                ServerKind.USER_KINDS.forEach { kind ->
                    (root[field(kind)] as? JsonObject)?.let { UserAccountPart.account(it, kind) }?.let { put(kind, it) }
                }
            }
            return DriveAccountsFile(accounts, JsonObject(root.filterKeys { it !in KNOWN }))
        }
    }
}
