package com.aeriotv.android.core.media.state

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull

/**
 * Watch state the media server has not taken yet, kept until it can be sent. Only the newest
 * report of each title is kept.
 */
object PendingReports {
    /** Room for a few long seasons marked at once while several servers are away. */
    private const val LIMIT = 500
    private const val MAX_AGE_MS = 30L * 24 * 60 * 60 * 1000

    /** [watched] null is a resume position; otherwise the title was marked watched or unwatched. */
    data class Report(
        val serverId: String,
        val ratingKey: String,
        val positionMs: Long,
        val durationMs: Long,
        val watched: Boolean?,
        val atMs: Long,
    )

    fun add(list: List<Report>, report: Report): List<Report> =
        addAll(list, listOf(report))

    /** [reports] are for different titles, oldest first. */
    fun addAll(list: List<Report>, reports: List<Report>): List<Report> {
        val titles = reports.mapTo(HashSet()) { it.serverId to it.ratingKey }
        return (list.filterNot { (it.serverId to it.ratingKey) in titles } + reports).takeLast(LIMIT)
    }

    fun without(list: List<Report>, serverId: String, ratingKey: String): List<Report> =
        list.filterNot { it.serverId == serverId && it.ratingKey == ratingKey }

    /** The server saw the title after this was recorded, or it is too old to matter. */
    fun isStale(report: Report, serverSeenSec: Long, nowMs: Long): Boolean =
        serverSeenSec * 1000 > report.atMs || nowMs - report.atMs > MAX_AGE_MS

    fun encode(list: List<Report>): String = JsonArray(
        list.map { r ->
            JsonObject(
                mapOf(
                    "server" to JsonPrimitive(r.serverId),
                    "key" to JsonPrimitive(r.ratingKey),
                    "position" to JsonPrimitive(r.positionMs),
                    "duration" to JsonPrimitive(r.durationMs),
                    "watched" to (r.watched?.let(::JsonPrimitive) ?: JsonNull),
                    "at" to JsonPrimitive(r.atMs),
                ),
            )
        },
    ).toString()

    fun decode(text: String?): List<Report> {
        val array = text?.let { runCatching { Json.parseToJsonElement(it) as? JsonArray }.getOrNull() } ?: return emptyList()
        return array.mapNotNull { element ->
            val o = element as? JsonObject ?: return@mapNotNull null
            fun value(name: String) = o[name] as? JsonPrimitive
            Report(
                serverId = value("server")?.contentOrNull ?: return@mapNotNull null,
                ratingKey = value("key")?.contentOrNull ?: return@mapNotNull null,
                positionMs = value("position")?.longOrNull ?: 0,
                durationMs = value("duration")?.longOrNull ?: 0,
                watched = value("watched")?.booleanOrNull,
                atMs = value("at")?.longOrNull ?: return@mapNotNull null,
            )
        }
    }
}
