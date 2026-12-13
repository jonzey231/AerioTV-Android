package com.aeriotv.android.core.sync.dsync

import com.aeriotv.android.core.sync.SyncCategory
import com.aeriotv.android.core.sync.SyncItemCatalog
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * `recProgress`: DVR recording resume points in a category of their own.
 * The fixture (test resources dsync/rec_progress_rows.json) is byte for
 * byte the file Apple's Scripts/dsync-tests/rec_progress_rows.json reads, so
 * both platforms prove the same wire format.
 */
class RecProgressTest {
    private val now = 1_765_600_000L
    private val dev = "DEV-A"
    private fun obj(s: String) = Json.parseToJsonElement(s).jsonObject
    private fun fixture(): String =
        requireNotNull(javaClass.classLoader!!.getResource("dsync/rec_progress_rows.json")).readText().trim()

    /** The rows every platform encodes for the fixture. */
    private val input = listOf(
        RecProgressRow(7, 3590, 3600, 1_765_500_000, true),
        RecProgressRow(42, 100, 3600, 1_765_000_000, false),
        RecProgressRow(42, 1830, 3600, 1_765_584_000, false),
        RecProgressRow(9, 600, 0, 1_765_400_000, false, Tail(listOf(JsonPrimitive("x")))),
        // Finished more than 30 days before now: dropped by the progress cap.
        RecProgressRow(5, 3600, 3600, 1_760_000_000, true),
    )

    private val expected = listOf(
        RecProgressRow(42, 1830, 3600, 1_765_584_000, false),
        RecProgressRow(7, 3590, 3600, 1_765_500_000, true),
        RecProgressRow(9, 600, 0, 1_765_400_000, false, Tail(listOf(JsonPrimitive("x")))),
    )

    @Test fun encodeMatchesSharedFixtureByteForByte() {
        assertEquals(fixture(), DsyncPayloads.encodeRecProgress(null, input, now).toString())
    }

    @Test fun decodeSharedFixture() {
        assertEquals(expected, DsyncPayloads.decodeRecProgress(obj(fixture())))
        // Re-encoding what was decoded is the same bytes (trailing positions kept).
        assertEquals(fixture(), DsyncPayloads.encodeRecProgress(null, expected, now).toString())
    }

    @Test fun malformedAndEmpty() {
        assertNull(DsyncPayloads.decodeRecProgress(obj("""{"rows":[["42",1,2,3,0]]}""")))
        assertNull(DsyncPayloads.decodeRecProgress(obj("""{"rows":[[42,1,2]]}""")))
        assertNull(DsyncPayloads.decodeRecProgress(obj("""{"rows":7}""")))
        assertEquals(emptyList<RecProgressRow>(), DsyncPayloads.decodeRecProgress(obj("""{}""")))
        // Duration and finished are optional, as in progress.
        assertEquals(listOf(RecProgressRow(3, 10, 0, 20, false)), DsyncPayloads.decodeRecProgress(obj("""{"rows":[[3,10,null,20]]}""")))
    }

    @Test fun mergeIsTheProgressRule() {
        val local = listOf(RecProgressRow(1, 50, 100, 200, false), RecProgressRow(2, 10, 100, 300, false))
        val remote = listOf(RecProgressRow(1, 80, 100, 250, false), RecProgressRow(2, 90, 100, 300, true), RecProgressRow(3, 5, 100, 100, false))
        val m = DsyncMerge.recProgress(local, remote).associateBy { it.recordingId }
        assertEquals("newer server row wins", 80L, m.getValue(1).position)
        assertEquals("a tie keeps this device's row", 10L, m.getValue(2).position)
        assertEquals("a server-only row is kept", 5L, m.getValue(3).position)
        assertEquals(listOf(2, 1, 3), DsyncMerge.recProgress(local, remote).map { it.recordingId })
        assertTrue(DsyncKey.RecProgress in DsyncGate.ROW_MERGE_KEYS)
        assertEquals(DsyncGate.DirtyPull.Merge, DsyncGate.onNewerPull(DsyncKey.RecProgress, true, 10, 5))
    }

    /**
     * Rows written before this device first read the category (no sent state,
     * nothing changed since) go up when the server copy is absent or lacks
     * them, and the push carries them.
     */
    @Test fun preexistingLocalRowsArePushed() {
        val local = listOf(RecProgressRow(4, 167, 3600, now - 600, false), RecProgressRow(2, 900, 3600, now - 900, false))
        // Server category absent (or empty): every local row is ahead.
        assertEquals(listOf(4, 2), DsyncMerge.recProgressLocalAhead(local, emptyList(), now).map { it.recordingId })
        // Server copy from another device without these recordings.
        val remote = listOf(RecProgressRow(9, 50, 3600, now - 100, false))
        assertEquals(listOf(4, 2), DsyncMerge.recProgressLocalAhead(local, remote, now).map { it.recordingId })
        val out = DsyncPayloads.decodeRecProgress(DsyncPayloads.encodeRecProgress(null, DsyncMerge.recProgress(local, remote), now))!!
        assertEquals(setOf(9, 4, 2), out.map { it.recordingId }.toSet())
        // Once pushed, the server copy holds them: nothing is ahead, so it settles.
        assertTrue(DsyncMerge.recProgressLocalAhead(local, out, now).isEmpty())
        // A server row older than the local one is ahead too.
        assertEquals(listOf(4), DsyncMerge.recProgressLocalAhead(local, out.map { if (it.recordingId == 4) it.copy(updatedAt = now - 5000) else it }, now).map { it.recordingId })
        // A row the progress cap drops (finished over 30 days ago) never counts.
        assertTrue(DsyncMerge.recProgressLocalAhead(listOf(RecProgressRow(5, 3600, 3600, 1_760_000_000, true)), emptyList(), now).isEmpty())
    }

    /** A newer server row for the same recording is not ahead, and the push keeps it (newest updatedAt wins). */
    @Test fun newerServerRowIsNotOverwritten() {
        val local = listOf(RecProgressRow(4, 167, 3600, now - 600, false))
        val remote = listOf(RecProgressRow(4, 2400, 3600, now - 60, false))
        assertTrue(DsyncMerge.recProgressLocalAhead(local, remote, now).isEmpty())
        // A tie is not ahead either (no push loop on equal stamps).
        assertTrue(DsyncMerge.recProgressLocalAhead(local, listOf(local[0].copy(position = 1)), now).isEmpty())
        val out = DsyncMerge.recProgress(local, remote)
        assertEquals(listOf(RecProgressRow(4, 2400, 3600, now - 60, false)), out)
    }

    @Test fun capKeepsThe300Newest() {
        val rows = (1..320).map { RecProgressRow(it, 1, 2, it.toLong() + now - 1000, false) }
        val out = DsyncPayloads.capRecProgress(rows, now)
        assertEquals(300, out.size)
        assertEquals(320, out.first().recordingId)
        assertFalse(out.any { it.recordingId <= 20 })
    }

    @Test fun recordingIdsFromLocalKeys() {
        assertEquals(42, DsyncPayloads.recordingIdOf("dvr-42"))
        assertNull(DsyncPayloads.recordingIdOf("dvr-0"))
        assertNull(DsyncPayloads.recordingIdOf("dvr-abc"))
        assertNull(DsyncPayloads.recordingIdOf("42"))
        assertNull(DsyncPayloads.recordingIdOf("file:///data/rec.ts"))
        assertEquals("dvr-42", DsyncPayloads.recProgressVideoId(42))
    }

    @Test fun keyWiringAndCatalog() {
        assertEquals("recProgress", DsyncKey.RecProgress.suffix)
        assertEquals(SyncCategory.WatchProgress, DsyncKey.RecProgress.category)
        assertEquals("the Watch Progress toggle gates it", "watchProgress", SyncItemCatalog.itemForDsync("recProgress")?.id)
        assertEquals("watchProgress", SyncItemCatalog.itemForDsync("progress")?.id)
        assertEquals(SyncCategory.WatchProgress, DsyncCoexistence.driveFileFor(DsyncKey.RecProgress))
        assertFalse("never part of the setup-choice replace", DsyncKey.RecProgress in DsyncCoexistence.FORCE_KEYS)
        assertEquals("a new category needs no schema bump (a bump would block older builds)", 3, DsyncV2.SCHEMA)
        assertEquals(null, DsyncReadiness.cacheFor(DsyncKey.RecProgress))
    }

    /** A document written by a build that predates `recProgress`. */
    private fun olderDocument(): JsonObject = DsyncV2.encodeBucket(
        null, "OLD", "0.5.14", now,
        mapOf(
            DsyncKey.Progress to DsyncV2.encodeCategory(
                null, "OLD", now,
                DsyncPayloads.encodeProgress(null, listOf(ProgressRow(8812, "m", 60, 7200, now, false, null, 0, 0, "A Movie")), now),
            ),
        ),
    )

    @Test fun documentWithoutTheCategoryDecodes() {
        val b = (DsyncV2.decode(obj(olderDocument().toString())) as DsyncV2.Decode.Ok).bucket
        assertNull("absent category = nothing to apply", DsyncV2.category(b, DsyncKey.RecProgress))
        assertNotNull(DsyncV2.category(b, DsyncKey.Progress))
    }

    @Test fun olderReaderIgnoresAndPreservesTheCategory() {
        val rec = DsyncV2.encodeCategory(null, "NEW", now, DsyncPayloads.encodeRecProgress(null, input, now))
        val doc = DsyncV2.encodeBucket(olderDocument(), "NEW", "0.5.15", now + 10, mapOf(DsyncKey.RecProgress to rec))
        val b = (DsyncV2.decode(obj(doc.toString())) as DsyncV2.Decode.Ok).bucket
        // Movie progress is untouched: no recording row appears in it.
        val prog = DsyncPayloads.decodeProgress((DsyncV2.category(b, DsyncKey.Progress) as DsyncDecode.Ok).envelope.data)!!
        assertEquals(listOf(8812), prog.map { it.vodId })
        // An older build knows only its own keys: it reads them and nothing else.
        val older = DsyncKey.entries.filter { it != DsyncKey.RecProgress }
        assertTrue(older.none { it.suffix == "recProgress" })
        // An older build's PUT starts from the document it just fetched and
        // replaces only the category it rebuilt (DsyncV2.encodeBucket, the same
        // code in every build since schema v3): recProgress goes back byte for byte.
        val olderProg = DsyncV2.encodeCategory(null, "OLD", now + 20, DsyncPayloads.encodeProgress(null, prog, now + 20))
        val rewritten = DsyncV2.encodeBucket(b.raw, "OLD", "0.5.14", now + 20, mapOf(DsyncKey.Progress to olderProg))
        val cats = rewritten[DsyncV2.CATEGORIES] as JsonObject
        assertEquals(rec.toString(), cats["recProgress"].toString())
        val again = (DsyncV2.decode(obj(rewritten.toString())) as DsyncV2.Decode.Ok).bucket
        val env = (DsyncV2.category(again, DsyncKey.RecProgress) as DsyncDecode.Ok).envelope
        assertEquals(expected, DsyncPayloads.decodeRecProgress(env.data))
    }

    @Test fun trimStepKeepsTheNewest() {
        val rows = (1..150).map { RecProgressRow(it, 1, 2, it.toLong(), false) }
        val rec = DsyncV2.encodeCategory(null, dev, now, DsyncPayloads.encodeRecProgress(null, rows, 200))
        val doc = DsyncV2.encodeBucket(null, dev, "x", now, mapOf(DsyncKey.RecProgress to rec))
        val step = DsyncV2.TRIMS.indexOfFirst { it.key == DsyncKey.RecProgress }
        assertTrue(step > DsyncV2.TRIMS.indexOfLast { it.key == DsyncKey.Progress })
        val trimmed = DsyncV2.applyTrim(doc, step)!!
        val data = ((trimmed[DsyncV2.CATEGORIES] as JsonObject)["recProgress"] as JsonObject)["data"] as JsonObject
        val kept = (data["rows"] as JsonArray).size
        assertEquals(100, kept)
        assertEquals(150, DsyncPayloads.decodeRecProgress(data)!!.first().recordingId)
    }
}
