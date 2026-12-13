package com.aeriotv.android.perf

import java.io.File
import java.lang.management.ManagementFactory

/** One measured case: wall time, thread CPU time and bytes allocated, per iteration. */
data class PerfResult(
    val name: String,
    val rows: Int,
    val wallMs: Long,
    val cpuMs: Long,
    val allocMb: Long,
) {
    val rowsPerSec: Long get() = if (wallMs == 0L) 0 else rows * 1000L / wallMs
}

/**
 * Minimal measurement harness. No JMH: the numbers only need to be comparable
 * between two runs on the same machine, and a plain median of N runs after a
 * warm-up is enough to see a 20% change. Allocation is the steadier signal on a
 * noisy CI box, which is why it is recorded next to time.
 */
object PerfRecorder {
    private val threads = ManagementFactory.getThreadMXBean()
    private val sunThreads = threads as? com.sun.management.ThreadMXBean

    fun measure(name: String, rows: Int, warmups: Int = 1, runs: Int = 5, block: () -> Unit): PerfResult {
        repeat(warmups) { block() }
        val wall = ArrayList<Long>()
        val cpu = ArrayList<Long>()
        val alloc = ArrayList<Long>()
        val tid = Thread.currentThread().id
        repeat(runs) {
            System.gc()
            val a0 = sunThreads?.getThreadAllocatedBytes(tid) ?: 0L
            val c0 = threads.currentThreadCpuTime
            val w0 = System.nanoTime()
            block()
            wall += (System.nanoTime() - w0) / 1_000_000
            cpu += (threads.currentThreadCpuTime - c0) / 1_000_000
            alloc += ((sunThreads?.getThreadAllocatedBytes(tid) ?: 0L) - a0) / 1_048_576
        }
        return PerfResult(name, rows, wall.median(), cpu.median(), alloc.median())
    }

    private fun List<Long>.median(): Long = sorted()[size / 2]

    /** Markdown table, written under build/reports/perf and echoed to stdout. */
    fun report(title: String, results: List<PerfResult>, fileName: String): String {
        val sb = StringBuilder()
        sb.appendLine("### $title")
        sb.appendLine()
        sb.appendLine("| case | rows | wall ms | cpu ms | alloc MB | rows/s |")
        sb.appendLine("|---|---:|---:|---:|---:|---:|")
        for (r in results) {
            sb.appendLine("| ${r.name} | ${r.rows} | ${r.wallMs} | ${r.cpuMs} | ${r.allocMb} | ${r.rowsPerSec} |")
        }
        val text = sb.toString()
        println(text)
        val dir = File(System.getProperty("perf.out") ?: "build/reports/perf").apply { mkdirs() }
        File(dir, fileName).writeText(text)
        return text
    }
}
