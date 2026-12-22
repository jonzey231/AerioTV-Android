---
paths:
  - "app/src/main/**"
  - "app/build.gradle.kts"
  - "perf/**"
  - "app/src/test/java/com/aeriotv/android/perf/**"
---
# Performance

`docs/Performance.md` says how performance is held. The build enforces it; these rules keep a
change from fighting the build.

- Nothing gets slower. Budgets, query plans and timing baselines fail the build on a regression.
  Fix the cause; never loosen a budget, raise a baseline or re-record a plan to make a change pass.
  An intended cost needs `-PbenchAllowSlower`, the number in the PR, and a maintainer's yes.
- A path people wait on (start, opening a screen, scrolling, opening a title, Play, refresh) gets a
  budget in the same change: requests, queries and writes counted with the fakes.
- Nothing runs before sign-in or setup. A second open of a screen reuses what the first read.
- Work grows with the data in pages or chunks, never per row; an unchanged refresh writes nothing.
- No disk or network on the main thread. No per-row or per-frame allocation, logging or lookups in
  lists, grids or the player.
- A new or changed query: read its plan diff under `perf/query-plans`. A new full scan of a large
  table needs an index.
- The performance skill says which checks a change needs. Run those, once, before saying it is done,
  and put the before and after table in the PR if you timed anything. Device benchmarks are optional.
- Use the performance-reviewer agent on any diff touching a path above.
