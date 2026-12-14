---
paths:
  - "app/src/main/java/com/aeriotv/android/core/cast/**"
  - "app/src/main/java/com/aeriotv/android/feature/cast/**"
---
# Cast and companion remote

- `AerioCastSender` picks the receiver: `ANDROID_TV_APP` (the TV tunes itself, see
  `docs/cast-connect.md`) or `WEB_RECEIVER` (the phone proxies HLS from `hlsproxy/`).
- The sender never sends credentials or a stream URL to the native TV receiver. The TV resolves the
  channel against its own playlist.
- Custom namespace command shapes are in `CastControl.kt` and are shared with the web receiver
  (`receiver.html` on the `gh-pages` branch) and the Apple sender. Change them on all sides.
- `multiview/` composites tiles for casting. `companion/` is the AerioTV Remote.
- Remuxer and proxy changes need a unit test under `app/src/test/.../core/cast/`.
- An empty `CAST_RECEIVER_APP_ID` disables Cast. The app must still build and run that way.
