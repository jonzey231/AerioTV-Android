---
paths:
  - "app/src/main/java/com/aeriotv/android/core/guide/**"
  - "app/src/main/java/com/aeriotv/android/core/parser/**"
  - "app/src/main/java/com/aeriotv/android/feature/livetv/**"
---
# Live TV guide

- `docs/guide-semantics.md` defines channel identity, EPG matching, merge order, staleness, parsing
  and TV focus behavior for both platforms. Read the relevant section before changing any of them,
  and change the rule in that document first.
- A channel has one canonical id. It is never a tvg-id, a channel number or a bare integer.
- Programs are attached to channels once, at ingest. Nothing downstream guesses or re-derives.
- Do not group or sort program lists on the main thread; read `GuideIndex`.
- Parsing is streaming, never whole-file.
- The grid UI is under `feature/livetv/grid/`. Check D-pad and touch behavior.
