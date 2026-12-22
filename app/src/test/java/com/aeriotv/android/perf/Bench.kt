package com.aeriotv.android.perf

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.double
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import org.junit.Assert.fail
import org.junit.Assume
import java.io.File
import java.lang.management.ManagementFactory

/**
 * Timing benchmarks held to a stored baseline, so nothing can get slower without someone deciding
 * it should. See docs/Performance.md.
 *
 * - Run: `-Pbench`. Each case is measured (median of [RUNS] samples after warm-up) for time and
 *   bytes allocated per run, and compared with `perf/baselines/jvm/<suite>.json`.
 * - Time is wall-clock nanoseconds: thread CPU time ticks only every 15.6 ms on Windows. A sample
 *   repeats the case until it lasts at least [MIN_SAMPLE_NS], so short cases are timed precisely.
 * - Time is divided by a fixed calibration workload measured in the same run, so a faster or
 *   slower machine does not move the result; allocation needs no such help.
 * - A case fails when it is more than its tolerance (default [TOLERANCE]) slower or heavier than
 *   its baseline in every one of up to [REPEATS] repeats, each with its own calibration beside it:
 *   a shared machine's speed drifts between the start of a run and the case, but a real slowdown
 *   is there every time.
 * - Against another branch: `perf/bench-compare.sh <branch>` times both on this machine, one after
 *   the other, and passes the branch's numbers in `-PbenchBase`. Time is then held to those, as
 *   machines differ by more than the tolerance; memory is still held to the stored baseline, and so
 *   is time at [DRIFT], so many small slowdowns cannot add up unseen.
 * - Record: `-PbenchRecord`. Writes the baseline, but keeps the lower of old and new for every case,
 *   so a baseline only ratchets down. Raising one needs `-PbenchAllowSlower` and a reason in the PR.
 * - A case in the baseline that no longer runs fails the suite, so a benchmark cannot quietly vanish.
 */
object Bench {
    val recording: Boolean = System.getProperty("bench.record") != null
    val running: Boolean = recording || System.getProperty("bench.run") != null
    private val allowSlower: Boolean = System.getProperty("bench.allowSlower") != null

    const val TOLERANCE = 0.15

    /** How far time may be over the stored baseline, whatever machine it was recorded on. */
    private const val DRIFT = 0.5
    private const val WARMUPS = 2
    private const val RUNS = 7
    private const val REPEATS = 3
    private const val MIN_SAMPLE_NS = 100_000_000L

    /** Below these, a difference is noise, not a regression. */
    private const val MIN_CPU_DELTA_NS = 2_000_000L
    private const val MIN_ALLOC_DELTA = 64 * 1024L

    private val sunThreads = ManagementFactory.getThreadMXBean() as? com.sun.management.ThreadMXBean

    /** Skips the calling test unless benchmarks were asked for. */
    fun requireRun() = Assume.assumeTrue("timing benchmark: run with -Pbench", running)

    /** One measurement: median nanoseconds and median bytes allocated, per run of the case. */
    data class Sample(val cpuNs: Long, val allocBytes: Long)

    fun measure(warmups: Int = WARMUPS, runs: Int = RUNS, block: () -> Unit): Sample {
        // Warm up, and learn how many repeats make a sample long enough to time.
        var reps = 1
        repeat(warmups) {
            val t0 = System.nanoTime()
            repeat(reps) { block() }
            val took = (System.nanoTime() - t0).coerceAtLeast(1)
            if (took < MIN_SAMPLE_NS) reps = (reps * MIN_SAMPLE_NS / took + 1).toInt().coerceIn(1, 100_000)
        }
        val time = LongArray(runs)
        val alloc = LongArray(runs)
        val tid = Thread.currentThread().id
        for (i in 0 until runs) {
            System.gc()
            val a0 = sunThreads?.getThreadAllocatedBytes(tid) ?: 0L
            val t0 = System.nanoTime()
            repeat(reps) { block() }
            time[i] = (System.nanoTime() - t0) / reps
            alloc[i] = ((sunThreads?.getThreadAllocatedBytes(tid) ?: 0L) - a0) / reps
        }
        return Sample(time.sorted()[runs / 2], alloc.sorted()[runs / 2])
    }

    /** CPU time of a fixed workload on this machine, now. Every case is expressed in these units. */
    val calibrationNs: Long by lazy { calibrate() }

    private fun calibrate(): Long {
        val data = IntArray(200_000) { (it * 2_654_435_761L % 1_000_003L).toInt() }
        return measure(warmups = 3, runs = 11) {
            repeat(5) { data.copyOf().sort() }
        }.cpuNs.coerceAtLeast(1)
    }

    /** Where baselines live: the repository root, passed in by Gradle. */
    private val root: File get() = File(System.getProperty("bench.root") ?: ".")

    /** The other branch's numbers from this machine; null compares time with the stored baseline. */
    private val branchDir: File? = System.getProperty("bench.base")?.let(::File)

    fun baselineFile(suite: String) = File(root, "perf/baselines/jvm/$suite.json")

    private data class Case(val name: String, val tolerance: Double, val block: () -> Unit)

    /**
     * A named group of cases sharing one baseline file. Add cases with [case], then call [verify]
     * once at the end of the test.
     */
    class Suite(private val name: String) {
        private val cases = ArrayList<Case>()
        private val growth = ArrayList<Triple<String, String, Double>>()

        /**
         * [large] holds [ratio] times the data of [small]; it may take at most 1.5 times that much
         * longer. Catches work that grows faster than the data, whatever the baseline says.
         */
        fun growth(small: String, large: String, ratio: Double) {
            growth += Triple(small, large, ratio)
        }

        fun case(name: String, tolerance: Double = TOLERANCE, block: () -> Unit) {
            require(cases.none { it.name == name }) { "duplicate case $name" }
            cases += Case(name, tolerance, block)
        }

        fun verify() {
            requireRun()
            val file = baselineFile(name)
            val stored = read(file)
            val branch = branchDir?.let { read(File(it, "$name.json")) }
            val results = LinkedHashMap<String, Pair<Double, Long>>()
            val failures = ArrayList<String>()
            val report = StringBuilder("### $name (calibration ${calibrationNs / 1000} us)\n\n")
            if (branchDir != null) report.append("Time against the other branch, timed on this machine; memory against the stored baseline.\n\n")
            report.append("| case | time (units) | baseline | alloc KB | baseline KB | |\n|---|---:|---:|---:|---:|---|\n")
            for (c in cases) {
                val first = measure(block = c.block)
                var units = first.cpuNs.toDouble() / calibrationNs
                var alloc = first.allocBytes
                val base = stored?.get(c.name)?.jsonObject
                val other = branch?.get(c.name)?.jsonObject?.get("cpu")?.jsonPrimitive?.double
                var verdict = check(units, alloc, base, other, c.tolerance)
                var repeats = 0
                while (verdict != null && base != null && !recording && repeats++ < REPEATS) {
                    // Calibrated again right beside it: the machine may be slower now than at the start.
                    val calibration = calibrate()
                    val again = measure(block = c.block)
                    units = minOf(units, again.cpuNs.toDouble() / calibration)
                    alloc = minOf(alloc, again.allocBytes)
                    verdict = check(units, alloc, base, other, c.tolerance)
                }
                results[c.name] = units to alloc
                val baseUnits = if (branchDir != null) other else base?.get("cpu")?.jsonPrimitive?.double
                val baseAlloc = base?.get("alloc")?.jsonPrimitive?.long
                report.append("| ${c.name} | ${"%.3f".format(units)} | ${baseUnits?.let { "%.3f".format(it) } ?: if (branchDir != null) "new" else "none"} | ")
                report.append("${alloc / 1024} | ${baseAlloc?.div(1024) ?: "none"} | ${verdict ?: "ok"} |\n")
                if (verdict != null) failures += "${c.name}: $verdict"
            }
            for ((small, large, ratio) in growth) {
                val a = results[small]?.first ?: error("growth: no case $small")
                val b = results[large]?.first ?: error("growth: no case $large")
                val grew = b / a
                report.append("\n$large / $small: ${"%.1f".format(grew)}x the time for ${"%.2f".format(ratio).trimEnd('0').trimEnd('.')}x the data\n")
                if (grew > ratio * 1.5) failures += "$large: ${"%.1f".format(grew)}x the time of $small for ${"%.0f".format(ratio)}x the data; work grows faster than the data"
            }
            val gone = stored?.keys.orEmpty() - cases.map { it.name }.toSet()
            gone.forEach { failures += "$it: in the baseline but no longer measured. Removing a benchmark is a decision; record without it on purpose." }
            println(report)
            File(root, "build/reports/bench").apply { mkdirs() }.resolve("$name.md").writeText(report.toString())

            if (recording) {
                val growthFailures = failures.filter { "grows faster" in it }
                if (growthFailures.isNotEmpty()) fail("Not recorded:\n" + growthFailures.joinToString("\n"))
                record(file, stored, results)
                return
            }
            if (failures.isNotEmpty()) {
                fail(
                    "Performance regressed in $name (see docs/Performance.md):\n" + failures.joinToString("\n") +
                        "\nFix the cause. Only if the extra cost is intended, re-record with -PbenchRecord -PbenchAllowSlower and say why in the PR.",
                )
            }
        }

        private fun read(file: File): JsonObject? =
            if (file.exists()) Json.parseToJsonElement(file.readText()).jsonObject["cases"]?.jsonObject else null

        /** [other]: this case's time on the other branch, when comparing with one that has it. */
        private fun check(units: Double, alloc: Long, base: JsonObject?, other: Double?, tolerance: Double): String? {
            if (base == null) return "no baseline yet: record one with -PbenchRecord"
            val stored = base["cpu"]!!.jsonPrimitive.double
            if (branchDir != null && units > stored * (1 + DRIFT) && (units - stored) * calibrationNs > MIN_CPU_DELTA_NS) {
                return "far slower than the stored baseline: ${pct(units, stored)}"
            }
            // Comparing with a branch that lacks this case: only the drift limit above holds its time.
            val baseUnits = other ?: if (branchDir != null) Double.MAX_VALUE else stored
            val baseAlloc = base["alloc"]!!.jsonPrimitive.long
            val cpuOver = units > baseUnits * (1 + tolerance) &&
                (units - baseUnits) * calibrationNs > MIN_CPU_DELTA_NS
            val allocOver = alloc > baseAlloc * (1 + tolerance) && alloc - baseAlloc > MIN_ALLOC_DELTA
            return when {
                cpuOver && allocOver -> "slower (${pct(units, baseUnits)}) and allocates more (${pct(alloc.toDouble(), baseAlloc.toDouble())})"
                cpuOver -> "slower: ${pct(units, baseUnits)}"
                allocOver -> "allocates more: ${pct(alloc.toDouble(), baseAlloc.toDouble())}"
                else -> null
            }
        }

        private fun pct(now: Double, before: Double) = "+%.0f%%".format((now / before - 1) * 100)

        private fun record(file: File, stored: JsonObject?, results: Map<String, Pair<Double, Long>>) {
            val raised = ArrayList<String>()
            val json = buildJsonObject {
                put("note", "Written by -PbenchRecord. CPU is in units of the calibration workload; alloc is bytes. See docs/Performance.md.")
                putJsonObject("cases") {
                    for ((case, value) in results.toSortedMap()) {
                        val (units, alloc) = value
                        val old = stored?.get(case)?.jsonObject
                        val oldUnits = old?.get("cpu")?.jsonPrimitive?.double
                        val oldAlloc = old?.get("alloc")?.jsonPrimitive?.long
                        val keepUnits = if (oldUnits != null && !allowSlower) minOf(oldUnits, units) else units
                        val keepAlloc = if (oldAlloc != null && !allowSlower) minOf(oldAlloc, alloc) else alloc
                        if (oldUnits != null && (keepUnits > oldUnits || (oldAlloc != null && keepAlloc > oldAlloc))) raised += case
                        putJsonObject(case) {
                            put("cpu", "%.4f".format(java.util.Locale.ROOT, keepUnits).toDouble())
                            put("alloc", keepAlloc)
                        }
                    }
                }
            }
            file.parentFile.mkdirs()
            file.writeText(Json { prettyPrint = true }.encodeToString(JsonObject.serializer(), json) + "\n")
            println("Recorded ${file.path}" + if (raised.isEmpty()) "" else "; raised on purpose: ${raised.joinToString()}")
        }
    }
}
