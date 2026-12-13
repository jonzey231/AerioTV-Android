package com.aeriotv.android.perf

import org.junit.Assume

/**
 * Timing benchmarks are opt-in (`-Pperf.run=true`): they take minutes, their numbers depend on
 * the machine, and they exist to be compared, not to fail a build. Equivalence tests, query-plan
 * assertions, request-count checks and the ratio guards stay on in every run, because those are
 * machine-independent and are what actually catch a regression.
 */
object PerfGate {
    val enabled: Boolean = System.getProperty("perf.run") != null

    fun require() = Assume.assumeTrue("timing benchmark: run with -Pperf.run=true", enabled)
}
