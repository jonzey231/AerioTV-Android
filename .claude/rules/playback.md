---
paths:
  - "app/src/main/java/com/aeriotv/android/core/playback/**"
  - "app/src/main/java/com/aeriotv/android/feature/player/**"
  - "app/src/main/java/com/aeriotv/android/feature/multiview/**"
  - "app/src/main/java/com/aeriotv/android/feature/miniplayer/**"
---
# Playback (Media3 / ExoPlayer)

- One `ExoPlayer` is held by `AerioExoPlayerHolder` so it survives fullscreen, mini player and
  channel changes. Detach surfaces rather than releasing it; only an explicit close destroys it.
- Avoid opening a second GET for a live channel already playing. It creates a new Dispatcharr
  client and can hit stream limits or a 503.
- A Dispatcharr 503 has two meanings, "stopping, retry the same URL" and "no stream, move on". See
  `Dispatcharr503.kt`.
- Failure text shown to users goes through `PlaybackFailureCopy`. No raw errors, URLs, hosts or
  server messages on screen: screenshots must not expose a user's server.
- Read the header comment of a class before changing it. Many record a measured failure and an
  approach that was already tried and rejected.
- Keep timing and recovery decisions as pure classes (like `StallOverlayPolicy`) with unit tests.
