---
name: media-server-debugging
description: Find the cause of a media server fault from what a person sees - missing or doubled titles, missing posters, wrong resume place or episode, watched marks that do not move, a sign-in lost or shown on the wrong profile, setup that does not reach another device, playback errors, wrong request buttons, a TV remote that jumps by itself, slow or empty rows. Use before changing code for any Plex, Emby, Jellyfin or Seerr bug report.
---
# Debug a media server fault

Do not guess, and do not blame the server or the person's setup. Prove the cause with a failing test
or a log line, then fix it (media-server-change skill).

## 1. Pin it down
Find out: which kinds of server are signed in; whether the title is in the playlist, on a server, or
both; whether the server answers at that moment (home or away); which AerioTV profile, and whether
each has its own account; one device or several, and each one's app version. Then try the same thing
with one server, and with the playlist alone: the smallest mix that fails names the layer.

## 2. From what is seen to the code
| Seen | Usual causes | Look at |
|---|---|---|
| Server titles missing | Not read yet (waits 8 s after launch, and while anything plays); library not chosen; no answer, so the old rows stay | `MediaServerLibrary.attach`, `MediaServerLibrary.refresh`, `libraryKeys` |
| Same title twice | No TMDB id on one side; name or year differs; a link of another playlist | `TitleMatcher`, `title-match-cases.json`, `MediaServerLibrary.playlistItemKey` |
| Titles of a signed-out server or another account | Rows not cleared for that tag; memory kept without its owner | `MediaServerLibrary.forget`, `MediaScope.ownerNow` |
| Posters missing | Server away, so only cached posters draw; wrong tag in the reference | `MediaServerImageInterceptor`, `ServerKeys.posterRef` |
| Title page spins or is empty | "No answer" read as "has none"; the account changed and the answer was dropped | `ServerTitleSource`, `OnDemandViewModel.loadServerEpisodes` |
| Wrong resume place | The copies differ in length, so positions are not shared; the older side won (servers give seconds, the device milliseconds) | `WatchRules.sameLength`, `WatchRules.serverResume`, `WatchRules.resumesFromPlaylist` |
| Buttons name different episodes | One bypasses the shared pick | `ServerNextEpisode.pick`, `SeriesTarget.kt` |
| Watched mark or position does not reach the server | A profile that does not report; the sharing setting is off; the episode's show is unknown; the report is held; its account signed out since it was made | `MediaScope.reportsForCurrent`, `MediaServerWatch`, `PendingReports` |
| Server shows it playing after the player closed | A way of ending that sends no stop, or a late report after it | `MediaServerWatch.stopped`, `UserMediaSession` |
| Continue Watching has a show twice, or an old episode | Show not linked to its playlist copy; plays less than two minutes apart count as one | `ServerContinue`, `ServerStartedShows` |
| Signed out by itself | Unreadable sign-in taken for a sign-out; an old change from another device stamped now; Jellyfin ending an earlier sign-in with the same device id | `MediaServerStore.signInUnreadable`, `SharedSetup.after`, `JellyfinClient` |
| Setup missing on another device | Part not applied because the server did not answer; Drive's Credentials item off; an app too old to know it | `MediaServerShare.UNAPPLIED`, `DriveMediaServers`, doc section 6 |
| Everything slow while a server is off | Callers queue on a timeout, or `reconnect = true` used in the background | `AwayMemory`, `UserServerProvider`, `PlexProvider` |
| Sluggish for a while after launch, or server rows slow to fill | The first refresh after a launch writes though nothing changed (what was matched last is only in memory, so test with a new `MediaServerLibrary` over the same data); servers asked one after another | `MediaServerLibrary.refresh`, `ServerStartedShows`, `NewArrivalsViewModel`, `MediaServerBudgetsTest` |
| The TV remote jumps by itself | A focus request made because something appeared, not because it changed: a list drops a section scrolled off the screen, and its effects run again when it comes back, while a step in the view model is still open | `rememberStepFocus`, the screen's other focus requests, the AerioFocus log |
| Playback error, or quality does not change | Error not mapped to a fix; the server gave no address | the session's `fixFor`, `PlayerFix.kt`, `ServerQuality.kt` |
| Wrong name on a button or badge | A literal server name; new text the badge colors do not know | `PlayLabels.nameOf`, `ServerNaming`, `BadgeKind.of` |
| Request button wrong, or asks to sign in | Request server set up for another server kind; its session ended; title partly there | `SeerrRepository`, `RequestRules`, `TitleAction` |

## 3. Logs
```bash
adb devices -l
adb -s SERIAL logcat -d -s MediaServerLibrary MediaServerWatch MediaServerShare DriveMediaServers ReadyNotifier AerioProgress AerioDsync
adb -s SERIAL logcat -d -s AerioFocus:I      # where the TV remote's focus went
```
- `library synced, rows changed=` says a read was matched, and whether rows changed; `watch state not sent; kept for
  later` that a report is held; `[PROGRESS] target` which episode a button chose, and why.
- Media server code logs little on purpose: for a failure its class name, never its message. A line
  you add keeps to that.
- `LogSanitizer` cleans the app's saved debug log, not logcat. Filter by tag, and read every line
  before it goes into an issue or PR.

## 4. Reproduce without a real server
- In a test: the client with its recording transport when the answer is in doubt; `FakeSession` and
  `MediaTesting` for everything above it, with `accepts` or `itemsReadable` false for a server that
  fails. For a race, write the order down: ask as profile A, switch to B, then let A's answer land.
- On an emulator: run `python scripts/fake-emby/fake_emby.py` and `adb reverse tcp:8096 tcp:8096`,
  then sign in to Emby at `http://127.0.0.1:8096`. `--delay-ms 3000` is a slow server, stopping it a
  server that is off, `--large 20000` a big library. It prints `LEAK` if a token is in an address.
- What would the real server say? The contract tests answer that (media-server-mocks skill, "Real
  servers"). Do not settle it from memory.

## 5. Before you call it fixed
- The new test fails without the fix, for the reason you claim.
- The same mistake is not in the other server kinds, in the TV or phone version of the screen, or in
  a sibling app. Search for the pattern, not the symptom.
- It holds with none, one and several servers, and with a server that is off.
