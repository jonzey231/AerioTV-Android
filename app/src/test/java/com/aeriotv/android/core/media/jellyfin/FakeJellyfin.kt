package com.aeriotv.android.core.media.jellyfin

import com.aeriotv.android.core.media.emby.RecordingEmbyTransport
import com.aeriotv.android.core.media.server.ServerKind
import com.aeriotv.android.core.media.server.UserServer
import com.aeriotv.android.core.media.server.UserSignIn

/**
 * The names in the Jellyfin fixtures, and a fake server answering from them. Requests are recorded
 * by the transport the Emby tests use: both servers speak through the same one.
 */
object FakeJellyfin {
    const val BASE = "http://192.168.1.20:8096"
    const val SERVER_ID = "7c1d9e5b3a8f4c2e9b6d0f1a2c3e4b5d"
    val USER = id("a001")
    val MOVIES = id("b001")
    val SHOWS = id("b002")
    val SHOW = id("200")
    val server = UserServer(SERVER_ID, "Home Jellyfin", BASE)
    val signIn = UserSignIn("token-secret", USER, "alex", SERVER_ID)
    val tag = ServerKind.JELLYFIN.tag(SERVER_ID)

    /** Jellyfin ids are 32 hex digits; the fixtures' end in a short number. */
    fun id(short: String) = short.padStart(32, '0')

    /** Answers by the exact path asked for; anything else is unreachable. */
    fun routes(vararg pairs: Pair<String, String>) = RecordingEmbyTransport { sent ->
        pairs.firstOrNull { it.first == path(sent.url) }?.let { RecordingEmbyTransport.ok(it.second) }
    }

    fun answering(body: String) = RecordingEmbyTransport { RecordingEmbyTransport.ok(body) }

    fun path(url: String) = url.removePrefix(BASE).substringBefore('?')

    /** The token an Authorization header carries, null when it has none. */
    fun tokenOf(headers: Map<String, String>) =
        Regex("Token=\"([^\"]*)\"").find(headers["Authorization"].orEmpty())?.groupValues?.get(1)
}
