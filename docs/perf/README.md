# Refresh performance

Fixture benchmarks and stage timing for playlist refresh. Numbers are only
comparable between runs on the same machine; compare ratios, not absolutes.

## Run

```bash
./gradlew :app:testGithubDebugUnitTest --tests '*M3uParseBenchmarkTest*' --tests '*XmltvDate*'
./gradlew :app:testGithubDebugUnitTest --tests '*M3uParseBenchmarkTest*' -Pperf.scale=1.0   # full 53k live + 194k VOD + 45k series panel
```

Use `-P` (not `-D`) for `perf.scale`. In PowerShell quote it: `"-Pperf.scale=1.0"`
(unquoted, PowerShell splits at the dot). Tables print to the console; they are
also written to `app/build/reports/perf/*.md`.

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

Full scale (292,000 rows, 72 MB), after the change only: parse + drop VOD/series
571 ms wall, 429 MB allocated. No full-scale "before" was taken; the 0.25 ratios above stand.

## Results: XMLTV timestamp parsing (`XmltvDate`)

600,000 parses (300k programmes x start/stop), old `SimpleDateFormat` code vs new,
same inputs, same run. Both give identical answers on every input
(`XmltvDateTest`: fixed, swept and fuzzed cases).

| timestamp shape | wall ms old | new | alloc MB old | new |
|---|---:|---:|---:|---:|
| no zone (`20240101120000`) | 1722 | 33 | 1961 | 13 |
| `... +0000` | 318 | 39 | 580 | 13 |
| mixed offsets | 332 | 43 | 580 | 13 |

Zone-less feeds were the worst case: the old code threw and caught a
ParseException on every call. About 50x faster there, 8x on the others. This is
only the date step; the XML pull-parse around it is unchanged and not yet measured.

## Not measured yet (needs a device)

- XMLTV parse and guide write: `XMLTVParser` uses `android.util.Xml`, which a JVM test cannot run.
- Room snapshot write (`snapshot.write`) and the download.
- The manual Refresh button also force-reloads the whole guide
  (`PlaylistViewModel.refreshPlaylist` -> `loadEpgIfConfigured(forceRefresh = true)`).
  Probably the largest cost on big playlists; take a baseline with the
  `[PERF-REFRESH]` lines before changing it.
