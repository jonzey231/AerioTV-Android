---
paths:
  - "app/src/main/java/com/aeriotv/android/core/playback/**"
  - "app/src/main/java/com/aeriotv/android/core/timeshift/**"
  - "app/src/main/java/com/aeriotv/android/feature/player/**"
---
# Playback performance

- Per-frame and per-read code allocates nothing and boxes nothing.
- Never hold a lock across I/O on the loader thread.
- UI does not poll the player during steady playback; use `Player.Listener`.
- Measure before and after with the `perf-measure` skill.
- Run the `perf-reviewer` agent before opening a PR.
