## Faster playlist and guide refresh, with benchmarks

Refreshing large playlists was slow and used a lot of memory. This branch finds where the time goes, fixes the parts that are measurably slow, and keeps the harness so it cannot regress.

**What changed (each item has measured before/after below)**
- M3U parsing: a single-pass scanner replaces per-line regex work.
- XMLTV and grid timestamps: hand-written parsers replace `SimpleDateFormat`/`Instant.parse` (600k parses: 1,722 -> 33 ms).
- Dispatcharr channel and VOD list decode straight from the body, no intermediate tree.
- Background refresh uses a conditional GET and skips re-downloading an unchanged playlist.
- Guide cache write: 15.2 s -> 1.1 s for 63k rows (a planner hint stops SQLite scanning the whole table once per delete group).
- Guide-key hashing and the EPG history window no longer allocate per channel.
- Direct-connect refresh issues independent requests in parallel (over a 100 ms link: 832 -> 361 ms).

**What was measured and deliberately not changed:** the channel snapshot write, XMLTV parser internals, the day-chunk guide walk. Evidence is below so nobody has to redo it.

**Tests that stay:** equivalence tests prove the new code returns the same output as the old; always-on guards pin request counts, query plans and ratios; timing benchmarks are opt-in (`-Pperf.run=true`). See `docs/perf/README.md`.

Numbers are from a JVM fixture harness on a 4-core container: counts are exact, CPU is real, network latency is modelled. They are not TV-box timings.

---

## Benchmark evidence

### Benchmark evidence per commit

Every number below comes from a test in this PR (`app/src/test/.../perf`, `.../parser`). To rerun: see `docs/perf/README.md`. Machine A = 4-core Xeon container, machine B = 20-core Windows laptop. Compare ratios, not absolutes.

### `2d7e5c8` Hand-rolled #EXTINF attribute scanner
Equivalence to the old regex: `M3UParserEquivalenceTest`, real lines + 200k fuzzed lines, all pass.

Machine A, 73,000-row panel fixture, before vs after (one benchmark run each, median of 5 inside):

| case | wall ms | cpu ms | alloc MB |
|---|---:|---:|---:|
| panel parse + drop VOD/series, before | 279 | 259 | 215 |
| panel parse + drop VOD/series, **after** | **129** | **107** | **107** |
| keep every row, before | 297 | 275 | 202 |
| keep every row, **after** | **113** | **101** | **94** |
| plain 5k-channel M3U, before | 22 | 18 | 15 |
| plain 5k-channel M3U, **after** | **8** | **8** | **7** |

Full scale (292,000 rows, 72 MB), after only. There is no full-scale "before"; the ratio above is the evidence.

| machine | wall ms | cpu ms | alloc MB |
|---|---:|---:|---:|
| A | 571 | 484 | 429 |
| B | 613 | 531 | 429 |

Allocation is identical on both machines (deterministic).

The UTF-8 pre-pass measured at 14 ms of ~280 ms (~5%), so it was left alone.

### `2a79c88` XMLTV timestamp fast path
Equivalence to `SimpleDateFormat`: `XmltvDateTest` (fixed, year-sweep and two fuzz suites), all pass; unusual shapes fall back to the old code.

600,000 parses, old vs new in the same run:

| shape | A old ms | A new ms | B old ms | B new ms |
|---|---:|---:|---:|---:|
| no zone | 1722 | **33** | 2123 | **33** |
| `+0000` | 318 | **39** | 625 | **53** |
| mixed offsets | 332 | **43** | 485 | **43** |

Allocation, machine A: 1961 / 580 / 580 MB old vs 13 MB new.

### `8cf3503` Conditional GET for the background refresh (plain M3U URLs)
`BackgroundRefreshSimulationTest`: one simulated day = 4 worker wakeups against a local ETag server, real fetcher and parser. Bytes, requests and parse counts are exact. The network-seconds column is **modelled** at 50 Mbit/s, not measured.

| scenario | strategy | requests | MB downloaded | parses | parse ms | modelled net s |
|---|---|---:|---:|---:|---:|---:|
| feed unchanged | always full (before) | 4 | 71 | 4 | 647 | 11.4 |
| feed unchanged | conditional (after) | 4 | **17** | **1** | **116** | **2.7** |
| feed changes before wakeup 3 | always full (before) | 4 | 71 | 4 | 418 | 11.4 |
| feed changes before wakeup 3 | conditional (after) | 4 | **35** | **2** | **223** | **5.6** |

### What this does not prove
- The simulation covers the fetch layer. The repository wiring (`fetchM3uIfChanged`, skipping the snapshot rewrite on 304) compiles but has no JVM test; it needs a device run. The log lines to look for: `refresh.unchanged` and `conditional=true unchanged=true`.
- Only plain M3U URL sources benefit. Xtream, Dispatcharr, imported files and `get.php` links are unchanged, and a tap on Refresh is unchanged.
- XMLTV XML parsing, Room writes and real network time are not measured here; `[PERF-REFRESH]` log lines cover those on a device.
- `1bdeb94`, `c1aaa7a` and `40e380a` add instrumentation, fixtures, docs and a build fix (benchmark `-P` properties now reach the test JVM). They change no runtime behaviour.

### `6f35ac1` Dispatcharr direct-connect refresh: benchmark evidence

Three changes on the Dispatcharr path, each with an equivalence test against the exact old code and a benchmark on fixtures that copy the field list of a live Dispatcharr 0.34.1 server (35 fields per channel row). Sizes are that server's: 7,894 channels, ~16,700 EPGData rows. A larger provider-scale case is included. CPU and allocation only; no network is involved. Old vs new in the same run, 4-core Xeon container:

| step | rows | old wall ms / alloc MB | new wall ms / alloc MB |
|---|---:|---:|---:|
| channel list decode | 7,894 | 66 / 56 | **23 / 27** |
| channel list decode | 30,000 | 230 / 213 | **83 / 104** |
| EPGData decode | 16,746 | 26 / 30 | **8 / 12** |
| EPGData decode | 60,000 | 100 / 108 | **35 / 45** |
| guide timestamps (`Z`) | 600k parses | 287 / 896 | **20 / 13** |
| guide timestamps (`+00:00`) | 600k parses | 286 / 915 | **26 / 13** |
| channel sort | 7,894 | 2 / 0 | 2 / 0 (no change) |
| channel sort | 50,000 | 41 / 14 | **17 / 4** |

Equivalence: `DispatcharrListDecodeTest` (6), `DispatcharrChannelOrderTest` (2, ties and nulls), `GridInstantTest` (4: real shapes, edge cases, day sweep, 300k fuzzed inputs). All pass.

### What this does and does not show
- **Modest at this server size.** Roughly 100 ms saved per refresh on this machine for a 7.9k-channel server; more on a slower TV box. Allocation roughly halves in the decode steps, which matters more on memory-limited devices. The sort only matters at larger sizes.
- **Timestamps are understated.** This JVM accepts the `+00:00` form without throwing; the code comment says older Android runtimes throw per timestamp. That gain cannot be measured on a JVM.
- **Not measured:** network time, the guide download and Room writes. Those need `[PERF-REFRESH]` lines from a device.

### Full test suite
1,414 tests, 4 failing: `RedirectAuthStandInTest` ("Connection reset"). I ran that class on the previous commit (`8cf3503`) with my changes set aside and the same 4 fail, so it is this container's proxy setup, not this change. The other 1,410 pass.

### VOD library walk (commit pushed to this branch)

Movies and series pages now decode directly instead of building a `JsonElement` tree first. Fixture rows copy the live Dispatcharr 0.34.1 field list, including the nested `logo` object the app never reads.

| 1,348 pages x 100 movies (134,733 library) | wall ms | cpu ms | alloc MB |
|---|---:|---:|---:|
| old JsonElement tree | 505 | 491 | 767 |
| new direct decode | 342 | 330 | 420 |

`DispatcharrListDecodeTest.vodPages` pins the new reader to the old one (flat array, missing `results`, quoted `count`, cross-host `next`, bad shapes). The 198 network/VOD tests pass except the 4 known environmental `RedirectAuthStandInTest` failures, which fail the same way without my changes. This is decode CPU and garbage only. The 1,348 requests still dominate the real walk.

### Whole-refresh benchmark, no device needed (Robolectric)

The real `PlaylistRepository.refresh()` now runs on the JVM against real in-memory Room and a fake provider/Dispatcharr server. Same test file, run on the pre-PR code and on this branch. Median of 15 refreshes after warm-up, 4-core container.

| case | before wall ms | after wall ms | before cpu ms | after cpu ms |
|---|---:|---:|---:|---:|
| Dispatcharr direct connect, 7,894 channels + 16,746 EPG rows | 342 | 299 | 630 | 500 |
| plain M3U, 5,000 channels | 72 | 80 | 200 | 170 |

Dispatcharr improves about 13% wall and 21% CPU on the full path. The 5k M3U is within noise. Not covered yet: the XMLTV guide download/parse and real network latency. Absolute times are this machine, not a TV box.

### Guide cache write: 15.2 s -> 1.1 s (found by the new end-to-end harness)

Extending the Robolectric harness to the guide path (`loadEpg` then `saveEpgToCache`, 7,894 channels x 8 programmes = 63,152 rows) showed the Room merge dominating:

| stage | before | after |
|---|---:|---:|
| `loadEpg` (grid fetch + decode + map) | ~290 ms | ~360 ms (noise) |
| `saveEpgToCache` (Room merge) | 15,232 ms | 1,134 ms |

Cause: `mergeForPlaylist` deletes each channel's present and future in groups of channels that share a time span. Real guides use whole-second, aligned timestamps, so the groups are small (2-6 channels). With one channel in the `IN` list SQLite seeks the channel index; with two or more it picks `(playlistId, endMillis, startMillis)` and scans every row the playlist owns that ends after `from`. 5,607 deletes x 63k rows = 32 s of delete time here. A unary plus on `endMillis` in that query pins it to the channel index: same 5,607 deletes take 79 ms.

Safety: `EpgMergeEquivalenceTest` compares the merged rows against the plain-SQL delete over 24 randomised feeds (aligned and jittered), and `spanDeleteUsesTheChannelIndex` fails if the plan regresses. Full suite: 1,422 tests, only the 4 known environmental `RedirectAuthStandInTest` failures.

Caveat: in-memory SQLite on a 4-core container. A TV box with on-disk SQLite will differ in absolute terms; this scan is CPU-bound, so I expect the gap to hold or widen. Worth checking with the `[EPG] cache save` log line on the device.

### XMLTV parser baseline (no code change)

New `XmltvParseBenchmarkTest` (Robolectric, since the parser uses `android.util.Xml`). Provider-shaped fixture: 3,000 channels x 100 programmes = 300k programmes, 134 MB. Two full-scale runs, 4-core container:

| case | wall ms | alloc MB |
|---|---:|---:|
| keep every programme | 1215 - 1382 | 849 |
| keep 10% of channels | 833 - 1124 | 546 |
| gzip (6 MB on disk), keep all | 1179 - 1323 | 849 |
| floor: bare pull-parser loop, no mapping | 675 - 715 | 513 |

About 250k programmes/s. The XML pull parser alone is roughly half the keep-all time and 60% of the allocation, so our own code can add at most ~45% over a floor it cannot go below. Skipping unmatched channels works as documented. Run-to-run noise is large, so I am not claiming any improvement here, only recording the baseline. XMLTV is used for M3U and Xtream playlists with an EPG URL, not for a Dispatcharr direct-connect grid.

### Channel snapshot write: measured, deliberately not changed

New `SnapshotWriteBenchmarkTest` (Robolectric, in-memory SQLite, Dispatcharr-shaped rows):

| channels | write ms | read all back ms | touch `fetchedAt` ms |
|---:|---:|---:|---:|
| 7,894 | 115 - 150 | 75 - 140 | 5 |
| 53,000 | 420 - 450 | 1,040 - 1,110 | 22 |
| 100,000 | 660 - 960 | 2,250 - 2,890 | 45 - 58 |

The write is linear and small (about 120 ms at the live server's size). Skipping an unchanged rewrite would need a read-and-compare, and reading costs 1 - 4x the write, so it would make the unchanged case slower. A stored-hash shortcut would save ~120 ms but can leave the table stale or empty if anything else touched it. Not worth the risk.

The read side (`loadCachedChannels`, the cold-launch rail paint) is the number worth checking on a device: ~1.1 s for 53k rows here. Robolectric's cursor path is not Android's, so that is a pointer, not a result.

### Guide-key hash and EPG history window, plus regression guards

Two more costs found by the Robolectric harness, both independent of which server type is used:

| | before | after |
|---|---:|---:|
| `sha1Hex` x 53,000 URLs (guide key of every non-Dispatcharr channel) | 273 ms, 558 MB | 9 ms, 28 MB |
| history window built per `saveEpgToCache`, 53,000-channel snapshot | ~420 ms | ~85 ms |
| same, 7,894-channel snapshot | ~70 ms | ~38 ms |

- `sha1Hex` hex-encoded with `String.format("%02x")` per byte (20 calls per channel). Now a lookup table; output is byte-for-byte identical (tested against the old code, incl. empty, padded and non-ASCII input).
- Every `saveEpgToCache` read every profile's whole snapshot rows and mapped each to a channel just to learn `channelId`, `url` and `catchupDays`. The background guide walk saves once per day-chunk, so it repeated. It now reads those three columns and derives the key through the same `guideChannelIdOf` the channel path uses.

**Keeping it from regressing.** Timing benchmarks are now opt-in (`-Pperf.run=true`) so normal runs stay fast and machine-independent. Always on: the merge equivalence test, the query-plan assertion, a *ratio* guard for the merge (whole-second vs jittered timestamps; I reintroduced the old query and it failed at 13,969 ms vs 731 ms), a request-budget check for a direct-connect refresh, and the equivalence tests for every optimised function. Details and the run commands are in `docs/perf/README.md`.

Full suite: 1,424 tests, 36 skipped (the opt-in benchmarks), only the 4 known environmental `RedirectAuthStandInTest` failures.

### Refresh over a real round trip: 832 ms -> 361 ms (-57%)

A direct-connect refresh made its requests strictly in sequence. On a LAN that is invisible; on a VPN or remote host it is the whole refresh. Measured with the Robolectric harness against a fake Dispatcharr server that adds 100 ms to every request (2,000 channels, median of 5):

| step | refresh wall time |
|---|---:|
| before | 832 ms |
| groups, account-profile membership, chosen profile, EPG data, EPG sources and channel list fetched together | 500 ms |
| + whoami overlaps the capability probe; server-version read overlaps the channel fetch | 361 ms |

What changed, specifically:
- `fetchChannelsFor` (Dispatcharr branch): the six independent lookups run in a `coroutineScope`. A failure that used to propagate (groups, account-profile membership, channel list) still does and cancels its siblings; the ones that used to fall back quietly (chosen profile, the two guide-key lookups) still do.
- `refresh()`: whoami and the capability probe overlap; the server-version read overlaps the channel fetch.
- The two `users/me` reads are deliberately still two requests (different child-seal handling and consumers).
- The HTTP client still caps connections per host, so this overlaps pairs; it never bursts against the server.

**Child safety:** `RefreshEndToEndTest.accountProfileFilterStaysFailClosed` runs in every test run: members only when the membership answers, a *failed refresh* (prior list kept) when it does not.

Not a LAN win (a few ms per request there); it matters for remote, VPN and mobile-data users.

### XMLTV parse trim: tried, measured, not shipped

Idea: stop building a String for whitespace TEXT events and END_TAG trims in tags nothing reads (pretty-printed feeds). I prototyped it with a golden-digest test recorded against the unmodified parser; output was byte-identical.

Measured at 300k programmes, one session, old vs new parser:

| case | old wall ms | new wall ms |
|---|---:|---:|
| compact, keep all | 1312 | 1213 |
| compact, filtered 10% | 906 | 745 |
| pretty-printed, keep all | 1484 | 1521 |
| pretty-printed, filtered 10% | 901 | 822 |

The pretty-printed cases, where the trim should help most, show no gain, and the rest is inside run-to-run noise. So the parser change is reverted. Kept: `XmltvParserGoldenTest` (identical-output guard) and pretty-printed benchmark cases, so future parser changes are checked. Details in `docs/perf/README.md`.

### Day-chunk walk (Dispatcharr >= 0.30): measured, no change needed

Fake server honouring the grid's `start`/`end`; 2,000 channels, 24 programmes/channel/day, data -3..+6 days, All Available.

| | run 1 | run 2 |
|---|---:|---:|
| chunk requests, first launch | 11 | 14 |
| rows / grid bytes | 387k / 163 MB | 432k / 180 MB |
| walk wall | 9.8 s | 12.4 s |
| per chunk (incl. fixed 250 ms pause) | 894 ms | 889 ms |
| live window load (paint path) | 486 ms | 520 ms |

About 640 ms of real work per 48k-row day, on the throttled low-priority threads, with the live paint unaffected. The pause is by design, so nothing was changed. A relaunch fetched only the empty end-of-data days (2-4 requests, no rows). One 3.5 s live-load reading on a relaunch did not repeat, so I treat it as noise.

Added: `DayChunkWalkTest` (always-on guard that a fresh-coverage launch re-fetches no real day; opt-in timing) and the day-windowed fake grid. Details in `docs/perf/README.md`.

---

🤖 Generated with [Claude Code](https://claude.com/claude-code)

https://claude.ai/code/session_01HgNcmteeWdpwpcRcGsbpia
