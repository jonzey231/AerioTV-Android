---
paths:
  - "app/src/main/java/com/aeriotv/android/core/media/**"
  - "app/src/main/java/com/aeriotv/android/feature/mediaserver/**"
  - "app/src/main/java/com/aeriotv/android/feature/detail/**"
  - "app/src/main/java/com/aeriotv/android/feature/movies/**"
  - "app/src/main/java/com/aeriotv/android/feature/ondemand/**"
  - "app/src/main/java/com/aeriotv/android/feature/player/**"
  - "app/src/main/java/com/aeriotv/android/feature/watchprogress/**"
  - "app/src/main/java/com/aeriotv/android/feature/settings/**"
  - "app/src/main/java/com/aeriotv/android/Navigation.kt"
  - "app/src/main/java/com/aeriotv/android/core/sync/**"
  - "app/src/main/java/com/aeriotv/android/core/debug/LogSanitizer.kt"
  - "app/src/main/java/com/aeriotv/android/core/di/MediaServerModule.kt"
  - "app/src/main/java/com/aeriotv/android/core/data/db/AerioDatabase.kt"
  - "app/src/main/java/com/aeriotv/android/core/data/db/dao/MediaServerDao.kt"
  - "app/src/main/java/com/aeriotv/android/core/data/db/entity/MediaServerEntities.kt"
  - "app/src/test/java/com/aeriotv/android/core/media/**"
  - "app/src/test/java/com/aeriotv/android/core/sync/**"
  - "app/src/test/java/com/aeriotv/android/feature/mediaserver/**"
  - "app/src/test/java/com/aeriotv/android/feature/watchprogress/**"
  - "app/src/test/resources/media-server/**"
  - "scripts/media-server-coverage.py"
  - "scripts/media-server-contract/**"
  - "scripts/fake-emby/**"
---
# Media servers (Plex, Emby, Jellyfin, Seerr)

`docs/MediaServers.md` explains how this works. Read the section you need before changing it.

| Doing | Use |
|---|---|
| Any change or fix, from request to PR | media-server-change skill |
| Finding the cause of a fault | media-server-debugging skill |
| Anything people see | media-server-screens skill |
| Tests, fixtures, fakes | media-server-mocks skill |
| Another server type | add-media-server skill |
| Reviewing a diff | media-server-reviewer agent, and media-server-parity agent for the other apps |

- Library, watch, playback and screens talk to a server only through `MediaServerSession`. Server
  specifics stay in that server's package (`core/media/plex/`, `core/media/emby/`,
  `core/media/jellyfin/`); what Emby and Jellyfin share is in `core/media/server/`.
- A title can be on several servers and in the playlist at once. Never assume one server or one
  copy. Anything that names a server title keeps the server it came from. Do not add to the
  single-server assumptions listed in `docs/MediaServers.md` section 3.
- Stored keys are forever. A new key form must still read every old one (`plex:`, `plex://`,
  `plex-thumb:`, negative series ids), with a test.
- Reading calls return `null` for "no answer" and an empty list for "answered, has none". Parsers
  never throw.
- A server can be off. Never queue many callers behind one timeout, never clear what is shown because
  it did not answer, and give a failed screen a Retry the remote can reach.
- Anything kept in memory for an account is keyed by `MediaScope.ownerNow()` and checked again after
  each request. A profile switch, sign-in or sign-out must never show the last account's data.
- A watch report is only ever sent for the account it was made with: pass its `MediaScope.Account`, and
  write to the held reports through `MediaServerWatch.amendHeld`. The key suffix names a profile, not an account.
- A change taken in by sync never gets the time "now", and one that could not be applied is tried
  again. Every way playback ends closes the server's play session and transcode.
- A link belongs to one playlist: pass its key. Lookups for a screenful of titles are one query.
- Around suspending work use `runCatchingUnlessCancelled`, never `runCatching`.
- Tokens go in headers, never in an address, a stored key, a log or a crash report. Encrypt stored
  tokens and addresses with `CredentialCipher`. Add any new token shape to `LogSanitizer` with a
  test.
- Old apps must keep working. New shared data goes in a new part of the `mediaServers` category or
  `media_servers.v1.json`, never in an existing category. Setup parts hold no tokens; a sign-in
  other than Plex's travels only as its own part of `mediaServerAccounts` (`<id>Account`), sealed
  by `DsyncAtRest` (Drive: behind Credentials), never a password. Watchlist and hidden lists go
  through `SyncableMarks`, and `ServerKeys.isServerMark` must recognize every server key form.
- The request server (Seerr) signs in with the Plex token when Plex is set up, else with the Emby or
  Jellyfin account (password asked each time, never kept; Seerr or Jellyseerr set up for that server
  only). Do not assume any sign-in exists, nor that it uses the first one. Cross-app cases in
  `app/src/test/resources/media-server/*-cases.json` change in the Apple and Roku repos too.
- Any mix of a playlist and the servers must work, none included (`ServerMixTest`). Code outside a
  server's package takes a `ServerKind` instead of naming a kind other than Plex.
- A server title's watch state lives on the server, never in the local progress table or sync. Its
  playlist copy has a row of its own: playing either copy moves both, and every button names one episode.
- One title page: every movie and show opens the shared page, whoever has it. `ServerTitleSource` gives
  a server's title in that page's shapes. Never build a second page for server titles.
- Setup keys are read through `MediaScope` so each profile gets its own.
- A Room entity or index change bumps the database version and adds a `Migration`.
- A new server type adds badges and play buttons only. Do not move, restyle or add screens unless
  asked. Labels name the server when one is set up; with several, one named play button per
  server and a plain "Request". `BadgeKind.of` must map every new label, with a test.
- No real server is needed or assumed. Every server answer a test relies on comes from a fixture of
  the real API shape. Do not invent fields; mark anything unconfirmed against a real server.
- Coverage floors in `scripts/media-server-coverage.py` are raised, never lowered. A new package
  is added to `AREAS` in the same change.
- Nothing runs before sign-in: no request, query or worker for a person who has not set up a server.
- Performance is held by `MediaServerBudgetsTest` (exact request and query counts),
  `MediaServerBenchmarkTest` (timing baselines) and the query-plan snapshots; see
  `docs/Performance.md`. A second server must cost no more than the work it adds: never per row,
  never a request per poster, two servers no more than twice one and three no more than three times.
