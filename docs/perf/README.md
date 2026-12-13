# Refresh performance

Fixture benchmarks and stage timing for playlist refresh. Numbers are only
comparable between runs on the same machine; compare ratios, not absolutes.

## Run

```bash
./gradlew :app:testGithubDebugUnitTest --tests '*M3uParseBenchmarkTest*' -Dperf.scale=0.25 -i
./gradlew :app:testGithubDebugUnitTest --tests '*M3uParseBenchmarkTest*' -Dperf.scale=1.0 -i   # full 53k live + 194k VOD + 45k series panel
```

Output: `app/build/reports/perf/m3u-parse.md`. Each case is a median of 5 runs after
1 warm-up; alloc is bytes allocated by the measuring thread. Fixtures are
deterministic (`M3uFixtures`, fixed seed).

`M3UParserEquivalenceTest` pins the attribute scanner to the regex it replaced
(real-world lines plus 200k fuzzed lines). Run it with any parser change.

On a device, grep `[PERF-REFRESH]` (log tag `PerfRefresh`) for the same stages:
`download.*`, `parse.*`, `snapshot.distinct`, `snapshot.write`, `refresh.total`.

## Results: hand-rolled #EXTINF attribute scanner

Scale 0.25 (73,000 rows, 17 MB), 4-core Xeon 2.3 GHz, JVM, one benchmark run each.

| case | wall ms before | after | cpu ms before | after | alloc MB before | after |
|---|---:|---:|---:|---:|---:|---:|
| panel parseFile + drop VOD/series | 279 | 129 | 259 | 107 | 215 | 107 |
| panel parseFile, keep every row | 297 | 113 | 275 | 101 | 202 | 94 |
| plain 5k-channel M3U | 22 | 8 | 18 | 8 | 15 | 7 |

About 2x faster and half the allocation on the parse step.

The UTF-8 pre-pass in `parseFile` costs 14 ms (about 5% of the parse), so
removing it is not worth the complexity.

## Not measured yet (needs a device)

- XMLTV parse and guide write: `XMLTVParser` uses `android.util.Xml`, which a JVM test cannot run.
- Room snapshot write (`snapshot.write`) and the download.
- The manual Refresh button also force-reloads the whole guide
  (`PlaylistViewModel.refreshPlaylist` -> `loadEpgIfConfigured(forceRefresh = true)`).
  Probably the largest cost on big playlists; take a baseline with the
  `[PERF-REFRESH]` lines before changing it.
