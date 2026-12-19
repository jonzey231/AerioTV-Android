package com.aeriotv.android.core.timeshift

import org.junit.Assert.assertArrayEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import kotlin.random.Random

/**
 * The bytes the writer puts on disk, for a stream fed in arbitrary chunk
 * sizes: only whole 188-byte packets, starting at the first verified sync,
 * in order. (The reconnect splice logs through android.util.Log, which
 * plain JVM unit tests in this project cannot run, so it is not covered here.)
 */
class TimeshiftWriterBytesTest {
    @get:Rule val tmp = TemporaryFolder()

    private val p = TimeshiftBufferStore.TS_PACKET

    /** [count] TS packets with no adaptation field (so no PCR) and varied payload. */
    private fun packets(count: Int, seed: Int): ByteArray {
        val r = Random(seed)
        val out = ByteArray(count * p)
        for (i in 0 until count) {
            val o = i * p
            r.nextBytes(out, o + 4, o + p)
            out[o] = 0x47
            out[o + 1] = 0x01
            out[o + 2] = 0x00
            out[o + 3] = (0x10 or (i and 0x0F)).toByte() // payload only, continuity counter
        }
        return out
    }

    private fun writer() = TimeshiftWriter(tmp.newFolder(), System.currentTimeMillis(), depthMs = 3_600_000L)

    private fun feed(w: TimeshiftWriter, data: ByteArray, seed: Int, fill: Boolean = false) {
        val r = Random(seed)
        // The tee reuses its read buffer, so hand the writer slices of one
        // scratch array that is overwritten after every call.
        val scratch = ByteArray(40_000)
        var i = 0
        while (i < data.size) {
            val n = minOf(1 + r.nextInt(20_000), data.size - i)
            val off = r.nextInt(100)
            System.arraycopy(data, i, scratch, off, n)
            if (fill) w.appendFill(scratch, off, n) else w.append(scratch, off, n)
            scratch.fill(0x47, off, off + n)
            i += n
            // Let the writer drain so a fast test never fills the queue.
            if (r.nextInt(8) == 0) Thread.sleep(1)
        }
    }

    private fun onDisk(w: TimeshiftWriter): ByteArray {
        w.close()
        val f = TimeshiftWriter::class.java.getDeclaredField("executor").apply { isAccessible = true }
        (f.get(w) as ThreadPoolExecutor).awaitTermination(10, TimeUnit.SECONDS)
        val out = ByteArrayOutputStream()
        w.sessionDir.listFiles()!!
            .filter { it.name.startsWith("seg_") }
            .sortedBy { it.name.removePrefix("seg_").removeSuffix(".ts").toLong() }
            .forEach { out.write(it.readBytes()) }
        return out.toByteArray()
    }

    @Test fun wholePacketsFromTheFirstSyncInOrder() {
        val stream = packets(3_000, seed = 1)
        val junk = byteArrayOf(0x12, 0x47, 0x00, 0x33, 0x47, 0x7F)
        val partialTail = stream.copyOfRange(0, 100)
        val w = writer()
        feed(w, junk + stream + partialTail, seed = 2)
        assertArrayEquals(stream, onDisk(w))
    }

    @Test fun fillerPathWritesTheSameBytes() {
        val stream = packets(2_000, seed = 3)
        val w = writer()
        feed(w, stream, seed = 4, fill = true)
        assertArrayEquals(stream, onDisk(w))
    }
}
