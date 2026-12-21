package com.aeriotv.android.core.media.shared

import com.aeriotv.android.core.media.server.ServerKind
import com.aeriotv.android.core.media.share.SharedSetup
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The synced-setup cases shared with Apple and Roku, run through [SharedSetup]: what is read from one
 * document, how two devices' documents merge (in both orders), and malformed or future documents that
 * must never break this app.
 */
class SharedSyncCasesTest {
    /** Cases Android does not agree with yet, each with the reason. Empty means full agreement. */
    private val knownDifferences = emptyMap<String, String>()

    private val file = SharedCases.load("sync-cases.json")

    @Test
    fun readsGiveTheExpectedSetup() = runGroup("reads") { case -> check(case["doc"] as JsonObject, case) }

    @Test
    fun malformedAndFutureDocumentsAreRead() = runGroup("tolerance") { case -> check(case["doc"] as JsonObject, case) }

    @Test
    fun mergesKeepTheNewerPartWhicheverWayRound() = runGroup("merges") { case ->
        val a = case["a"] as JsonObject
        val b = case["b"] as JsonObject
        val ab = SharedSetup.merge(a, b)
        val ba = SharedSetup.merge(b, a)
        listOfNotNull(
            "a+b and b+a differ: $ab vs $ba".takeIf { ab != ba },
        ) + check(ab, case)
    }

    /** Another server's setup part and the request server's sign-in kind; a case with `a` and `b` is merged first, both ways round. */
    @Test
    fun embyCasesReadTheEmbySetup() = serverCases(ServerKind.EMBY)

    @Test
    fun jellyfinCasesReadTheJellyfinSetup() = serverCases(ServerKind.JELLYFIN)

    private fun serverCases(kind: ServerKind) = runGroup(kind.id) { case ->
        val doc = case["doc"] as? JsonObject
        if (doc != null) return@runGroup checkServer(kind, doc, case)
        val a = case["a"] as JsonObject
        val b = case["b"] as JsonObject
        val ab = SharedSetup.merge(a, b)
        listOfNotNull("a+b and b+a differ".takeIf { ab != SharedSetup.merge(b, a) }) + checkServer(kind, ab, case)
    }

    private fun checkServer(kind: ServerKind, doc: JsonObject, case: JsonObject): List<String> {
        val server = SharedSetup.serverOf(doc, kind)
        val actual = mapOf(
            "${kind.id}ServerId" to server?.serverId,
            "${kind.id}ServerName" to server?.serverName,
            "${kind.id}Libraries" to server?.libraries?.sorted(),
            "seerrKind" to SharedSetup.seerrKindOf(doc),
        )
        return compare(case, actual)
    }

    @Test
    fun timesAreMillisecondsBeyond32Bits() {
        // Guards the file itself: the point of these values is to catch 32-bit readers.
        val text = file.toString()
        assertTrue(text.contains("4294967296001"))
        assertTrue(text.contains("1766000000000"))
    }

    private fun runGroup(group: String, body: (JsonObject) -> List<String>) {
        val cases = file[group]!!.jsonArray.map { it.jsonObject }
        assertTrue("$group has cases", cases.isNotEmpty())
        val failures = cases.filter { SharedCases.text(it["name"]) !in knownDifferences }.flatMap { case ->
            val problems = runCatching { body(case) }.getOrElse { listOf("threw $it") }
            problems.map { "${SharedCases.text(case["name"])}: $it" }
        }
        assertTrue(failures.joinToString("\n"), failures.isEmpty())
    }

    /** Compares only the fields the case names; a JSON null means "not set". */
    private fun check(doc: JsonObject, case: JsonObject): List<String> {
        val plex = SharedSetup.plexOf(doc)
        val actual = mapOf(
            "plexServerId" to plex?.serverId,
            "plexServerName" to plex?.serverName,
            "plexLibraries" to plex?.libraries?.sorted(),
            "seerrUrl" to SharedSetup.seerrUrl(doc),
            "notifyReady" to SharedSetup.flagOf(doc, SharedSetup.NOTIFY),
            "playlistWatch" to SharedSetup.flagOf(doc, SharedSetup.PLAYLIST_WATCH),
            "perProfile" to SharedSetup.flagOf(doc, SharedSetup.PER_PROFILE),
        )
        return compare(case, actual)
    }

    private fun compare(case: JsonObject, actual: Map<String, Any?>): List<String> {
        val expect = case["expect"] as JsonObject
        return expect.mapNotNull { (field, value) ->
            require(field in actual) { "unknown expectation $field" }
            val want: Any? = when (value) {
                is JsonNull -> null
                is JsonArray -> value.map { SharedCases.text(it) }
                is JsonPrimitive -> if (value.isString) value.content else value.content.toBooleanStrictOrNull()
                else -> error("unexpected $value")
            }
            val got = actual[field]
            if (want != got) "$field expected $want, got $got" else null
        }
    }

    @Test
    fun everyExpectationNamesAKnownField() {
        val fields = setOf("plexServerId", "plexServerName", "plexLibraries", "seerrUrl", "notifyReady", "playlistWatch", "perProfile")
        listOf("reads", "merges", "tolerance").flatMap { file[it]!!.jsonArray }.forEach { case ->
            val expect = case.jsonObject["expect"]!!.jsonObject
            assertEquals(emptySet<String>(), expect.keys - fields)
        }
    }
}
