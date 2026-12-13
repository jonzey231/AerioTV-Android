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

## Results: conditional GET for the background refresh (plain M3U URLs)

`BackgroundRefreshSimulationTest`: one simulated day = 4 wakeups (6-hourly worker)
against `FakeFeedServer` (local HTTP, ETag / If-None-Match, counts bytes sent),
using the real `PlaylistFetcher` and parser. 17 MB feed. Bytes, requests and
parse counts are exact; the network-seconds column is MODELLED at 50 Mbit/s.

| scenario | strategy | requests | MB downloaded | parses | parse ms | modelled network s |
|---|---|---:|---:|---:|---:|---:|
| feed unchanged all day | always full (before) | 4 | 71 | 4 | 647 | 11.4 |
| feed unchanged all day | conditional GET (after) | 4 | 17 | 1 | 116 | 2.7 |
| feed changes before wakeup 3 | always full (before) | 4 | 71 | 4 | 418 | 11.4 |
| feed changes before wakeup 3 | conditional GET (after) | 4 | 35 | 2 | 223 | 5.6 |

Applies to plain M3U URL sources only (not Xtream, Dispatcharr, imported files or
get.php links), and only to the unattended worker; a tap on Refresh is unchanged.
The simulation exercises the fetch layer; the repository wiring itself is verified
on a device by the `refresh.unchanged` / `conditional=true unchanged=true` log lines.

## Results: Dispatcharr direct connect refresh

`DispatcharrBenchmarkTest`, old vs new on identical inputs in one run. Fixture rows
copy the field list of a live Dispatcharr 0.34.1 server (35 fields per channel);
sizes are that server's (7,894 channels, ~16,700 EPGData rows) plus a larger
provider-scale case. CPU/allocation only; no network is involved.

| step | rows | old wall ms / alloc MB | new wall ms / alloc MB |
|---|---:|---:|---:|
| channel list decode | 7,894 | 66 / 56 | 23 / 27 |
| channel list decode | 30,000 | 230 / 213 | 83 / 104 |
| EPGData decode | 16,746 | 26 / 30 | 8 / 12 |
| EPGData decode | 60,000 | 100 / 108 | 35 / 45 |
| guide timestamps, `Z` | 600k parses | 287 / 896 | 20 / 13 |
| guide timestamps, `+00:00` | 600k parses | 286 / 915 | 26 / 13 |
| channel sort | 7,894 | 2 / 0 | 2 / 0 |
| channel sort | 50,000 | 41 / 14 | 17 / 4 |

What changed: list endpoints decode straight into the DTO instead of building a
full JsonElement tree first (`decodeListPage`); channels are ordered with a key
computed once (`sortedForGuide`); grid timestamps use a fixed-width fast path
(`GridInstant`) with the old code as fallback. Equivalence tests:
`DispatcharrListDecodeTest`, `DispatcharrChannelOrderTest`, `GridInstantTest`.

Caveats: on a 7.9k-channel server this saves roughly 100 ms per refresh on the
test machine (more on a slower TV box); the allocation drop (about half) matters
more on memory-limited devices. The sort only matters at larger sizes. This JVM
accepts the `+00:00` form without throwing, so the timestamp gain here understates
older Android runtimes, where the old code threw per timestamp (see the comment on
`GridInstant`); that cannot be measured on a JVM.

## Independent confirmation (second machine, 20-core Windows laptop, full scale)

| case | wall ms | cpu ms | alloc MB |
|---|---:|---:|---:|
| panel parseFile + drop VOD/series (292k rows) | 613 | 531 | 429 |
| panel parseFile, keep every row | 561 | 515 | 379 |

| XMLTV dates (600k parses) | old wall ms | new wall ms |
|---|---:|---:|
| no zone | 2123 | 33 |
| with zone | 625 | 53 |
| mixed offsets | 485 | 43 |

Allocation matches the first machine exactly (429 / 379 MB); wall time varies by
machine, as expected. The old/new gap holds on both.

## Results: Dispatcharr VOD library walk

`DispatcharrBenchmarkTest.vodMoviesWalk`: 1,348 pages of 100 rows (the 134,733-movie
library of a live 0.34.1 server). Rows copy the live field list, including the nested
`logo` object the app never reads. Old = `JsonElement` tree then per-row decode;
new = direct decode (`decodeVodPage`, shared by movies and series). Equivalence is
pinned by `DispatcharrListDecodeTest.vodPages` (flat array, missing `results`, quoted
`count`, cross-host `next`, bad shapes).

| case | wall ms | cpu ms | alloc MB |
|---|---:|---:|---:|
| old JsonElement tree | 505 | 491 | 767 |
| new direct decode | 342 | 330 | 420 |

Decode only; the 1,348 requests dominate the real walk, and run on a one-thread
dispatcher, so the saving there is CPU and garbage on slow boxes.

## Results: whole refresh, end to end (Robolectric)

`RefreshEndToEndTest` runs the real `PlaylistRepository.refresh()` on the JVM under
Robolectric: real in-memory Room (SQLite), real fetcher and Dispatcharr client, a local
fake provider/Dispatcharr server (`FakeFeedServer`, `FakeDispatcharrServer`), and relaxed
stand-ins for collaborators a refresh never touches (`RefreshHarness`). No device or
emulator needed. The first run downloads Robolectric's Android jar from Maven Central.

Median of 15 refreshes after a warm-up, same test file run against the code from before
this PR and after it (4-core container; whole-process CPU because the work runs on
background threads):

| case | before wall ms | after wall ms | before cpu ms | after cpu ms |
|---|---:|---:|---:|---:|
| Dispatcharr direct connect, 7,894 channels + 16,746 EPG rows | 342 | 299 | 630 | 500 |
| plain M3U, 5,000 channels | 72 | 80 | 200 | 170 |

Reading: the Dispatcharr path improves about 13% wall and 21% CPU. The small M3U is
within noise (its parse was already ~20 ms). Still not covered: the XMLTV guide download
and parse, and real network latency.

## Result: guide cache write (found by the end-to-end harness)

`RefreshEndToEndTest.dispatcharrGuideLoadAndSave`: `loadEpg` (grid download, decode,
mapping) then `saveEpgToCache`, 7,894 channels x 8 programmes = 63,152 rows, 20 MB of grid
JSON. Median of 15, same machine.

| stage | before | after |
|---|---:|---:|
| `loadEpg` (fetch + decode + map) | ~290 ms | ~360 ms (noise) |
| `saveEpgToCache` (Room merge) | **15,232 ms** | **1,134 ms** |

Cause: `EpgProgrammeDao.mergeForPlaylist` deletes the present and future per channel, but
groups channels that share an identical time span into one `channelId IN (...)` delete.
Real guides carry whole-second, half-hour-aligned timestamps, so channels split into
thousands of small groups. With one channel in the list SQLite seeks the
`(playlistId, channelId, startMillis)` index; with two or more it picks
`(playlistId, endMillis, startMillis)` and scans every row the playlist owns that ends
after `from`. 5,607 deletes x 63k rows = 32 s of delete time on this machine. The fix is a
unary plus on `endMillis` in that one query (a planner hint, same meaning), which pins it to
the channel index: the same 5,607 deletes take 79 ms.

`EpgMergeEquivalenceTest` checks the merged rows against the plain-SQL delete over 24
randomised feeds (aligned and jittered); `EpgSaveBenchmarkTest.spanDeleteUsesTheChannelIndex`
fails if the plan ever goes back to the end-time index. In-memory SQLite here; an on-disk
database on a TV box will be slower in absolute terms, and this scan is CPU, so the gap should
hold or widen.

## Result: XMLTV parse (baseline, no change made)

`XmltvParseBenchmarkTest`, under Robolectric (`XMLTVParser` uses `android.util.Xml`).
Fixture: provider-shaped guide, 3,000 channels x 100 programmes = 300,000 programmes, 134 MB
(`-Pperf.scale=1.0`; default scale 0.25 is a quarter of that). Two full-scale runs:

| case | wall ms | cpu ms | alloc MB |
|---|---:|---:|---:|
| keep every programme | 1215 - 1382 | 1113 - 1252 | 849 |
| keep 10% (playlist matches 1 in 10 channels) | 833 - 1124 | 803 - 1106 | 546 |
| gzip on disk (6 MB), keep every programme | 1179 - 1323 | 1081 - 1233 | 849 |
| floor: bare pull-parser loop reading names and text, no mapping | 675 - 715 | 652 - 694 | 513 |

Reading: about 250k programmes/s and 130 MB/s on this machine. The XML pull parser alone is
roughly half the keep-all time and 60% of its allocation, so the parser's own code adds at most
~45% on top of a floor it cannot go below. Skipped programmes (the 10% case) are cheap, as the
code comments claim, but still pay for tokenising. Run-to-run noise here is large (the 10% case
moved 833 -> 1124 ms between runs); take comparisons from one session. XMLTV is only read for
M3U and Xtream playlists with an EPG URL and for Dispatcharr's optional upstream layering, not
for a Dispatcharr direct-connect grid.

**Tried and rejected: skipping text work in tags nothing reads.** The parser built a String
for every whitespace TEXT event and every END_TAG trim, which looked wasteful on pretty-printed
feeds. A flag-stack version that skipped it produced byte-identical output (see
`XmltvParserGoldenTest`) but no measurable gain on compact or pretty-printed 300k-programme
fixtures (pretty keep-all 1521 ms new vs 1484 ms old; compact 1213 vs 1312, inside the
run-to-run noise above), so it was not shipped. `XmltvParserGoldenTest` and the pretty-printed
cases in `XmltvParseBenchmarkTest` stay, so a future parser change is checked for identical
output and measured against these numbers.

## Result: background day-chunk walk (measured, no change made)

`DayChunkWalkTest` against a fake Dispatcharr 0.34 that honours the grid's `start`/`end`
window (`DispatcharrFixtures.epgGridWindowHandler`). Runs only for servers >= 0.30, after the
live -1h..+24h window has painted. 2,000 channels, one-hour programmes, data from -3 to +6 days,
All Available mode (two consecutive empty days end each direction). Two runs:

| | run 1 | run 2 |
|---|---:|---:|
| chunk requests, first launch | 11 | 14 |
| rows merged / grid bytes | 387k / 163 MB | 432k / 180 MB |
| walk wall, first launch | 9.8 s | 12.4 s |
| per chunk (incl. the fixed 250 ms pause) | 894 ms | 889 ms |
| live window load (paint path) | 486 ms | 520 ms |
| live load on the next launch | 3,503 ms (one-off, not repeated) | 300 ms |

Reading: about 640 ms of real work per 48k-row day on this machine, in line with the guide
save benchmark, on the two low-priority `EpgWork` threads, and the live paint is unaffected.
The pause between chunks is deliberate and the walk is the throttled, backgrounded design, so
nothing was changed. The next launch fetches only the days that are missing or stale; the 2-4
requests it did make were the empty "end of data" days on each side, which return no rows
(a few hundred bytes each). The always-on guard `secondWalkFetchesNothingWhenCoverageIsFresh`
pins that a fresh-coverage launch re-fetches no real day. The 3.5 s live-load reading in run 1
did not repeat in run 2, so it is treated as noise (a GC pause), not a finding.

## Result: channel snapshot write and read (no change made)

`SnapshotWriteBenchmarkTest`: `saveChannelsToCache` (delete the playlist's snapshot, insert
the list in 2,000-row chunks, one transaction) on an existing snapshot, Dispatcharr-shaped
rows, median-ish of 3 after a warm-up, in-memory SQLite:

| channels | write ms | read all back ms | touch `fetchedAt` only ms |
|---:|---:|---:|---:|
| 7,894 (your server) | 115 - 150 | 75 - 140 | 5 |
| 53,000 | 420 - 450 | 1,040 - 1,110 | 22 |
| 100,000 | 660 - 960 | 2,250 - 2,890 | 45 - 58 |

Reading: the write is linear (about 4 - 7 microseconds a row) and small; 120 ms at your size.
The idea of skipping the rewrite when the list is unchanged does not pay: the only way to know
is to read the snapshot back and compare, and the read costs 1 - 4x the write, so an
unchanged list would get slower and a changed one never faster. Skipping on a stored content
hash would be cheap but can leave the table stale or empty if anything else touched it
(`setRadio`, a profile delete), for a saving of ~120 ms. Left alone.

What the numbers do point at is the READ (`loadCachedChannels`, the cold-launch rail paint):
about 1.1 s for 53k rows and 2.5 s for 100k here. Robolectric's cursor path is not Android's,
so treat that as a pointer to check on a device (`[PERF-REFRESH]` / launch logs), not a result.

## Result: guide-key hash and the catch-up history window

Found by measuring `saveEpgToCache` on a ten-programme save with a channel snapshot present,
so the snapshot work is all there is to see (`SnapshotWriteBenchmarkTest`).

1. `saveEpgToCache` builds the catch-up history window on EVERY call by reading every
   profile's whole snapshot rows, turning each into an `M3UChannel` and deriving its guide key.
   The background guide walk saves once per day-chunk, so it repeated. It now reads only the
   three columns it uses (`channelId`, `url`, `catchupDays`) through the shared
   `guideChannelIdOf`, so the key logic cannot drift.
2. `sha1Hex` (the guide key of every non-Dispatcharr channel, derived in the catch-up window,
   identity hash, match maps and snapshot restore) hex-encoded with `String.format("%02x")`
   per byte, 20 calls per channel. It is now a lookup table, byte-for-byte identical output
   (checked against the old implementation, including empty, padded and non-ASCII input).

| | before | after |
|---|---:|---:|
| `sha1Hex` x 53,000 urls | 273 ms, 558 MB | 9 ms, 28 MB |
| history window per EPG save, 53,000-channel snapshot | ~420 ms | ~85 ms |
| history window per EPG save, 7,894-channel snapshot | ~70 ms | ~38 ms |

## Running the harnesses, and what guards what

Timing benchmarks are opt-in so a normal test run stays fast and machine-independent:

    ./gradlew :app:testGithubDebugUnitTest -Pperf.run=true                     # all benchmarks
    ./gradlew :app:testGithubDebugUnitTest -Pperf.run=true -Pperf.scale=1.0    # full-size fixtures

Always on in every test run (no timing thresholds that depend on the machine):

| guard | catches |
|---|---|
| `EpgMergeEquivalenceTest` | the guide merge deleting different rows than plain SQL |
| `EpgSaveBenchmarkTest.spanDeleteUsesTheChannelIndex` | the delete's query plan going back to the end-time index scan |
| `EpgSaveBenchmarkTest.mergeDoesNotDegradeWhenChannelsShareSpans` | the 19x slowdown when channels share spans (a RATIO, so it holds on any machine; verified to fail with the old query) |
| `RefreshEndToEndTest.dispatcharrRefreshRequestBudget` | an accidental extra request per list endpoint per refresh |
| `BackgroundRefreshSimulationTest` | the conditional-GET path re-downloading an unchanged feed |
| `M3UParserEquivalenceTest`, `XmltvDateTest`, `GridInstantTest`, `DispatcharrListDecodeTest`, `DispatcharrChannelOrderTest`, `GuideKeyHashBenchmarkTest` (equivalence part) | each optimised function matching the code it replaced |

## Result: a refresh on a server with a real round trip (VPN, remote host)

A direct-connect refresh used to make its requests one after another: whoami, capability
probe, server version, then groups, account-profile membership, EPG data, EPG sources and the
channel list. On a LAN that is invisible; with a round trip it is the whole refresh.
`RefreshEndToEndTest.dispatcharrRefreshOverARemoteLink` serves a 2,000-channel lineup with
100 ms added to every request (median of 5):

| step | refresh wall time |
|---|---:|
| before | 832 ms |
| the six independent list lookups run together (`fetchChannelsFor`) | 500 ms |
| + whoami overlaps the capability probe, server version overlaps the channel fetch | 361 ms |

The two `users/me` reads stay separate requests (they differ on purpose: one is the channel-
profile filter input, the other the capability snapshot with its own child-seal handling); they
just no longer wait for each other. The client still caps connections per host, so work overlaps
in pairs and never bursts against the server. Failure rules are unchanged per request: the
account-profile membership fetch still fails the whole load (fail-closed, nothing widens), the
user-chosen profile and the two guide-key lookups still fall back quietly.
`RefreshEndToEndTest.accountProfileFilterStaysFailClosed` runs in every test run and pins both
outcomes: members only when the membership answers, a failed refresh when it does not.

## Compression (client side verified; the server decides)

`RefreshEndToEndTest.clientNegotiatesGzipAndDecodesIt` (always on): the client sends
`Accept-Encoding: gzip` and decodes a compressed Dispatcharr response. The one refresh below
(7,894 channels, 16,746 EPG rows) put 8,529,902 bytes on the wire uncompressed and 715,794 with
gzip, 8%. The app cannot compress for the server: a Dispatcharr (or the proxy in front of it)
that sends JSON uncompressed costs every remote, VPN and mobile-data user roughly 12x the bytes.
Check with `curl.exe -s -o NUL -D - -H "Accept-Encoding: gzip" -H "X-API-Key: ..." <server>/api/channels/channels/`
and look for `Content-Encoding: gzip`.

## Not measured yet (needs a device)

- Room snapshot write (`snapshot.write`) and the download.
- The manual Refresh button also force-reloads the whole guide
  (`PlaylistViewModel.refreshPlaylist` -> `loadEpgIfConfigured(forceRefresh = true)`).
  Probably the largest cost on big playlists; take a baseline with the
  `[PERF-REFRESH]` lines before changing it.
