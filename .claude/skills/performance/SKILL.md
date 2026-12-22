---
name: performance
description: Measure, budget and protect performance - request and query budgets, query-plan snapshots, timing baselines, and the before/after table for a PR. Use for any change to start-up, a screen, scrolling, a title page, playback start or a refresh, when a perf test fails, or when adding a benchmark or budget.
---
# Performance

Background and rules: `docs/Performance.md`. The build enforces everything here; this skill is how
to work with it.

## What to run when
Run the cheapest check that can show the problem, and no more. Do not start a slow one "to be safe".

| Check | Cost | Run it |
|---|---|---|
| Budgets, query plans, guidance | A minute or two | Every change to app code. Part of the unit tests |
| Timing suites (`-Pbench`) | Several minutes | The change touches code a suite times: guide, M3U or library reading and refresh, title matching. Not for copy, layout, settings or CI |
| Two branches compared (`perf/bench-compare.sh`) | About 10 minutes | A timing suite failed or the number is doubtful |
| Device benchmarks | 10 minutes or more for each build | Only the cases below |

One finished run at the end of the work is enough. Do not repeat it after each commit. If you skip a
check, say which and why in the pull request.

## Before you change anything
If the table says to time the change, run the checks once on the untouched code, so you have the
"before" numbers:
```bash
./gradlew :app:testGithubDebugUnitTest --tests '*BudgetsTest' --tests '*QueryPlanTest' --tests '*AgentGuidanceTest'
./gradlew :app:testGithubDebugUnitTest --tests '*BenchmarkTest' -Pbench
```
Keep the tables printed by the benchmark run (also under build/reports/bench).

## After
Run the same commands. Then:
- **Budget failed**: the change asks the server or database more often. Find the extra calls in the
  failure message. Cache, batch or move them off the path. Change a budget number only when the
  extra work is the point of the change, and say why in the PR.
- **Query plan failed**: read the was/now lines. A lost index or new `SCAN` on a large table is a
  regression: add or fix the index (with a Room migration). A plan that is equal or better: record
  it with `-PbenchRecord` and commit the file under `perf/query-plans`.
- **Timing failed**: profile the case. The report shows CPU (in calibration units) and allocation.
  Allocation growth usually points at the cause (boxing, copies, per-item objects).
- **Guidance failed**: a doc, rule, skill or agent names something that moved. Fix the guidance.

## Device benchmarks (what people feel)
They are slow and noisy, so run them only when the change is meant to make something faster, or could
plausibly make it slower in a way the checks above cannot see: work added at launch, a new layout or
image path in the guide, a grid or a title page, or a change to how playback starts. Not for a fix
that leaves those paths alone. Run only the benchmark that covers the change, on an emulator or a
device (an Android TV emulator for TV work). Never on someone's own TV unless they say so.
```bash
./gradlew :benchmark:connectedGithubBenchmarkAndroidTest        # before your change: keep the JSON
./gradlew :benchmark:connectedGithubBenchmarkAndroidTest        # after
python perf/device-bench.py diff before.json after.json
```
The JSON is under benchmark/build/outputs/connected_android_test_additional_output. Put the
table in the PR. A new screen or flow people wait on gets a benchmark in `AerioBenchmarks` and, if
it needs a new end point, a `PerfMarks` span in the app (never anything visible).
The baselines in `perf/baselines/device` come from one CI emulator runner only; never record
them from your own device. CI emulators vary a lot between identical runs, so judge a small change
only from builds timed in turns on one quiet machine (docs/Performance.md section 5).

## Adding protection for a new path
1. **Budget**: in a test, count calls with the fakes (`FakeSession.calls`,
   `FakeMediaServerDao.queries` and `log`, or a recording transport) and assert exact numbers.
   Test two sizes when the work depends on data size, so growth shows.
2. **Timing**: add a case to a `Bench.Suite` (or a new suite in a test that calls
   `Bench.requireRun()`). Build the inputs outside the case; time only the work. Use two sizes.
   Record with `-PbenchRecord` and commit the baseline under `perf/baselines/jvm`.
3. **Queries**: nothing to add; every DAO query is in the plan snapshot. Check its plan.

## Recording rules
- `-PbenchRecord` only lowers baselines. Raising one needs `-PbenchAllowSlower`, the before/after
  numbers in the PR, and a maintainer's agreement.
- Record on a quiet machine (no other build running). Run twice; the numbers should agree within a
  few percent before you commit them.
- Never edit a baseline or plan file by hand.

## PR table
| Path | Before | After |
|---|---:|---:|
| case or budget | number | number |

Say what was not measured (for example, device frame timing) rather than leaving it out.
