---
paths:
  - "app/src/main/java/com/aeriotv/android/core/data/**"
  - "app/src/main/java/com/aeriotv/android/core/di/DatabaseModule.kt"
  - "app/src/main/java/com/aeriotv/android/core/network/**"
  - "app/src/main/java/com/aeriotv/android/core/security/**"
---
# Data, network and credentials

- A Room entity or index change bumps `version` in `AerioDatabase` and adds a `Migration` to
  `DatabaseModule`, registered in `addMigrations`. Users must not lose data on update.
- Dispatcharr throttles failed API-key attempts per IP and then rejects valid keys too. Send requests
  through the existing gate and auth broker; do not add your own retry loop on 401 or 429.
- Stored credentials are encrypted with `CredentialCipher`.
- Anything logged may end up in a bug report. Use the sanitized loggers and extend `LogSanitizer`
  if you add a new credential shape.
- Playlist-supplied URLs are untrusted. Images go through `SafeUrlInterceptor`.
