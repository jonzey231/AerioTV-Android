package com.aeriotv.android.core.sync.dsync

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Local ahead (progress and recProgress): rows this device holds that the
 * server copy lacks or holds older go up after a pull with no local change.
 * The cases (test resources dsync/local_ahead_cases.json) are byte for byte
 * the file Apple's Scripts/dsync-tests/local_ahead_cases.json reads, so both
 * platforms expect the same ahead sets for the same input.
 */
class LocalAheadTest {
    private val root = Json.parseToJsonElement(
        requireNotNull(javaClass.classLoader!!.getResource("dsync/local_ahead_cases.json")).readText(),
    ).jsonObject
    private val now = root["now"]!!.jsonPrimitive.long

    private fun rows(a: JsonArray) = JsonObject(mapOf("rows" to a))

    /** Ahead ids for one key, and the ahead ids once the pushed copy is the server copy. */
    private fun run(key: String, local: JsonArray, remote: JsonArray): Pair<List<String>, List<String>> = when (key) {
        "recProgress" -> {
            val l = DsyncPayloads.decodeRecProgress(rows(local))!!
            val r = DsyncPayloads.decodeRecProgress(rows(remote))!!
            val pushed = DsyncPayloads.decodeRecProgress(DsyncPayloads.encodeRecProgress(null, DsyncMerge.recProgress(l, r), now))!!
            DsyncMerge.recProgressLocalAhead(l, r, now).map(DsyncMerge::recProgressAheadId) to
                DsyncMerge.recProgressLocalAhead(l, pushed, now).map(DsyncMerge::recProgressAheadId)
        }
        else -> {
            val l = DsyncPayloads.decodeProgress(rows(local))!!
            val r = DsyncPayloads.decodeProgress(rows(remote))!!
            val pushed = DsyncPayloads.decodeProgress(DsyncPayloads.encodeProgress(null, DsyncMerge.progress(l, r), now))!!
            DsyncMerge.progressLocalAhead(l, r, now).map(DsyncMerge::progressAheadId) to
                DsyncMerge.progressLocalAhead(l, pushed, now).map(DsyncMerge::progressAheadId)
        }
    }

    /** Every shared case: the expected ahead set, and nothing ahead once the push landed. */
    @Test fun sharedCases() {
        val cases = root["cases"]!!.jsonArray
        assertEquals(10, cases.size)
        cases.forEach { el ->
            val c = el.jsonObject
            val name = c["name"]!!.jsonPrimitive.content
            val (ahead, afterPush) = run(c["key"]!!.jsonPrimitive.content, c["local"]!!.jsonArray, c["remote"]!!.jsonArray)
            assertEquals(name, c["ahead"]!!.jsonArray.map { it.jsonPrimitive.content }, ahead)
            assertTrue("$name: once pushed nothing is ahead", afterPush.isEmpty())
        }
    }

    private fun movie(id: Int, at: Long, finished: Boolean = false) =
        ProgressRow(id, "m", 10, 100, at, finished, null, 0, 0, "T$id")

    /** A row the cap drops from the pushed copy (300 newer rows on the server) is never ahead. */
    @Test fun rowBelowTheMergedCapIsNotAhead() {
        val server = (1..300).map { movie(1000 + it, now - 100 + it % 50) }
        assertTrue(DsyncMerge.progressLocalAhead(listOf(movie(1, now - 5000)), server, now).isEmpty())
        // A newer local row does make the cut, and goes up.
        assertEquals(listOf("m:1"), DsyncMerge.progressLocalAhead(listOf(movie(1, now)), server, now).map(DsyncMerge::progressAheadId))
        val rs = (1..300).map { RecProgressRow(1000 + it, 1, 2, now - 100 + it % 50, false) }
        assertTrue(DsyncMerge.recProgressLocalAhead(listOf(RecProgressRow(1, 1, 2, now - 5000, false)), rs, now).isEmpty())
    }

    /**
     * Two devices each holding rows the other lacks (and one shared row with
     * different stamps): each pushes once, then every later pull on either
     * finds nothing ahead, and both end with the same rows as the server.
     */
    @Test fun twoDevicesConvergeThenStayQuiet() {
        var server = emptyList<ProgressRow>()
        var a = listOf(movie(1, now - 100), movie(2, now - 300), ProgressRow(5, "e", 60, 2700, now - 200, false, 77, 1, 2, "S"))
        var b = listOf(movie(3, now - 50), movie(2, now - 400), ProgressRow(5, "m", 1, 2, now - 10, false, null, 0, 0, "M5"))
        val pushes = intArrayOf(0, 0)
        fun pull(i: Int) {
            // The pull applies server rows newer than local (applyProgressRows), then checks.
            val local = DsyncMerge.progress(if (i == 0) a else b, server)
            if (i == 0) a = local else b = local
            if (DsyncMerge.progressLocalAhead(local, server, now).isNotEmpty()) {
                server = DsyncPayloads.decodeProgress(DsyncPayloads.encodeProgress(null, DsyncMerge.progress(local, server), now))!!
                pushes[i]++
            }
        }
        repeat(4) { pull(0); pull(1) }
        assertEquals(listOf(1, 1), pushes.toList())
        val ids = server.map(DsyncMerge::progressAheadId).toSet()
        assertEquals(setOf("m:1", "m:2", "m:3", "e:5", "m:5"), ids)
        assertEquals(now - 300, server.first { it.vodId == 2 && it.type == "m" }.updatedAt)
        assertEquals(server.toSet(), a.toSet())
        assertEquals(server.toSet(), b.toSet())

        // recProgress, the same rule.
        var rServer = emptyList<RecProgressRow>()
        var ra = listOf(RecProgressRow(4, 167, 3600, now - 600, false))
        var rb = listOf(RecProgressRow(2, 900, 3600, now - 900, false), RecProgressRow(4, 50, 3600, now - 700, false))
        val rPushes = intArrayOf(0, 0)
        fun rPull(i: Int) {
            val local = DsyncMerge.recProgress(if (i == 0) ra else rb, rServer)
            if (i == 0) ra = local else rb = local
            if (DsyncMerge.recProgressLocalAhead(local, rServer, now).isNotEmpty()) {
                rServer = DsyncPayloads.decodeRecProgress(DsyncPayloads.encodeRecProgress(null, DsyncMerge.recProgress(local, rServer), now))!!
                rPushes[i]++
            }
        }
        repeat(4) { rPull(0); rPull(1) }
        assertEquals(listOf(1, 1), rPushes.toList())
        assertEquals(listOf(4, 2), rServer.map { it.recordingId })
        assertEquals(167L, rServer.first { it.recordingId == 4 }.position)
    }

    /**
     * The signature is order free and stamp sensitive. A set a 413 trim kept
     * off the server ("progress: drop finished") is the same set on the next
     * pull, so the manager does not push it again in that session.
     */
    @Test fun signatureStopsARepeatOfATrimmedSet() {
        val local = listOf(movie(1, now - 10), movie(2, now - 20, finished = true))
        val first = DsyncMerge.progressLocalAhead(local, emptyList(), now)
        val sig = DsyncMerge.aheadSignature(first.map(DsyncMerge::progressAheadId), first.map { it.updatedAt })
        // The pushed copy lost its finished row to the trim step.
        val trimmed = DsyncMerge.progress(local, emptyList()).filterNot { it.finished }
        val again = DsyncMerge.progressLocalAhead(local, trimmed, now)
        assertEquals(listOf("m:2"), again.map(DsyncMerge::progressAheadId))
        val sig2 = DsyncMerge.aheadSignature(again.map(DsyncMerge::progressAheadId), again.map { it.updatedAt })
        assertNotEquals(sig, sig2)
        // Sent {m:2} once, trimmed again: the same signature.
        assertEquals(sig2, DsyncMerge.aheadSignature(listOf("m:2"), listOf(now - 20)))
        assertEquals(
            DsyncMerge.aheadSignature(listOf("m:1", "e:5"), listOf(3L, 4L)),
            DsyncMerge.aheadSignature(listOf("e:5", "m:1"), listOf(4L, 3L)),
        )
        assertNotEquals(
            DsyncMerge.aheadSignature(listOf("m:1"), listOf(3L)),
            DsyncMerge.aheadSignature(listOf("m:1"), listOf(4L)),
        )
    }

    @Test fun identities() {
        assertEquals("m:12", DsyncMerge.progressAheadId(movie(12, 1)))
        assertEquals("e:5", DsyncMerge.progressAheadId(ProgressRow(5, "e", 1, 2, 3, false, 77, 1, 2, "S")))
        assertEquals("42", DsyncMerge.recProgressAheadId(RecProgressRow(42, 1, 2, 3, false, Tail(listOf(JsonPrimitive("x"))))))
    }
}
