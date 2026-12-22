# Media servers

How AerioTV talks to a person's own media servers. Read this before changing anything under
`core/media/` or `feature/mediaserver/`, and before adding a server type.

Two kinds of server take part:

- **Media server** (Plex, Emby, Jellyfin; any one or any mix): the person's own library. Its movies and shows
  appear in Movies and TV Shows beside the playlist's, play from the server, and keep their watch
  state on the server.
- **Request server** (Seerr, also Overseerr and Jellyseerr): asks for a title the person does not
  have. With Plex signed in it signs in with the Plex account token (`SeerrClient.signIn`,
  `/auth/plex`). With Emby or Jellyfin and no Plex it signs in with that account
  (`SeerrRepository.connectWithPassword`, `/auth/jellyfin` for both), asking for its password each
  time and never keeping it; only a Seerr or Jellyseerr server set up for that server accepts it
  (Overseerr has no such sign-in). A refusal reads `/settings/public` to say why, and with several
  servers signed in, which one it uses: the screens then ask for that one's password
  (`requestPasswordKind`), or sign in with Plex. A home with Plex alone makes no extra request.
  `SeerrSetup.serverKind` keeps which way it signed in, and request wording names that server
  (`ServerNaming.requests`). A sign-in with a password that ends is not renewed in the background,
  nor with Plex once Plex is added: the Seerr section asks for the password. The shared `seerrSignIn`
  part carries that kind, so another device never tries Plex on such a request server; the request
  server's session travels inside that server's sign-in (`UserAccountPart`), and a device asks for
  the password only when that session ends. `SeerrMixTest` runs every mix of servers against every
  kind of request server, `ShareMixTest` every mix between two devices.

Everything here costs nothing until someone signs in: no request, no query, no worker.

Paths below are under `app/src/main/java/com/aeriotv/android/` unless they start with `app/` or
`docs/`.

## 1. Map

| Package | What it holds |
|---|---|
| `core/media/server/` | The server-neutral contract: `MediaServerSession`, `ServerModels.kt` (`ServerItem`, `ServerLibrary`, `ServerPage`, `ServerRoute`, `ServerFix`), `QualitySteps`, `ServerKind`, and the records of a server signed in to with a user of its own (`UserServer`, `UserSignIn`, `UserServerSetup`): every kind but Plex. Also what Emby and Jellyfin share, coming from the same code: `ServerTransport` (HTTP), `MediaBrowserParser` (their answers), `UserServerProvider` (stored sign-in to session), `ServerPlays` (play sessions), `ServerPlayback` (error to fix, home or away), `ServerSearch` (home network), `ServerAddress` (typed addresses), `LocalHost` (home or internet address), `UserMediaSession` (what is playing, as start, progress and stop), `AwayMemory` (a server that did not answer is left alone for a moment) |
| `core/media/plex/` | Plex only: `PlexTransport` (HTTP), `PlexClient` (calls), `PlexParser`, `PlexMediaSession` (the contract for Plex), `PlexAccess` (addresses, routes), `PlexPlayback` (error to fix), `PlexServerCodec` (stored server), watchlist parsing |
| `core/media/emby/` | Emby only: `EmbyTransport` (HTTP), `EmbyClient` (calls, under `<address>/emby`), `EmbyParser`, `EmbyMediaSession` (the contract for Emby, play sessions), `EmbyPlayback` (error to fix, home or away), `EmbyProvider` (stored sign-in to session) |
| `core/media/jellyfin/` | Jellyfin only: `JellyfinClient` (calls), `JellyfinParser`, `JellyfinMediaSession`, `JellyfinProvider`, `JellyfinAccess` (sign-in, Quick Connect), `JellyfinFinder`. Screens: `JellyfinSettingsSection`, `JellyfinViewModel` |
| `core/media/seerr/` | The request server: client, parser, store, address rules, `SeerrFinder` (finds it on the home network) |
| `core/media/` | Shared machinery: `MediaServerRepository` (sign-in to session), `MediaServerStore` (encrypted setup per profile), `MediaServerLibrary` (puts server titles into the catalog), `MediaServerWatch` (reports progress), `ServerKeys` (ids), `MediaScope` (profiles), `MediaServerImageInterceptor` (posters), `ServerTitleSource` (a server title in the title pages' shapes), `ServerWatchlist` and `PlexWatchlist`, `ServerStartedShows` and `ServerContinueStore` (Continue Watching) |
| `core/media/state/` | Small pure rules: badges, Continue Watching, marks, pending reports |
| `core/media/match/` | `TitleMatcher`: which playlist title is the same as a server title |
| `core/media/requests/` | Request tracking, the "ready" notice and its worker |
| `core/media/share/` | What travels between devices (section 6) |
| `core/sync/SyncableMarks.kt` | The one checkpoint between local watchlist/hidden marks and sync |
| `feature/mediaserver/` | Screens, view models, and small copy objects (`PlayLabels`, `SourceBadge`, `ServerCopy`, `RequestCopy`) |
| `feature/ondemand/`, `feature/detail/` | The one title page of every movie and show (section 5a) |
| `feature/watchprogress/` | The local progress row, moved together with the servers (section 5) |
| `core/di/MediaServerModule.kt` | Binds transports and endpoints |

## 2. The contract a server type implements

`MediaServerSession` is all that library, watch, playback and screens know about a connected
server. A server type supplies:

1. **Transport**: an interface with one Ktor implementation, so tests can replace the network
   (`PlexTransport` / `KtorPlexTransport`).
2. **Client and parser**: the calls, and parsing that never throws. The rule for a reading call:
   `null` when the server did not answer, answered with an error, or sent something unreadable; an
   empty list means "answered, has none". Callers rely on that difference: a sync that takes "no
   answer" for "no such server" drops a sign-in for good.
3. **Session**: a class implementing `MediaServerSession` that maps the server's ideas onto the
   app's: `ratingKey` is the server's id for a title, `partKey` the file to play,
   `timeline(state, ...)` the progress report, `fixFor(...)` what to do on a playback error,
   `route` and `serverHasPass` what reaching it costs. Where the server has no such idea, return the
   neutral answer (for example `serverHasPass = true` when away-from-home play is always allowed),
   never a guess.
4. **Sign-in and storage**: how the person signs in, its part of `MediaServerStore`, and a
   `MediaServerProvider` (like `PlexProvider`) giving its `ServerSetup` and a session. Its
   `ServerKind` holds the name people see and the tag prefix of its server ids.
5. **Copy**: the server's name in labels and badges (section 7).

Vocabulary the contract inherited from Plex, which another type translates inside its session:

- `ServerItem.lastViewedAt` and `addedAt` are Unix seconds. Convert dates (Emby sends ISO 8601).
- `timeline(state, ...)` receives Plex's states ("playing", "stopped"). A server with separate
  start, progress and stop calls (Emby: play session and media source ids) builds them in its
  session.
- `partKey` is a path the session appends to its own base address in `playbackUrl`.
- Durations and positions are milliseconds. Emby and Jellyfin use ticks (10,000 per millisecond).

The player reaches the server through the video id (`ServerKeys.videoId`, `plex://` or `ms://`):
see `feature/player/ServerQuality.kt`, `SkipIntro.kt`, `WatchProgressViewModel.kt` and
`PlayLabels.isServer`. Each asks `repository.sessionFor(key)` for the server the title is on.

The `plex/` package is the reference for the layout. Use the add-media-server skill
(`.claude/skills/add-media-server/SKILL.md`) for the full checklist.

## 3. Ids and keys

`ServerItem.ratingKey` is the server's own id. Everything outside a session uses a **global key**
(`ServerRef`): a Plex title keeps its rating key exactly as before, and any other server's title is
`<tag>:<ratingKey>`, the tag being that session's `serverId` (for example `emby-<id>`, never holding
a colon). `TaggedSession` wraps every session the repository hands out, so callers pass and get
global keys and the server only sees its own. Thumbs and part keys stay the server's own; a stored
poster reference carries the tag beside the thumb.

The rest of the app refers to server titles through `ServerKeys`:

| Form | Meaning |
|---|---|
| `plex:<ratingKey>` | A movie id for a Plex title only the servers have |
| `ms:<tag>:<ratingKey>` | The same for another server's title |
| negative Int `-<ratingKey>` | A series id for a Plex show only the servers have (series ids are Ints) |
| negative Int below `-ServerAliases.BASE` | Another server's show: an id from `media_server_alias`, never reused |
| `plex://<ratingKey>` / `ms://<tag>:<ratingKey>` | The player's video id, so progress goes to the server |
| `plex-thumb:<thumb>` / `ms-thumb:<tag>:<thumb>` | A stored poster reference; the interceptor turns it into that server's scaled image |
| `m:<id>` / `s:<id>` | Watchlist and hidden-title keys; `ServerKeys.isServerMark` tells whether one names a server-only title |

Rules:

- Stored keys are forever. Existing rows, Continue Watching entries and marks use the forms above,
  so any new form must still read every old one. Plex keeps its forms unchanged.
- `ServerKeys.isServerMark` must recognize every server key form, by form alone (no lookup). A form
  it misses lets that server's titles leak into sync past `SyncableMarks`.
- Never put a server address or token in a stored key or image reference.
- A title can be on several servers and in the playlist at once. Never assume one copy:
  `MediaServerLibrary.ratingKeysFor`, `resolveCopies` and `Copies.serverRatingKeys` give one copy
  per server, in `ServerRef.order` (by server name, so play buttons are alphabetical). A server
  holding a title twice (two libraries) still counts once, as Plex always did.
- Aliases (`ServerAliases`) are loaded only when a server other than Plex is set up, and only
  another server's shows get one, so Plex alone costs no extra query.

### Several servers

- `MediaServerRepository.sessions()` gives every reachable server; `sessionFor(key)` the server a
  global key belongs to; `sessionForTag(tag)` one server. `setups` lists what is set up.
- `media_server_item.server` holds each title's tag. With one server set up a refresh clears the
  whole table as it always did; with several, each answering server replaces only its rows, one
  that does not answer keeps its rows, rows of a server no longer set up go, and signing out of
  one leaves the others'.
- `media_server_link` has one row per server copy of a playlist title.
- Titles only servers have are one row per TMDB id; the copy first in `ServerRef.order` names it.
- `MediaServerWatch` reports to every copy of what is playing. Copies on other servers are only
  looked for when more than one server is set up; a copy of another length is told only whether it
  was watched. Held reports stay while their server is set up and are dropped once it is not
  (nothing set up at all keeps them: sign-out clears them itself).
- Marking a season (`seasonMarked`) reads each server's episodes of the show once and sends only the
  episodes the playlist lists that the server has differently, never the server's whole season.
- The library is read again 8 seconds after every launch and once it is stale. The first read
  compares with the stored rows and writes only what differs (`MediaServerLibrary.store`), so an
  unchanged library writes nothing while someone starts browsing.
- `ServerStartedShows` and new arrivals read every server, all at once (never one after another); a playlist show on two servers is one
  Continue Watching entry (the one watched last).

### Known single-server assumptions

These remain from when there was one Plex server; they are the ones to change when the screens
and sign-in for another server are added (do not add new ones):

- `MediaServerStore` keeps one server of each kind: Plex's `PlexSetup` under `plex_*` keys, and for
  every other `ServerKind` one `UserServerSetup` under `<kind id>_*` keys (`emby_token`), read with
  `account(kind)` or all at once with `accounts`. Another server type adds a `ServerKind` and a
  `MediaServerProvider` (see section 2); storage, sharing and the request server follow from the kind.
- `MediaServerRepository` takes `PlexTransport`, and `client(): PlexClient` is used directly by
  `PlexWatchlist`, `MediaServerShare`, `PlexAccountSync` and `MediaServerViewModel`.
- The Plex settings screen and the library browser use the Plex session (`sessionForTag` with
  `ServerRef.PLEX_TAG`).
- The request server signs in with Plex when Plex is set up, else with the first other server (top
  of this file). `SeerrFinder.candidates` tries every server's machine, Plex's first.
- Settings used for every server are stored under Plex names: `plex_playlist_watch`,
  `plex_per_profile`, `plex_pending_reports`. Keep the names; they are stored keys.
- Places that still read `store.plex` directly (share, Drive, settings, setup step, Plex
  watchlist). Search for `store.plex` to list them.
- The library browser and the sign-in prompt (`PlexSignInPrompt`) are Plex's. Emby and Jellyfin sign
  in from their sections of Media Server Integration (`EmbySettingsSection` with `EmbyViewModel`,
  `JellyfinSettingsSection` with `JellyfinViewModel`; the rows both use are in `UserServerSteps.kt`,
  the signed-in part of both view models in `UserServerViewModel`)
  and from their buttons in the first-run step. The step then looks for a request server,
  whichever server was signed in to, and offers the servers not signed in to yet.
- Text that names "the media server" goes through `ServerNaming` (badges, request wording, the
  unreachable message, `DetailCopy`): "Plex" with Plex alone or nothing set up, "Emby" with Emby
  alone, "Media Server" with several. Plex rows in `SettingsScreen`, `SyncSettingsScreen` and
  `PlexSignInPrompt` still say Plex. Play labels name the title's own server (`PlayLabels.nameOf`).
  Search for `"Plex` and `Plex"` before assuming a list is complete.
- Routes are `media/plex/...` (`ServerRoutes`, `Navigation.kt`). `BadgeKind.of` maps "Plex", "Emby",
  "Jellyfin" and "Media Server" badges to available.

## 3a. A server that is off, and an account that changes

- Everything that needs a session asks the repository, and many ask at once (each poster does). A
  provider probes one at a time and remembers a server that did not answer for `AwayMemory.RETRY_MS`,
  so nobody queues behind someone else's timeout. Only `reconnect = true` (a person pressing
  Reconnect) asks sooner. Posters already on the device are drawn from the image cache meanwhile.
- Whatever is kept in memory for an account (watchlists, started shows, request lists, new arrivals,
  poster sessions) is kept under `MediaScope.ownerNow()` and dropped when it changes: a profile
  switch, a sign-in or out, or another server. Collect `MediaScope.owner` to re-read a screen. Check it again
  after a request: the profile may have changed while the server was answering.
- A stored sign-in that cannot be decrypted this moment is not a sign-out
  (`MediaServerStore.signInUnreadable`): nothing read for it is cleared.

## 4. Library data

`MediaServerLibrary` reads the server's libraries in pages and writes, inside one transaction:

- `media_server_item`: one row per server movie or show, with this account's watch state.
- `media_server_link`: a playlist title that is also on the server (`playlistKey`, `kind`,
  `itemKey`) and the server `ratingKey` it matches.
- Rows in `vod_title` with `generation = MediaServerDao.SERVER_GENERATION` for titles only the
  server has, so the Movies and TV grids read one table. When the playlist has no On Demand, they sit
  under `standaloneKey`.

A link belongs to one playlist. Look a server title up with `MediaServerLibrary.playlistItemKey`, or
pass the playlist's key; for a screenful of titles use `copiesOfAll` or a query over all of them,
never a lookup per title.

Matching (`TitleMatcher`) runs here, by TMDB id and then by title and year, never while a screen
draws. A changed entity or index bumps the database version with a `Migration`; users must not lose
data on update.

## 5. Profiles and watch state

- `MediaScope` decides whose sign-in is in use. Off (the default): every AerioTV profile shares the
  default profile's sign-in. On: each non-default profile has its own, under keys with an
  `@prof:<id>` suffix. Read setup through `MediaScope.*Key`, never a bare key.
- A server title's watch state lives on the server. It never enters this device's progress table or
  its sync. A playlist title the server also has keeps its local row and is reported to the server
  as well.
- It goes both ways. Playing a server title writes the playlist copy's row
  (`MediaServerWatch.playlistCopy`, then `WatchProgressViewModel.save`), never one under the server's
  id. An episode is found from the show's page if it was opened, else from the show's saved rows and
  queues. A copy of another length becomes the current episode at its own position. The
  `plex_playlist_watch` setting turns both ways off.
- A title on both sides is watched at 90% on both (`WatchRules.isWatched`); one only in the playlist
  keeps the "last 5 minutes" rule.
- The play buttons of a show name one episode: `ServerNextEpisode.pick` takes the playlist's next
  episode unless the server saw something newer. In Continue Watching the newer of the two shows.
- Only a profile whose account it is reports watching (`MediaScope.reportsForCurrent()`).
- What the servers said about playlist titles is dropped on every profile switch
  (`MediaScope.viewer`), also when the profiles share one account, and on every sign-in, sign-out or
  other server (`MediaScope.accountEnds`): Plex numbers titles per server, so an old number names another
  title on the next. An answer asked for before the change is not used after it.
- A report belongs to the account in use when it was made (`MediaServerWatch.send`, `account`). If the
  profile changes first, a stop or a mark is held for that account and sent when its profile is back;
  a "playing" is dropped.
- A sign-out ends what that account still had to send: held reports, one waiting its turn and one that
  fails on its way. Nothing of it is kept, also when the same person signs in again. Another account or
  another server in its place does the same; a new Emby or Jellyfin token for the same user does not. Two
  accounts on one server share its id and keys, so neither says whose a report is: a report keeps the
  `MediaScope.Account` it was made with. Anything that ends a sign-in goes through
  `MediaServerStore.endAccount`, inside the same write.
- A Plex server carries its account's access token. One looked up over the network is kept with
  `MediaServerStore.takeServer` or `refreshServer`, which check inside the write that the account it was
  looked up with is still signed in; otherwise the next person would report as the last one.

## 5a. One title page

Every movie opens `MovieDetailScreen` and every show `SeriesDetailScreen`: a playlist title, one only a
server has, and one on both. Server titles once had a page of their own, and the same title then
looked different depending on where it was opened from. Do not bring it back.

- `ServerTitleSource` reads a server title and its episodes and gives them the shapes the pages draw.
  A server show has its negative series id, a server movie its `ServerKeys.movieId` and a negative id
  number (`ServerTitleSource.isServerMovieNumber`), so nothing asks the playlist about it. An
  episode's id is its player id, so Play goes to the server.
- The server's positions come along as progress rows that are only drawn, never stored.
  `ServerTitleSource.merge` takes the newer of these and the local rows for each episode, so a mark
  shows at once and is confirmed when the server is read again.
- `OnDemandViewModel` reads them when the page opens and again after the player closes
  (`loadServerEpisodes`, `loadServerMovie`). What is shown stays when there is no answer, and all of
  it is dropped when `MediaScope.ownerNow()` changes.
- Buttons and badges for phone and TV come from `TitleDetailParts.kt`: the title's own play button,
  then one for each other server that has it.
- `ServerRoutes.item` is for callers that hold only a server key (deep links, requests, the library
  browser, "Episodes on Plex"). `ServerDetailScreen` reads which title it is and puts the shared page
  in its place; an episode's key opens its show.

## 6. Sync, sharing and old apps

Devices in one household run different versions and platforms (Android, Apple, Roku, with and
without this feature). An app without the feature must ignore everything here and keep working.

- Setup travels in the `mediaServers` category of Dispatcharr Sync and in Google Drive's
  `media_servers.v1.json` (`docs/DispatcharrSyncSchema.md` section 4.14). `SharedSetup` lists each
  part's known fields; unknown parts and fields are kept on write. A new server type adds a new
  part; it never changes an existing part's meaning.
- The shared setup parts (`plex`, `seerr`, ...) hold no tokens or passwords. A profile's Plex
  sign-in travels as its own part, `plexAccount` (`PlexAccountPart`), inside the same
  `mediaServers` category; `core/sync/dsync/DsyncAtRest` seals that part's token at rest, by name.
  In Google Drive it is `plexSignIn` in `media_servers.v1.json`, only with the Credentials item on.
  Emby's setup is the `emby` part; its sign-in is `embyAccount` (`UserAccountPart`,
  `UserAccountSync`) in a category of its own, `mediaServerAccounts` (section 4.15), because an app
  that predates it would copy an unknown part of `mediaServers` into its shared setup and Drive file.
  `DsyncAtRest` seals its token, address and request server session (an older app may still keep
  its raw bucket copy unsealed). In Google Drive it is `embySignIn` in its own file,
  `media_server_accounts.v1.json`, only with the Credentials item on. Every other `ServerKind`
  follows Emby from its id alone: the setup part `<id>`, the sign-in part `<id>Account`, sealed the
  same way, and the Drive field `<id>SignIn`. Never a password. A sign-in part from a server this
  version does not know is sealed whole at rest, and a request server signed in to with one waits
  for an update: Plex is never tried on it. A device that receives a setup without a sign-in shows "Sign in to
  finish", and taking a sign-in makes no server call.
- Never put server-only titles, tokens or new setting names into existing shared categories or Drive
  files. Watchlist and hidden-title lists pass through `SyncableMarks` both ways;
  `SyncableMarksGuardTest` fails the build if sync code reads them another way.
- The newest change wins, so times must be honest. A change the person makes is stamped now, and
  always later than the change it replaces (`MediaServerStore.CHANGED_HERE`, `SharedSetup.after`).
  A change taken in from another device never stamps now: it passes that device's time, or null.
  Stamped now, an old sign-in on a device that was asleep would win over a new one everywhere.
- A part that could not be applied because a server did not answer is kept (`UNAPPLIED`) and tried
  again on later pulls (`retryUnapplied`). It belongs to the shared setup: never apply it while a
  profile's own account is in use. `tryAgain` is only for plex.tv not answering about an account:
  it stops this device sending its own changes until the data is read, so a request server that is
  unreachable away from home must not cause it.
- The Google Drive files are the default profile's. They wait while another profile's own account
  is in use.
- Cross-app cases live in `app/src/test/resources/media-server/sync-cases.json` and
  `title-match-cases.json`. The same files are in the Apple and Roku repos; change all three together.

## 7. Copy, badges and play buttons

- With one media server set up, labels name it: "On Plex", "Play from Plex", "Get on Plex". With
  several, the request button is a plain "Request" (the request server decides where it lands), and
  the title page shows one play button per server that has the title, each named.
- A new server type adds badges and play buttons. It does not move, restyle or add screens unless a
  maintainer asks for it.
- `BadgeKind.of` picks a badge color from the badge text. A new label must map to the right kind,
  with a test.
- Wording is the same in the Android, Apple and Roku apps. Say in the PR when a change needs a
  counterpart there.

## 7a. Emby specifics

- API root is `<address>/emby`. Every call sends `X-Emby-Authorization: MediaBrowser Client="AerioTV",
  Device=..., DeviceId=<client id>, Version=...` (no token in it) and, once signed in,
  `X-Emby-Token`. Never `api_key` in an address.
- Sign-in, three ways, all in `EmbyAccess`; only the server's token is kept, never a password or
  an Emby Connect token:
  - Found on the home network: `UdpEmbyFinder` sends "who is EmbyServer?" to UDP 7359 on every
    broadcast address and reads each JSON reply once per server id.
  - A typed address: on the home network no scheme means http and no port means 8096; on the internet
    no scheme means https on its own port, so a password is never sent readable unless the person
    typed http:// (`EmbyAccess.normalize`, `LocalHost`). It must answer `/System/Info/Public`.
  - Emby Connect: `EmbyConnect` asks connect.emby.media for a code, shows it (enter it at
    emby.media/pin), asks every 5 seconds whether it was entered, lists the account's servers and
    joins one with `/Connect/Exchange` and the server's access key, trying the home address first
    and checking the server id. Connect calls send `X-Application` and form bodies.
  Then the user list (`/Users/Public`; a hidden list asks for a name) and the password
  (`/Users/AuthenticateByName`).
- Favorites are the watchlist. `ServerWatchlist` reads every non-Plex server's favorites
  (`MediaServerSession.favorites`, one request per server) into the Watchlist row beside the plex.tv
  watchlist, and the Watchlist button favorites every Emby copy of a title
  (`setFavorite`). A title on no Emby server stays in the app's own list only. Plex sessions
  answer null and are never asked.
- The tag is `emby-<server id>` (`ServerKind.tag`), so a server keeps its titles across address changes.
  `EmbyProvider` checks `/System/Info/Public` answers with that id before giving a session.
- Progress: the app reports Plex's way. `UserMediaSession.timeline` sends the first report of a
  title to `/Sessions/Playing` with a new play session id, later ones to `/Sessions/Playing/Progress`,
  and "stopped" to `/Sessions/Playing/Stopped` with the same id. A stop with no start (a held
  report) opens a play session first. A title watched to the end is marked watched, and `finished`
  then closes the play session at its full length; without it the server keeps converting the video.
  Every way a play ends (stopped, finished, back to original quality) must end a transcode.
- Continue watching is Resume (episodes, newest first) then NextUp, without repeats. Recently added
  is `/Items/Latest` with `GroupItems=false`.
- Transcode is `/Videos/{id}/master.m3u8` (h264/aac, `VideoBitRate=` the step's kbps × 1000).
  The intro is the chapter markers of type IntroStart and IntroEnd.
- Unconfirmed against a real server: listed in `app/src/test/resources/media-server/emby/README.md`.

## 7b. Jellyfin specifics

Checked on real 10.11 and 12 servers
(`app/src/test/resources/media-server/jellyfin/README.md` lists what they settled).

- API root is the address itself. Every call sends `Authorization: MediaBrowser Token="...",
  Client="AerioTV", ...`, without the token before sign-in. Jellyfin 12 refuses the `X-Emby-*` headers
  Emby takes, so never share header code between the two.
- Jellyfin keeps one sign-in per user and device id: signing in again ends the last one. The app
  copies sign-ins to other profiles and, through sync, to other devices, so `JellyfinClient` makes
  every sign-in (password or code) with a new device id. All other calls send this install's id.
- Sign-in, all in `JellyfinAccess`: a server found by `UdpJellyfinFinder` or typed, then a Quick
  Connect code (`newCode`, `codeState` every few seconds, `signIn`) or a name and password. A code's
  secret signs in once approved: it is never shown, stored or logged. Users are hidden unless the
  owner shows them, so an empty user list means "ask for the name", not an error. `JellyfinViewModel`
  shows the code as soon as a server is picked, and goes to users and password when it offers none.
- Favorites, progress, Continue Watching and recently added work as Emby's do (section 7a), under
  Jellyfin's own addresses. A transcode must name its media source. The intro is the first Intro
  media segment.

## 8. Security

- Tokens and server addresses are encrypted at rest with `CredentialCipher`.
- Tokens travel in headers (`playbackHeaders()`, `X-Plex-Token`, `X-Emby-Token`, Jellyfin's `Authorization`), never in an address, a log or a
  stored key. If a player or Cast receiver cannot send headers, say so in the PR and keep the token
  out of logs.
- `core/debug/LogSanitizer.kt` masks known token headers and query names. A new token shape
  (header, query name or JSON field) is added there with a test, like `LogSanitizerPlexTest`.
- Server-supplied text and images are untrusted. Posters load through the interceptor, which keeps
  the address and token out of the cache key.

## 9. Tests and mocks

No developer is expected to own any media server. Quality comes from mocks at three levels; see the
media-server-mocks skill (`.claude/skills/media-server-mocks/SKILL.md`).

- **Fixtures**: real-shaped server answers in `app/src/test/resources/media-server/<type>/`, read
  with `MediaFixtures`.
- **Fake transports**: each client test replaces the transport and checks what was sent (method,
  address, headers) as well as what came back. `LocalHttpServer` tests the real Ktor transport on
  loopback.
- **Fakes of the contract**: `core/media/testing/FakeSession` (a server in memory that records every
  report), `FakeMediaServerDao`, and `MediaTesting` (in-memory DataStore, readable cipher, clock,
  profile switching, `resetGlobals()`). `ServerTroubleTest` holds the cases of section 3a.

Coverage floors per area are in `scripts/media-server-coverage.py`: 95% for clients, parsers and
rules (including `core/media/server`), 95% for `core/media/share`, 90% for `core/media` itself, 85%
for `feature/mediaserver`. Run it locally before a PR (commands below); a CI workflow may run it
too. Floors are raised, never lowered to make a change pass. A new package is not
counted until it is added to `AREAS` in that script (`core/media/emby` and `core/media/jellyfin` are, at 95% like the Plex clients).
`core/sync/SyncableMarks.kt` is outside these areas; `SyncableMarksGuardTest` holds it instead.

Performance is held to exact budgets (`MediaServerBudgetsTest`, and `EmbyBudgetsTest` for Emby
alone and beside Plex through the real Emby client, `ThreeServerBudgetsTest` for Jellyfin alone and
all three: requests per refresh, nothing
before sign-in, nothing rewritten when nothing changed), timing baselines
(`MediaServerBenchmarkTest`, which also times a 20k-title Emby refresh alone and beside Plex: two
servers may take no more than twice one, all three no more than three times) and the query-plan snapshots. See `docs/Performance.md`.

- **Shared scenarios**: `core/media/scenarios/ServerScenarios` holds what every server type must do
  alike (token only in a header, null for no answer and an empty list for none, paging when the
  total moves, progress units, `fixFor`), run once per type from that type's fixtures.
- **Real servers**: the live contract tests in `core/media/live/` run the app's own Emby, Jellyfin
  and request server clients against a real Emby, Jellyfin 10.11 and the newest Jellyfin, and a
  Jellyseerr set up for each of them, built from
  `scripts/media-server-contract/` (a generated library, first-run setup, and `compare.py`, which
  checks every fixture's shape against the real answer). They are skipped without an address; a
  CI job may run them. Each fixture README records what they confirmed and on which version.
- **A fake server for devices**: `scripts/fake-emby/fake_emby.py` answers in the fixtures' shape
  for emulators and screenshots, with `--large 20000` for big-library checks and `--delay-ms` for
  a slow server. It refuses a token in an address and logs it as `LEAK`.

Known limits of the fakes: `FakeSession` returns null for `recentlyAdded` and `introMarker`, and
its `route` and `serverHasPass` are fixed. Extend it rather than working around it.

```bash
./gradlew :app:testGithubDebugUnitTest --tests 'com.aeriotv.android.core.media.*'
./gradlew -Pcoverage :app:testGithubDebugUnitTest :app:createGithubDebugUnitTestCoverageReport
python3 scripts/media-server-coverage.py
```

## Keeping this current

A change that makes this file, `.claude/rules/media-server.md` or the media server skills and agents
wrong fixes them in the same PR. `AgentGuidanceTest` finds names that no longer exist; it cannot see
that something new is missing here, so add it with the code. For the order of work, start with the
media-server-change skill (`.claude/skills/media-server-change/SKILL.md`).
