---
name: media-server-mocks
description: Write or change media server tests without a real server - fixtures of real API answers, fake transports, FakeSession, and the scenarios every server type must pass. Use when adding or changing anything under core/media or feature/mediaserver, adding a server type, or when a media server test fails.
---
# Media server mocks

Nobody is expected to own a Plex, Emby or request server. The mocks are the quality bar, so they
must answer exactly as the real server does. Background: `docs/MediaServers.md` section 9.

Tests live in `app/src/test/java/com/aeriotv/android/core/media/` (and `feature/mediaserver/`),
fixtures in `app/src/test/resources/media-server/`.

## Pick the level
| Testing | Use |
|---|---|
| Parsing a server answer | A fixture file and the parser directly |
| What a client sends (address, method, headers, body) and how it reads the answer | The client with a recording fake `<Type>Transport` that answers from fixtures (see `plex/RecordingPlexTransport` and `PlexClientCallsTest`, or `emby/RecordingEmbyTransport` with `routes(...)` and `EmbyClientCallsTest`; `jellyfin/FakeJellyfin` uses the same one) |
| The real Ktor transport (timeouts, redirects, TLS, headers on the wire) | `LocalHttpServer` on loopback |
| Library, watch, Continue Watching, screens' view models | `testing/FakeSession`, `testing/FakeMediaServerDao`, `testing/MediaTesting` |
| Store, profiles, sync | `MediaTesting.store(...)`, `MediaTesting.activateProfile(...)`, in-memory DataStore, `resetGlobals()` in setup |
| What must hold in every mix of a playlist and servers (16 with three kinds) | `scenarios/ServerMixTest` |
| What every server type must do the same way | `scenarios/ServerScenarios`, run once per type (`PlexScenariosTest`, `EmbyScenariosTest`, `JellyfinScenariosTest`) |
| A server that is off, a profile or account that changes mid-request | `ServerTroubleTest` |
| One place in a title across the playlist and servers | `MediaServerWatchTest`, `WatchEverywhereTest` |
| A server title in the shared title page's shapes | `ServerTitleSourceTest` |
| Whether the fixtures still match the real server | The live contract tests in `live/` (skipped without a server; see "Real servers" below) |
| The app on an emulator or device with no server | `scripts/fake-emby/fake_emby.py` (fixture library, or `--large 20000`) |

Prefer the lowest level that proves the behavior. Do not mock what a fake already covers.

## Fixtures
- One folder per server type: `media-server/<type>/`, read with `MediaFixtures.read("<type>/<file>")`
  (add a `<type>(name)` helper beside `plex(...)`).
- Copy the shape from the server's own API docs or OpenAPI spec, or from a captured answer of a real
  server. Never invent a field. Trim long lists, but keep the field names, nesting, casing and types
  exactly, including fields the app ignores today.
- Replace anything personal: titles may be real films, but ids, names, addresses, tokens and
  machine ids are made up (`token-secret`, `192.168.1.20`, `user-1`).
- A new fixture folder gets a `README.md` listing every file, where its shape came from (doc link
  and server version, or "captured from <version>"), and anything not yet confirmed against a real
  server. (The older `plex/` and `seerr/` folders predate this.)
- `FakeSession` returns null for `recentlyAdded` and `introMarker` and has a fixed `route` and
  `serverHasPass`. Extend it (with defaults that keep today's tests passing) when a test needs more.
- When a real server's answer differs from a fixture, change the fixture to match it and add a test
  for the difference. Never bend a fixture to make code pass.

- Make a fake fail the way a server does: `FakeSession.accepts` false refuses reports;
  `FakeSession.itemsReadable` false, or a page list set to `null`, is "no answer"; an empty list is
  "has none". Test both: mistaking one for the other loses people's titles and sign-ins.

## Scenarios every server type covers
The client and parser scenarios that apply to any server are written once in
`scenarios/ServerScenarios` against `MediaServerSession`. A new server type adds a
`<Type>ScenariosTest` whose harness answers from that type's fixtures; it must pass every scenario
without changes to the shared file. When a scenario fails for one type only, that type is wrong
(the shared suite found Plex reading an unreadable library list as "no libraries"). Add a new
cross-type rule there, not in one type's tests.

Client and parser:
- Sign-in: success, wrong password, server unreachable, server that needs HTTPS.
- Token sent only in a header; absent from addresses (assert on the recorded request).
- Token expired mid-session (401): the session reports "no answer", never crashes or loops.
- Timeout and garbage body: `null`, not an exception. Empty library: empty list, not `null`.
- Paging across more than one page, and a total that changes between pages.
- Titles with no TMDB id, unusual characters, missing year, missing poster.
- Movies, shows, episodes with and without season or episode numbers.
- Progress units (ticks or seconds to milliseconds) both ways, at 0 and near the end.
- Direct play versus transcode, and `fixFor` for each error the server returns.

Across servers (FakeSession):
- No server, one server, and two servers of different types.
- The same title on two servers and in the playlist: one tile, every source shown.
- A title only on the second server: it opens, plays and reports to that server only.
- Two servers whose ids are the same number do not collide.
- Signing out of one server leaves the other's titles and state untouched.
- Profiles: shared sign-in and per-profile sign-in.

Sync (shared-cases files and `SyncableMarksGuardTest`):
- An app without the new type keeps its part untouched.
- Server-only marks never leave the device.

## Real servers
The live contract tests (`live/EmbyLiveContractTest`, `live/SeerrLiveContractTest`) run the
app's own clients against a real Emby and a real Jellyseerr set up for it, and are skipped unless
given an address:
```bash
bash scripts/media-server-contract/make_media.sh /tmp/contract-media   # needs ffmpeg
# start emby/embyserver with /tmp/contract-media mounted at /media, then:
python3 scripts/media-server-contract/setup_emby.py --url http://localhost:8096
python3 scripts/media-server-contract/setup_seerr.py --url http://localhost:5055 --emby-host <emby address seen from Jellyseerr>
./gradlew :app:testGithubDebugUnitTest --tests 'com.aeriotv.android.core.media.live.*' \
  -PembyLive=http://localhost:8096 -PseerrLive=http://localhost:5055
python3 scripts/media-server-contract/compare.py --captured app/build/reports/emby-live \
  --fixtures app/src/test/resources/media-server/emby --write /tmp/captured-fixtures
```
For Jellyfin: `setup_jellyfin.py`, `-PjellyfinLive=http://localhost:8096` (`live/JellyfinLiveContractTest`),
and `app/build/reports/jellyfin-live` against the `jellyfin` fixtures. Give each run a fresh server.

Each check the app relies on fails the test; open questions are answered in the `report.md` the
test writes beside its captures, in the app module's build reports folder `emby-live`. `compare.py` fails on a fixture field the real answer never
has or has with another type, and `--write` saves the real answers with secrets and addresses
replaced, ready to become fixtures. Record what was confirmed, and on which server version, in the
fixture folder's README. The test library must produce every field a fixture has (posters, ids,
plots, play state): when the real answer lacks one, first check whether the library could produce
it before calling the fixture wrong.

## Run
```bash
./gradlew :app:testGithubDebugUnitTest --tests 'com.aeriotv.android.core.media.*'
./gradlew :app:testGithubDebugUnitTest --tests '*EmbyClientCallsTest*'
./gradlew -Pcoverage :app:testGithubDebugUnitTest :app:createGithubDebugUnitTestCoverageReport
python3 scripts/media-server-coverage.py
```
On Windows use `python` where `python3` is missing, and a real folder instead of /tmp.
Robolectric tests start a plain Application; keep it that way so app startup work does not leak
into other tests.

## When a test fails
Find which side is wrong before changing anything: the code, the fake, or the fixture. Compare the
fixture with the API docs or a real answer. Say in the PR which it was.
