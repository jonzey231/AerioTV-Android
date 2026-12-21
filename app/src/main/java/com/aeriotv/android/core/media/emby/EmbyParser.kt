package com.aeriotv.android.core.media.emby

import com.aeriotv.android.core.media.server.MediaBrowserParser
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject

/**
 * Reads Emby answers (see the fixtures' README for where each shape comes from): the shared ones,
 * its chapter markers and Emby Connect. Never throws; null is a body it cannot read.
 */
object EmbyParser : MediaBrowserParser("Emby") {
    const val TICKS_PER_MS = MediaBrowserParser.TICKS_PER_MS

    /** Start and end of the intro in milliseconds, from an item read with its chapters. */
    fun introMarker(body: String): Pair<Long, Long>? {
        val o = root(body) ?: return null
        val chapters = o.objects("Chapters").ifEmpty {
            o.objects("MediaSources").firstOrNull()?.objects("Chapters").orEmpty()
        }
        val from = chapters.firstOrNull { it.str("MarkerType") == "IntroStart" }?.long("StartPositionTicks") ?: return null
        val to = chapters.firstOrNull { it.str("MarkerType") == "IntroEnd" }?.long("StartPositionTicks") ?: return null
        return (from / TICKS_PER_MS to to / TICKS_PER_MS).takeIf { to > from }
    }

    /** Emby Connect's new code (`POST /service/pin`). */
    fun pinCreated(body: String): EmbyPin? {
        val o = root(body) ?: return null
        return EmbyPin(o.str("Pin") ?: return null, o.str("DeviceId") ?: return null)
    }

    /** Whether the code has been entered: true, false, or null once it has expired or on a bad answer. */
    fun pinConfirmed(body: String): Boolean? {
        val o = root(body) ?: return null
        if (o.flag("IsExpired")) return null
        return o.flag("IsConfirmed")
    }

    /** The Emby Connect account behind an entered code (`POST /service/pin/authenticate`). */
    fun pinExchanged(body: String): EmbyConnectAccount? {
        val o = root(body) ?: return null
        return EmbyConnectAccount(o.str("UserId") ?: return null, o.str("AccessToken") ?: return null)
    }

    /** The servers an Emby Connect account can use (`GET /service/servers`), a bare array. */
    fun connectServers(body: String): List<EmbyConnectServer>? =
        (parse(body) as? JsonArray)?.mapNotNull { (it as? JsonObject)?.let(::connectServer) }

    private fun connectServer(o: JsonObject): EmbyConnectServer? {
        val remote = o.str("Url")
        val local = o.str("LocalAddress")
        return EmbyConnectServer(
            id = o.str("SystemId") ?: return null,
            name = o.str("Name") ?: "Emby",
            localAddress = local,
            remoteAddress = remote,
            accessKey = o.str("AccessKey") ?: return null,
        ).takeIf { local != null || remote != null }
    }

    /** The server's own user and token for a Connect account (`GET /Connect/Exchange`). */
    fun connectExchanged(body: String): Pair<String, String>? {
        val o = root(body) ?: return null
        return (o.str("LocalUserId") ?: return null) to (o.str("AccessToken") ?: return null)
    }
}
