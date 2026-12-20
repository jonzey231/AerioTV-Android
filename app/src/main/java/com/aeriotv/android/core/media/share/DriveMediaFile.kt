package com.aeriotv.android.core.media.share

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull

/** The Drive file's body: the shared setup and, with credential sync, the Plex sign-in. */
data class DriveMediaFile(val data: JsonObject, val signIn: SignIn?) {
    data class SignIn(val token: String, val accountName: String, val hasPass: Boolean) {
        /** Never print the token. */
        override fun toString() = "SignIn(...)"
    }

    companion object {
        fun encode(file: DriveMediaFile): String = JsonObject(
            buildMap {
                put("v", JsonPrimitive(1))
                put("data", file.data)
                file.signIn?.let {
                    put(
                        "plexSignIn",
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
            val signIn = (root["plexSignIn"] as? JsonObject)?.let { o ->
                val token = (o["token"] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() } ?: return@let null
                SignIn(
                    token,
                    (o["accountName"] as? JsonPrimitive)?.contentOrNull.orEmpty(),
                    (o["hasPass"] as? JsonPrimitive)?.booleanOrNull == true,
                )
            }
            return DriveMediaFile(data, signIn)
        }
    }
}
