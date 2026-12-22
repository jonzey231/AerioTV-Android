# Performance

AerioTV must feel instant on a low-end TV box, and it must not get slower over time. Nothing here
relies on someone remembering to measure: every layer below runs in the build, and a regression
fails it.

Read this before changing anything on a path people wait on: app start, opening a tab or a
screen, scrolling a grid or the guide, opening a title, pressing Play, a playlist or library
refresh.

## 1. The layers

| Layer | What it catches | Runs | Same on any machine |
|---|---|---|---|
| Budgets | More server requests or database queries for the same action | Every build | Yes |
| Query plans | An index no longer used, a new full scan, a temporary sort | Every build | Yes |
| Timing baselines (JVM) | Code that got slower or allocates more | `-Pbench`, or the Benchmarks workflow, both by hand | Normalized |
| Device benchmarks | Start-up, first content on a screen, scroll smoothness, press to first frame | A CI emulator runner, or any device by hand | Per device, within tolerance |
| Guidance guard | Docs, rules, skills or agents that no longer match the code | Every build | Yes |

The first two are the strongest: they give the same answer everywhere, so they can never be
"just noise". Prefer adding one of those over a timing case whenever an exact count can express
the rule.

## 2. Budgets

A budget is an exact count asserted in a unit test: requests to a server, queries to a DAO,
rows written. Fakes count every call: `FakeSession.calls`, `FakeMediaServerDao.queries` and
`FakeMediaServerDao.log`.

Rules every feature keeps:

- Nothing runs before sign-in or setup: no request, no query, no worker.
- A screen opened twice reads what the first open already has; it does not ask the server again.
- Work grows with the data in pages or bind-sized chunks, never per row and never faster than
  the data.
- An unchanged refresh rewrites nothing.

Media server budgets: `MediaServerBudgetsTest`. When a budget must change, change the number in
the test in the same PR and say why.

## 3. Query plans

`QueryPlanTest` reads every `@Query` from the DAO sources, runs SQLite's `EXPLAIN QUERY PLAN` on the
real schema, and compares the result with `perf/query-plans/<Dao>.txt`. Any change in a plan fails.

- An intended change: run with `-PbenchRecord` and commit the new plan file.
- Recording refuses a new full scan of a large table (`vod_title`, `epg_programme`,
  `channel_snapshot`, `media_server_item`, `media_server_link`, `tmdb_art`, `watch_progress`). Add an
  index, or, if the scan is truly fine, record with `-PbenchAllowSlower` and say why in the PR.
- A reviewer reads every plan file diff. A new `SCAN` or `USE TEMP B-TREE` needs a reason.

## 4. Timing baselines (JVM)

`Bench` measures thread CPU time and bytes allocated (median of several runs after warm-up). CPU
is divided by a fixed calibration workload measured in the same run, so a faster or slower
machine does not change the result. Each suite compares with `perf/baselines/jvm/<suite>.json`.

- A case more than 15% slower or heavier than its baseline fails, if it is so again in up to
  three repeats, each with its own calibration beside it.
- Recording (`-PbenchRecord`) keeps the lower of the old and new numbers for every case, so a
  baseline only moves down. Raising one needs `-PbenchAllowSlower` and a reason in the PR.
- A case that stops running fails its suite; a suite with no baseline fails
  `AgentGuidanceTest`. Benchmarks cannot quietly disappear.
- Build the inputs outside the timed block; time only the work.

**Against another branch.** Machines differ from each other by more than 15%, so

```bash
perf/bench-compare.sh origin/main        # the branch or commit yours will merge into
```

times that branch and yours on the same machine, one after the other, and holds each time to within
15% of the other branch's. If something is slower it times both once more, and fails only if it is
slower again. Memory is held to the stored baseline as always. Time may also never be more than 50%
over the stored baseline, so many small slowdowns cannot add up unseen. A new case is held to those
two only, until the other branch has it.

The Benchmarks workflow does the same on a GitHub machine. It is optional: start it from the Actions
tab, here or in your own fork. It never runs by itself.

Suites: `MediaServerBenchmarkTest` (`media-server`: title matching, key parsing, library refresh),
`GuideBenchmarkTest` (`guide`: reading an XMLTV guide, whole and for a tenth of its channels),
`RefreshBenchmarkTest` (`refresh`: reading an M3U, at two sizes) and `LibraryBenchmarkTest` (`library`: the
movie library's pages, search and an unchanged refresh, on a real database at two sizes).

Memory held at once is a budget of its own, in every build: `ThreeServerMemoryTest` refreshes three
servers of 20,000 movies and 2,000 shows each and limits what is held at the fullest moment; none of
the titles may stay afterwards.

Benchmark runs use a fixed 3 GB heap and finish compiling during the warm-up, so garbage collection
and the compiler do not decide a result. If a case still fails now and then on unchanged code, steady
the measurement; never widen the tolerance.

## 5. Device benchmarks

What a person feels, timed on a phone or Android TV (an emulator or a real device): the
`benchmark` module, a Macrobenchmark suite (`AerioBenchmarks`).

| Benchmark | From | To |
|---|---|---|
| `startCold`, `startWarm` | tapping the app | first frame (`timeToInitialDisplayMs`), and Live TV's first logo |
| `openMovies`, `openTvShows` | choosing the tab, app just started | its first poster |
| `scrollLibrary` | flinging the Movies library | frame times while it moves |
| `scrollGuide` | moving through the guide | frame times while it moves |
| `openTitle` | selecting a poster | the title page's first art |
| `play` | pressing Play | the first video frame |

How it works:

- **No servers and no host needed.** The benchmark APK runs fake Xtream, Plex, plex.tv and Emby servers
  on the device itself (`FakeHttp`, `Catalog`, `CatalogEmby`), serving a large made-up catalog: 1,500 channels with
  a 12-hour guide, 8,000 movies and 1,500 series, and a Plex and an Emby server with 6,000
  movies and 800 shows each, most titles on more than one of them. Posters and a short video are made on the device.
  The baselines hold the app with both servers; `-e aerio.servers plex` (or `emby`) sets up one, to
  see what a second server costs. Clear the app's data between the two.
- **The app is the release build**, R8 and all: the `benchmark` build type (from `perf`) points
  Plex's account services at the fakes and adds a setup screen (`BenchSetupActivity`, in
  app/src/benchmark only) that signs the app in through its own repositories. It is never
  distributed.
- **The end points are trace spans the app emits** (`PerfMarks`): a tab's or a title page's first
  image, and press-to-first-frame from the playback tracer. They show nothing and cost one check
  when no trace is recording. Their names are a contract with the benchmarks.
- **Waits are for content, never fixed sleeps**, so a slower app gives a slower number, not a flaky
  run.

Results are compared with `perf/baselines/device/<device>.json` by `perf/device-bench.py`: a
number more than 20% worse than its baseline, and worse by more than its noise floor (2 ms for
frames, 40 ms for spans, 60 ms for start-up), fails. Recording keeps the better of the old and new
numbers unless `--allow-slower` is given. A benchmark that stops running fails.

**Give `record` two or more runs of the same build**, one results file each. The CI emulators are
shared machines: two identical TV runs differed by 40-80% in many numbers. The baseline
therefore also holds each number's spread between identical runs, and `compare` allows for it. So
CI catches a screen that got much slower or stopped working, not a small loss. To see a small
one, compare two builds or two set-ups on one quiet machine, in turns (A, B, A, B), eight runs or
more each, and look at the medians over all runs and the fastest run, not one run's number.
`-e aerio.settle 20` waits that many seconds after the app starts before timing: a gap that goes
away with it comes from work the app does just after a launch.

Baselines are kept per device. The committed ones come from one CI emulator runner (`tv_api34`,
`phone_api34`), which can record new baselines for a maintainer to commit. On your own device,
record a local baseline before your change and compare after, or use `diff` for a before/after
table:

```bash
./gradlew :benchmark:connectedGithubBenchmarkAndroidTest
python perf/device-bench.py diff before.json after.json
```

The JSON lands under benchmark/build/outputs/connected_android_test_additional_output. Emulator
numbers are slower and noisier than a real TV; they catch regressions, not absolute speed.
To run the suite without Gradle (as CI does), install both benchmark APKs and use
`adb shell am instrument -w -e androidx.benchmark.suppressErrors EMULATOR,LOW-BATTERY
com.aeriotv.android.benchmark/androidx.test.runner.AndroidJUnitRunner`; Gradle's runner arguments
do not apply there. A benchmark that cannot find what it waits for saves a screenshot and the
screen's UI tree under the benchmark app's files/failures folder.

## 6. Running

```bash
./gradlew :app:testGithubDebugUnitTest --tests '*BudgetsTest' --tests '*QueryPlanTest' --tests '*AgentGuidanceTest'
./gradlew :app:testGithubDebugUnitTest --tests '*BenchmarkTest' -Pbench     # timing, against baselines
./gradlew :app:testGithubDebugUnitTest --tests '*BenchmarkTest' -PbenchRecord
```

Reports land in build/reports/bench. Put the before and after table in the PR for any change to
a path listed at the top of this file.

## 7. When you add or change a path people wait on

1. Add or extend a budget for it (requests, queries, writes).
2. If it reads the database, its queries are in the plan snapshots automatically; check the diff.
3. If it does real work on many items, add a timing case at two sizes (for example 5k and 20k), so
   growth faster than the data shows.
4. Run the reviewer: the performance-reviewer agent.

## 8. Keeping guidance current

`AgentGuidanceTest` runs in every build. It fails when a doc, rule, skill or agent names a file,
class, member, skill or agent that no longer exists, when a media server package has no coverage
area, or when a timing suite and its baseline do not match. A change that renames or moves code
fixes the guidance in the same PR. Names for code that is about to exist go in its `planned` list
and come out when the code lands.
