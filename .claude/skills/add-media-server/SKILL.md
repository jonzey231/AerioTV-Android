---
name: add-media-server
description: Checklist for adding a media server type (Emby, Jellyfin or another) beside Plex, or for changing how any server type signs in, browses, plays or reports progress. Use before writing code in a new core/media/<type> package.
---
# Add a media server type

Read `docs/MediaServers.md` sections 2, 3 and 6 first. `core/media/plex/` is the reference layout.
Work in this order; each step ends with its tests passing.

## 1. Learn the API from its docs, not from memory
- Write down, with the doc link or API version for each: sign-in, the call that lists libraries,
  paged items with the external ids (TMDB), one item, a show's episodes, resume / next up,
  recently added, progress reporting (start, progress, stop), mark watched, direct play address,
  transcode address, image address, intro markers, and how the token is sent.
- Note units (Emby and Jellyfin positions are ticks: 10,000 per millisecond) and paging style.
- Anything you could not confirm from docs is listed as unconfirmed in the PR and in the fixture
  folder's README.

## 2. Fixtures and fake transport first
Use the media-server-mocks skill. Write the fixtures and the client test's fake transport before
the client, so the client is written against real-shaped answers.

## 3. Package `core/media/<type>/`
| File | Role |
|---|---|
| `<Type>Transport.kt` | Interface + Ktor implementation, bound in `core/di/MediaServerModule.kt` |
| `<Type>Models.kt` | Sign-in and server records only; library data uses `ServerModels` |
| `<Type>Parser.kt` | JSON to `ServerItem` / `ServerLibrary` / `ServerPage`; never throws, returns null on bad input |
| `<Type>Client.kt` | One function per call; token in a header; returns null when unanswered |
| `<Type>MediaSession.kt` | Implements `MediaServerSession` |
| `<Type>Playback.kt` | `fixFor(errorCode, httpStatus, alreadyTranscoding)`: when to transcode, what to tell the person |
| `<Type>Provider.kt` | `MediaServerProvider`: stored sign-in to session, probing once and checking the server's id |

`core/media/emby/` is the second worked example. Points it settled:
- The tag is the kind's prefix plus the server's own id (`ServerKind.tag`), never the address.
- A server that wants start/progress/stop under one session id keeps that id per title inside the
  session, and a "stopped" with no start (a held report) opens one first (extend `UserMediaSession`, which also ends transcodes).
- Two lists the app treats as one (Emby's Resume and NextUp) are asked in parallel and joined
  without repeats; null only when neither answered.
- The provider goes into `MediaServerRepository`'s `@Inject` constructor; with no sign-in it asks
  nothing (`EmbyProviderTest`).

`core/media/jellyfin/` shows a kind that shares code with another: the parser extends
`MediaBrowserParser`, the provider `UserServerProvider`, and only what differs is written again.
Share code only where a real server of each kind was seen to answer alike.

Translate inside the session (`docs/MediaServers.md` section 2): dates to Unix seconds, ticks to
milliseconds, Plex's "playing"/"stopped" timeline states to the server's own start, progress and
stop calls.

Map ideas the server lacks to the neutral answer (no relay route, `serverHasPass = true` when
away-from-home play is free). Never copy a Plex rule (Plex Pass, plex.direct, relay) into another
type.

## 4. Sign-in and storage
- Add the kind to `ServerKind`; its `id` starts its stored keys and names its shared parts, so it
  can never change. `MediaServerStore` then keeps the sign-in per profile, encrypted
  (`signInTo(kind, ...)`, `account(kind)`), and `MediaServerRepository.signOut(kind)` ends it. Do not add
  methods or keys for one kind. Never store a password; keep only the token the server returns.
- Existing Plex keys are never renamed or moved.
- Sign-in should work from a TV remote: offer servers found on the home network and a user list
  where the server provides them, before asking anyone to type.
- Go through every sign-in step on the TV emulator with D-pad keys only, never taps. A row that goes
  away drops focus for a frame, and unit tests do not show what the rest of Settings does with that.
  `adb logcat -s AerioFocus:I` prints where focus went.
- Add the new token header, query name and JSON field to `LogSanitizer`, with a test.

## 5. Ids
- Every key, row and poster reference for this type's titles carries the server it came from.
- Old key forms keep reading. Test both directions in `ServerKeysTest`.
- `ServerKeys.isServerMark` recognizes the new forms, with a test, or server-only titles leak into
  sync.
- The player's video id names the server, so quality steps, intro skipping and progress go to the
  server the title plays from.
- A Room change bumps the version and adds a `Migration`, with a migration test.

## 6. Screens and copy
Follow the media-server-screens skill.
- Titles open the shared pages through `ServerTitleSource`, which needs only the session: check that
  its `item` and `episodes` fill in summary, year, season, episode, length, position, play count and
  last-watched time.
- Only badges and play buttons change. Follow the naming rule in `docs/MediaServers.md` section 7.
- Map every new badge text in `BadgeKind.of`, with a test.
- Show a mockup to the maintainer before building any visible change.

## 7. Request server, setup step and prompt
- Seerr signs in with Plex when Plex is set up, else with the other server's account
  (`SeerrRepository.connectWithPassword`: the password each time, `SeerrSetup.serverKind`, a refusal
  explained from `/settings/public`). Add the new kind's `mediaServerType` number to the repository's
  table and to `SeerrMixTest`, whose mixes pick up the kind on their own.
- The first-run step offers Plex, Emby and Jellyfin; the sign-in prompt is Plex-only. Adding the new type to
  either is a visible change and needs a mockup first. Build its settings section from the
  rows in `UserServerSteps.kt` and reuse it in the step, as Emby and Jellyfin do, rather than a second sign-in screen.
- If the server keeps a watchlist of its own, answer `MediaServerSession.favorites` and
  `setFavorite`; `ServerWatchlist` then shows and sets it with no screen change.
- New wording goes through `ServerNaming`, never a literal server name.

## 8. Sharing between devices
- The kind's id gives it everything Emby has, with no new sharing code: a setup part in
  `mediaServers` with no token in it (`SharedSetup.part`), the sign-in in `mediaServerAccounts`
  (`UserAccountPart`, `UserAccountSync`), sealed by `DsyncAtRest`, and in Drive a field of
  `DriveAccountsFile` behind the Credentials item. The sign-in never goes in `mediaServers`: an app
  that predates it would copy an unknown part there into its shared setup and Drive file. Never a
  password. Taking it makes no request and counts as the oldest change. A secret field Emby does not
  have is added to `UserAccountPart.SECRETS`.
- If the request server can sign in with it, write that kind into `seerrSignIn` and carry the
  request server's session in the sign-in part, as Emby does.
- Update `docs/DispatcharrSyncSchema.md` sections 4.14 and 4.15 and the cross-app `sync-cases.json`
  (new expectation fields go in a group of their own: Apple's runner fails on a field it does not
  know), and say in the PR that Apple and Roku need the same change.
- Test that an app without this type keeps the part untouched and makes no call.

## 9. Gates
- Add `com/aeriotv/android/core/media/<type>` to `AREAS` in `scripts/media-server-coverage.py`
  (Emby has its own area).
- `ServerMixTest` runs every mix of a playlist and the server kinds, and picks up the new kind on
  its own; it must pass unchanged.
- Add `<Type>BudgetsTest` like `EmbyBudgetsTest`: the type alone, and beside Plex, through its real
  client on a fake transport (`FakeUserServer` answers for a kind; `ThreeServerBudgetsTest` holds the
  mixes). Add its parser to `MediaServerBenchmarkTest` and record only the new
  cases (recording keeps the better of old and new).
- Run the media server tests and the coverage gate (`docs/MediaServers.md` section 9).
- Follow the performance skill.
- Run the media-server-reviewer agent on the diff and fix what it finds, then the
  media-server-parity agent for what the Apple and Roku apps need.
- Update `docs/MediaServers.md`, `.claude/rules/media-server.md` and these skills where they no
  longer match.
